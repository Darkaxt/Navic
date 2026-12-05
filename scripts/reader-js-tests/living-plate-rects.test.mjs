import { test } from 'node:test'
import assert from 'node:assert/strict'
// The bridge's imports touch document at load; stub it first.
globalThis.document ??= { querySelectorAll: () => [], createElement: () => ({ getContext: () => null }) }
const { readerLargestClientRect, readerLivingPlateRectsJson } = await import('../../composeApp/src/androidMain/assets/reader/navic-reader-illustration-bridge.js')

const box = (x, y, width, height) => ({ x, y, left: x, top: y, width, height, right: x + width, bottom: y + height })

// The tablet/emulator case: a 436x653 plate in a 653 px column, 0.49 px too tall, leaves an empty
// fragment at the top of the next column; the union box is two pages wide.
const plateImage = () => ({
  complete: true,
  parentElement: { getAttribute: () => 'ch01' },
  dataset: { navicLivingLoop: 'loop', navicSha256: 'sha' },
  getClientRects: () => [box(96, 0, 436, 653), box(722, 0, 436, 0)],
  getBoundingClientRect: () => box(96, 0, 1062, 653),
})

test('largestClientRectSkipsTheEmptyFragmentInTheNextColumn', () => {
  const rect = readerLargestClientRect(plateImage())
  assert.equal(rect.left, 96)
  assert.equal(rect.width, 436)
})

test('largestClientRectFallsBackToTheBoundingBoxWithoutFragments', () => {
  const rect = readerLargestClientRect({ getClientRects: () => [], getBoundingClientRect: () => box(1, 2, 3, 4) })
  assert.equal(rect.width, 3)
})

test('livingPlateRectIsTheImageOnItsOwnPage', () => {
  const image = plateImage()
  const doc = {
    body: { querySelectorAll: selector => selector.startsWith('img') ? [image] : [] },
    documentElement: { dataset: {} },
    querySelectorAll: () => [],
  }
  doc.defaultView = { frameElement: { isConnected: true, offsetWidth: 1280, offsetHeight: 653, getBoundingClientRect: () => box(0, 0, 1280, 653) } }
  globalThis.window = { innerWidth: 1280, innerHeight: 800, devicePixelRatio: 2 }
  try {
    const { plates } = JSON.parse(readerLivingPlateRectsJson({ view: { renderer: { getContents: () => [{ doc }] } } }))
    assert.equal(plates.length, 1)
    assert.equal(plates[0].left, 96)
    assert.equal(plates[0].width, 436)
  } finally {
    delete globalThis.window
  }
})
