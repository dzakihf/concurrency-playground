/** STUB created by the lead; the owning agent replaces it (keep the export name and props). */
import type { ScenarioViewProps } from '@/components/contracts'

export function ProdConsView(props: ScenarioViewProps) {
  return (
    <div className={'rounded border border-dashed p-4 text-sm text-muted-foreground ' + (props.className ?? '')}>
      Producer-consumer view (stub)
    </div>
  )
}
