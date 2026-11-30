/** STUB created by the lead; the owning agent replaces it (keep the export name and props). */
import type { EventLogProps } from '@/components/contracts'

export function EventLog(props: EventLogProps) {
  return (
    <div className={'rounded border border-dashed p-4 text-sm text-muted-foreground ' + (props.className ?? '')}>
      Event log (stub)
    </div>
  )
}
