import { describe, expect, it } from 'vitest'
import type { Event } from '@/contract'
import { MarkerIndex } from './markers'

const ev = (seq: number, t: number): Event => ({
  seq, t, runId: 'r', threadId: 1, threadName: 'w', type: 'LOCK_ACQUIRED', resource: 'm', state: null, data: {},
})

describe('MarkerIndex with out-of-order inserts', () => {
  it('rebuilds when an event is spliced into the middle of the array', () => {
    const events = [ev(1, 10), ev(3, 30)]
    const idx = new MarkerIndex()
    idx.sync(events)
    events.splice(1, 0, ev(2, 20)) // what the store does for a late, out-of-order event
    idx.sync(events)
    expect(idx.threadMarkers(1).map((e) => e.seq)).toEqual([1, 2, 3])
  })
})
