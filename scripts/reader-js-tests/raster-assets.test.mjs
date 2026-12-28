import { test } from 'node:test'
import assert from 'node:assert/strict'

// A page with one surface layer, whose image a tracked paint swaps when it finishes (as the
// case's page blocks do): the raster asset wait must load the new image, not fail.
const layer = { tagName: 'DIV', className: '', image: 'url("data:image/png;base64,AAAA")', querySelectorAll: () => [] }
layer.getBoundingClientRect = () => ({ left: 0, top: 0, width: 10, height: 10 })
const root = {
  querySelector: selector => (selector.includes('surface-paper-texture-layer') ? layer : null),
}
globalThis.document = { baseURI: 'https://appassets.androidplatform.net/reader/', ...root }
globalThis.getComputedStyle = el => ({ getPropertyValue: p => (p === 'background-image' ? el.image : '') })
const loaded = []
globalThis.Image = class {
  set src(url) { loaded.push(url); queueMicrotask(() => this.onload()) }
}

const { readerTextSettingsProof, waitForReaderRasterAssets } = await import('../../composeApp/src/androidMain/assets/reader/navic-reader-render-profile.js')
const { readerPaintedImageUrl, trackReaderPaperPlanPaint } = await import('../../composeApp/src/androidMain/assets/reader/navic-reader-paper-plan-paint.js')

test('a paint that swaps a layer image still lets the raster assets settle', async () => {
  trackReaderPaperPlanPaint(new Promise(resolve => setTimeout(() => {
    layer.image = 'url("data:image/png;base64,BBBB")'
    resolve()
  }, 5)))
  assert.equal(await waitForReaderRasterAssets(root), true)
  assert.deepEqual(loaded, ['data:image/png;base64,AAAA', 'data:image/png;base64,BBBB'])
})

// #129: these settings can move words without changing any measured style or size.
test('text settings give a background page its own key, and the defaults keep the stored one', () => {
  const defaults = { fontWeight: 400, letterSpacing: 0, wordSpacing: 0, indent: 0, headingFontSize: 1 }
  assert.equal(readerTextSettingsProof(defaults), null)
  assert.equal(readerTextSettingsProof(undefined), null)
  const changed = [{ fontWeight: 500 }, { letterSpacing: 0.5 }, { wordSpacing: 1 }, { indent: 1.5 },
    { headingFontSize: 1.2 }, { publisherStyles: true }]
    .map(change => readerTextSettingsProof({ ...defaults, ...change }))
  assert.equal(new Set([null, ...changed]).size, changed.length + 1)
})

test('a superseded wait reports failure', async () => {
  const first = waitForReaderRasterAssets(root)
  const second = waitForReaderRasterAssets(root)
  assert.equal(await first, false)
  assert.equal(await second, true)
})

// #89: the decoration proof names painted blob images by a stable label (navic-painted:...); the
// images to load must still be the real blob URLs, or the page's CSP refuses them and preparation fails.
test('a painted blob image is loaded by its real URL, not its proof label', async () => {
  const saved = URL.createObjectURL
  URL.createObjectURL = () => 'blob:https://appassets.androidplatform.net/painted-1'
  try {
    const url = await readerPaintedImageUrl({ toBlob: done => done({ type: 'image/png' }) }, 'block:k:stack')
    layer.image = `url("${url}")`
    loaded.length = 0
    assert.equal(await waitForReaderRasterAssets(root), true)
    assert.deepEqual(loaded, [url])
  } finally {
    URL.createObjectURL = saved
  }
})
