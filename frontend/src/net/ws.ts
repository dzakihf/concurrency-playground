/**
 * WebSocket client. STUB created by the lead; D1 owns and implements this file (keep the signature).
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

/** Connects to /ws/runs/{runId}. The real implementation reconnects and de-duplicates by seq. */
export function connectRun(runId: string, handlers: RunStreamHandlers): RunStream {
  const proto = location.protocol === 'https:' ? 'wss' : 'ws'
  const ws = new WebSocket(`${proto}://${location.host}/ws/runs/${encodeURIComponent(runId)}`)
  ws.onmessage = (m) => {
    const batch = JSON.parse(m.data as string) as { events: Event[] }
    handlers.onEvents(batch.events)
    if (batch.events.some((e) => e.type === 'RUN_END')) handlers.onEnd?.()
  }
  ws.onerror = () => handlers.onError?.('websocket error')
  return { close: () => ws.close() }
}
