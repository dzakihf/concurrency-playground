/** Generic parameter controls rendered from a ParamSchema list. */
import type { ParamControlsProps } from '@/components/contracts'
import type { ParamSchema, ParamValue } from '@/contract'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { Slider } from '@/components/ui/slider'
import { Switch } from '@/components/ui/switch'
import { ToggleGroup, ToggleGroupItem } from '@/components/ui/toggle-group'
import { cn } from '@/lib/utils'

type FieldProps = {
  p: ParamSchema
  value: ParamValue
  onChange: (name: string, value: ParamValue) => void
  disabled?: boolean
}

function IntField({ p, value, onChange, disabled }: FieldProps) {
  const min = p.min ?? 0
  const max = p.max ?? Math.max(100, Number(p.default) * 2)
  const num = Number(value)
  const clamp = (n: number) => Math.min(max, Math.max(min, Math.round(n)))
  return (
    <div className="flex items-center gap-2">
      <Slider
        aria-label={`${p.label} slider`}
        className="w-28"
        min={min}
        max={max}
        step={1}
        value={[Number.isFinite(num) ? clamp(num) : min]}
        disabled={disabled}
        onValueChange={([v]) => onChange(p.name, clamp(v))}
      />
      <Input
        id={`param-${p.name}`}
        type="number"
        className="h-7 w-20 px-1.5 text-xs md:text-xs"
        min={min}
        max={max}
        value={Number.isFinite(num) ? num : ''}
        disabled={disabled}
        onChange={(e) => {
          if (e.target.value === '') return
          const n = Number(e.target.value)
          if (Number.isFinite(n)) onChange(p.name, clamp(n))
        }}
      />
    </div>
  )
}

function EnumField({ p, value, onChange, disabled }: FieldProps) {
  const options = p.options ?? []
  if (options.length <= 4) {
    return (
      <ToggleGroup
        type="single"
        variant="outline"
        size="sm"
        spacing={0}
        value={String(value)}
        disabled={disabled}
        aria-label={p.label}
        onValueChange={(v) => v && onChange(p.name, v)}
      >
        {options.map((o) => (
          <ToggleGroupItem key={o} value={o} className="px-2 text-xs">
            {o}
          </ToggleGroupItem>
        ))}
      </ToggleGroup>
    )
  }
  return (
    <select
      id={`param-${p.name}`}
      className="h-7 rounded-md border border-input bg-background px-2 text-xs disabled:opacity-50"
      value={String(value)}
      disabled={disabled}
      onChange={(e) => onChange(p.name, e.target.value)}
    >
      {options.map((o) => (
        <option key={o} value={o}>
          {o}
        </option>
      ))}
    </select>
  )
}

function BoolField({ p, value, onChange, disabled }: FieldProps) {
  return (
    <Switch
      id={`param-${p.name}`}
      size="sm"
      checked={Boolean(value)}
      disabled={disabled}
      onCheckedChange={(v) => onChange(p.name, v)}
    />
  )
}

export function ParamControls({ schema, values, onChange, disabled, className }: ParamControlsProps) {
  return (
    <div className={cn('flex flex-wrap items-end gap-x-5 gap-y-2', className)} data-testid="param-controls">
      {schema.map((p) => {
        const value = values[p.name] ?? p.default
        const props = { p, value, onChange, disabled }
        return (
          <div key={p.name} className="flex flex-col gap-1" data-param={p.name}>
            <Label htmlFor={`param-${p.name}`} className="text-xs text-muted-foreground">
              {p.label}
            </Label>
            {p.type === 'int' && <IntField {...props} />}
            {p.type === 'enum' && <EnumField {...props} />}
            {p.type === 'bool' && <BoolField {...props} />}
          </div>
        )
      })}
    </div>
  )
}
