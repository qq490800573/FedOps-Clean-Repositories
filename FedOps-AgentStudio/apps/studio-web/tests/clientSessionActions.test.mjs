import assert from 'node:assert/strict'
import { after, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { createServer } from 'vite'

const server = await createServer({
  root: fileURLToPath(new URL('..', import.meta.url)),
  configFile: false,
  server: { middlewareMode: true, watch: null },
  appType: 'custom',
})
after(() => server.close())
const { default: Actions } = await server.ssrLoadModule('/src/features/federated-learning/ClientSessionActions.tsx')
const { I18nProvider } = await server.ssrLoadModule('/src/app/i18n.tsx')

function buttons(sessionStatus, { ready = true, busy = null, readinessActive = false, unavailableReason, status = 'completed', clientState = status } = {}) {
  const item = {
    runtime: { status, clientState, sessionStatus },
    workspace: { readyToStart: ready },
    unavailableReason,
  }
  const html = renderToStaticMarkup(createElement(I18nProvider, { storageKey: null },
    createElement(Actions, { item, busy, readinessActive, onOpenWorkspace() {}, onStart() {}, onStop() {} })))
  return [...html.matchAll(/<button\b([^>]*)>(.*?)<\/button>/gs)].map(([, attributes, label]) => ({
    label: label.replace(/<[^>]*>/g, '').trim(), disabled: /\bdisabled=/.test(attributes),
  }))
}

test('every session state retains Workspace and exactly one Client action', () => {
  for (const state of ['not_started', 'active', 'stopping', 'ended']) {
    const controls = buttons(state)
    assert.equal(controls.length, 2, state)
    assert.deepEqual(controls[0], { label: 'Open Workspace', disabled: false })
  }
})

test('a completed but active Client can finish without starting a second process', () => {
  const controls = buttons('active')
  assert.match(controls[1].label, /Finish Client Session/)
  assert.equal(controls[1].disabled, false)
})

test('stopping stays visible and blocks duplicate Start and Stop requests', () => {
  const controls = buttons('stopping')
  assert.equal(controls[1].disabled, true)
  assert.match(controls[1].label, /Stopping/)
})

test('an ended Client keeps Start available only when existing readiness permits it', () => {
  const controls = buttons('ended')
  assert.equal(controls[1].disabled, false)
  assert.match(controls[1].label, /Start Client/)
  for (const options of [{ ready: false }, { busy: 'start' }, { readinessActive: true }, { unavailableReason: 'Approval required' }]) {
    const blocked = buttons('ended', options)
    assert.equal(blocked.length, 2)
    assert.equal(blocked[1].disabled, true)
    assert.equal(blocked[0].disabled, false)
  }
})

test('one action follows starting, training, completed, stopping, and ended transitions', () => {
  const states = [
    ['not_started', { status: 'ready' }, /Start Client/, false],
    ['not_started', { status: 'ready', busy: 'start' }, /Starting/, true],
    ['active', { status: 'running', clientState: 'training' }, /Stop Client/, false],
    ['active', {}, /Finish Client Session/, false],
    ['active', { busy: 'stop' }, /Stopping/, true],
    ['stopping', {}, /Stopping/, true],
    ['ended', {}, /Start Client/, false],
  ]
  for (const [state, options, label, disabled] of states) {
    const controls = buttons(state, options)
    assert.equal(controls.length, 2)
    assert.match(controls[1].label, label)
    assert.equal(controls[1].disabled, disabled)
  }
})
