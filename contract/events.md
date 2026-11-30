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
| POST | `/api/bankers` | `{available, max, allocation}` | `BankersResponse` (400 on dimension mismatch) |
| GET | `/api/health` | – | `{ok:true, scenarios:n}` |

Errors: non-2xx responses carry `{error: string}`.

`ScenarioInfo = {id, name, description, chapters: string[], params: ParamSchema[]}`
`ParamSchema = {name, type: "int"|"enum"|"bool", min?, max?, options?, default, label}` (absent keys are omitted, not null).

`BankersResponse = {safe, sequence: number[], need: number[][], steps: BankersStep[]}`
`BankersStep = {index, process, need, workBefore, granted, workAfter, finish: boolean[]}` – one step per process **check** in scan order (including failed checks, `granted:false`, `workAfter == workBefore`). The algorithm scans processes 0..n-1 repeatedly until a full pass grants nothing.

WebSocket `/ws/runs/{runId}`: server sends text frames `{"events": Event[]}` every ~50 ms (no frame when there is nothing new). On connect it first sends the full replay (possibly split into several frames). After the frame containing `RUN_END` the server closes the socket (code 1000). Unknown run: close with code 4404.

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
- **`race`**: `{kind:"race", mode, expected, actual, lost, final}`; `final:true` once at the end, optional progress with `final:false`.
- **`buffer`**: `{kind:"buffer", mode, capacity, slots: (itemId|null)[], produced, consumed, duplicates: itemId[], lost: itemId[], final}` after each buffer change (may be throttled to ≥ 20 ms apart) and once with `final:true`.
- **`dining`**: `{kind:"dining", mode, n, philosophers: [{index, threadId, name, state: "THINKING"|"HUNGRY"|"EATING", eatCount}], forks: [{index, resource:"fork-i", holder: philosopherIndex|null}]}` after every change (throttled to ≥ 20 ms apart; the latest state is always flushed within ~50 ms). Philosopher `i` (thread `philosopher-i`) uses left fork `fork-i` and right fork `fork-((i+1) mod n)`.
- **`rw`**: `{kind:"rw", mode, inside: [{threadId, name, role}], threads: [{threadId, name, role: "reader"|"writer", totalWaitMs, maxWaitMs, accesses, waiting}]}` after every enter/leave (may be throttled to ≥ 50 ms) and at the end.

## 4. Scenarios (ids, params — fixed)

Every scenario has a `mode` enum. Scenarios that loop until stopped have `durationSec` (int 5..600). Scenarios that can deadlock have `recovery` (`NONE`/`KILL_VICTIM`/`PREEMPT`, default `NONE`), read by the deadlock detector.

### `race-counter` — chapters `Bab 4`, `Bab 6`
| param | type | range | default |
|---|---|---|---|
| mode | enum | UNSAFE, MUTEX, ATOMIC | UNSAFE |
| threads | int | 1..64 | 8 |
| increments | int | 1..10000000 | 1000000 |
| injectDelay | bool | | false (Thread.yield() between read and write to widen the race window) |
| sampleEvery | int | 100..1000000 | 1000 (record SHARED_READ/WRITE or LOCK events for every k-th increment only) |

Thread names `worker-0..n-1`; resources `counter` (shared int), `mutex`. Ends by itself.

### `producer-consumer` — chapters `Bab 6`
| param | type | range | default |
|---|---|---|---|
| mode | enum | UNSAFE, BUSY_WAIT, SEMAPHORE, MONITOR | SEMAPHORE |
| producers | int | 1..8 | 2 |
| consumers | int | 1..8 | 2 |
| bufferSize | int | 1..16 | 5 |
| itemsPerProducer | int | 1..1000 | 30 |
| produceMs | int | 0..2000 | 100 |
| consumeMs | int | 0..2000 | 150 |
| durationSec | int | 5..600 | 60 |

Threads `producer-i`, `consumer-i`. Resources: `buffer`, SEMAPHORE: `empty-slots`, `full-slots`, `mutex`; MONITOR: `monitor` lock with conditions `not-full`, `not-empty`; BUSY_WAIT: `mutex`. Item ids are unique positive ints. Ends when all items are produced and consumers drained what can still be consumed, or at `durationSec`.

### `dining-philosophers` — chapters `Bab 6`, `Bab 7`
| param | type | range | default |
|---|---|---|---|
| mode | enum | NAIVE, ORDERED, WAITER, TRY_LOCK | NAIVE |
| recovery | enum | NONE, KILL_VICTIM, PREEMPT | NONE |
| philosophers | int | 2..10 | 5 |
| thinkMs | int | 0..2000 | 100 |
| eatMs | int | 0..2000 | 100 |
| forkDelayMs | int | 0..2000 | 50 (between picking up the first and second fork; makes NAIVE deadlock quickly) |
| durationSec | int | 5..600 | 60 |

Threads `philosopher-0..n-1`; locks `fork-0..n-1`; WAITER semaphore `waiter` (n-1 permits).

### `readers-writers` — chapters `Bab 6`
| param | type | range | default |
|---|---|---|---|
| mode | enum | READER_PREFERENCE, WRITER_PREFERENCE, FAIR | READER_PREFERENCE |
| readers | int | 1..10 | 5 |
| writers | int | 1..5 | 2 |
| readMs | int | 0..2000 | 300 |
| writeMs | int | 0..2000 | 200 |
| readerThinkMs | int | 0..2000 | 50 |
| writerThinkMs | int | 0..2000 | 200 |
| durationSec | int | 5..600 | 30 |

Threads `reader-i`, `writer-i`. Resource `db` (the critical section) plus whatever locks/semaphores the mode needs.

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
