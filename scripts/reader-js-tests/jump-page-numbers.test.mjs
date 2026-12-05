import { test } from 'node:test'
import assert from 'node:assert/strict'
// The module's imports touch document at load; stub it first.
globalThis.document ??= { querySelectorAll: () => [], createElement: () => ({ getContext: () => null }) }
const { NavicReaderLocationMethods: M } = await import('../../composeApp/src/androidMain/assets/reader/navic-reader-location.js')

// A jump paints the new text before its relocate arrives; the old page numbers must not sit on it.
const runtime = () => {
  const layer = { removed: false, remove() { this.removed = true } }
  return {
    layer,
    pageNumberLayer: layer,
    relocateSequence: 4,
    updates: 0,
    beginExactWordSyncOverlayRelocation() {},
    dropDeferredExactWordSyncOverlayFragment() {},
    updateReaderPageNumberLayer() { this.updates++; this.pageNumberLayer = { rebuilt: true } },
    beginControlledRelocation: M.beginControlledRelocation,
    cancelControlledRelocation: M.cancelControlledRelocation,
  }
}

test('jumpDropsThePageNumbersOfThePageItLeaves', () => {
  const r = runtime()
  r.beginControlledRelocation('progress-seek')
  assert.equal(r.layer.removed, true)
  assert.equal(r.pageNumberLayer, null)
})

test('pageTurnKeepsItsPageNumbers', () => {
  const r = runtime()
  r.beginControlledRelocation('page-turn:next')
  assert.equal(r.layer.removed, false)
  assert.equal(r.pageNumberLayer, r.layer)
})

test('cancelledJumpPutsThePageNumbersBack', () => {
  const r = runtime()
  const owner = r.beginControlledRelocation('go-to')
  assert.equal(r.cancelControlledRelocation(owner), true)
  assert.equal(r.updates, 1)
  assert.deepEqual(r.pageNumberLayer, { rebuilt: true })
})
