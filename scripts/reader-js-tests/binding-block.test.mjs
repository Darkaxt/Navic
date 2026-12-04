import { test } from 'node:test'
import assert from 'node:assert/strict'
import {
  ReaderBindingBlockMaxLeaves,
  readerBindingBlockSpec,
  readerBindingGeometry,
  readerBindingKit,
} from '../../composeApp/src/androidMain/assets/reader/navic-reader-binding.js'

const kit = readerBindingKit({
  paperPlan: {
    version: 5, effects: [],
    binding: { kit: 'cloth', frame: 32, hinge: 10, cap: 34, band: { t: 24, r: 28, b: 26, l: 29 }, pages: 1010, images: { left: 'l.png', spine: 's.png', right: 'r.png' } },
  },
})
const close = (a, b) => assert.ok(Math.abs(a - b) < 1e-9, `${a} != ${b}`)
const geometry = (spread, progress = 0.5) => readerBindingGeometry({ width: 1480, height: 924, spread, progress, pages: 990, kit })

test('a spread block sits outside its page, beside it and under it, with no gap at the corner', () => {
  const g = geometry(true)
  const right = readerBindingBlockSpec(g, 'right', g.unit)
  assert.equal(right.page.left, g.mid)
  assert.equal(right.page.width, g.right - g.mid)
  assert.equal(right.sideBox.x, g.right)
  assert.equal(right.sideBox.w, g.rightBlock + right.pad)
  assert.equal(right.sideBox.h, g.pageH + g.bottomBlock + right.pad)
  assert.equal(right.bottomBox.y, g.top + g.pageH)
  assert.equal(right.bottomBox.x + right.bottomBox.w, right.sideBox.x)
  const left = readerBindingBlockSpec(g, 'left', g.unit)
  assert.equal(left.page.left, g.left)
  assert.equal(left.sideBox.x + left.sideBox.w, g.left)
  // The stack box spans the page and both strips: the leaves lie under the whole page.
  for (const spec of [right, left]) {
    assert.equal(spec.stackBox.y, g.top)
    assert.equal(spec.stackBox.h, g.pageH + g.bottomBlock + spec.pad)
    assert.ok(spec.stackBox.x <= spec.page.left && spec.stackBox.x + spec.stackBox.w >= spec.page.left + spec.page.width)
  }
  assert.equal(right.stackBox.x + right.stackBox.w, right.sideBox.x + right.sideBox.w)
  assert.equal(left.stackBox.x, left.sideBox.x)
  assert.equal(left.bottomBox.x, g.left)
})

test('a block shows one leaf per edge line, a thousand pages no more than the deepest stack', () => {
  const g = geometry(true)
  for (const side of ['left', 'right']) {
    const spec = readerBindingBlockSpec(g, side, g.unit)
    assert.ok(spec.leaves >= 1 && spec.leaves <= ReaderBindingBlockMaxLeaves)
  }
  const single = readerBindingBlockSpec(geometry(false), 'right', 1)
  assert.equal(single.page.left, geometry(false).left)
})

test('the block leaves are the same for every book: stepping outward and down, carrying their own pages', async () => {
  const { readerBlockLeaves } = await import('../../composeApp/src/androidMain/assets/reader/navic-reader-binding-block.js')
  const g = geometry(true)
  const spec = readerBindingBlockSpec(g, 'right', g.unit)
  const leaves = readerBlockLeaves(spec)
  assert.equal(leaves.length, spec.leaves)
  assert.deepEqual(readerBlockLeaves(spec), leaves)
  const step = spec.block / spec.leaves
  leaves.forEach((leaf, i) => {
    assert.ok(Math.abs(leaf.dx - (i + 1) * step) <= 0.3 * step + 1e-9)
    close(leaf.dy, (i + 1) * spec.bottom / spec.leaves)
    assert.equal(leaf.page % 2, 1)
  })
  const left = readerBlockLeaves(readerBindingBlockSpec(g, 'left', g.unit))
  assert.ok(left.every(leaf => leaf.page % 2 === 0))
})

test('the painter keys the block as one stack image', async () => {
  const { readerBindingBlockPainter } = await import('../../composeApp/src/androidMain/assets/reader/navic-reader-binding-block.js')
  const saved = globalThis.document
  globalThis.document = { createElement: () => { throw new Error('no canvas here') }, querySelectorAll: () => [] }
  try {
    const g = geometry(true)
    const result = readerBindingBlockPainter({}, 990)(readerBindingBlockSpec(g, 'right', g.unit))
    assert.ok(result.key)
    assert.deepEqual(Object.keys(result).sort(), ['key', 'stack'])
  } finally {
    globalThis.document = saved
  }
})
