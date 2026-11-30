/** Lazy fixture loading (frontend/fixtures/*.json) and the replay player. */
import type { Event, FixtureFile, ScenarioInfo } from '@/contract'

const fixtureModules = import.meta.glob('/fixtures/*.json', { import: 'default' }) as Record<string, () => Promise<unknown>>

export function getFixtureNameFromUrl(): string | null {
  try {
    return new URLSearchParams(location.search).get('fixture') || null
  } catch {
    return null
  }
}

async function loadJson<T>(name: string): Promise<T | null> {
  const loader = fixtureModules[`/fixtures/${name}.json`]
  if (!loader) return null
  try {
    return (await loader()) as T
  } catch {
    return null
  }
}

export function loadFixtureFile(name: string): Promise<FixtureFile | null> {
  return loadJson<FixtureFile>(name)
}

export function loadFixtureScenarios(): Promise<ScenarioInfo[] | null> {
  return loadJson<ScenarioInfo[]>('scenarios')
}

/** Replays events at real `t` timing; speed = delay multiplier (2 = twice as slow). */
export class Replayer {
  private idx = 0
  /** replayed fixture time in ns */
  private vt = 0
  private lastNow = 0
  private timer: ReturnType<typeof setTimeout> | null = null
  private running = false
  private events: Event[]
  private speed: number
  private emit: (batch: Event[]) => void
  private onDone: () => void

  constructor(events: Event[], speed: number, emit: (batch: Event[]) => void, onDone: () => void) {
    this.events = events
    this.speed = speed
    this.emit = emit
    this.onDone = onDone
  }

  start() {
    this.stop()
    this.idx = 0
    this.vt = 0
    this.running = true
    this.lastNow = Date.now()
    this.tick(true)
  }

  stop() {
    this.running = false
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
  }

  setSpeed(speed: number) {
    if (this.running) this.advance()
    this.speed = speed
    if (this.running) this.tick(false)
  }

  private advance() {
    const now = Date.now()
    this.vt += ((now - this.lastNow) / this.speed) * 1e6
    this.lastNow = now
  }

  private tick(first: boolean) {
    if (!this.running) return
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
    if (!first) this.advance()
    const due: Event[] = []
    while (this.idx < this.events.length && this.events[this.idx].t <= this.vt) due.push(this.events[this.idx++])
    if (due.length) this.emit(due)
    if (!this.running) return
    if (this.idx >= this.events.length) {
      this.running = false
      this.onDone()
      return
    }
    const waitMs = ((this.events[this.idx].t - this.vt) / 1e6) * this.speed
    this.timer = setTimeout(() => this.tick(false), Math.min(50, Math.max(1, Math.ceil(waitMs))))
  }
}
