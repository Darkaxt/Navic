import { test } from 'node:test'
import assert from 'node:assert/strict'

globalThis.document = { body: {}, getElementById: () => null }
globalThis.window = { NavicReaderHost: { postMessage() {} } }

const { NavicReaderContentInteractionMethods } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-content-interactions.js')
const { NavicReaderPageTurnMethods } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-page-turns.js')

const createEventTarget = () => {
  const listeners = new Map()
  return {
    addEventListener(type, fn, opts) {
      const list = listeners.get(type) || []
      list.push({ fn, opts })
      listeners.set(type, list)
    },
    dispatch(type, event) {
      for (const { fn } of listeners.get(type) || []) {
        fn(event)
      }
    },
  }
}

const fakeTouchEvent = (type, y, { x = 100, touches = 1, cancelable = true } = {}) => {
  let prevented = false
  let stopped = false
  let immediateStopped = false
  return {
    type,
    cancelable,
    touches: Array.from({ length: touches }, () => ({ screenX: x, screenY: y })),
    changedTouches: [{ screenX: x, screenY: y }],
    preventDefault() { prevented = true },
    stopPropagation() { stopped = true },
    stopImmediatePropagation() { immediateStopped = true },
    get prevented() { return prevented },
    get stopped() { return stopped },
    get immediateStopped() { return immediateStopped },
  }
}

test('nativeTapZoneTouchSuppressorAllowsNativeScrollInScrolledMode', () => {
  const target = createEventTarget()
  target.defaultView = {}
  const runtime = {
    nativeTapZones: true,
    view: { renderer: { scrolled: true } },
    readerTapZoneGestureHost: NavicReaderContentInteractionMethods.readerTapZoneGestureHost,
    attachNativeTapZoneTouchSuppressor: NavicReaderContentInteractionMethods.attachNativeTapZoneTouchSuppressor,
  }
  runtime.attachNativeTapZoneTouchSuppressor(target)

  const down = fakeTouchEvent('touchstart', 400)
  const move = fakeTouchEvent('touchmove', 200)
  const up = fakeTouchEvent('touchend', 200, { touches: 0 })
  target.dispatch('touchstart', down)
  target.dispatch('touchmove', move)
  target.dispatch('touchend', up)

  assert.equal(down.stopped, false, 'touchstart must not be stopped in scrolled mode')
  assert.equal(move.prevented, false, 'touchmove must not preventDefault in scrolled mode')
  assert.equal(move.stopped, false, 'touchmove must not stopPropagation in scrolled mode')
  assert.equal(move.immediateStopped, false, 'touchmove must not stopImmediatePropagation in scrolled mode')
  assert.equal(up.stopped, false, 'touchend must not be stopped in scrolled mode')
})

test('nativeTapZoneTouchSuppressorStillSuppressesPagedTouches', () => {
  const target = createEventTarget()
  target.defaultView = {}
  const runtime = {
    nativeTapZones: true,
    view: { renderer: { scrolled: false } },
    readerTapZoneGestureHost: NavicReaderContentInteractionMethods.readerTapZoneGestureHost,
    attachNativeTapZoneTouchSuppressor: NavicReaderContentInteractionMethods.attachNativeTapZoneTouchSuppressor,
  }
  runtime.attachNativeTapZoneTouchSuppressor(target)

  const move = fakeTouchEvent('touchmove', 200)
  target.dispatch('touchmove', move)

  assert.equal(move.prevented, true, 'paged touchmove must still preventDefault')
  assert.equal(move.stopped, true, 'paged touchmove must still stopPropagation')
  assert.equal(move.immediateStopped, true, 'paged touchmove must still stopImmediatePropagation')
})

test('scrolledEdgeTurnGesturesTurnChapterOnlyWhenStartedAtEdgeAndNotSelecting', () => {
  const doc = createEventTarget()
  doc.defaultView = {}
  let selectionCollapsed = true
  doc.getSelection = () => ({ rangeCount: selectionCollapsed ? 0 : 1, isCollapsed: selectionCollapsed })

  const turns = []
  const renderer = { scrolled: true, start: 0, end: 800, viewSize: 2000 }
  const runtime = {
    view: { renderer },
    previousPage: () => { turns.push('previous') },
    nextPage: () => { turns.push('next') },
    attachScrolledEdgeTurnGestures: NavicReaderPageTurnMethods.attachScrolledEdgeTurnGestures,
    turnScrolledEdgePage: NavicReaderPageTurnMethods.turnScrolledEdgePage,
  }
  runtime.attachScrolledEdgeTurnGestures(doc)

  // Dragging down while already at start of chapter goes to previous chapter.
  doc.dispatch('touchstart', fakeTouchEvent('touchstart', 200))
  doc.dispatch('touchmove', fakeTouchEvent('touchmove', 320))
  doc.dispatch('touchend', fakeTouchEvent('touchend', 320, { touches: 0 }))
  assert.deepEqual(turns, ['previous'])

  // Scrolling from mid-chapter to the end in one drag must not jump to the next chapter.
  renderer.start = 1000
  renderer.end = 1800
  doc.dispatch('touchstart', fakeTouchEvent('touchstart', 400))
  renderer.start = 1200
  renderer.end = 2000
  doc.dispatch('touchmove', fakeTouchEvent('touchmove', 200))
  doc.dispatch('touchend', fakeTouchEvent('touchend', 200, { touches: 0 }))
  assert.deepEqual(turns, ['previous'])

  // Dragging up while already at the end of the chapter goes to the next chapter.
  doc.dispatch('touchstart', fakeTouchEvent('touchstart', 400))
  doc.dispatch('touchmove', fakeTouchEvent('touchmove', 250))
  doc.dispatch('touchend', fakeTouchEvent('touchend', 250, { touches: 0 }))
  assert.deepEqual(turns, ['previous', 'next'])

  // Non-collapsed selection suppresses edge turn.
  selectionCollapsed = false
  doc.dispatch('touchstart', fakeTouchEvent('touchstart', 400))
  doc.dispatch('touchmove', fakeTouchEvent('touchmove', 250))
  doc.dispatch('touchend', fakeTouchEvent('touchend', 250, { touches: 0 }))
  assert.deepEqual(turns, ['previous', 'next'])
})

test('aBookOpenedInASavedStripModeGetsTheScrollingLayout', async () => {
  const { NavicReaderViewportMethods } =
    await import('../../composeApp/src/androidMain/assets/reader/navic-reader-viewport.js')
  const element = () => ({ style: { setProperty() {} }, dataset: {}, localName: 'foliate-paginator' })
  globalThis.window.innerWidth = 1480
  globalThis.window.innerHeight = 924
  globalThis.document.documentElement = element()
  globalThis.document.body = element()
  globalThis.requestAnimationFrame = () => 0
  for (const [flowMode, flow] of [
    ['scrolled', 'scrolled'], ['scrolled-gaps', 'scrolled'], ['paged', 'paginated'], ['paged-vertical', 'paginated'],
  ]) {
    const attributes = {}
    const renderer = { ...element(), setAttribute: (name, value) => { attributes[name] = value }, removeAttribute: name => { delete attributes[name] } }
    const runtime = new Proxy({ readerSettings: { flowMode, paged: !flowMode.startsWith('scrolled') }, view: { ...element(), renderer } }, {
      get: (target, key) => key in target ? target[key] : key.startsWith?.('apply') || key.startsWith?.('render') || key.startsWith?.('schedule') || key.startsWith?.('sync') ? () => {} : undefined,
    })
    NavicReaderViewportMethods.applyReaderViewportLayout.call(runtime, 'view-opened')
    assert.equal(attributes.flow, flow, flowMode)
  }
})

test('aTapInAStripModeScrollsThePageAndTurnsTheChapterOnlyAtItsEdge', async () => {
  globalThis.requestAnimationFrame = () => 0
  const calls = []
  const renderer = {
    scrolled: true, size: 900, viewSize: 5000, start: 1000,
    get end() { return this.start + this.size },
    next: async distance => { calls.push(['next', distance]) },
    prev: async distance => { calls.push(['prev', distance]) },
  }
  const runtime = {
    view: { renderer },
    nextPage: () => calls.push(['nextPage']),
    previousPage: () => calls.push(['previousPage']),
    applyReaderViewportLayout: () => calls.push(['relayout']),
    logContentLayout() {},
  }
  const scroll = direction => NavicReaderPageTurnMethods.scrollViewport.call(runtime, direction)
  await scroll('down')
  await scroll('up')
  renderer.start = 4099
  await scroll('down')
  renderer.start = 0
  await scroll('up')
  assert.deepEqual(calls, [['next', 675], ['prev', 675], ['nextPage'], ['previousPage']])
})

test('aTurnThatMovesNothingAtTheEndOfTheBookLeavesLaterScrollsTheirPlace', async () => {
  const { NavicReaderLocationMethods } =
    await import('../../composeApp/src/androidMain/assets/reader/navic-reader-location.js')
  const at = current => ({ section: 'c1', cfi: `cfi-${current}`, location: { current } })
  const committed = []
  const runtime = {
    ...NavicReaderLocationMethods,
    detailSectionKey: detail => detail?.section,
    sectionHrefForDetail: detail => detail?.section,
    readerPagePosition: detail => ({ pageIndex: detail.location.current }),
    beginExactWordSyncOverlayRelocation() {},
    dropDeferredExactWordSyncOverlayFragment() {},
    attachSurfacePaperTextureScrollSync() {},
    updateReaderPageNumberLayer() {},
    scheduleCommittedRelocation: (detail, reason = 'relocate-committed') => committed.push([detail.cfi, reason]),
    currentPagePosition: { pageIndex: 5 },
    pageTurnTargetPageIndex: 6,
    relocateSequence: 1,
    committedRelocateDetail: at(5),
    lastRelocateDetail: at(5),
    pendingUserNavigationCausalSequence: 7,
  }
  runtime.beginControlledRelocation('page-turn:next')
  runtime.scheduleSettledControlledPageTurnRelocation('next')
  assert.deepEqual(committed, [['cfi-5', 'relocate-committed']], 'the app hears where the turn ended')
  runtime.onRelocate(at(4))
  assert.deepEqual(committed.at(-1), ['cfi-4', 'relocate-committed'], 'scrolling back is reported')
})
