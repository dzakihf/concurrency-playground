# Path ownership (Phase 1)

Each agent creates or edits files **only inside its own paths** (tests included). Everything not listed
here is owned by the **lead** (contracts, build files, stubs, wiring, shadcn `components/ui`, `package.json`).
Need a contract change, a new npm/Gradle dependency, or a new shadcn component? Stop and put a
**contract change request** in your final message. Do not work around it by editing shared files.

Backend paths are relative to `backend/src/{main,test}/java/playground/`.

| agent | model | owned paths | required public entry points |
|---|---|---|---|
| A1 EventBus | opus | `events/` | `playground.events.DefaultEventBus` (public no-arg ctor) implements `EventBus` |
| A2 Traced primitives | opus | `sync/` | `playground.sync.DefaultSyncProvider` (no-arg) implements `SyncProvider` |
| A3 Server + RunManager | sonnet | `server/`, `run/` | `playground.server.ApiRoutes` (no-arg) implements `RouteRegistrar`; ScenarioContext impl in `run/` |
| B1 Race + ProdCons | sonnet | `scenarios/race/`, `scenarios/prodcons/` | `playground.scenarios.race.RaceCounterScenario`, `playground.scenarios.prodcons.ProducerConsumerScenario` |
| B2 Dining | sonnet | `scenarios/dining/` | `playground.scenarios.dining.DiningPhilosophersScenario` |
| B3 Readers-writers | sonnet | `scenarios/readwrite/` | `playground.scenarios.readwrite.ReadersWritersScenario` |
| C1 Deadlock | opus | `deadlock/` | `playground.deadlock.DefaultDeadlockDetectorProvider` (no-arg) implements `DeadlockDetectorProvider` |
| C2 Banker's | sonnet | `bankers/` | `playground.bankers.BankersRoutes` (no-arg) implements `RouteRegistrar` (POST /api/bankers) |
| D1 Data layer | sonnet | `frontend/src/store/` (**except** `types.ts`), `frontend/src/net/` | `usePlaygroundStore` in `store/index.ts`, selectors in `store/selectors.ts`, `net/api.ts`, `net/ws.ts` (keep stub signatures) |
| D2 Timeline | sonnet | `frontend/src/components/timeline/` | `export function Timeline(props: TimelineProps)` in `Timeline.tsx` |
| E1 App shell | sonnet | `frontend/src/app/`, `frontend/src/components/controls/`, `frontend/src/components/eventlog/` | `App` in `app/App.tsx`, `ParamControls`, `EventLog` |
| E2 Wait-for graph | sonnet | `frontend/src/components/graph/` | `export function WaitForGraph(props: WaitForGraphProps)` |
| E3 Views A | sonnet | `frontend/src/components/views/race/`, `frontend/src/components/views/prodcons/` | `RaceView`, `ProdConsView` |
| E4 Views B | sonnet | `frontend/src/components/views/dining/`, `frontend/src/components/views/readwrite/` | `DiningView`, `ReadWriteView` |
| E5 Banker's page | sonnet | `frontend/src/pages/bankers/` | `export function BankersPage()` |
| F1 Fixtures | haiku | `frontend/fixtures/` | `<name>.json`, `scenarios.json`, `fixtures.test.ts` validator |
| F2 Concept docs | sonnet | `docs/konsep.md` | – |

Lead-owned and frozen: `backend/build.gradle.kts`, `backend/src/main/java/playground/{Main,Wiring}.java`,
`playground/core/**`, `playground/stub/**`, `playground/testkit/**`, `contract/**`, `frontend/src/contract.ts`,
`frontend/src/store/types.ts`, `frontend/src/components/contracts.ts`, `frontend/src/components/ui/**`,
`frontend/src/main.tsx`, `frontend/src/index.css`, `frontend/src/lib/**`, frontend config files.

## Stubs
Every interface already has a working stub (`playground.stub.*`, frontend stub files in each owned path).
`playground.Wiring` loads the real class by name when it exists and falls back to the stub, so the
whole backend compiles and runs at every moment. Replace the stub files in your own paths.

## Working rules for agents
- Code only against the Phase 0 interfaces (`playground.core`, `src/contract.ts`, `src/store/types.ts`, `src/components/contracts.ts`).
- Backend tests: run only your own package, e.g. `cd backend && ./gradlew test --tests 'playground.sync.*'`.
  Parallel Gradle runs may contend for locks; if a build blocks, wait and retry.
  Scenario tests should use `playground.testkit.ScenarioHarness`.
- Frontend: `cd frontend && npx tsc -b` and `npx vitest run src/<your path>`. Do not run `npm install`.
- Platform threads only. Never virtual threads.
- Readable code for a student presentation: clear names and a short comment at each synchronization point explaining the OS concept.
- Finish with: files created, tests added and their status, contract change requests.
