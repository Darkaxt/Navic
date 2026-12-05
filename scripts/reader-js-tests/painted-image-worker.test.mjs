import { test } from 'node:test'
import assert from 'node:assert/strict'
// #89: the page block's PNG is encoded by a worker, off the page's main thread.
globalThis.document ??= { querySelectorAll: () => [], createElement: () => ({ getContext: () => null }) }
const posted = []
let fail = false
globalThis.OffscreenCanvas = class {}
globalThis.createImageBitmap = async canvas => ({ from: canvas })
globalThis.Worker = class {
  constructor(url) { this.url = String(url) }
  postMessage(message, transfer) {
    posted.push({ url: this.url, message, transfer })
    queueMicrotask(() => fail ? this.onerror(new Error('boom')) : this.onmessage({ data: { id: message.id, blob: { type: 'image/png', worker: true } } }))
  }
  terminate() {}
}
URL.createObjectURL = blob => `blob:https://app/${blob.worker ? 'worker' : 'page'}`
const paint = await import('../../composeApp/src/androidMain/assets/reader/navic-reader-paper-plan-paint.js')

test('a painted image is encoded by the PNG worker, not the page', async () => {
  const canvas = { toBlob: () => assert.fail('encoded on the page'), toDataURL: () => assert.fail('data URL') }
  assert.equal(await paint.readerPaintedImageUrl(canvas, 'block:a:stack'), 'blob:https://app/worker')
  assert.match(posted[0].url, /navic-reader-png-worker\.js$/)
  assert.deepEqual(posted[0].transfer, [posted[0].message.bitmap])
  assert.equal(posted[0].message.bitmap.from, canvas)
})

test('a failing worker leaves the page to encode the image', async () => {
  fail = true
  const canvas = { toBlob: done => done({ type: 'image/png' }) }
  assert.equal(await paint.readerPaintedImageUrl(canvas, 'block:b:stack'), 'blob:https://app/page')
  assert.equal(await paint.readerPaintedImageUrl(canvas, 'block:c:stack'), 'blob:https://app/page')
  assert.equal(posted.length, 2, 'no worker after it failed')
})
