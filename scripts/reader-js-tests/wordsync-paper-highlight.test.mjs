import { test } from 'node:test'
import assert from 'node:assert/strict'

// A minimal SVG DOM: enough for the highlight draws' attributes, styles and children.
const fakeElement = tag => ({
  tag,
  attributes: {},
  style: {},
  children: [],
  setAttribute(name, value) { this.attributes[name] = String(value) },
  getAttribute(name) { return this.attributes[name] ?? null },
  append(child) { this.children.push(child) },
})
globalThis.document = { createElementNS: (_, tag) => fakeElement(tag) }

const {
  readerDrawMediaOverlayMarker,
  readerDrawMediaOverlaySelection,
  readerMediaOverlayHighlightColorForSettings,
  readerMediaOverlayHighlightDrawForSettings,
  readerWhispersyncPaperHighlight,
} = await import('../../composeApp/src/androidMain/assets/reader/navic-reader-overlay-paint.js')
const { PaperDefaultParams, paperHighlightStyle } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-paper-effects.js')

const word = [{ left: 100, top: 200, width: 60, height: 20 }]

test('matchPaperPicksTheStockHighlight', () => {
  for (const [stock, params] of Object.entries(PaperDefaultParams.stocks)) {
    const settings = { whispersyncHighlightMatchPaper: true, paperStock: stock, whispersyncHighlightColorArgb: 0x6638BDF8 }
    const expected = paperHighlightStyle(params)
    assert.deepEqual(readerWhispersyncPaperHighlight(settings), expected, stock)
    assert.equal(readerMediaOverlayHighlightColorForSettings(settings), expected.color, stock)
    const group = readerMediaOverlayHighlightDrawForSettings({ ...settings, whispersyncHighlightStyle: 'marker' })(word, { color: expected.color })
    assert.equal(group.style.mixBlendMode, expected.blend, stock)
    assert.equal(group.attributes.fill, expected.color, stock)
    // The flow head grows each shape by its width: paper shapes stay rects.
    assert.ok(group.children.length === 1 && group.children[0].tag === 'rect', stock)
    assert.ok(Number(group.children[0].attributes.width) > 0, stock)
  }
})

test('matchPaperUnknownStockFallsBackToModern', () => {
  const style = readerWhispersyncPaperHighlight({ whispersyncHighlightMatchPaper: true, paperStock: '' })
  assert.deepEqual(style, paperHighlightStyle(PaperDefaultParams.stocks.modern))
})

test('explicitColourKeepsTodaysHighlight', () => {
  for (const matchPaper of [false, undefined]) {
    const settings = { whispersyncHighlightMatchPaper: matchPaper, paperStock: 'polymer', whispersyncHighlightColorArgb: 0x6638BDF8 }
    assert.equal(readerWhispersyncPaperHighlight(settings), null)
    assert.equal(readerMediaOverlayHighlightColorForSettings(settings), 'rgba(56, 189, 248, 0.4)')
    assert.equal(readerMediaOverlayHighlightDrawForSettings(settings), readerDrawMediaOverlaySelection)
    assert.equal(
      readerMediaOverlayHighlightDrawForSettings({ ...settings, whispersyncHighlightStyle: 'marker' }),
      readerDrawMediaOverlayMarker
    )
  }
  assert.equal(readerMediaOverlayHighlightColorForSettings({}), 'rgba(246, 195, 67, 0.4)')
})

const drawPaper = stock => {
  const settings = { whispersyncHighlightMatchPaper: true, paperStock: stock }
  return readerMediaOverlayHighlightDrawForSettings(settings)(word, { color: readerMediaOverlayHighlightColorForSettings(settings) })
}

test('paperShapesFollowTheLab', () => {
  const rag = drawPaper('rag').children[0].attributes // underline: a thin strip at the word's foot
  assert.equal(Number(rag.height), 2.2)
  assert.equal(Number(rag.y), 200 + 20 - 1)
  const austerity = drawPaper('austerity').children[0].attributes // bar padded 2px
  assert.deepEqual([austerity.x, austerity.width].map(Number), [98, 64])
  assert.equal(austerity.rx, undefined)
  const modern = drawPaper('modern').children[0].attributes // rounded wash
  assert.deepEqual([modern.x, modern.y, modern.width, modern.rx].map(Number), [97, 199, 66, 5])
})

test('polymerBacklightIsSoftAndMaskedWithItsSpread', () => {
  const group = drawPaper('polymer')
  assert.match(group.style.filter, /^blur\(\d+(\.\d+)?px\)$/)
  const rect = group.children[0].attributes
  assert.equal(Number(rect.rx), 10)
  assert.ok(Number(group.attributes['data-navic-highlight-spread']) >= 9)
  assert.equal(drawPaper('modern').attributes['data-navic-highlight-spread'], undefined)
})
