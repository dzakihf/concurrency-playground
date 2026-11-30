import { create } from 'zustand'

export interface RaceHistoryEntry {
  runId: string
  mode: 'UNSAFE' | 'MUTEX' | 'ATOMIC'
  threads: number | null
  increments: number | null
  expected: number
  actual: number
  lost: number
  /** epoch ms when the final metric was recorded */
  time: number
}

interface RaceHistoryState {
  entries: RaceHistoryEntry[]
  /** appends unless the runId is already recorded */
  record: (e: RaceHistoryEntry) => void
  clear: () => void
}

const KEY = 'cp.raceHistory'

function load(): RaceHistoryEntry[] {
  try {
    const raw = localStorage.getItem(KEY)
    const v = raw ? JSON.parse(raw) : []
    return Array.isArray(v) ? v : []
  } catch {
    return []
  }
}
function save(entries: RaceHistoryEntry[]) {
  try {
    localStorage.setItem(KEY, JSON.stringify(entries))
  } catch {
    /* ignore */
  }
}

export const useRaceHistory = create<RaceHistoryState>((set, get) => ({
  entries: load(),
  record: (e) => {
    if (get().entries.some((x) => x.runId === e.runId)) return
    const entries = [...get().entries, e].slice(-50)
    save(entries)
    set({ entries })
  },
  clear: () => {
    save([])
    set({ entries: [] })
  },
}))
