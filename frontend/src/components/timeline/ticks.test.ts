import { describe, expect, it } from 'vitest'
import { generateTicks } from './ticks'

describe('generateTicks labels', () => {
  it('keeps neighbouring labels distinct when a sub-second step is shown at t > 1 s', () => {
    const ticks = generateTicks({ t0: 8.0e9, t1: 8.9e9 }, 900)
    const labels = ticks.map((t) => t.label)
    expect(new Set(labels).size).toBe(labels.length)
    expect(labels[0]).toMatch(/^8(\.\d+)? s$/)
  })
})
