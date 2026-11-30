import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import type { BankersResponse } from '@/contract'
import { postBankers } from '@/net/api'
import { BankersPage } from './BankersPage'
import { PRESETS, runBankers } from './bankers'

vi.mock('@/net/api', () => ({ postBankers: vi.fn() }))
const mockPost = vi.mocked(postBankers)

afterEach(() => {
  cleanup()
  mockPost.mockReset()
})

const runBtn = () => screen.getByRole('button', { name: /run safety algorithm/i })

async function stepToEnd() {
  for (let i = 0; i < 30; i++) {
    const next = screen.getByRole('button', { name: /next/i }) as HTMLButtonElement
    if (next.disabled) break
    fireEvent.click(next)
  }
}

describe('BankersPage', () => {
  it('renders matrices with computed Need', () => {
    render(<BankersPage />)
    expect(screen.getByText(/Need = Max/)).toBeTruthy()
    expect(screen.getByTestId('need-0-0').textContent).toBe('7')
    expect((runBtn() as HTMLButtonElement).disabled).toBe(false)
  })

  it('disables Run when allocation exceeds max', () => {
    render(<BankersPage />)
    fireEvent.change(screen.getByLabelText('Allocation P0 A'), { target: { value: '9' } })
    expect((runBtn() as HTMLButtonElement).disabled).toBe(true)
    expect(screen.getByRole('alert').textContent).toMatch(/cannot exceed/i)
  })

  it('shows the verdict from the backend response', async () => {
    const res: BankersResponse = runBankers(PRESETS[0].request)
    mockPost.mockResolvedValue(res)
    render(<BankersPage />)
    fireEvent.click(runBtn())
    await screen.findByTestId('step-detail')
    expect(screen.queryByText('computed locally')).toBeNull()
    await stepToEnd()
    expect(screen.getByTestId('verdict').textContent).toMatch(/SAFE — sequence ⟨P1, P3, P4, P0, P2⟩/)
  })

  it('falls back to local computation when the request fails', async () => {
    mockPost.mockRejectedValue(new Error('fetch failed'))
    render(<BankersPage />)
    fireEvent.click(screen.getByRole('button', { name: 'Textbook unsafe' }))
    fireEvent.click(runBtn())
    await waitFor(() => expect(screen.getByText('computed locally')).toBeTruthy())
    await stepToEnd()
    expect(screen.getByTestId('verdict').textContent).toMatch(/UNSAFE — processes P0, P1, P2, P3, P4 can never finish/)
  })
})
