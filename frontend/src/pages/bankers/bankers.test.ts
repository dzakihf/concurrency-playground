import { describe, expect, it } from 'vitest'
import { PRESETS, computeNeed, runBankers, validateInput } from './bankers'

const safe = PRESETS[0].request
const unsafe = PRESETS[1].request

describe('runBankers', () => {
  it('finds the textbook safe sequence', () => {
    const r = runBankers(safe)
    expect(r.safe).toBe(true)
    expect(r.sequence).toEqual([1, 3, 4, 0, 2])
    expect(r.need).toEqual([[7, 4, 3], [1, 2, 2], [6, 0, 0], [0, 1, 1], [4, 3, 1]])
    expect(r.steps[0]).toMatchObject({ index: 0, process: 0, granted: false, workBefore: [3, 3, 2], workAfter: [3, 3, 2] })
    expect(r.steps[1]).toMatchObject({ process: 1, granted: true, workAfter: [5, 3, 2] })
    expect(r.steps.at(-1)!.finish.every(Boolean)).toBe(true)
  })

  it('detects the textbook unsafe state', () => {
    const r = runBankers(unsafe)
    expect(r.safe).toBe(false)
    expect(r.sequence).toEqual([])
    expect(r.steps).toHaveLength(5)
    expect(r.steps.every((s) => !s.granted)).toBe(true)
  })
})

describe('validateInput', () => {
  it('accepts presets', () => {
    expect(validateInput(safe)).toEqual([])
    expect(validateInput(unsafe)).toEqual([])
  })
  it('flags allocation > max, negatives and NaN', () => {
    expect(validateInput({ available: [0], max: [[1]], allocation: [[2]] })).toHaveLength(1)
    expect(validateInput({ available: [-1], max: [[1]], allocation: [[0]] })).toHaveLength(1)
    expect(validateInput({ available: [0], max: [[Number.NaN]], allocation: [[0]] }).length).toBeGreaterThan(0)
  })
  it('computeNeed subtracts', () => {
    expect(computeNeed([[3, 2]], [[1, 2]])).toEqual([[2, 0]])
  })
})
