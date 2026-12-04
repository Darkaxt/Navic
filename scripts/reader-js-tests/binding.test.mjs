import { test } from 'node:test'
import assert from 'node:assert/strict'
import {
  ReaderBindingCaseAttribute,
  readerBindingCaptureRects,
  readerBindingBlockPages,
  readerBindingCaseCopy,
  readerBindingCaseWear,
  readerBindingClipPath,
  readerBindingGeometry,
  readerBindingGutterBackground,
  readerBindingGutterShade,
  readerBindingKit,
  readerBindingPageRects,
  readerBindingTextLayout,
  readerBindingThicknessFraction,
} from '../../composeApp/src/androidMain/assets/reader/navic-reader-binding.js'
import { readerSurfacePageDecorationGeometry } from '../../composeApp/src/androidMain/assets/reader/navic-reader-paper-surface.js'

// navic-reader-typography.js touches the page at import time; an inert stand-in is enough here.
const inert = () => new Proxy(function () {}, {
  get: (_, key) => (key === Symbol.toPrimitive ? () => '' : inert()),
  apply: () => inert(),
  construct: () => inert(),
})
globalThis.document ??= inert()
globalThis.window ??= globalThis
const { readerAdaptiveFoliatePageBox, readerFoliateBottomMargin, readerFoliateTopMargin } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-typography.js')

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

test('a cased spread puts its text where the lab does: 7% top, 9% sides and bottom of the page', () => {
  const t = readerBindingTextLayout({ settings: settings(), width: 2960, height: 1848, spread: true })
  // The lab page at half progress: x 68.4..1480 (left page), y 24..1821.
  const pageW = 1480 - 68.4
  const pageH = 1821 - 24
  // Foliate pads the view by gap/2 and each column by G/2, G = c / (1 - c) * container.
  const pad = 2960 * Number.parseFloat(t.gap) / 200
  const c = Number.parseFloat(t.contentGap) / 100
  const columnGap = c / (1 - c) * (2960 - 2 * pad)
  close(pad, 68.4)
  close(pad + columnGap / 2, 68.4 + 0.09 * pageW)
  close(1480 - columnGap / 2, 1480 - 0.09 * pageW)
  close(t.topMargin, 24 + 0.07 * pageH)
  close(t.bottomMargin, 1848 - 1821 + 0.09 * pageH)
  close(t.folioBottom, 1848 - 1821 + 0.032 * pageH)
  assert.equal(readerBindingTextLayout({ settings: {}, width: 2960, height: 1848, spread: true }), null)
})

test('a cased page is the paper inside the frame and the blocks', () => {
  const r = readerBindingPageRects({ settings: settings(), width: 2960, height: 1848, spread: true, progress: 0.5 })
  assert.deepEqual(r.left, { role: 'left', left: 68, top: 24, width: 1412, height: 1797 })
  assert.equal(r.right.left, 1480)
  close(r.right.left + r.right.width, 2892)
  const g = readerSurfacePageDecorationGeometry({
    settings: settings(), spreadMode: 'spread', foliateGap: '4.6%', bookProgress: 0.5,
    viewport: { width: 2960, height: 1848 },
  })
  assert.deepEqual(g.pages.left, { left: '68px', width: '1412px', top: '24px', height: '1797px' })
  // Without a viewport (or a kit) the pages keep their full-height strips.
  const plain = readerSurfacePageDecorationGeometry({ settings: settings(), spreadMode: 'spread', foliateGap: '4.6%' })
  assert.equal(plain.pages.left.top, undefined)
})

test('the Foliate page box carries the cased margins; an uncased book keeps the settings', () => {
  const cased = readerAdaptiveFoliatePageBox({ width: 2960, height: 1848 }, settings())
  const lab = readerBindingTextLayout({ settings: settings(), width: 2960, height: 1848, spread: true })
  assert.equal(cased.foliateGap, lab.gap)
  assert.equal(cased.foliateContentGap, lab.contentGap)
  assert.equal(readerFoliateTopMargin(cased, {}), `${lab.topMargin}px`)
  assert.equal(readerFoliateBottomMargin(cased, {}), `${lab.bottomMargin}px`)
  assert.equal(cased.folioBottomPx, lab.folioBottom)
  const portrait = readerAdaptiveFoliatePageBox({ width: 1848, height: 2960 }, settings())
  assert.equal(typeof portrait.topMarginPx, 'number')
  const plain = readerAdaptiveFoliatePageBox({ width: 2960, height: 1848 }, {})
  assert.equal(plain.foliateGap, '2%')
  assert.equal(plain?.topMarginPx, undefined)
})

test('the case copy under a worn page is whole and placed for that page', () => {
  const element = (attributes = {}) => ({
    attributes: { ...attributes },
    style: { clipPath: 'path(evenodd, ...)', left: '0px', top: '0px' },
    removeAttribute(name) { delete this.attributes[name] },
    cloneNode(deep) {
      assert.equal(deep, true)
      const copy = element(this.attributes)
      Object.assign(copy.style, this.style)
      return copy
    },
  })
  const source = element({ [ReaderBindingCaseAttribute]: 'true' })
  const root = { querySelector: selector => (selector === `[${ReaderBindingCaseAttribute}]` ? source : null) }
  const copy = readerBindingCaseCopy(root, 120.5, 44)
  assert.notEqual(copy, source)
  assert.equal(copy.style.clipPath, 'none')
  assert.equal(copy.style.left, '-120.5px')
  assert.equal(copy.style.top, '-44px')
  assert.equal(copy.attributes[ReaderBindingCaseAttribute], undefined)
  // The original keeps its page hole.
  assert.equal(source.style.clipPath, 'path(evenodd, ...)')
  assert.equal(readerBindingCaseCopy({ querySelector: () => null }, 0, 0), null)
  assert.equal(readerBindingCaseCopy(null, 0, 0), null)
})

test('the gutter shade follows the lab: full away from a signature centre, flatter at its centre and mid-book', () => {
  const kit = readerBindingKit({ paperPlan: { binding: binding({ kit: 'paperback', pages: 149 }) } })
  assert.equal(kit.gutter, 0.6)
  assert.equal(readerBindingGutterShade(kit, 0, 149), 0.6)
  assert.ok(Math.abs(readerBindingGutterShade(kit, 8 / 149, 149) - 0.15) < 1e-9)
  assert.ok(Math.abs(readerBindingGutterShade(kit, 0.5, 149) - 0.39) < 1e-9)
})

test('the gutter sits on both sides of the spine, 7% of the spread wide, only for a cased spread', () => {
  const settings = { paperPlan: { binding: binding({ kit: 'paperback', pages: 149 }) } }
  assert.equal(readerBindingGutterBackground({ settings, width: 1280, height: 800, spread: false, progress: 0 }), null)
  assert.equal(readerBindingGutterBackground({ settings: {}, width: 1280, height: 800, spread: true, progress: 0 }), null)
  const gutter = readerBindingGutterBackground({ settings, width: 1280, height: 800, spread: true, progress: 0 })
  const g = readerBindingGeometry({ width: 1280, height: 800, spread: true, progress: 0, pages: 149, kit: readerBindingKit(settings) })
  const gw = (g.right - g.left) * 0.07
  const start = Math.round(640 - gw)
  const end = Math.round(640 + gw)
  const top = Math.round(g.top)
  const pageH = Math.round(g.top + g.pageH) - top
  assert.equal(gutter.size, `${640 - start}px ${pageH}px, ${end - 640}px ${pageH}px`)
  assert.equal(gutter.position, `${start}px ${top}px, 640px ${top}px`)
  assert.match(gutter.image, /^linear-gradient\(90deg, transparent 0, rgba\(255,255,255,0\.02\) 55%, rgba\(40,25,10,0\.132\) 80%, rgba\(20,12,5,0\.372\) 100%\), linear-gradient\(270deg, /)
})

test('both gutter shadows end on the shared device pixel of the pages, with no half-shaded column at the spine', () => {
  // The tablet: a 1691 CSS px viewport at 1.75 puts the unsnapped spine at device x 1479.625.
  const settings = { paperPlan: { binding: binding({ kit: 'paperback', pages: 149 }) } }
  const view = { settings, width: 1691, height: 1056, spread: true, progress: 0.5, bookPages: 460, devicePixelRatio: 1.75 }
  const gutter = readerBindingGutterBackground(view)
  const pages = readerBindingPageRects(view)
  const px = value => Number.parseFloat(value) * 1.75
  const [[leftX, topY], [spineX]] = gutter.position.split(', ').map(part => part.split(' ').map(px))
  const [[leftW, heightH], [rightW]] = gutter.size.split(', ').map(part => part.split(' ').map(px))
  close(leftX + leftW, 1480, 1e-3)
  close(spineX, 1480, 1e-3)
  close(pages.right.left * 1.75, 1480, 1e-3)
  close((pages.left.left + pages.left.width) * 1.75, 1480, 1e-3)
  for (const edge of [leftX, leftX + leftW, spineX + rightW, topY, topY + heightH]) close(edge, Math.round(edge), 1e-3)
  close(topY / 1.75, pages.left.top, 1e-3)
  close(heightH / 1.75, pages.left.height, 1e-3)
})

test('the blocks follow the reader page count; the text layout keeps the printed pages', () => {
  const s = settings({ binding: binding({ pages: 333 }) })
  const kit = readerBindingKit(s)
  assert.equal(readerBindingBlockPages(kit, 966), 966)
  assert.equal(readerBindingBlockPages(kit, null), 333)
  assert.equal(readerBindingBlockPages(kit, 1), 333)
  const view = { width: 2560, height: 1600, spread: true }
  const read = readerBindingGeometry({ ...view, progress: 1, pages: 966, kit })
  const printed = readerBindingGeometry({ ...view, progress: 1, pages: 333, kit })
  close(read.block, 74.19)
  assert.ok(read.leftBlock > 2.5 * printed.leftBlock)
  const r = readerBindingPageRects({ settings: s, ...view, progress: 1, bookPages: 966 })
  close(r.left.left, read.left, 0.5)
  assert.notEqual(r.left.left, readerBindingPageRects({ settings: s, ...view, progress: 1 }).left.left)
  assert.deepEqual(readerBindingCaptureRects({ settings: s, ...view, progress: 1, bookPages: 966 }).pages[0], r.left)
  assert.deepEqual(readerBindingTextLayout({ settings: s, ...view }), readerBindingTextLayout({ settings: s, ...view, bookPages: 966 }))
  const g = readerSurfacePageDecorationGeometry({
    settings: s, spreadMode: 'spread', foliateGap: '4.6%', bookProgress: 1, bookPages: 966,
    viewport: { width: 2560, height: 1600 },
  })
  assert.equal(g.bookPages, 966)
  assert.equal(g.pages.left.left, `${r.left.left}px`)
  assert.equal(readerSurfacePageDecorationGeometry({ settings: s, bookPages: 0 }).bookPages, null)
})
