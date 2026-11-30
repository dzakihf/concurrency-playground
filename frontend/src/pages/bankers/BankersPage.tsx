import { useEffect, useMemo, useState } from 'react'
import { ChevronLeft, ChevronRight, Pause, Play, RotateCcw, ShieldAlert, ShieldCheck } from 'lucide-react'
import type { BankersRequest, BankersResponse } from '@/contract'
import { postBankers } from '@/net/api'
import { cn } from '@/lib/utils'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { MAX_PROCESSES, MAX_RESOURCES, PRESETS, computeNeed, runBankers, validateInput } from './bankers'

type Grid = number[][]
const EMPTY = Number.NaN

const resize = (g: Grid, n: number, m: number): Grid =>
  Array.from({ length: n }, (_, i) => Array.from({ length: m }, (_, j) => g[i]?.[j] ?? 0))

const isBad = (v: number) => !Number.isInteger(v) || v < 0
const fmt = (v: number[]) => `(${v.join(', ')})`
const pname = (i: number) => `P${i}`
const resName = (j: number) => String.fromCharCode(65 + j)

const RED_TEXT = 'text-red-600 dark:text-red-400'
const GREEN_TEXT = 'text-green-600 dark:text-green-400'

function NumCell({ value, onChange, invalid, label }: {
  value: number
  onChange: (v: number) => void
  invalid?: boolean
  label: string
}) {
  return (
    <Input
      type="number"
      min={0}
      step={1}
      aria-label={label}
      aria-invalid={invalid || undefined}
      value={Number.isNaN(value) ? '' : value}
      onChange={(e) => onChange(e.target.value === '' ? EMPTY : Number(e.target.value))}
      className={cn('h-8 w-16 px-2 text-center tabular-nums', invalid && cn('border-red-500 bg-red-500/10', RED_TEXT))}
    />
  )
}

function MatrixHeader({ m }: { m: number }) {
  return (
    <div className="mb-1 flex items-center">
      <span className="w-7 pr-2" />
      <div className="flex gap-1">
        {Array.from({ length: m }, (_, j) => (
          <span key={j} className="w-16 text-center text-xs text-muted-foreground">{resName(j)}</span>
        ))}
      </div>
    </div>
  )
}

export function BankersPage() {
  const [n, setN] = useState(5)
  const [m, setM] = useState(3)
  const [available, setAvailable] = useState<number[]>(PRESETS[0].request.available)
  const [max, setMax] = useState<Grid>(PRESETS[0].request.max)
  const [alloc, setAlloc] = useState<Grid>(PRESETS[0].request.allocation)

  const [result, setResult] = useState<BankersResponse | null>(null)
  const [local, setLocal] = useState(false)
  const [running, setRunning] = useState(false)
  const [step, setStep] = useState(0)
  const [playing, setPlaying] = useState(false)

  const request: BankersRequest = useMemo(() => ({ available, max, allocation: alloc }), [available, max, alloc])
  const errors = useMemo(() => validateInput(request), [request])
  const need = useMemo(() => computeNeed(max, alloc), [max, alloc])

  const invalidate = () => { setResult(null); setPlaying(false); setStep(0) }

  const setDims = (nn: number, mm: number) => {
    const rows = Math.min(MAX_PROCESSES, Math.max(1, nn || 1))
    const cols = Math.min(MAX_RESOURCES, Math.max(1, mm || 1))
    setN(rows)
    setM(cols)
    setAvailable((a) => resize([a], 1, cols)[0])
    setMax((g) => resize(g, rows, cols))
    setAlloc((g) => resize(g, rows, cols))
    invalidate()
  }

  const loadPreset = (id: string) => {
    const p = PRESETS.find((x) => x.id === id)!.request
    setN(p.max.length)
    setM(p.available.length)
    setAvailable(p.available)
    setMax(p.max)
    setAlloc(p.allocation)
    invalidate()
  }

  const setCell = (setter: typeof setMax) => (i: number, j: number, v: number) => {
    setter((g) => g.map((row, r) => (r === i ? row.map((c, k) => (k === j ? v : c)) : row)))
    invalidate()
  }

  const run = async () => {
    setRunning(true)
    setPlaying(false)
    let res: BankersResponse
    let usedLocal = false
    try {
      res = await postBankers(request)
    } catch {
      // Backend unreachable (or rejected): fall back to the identical local algorithm.
      res = runBankers(request)
      usedLocal = true
    }
    setResult(res)
    setLocal(usedLocal)
    setStep(0)
    setRunning(false)
  }

  const total = result?.steps.length ?? 0
  const atEnd = step >= total - 1

  useEffect(() => {
    if (!playing) return
    if (atEnd) { setPlaying(false); return }
    const t = setTimeout(() => setStep((s) => s + 1), 900)
    return () => clearTimeout(t)
  }, [playing, step, atEnd])

  const cur = result && total > 0 ? result.steps[Math.min(step, total - 1)] : null
  const done = !!result && atEnd
  const stuck = result && !result.safe && cur
    ? cur.finish.map((f, i) => (f ? -1 : i)).filter((i) => i >= 0)
    : []

  const cellInvalid = (i: number, j: number) =>
    isBad(max[i][j]) || isBad(alloc[i][j]) || alloc[i][j] > max[i][j]

  return (
    <div className="mx-auto flex max-w-6xl flex-col gap-4 p-4">
      <Card>
        <CardHeader>
          <CardTitle>Banker's algorithm (deadlock avoidance)</CardTitle>
          <CardDescription>Bab 7 — Deadlocks</CardDescription>
        </CardHeader>
        <CardContent className="text-sm leading-relaxed text-muted-foreground">
          A state is <b>safe</b> if there is some order in which every process can obtain its remaining
          <i> Need</i> (= Max − Allocation), finish, and release everything it holds. The Banker's algorithm only
          grants a request if the resulting state is still safe. An <b>unsafe</b> state is not yet a deadlock — it
          only means a deadlock is <i>possible</i>, so the system refuses to enter it.
        </CardContent>
      </Card>

      <Card>
        <CardHeader>
          <CardTitle>Input state</CardTitle>
          <div className="flex flex-wrap items-end gap-4 pt-2">
            <div className="flex flex-col gap-1">
              <Label htmlFor="bk-n">Processes (1–{MAX_PROCESSES})</Label>
              <Input id="bk-n" type="number" min={1} max={MAX_PROCESSES} className="h-8 w-20"
                value={n} onChange={(e) => setDims(Number(e.target.value), m)} />
            </div>
            <div className="flex flex-col gap-1">
              <Label htmlFor="bk-m">Resource types (1–{MAX_RESOURCES})</Label>
              <Input id="bk-m" type="number" min={1} max={MAX_RESOURCES} className="h-8 w-20"
                value={m} onChange={(e) => setDims(n, Number(e.target.value))} />
            </div>
            <div className="flex flex-wrap gap-2">
              {PRESETS.map((p) => (
                <Button key={p.id} variant="outline" size="sm" onClick={() => loadPreset(p.id)}>{p.label}</Button>
              ))}
            </div>
          </div>
        </CardHeader>
        <CardContent className="flex flex-col gap-4">
          <div>
            <div className="mb-1 text-sm font-medium">Available</div>
            <div className="flex gap-1">
              {available.map((v, j) => (
                <div key={j} className="flex flex-col items-center gap-1">
                  <span className="text-xs text-muted-foreground">{resName(j)}</span>
                  <NumCell value={v} label={`Available ${resName(j)}`} invalid={isBad(v)}
                    onChange={(x) => { setAvailable((a) => a.map((c, k) => (k === j ? x : c))); invalidate() }} />
                </div>
              ))}
            </div>
          </div>

          <div className="flex flex-wrap gap-x-8 gap-y-4">
            {([
              ['Allocation', alloc, setCell(setAlloc)],
              ['Max', max, setCell(setMax)],
            ] as const).map(([title, grid, set]) => (
              <div key={title}>
                <div className="mb-1 text-sm font-medium">{title}</div>
                <MatrixHeader m={m} />
                {grid.map((row, i) => (
                  <div key={i} className="mb-1 flex items-center">
                    <span className="w-7 pr-2 text-sm font-medium text-muted-foreground">{pname(i)}</span>
                    <div className="flex gap-1">
                      {row.map((v, j) => (
                        <NumCell key={j} value={v} label={`${title} ${pname(i)} ${resName(j)}`}
                          invalid={cellInvalid(i, j)} onChange={(x) => set(i, j, x)} />
                      ))}
                    </div>
                  </div>
                ))}
              </div>
            ))}
            <div>
              <div className="mb-1 text-sm font-medium">Need = Max − Allocation</div>
              <MatrixHeader m={m} />
              {need.map((row, i) => (
                <div key={i} className="mb-1 flex items-center">
                  <span className="w-7 pr-2 text-sm font-medium text-muted-foreground">{pname(i)}</span>
                  <div className="flex gap-1">
                    {row.map((v, j) => (
                      <div key={j} data-testid={`need-${i}-${j}`}
                        className={cn('flex h-8 w-16 items-center justify-center rounded-md border bg-muted/40 text-sm tabular-nums',
                          cellInvalid(i, j) && cn('border-red-500 bg-red-500/10', RED_TEXT))}>
                        {Number.isNaN(v) ? '–' : v}
                      </div>
                    ))}
                  </div>
                </div>
              ))}
            </div>
          </div>

          {errors.length > 0 && (
            <ul role="alert" className={cn('list-disc pl-5 text-sm', RED_TEXT)}>
              {errors.map((e) => <li key={e}>{e}</li>)}
            </ul>
          )}
          <div>
            <Button onClick={run} disabled={errors.length > 0 || running}>
              <Play /> Run safety algorithm
            </Button>
          </div>
        </CardContent>
      </Card>

      {result && cur && (
        <Card>
          <CardHeader>
            <div className="flex flex-wrap items-center gap-2">
              <CardTitle>Safety algorithm — step {step + 1} of {total}</CardTitle>
              {local && <Badge variant="secondary">computed locally</Badge>}
            </div>
            <div className="flex flex-wrap gap-2 pt-2">
              <Button size="sm" variant="outline" disabled={step <= 0}
                onClick={() => { setPlaying(false); setStep((s) => Math.max(0, s - 1)) }}>
                <ChevronLeft /> Prev
              </Button>
              <Button size="sm" variant="outline" disabled={atEnd}
                onClick={() => { setPlaying(false); setStep((s) => Math.min(total - 1, s + 1)) }}>
                Next <ChevronRight />
              </Button>
              <Button size="sm" variant="outline" disabled={atEnd && !playing}
                onClick={() => setPlaying((p) => !p)}>
                {playing ? <><Pause /> Pause</> : <><Play /> Play</>}
              </Button>
              <Button size="sm" variant="outline" onClick={() => { setPlaying(false); setStep(0) }}>
                <RotateCcw /> Reset
              </Button>
            </div>
          </CardHeader>
          <CardContent className="flex flex-col gap-4">
            <div className="rounded-lg border p-3 text-sm" data-testid="step-detail">
              <div className="mb-2 font-medium">
                Check {pname(cur.process)}: Need {fmt(cur.need)} ≤ Work {fmt(cur.workBefore)} ?{' '}
                <span className={cur.granted ? GREEN_TEXT : RED_TEXT}>
                  {cur.granted ? 'yes — can finish' : 'no — skip for now'}
                </span>
              </div>
              <div className="mb-2 flex flex-wrap gap-2">
                {cur.need.map((v, j) => {
                  const okRes = v <= cur.workBefore[j]
                  return (
                    <span key={j} data-testid={`cmp-${j}`} data-ok={okRes}
                      className={cn('rounded-md border px-2 py-1 tabular-nums',
                        okRes ? 'border-green-500/50 bg-green-500/10 text-green-700 dark:text-green-400'
                          : 'border-red-500/50 bg-red-500/10 text-red-700 dark:text-red-400')}>
                      {resName(j)}: {v} {okRes ? '≤' : '>'} {cur.workBefore[j]}
                    </span>
                  )
                })}
              </div>
              <div className="tabular-nums">
                Work: {fmt(cur.workBefore)} → {fmt(cur.workAfter)}
                {cur.granted && <span className="text-muted-foreground"> (+ Allocation of {pname(cur.process)})</span>}
              </div>
              <div className="mt-1 flex flex-wrap items-center gap-1">
                Finish:
                {cur.finish.map((f, i) => (
                  <Badge key={i} variant={f ? 'default' : 'outline'}>{pname(i)} {f ? 'T' : 'F'}</Badge>
                ))}
              </div>
            </div>

            <ol className="flex flex-col gap-1 text-sm" aria-label="Steps">
              {result.steps.map((s, k) => (
                <li key={k}>
                  <button type="button" onClick={() => { setPlaying(false); setStep(k) }}
                    className={cn('flex w-full flex-wrap items-center gap-2 rounded-md border px-2 py-1 text-left tabular-nums hover:bg-muted',
                      k === step && 'border-primary bg-muted font-medium', k > step && 'opacity-50')}>
                    <span className="w-6 text-muted-foreground">{k + 1}.</span>
                    <span className="w-8">{pname(s.process)}</span>
                    <span>Need {fmt(s.need)} vs Work {fmt(s.workBefore)}</span>
                    <Badge variant={s.granted ? 'default' : 'destructive'}>{s.granted ? 'granted' : 'not granted'}</Badge>
                  </button>
                </li>
              ))}
            </ol>

            {done && (
              <div data-testid="verdict" role="status"
                className={cn('flex items-start gap-3 rounded-lg border p-4',
                  result.safe ? 'border-green-500/50 bg-green-500/10' : 'border-red-500/50 bg-red-500/10')}>
                {result.safe
                  ? <ShieldCheck className={cn('mt-0.5', GREEN_TEXT)} />
                  : <ShieldAlert className={cn('mt-0.5', RED_TEXT)} />}
                <div className="text-sm">
                  {result.safe ? (
                    <div className="font-semibold">SAFE — sequence ⟨{result.sequence.map(pname).join(', ')}⟩</div>
                  ) : (
                    <>
                      <div className="font-semibold">UNSAFE — processes {stuck.map(pname).join(', ')} can never finish</div>
                      <div className="text-muted-foreground">
                        Partial sequence: ⟨{result.sequence.map(pname).join(', ')}⟩. This is not a deadlock yet, but one may occur.
                      </div>
                    </>
                  )}
                </div>
              </div>
            )}
          </CardContent>
        </Card>
      )}
    </div>
  )
}
