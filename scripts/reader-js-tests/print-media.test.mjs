import { test } from 'node:test'
import assert from 'node:assert/strict'
import {
  readerPlateGround,
  readerPrintTransfer,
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

test('theGroundPrintsAsTheBareStock', () => {
  const ground = [240 / 255, 228 / 255, 200 / 255]
  const transfer = readerPrintTransfer(ground, 'pulp')
  const base = PaperStockBase.pulp
  for (let c = 0; c < 3; c++) {
    const levelled = Math.min(1, ground[c] * transfer.level[c])
    const printed = transfer.slope[c] * levelled + transfer.intercept[c]
    assert.ok(Math.abs(printed * 255 - base.rgb[c]) < 0.01, 'the ground becomes the page colour, so the paper shows through unchanged')
  }
  const black = transfer.intercept.map(value => value * 255)
  assert.ok(Math.abs(black[0] - (1 - base.ink) * base.rgb[0]) < 0.01, 'black prints at the stock\'s ink density')
})
