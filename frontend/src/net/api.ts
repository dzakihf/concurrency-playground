/**
 * REST client. STUB created by the lead; D1 owns and implements this file (keep the signatures).
 * All functions throw an Error with the server's {error} message on non-2xx.
 */
import type { BankersRequest, BankersResponse, ParamValue, ScenarioInfo, StartRunResponse } from '@/contract'

async function request<T>(method: string, url: string, body?: unknown): Promise<T> {
  const res = await fetch(url, {
    method,
    headers: body === undefined ? undefined : { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  const text = await res.text()
  const json = text ? JSON.parse(text) : undefined
  if (!res.ok) throw new Error(json?.error ?? `${res.status} ${res.statusText}`)
  return json as T
}

export function fetchScenarios(): Promise<ScenarioInfo[]> {
  return request('GET', '/api/scenarios')
}

export function startRun(scenarioId: string, params: Record<string, ParamValue>): Promise<StartRunResponse> {
  return request('POST', '/api/runs', { scenarioId, params })
}

export function stopRun(runId: string): Promise<void> {
  return request('POST', `/api/runs/${encodeURIComponent(runId)}/stop`)
}

export function setRunSpeed(runId: string, scale: number): Promise<void> {
  return request('POST', `/api/runs/${encodeURIComponent(runId)}/speed`, { scale })
}

export function postBankers(req: BankersRequest): Promise<BankersResponse> {
  return request('POST', '/api/bankers', req)
}
