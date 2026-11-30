# Project: Concurrency Playground (Operating Systems course project)

Build a web app that runs classic concurrency scenarios on REAL OS threads in a Java backend and visualizes them live in a React frontend. It must demonstrate threads, synchronization (mutex, semaphore, condition variables), race conditions, deadlock (detection, recovery, and avoidance), and starvation.

Work in three phases:
- Phase 0: you (the lead) build the scaffold and freeze all shared contracts. Sequential.
- Phase 1: 15 subagents implement everything in parallel, each in its own paths.
- Phase 2: you integrate, verify, and run an independent review.

## Tech stack (fixed, do not change)
- Backend: Java 21, Gradle (Kotlin DSL), Javalin 6, Jackson, JUnit 5.
- Use PLATFORM threads only (new Thread or fixed thread pools). Do NOT use virtual threads; the point is to show OS thread behavior.
- Frontend: Vite + React + TypeScript, Tailwind CSS, shadcn/ui, Zustand, @xyflow/react (React Flow) for graphs, raw HTML Canvas for the timeline.
- Monorepo layout: /backend, /frontend, /contract, /docs. Root README with one command per side to run.
- Initialize a git repo. Commit at the end of Phase 0 and after integration.

## Model selection (important)
When spawning subagents with the Agent tool, ALWAYS set the model parameter explicitly as listed per agent below. Do not let every agent default to the same model.
- opus: code where a subtle mistake silently breaks the whole demo (core concurrency instrumentation, deadlock detection), plus the lead and the final reviewer.
- sonnet: standard implementation work against a fixed interface.
- haiku: mechanical tasks (hand-written fixtures, boilerplate).

## Shared contract

### Event (JSON, one per action)
- seq: long, global monotonic (AtomicLong)
- t: long, nanoseconds since run start
- runId: string
- threadId: long
- threadName: string
- type: one of RUN_START, RUN_END, THREAD_START, THREAD_END, STATE, LOCK_REQUEST, LOCK_ACQUIRED, LOCK_RELEASED, SEM_WAIT, SEM_ACQUIRED, SEM_RELEASE, COND_WAIT, COND_WAKE, COND_SIGNAL, SHARED_READ, SHARED_WRITE, METRIC, DEADLOCK_DETECTED, DEADLOCK_RECOVERED, LOG
- resource: string or null (e.g. "fork-2", "mutex", "empty-slots")
- state: one of RUNNING, BLOCKED, WAITING, SLEEPING, TERMINATED (only on STATE events)
- data: free-form object (e.g. {value: 41}, {permits: 3}, {cycle: [ids]}, {victim: id}, {kind: "wfg", nodes: [...], edges: [...]})

### REST
- GET  /api/scenarios → list of {id, name, description, chapters: string[], params: ParamSchema[]} where ParamSchema = {name, type: "int" | "enum" | "bool", min?, max?, options?, default, label}. The UI renders controls generically from this.
- POST /api/runs {scenarioId, params} → {runId}
- POST /api/runs/{runId}/stop
- POST /api/runs/{runId}/speed {scale} → live delay multiplier, 0.1 to 10
- POST /api/bankers {available, max, allocation} → {safe: boolean, sequence: number[], steps: [...]}

### WebSocket
- /ws/runs/{runId} streams {events: Event[]} batches every ~50 ms. Late subscribers first receive a replay of all past events. The stream ends with RUN_END.

## Phase 0 (lead, model: opus, sequential, before spawning anyone)
With many parallel agents, the contract must be complete enough that nobody needs to wait for anyone else.
1. Scaffold both projects so they build and run (empty Javalin server on :7070, Vite dev server proxying /api and /ws to :7070, Tailwind and shadcn/ui installed).
2. Write /contract/events.md documenting everything in "Shared contract", plus matching Java records and /frontend/src/contract.ts.
3. Write and commit these Java INTERFACES (signatures + Javadoc, no implementation): EventBus, Scenario, ScenarioContext, ParamSchema, TracedLock, TracedSemaphore, TracedCondition, TracedSharedInt, LockRegistry (lets the detector read owners and waiters of all traced locks in a run), RecoveryPolicy, and a RouteRegistrar hook so feature packages can register their own Javalin routes without editing the server file.
4. Write and commit the frontend contracts: Zustand store shape and selector signatures (/frontend/src/store/types.ts), and prop interfaces for Timeline, WaitForGraph, ScenarioView, ParamControls, EventLog.
5. Create simple in-memory stub implementations of every backend interface and a stub store on the frontend, so any agent can compile and test before the real implementations exist.
6. Write /contract/OWNERSHIP.md listing which agent owns which paths (from Phase 1). Agents only create or edit files inside their own paths. If an agent needs a contract change, it stops and reports the request in its final message instead of editing shared files.
7. Note for agents: parallel Gradle runs may contend for locks; if a build blocks, wait and retry, and prefer running only your own package's tests.

## Phase 1 (spawn ALL of these subagents in parallel in a single message)
Give each agent: this whole prompt, its own section below, its owned paths, and the instruction to code only against the Phase 0 interfaces. Each agent must finish with: files created, tests added and their status, and any contract change requests.

### Backend

A1. EventBus (model: opus) → backend/.../events/
- Lock-free per-run recording (per-thread buffers or ConcurrentLinkedQueue) to minimize the probe effect.
- Global AtomicLong seq, flusher thread batching to subscribers every ~50 ms, full in-memory log with replay for late subscribers.
- Tests: ordering preserved, no lost events with 16 threads hammering it.

A2. Traced primitives (model: opus) → backend/.../sync/
- TracedLock (wraps ReentrantLock, uses lockInterruptibly so recovery can interrupt), TracedSemaphore, TracedCondition, TracedSharedInt (plain non-atomic field, emits SHARED_READ/SHARED_WRITE), LockRegistry implementation.
- Each emits the matching events and STATE transitions (e.g. LOCK_REQUEST → STATE BLOCKED → LOCK_ACQUIRED → STATE RUNNING).
- Tests: correct event sequences; a thread interrupted while blocked exits cleanly and its held locks are released.

A3. Server and RunManager (model: sonnet) → backend/.../server/, backend/.../run/
- Javalin routes and WebSocket per the contract, using RouteRegistrar.
- RunManager: start, stop (interrupt + join with timeout), live speed scale, one active run per scenario.
- ScenarioContext implementation: named thread factory emitting THREAD_START/THREAD_END, speed-aware sleep(ms), stop flag, access to traced primitive factory, EventBus, LockRegistry.
- Test: after Stop, no scenario threads remain alive (check via Thread.getAllStackTraces or ThreadMXBean).

B1. RaceCounter + ProducerConsumer (model: sonnet) → backend/.../scenarios/race/, backend/.../scenarios/prodcons/
B2. DiningPhilosophers (model: sonnet) → backend/.../scenarios/dining/
B3. ReadersWriters (model: sonnet) → backend/.../scenarios/readwrite/
(B1 to B3 implement the specs in "Scenarios" below, with JUnit tests per scenario.)

C1. Deadlock detection and recovery (model: opus) → backend/.../deadlock/
- Detector thread per run polling LockRegistry every ~200 ms (configurable). Builds the wait-for graph (thread A waits for a lock owned by thread B → edge A→B), finds cycles with DFS.
- Emits DEADLOCK_DETECTED with the cycle and graph snapshot, and a periodic METRIC with data.kind = "wfg" even without a cycle so the UI graph is live.
- Cross-checks with ThreadMXBean.findDeadlockedThreads and logs mismatches as LOG events.
- Recovery policies (run param): NONE (stay deadlocked for the demo), KILL_VICTIM (interrupt the thread with the fewest completed actions; it releases its locks and restarts), PREEMPT (force-release one resource from a cycle member). Emits DEADLOCK_RECOVERED with victim and policy.
- Tests on hand-built graphs: no cycle, one cycle, multiple cycles, self-wait.

C2. Banker's algorithm (model: sonnet) → backend/.../bankers/
- Pure function computing safety and the safe sequence with step-by-step work/finish states, plus POST /api/bankers registered via RouteRegistrar.
- Tests: textbook safe and unsafe examples.

### Frontend

D1. Data layer (model: sonnet) → frontend/src/store/, frontend/src/net/
- WebSocket client with reconnect, Zustand store implementing the Phase 0 shape, ordering by seq, derived per-thread state intervals, latest wait-for graph, latest metrics per scenario.
- Fixture replay mode via ?fixture=<name> URL param that loads frontend/fixtures/<name>.json and replays it at real timing (respecting the speed slider).

D2. Timeline (model: sonnet) → frontend/src/components/timeline/
- Canvas, one lane per thread, segments colored by state (RUNNING green, BLOCKED red, WAITING amber, SLEEPING gray), markers for lock acquire/release, hover tooltip with the event, zoom and pan, follow-live toggle.
- Only draw the visible window; must stay smooth at 50k+ events.

E1. App shell and controls (model: sonnet) → frontend/src/app/, frontend/src/components/controls/, frontend/src/components/eventlog/
- Layout: left sidebar scenario picker, top bar with generic param controls from ParamSchema + Start / Stop / speed slider, main area timeline, right panel with scenario view + metrics, bottom filterable event log (by thread and type).
- Route to the Banker's page.

E2. Wait-for graph (model: sonnet) → frontend/src/components/graph/
- React Flow, threads as nodes, edges labeled by resource, cycle nodes and edges highlighted red on DEADLOCK_DETECTED, animated transition on DEADLOCK_RECOVERED.

E3. Scenario views A (model: sonnet) → frontend/src/components/views/race/, frontend/src/components/views/prodcons/
E4. Scenario views B (model: sonnet) → frontend/src/components/views/dining/, frontend/src/components/views/readwrite/
(E3, E4 implement the specs in "Scenario views" below.)

E5. Banker's page (model: sonnet) → frontend/src/pages/bankers/
- Editable Available, Max, Allocation matrices (with Need computed), a Run button, and a step-by-step display of the safety algorithm ending with the safe sequence or an "unsafe" verdict.

### Support

F1. Fixtures (model: haiku) → frontend/fixtures/
- Hand-written event streams following the contract exactly: one per scenario and mode, including dining NAIVE with a deadlock followed by KILL_VICTIM recovery.
- Validate every file against contract.ts types with a small script.

F2. Concept docs (model: sonnet) → docs/konsep.md
- In Indonesian. For each scenario and mode: the OS concept it demonstrates and its mapping to course chapters (Bab 4 Threads, Bab 5 Process Scheduling, Bab 6 Process Synchronization, Bab 7 Deadlock).
- Explain the four Coffman conditions and which one each Dining Philosophers fix breaks; detection vs avoidance (Banker's) vs prevention; starvation; and the probe effect (instrumentation changing timing and hiding races).

## Scenarios (spec for B1 to B3)
Every scenario has a "mode" param switching between broken and correct behavior, plus a "recovery" param (NONE / KILL_VICTIM / PREEMPT) wherever deadlock is possible.

1. RaceCounter: N threads (default 8) each increment a shared int K times (default 1,000,000). Modes: UNSAFE (TracedSharedInt, optional injected delay between read and write to widen the race window), MUTEX, ATOMIC. Emits METRIC {expected, actual, lost} at the end. In UNSAFE mode with very high K, sample events (e.g. every 1000th increment) so the event stream stays manageable, and document this in a comment.
2. ProducerConsumer: P producers, C consumers, buffer size B. Modes: UNSAFE (no sync; detect and report lost or duplicate items), BUSY_WAIT, SEMAPHORE (empty, full, mutex), MONITOR (lock + notFull/notEmpty conditions). Emits buffer contents as METRIC so the UI can draw slots.
3. DiningPhilosophers: N philosophers (default 5). Modes: NAIVE (left then right; will deadlock, optionally with injected delay between picking up forks), ORDERED (global resource ordering), WAITER (semaphore limiting to N-1 seated), TRY_LOCK (back off with random delay). Emits eat counts per philosopher and who holds which fork.
4. ReadersWriters: R readers, W writers. Modes: READER_PREFERENCE (writers can starve), WRITER_PREFERENCE (readers can starve), FAIR (ReentrantReadWriteLock with fair=true). Emits per-thread cumulative wait time and who is in the critical section.

## Scenario views (spec for E3 and E4)
- RaceCounter: big expected vs actual numbers, lost updates highlighted, history of runs to compare modes.
- ProducerConsumer: buffer drawn as slots filling and emptying, item IDs visible, lost/duplicate items flagged.
- DiningPhilosophers: round table with philosophers (thinking / hungry / eating) and forks drawn between them showing who holds what; deadlocked philosophers marked.
- ReadersWriters: who is inside the critical section right now, wait-time bars per thread so starvation is obvious.

## Phase 2 (lead, model: opus)
1. Merge, run the full build and all tests, resolve contract mismatches and contract change requests.
2. Run every scenario and mode end-to-end, and verify every acceptance criterion below. Fix anything failing.
3. Spawn one independent reviewer (model: opus) that has NOT seen the implementation process. Give it only the repo path and the acceptance criteria. It hunts for concurrency bugs: races inside the instrumentation itself, missed wakeups, lost signals, threads surviving Stop, detector false positives or negatives, recovery leaving locks held. It reports findings with file and line.
4. Fix everything the reviewer finds, rerun all checks.
5. Write the root README: setup, run commands, architecture diagram in Mermaid, how to use fixture mode, screenshot placeholders.

## Acceptance criteria
- RaceCounter UNSAFE with 8 threads x 1,000,000 increments shows actual < expected in most runs; MUTEX and ATOMIC are always exact.
- ProducerConsumer UNSAFE shows lost or duplicate items; SEMAPHORE and MONITOR never do.
- DiningPhilosophers NAIVE deadlocks, the wait-for graph shows the cycle in red, KILL_VICTIM and PREEMPT recover and the run continues; ORDERED, WAITER, TRY_LOCK never deadlock over a 60 s run.
- ReadersWriters READER_PREFERENCE shows at least one writer with clearly higher wait time than the others.
- Banker's endpoint and page return correct results for textbook safe and unsafe examples.
- Stop always terminates all scenario threads within 2 s, with no leaked threads.
- Frontend works fully in fixture mode with the backend off.
- Timeline stays smooth with 50k+ events.
- Both projects build cleanly and all tests pass.

## Constraints
- Code must be readable for a student presentation: clear names and short comments explaining the OS concept at each synchronization point.
- No auth, no database, no Docker required.
