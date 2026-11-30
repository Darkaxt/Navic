import { test } from 'node:test'
import assert from 'node:assert/strict'
import {
  paperEventForPage,
  paperMarksForPage,
  paperHighlightStyle,
  normalizePaperStock,
  normalizePaperEffects,
  paperWearForPage,
  PaperBloodFamilies,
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
      if (mark.edge) continue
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
      // Border soaks (edge marks) may reach faintly under text by design; margin marks never do.
      if (mark.edge) continue
      assert.ok(!intersects(mark.rect, phoneText), `phone page ${page} ${JSON.stringify(mark.rect)}`)
    }
  }
  assert.ok(phoneDrawn > 20, `phoneDrawn=${phoneDrawn}`)
  const tight = { x: 30, y: 30, w: 940, h: 1540 }
  for (let page = 0; page < 500; page++) {
    assert.deepEqual(paperMarksForPage({
      bookKey: 'tight', pageIndex: page, effects: ['blood'], effectParams: PaperDefaultParams.effects,
      stockParams: PaperDefaultParams.stocks.rag, pageBox, textBox: tight,
    }).filter(mark => !mark.edge), [])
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

const bloodMarks = (bookKey, pages, box = pageBox, text = textBox) => {
  const out = []
  for (let page = 0; page < pages; page++) {
    out.push(...paperMarksForPage({
      bookKey, pageIndex: page, effects: ['blood'], effectParams: PaperDefaultParams.effects,
      stockParams: PaperDefaultParams.stocks.polymer, pageBox: box, textBox: text,
    }))
  }
  return out
}

test('bloodVariesWidelyInSizeAndShape', () => {
  // Owner: "much more variation in shapes and sizes".
  const marks = bloodMarks('variety', 3000)
  const mains = marks.filter(mark => mark.part === 0)
  const sides = mains.map(mark => mark.rect.w)
  assert.ok(Math.max(...sides) / Math.min(...sides) >= 4, `sides ${Math.min(...sides)}..${Math.max(...sides)}`)
  // Sizes skew small: most splats are below the middle of the range, a few are big.
  const mid = (Math.min(...sides) + Math.max(...sides)) / 2
  const median = [...sides].sort((a, b) => a - b)[Math.floor(sides.length / 2)]
  assert.ok(median < mid, `median ${median} mid ${mid}`)
  assert.ok(sides.some(side => side > mid))
  // Every family shows up, and squashed shapes too.
  const families = new Set(mains.map(mark => PaperBloodFamilies[mark.variant % PaperBloodFamilies.length]))
  assert.deepEqual([...families].sort(), [...PaperBloodFamilies].sort())
  assert.ok(mains.some(mark => mark.stretch < 0.65) && mains.some(mark => mark.stretch > 0.95))
  // Some events throw satellites, each smaller than its main splat and with its own seed.
  const satellites = marks.filter(mark => mark.part > 0)
  assert.ok(satellites.length > mains.length * 0.3, `satellites=${satellites.length} mains=${mains.length}`)
  for (const satellite of satellites) {
    const main = mains.find(mark => mark.sourcePage === satellite.sourcePage && mark.k === satellite.k)
    assert.ok(main && satellite.rect.w < main.rect.w && satellite.seed !== main.seed)
  }
})

test('seepageRepeatsTheWholeClusterMirrored', () => {
  const effectParams = { blood: { ...PaperDefaultParams.effects.blood, clusterMax: 3, seepPages: 1 } }
  const stockParams = PaperDefaultParams.stocks.pulp
  let checked = 0
  for (let page = 0; page < 400; page++) {
    const own = paperMarksForPage({ bookKey: 'cluster', pageIndex: page, effects: ['blood'], effectParams, stockParams, pageBox, textBox })
      .filter(mark => mark.sourcePage === page && mark.k === 0)
    if (own.length < 2) continue
    const next = paperMarksForPage({ bookKey: 'cluster', pageIndex: page + 1, effects: ['blood'], effectParams, stockParams, pageBox, textBox })
      .filter(mark => mark.sourcePage === page && mark.k === 1)
    assert.equal(next.length, own.length)
    next.forEach((mark, index) => {
      assert.equal(mark.seed, own[index].seed)
      assert.deepEqual(mark.rect, own[index].rect)
      assert.equal(mark.mirror, !own[index].mirror)
      assert.equal(mark.rotationDeg, (360 - own[index].rotationDeg) % 360)
      // Page-down seen from the mark's frame (rotate, then mirror) is unchanged on the reverse,
      // so drips still run down the page: the reverse is a page-space mirror, not a flip.
      const down = m => { const t = m.rotationDeg * Math.PI / 180; return [(m.mirror ? -1 : 1) * Math.sin(t), Math.cos(t)] }
      const [a, b] = [down(mark), down(own[index])]
      assert.ok(Math.abs(a[0] - b[0]) < 1e-9 && Math.abs(a[1] - b[1]) < 1e-9, `page ${page} part ${index} down ${a} vs ${b}`)
    })
    checked++
  }
  assert.ok(checked > 5, `checked=${checked}`)
})

test('waterSoaksInFromTheBorder', () => {
  const effectParams = PaperDefaultParams.effects
  const stockParams = PaperDefaultParams.stocks.pulp
  let edges = 0, margin = 0
  for (let page = 0; page < 3000; page++) {
    for (const outer of ['left', 'right']) {
      for (const mark of paperMarksForPage({ bookKey: 'water', pageIndex: page, effects: ['water'], effectParams, stockParams, pageBox, textBox, outer })) {
        if (!mark.edge) { margin++; continue }
        edges++
        const { rect } = mark
        // Anchored on the trim it soaks in from, never floating mid-page.
        const touches = rect.y <= 0 || rect.y + rect.h >= pageBox.h || rect.x <= 0 || rect.x + rect.w >= pageBox.w
        assert.ok(touches, JSON.stringify(mark))
        if (mark.edge.side === 'outer') assert.equal(rect.x <= 0, outer === 'left')
        assert.ok(mark.edge.depth <= PaperDefaultParams.effects.water.edgeDepthMax + 1e-9)
      }
    }
  }
  assert.ok(edges > 100 && margin > 100, `edges=${edges} margin=${margin}`)
})

test('wearIsBorderDamageSharedAcrossLeaves', () => {
  const params = PaperDefaultParams.effects.wear
  let dogEars = 0, tears = 0, chips = 0
  for (let page = 0; page < 2000; page++) {
    const wear = paperWearForPage({ bookKey: 'worn', pageIndex: page, params })
    assert.deepEqual(wear, paperWearForPage({ bookKey: 'worn', pageIndex: page, params }))
    assert.ok(wear.fray > 0)
    for (const item of [...wear.chips, ...wear.tears]) assert.ok(['top', 'bottom', 'outer'].includes(item.side))
    chips += wear.chips.length
    tears += wear.tears.length
    if (wear.dogEar) dogEars++
    // The thumb dirties the same stretch of fore-edge all through the book.
    assert.equal(wear.thumbAt, paperWearForPage({ bookKey: 'worn', pageIndex: 0, params }).thumbAt)
  }
  assert.ok(chips > 1000 && tears > 60 && dogEars > 60, `chips=${chips} tears=${tears} dogEars=${dogEars}`)
  // A dog-ear folds neighbouring leaves together: most dog-eared pages have a dog-eared neighbour.
  let runs = 0, eared = 0
  for (let page = 1; page < 1999; page++) {
    const here = paperWearForPage({ bookKey: 'worn', pageIndex: page, params }).dogEar
    if (!here) continue
    eared++
    const prev = paperWearForPage({ bookKey: 'worn', pageIndex: page - 1, params }).dogEar
    const next = paperWearForPage({ bookKey: 'worn', pageIndex: page + 1, params }).dogEar
    if ((prev && prev.corner === here.corner) || (next && next.corner === here.corner)) runs++
  }
  assert.ok(runs > eared * 0.5, `runs=${runs} eared=${eared}`)
  // Each dog-ear is one leaf: the flap on its front (even) page, the cut corner on its back page.
  for (let page = 0; page < 2000; page += 2) {
    const front = paperWearForPage({ bookKey: 'worn', pageIndex: page, params }).dogEar
    const back = paperWearForPage({ bookKey: 'worn', pageIndex: page + 1, params }).dogEar
    assert.equal(Boolean(front), Boolean(back), `page ${page}`)
    if (!front) continue
    assert.equal(front.under, false)
    assert.equal(back.under, true)
    assert.deepEqual({ ...front, under: true }, back)
  }
})

test('polymerHighlightShowsOnEveryTheme', () => {
  // screen over a light sheet is invisible; light and sepia must darken, dark may lighten.
  for (const theme of ['light', 'sepia']) {
    const style = paperHighlightStyle(PaperDefaultParams.stocks.polymer, theme)
    assert.notEqual(style.blend, 'screen', theme)
    assert.ok(Number(style.color.match(/, ([0-9.]+)\)$/)[1]) >= 0.3, style.color)
  }
  assert.equal(paperHighlightStyle(PaperDefaultParams.stocks.polymer, 'dark').blend, 'screen')
})
