# Shared contract (FROZEN)

Owner: lead. Java mirror: `backend/src/main/java/playground/core/*`. TypeScript mirror: `frontend/src/contract.ts`.
If you need a change, do **not** edit; report a *contract change request* in your final message.

## 1. Event

One JSON object per action. All fields are always present (`resource`/`state` may be `null`, `data` is `{}` when empty).

| field | type | meaning |
|---|---|---|
| `seq` | long | global monotonic sequence (one `AtomicLong` for the whole process, assigned at emit time) |
| `t` | long | nanoseconds since the run started |
| `runId` | string | run id |
| `threadId` | long | Java `Thread.threadId()` of the thread the event is **about** |
| `threadName` | string | its name |
| `type` | enum | see below |
| `resource` | string \| null | e.g. `"fork-2"`, `"mutex"`, `"empty-slots"`, `"counter"` |
| `state` | enum \| null | only on `STATE`: `RUNNING`, `BLOCKED`, `WAITING`, `SLEEPING`, `TERMINATED` |
| `data` | object | payload, see §3 |

Event types: `RUN_START, RUN_END, THREAD_START, THREAD_END, STATE, LOCK_REQUEST, LOCK_ACQUIRED, LOCK_RELEASED, SEM_WAIT, SEM_ACQUIRED, SEM_RELEASE, COND_WAIT, COND_WAKE, COND_SIGNAL, SHARED_READ, SHARED_WRITE, METRIC, DEADLOCK_DETECTED, DEADLOCK_RECOVERED, LOG`.

### Ordering
Within a WebSocket subscription each event is delivered exactly once and batches are sorted by `seq`. Consumers must still tolerate out-of-order seq across batches (insert in place) and drop duplicate seq.

### Thread lifecycle (who emits what)
- `RUN_START` is the first event of a run, `RUN_END` the last one that matters. Both are emitted by the RunManager on the controller thread (thread name `run-<runId>`), which is **not** a lane.
- A **timeline lane** exists only for threads that emitted `THREAD_START`. Events of other threads (controller, deadlock detector, flusher) appear in the log but never create lanes.
- Every worker emits: `THREAD_START`, `STATE RUNNING`, … , `STATE TERMINATED`, `THREAD_END`.
- State intervals are derived **only** from `STATE` events: an interval starts at a STATE event and ends at the next STATE event of the same thread.

### Sequences emitted by traced primitives
- `TracedLock.lock()`: `LOCK_REQUEST` → [`STATE BLOCKED`] → `LOCK_ACQUIRED` → [`STATE RUNNING`]. If interrupted while blocked: [`STATE RUNNING`] and no `LOCK_ACQUIRED`. `unlock()`: `LOCK_RELEASED`.
- `TracedLock.tryLock(ms)`: `LOCK_REQUEST` → [`STATE BLOCKED`, only when `ms > 0` and it has to wait] → `LOCK_ACQUIRED` or `LOG {level:"info", message:"tryLock timeout"}` (resource = lock) → [`STATE RUNNING`, if BLOCKED was emitted].
- `TracedCondition.await()`: `COND_WAIT` → `LOCK_RELEASED(lock)` → `STATE WAITING` → … → `COND_WAKE` → `LOCK_ACQUIRED(lock)` → `STATE RUNNING`. `signal/signalAll`: `COND_SIGNAL`.
- `TracedSemaphore.acquire()`: `SEM_WAIT` → [`STATE BLOCKED`] → `SEM_ACQUIRED` → [`STATE RUNNING`]. `release()`: `SEM_RELEASE`.
- `TracedSharedInt.read()/write(v)`: `SHARED_READ` / `SHARED_WRITE`.
- `ScenarioContext.sleep(ms)`: `STATE SLEEPING` → `STATE RUNNING`.

## 2. REST and WebSocket

| method | path | body | response |
|---|---|---|---|
| GET | `/api/scenarios` | – | `ScenarioInfo[]` |
| POST | `/api/runs` | `{scenarioId, params}` | `{runId}` (409 if a run of that scenario is active, 404 unknown scenario, 400 bad params) |
| POST | `/api/runs/{runId}/stop` | – | `204` (idempotent; 404 unknown run) |
| POST | `/api/runs/{runId}/speed` | `{scale}` | `204`; scale clamped to 0.1..10; **delay multiplier** (2 = delays twice as long = slower) |
| GET | `/api/health` | – | `{ok:true, scenarios:n}` |

Errors: non-2xx responses carry `{error: string}`.

`ScenarioInfo = {id, name, description, chapters: string[], params: ParamSchema[]}`
`ParamSchema = {name, type: "int"|"enum"|"bool", min?, max?, options?, default, label}` (absent keys are omitted, not null).

WebSocket `/ws/runs/{runId}`: server sends text frames `{"events": Event[]}` every ~50 ms (no frame when there is nothing new). On connect it first sends the full replay (possibly split into several frames). After the frame containing `RUN_END` the server closes the socket (code 1000). Unknown run: close with code 4404. More than 30 open sockets on the server: close with code 4429 (the client does not retry).

## 3. Payloads (`data`)

| type | data |
|---|---|
| RUN_START | `{scenarioId, params}` (normalized params) |
| RUN_END | `{reason: "completed"\|"stopped"\|"error", error?}` |
| THREAD_START / THREAD_END | `{}` |
| STATE | `{}` |
| LOCK_REQUEST | `{}` |
| LOCK_ACQUIRED | `{holdCount}` |
| LOCK_RELEASED | `{}` |
| SEM_WAIT / SEM_ACQUIRED / SEM_RELEASE | `{permits}` (available permits before wait / after acquire / after release) |
| COND_WAIT / COND_WAKE | `{lock}` |
| COND_SIGNAL | `{lock, all: boolean}` |
| SHARED_READ / SHARED_WRITE | `{value}` (may also carry `sampled: true` when only every k-th access is recorded) |
| LOG | `{level: "info"\|"warn"\|"error", message}` |
| DEADLOCK_DETECTED | `{cycle: threadId[], edges: WaitEdge[], nodes: WfgNode[], policy}` |
| DEADLOCK_RECOVERED | `{victim, victimName, policy: "KILL_VICTIM"\|"PREEMPT", resource: string\|null}` |
| METRIC | always has `kind`; shapes below |

`WaitEdge = {from, fromName, to, toName, resource}` — thread `from` waits for `resource` owned by thread `to`.
`WfgNode = {id, name}`.

### METRIC kinds
- **`wfg`** (deadlock detector, every poll ~200 ms, every run): `{kind:"wfg", nodes: WfgNode[], edges: WaitEdge[], cycle: threadId[]}`. Nodes = every thread that owns or waits for a traced lock. `cycle` is empty when there is no deadlock.
- **`dining`**: `{kind:"dining", mode, n, philosophers: [{index, threadId, name, state: "THINKING"|"HUNGRY"|"EATING", eatCount}], forks: [{index, resource:"fork-i", holder: philosopherIndex|null}]}` after every change (throttled to ≥ 20 ms apart; the latest state is always flushed within ~50 ms). Philosopher `i` (thread `philosopher-i`) uses left fork `fork-i` and right fork `fork-((i+1) mod n)`.

## 4. Scenario (id, params — fixed)

The only scenario is `dining-philosophers`. Its `recovery` param (`NONE`/`KILL_VICTIM`/`PREEMPT`, default `NONE`) is read by the deadlock detector.

### `dining-philosophers` — chapters `Bab 6`, `Bab 7`
| param | type | range | default |
|---|---|---|---|
| mode | enum | NAIVE, ORDERED, WAITER, TRY_LOCK | NAIVE |
| recovery | enum | NONE, KILL_VICTIM, PREEMPT | NONE |
| philosophers | int | 2..10 | 5 |
| thinkMs | int | 10..2000 | 100 (min 10: with zero think and eat time the threads spin and use a whole CPU core) |
| eatMs | int | 10..2000 | 100 |
| forkDelayMs | int | 0..2000 | 50 (between picking up the first and second fork; makes NAIVE deadlock quickly) |
| durationSec | int | 5..600 | 60 |

Threads `philosopher-0..n-1`; locks `fork-0..n-1`; WAITER semaphore `waiter` (n-1 permits).

### Memory bounds
- A run records at most 1,500,000 events. Past that cap only `RUN_*`, `THREAD_*`, `STATE TERMINATED`, `METRIC`, `DEADLOCK_*` and `LOG` events are kept, and one `LOG {level:"warn"}` announces the cap.
- The server keeps the last 20 runs; older finished runs are dropped from memory (`EventBus.dropRun`).

## 5. Recovery protocol (deadlock)
1. The detector picks a victim and calls `ctx.signalRecovery(threadId, RecoveryResult)`, which stores the reason and interrupts the thread.
2. The victim, blocked in `TracedLock.lock()`, gets `InterruptedException` while `ctx.isStopping()` is false.
3. Scenario code then calls `ctx.takeRecoverySignal()` (it should: the detector treats the victim as unwound once the signal is consumed), releases every traced lock it holds (`ctx.locks().releaseAllHeldByCurrentThread()` or its own finally blocks), sleeps a short back-off and retries.
4. The detector emits `DEADLOCK_RECOVERED` and does not report the same cycle again.

## 6. Fixtures
`frontend/fixtures/<name>.json` = `FixtureFile {name, description, scenarioId, params, events}`. `frontend/fixtures/scenarios.json` = exact `GET /api/scenarios` response, used when the backend is off. Load with `?fixture=<name>`.
