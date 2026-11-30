/// <reference types="node" />
/**
 * Fixture generator (F1). Simulates every scenario deterministically and writes
 * frontend/fixtures/<name>.json. Run with: cd frontend && npx tsx fixtures/generate.ts
 * scenarios.json is hand-written (it mirrors GET /api/scenarios) and is not generated.
 */
import { writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import type { FixtureFile } from '../src/contract'
import { raceFixtures, raceStress } from './gen/race'
import { prodConsFixtures } from './gen/prodcons'
import { diningFixtures } from './gen/dining'
import { readWriteFixtures } from './gen/readwrite'

const here = dirname(fileURLToPath(import.meta.url))

const all: FixtureFile[] = [
  ...raceFixtures(),
  ...prodConsFixtures(),
  ...diningFixtures(),
  ...readWriteFixtures(),
  raceStress(),
]

for (const f of all) {
  const path = join(here, `${f.name}.json`)
  writeFileSync(path, JSON.stringify(f) + '\n')
  console.log(`${f.name.padEnd(24)} ${String(f.events.length).padStart(7)} events -> ${path}`)
}
