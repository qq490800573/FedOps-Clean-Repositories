import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import ts from 'typescript'

// Use the project's existing TypeScript compiler; works on the Node 20 CI image.
const source = await readFile(new URL('../src/features/federated-learning/clientLifecycle.ts', import.meta.url), 'utf8')
const { outputText } = ts.transpileModule(source, { compilerOptions: { target: ts.ScriptTarget.ES2020, module: ts.ModuleKind.ESNext } })
const { isRunning, isCompleted, canStopClient, createClientSnapshotGuard } = await import(`data:text/javascript;base64,${Buffer.from(outputText).toString('base64')}`)
const completed = { runtime: { status: 'completed', clientState: 'completed' } }

test('learning completion does not prematurely close an active Client', () => {
  const item = { runtime: { ...completed.runtime, sessionStatus: 'active' } }
  assert.equal(isCompleted(item), true)
  assert.equal(isRunning(item), true)
  assert.equal(canStopClient(item), true)
})

test('shutdown remains live but cannot be requested twice', () => {
  const item = { runtime: { ...completed.runtime, sessionStatus: 'stopping' } }
  assert.equal(isCompleted(item), true)
  assert.equal(isRunning(item), true)
  assert.equal(canStopClient(item), false)
})

test('process exit removes the Finish action without discarding completed outcome', () => {
  const item = { runtime: { ...completed.runtime, sessionStatus: 'ended' } }
  assert.equal(isCompleted(item), true)
  assert.equal(isRunning(item), false)
  assert.equal(canStopClient(item), false)
})

test('fresh sessions and old API responses remain compatible', () => {
  assert.equal(canStopClient({ runtime: { status: 'not_started', clientState: 'ready', sessionStatus: 'not_started' } }), false)
  assert.equal(canStopClient(completed), true)
  assert.equal(isRunning({ runtime: { status: 'running', clientState: 'training' } }), true)
  assert.equal(canStopClient({ runtime: { status: 'stopping', clientState: 'stopping' } }), false)
})

test('a delayed active snapshot cannot overwrite the Finish response', async () => {
  const guard = createClientSnapshotGuard()
  let item = { runtime: { ...completed.runtime, sessionStatus: 'active' } }
  const staleTicket = guard.beginRead()
  guard.invalidate()
  item = { runtime: { ...completed.runtime, sessionStatus: 'ended' } }
  await Promise.resolve()
  if (guard.isCurrent(staleTicket)) item = { runtime: { ...completed.runtime, sessionStatus: 'active' } }
  assert.equal(canStopClient(item), false)
  assert.equal(isCompleted(item), true)
  assert.equal(guard.isCurrent(guard.beginRead()), true)
})

test('a new Client action invalidates old detail and list reads, not future reads', () => {
  const guard = createClientSnapshotGuard()
  const oldDetail = guard.beginRead()
  const oldList = guard.beginRead()
  guard.invalidate()
  assert.equal(guard.isCurrent(oldDetail), false)
  assert.equal(guard.isCurrent(oldList), false)
  const newDetail = guard.beginRead()
  assert.equal(guard.isCurrent(newDetail), true)
  guard.invalidate()
  assert.equal(guard.isCurrent(newDetail), false)
})
