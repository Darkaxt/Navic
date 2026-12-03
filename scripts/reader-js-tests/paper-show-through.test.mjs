import { test } from 'node:test'
import assert from 'node:assert/strict'
import {
  readerPaperShowThroughSignature,
  readerReversePageIndex,
  readerShowThroughColumnLeft,
  readerShowThroughGeometry,
  readerShowThroughMirrorX,
  readerShowThroughPage,
  readerShowThroughSourcePage,
  readerShowThroughStyle,
  readerShowThroughVisualColumn,
  readerCutBelowPage,
  readerCutBelowSourcePage,
} from '../../composeApp/src/androidMain/assets/reader/navic-reader-paper-show-through.js'
import { readerPlanLeaf } from '../../composeApp/src/androidMain/assets/reader/navic-reader-paper-plan.js'

// Polymer: the owner's ghost lab tile C (2026-12-03), a frosted Liquid Glass haze.
test('thin stocks show their reverse mirrored; polymer ghosts; the rest show nothing', () => {
  assert.deepEqual(readerShowThroughStyle('vellum'), { stock: 'vellum', mirror: true, alpha: 0.07, blurPx: 1.1, edge: 0 })
  assert.deepEqual(readerShowThroughStyle('rag'), { stock: 'rag', mirror: true, alpha: 0.04, blurPx: 1.1, edge: 0 })
  assert.deepEqual(readerShowThroughStyle('pulp'), { stock: 'pulp', mirror: true, alpha: 0.04, blurPx: 1.1, edge: 0 })
  assert.deepEqual(readerShowThroughStyle('polymer'), { stock: 'polymer', mirror: false, alpha: 0.14, blurPx: 5, edge: 0.6 })
  assert.equal(readerShowThroughStyle('modern'), null)
  assert.equal(readerShowThroughStyle('austerity'), null)
  assert.equal(readerShowThroughStyle(undefined), null)
})

test('the reverse is the other page of the same leaf; page 0 backs onto the cover', () => {
  assert.deepEqual([0, 1, 2, 3, 4, 5].map(readerReversePageIndex), [null, 2, 1, 4, 3, 6])
  for (let p = 1; p < 40; p++) {
    const reverse = readerReversePageIndex(p)
    assert.equal(readerReversePageIndex(reverse), p)
    assert.equal(readerPlanLeaf(reverse), readerPlanLeaf(p))
  }
  assert.equal(readerReversePageIndex(-1), null)
  assert.equal(readerReversePageIndex(1.5), null)
})

test('the source page must exist in the book', () => {
  const thin = readerShowThroughStyle('vellum')
  const ghost = readerShowThroughStyle('polymer')
  assert.equal(readerShowThroughSourcePage(3, 10, thin), 4)
  assert.equal(readerShowThroughSourcePage(4, 10, thin), 3)
  assert.equal(readerShowThroughSourcePage(9, 10, thin), null)
  assert.equal(readerShowThroughSourcePage(0, 10, thin), null)
  assert.equal(readerShowThroughSourcePage(5, 10, ghost), 4)
  assert.equal(readerShowThroughSourcePage(0, 10, ghost), null)
  assert.equal(readerShowThroughSourcePage(3, 10, null), null)
  assert.equal(readerShowThroughSourcePage(10, 10, thin), null)
})

test('single pages: the source must be laid out in the same section', () => {
  const style = readerShowThroughStyle('pulp')
  const at = (ordinal, chapterPageIndex, chapterPageCount, offset = 0) => readerShowThroughPage({
    style, ordinal, count: 100, chapterPageIndex, chapterPageCount, offset,
  })
  // Book page 10 is section page 3 of 5 (section pages 7..11).
  assert.deepEqual(at(10, 3, 5), { page: 10, source: 9, column: 3, sourceColumn: 2, perOrdinal: 1 })
  assert.deepEqual(at(9, 2, 5), { page: 9, source: 10, column: 2, sourceColumn: 3, perOrdinal: 1 })
  // The last page's reverse is in the next section; the first page's in the previous one.
  assert.equal(at(11, 4, 5), null)
  assert.equal(at(8, 0, 5), null)
  assert.deepEqual(at(7, 0, 5), { page: 7, source: 8, column: 0, sourceColumn: 1, perOrdinal: 1 })
  // Slots: the next page from page 9 is page 10.
  assert.deepEqual(at(9, 2, 5, 1), { page: 10, source: 9, column: 3, sourceColumn: 2, perOrdinal: 1 })
  assert.equal(at(11, 4, 5, 1), null)
  // Polymer ghosts the previous page, unmirrored.
  assert.deepEqual(readerShowThroughPage({
    style: readerShowThroughStyle('polymer'), ordinal: 10, count: 100, chapterPageIndex: 3, chapterPageCount: 5,
  }), { page: 10, source: 9, column: 3, sourceColumn: 2, perOrdinal: 1 })
  assert.equal(readerShowThroughPage({ style: null, ordinal: 10, count: 100, chapterPageIndex: 3, chapterPageCount: 5 }), null)
  assert.equal(readerShowThroughPage({ style, ordinal: 10, count: 100, chapterPageIndex: undefined, chapterPageCount: 5 }), null)
})

test('spreads: columns count two pages per spread, in either direction', () => {
  const style = readerShowThroughStyle('vellum')
  const at = (side, rtl = false, offset = 0) => readerShowThroughPage({
    style, ordinal: 2, count: 50, chapterPageIndex: 1, chapterPageCount: 3, spread: true, side, rtl, offset,
  })
  // Spread 2 is section spread 1: book pages 4 (left) and 5 (right); the section starts at page 2.
  assert.deepEqual(at('left'), { page: 4, source: 3, column: 2, sourceColumn: 1, perOrdinal: 2 })
  assert.deepEqual(at('right'), { page: 5, source: 6, column: 3, sourceColumn: 4, perOrdinal: 2 })
  // Right-to-left, page 4 is the right-hand page and 5 the left-hand one.
  assert.deepEqual(at('right', true), { page: 4, source: 3, column: 2, sourceColumn: 1, perOrdinal: 2 })
  assert.deepEqual(at('left', true), { page: 5, source: 6, column: 3, sourceColumn: 4, perOrdinal: 2 })
  // The next spread's right-hand page (7) backs onto page 8, past the section's last spread.
  assert.equal(at('right', false, 1), null)
  // The previous spread's left-hand page (2) backs onto page 1, before the section's first spread.
  assert.equal(at('left', false, -1), null)
})

test('columns run leftwards right-to-left; a mirrored rect stays inside its page box', () => {
  assert.equal(readerShowThroughColumnLeft({ column: 2, pitch: 100, documentWidth: 500 }), 200)
  assert.equal(readerShowThroughColumnLeft({ column: 0, pitch: 100, documentWidth: 500, rtl: true }), 400)
  assert.equal(readerShowThroughColumnLeft({ column: 4, pitch: 100, documentWidth: 500, rtl: true }), 0)
  assert.equal(readerShowThroughVisualColumn(5, 2), 1)
  assert.equal(readerShowThroughVisualColumn(5, 2, true), 0)
  assert.equal(readerShowThroughVisualColumn(4, 2, true), 1)
  assert.equal(readerShowThroughVisualColumn(7, 1, true), 0)
  assert.equal(readerShowThroughMirrorX(10, 30, 100), 60)
  assert.equal(readerShowThroughMirrorX(readerShowThroughMirrorX(10, 30, 100), 30, 100), 10)
  assert.equal(readerShowThroughMirrorX(0, 100, 100), 0)
})

const fakeRenderer = ({ dir = 'ltr', scrolled = false, columnCount = 2, index = 3, connected = true } = {}) => {
  const doc = {
    body: {},
    defaultView: {
      innerWidth: 5000,
      innerHeight: 700,
      frameElement: { isConnected: connected, getBoundingClientRect: () => ({ top: 90, left: -2000 }) },
      getComputedStyle: () => ({ font: '400 18px Georgia', lineHeight: '27px', letterSpacing: 'normal', wordSpacing: '0px', textAlign: 'justify' }),
    },
  }
  return {
    scrolled,
    sideProp: 'width',
    columnCount,
    size: 1000,
    getAttribute: name => (name === 'dir' ? dir : null),
    getContents: () => [{ index, doc }],
    getBoundingClientRect: () => ({ left: 0, width: 1200 }),
  }
}

test('geometry: the visible page box from the centred container, or null when not comparable', () => {
  const geometry = readerShowThroughGeometry(fakeRenderer(), { spineIndex: 3, perOrdinal: 2 })
  assert.equal(geometry.pitch, 500)
  assert.equal(geometry.documentWidth, 5000)
  assert.equal(geometry.height, 700)
  assert.equal(geometry.columnsLeft, 100)
  assert.equal(geometry.top, 90)
  assert.equal(geometry.rtl, false)
  assert.equal(readerShowThroughGeometry(fakeRenderer(), { spineIndex: 4, perOrdinal: 2 }), null)
  assert.equal(readerShowThroughGeometry(fakeRenderer({ columnCount: 1 }), { spineIndex: 3, perOrdinal: 2 }), null)
  assert.equal(readerShowThroughGeometry(fakeRenderer({ scrolled: true }), { spineIndex: 3, perOrdinal: 2 }), null)
  assert.equal(readerShowThroughGeometry(fakeRenderer({ dir: 'rtl' }), { spineIndex: 3, perOrdinal: 2 }), null)
  assert.equal(readerShowThroughGeometry(fakeRenderer({ connected: false }), { spineIndex: 3, perOrdinal: 2 }), null)
  assert.equal(readerShowThroughGeometry(fakeRenderer({ dir: 'rtl' }), { spineIndex: 3, perOrdinal: 2, rtl: true }).rtl, true)
  assert.equal(readerShowThroughGeometry(null), null)
})

test('a show-through signature names its page and follows the layout', () => {
  const style = readerShowThroughStyle('pulp')
  const page = { page: 10, source: 9, column: 3, sourceColumn: 2, perOrdinal: 1 }
  const args = { style, layoutKey: 'a', originX: 0, top: 90, pitch: 1000, width: 1000, height: 1600 }
  const signature = readerPaperShowThroughSignature(page, args)
  assert.match(signature, /^p10-[0-9a-f]+$/)
  assert.equal(readerPaperShowThroughSignature(page, { ...args }), signature)
  assert.notEqual(readerPaperShowThroughSignature(page, { ...args, layoutKey: 'b' }), signature)
  assert.notEqual(readerPaperShowThroughSignature(page, { ...args, style: readerShowThroughStyle('vellum') }), signature)
})


// Owner: the cut regions show the content underneath: the page two back (left) or two on (right).
test('a cut reveals the page physically under it, within the laid-out section', () => {
  assert.equal(readerCutBelowSourcePage(10, 100), 8)
  assert.equal(readerCutBelowSourcePage(9, 100), 11)
  assert.equal(readerCutBelowSourcePage(1, 100), 3)
  assert.equal(readerCutBelowSourcePage(0, 100), null)
  assert.equal(readerCutBelowSourcePage(99, 100), null)
  const at = (ordinal, chapterPageIndex, chapterPageCount) => readerCutBelowPage({
    ordinal, count: 100, chapterPageIndex, chapterPageCount,
  })
  // Book page 10 is section page 3 of 5 (section pages 7..11).
  assert.deepEqual(at(10, 3, 5), { page: 10, source: 8, column: 3, sourceColumn: 1, perOrdinal: 1 })
  assert.deepEqual(at(9, 2, 5), { page: 9, source: 11, column: 2, sourceColumn: 4, perOrdinal: 1 })
  // Across a section boundary nothing is drawn (the hole stays a blank leaf, never faked).
  assert.equal(at(8, 1, 5), null)
  assert.equal(at(11, 4, 5), null)
})
