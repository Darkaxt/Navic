import { test } from 'node:test'
import assert from 'node:assert/strict'

globalThis.document = { body: {}, getElementById: () => null }
globalThis.window = { NavicReaderHost: { postMessage() {} } }
globalThis.requestAnimationFrame = () => 0

const { NavicReaderPageTurnMethods } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-page-turns.js')

const { NavicReaderPaginationMethods } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-pagination.js')

// The view resolves a target object as an href, as Foliate's does: only its renderer takes an index.
const createRuntime = (pages, index) => {
  const history = []
  const runtime = {
    ...NavicReaderPageTurnMethods,
    fixedLayoutNavigationPageIndex: null,
    fixedLayoutNavigationDirection: null,
    pageTurnQueue: [],
    effectiveReaderDirection: () => 'ltr',
    fixedLayoutNavigationBasePageIndex() { return this.fixedLayoutNavigationPageIndex ?? this.view.renderer.index },
    applyReaderViewportLayout() {},
    cancelControlledRelocation() {},
    canReturnToShellCover: () => false,
    view: {
      isFixedLayout: true,
      book: { sections: Array.from({ length: pages }, (_, id) => ({ id })) },
      history: { pushState: state => history.push(state) },
      async goTo() { return false },
      renderer: { index, async goTo(target) { this.index = target.index } },
    },
  }
  return { runtime, history }
}

test('aPageOfAPdfOrComicTurnsForwardAndBack', async () => {
  const { runtime, history } = createRuntime(5, 0)
  assert.equal(await runtime.performPageTurn('next'), true)
  assert.equal(runtime.view.renderer.index, 1)
  assert.equal(await runtime.performPageTurn('next'), true)
  assert.equal(runtime.view.renderer.index, 2)
  assert.equal(await runtime.performPageTurn('previous'), true)
  assert.equal(runtime.view.renderer.index, 1)
  assert.deepEqual(history, [1, 2, 1])
})

test('aFixedPageTheRendererRefusesKeepsItsPlace', async () => {
  const { runtime, history } = createRuntime(5, 2)
  runtime.view.renderer.goTo = async () => false
  assert.equal(await runtime.performPageTurn('next'), false)
  assert.equal(runtime.fixedLayoutNavigationPageIndex, null)
  assert.deepEqual(history, [])
})

test('aPdfPageCountsAsOnePageOnAWideScreen', () => {
  globalThis.window.innerWidth = 1480
  globalThis.window.innerHeight = 924
  const labels = isFixedLayout => NavicReaderPaginationMethods.readerPageNumberUsesSpreadSlots.call(
    { view: { isFixedLayout }, readerFlowModeValue: 'paged', readerSettings: {} },
    { pageIndex: 0, pageCount: 6 },
  )
  assert.equal(labels(true), false)
  assert.equal(labels(false), true)
})
