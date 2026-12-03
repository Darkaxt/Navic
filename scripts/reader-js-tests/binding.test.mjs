import { test } from 'node:test'
import assert from 'node:assert/strict'
import {
  readerBindingCaptureRects,
  readerBindingCaseWear,
  readerBindingClipPath,
  readerBindingGeometry,
  readerBindingKit,
  readerBindingThicknessFraction,
} from '../../composeApp/src/androidMain/assets/reader/navic-reader-binding.js'

const binding = (extra = {}) => ({
  kit: 'cloth', frame: 32, hinge: 10, cap: 34, band: { t: 24, r: 28, b: 26, l: 29 }, pages: 1010,
  images: { left: 'l.png', spine: 's.png', right: 'r.png', 'left-mask': 'lm.png' },
  ...extra,
})
const settings = (planExtra = {}, extra = {}) => ({ paperPlan: { version: 5, effects: [], binding: binding(), ...planExtra }, ...extra })
const close = (actual, expected, epsilon = 0.01) =>
  assert.ok(Math.abs(actual - expected) <= epsilon, `${actual} != ${expected}`)

test('thickness follows the library cover: 6% per 100 pages, 6..60%, 300 pages when unknown', () => {
  close(readerBindingThicknessFraction(100), 0.06)
  close(readerBindingThicknessFraction(50), 0.06)
  close(readerBindingThicknessFraction(1010), 0.6)
  close(readerBindingThicknessFraction(0), 0.18)
})

test('a kit needs its three base pieces and its numbers', () => {
  assert.equal(readerBindingKit(settings()).name, 'cloth')
  assert.equal(readerBindingKit(settings()).minBlock, 3)
  assert.equal(readerBindingKit({ paperPlan: { binding: binding({ images: { left: 'l', right: 'r' } }) } }), null)
  assert.equal(readerBindingKit({ paperPlan: { binding: binding({ band: { t: 24 } }) } }), null)
  assert.equal(readerBindingKit({ paperPlan: {} }), null)
  assert.equal(readerBindingKit({}), null)
  assert.equal(readerBindingKit(settings({ binding: binding({ kit: 'leather' }) })).minBlock, 4)
})

test('The Way of Kings half read: about 45 lab px of leaves per side with the 24 px frame', () => {
  const kit = readerBindingKit(settings())
  const g = readerBindingGeometry({ width: 2960, height: 1848, spread: true, progress: 0.5, pages: 1010, kit })
  close(g.frame, 24)
  close(g.block, 88.8)
  close(g.leftBlock, 44.4)
  close(g.rightBlock, 44.4)
  close(g.left, 68.4)
  close(g.right, 2960 - 68.4)
  close(g.top, 24)
  close(g.pageH, 1848 - 24 - 3 - 24)
  close(g.mid, 1480)
})

test('progress moves leaves from the unread block to the read one, keeping the minimum', () => {
  const kit = readerBindingKit(settings())
  const start = readerBindingGeometry({ width: 2960, height: 1848, spread: true, progress: 0, pages: 1010, kit })
  close(start.leftBlock, 3)
  close(start.rightBlock, 85.8)
  const end = readerBindingGeometry({ width: 2960, height: 1848, spread: true, progress: 1, pages: 1010, kit })
  close(end.leftBlock, 85.8)
  close(end.rightBlock, 3)
  // A short book: the blocks never go below the minimum or past half the block.
  const short = readerBindingGeometry({ width: 2960, height: 1848, spread: true, progress: 0, pages: 40, kit })
  close(short.block, 8.88)
  close(short.leftBlock, 3)
  close(short.rightBlock, 5.88)
})

test('sizes scale with the screen and portrait keeps the landscape scale', () => {
  const kit = readerBindingKit(settings())
  const half = readerBindingGeometry({ width: 1480, height: 924, spread: true, progress: 0.5, pages: 1010, kit })
  close(half.frame, 12)
  close(half.leftBlock, 22.2)
  const portrait = readerBindingGeometry({ width: 924, height: 1480, spread: false, progress: 0.5, pages: 1010, kit })
  close(portrait.frame, 12)
  close(portrait.leftBlock, 0)
  close(portrait.rightBlock, 22.2)
  assert.equal(portrait.left, -1)
  assert.equal(portrait.threadVisible, false)
})

test('the sewing thread shows only at a signature centre spread', () => {
  const kit = readerBindingKit(settings())
  // Pages 8|9 are the centre of the first 16-page signature: progress 8 / 1010.
  assert.equal(readerBindingGeometry({ width: 2960, height: 1848, spread: true, progress: 8 / 1010, pages: 1010, kit }).threadVisible, true)
  assert.equal(readerBindingGeometry({ width: 2960, height: 1848, spread: true, progress: 10 / 1010, pages: 1010, kit }).threadVisible, false)
})

test('case wear comes only from the paper effects, with the agreed scales and switches', () => {
  assert.deepEqual(readerBindingCaseWear(settings()), { wear: false, liquid: false, burn: false, rub: 0, soot: 0 })
  close(readerBindingCaseWear(settings({ effects: [{ name: 'wear' }] })).rub, 0.6)
  close(readerBindingCaseWear(settings({ effects: [{ name: 'blood' }] })).rub, 0.3)
  close(readerBindingCaseWear(settings({ effects: [{ name: 'wear' }, { name: 'water' }] })).rub, 0.9)
  assert.equal(readerBindingCaseWear(settings({ effects: [{ name: 'soot', burn: {} }] })).soot, 2)
  assert.equal(readerBindingCaseWear(settings({ effects: [{ name: 'soot' }] })).soot, 0)
  assert.equal(readerBindingCaseWear(settings({ effects: [{ name: 'blood' }] }, { paperStainsEnabled: false })).rub, 0)
  assert.equal(readerBindingCaseWear(settings({ effects: [{ name: 'wear' }, { name: 'soot', burn: {} }] }, { pageEdgesEnabled: false })).soot, 0)
})

test('the clip leaves the page area uncovered', () => {
  const kit = readerBindingKit(settings())
  const g = readerBindingGeometry({ width: 2960, height: 1848, spread: true, progress: 0.5, pages: 1010, kit })
  assert.equal(readerBindingClipPath(g), "path(evenodd, 'M0 0 H2960 V1848 H0 Z M68.4 24 V1821 H2891.6 V24 Z')")
})

test('the curl captures paper-only leaves inside the whole-screen case, snapped to device pixels', () => {
  const r = readerBindingCaptureRects({ settings: settings(), width: 1480, height: 924, spread: true, progress: 0.5, devicePixelRatio: 2 })
  assert.deepEqual(r.bounds, { left: 0, top: 0, width: 1480, height: 924 })
  assert.deepEqual(r.pages.map(p => p.role), ['left', 'right'])
  assert.equal(r.pages[0].left, 34)
  assert.equal(r.pages[0].left + r.pages[0].width, r.pages[1].left)
  assert.equal(r.pages[0].top, 12)
  const portrait = readerBindingCaptureRects({ settings: settings(), width: 924, height: 1480, spread: false, progress: 0.5 })
  assert.equal(portrait.pages.length, 1)
  assert.equal(portrait.pages[0].left, 0)
  assert.equal(readerBindingCaptureRects({ settings: {}, width: 924, height: 1480, spread: false, progress: 0 }), null)
})
