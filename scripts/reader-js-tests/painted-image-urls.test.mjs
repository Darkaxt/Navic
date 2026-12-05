import { test } from 'node:test'
import assert from 'node:assert/strict'
// The modules' imports touch document at load; stub it first.
globalThis.document ??= { querySelectorAll: () => [], createElement: () => ({ getContext: () => null }) }
const paint = await import('../../composeApp/src/androidMain/assets/reader/navic-reader-paper-plan-paint.js')
const { readerBlockLeafShapeKey } = await import('../../composeApp/src/androidMain/assets/reader/navic-reader-binding-block.js')

// #89: the page block's ~3.6 MB PNG went into the page as a data: URL, serialized and parsed again on
// every raster's decoration proof. It now goes in as a blob: URL named by a stable identity.
test('a painted image becomes a blob URL that proofs name by its identity', async () => {
  const created = [], revoked = []
  const saved = { create: URL.createObjectURL, revoke: URL.revokeObjectURL }
  URL.createObjectURL = blob => { created.push(blob); return `blob:https://app/${created.length}` }
  URL.revokeObjectURL = url => revoked.push(url)
  try {
    const canvas = { toBlob: (done, type) => done({ type }), toDataURL: () => assert.fail('no data: URL') }
    const url = await paint.readerPaintedImageUrl(canvas, 'block:abc:stack')
    assert.equal(url, 'blob:https://app/1')
    assert.equal(created[0].type, 'image/png')
    const css = `url("${url}") 0px 0px / 100% 100% no-repeat, url("blob:https://other/9")`
    assert.equal(paint.readerStablePaintedUrls(css),
      'url("navic-painted:block:abc:stack") 0px 0px / 100% 100% no-repeat, url("blob:https://other/9")')
    paint.releaseReaderPaintedImageUrl(url)
    assert.deepEqual(revoked, [url])
    assert.equal(paint.readerStablePaintedUrls(css), css)
    paint.releaseReaderPaintedImageUrl(url)
    assert.deepEqual(revoked, [url], 'released once')
  } finally {
    URL.createObjectURL = saved.create
    URL.revokeObjectURL = saved.revoke
  }
})

test('without blobs the painted image stays a data URL', async () => {
  const url = await paint.readerPaintedImageUrl({ toDataURL: type => `data:${type};base64,AA` }, 'x')
  assert.equal(url, 'data:image/png;base64,AA')
})

test('a leaf shape is keyed by its cut outlines, not the burn strength that changes every page', () => {
  const page = { width: 1200, height: 1500 }
  const cut = alpha => ({
    wear: { url: 'w.png', cut: 'w-cut.png', flipY: true },
    burn: { url: 'b.png', rim: 'r.png', cut: 'b-cut.png', flipY: false, alpha, board: 'board' },
  })
  assert.equal(readerBlockLeafShapeKey(cut(0.3), page, false, 10, 3), readerBlockLeafShapeKey(cut(0.8), page, false, 10, 3))
  const flipped = cut(0.3)
  flipped.burn.flipY = true
  assert.notEqual(readerBlockLeafShapeKey(flipped, page, false, 10, 3), readerBlockLeafShapeKey(cut(0.3), page, false, 10, 3))
  assert.notEqual(readerBlockLeafShapeKey({ wear: null, burn: null }, page, false, 10, 3), readerBlockLeafShapeKey(cut(0.3), page, false, 10, 3))
  assert.notEqual(readerBlockLeafShapeKey(cut(0.3), page, true, 10, 3), readerBlockLeafShapeKey(cut(0.3), page, false, 10, 3))
})
