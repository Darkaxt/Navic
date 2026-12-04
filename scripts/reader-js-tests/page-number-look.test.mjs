import { test } from 'node:test'
import assert from 'node:assert/strict'

// Minimal DOM: helpers.js only needs element creation and inline styles for the page-number layer.
class FakeElement {
  constructor(tag) {
    this.tagName = tag
    this.children = []
    this.attributes = {}
    this.dataset = {}
    this.textContent = ''
    const styles = {}
    this.style = {
      values: styles,
      setProperty: (name, value) => { styles[name] = value },
      getPropertyValue: name => styles[name] ?? '',
      removeProperty: name => { delete styles[name] },
    }
  }
  setAttribute(name, value) { this.attributes[name] = String(value) }
  getAttribute(name) { return this.attributes[name] ?? null }
  append(child) { this.children.push(child) }
  replaceChildren() { this.children = [] }
  querySelector() { return null }
  querySelectorAll() { return [] }
  addEventListener() {}
}
globalThis.document ??= {
  body: new FakeElement('body'),
  documentElement: new FakeElement('html'),
  createElement: tag => new FakeElement(tag),
  querySelector: () => null,
  addEventListener() {},
}
globalThis.window ??= globalThis
globalThis.getComputedStyle ??= () => ({ getPropertyValue: () => '' })

const {
  applyReaderPageNumberLayer,
  readerFormatPageNumber,
  readerPageNumberLookKey,
  readerPageNumberEdgeInset,
} = await import('../../composeApp/src/androidMain/assets/reader/navic-reader-helpers.js')

test('the default look is unchanged: "12 / 966"', () => {
  assert.equal(readerFormatPageNumber(12, 966, {}), '12 / 966')
  assert.equal(readerFormatPageNumber(12, 966, undefined), '12 / 966')
  assert.equal(readerPageNumberLookKey({}), 'plain|total|center')
})

test('styles and the total switch combine', () => {
  assert.equal(readerFormatPageNumber(12, 966, { pageNumberTotal: false }), '12')
  assert.equal(readerFormatPageNumber(12, 966, { pageNumberStyle: 'dashes', pageNumberTotal: false }), '– 12 –')
  assert.equal(readerFormatPageNumber(12, 966, { pageNumberStyle: 'dashes' }), '– 12 / 966 –')
  assert.equal(readerFormatPageNumber(12, 966, { pageNumberStyle: 'dots', pageNumberTotal: false }), '· 12 ·')
  // An unknown style falls back to plain; an unknown total prints the page alone.
  assert.equal(readerFormatPageNumber(3, 0, { pageNumberStyle: 'roman' }), '3')
})

test('every look change changes the page-cache key', () => {
  const keys = new Set([
    {},
    { pageNumberTotal: false },
    { pageNumberStyle: 'dashes' },
    { pageNumberStyle: 'dots' },
    { pageNumberPosition: 'edge' },
  ].map(readerPageNumberLookKey))
  assert.equal(keys.size, 5)
})

test('the edge inset is the text column outer edge', () => {
  // Cased spread: gap = 2 * outer / W, content gap c = 2 * side / (container + 2 * side) -> outer + side.
  const W = 1280, outer = 30, side = 50
  const container = W - 2 * outer
  const pageBox = {
    viewportWidth: W,
    foliateGap: `${100 * 2 * outer / W}%`,
    foliateContentGap: `${100 * 2 * side / (container + 2 * side)}%`,
  }
  assert.equal(readerPageNumberEdgeInset(pageBox), outer + side)
  // No Foliate gap (an uncased single page): 6% of the width.
  assert.equal(readerPageNumberEdgeInset({ viewportWidth: 1000, foliateGap: null }), 60)
})

const presentation = overrides => ({
  spreadSlots: true,
  labels: [{ slot: 'left', text: '13' }, { slot: 'right', text: '14' }],
  pageCount: 224,
  fontFamily: 'serif',
  fontWeight: 400,
  letterSpacing: 0,
  wordSpacing: 0,
  blendMode: 'multiply',
  color: 'black',
  fontSize: '13px',
  bottom: '18px',
  ...overrides,
})

test('centred labels keep their old placement', () => {
  const layer = new FakeElement('div')
  applyReaderPageNumberLayer(layer, presentation())
  assert.deepEqual(layer.children.map(s => [s.style.values.left, s.style.values.right, s.style.values.transform]),
    [['25%', 'auto', 'translateX(-50%)'], ['75%', 'auto', 'translateX(-50%)']])
  const single = new FakeElement('div')
  applyReaderPageNumberLayer(single, presentation({ spreadSlots: false, labels: [{ slot: 'center', text: '7' }] }))
  assert.equal(single.style.values.left, '50%')
  assert.equal(single.style.values.transform, 'translateX(-50%)')
})

test('edge labels pin to the outer sides', () => {
  const layer = new FakeElement('div')
  applyReaderPageNumberLayer(layer, presentation({ edgeInset: 80 }))
  assert.deepEqual(layer.children.map(s => [s.style.values.left, s.style.values.right, s.style.values.transform]),
    [['80px', 'auto', 'none'], ['auto', '80px', 'none']])
  const odd = new FakeElement('div')
  applyReaderPageNumberLayer(odd, presentation({ spreadSlots: false, edgeInset: 60, labels: [{ slot: 'right', text: '7' }] }))
  assert.deepEqual([odd.style.values.left, odd.style.values.right, odd.style.values.transform], ['auto', '60px', 'none'])
  const even = new FakeElement('div')
  applyReaderPageNumberLayer(even, presentation({ spreadSlots: false, edgeInset: 60, labels: [{ slot: 'left', text: '8' }] }))
  assert.deepEqual([even.style.values.left, even.style.values.right], ['60px', 'auto'])
})
