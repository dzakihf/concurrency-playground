# Concurrency Playground

An Operating Systems course project focused on the **Dining Philosophers** problem. It runs on
**real OS threads** (Java 21 platform threads, never virtual threads) and is visualized live in the browser:
philosophers and forks, a per-thread timeline, the wait-for graph, and deadlock detection and recovery.

| Mode | What it shows |
|---|---|
| `NAIVE` | every philosopher takes the left fork, then the right one: deadlock |
| `ORDERED` | global fork order breaks circular wait |
| `WAITER` | a semaphore lets at most n-1 philosophers sit down |
| `TRY_LOCK` | back off when the second fork is taken (breaks hold-and-wait) |

Recovery policy for a detected deadlock: `NONE`, `KILL_VICTIM` or `PREEMPT`. Course chapters: Bab 6, Bab 7.

The concepts behind every mode are explained in Indonesian in [`docs/konsep.md`](docs/konsep.md).

## Requirements

- JDK 21 (the Gradle wrapper downloads Gradle itself)
- Node.js 20+ and npm

No database, no Docker, no login.

## Run

Two terminals, one command each:

```bash
# 1. backend  → http://localhost:7070
cd backend && ./gradlew run

# 2. frontend → http://localhost:5173  (proxies /api and /ws to :7070)
cd frontend && npm install && npm run dev
```

Open http://localhost:5173, adjust the parameters, press **Start**.
The speed slider is a live delay multiplier (×2 = every sleep takes twice as long).

### Fixture mode (no backend)

The frontend can replay recorded event streams at their real timing, with the backend switched off:

```
http://localhost:5173/?fixture=dining-naive-kill_victim
```

Available fixtures (in `frontend/fixtures/`): `dining-naive-none`, `dining-naive-kill_victim`,
`dining-naive-preempt`, `dining-ordered`, `dining-waiter`, `dining-try_lock`.
**Start** restarts the replay and the speed slider changes the replay rate. The scenario definition comes
from `fixtures/scenarios.json` when the backend is unreachable.

Fixtures are generated deterministically: `cd frontend && npx tsx fixtures/generate.ts`.

## Tests

```bash
cd backend  && ./gradlew test          # 101 JUnit tests (event bus, primitives, detector, scenario, REST/WS)
cd frontend && npm test                # vitest: store, components, fixture validator
cd frontend && npm run typecheck && npm run build
```

## Architecture

```mermaid
flowchart LR
  subgraph Browser["Frontend (Vite + React + TS)"]
    UI["App shell<br/>ParamControls · Start/Stop · speed"]
    Store["Zustand store<br/>events by seq · lanes · state intervals<br/>metrics · wait-for graph"]
    TL["Timeline (canvas)"]
    WFG["Wait-for graph (React Flow)"]
    Views["Dining view"]
    Log["Event log (virtualized)"]
    Fix[("fixtures/*.json")]
    UI --> Store
    Store --> TL & WFG & Views & Log
    Fix -. "?fixture=name" .-> Store
  end

  subgraph Server["Backend (Java 21 + Javalin 6)"]
    API["ApiRoutes<br/>REST + /ws/runs/{id}"]
    RM["RunManager<br/>controller thread per run"]
    Ctx["ScenarioContext<br/>named platform threads · speed-aware sleep · stop flag"]
    Sc["DiningPhilosophersScenario"]
    Sync["Traced primitives<br/>TracedLock · TracedSemaphore<br/>TracedCondition · TracedSharedInt"]
    Reg["LockRegistry<br/>owners + waiters"]
    Det["Deadlock detector thread<br/>wait-for graph · DFS cycles<br/>ThreadMXBean cross-check · recovery"]
    Bus["EventBus<br/>lock-free recording · global seq<br/>flusher every 50 ms · replay"]
    API --> RM --> Ctx --> Sc --> Sync --> Reg
    Det -- "polls ~200 ms" --> Reg
    Det -- "signalRecovery (interrupt)" --> Ctx
    Sync & Ctx & Det & RM -- "events" --> Bus
  end

  UI -- "POST /api/runs, stop, speed" --> API
  Bus -- "WebSocket batches {events}" --> Store
```

- **Shared contract:** [`contract/events.md`](contract/events.md) defines the event JSON, REST, WebSocket,
  metric payloads and scenario parameters. Mirrors: `backend/src/main/java/playground/core/` and
  `frontend/src/contract.ts`.
- **Event recording** is lock-free (per-run `ConcurrentLinkedQueue`, one global `AtomicLong` seq, a
  watermark so batches go out in seq order) to keep the *probe effect* small. Hot loops sample events
  (`sampleEvery`) for the same reason.
- **Deadlock detection** builds the wait-for graph from the lock registry every ~200 ms, reports a
  cycle only after seeing it on two consecutive polls, and recovers by interrupting a victim
  (`KILL_VICTIM`: fewest completed actions; `PREEMPT`: owner of a chosen lock on the cycle), which
  releases its locks and retries.
- **Stop** sets the stop flag, interrupts every worker and the controller, and joins them
  (all scenario threads are gone within 2 s).

### Repository layout

```
backend/   Java 21, Gradle (Kotlin DSL), Javalin 6, Jackson, JUnit 5
  src/main/java/playground/
    core/        frozen interfaces and records (the contract)
    events/      EventBus            sync/      traced primitives + LockRegistry
    run/         RunManager + context server/   REST + WebSocket routes
    scenarios/   dining
    deadlock/    detector, cycle finder, recovery policies
    stub/, testkit/  stubs and ScenarioHarness used for tests
frontend/  Vite + React + TS, Tailwind, shadcn/ui, Zustand, React Flow
  src/store, src/net, src/components/{timeline,graph,controls,eventlog,views/dining}
  fixtures/  recorded event streams + generator + validator
contract/  events.md (shared contract), OWNERSHIP.md (who built what)
docs/      konsep.md (concepts, in Indonesian)
```

## Screenshots

![Dining philosophers with deadlock recovery](docs/screenshots/dining.png)

_(Captured from a live run; regenerate after UI changes.)_
