/** STUB created by the lead; E1 replaces it (keep the export name). */
import { useEffect } from 'react'
import { usePlaygroundStore } from '@/store'

export function App() {
  const scenarios = usePlaygroundStore((s) => s.scenarios)
  const loadScenarios = usePlaygroundStore((s) => s.loadScenarios)
  useEffect(() => {
    void loadScenarios()
  }, [loadScenarios])
  return (
    <div className="p-6">
      <h1 className="text-2xl font-semibold">Concurrency Playground</h1>
      <p className="text-muted-foreground">{scenarios.length} scenarios loaded</p>
    </div>
  )
}
