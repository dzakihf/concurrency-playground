import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import type { ParamSchema } from '@/contract'
import { ParamControls } from './ParamControls'

beforeAll(() => {
  globalThis.ResizeObserver ??= class { observe() {} unobserve() {} disconnect() {} } as unknown as typeof ResizeObserver
})
afterEach(cleanup)

const schema: ParamSchema[] = [
  { name: 'threads', type: 'int', min: 1, max: 10, default: 4, label: 'Threads' },
  { name: 'mode', type: 'enum', options: ['UNSAFE', 'MUTEX'], default: 'UNSAFE', label: 'Mode' },
  { name: 'fair', type: 'bool', default: false, label: 'Fair' },
]

describe('ParamControls', () => {
  it('renders int/enum/bool controls and reports changes', () => {
    const onChange = vi.fn()
    render(<ParamControls schema={schema} values={{ threads: 4, mode: 'UNSAFE', fair: false }} onChange={onChange} />)
    expect(screen.getByText('Threads')).toBeTruthy()

    fireEvent.change(screen.getByRole('spinbutton'), { target: { value: '7' } })
    expect(onChange).toHaveBeenLastCalledWith('threads', 7)
    fireEvent.change(screen.getByRole('spinbutton'), { target: { value: '99' } })
    expect(onChange).toHaveBeenLastCalledWith('threads', 10)

    fireEvent.click(screen.getByText('MUTEX'))
    expect(onChange).toHaveBeenLastCalledWith('mode', 'MUTEX')

    fireEvent.click(screen.getByRole('switch'))
    expect(onChange).toHaveBeenLastCalledWith('fair', true)
  })

  it('disables controls', () => {
    render(<ParamControls schema={schema} values={{}} onChange={() => {}} disabled />)
    expect((screen.getByRole('spinbutton') as HTMLInputElement).disabled).toBe(true)
    expect(screen.getByRole('switch').hasAttribute('disabled')).toBe(true)
  })
})
