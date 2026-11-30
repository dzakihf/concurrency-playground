/**
 * Local implementation of the Banker's safety algorithm. It mirrors the backend
 * (POST /api/bankers): processes are scanned 0..n-1 repeatedly, one BankersStep is
 * produced per check (failed checks included, finished processes are skipped), and
 * scanning stops when everything has finished or a full pass grants nothing.
 */
import type { BankersRequest, BankersResponse, BankersStep } from '@/contract'

export const MAX_PROCESSES = 10
export const MAX_RESOURCES = 6

export function computeNeed(max: number[][], allocation: number[][]): number[][] {
  return max.map((row, i) => row.map((v, j) => v - (allocation[i]?.[j] ?? 0)))
}

export function runBankers(req: BankersRequest): BankersResponse {
  const { available, max, allocation } = req
  const n = max.length
  const need = computeNeed(max, allocation)
  let work = [...available]
  const finish: boolean[] = Array(n).fill(false)
  const sequence: number[] = []
  const steps: BankersStep[] = []

  let progress = true
  while (progress && finish.some((f) => !f)) {
    progress = false
    for (let i = 0; i < n; i++) {
      if (finish[i]) continue
      const workBefore = [...work]
      const granted = need[i].every((v, j) => v <= workBefore[j])
      if (granted) {
        work = workBefore.map((w, j) => w + allocation[i][j])
        finish[i] = true
        sequence.push(i)
        progress = true
      }
      steps.push({
        index: steps.length,
        process: i,
        need: [...need[i]],
        workBefore,
        granted,
        workAfter: [...work],
        finish: [...finish],
      })
    }
  }
  return { safe: finish.every(Boolean), sequence, need, steps }
}

/** Returns a list of human-readable problems; empty means the input is valid. */
export function validateInput(req: BankersRequest): string[] {
  const errors: string[] = []
  const ok = (v: number) => Number.isInteger(v) && v >= 0
  if (!req.available.every(ok)) errors.push('Available must contain non-negative integers.')
  if (!req.max.every((r) => r.every(ok))) errors.push('Max must contain non-negative integers.')
  if (!req.allocation.every((r) => r.every(ok))) errors.push('Allocation must contain non-negative integers.')
  const over = req.max.some((r, i) =>
    r.some((v, j) => ok(v) && ok(req.allocation[i]?.[j]) && req.allocation[i][j] > v),
  )
  if (over) errors.push('Allocation cannot exceed Max (Need would be negative).')
  return errors
}

export interface Preset {
  id: string
  label: string
  request: BankersRequest
}

const TEXTBOOK_MAX = [[7, 5, 3], [3, 2, 2], [9, 0, 2], [2, 2, 2], [4, 3, 3]]

export const PRESETS: Preset[] = [
  {
    id: 'safe',
    label: 'Textbook safe',
    request: {
      available: [3, 3, 2],
      max: TEXTBOOK_MAX,
      allocation: [[0, 1, 0], [2, 0, 0], [3, 0, 2], [2, 1, 1], [0, 0, 2]],
    },
  },
  {
    // Textbook state after granting P1 (1,0,2) and then P0 (0,2,0): no process can proceed.
    id: 'unsafe',
    label: 'Textbook unsafe',
    request: {
      available: [2, 1, 0],
      max: TEXTBOOK_MAX,
      allocation: [[0, 3, 0], [3, 0, 2], [3, 0, 2], [2, 1, 1], [0, 0, 2]],
    },
  },
]
