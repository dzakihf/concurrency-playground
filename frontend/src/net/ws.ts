/**
 * WebSocket client with reconnect. The server replays everything on (re)connect, so consumers
 * must de-duplicate by seq (the store does).
 */
import type { Event } from '@/contract'

export interface RunStreamHandlers {
  onEvents: (events: Event[]) => void
  /** RUN_END received, or the socket closed for good */
  onEnd?: () => void
  onError?: (err: string) => void
}

export interface RunStream {
  close(): void
}

const MAX_ATTEMPTS = 15

export function connectRun(runId: string, handlers: RunStreamHandlers): RunStream {
  const proto = location.protocol === 'https:' ? 'wss' : 'ws'
  const url = `${proto}://${location.host}/ws/runs/${encodeURIComponent(runId)}`
  let ws: WebSocket | null = null
  let closed = false
  let finished = false
  let attempt = 0
  let timer: ReturnType<typeof setTimeout> | null = null

  const finish = () => {
    if (finished) return
    finished = true
    handlers.onEnd?.()
  }

  const open = () => {
    if (closed || finished) return
    const sock = new WebSocket(url)
    ws = sock
    sock.onopen = () => { attempt = 0 }
    sock.onmessage = (m) => {
      if (closed) return
      let batch: { events?: Event[] }
      try { batch = JSON.parse(m.data as string) } catch { return }
      const events = batch.events ?? []
      if (events.length) handlers.onEvents(events)
      if (events.some((e) => e.type === 'RUN_END')) {
        finish()
        try { sock.close(1000) } catch { /* ignore */ }
      }
    }
    sock.onerror = () => { /* onclose follows and decides */ }
    sock.onclose = (ev) => {
      if (ws === sock) ws = null
      if (closed || finished) return
      if (ev.code === 4404) {
        finished = true
        handlers.onError?.('unknown run')
        return
      }
      if (ev.code === 4429) {
        finished = true
        handlers.onError?.('server busy: too many viewers, try again later')
        return
      }
      if (ev.code === 1000) { finish(); return }
      if (attempt >= MAX_ATTEMPTS) {
        finished = true
        handlers.onError?.('connection lost')
        return
      }
      const delay = Math.min(250 * 2 ** attempt, 5000)
      attempt++
      timer = setTimeout(open, delay)
    }
  }

  open()
  return {
    close() {
      closed = true
      if (timer) clearTimeout(timer)
      timer = null
      try { ws?.close() } catch { /* ignore */ }
    },
  }
}
