import { act, cleanup, render, screen } from '@testing-library/react'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import type { ScenarioInfo } from '@/contract'
import { TooltipProvider } from '@/components/ui/tooltip'
import { usePlaygroundStore } from '@/store'
import { App } from './App'

const scenarios: ScenarioInfo[] = [
  { id: 'race-counter', name: 'Race counter', description: 'Lost updates', chapters: ['Ch 6'], params: [
    { name: 'threads', type: 'int', min: 1, max: 8, default: 2, label: 'Threads' },
  ] },
  { id: 'dining-philosophers', name: 'Dining philosophers', description: 'Forks', chapters: ['Ch 7'], params: [] },
]

beforeAll(() => {
  globalThis.ResizeObserver ??= class { observe() {} unobserve() {} disconnect() {} } as unknown as typeof ResizeObserver
})
beforeEach(() => {
  window.location.hash = ''
  usePlaygroundStore.setState({
    scenarios, scenariosLoaded: true, selectedScenarioId: 'race-counter', params: { threads: 2 },
    loadScenarios: vi.fn(async () => {}), loadFixture: vi.fn(async () => {}),
  })
})
afterEach(cleanup)

const renderApp = () => render(<TooltipProvider><App /></TooltipProvider>)

describe('App', () => {
  it('renders scenarios and controls', () => {
    renderApp()
    expect(screen.getAllByText('Race counter').length).toBeGreaterThan(0)
    expect(screen.getByText('Dining philosophers')).toBeTruthy()
    expect(screen.getByRole('button', { name: /start/i })).toBeTruthy()
    expect((screen.getByRole('button', { name: /stop/i }) as HTMLButtonElement).disabled).toBe(true)
    expect(screen.getByTestId('event-log')).toBeTruthy()
  })

  it("switches to the Banker's route on hash change", () => {
    renderApp()
    expect(screen.queryByText(/Banker's algorithm \(deadlock avoidance\)/)).toBeNull()
    act(() => {
      window.location.hash = '#/bankers'
      window.dispatchEvent(new HashChangeEvent('hashchange'))
    })
    expect(screen.getByText(/Banker's algorithm \(deadlock avoidance\)/)).toBeTruthy()
    expect(screen.queryByTestId('event-log')).toBeNull()
  })
})
