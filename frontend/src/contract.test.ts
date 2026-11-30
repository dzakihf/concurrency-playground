import { describe, expect, it } from 'vitest'
import { EVENT_TYPES, THREAD_STATES } from './contract'

describe('contract', () => {
  it('lists every event type and state of events.md', () => {
    expect(EVENT_TYPES).toHaveLength(20)
    expect(THREAD_STATES).toEqual(['RUNNING', 'BLOCKED', 'WAITING', 'SLEEPING', 'TERMINATED'])
  })
})
