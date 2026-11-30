import { test } from 'node:test'
import assert from 'node:assert/strict'
import {
  paperEventForPage,
  paperMarksForPage,
  paperHighlightStyle,
  normalizePaperStock,
  normalizePaperEffects,
  PaperDefaultParams,
} from '../../composeApp/src/androidMain/assets/reader/navic-reader-paper-effects.js'

const pageBox = { w: 1000, h: 1600 }
const textBox = { x: 120, y: 140, w: 760, h: 1320 }

const intersects = (a, b) =>
  a.x < b.x + b.w && a.x + a.w > b.x && a.y < b.y + b.h && a.y + a.h > b.y

test('samePageSameDecorationAcrossCalls', () => {
  const input = {
    bookKey: 'bindery:4075',
    pageIndex: 42,
    effects: ['blood', 'wear'],
    effectParams: PaperDefaultParams.effects,
    stockParams: PaperDefaultParams.stocks.pulp,
    pageBox,
    textBox,
  }
  for (let page = 0; page < 200; page++) {
    const a = paperMarksForPage({ ...input, pageIndex: page })
    const b = paperMarksForPage({ ...input, pageIndex: page })
    assert.deepEqual(a, b)
  }
})

test('eventRateRoughlyOneInSeven', () => {
  const params = { ...PaperDefaultParams.effects.blood, eventRate: 1 / 7 }
  let events = 0
  for (let page = 0; page < 7000; page++) {
    if (paperEventForPage({ bookKey: 'b', pageIndex: page, effect: 'blood', params })) events++
  }
  assert.ok(events >= 850 && events <= 1150, `events=${events}`)
})

test('seepDecaysMirrorsAndStops', () => {
  const effectParams = { blood: { ...PaperDefaultParams.effects.blood, seepDecay: 0.5, seepPages: 3 } }
  const stockParams = { ...PaperDefaultParams.stocks.pulp, porosity: 0.8 }
  // Find a page with a blood event that has no event on the following 4 pages.
  let source = -1
  for (let page = 0; page < 5000 && source < 0; page++) {
    const ev = paperEventForPage({ bookKey: 'seep', pageIndex: page, effect: 'blood', params: effectParams.blood })
    if (!ev) continue
    let clear = true
    for (let n = 1; n <= 4; n++) {
      if (paperEventForPage({ bookKey: 'seep', pageIndex: page + n, effect: 'blood', params: effectParams.blood })) clear = false
    }
    if (clear) source = page
  }
  assert.ok(source >= 0)
  const marks = page => paperMarksForPage({
    bookKey: 'seep', pageIndex: page, effects: ['blood'], effectParams, stockParams, pageBox, textBox,
  }).filter(mark => mark.sourcePage === source)
  const [own] = marks(source)
  assert.ok(own, 'source page carries its mark')
  assert.equal(own.k, 0)
  const [k1] = marks(source + 1)
  const [k2] = marks(source + 2)
  assert.equal(k1.k, 1)
  assert.equal(k2.k, 2)
  assert.ok(Math.abs(k1.strength - own.strength * 0.4) < 1e-9)
  assert.ok(Math.abs(k2.strength - own.strength * 0.16) < 1e-9)
  assert.equal(k1.mirror, !own.mirror)
  assert.equal(k2.mirror, own.mirror)
  assert.ok(k2.blurPx > k1.blurPx && k1.blurPx > own.blurPx)
  assert.equal(marks(source + 4).length, 0)
})

test('polymerAndSootNeverSeep', () => {
  const polymer = { ...PaperDefaultParams.stocks.polymer, porosity: 0 }
  const pulp = PaperDefaultParams.stocks.pulp
  for (let page = 0; page < 1500; page++) {
    const polymerMarks = paperMarksForPage({
      bookKey: 'p', pageIndex: page, effects: ['blood', 'water'], effectParams: PaperDefaultParams.effects,
      stockParams: polymer, pageBox, textBox,
    })
    assert.ok(polymerMarks.every(mark => mark.k === 0))
    const sootMarks = paperMarksForPage({
      bookKey: 'p', pageIndex: page, effects: ['soot'], effectParams: PaperDefaultParams.effects,
      stockParams: pulp, pageBox, textBox,
    })
    assert.ok(sootMarks.every(mark => mark.k === 0))
  }
})

test('marksNeverIntersectTextBlock', () => {
  let drawn = 0
  for (let page = 0; page < 2000; page++) {
    const marks = paperMarksForPage({
      bookKey: 'margins', pageIndex: page, effects: ['blood', 'water', 'soot'],
      effectParams: PaperDefaultParams.effects, stockParams: PaperDefaultParams.stocks.rag, pageBox, textBox,
    })
    for (const mark of marks) {
      drawn++
      assert.ok(!intersects(mark.rect, textBox), `page ${page} ${JSON.stringify(mark.rect)}`)
      // May hang off the page edge (clipped by the renderer) but must stay visibly on the page.
      assert.ok(intersects(mark.rect, { x: 0, y: 0, ...pageBox }), `page ${page} off-page`)
    }
  }
  assert.ok(drawn > 100, `drawn=${drawn}`)
  // Phone-sized page with narrow margins still gets marks, overhanging the edge, never over text.
  const phone = { w: 400, h: 760 }
  const phoneText = { x: 22, y: 36, w: 356, h: 690 }
  let phoneDrawn = 0
  for (let page = 0; page < 500; page++) {
    for (const mark of paperMarksForPage({
      bookKey: 'phone', pageIndex: page, effects: ['blood'], effectParams: PaperDefaultParams.effects,
      stockParams: PaperDefaultParams.stocks.rag, pageBox: phone, textBox: phoneText,
    })) {
      phoneDrawn++
      assert.ok(!intersects(mark.rect, phoneText), `phone page ${page} ${JSON.stringify(mark.rect)}`)
    }
  }
  assert.ok(phoneDrawn > 20, `phoneDrawn=${phoneDrawn}`)
  const tight = { x: 30, y: 30, w: 940, h: 1540 }
  for (let page = 0; page < 500; page++) {
    assert.deepEqual(paperMarksForPage({
      bookKey: 'tight', pageIndex: page, effects: ['blood'], effectParams: PaperDefaultParams.effects,
      stockParams: PaperDefaultParams.stocks.rag, pageBox, textBox: tight,
    }), [])
  }
})

test('unknownValuesNormalize', () => {
  assert.equal(normalizePaperStock('papyrus'), 'modern')
  assert.equal(normalizePaperStock(undefined), 'modern')
  assert.equal(normalizePaperStock('Vellum'), 'vellum')
  assert.deepEqual(normalizePaperEffects(['blood', 'glitter', 'blood']), ['blood'])
  assert.deepEqual(normalizePaperEffects(null), [])
})

test('wearIsNotAnEvent', () => {
  for (let page = 0; page < 500; page++) {
    assert.equal(paperEventForPage({ bookKey: 'w', pageIndex: page, effect: 'wear', params: PaperDefaultParams.effects.wear }), null)
  }
})

test('highlightStyleFollowsStock', () => {
  const styles = Object.fromEntries(Object.entries(PaperDefaultParams.stocks).map(([stock, params]) =>
    [stock, paperHighlightStyle(params, 'sepia')]))
  assert.equal(styles.polymer.shape, 'glow')
  assert.ok(styles.vellum.color !== styles.polymer.color)
  assert.ok(['wash', 'underline', 'bar', 'glow'].includes(styles.rag.shape))
  // Dark theme returns a usable colour too.
  assert.match(paperHighlightStyle(PaperDefaultParams.stocks.vellum, 'dark').color, /^rgba\(/)
})
