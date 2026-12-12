import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { connectRun } from './ws'

class FakeWS {
  static instances: FakeWS[] = []
  onopen: (() => void) | null = null
  onmessage: ((m: { data: string }) => void) | null = null
  onclose: ((e: { code: number }) => void) | null = null
  onerror: (() => void) | null = null
  closed = false
  url: string
  constructor(url: string) { this.url = url; FakeWS.instances.push(this) }
  close() { this.closed = true }
}

const ev = (seq: number, type = 'LOG') => ({ seq, t: seq, type })

describe('connectRun', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    FakeWS.instances = []
    vi.stubGlobal('WebSocket', FakeWS)
  })
  afterEach(() => {
    vi.useRealTimers()
    vi.unstubAllGlobals()
  })

  it('reconnects with backoff after abnormal close, delivers frames, ends on RUN_END', () => {
    const onEvents = vi.fn()
    const onEnd = vi.fn()
    connectRun('r1', { onEvents, onEnd })
    const a = FakeWS.instances[0]
    expect(a.url).toContain('/ws/runs/r1')
    a.onmessage!({ data: JSON.stringify({ events: [ev(1)] }) })
    expect(onEvents).toHaveBeenCalledTimes(1)
    a.onclose!({ code: 1006 })
    expect(FakeWS.instances).toHaveLength(1)
    vi.advanceTimersByTime(260)
    expect(FakeWS.instances).toHaveLength(2)
    const b = FakeWS.instances[1]
    b.onmessage!({ data: JSON.stringify({ events: [ev(1), ev(2, 'RUN_END')] }) })
    expect(onEnd).toHaveBeenCalledTimes(1)
    b.onclose!({ code: 1000 })
    vi.advanceTimersByTime(10000)
    expect(FakeWS.instances).toHaveLength(2)
    expect(onEnd).toHaveBeenCalledTimes(1)
  })

  it('4404 reports an error and does not reconnect; 1000 ends', () => {
    const onError = vi.fn()
    connectRun('nope', { onEvents: vi.fn(), onError })
    FakeWS.instances[0].onclose!({ code: 4404 })
    vi.advanceTimersByTime(10000)
    expect(onError).toHaveBeenCalledWith('unknown run')
    expect(FakeWS.instances).toHaveLength(1)

    const onEnd = vi.fn()
    connectRun('ok', { onEvents: vi.fn(), onEnd })
    FakeWS.instances[1].onclose!({ code: 1000 })
    expect(onEnd).toHaveBeenCalledTimes(1)
  })

  it('4429 (too many viewers) reports busy and does not reconnect', () => {
    const onError = vi.fn()
    connectRun('r', { onEvents: vi.fn(), onError })
    FakeWS.instances[0].onclose!({ code: 4429 })
    vi.advanceTimersByTime(10000)
    expect(onError).toHaveBeenCalledWith('server busy: too many viewers, try again later')
    expect(FakeWS.instances).toHaveLength(1)
  })

  it('close() stops reconnecting', () => {
    const s = connectRun('r', { onEvents: vi.fn() })
    FakeWS.instances[0].onclose!({ code: 1006 })
    s.close()
    vi.advanceTimersByTime(10000)
    expect(FakeWS.instances).toHaveLength(1)
  })
})
