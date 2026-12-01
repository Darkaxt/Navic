import { test } from 'node:test'
import assert from 'node:assert/strict'

// A minimal canvas/DOM: enough for the stock painter's bookkeeping and its final pixel pass.
let paintedFill = [0, 0, 0]
const fakeContext = canvas => ({
  setTransform() {}, save() {}, restore() {}, fillRect() {}, beginPath() {}, arc() {}, fill() {},
  moveTo() {}, lineTo() {}, closePath() {}, stroke() {}, strokeRect() {}, drawImage() { canvas.drawImages++ },
  createPattern: () => ({}),
  createLinearGradient: () => ({ addColorStop() {} }),
  createRadialGradient: () => ({ addColorStop() {} }),
  getImageData: (x, y, w, h) => {
    const data = new Uint8ClampedArray(w * h * 4)
    for (let i = 0; i < data.length; i += 4) data.set([...paintedFill, 255], i)
    return { data }
  },
  putImageData(image) { canvas.pixels = image.data },
})
const fakeCanvas = () => {
  const canvas = {
    width: 0, height: 0, dataset: {}, attributes: {}, drawImages: 0, isConnected: false, parent: null,
    style: { setProperty() {} },
    setAttribute(name, value) { this.attributes[name] = value },
    replaceWith(other) { this.parent.child = other; other.parent = this.parent; other.isConnected = true; this.parent = null; this.isConnected = false },
  }
  canvas.getContext = () => fakeContext(canvas)
  return canvas
}
const fakeArtwork = () => ({
  child: null,
  querySelector() { return this.child },
  append(node) { this.child = node; node.parent = this; node.isConnected = true },
})
const images = []
globalThis.document = { createElement: () => fakeCanvas() }
globalThis.Image = class { constructor() { images.push(this) } }

const { paintReaderPaperStockArtwork, ReaderPaperStockTextureAlpha } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-paper-stock.js')
const { PaperStockBase } = await import('../../composeApp/src/androidMain/assets/reader/navic-reader-paper-effects.js')

const page = (artwork, overrides = {}) => paintReaderPaperStockArtwork(artwork, {
  stock: 'polymer', key: 'paper-pool:1', width: '50%', height: 40, viewportWidth: 60, viewportHeight: 40, ...overrides,
})

test('stockPaperIsDividedByTheStockColour', () => {
  paintedFill = PaperStockBase.polymer.rgb
  const canvas = page(fakeArtwork())
  assert.equal(canvas.width, 30, 'percentage widths resolve against the viewport')
  assert.equal(canvas.height, 40)
  assert.equal(canvas.dataset.navicPaperStockState, 'ready', 'polymer is procedural and never waits for a texture')
  assert.deepEqual(Array.from(canvas.pixels.slice(0, 4)), [255, 255, 255, 255], 'the bare stock multiplies as white over the stock-coloured page')
})

test('aReturningPageReusesItsPaintedCanvas', () => {
  paintedFill = PaperStockBase.polymer.rgb
  const first = fakeArtwork()
  const canvas = page(first, { key: 'paper-pool:2' })
  assert.equal(page(first, { key: 'paper-pool:2' }), canvas, 'an unchanged page keeps its canvas')
  const second = fakeArtwork()
  const copy = page(second, { key: 'paper-pool:2' })
  assert.notEqual(copy, canvas, 'a canvas shown elsewhere is copied, never moved out of its page')
  assert.equal(copy.drawImages, 1)
  assert.equal(copy.dataset.navicPaperStockKey, canvas.dataset.navicPaperStockKey)
  first.child.replaceWith(fakeCanvas())
  const third = fakeArtwork()
  assert.equal(page(third, { key: 'paper-pool:2' }), canvas, 'a detached cached canvas is reused directly')
})

test('aPageDrawnBeforeItsTextureRepaintsWhenTheTextureArrives', () => {
  paintedFill = PaperStockBase.rag.rgb
  const artwork = fakeArtwork()
  const canvas = page(artwork, { stock: 'rag', key: 'paper-pool:3', textureUrl: 'texture-a.jpg', textureAlpha: ReaderPaperStockTextureAlpha.bundled })
  assert.equal(canvas.dataset.navicPaperStockState, 'pending')
  assert.equal(canvas.drawImages, 0, 'nothing to draw before the decode')
  const image = images.find(candidate => candidate.src === 'texture-a.jpg')
  image.naturalWidth = 100
  image.naturalHeight = 100
  image.onload()
  assert.equal(canvas.dataset.navicPaperStockState, 'ready')
  assert.equal(canvas.drawImages, 1, 'the repaint draws the texture')
  assert.notEqual(canvas.dataset.navicPaperStockKey, page(fakeArtwork(), { stock: 'rag', key: 'paper-pool:4', textureUrl: 'texture-a.jpg' }).dataset.navicPaperStockKey)
})
