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

const { waitForReaderRasterAssets } = await import('../../composeApp/src/androidMain/assets/reader/navic-reader-render-profile.js')
const { trackReaderPaperPlanPaint } = await import('../../composeApp/src/androidMain/assets/reader/navic-reader-paper-plan-paint.js')

test('a paint that swaps a layer image still lets the raster assets settle', async () => {
  trackReaderPaperPlanPaint(new Promise(resolve => setTimeout(() => {
    layer.image = 'url("data:image/png;base64,BBBB")'
    resolve()
  }, 5)))
  assert.equal(await waitForReaderRasterAssets(root), true)
  assert.deepEqual(loaded, ['data:image/png;base64,AAAA', 'data:image/png;base64,BBBB'])
})

test('a superseded wait reports failure', async () => {
  const first = waitForReaderRasterAssets(root)
  const second = waitForReaderRasterAssets(root)
  assert.equal(await first, false)
  assert.equal(await second, true)
})
