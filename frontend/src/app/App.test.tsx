import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import type { ScenarioInfo } from '@/contract'
import { TooltipProvider } from '@/components/ui/tooltip'
import { usePlaygroundStore } from '@/store'
import { App } from './App'

const scenarios: ScenarioInfo[] = [
  { id: 'dining-philosophers', name: 'Dining philosophers', description: 'Forks', chapters: ['Bab 7'], params: [
    { name: 'philosophers', type: 'int', min: 2, max: 10, default: 5, label: 'Philosophers' },
  ] },
]

beforeAll(() => {
  globalThis.ResizeObserver ??= class { observe() {} unobserve() {} disconnect() {} } as unknown as typeof ResizeObserver
})
beforeEach(() => {
  usePlaygroundStore.setState({
    scenarios, scenariosLoaded: true, selectedScenarioId: 'dining-philosophers', params: { philosophers: 5 },
    loadScenarios: vi.fn(async () => {}), loadFixture: vi.fn(async () => {}),
  })
})
afterEach(cleanup)

const renderApp = () => render(<TooltipProvider><App /></TooltipProvider>)

describe('App', () => {
  it('renders the dining philosophers scenario and controls, with no other tabs', () => {
    renderApp()
    expect(screen.getByRole('heading', { name: 'Dining philosophers' })).toBeTruthy()
    expect(screen.getByText('Bab 7')).toBeTruthy()
    expect(screen.getByRole('button', { name: /start/i })).toBeTruthy()
    expect((screen.getByRole('button', { name: /stop/i }) as HTMLButtonElement).disabled).toBe(true)
    expect(screen.getByTestId('event-log')).toBeTruthy()
    expect(screen.queryByRole('navigation', { name: 'Scenarios' })).toBeNull()
    expect(screen.queryByText(/Banker's/)).toBeNull()
  })
})
