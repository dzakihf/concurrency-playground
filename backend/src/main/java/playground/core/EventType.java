package playground.core;

/** Every kind of event a run can produce. See /contract/events.md for the payload of each type. */
public enum EventType {
    RUN_START, RUN_END,
    THREAD_START, THREAD_END,
    STATE,
    LOCK_REQUEST, LOCK_ACQUIRED, LOCK_RELEASED,
    SEM_WAIT, SEM_ACQUIRED, SEM_RELEASE,
    COND_WAIT, COND_WAKE, COND_SIGNAL,
    SHARED_READ, SHARED_WRITE,
    METRIC,
    DEADLOCK_DETECTED, DEADLOCK_RECOVERED,
    LOG
}
