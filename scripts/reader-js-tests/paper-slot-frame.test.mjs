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

const { readerPageSlotFrame, readerPageSlotFrameStyles, readerPageSlotOffset } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-paper-slot-frame.js')

// I Am Legend on the tablet: a cased spread inside a 1691x1056 viewport. Off-screen captures
// squashed a viewport-sized slot's paper into the pages' bounds (#88); the slot is sized to them.
const cased = {
  pages: {
    left: { left: '17.143px', top: '13.714px', width: '828.571px', height: '1026.86px' },
    right: { left: '845.714px', top: '13.714px', width: '823.429px', height: '1026.86px' },
  },
}

test('a cased spread slot covers exactly its two pages', () => {
  const frame = readerPageSlotFrame(['left', 'right'], cased, 1691, 1056)
  assert.equal(frame.left, 17.143)
  assert.equal(frame.top, 13.714)
  assert.ok(Math.abs(frame.width - 1652) < 1e-9)
  assert.ok(Math.abs(frame.height - 1026.86) < 1e-9)
  assert.equal(readerPageSlotOffset(cased.pages.right.left, frame.left, 1691), `${845.714 - 17.143}px`)
  assert.equal(readerPageSlotOffset(cased.pages.left.top, frame.top, 1056), '0px')
})

test('a one-page slot is that page, so its artwork sits at the slot origin', () => {
  const frame = readerPageSlotFrame(['right'], cased, 1691, 1056)
  assert.equal(frame.left, 845.714)
  assert.equal(readerPageSlotOffset(cased.pages.right.left, frame.left, 1691), '0px')
})

test('without geometry the spread fills the viewport, as before', () => {
  assert.deepEqual(readerPageSlotFrame(['left', 'right'], null, 1600, 1000), { left: 0, top: 0, width: 1600, height: 1000 })
  assert.deepEqual(readerPageSlotFrame(['full'], {}, 800, 1000), { left: 0, top: 0, width: 800, height: 1000 })
  assert.deepEqual(readerPageSlotFrame(['right'], null, 1600, 1000), { left: 800, top: 0, width: 800, height: 1000 })
  assert.deepEqual(readerPageSlotFrame([], null, 1600, 1000), { left: 0, top: 0, width: 1600, height: 1000 })
})

test('the frame styles replace the viewport inset', () => {
  assert.deepEqual(readerPageSlotFrameStyles({ left: 17.143, top: 13.714, width: 1652, height: 1027 }), {
    inset: 'auto', left: '17.143px', top: '13.714px', width: '1652px', height: '1027px',
  })
})
