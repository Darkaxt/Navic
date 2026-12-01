import { test } from 'node:test'
import assert from 'node:assert/strict'
import {
  readerPlateGround,
  readerPrintPixels,
  printReaderDocumentMedia,
  readerDocumentPrintsSettled,
  waitForReaderViewPrints,
} from '../../composeApp/src/androidMain/assets/reader/navic-reader-print-media.js'
import { PaperStockBase } from '../../composeApp/src/androidMain/assets/reader/navic-reader-paper-effects.js'

const pixels = (count, rgb, alpha = 255) => {
  const data = new Uint8ClampedArray(count * 4)
  for (let i = 0; i < data.length; i += 4) data.set([...rgb, alpha], i)
  return data
}
const join = (...parts) => {
  const data = new Uint8ClampedArray(parts.reduce((sum, part) => sum + part.length, 0))
  let offset = 0
  for (const part of parts) { data.set(part, offset); offset += part.length }
  return data
}

test('aCreamGroundIsLevelledPerChannel', () => {
  const ground = readerPlateGround(join(pixels(900, [40, 30, 20]), pixels(100, [240, 228, 200])))
  assert.deepEqual(ground.map(value => Math.round(value * 255)), [240, 228, 200], 'the ground is the brightest pixels\' own mean colour, per channel')
})

test('aDarkPlateKeepsItsColours', () => {
  assert.deepEqual(readerPlateGround(pixels(500, [90, 80, 70])), [1, 1, 1])
})

test('transparentPixelsDoNotSetTheGround', () => {
  const ground = readerPlateGround(join(pixels(500, [255, 255, 255], 0), pixels(500, [230, 230, 230])))
  assert.deepEqual(ground.map(value => Math.round(value * 255)), [230, 230, 230])
})

const over = (pixel, paper) => [0, 1, 2].map(c => {
  const a = pixel[3] / 255
  return a * pixel[c] + (1 - a) * paper[c]
})

test('theGroundGoesTransparentSoThePaperShows', () => {
  const data = join(pixels(1, [240, 228, 200]))
  readerPrintPixels(data, [240 / 255, 228 / 255, 200 / 255], 'pulp')
  assert.equal(data[3], 0)
})

test('overStockPaperThePrintIsPaperTimesTheVeiledPicture', () => {
  const base = PaperStockBase.pulp
  for (const rgb of [[0, 0, 0], [120, 60, 30], [200, 210, 90], [250, 250, 250]]) {
    const data = join(pixels(1, rgb))
    readerPrintPixels(data, [1, 1, 1], 'pulp')
    const shown = over(data, base.rgb)
    for (let c = 0; c < 3; c++) {
      const expected = base.rgb[c] * (base.ink * rgb[c] / 255 + 1 - base.ink)
      assert.ok(Math.abs(shown[c] - expected) <= 1.5, `${rgb} channel ${c}: ${shown[c]} vs ${expected}`)
    }
  }
})

test('halfTransparentPixelsKeepTheirCoverage', () => {
  const base = PaperStockBase.modern
  const data = join(pixels(1, [0, 0, 0], 128))
  readerPrintPixels(data, [1, 1, 1], 'modern')
  const shown = over(data, base.rgb)
  const expected = base.rgb[0] * (1 - 128 / 255 * base.ink)
  assert.ok(Math.abs(shown[0] - expected) <= 1.5)
})

const loadingPicture = listeners => {
  const image = {
    complete: false,
    naturalWidth: 0,
    attributes: {},
    getAttribute(name) { return this.attributes[name] ?? null },
    setAttribute(name, value) { this.attributes[name] = String(value) },
    hasAttribute(name) { return name in this.attributes },
    removeAttribute(name) { delete this.attributes[name] },
    addEventListener(type, listener) { listeners[type] = listener },
  }
  const doc = { body: {}, querySelectorAll: () => [image] }
  image.ownerDocument = doc
  return doc
}

test('aRasterWaitsForPrintsUntilEachPictureGivesUp', async () => {
  const listeners = {}
  const doc = loadingPicture(listeners)
  assert.equal(printReaderDocumentMedia(doc, 'pulp'), 1)
  let settled = false
  const wait = readerDocumentPrintsSettled(doc).then(() => { settled = true })
  await Promise.resolve()
  assert.equal(settled, false, 'a picture still loading keeps the raster waiting')
  listeners.error()
  await wait
  assert.equal(settled, true)
  assert.equal((await readerDocumentPrintsSettled(doc)).length, 0)
})

test('aPreviewViewWaitsForItsDocumentsPrints', async () => {
  const listeners = {}
  const doc = loadingPicture(listeners)
  const view = { renderer: { getContents: () => [{ doc }] } }
  printReaderDocumentMedia(doc, 'modern')
  let done = false
  const wait = waitForReaderViewPrints(view).then(value => { done = value })
  await Promise.resolve()
  assert.equal(done, false)
  listeners.error()
  await wait
  assert.equal(done, true, 'it reports that it waited')
  assert.equal(await waitForReaderViewPrints(view), false, 'nothing pending, nothing to wait for')
})
