import { test } from 'node:test'
import assert from 'node:assert/strict'

// navic-reader-helpers.js touches the page at import time; an inert stand-in is enough for a pure helper.
const inert = () => new Proxy(function () {}, {
  get: (_, key) => (key === Symbol.toPrimitive ? () => '' : inert()),
  apply: () => inert(),
  construct: () => inert(),
})
globalThis.document = inert()
globalThis.window = globalThis

const { readerPaperCanvasSpine, readerPaperTextureTransform } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-helpers.js')

// Skyward (polymer): the right page's artwork was rotated 180° (a net horizontal flip), which
// carried the sheen rim of the canvas's outer edge into the fold.
test('the fold is named in canvas space after the artwork flip', () => {
  assert.equal(readerPaperCanvasSpine('left', {}), 'right')
  assert.equal(readerPaperCanvasSpine('right', {}), 'left')
  assert.equal(readerPaperCanvasSpine('right', { rotate180: true }), 'right')
  assert.equal(readerPaperCanvasSpine('left', { mirrored: true }), 'left')
  assert.equal(readerPaperCanvasSpine('right', { mirrored: true, rotate180: true }), 'left')
  assert.equal(readerPaperCanvasSpine('full', { mirrored: true }), null)
})

test('a horizontal flip is exactly mirrored xor rotate180', () => {
  for (const mirrored of [false, true]) {
    for (const rotate180 of [false, true]) {
      const transform = readerPaperTextureTransform({ mirrored, rotate180 })
      const flipsX = (transform.includes('scaleX(-1)') ? 1 : 0) + (transform.includes('rotate(180deg)') ? 1 : 0)
      assert.equal(readerPaperCanvasSpine('left', { mirrored, rotate180 }), flipsX % 2 ? 'left' : 'right')
    }
  }
})
