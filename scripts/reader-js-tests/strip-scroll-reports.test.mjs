import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

// Runs the paginator's own scroll listener, #scrollTo and #afterScroll on a small fake container.
const source = readFileSync(new URL(
  '../../composeApp/src/androidMain/assets/reader/vendor/foliate-js/paginator.js', import.meta.url), 'utf8')
  .replaceAll('\r\n', '\n')

const between = (start, end) => {
  const from = source.indexOf(start)
  assert.ok(from >= 0, `missing: ${start}`)
  const to = source.indexOf(end, from)
  assert.ok(to > from, `missing: ${end}`)
  return source.slice(from, to + end.length)
}
const listener = between("container.addEventListener('scroll', debounce(() => {", '}, 250))')
  .replace("container.addEventListener('scroll', debounce(", 'this.settle = ')
  .replace(/, 250\)\)$/, '')
const scrollTo = between('    async #scrollTo(offset, reason, smooth) {', '\n    }\n')
const afterScroll = between('    #afterScroll(reason) {', '\n    }\n')
// The older field name lets the same tests show the failures on the code before the fix.
const fields = source.split('\n')
  .filter((line) => /^ {4}#(anchoredPosition|justAnchored|userScrollPending) = /.test(line)).join('\n')
const rawListener = between("container.addEventListener('scroll', () => {", '\n            })')
  .replace("container.addEventListener('scroll', ", 'this.scrollEvent = ')
  .replace(/\)$/, '')
const onExpand = between('onExpand: () => ', '#scrollToAnchor(this.#anchor)').replace('onExpand: ', '')
const currentVisible = between('    currentVisibleRange() {', '\n    }\n')
const createView = between('    #createView() {', '\n        if (this.#view) {')
  .replace('#createView() {', 'replaceView() {').replace(/\n        if \(this\.#view\) \{$/, '\n    }')

const Strip = new Function('CustomEvent', 'Event', `return class {
  #view = { committed: true, document: 'chapter' }; #index = 0; #anchor = null; #lastVisibleRange; #scrollBounds
  #vertical = false; #header = { style: {} }
  ${fields}
  scrolled = true; size = 900; viewSize = 3000; atStart = false; atEnd = false
  position = 0; reports = []
  constructor() { const scrollTarget = () => true; ${rawListener}; ${listener}; this.expand = ${onExpand} }
  get start() { return this.position }
  get containerPosition() { return this.position }
  // As the browser does: past the end stays at the end, and only a real move fires a scroll event.
  set containerPosition(value) {
    const next = Math.min(Math.max(value, 0), this.viewSize - this.size)
    this.moved = next !== this.position
    this.position = next
  }
  hasAttribute() { return false }
  dispatchEvent(event) { if (event.detail) this.reports.push([event.detail.reason, this.position]) }
  async #scrollToAnchor(anchor, reason = 'anchor') { await this.#scrollTo(anchor?.at ?? anchor ?? 0, reason) }
  #invalidateTextPageCommit() {}
  #advanceTextLayoutGeneration() {}
  ${createView}
  #getVisibleRange() {
    const range = { at: this.position }
    // Only what a test asks about; the reports compare plain places.
    Object.defineProperty(range, 'startContainer', { value: { ownerDocument: this.shownDocument ?? 'chapter' } })
    return range
  }
  ${scrollTo}
  ${afterScroll}
  async place(offset, reason) {
    this.moved = false
    await this.#scrollTo(offset, reason)
    if (this.moved) { this.scrollEvent(); this.settle() }
  }
  startScroll(offset) { this.position = offset; this.scrollEvent() }
  scrollByUser(offset) { this.startScroll(offset); this.settle() }
  get anchor() { return this.#anchor }
  ${currentVisible}
}`)(class { constructor(type, init) { this.type = type; this.detail = init.detail } }, class {})

test('theFirstScrollAfterAnEdgeTurnThatMovedNothingIsReported', async () => {
  const strip = new Strip()
  strip.scrollByUser(2100)
  await strip.place(2700, 'page-turn:next')
  strip.scrollByUser(1500)
  assert.deepEqual(strip.reports, [['scroll', 2100], ['page-turn:next', 2100], ['scroll', 1500]])
  assert.deepEqual(strip.anchor, { at: 1500 })
})

test('theFirstScrollAfterReopeningAtTheSamePlaceIsReported', async () => {
  const strip = new Strip()
  await strip.place(0, 'anchor')
  strip.scrollByUser(600)
  assert.deepEqual(strip.reports, [['anchor', 0], ['scroll', 600]])
})

test('theAppsOwnMoveIsReportedOnceAndKeepsItsAnchor', async () => {
  const strip = new Strip()
  await strip.place(900, 'navigation')
  strip.settle()
  assert.deepEqual(strip.reports, [['navigation', 900]])
  assert.equal(strip.anchor, null)
})

test('scrollingAwayAndBackToThePlaceTheAppChoseIsReportedBothTimes', async () => {
  const strip = new Strip()
  await strip.place(900, 'navigation')
  strip.scrollByUser(1500)
  strip.scrollByUser(900)
  assert.deepEqual(strip.reports, [['navigation', 900], ['scroll', 1500], ['scroll', 900]])
})

test('aLateImageDoesNotPullThePageBackWhileAScrollSettles', async () => {
  const strip = new Strip()
  await strip.place(0, 'anchor')
  strip.startScroll(600)
  strip.viewSize = 4000
  await strip.expand()
  assert.equal(strip.position, 600)
  strip.settle()
  assert.deepEqual(strip.reports, [['anchor', 0], ['scroll', 600]])
})

test('aLateImageStillRestoresThePlaceOnceNothingIsMoving', async () => {
  const strip = new Strip()
  strip.scrollByUser(600)
  strip.viewSize = 4000
  strip.position = 580
  await strip.expand()
  assert.equal(strip.position, 600)
  await strip.place(900, 'navigation')
  strip.position = 880
  await strip.expand()
  assert.equal(strip.reports.at(-1)[0], 'anchor')
})

test('aScrollThatEndsWhereItBeganIsReportedWhenTheChapterGrewMeanwhile', async () => {
  const strip = new Strip()
  await strip.place(0, 'anchor')
  strip.startScroll(600)
  strip.viewSize = 4000
  await strip.expand()
  strip.startScroll(0)
  strip.settle()
  strip.settle()
  assert.deepEqual(strip.reports, [['anchor', 0], ['scroll', 0]])
})

test('aScrollLeftBehindByAChapterChangeDoesNotStopTheNextChapterRestoring', async () => {
  const strip = new Strip()
  await strip.place(0, 'anchor')
  strip.startScroll(600)
  strip.replaceView()
  await strip.expand()
  assert.equal(strip.position, 0)
  assert.deepEqual(strip.reports, [['anchor', 0], ['anchor', 0]])
})

test('thePlaceOnScreenIsKnownBeforeTheScrollIsReported', async () => {
  const strip = new Strip()
  await strip.place(0, 'anchor')
  assert.deepEqual(strip.currentVisibleRange(), { at: 0 })
  strip.startScroll(600)
  assert.deepEqual(strip.currentVisibleRange(), { at: 600 }, 'the listener has not run yet')
  strip.settle()
  strip.position = 580
  assert.deepEqual(strip.currentVisibleRange(), { at: 600 }, 'a move the reader did not make is no new place')
  strip.shownDocument = 'the chapter before'
  strip.scrollByUser(700)
  assert.equal(strip.currentVisibleRange(), null)
})
