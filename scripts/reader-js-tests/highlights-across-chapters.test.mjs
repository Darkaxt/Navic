import { test } from 'node:test'
import assert from 'node:assert/strict'

globalThis.window ??= globalThis
globalThis.document ??= {
  body: { dataset: {} },
  documentElement: { dataset: {}, style: {} },
  querySelector: () => null,
  querySelectorAll: () => [],
  createElement: () => ({ style: {}, dataset: {}, getContext: () => null }),
}
const { NavicReaderContentInteractionMethods } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-content-interactions.js')

// Like the engine: a mark is drawn only in the mounted chapter, and a new chapter starts empty.
const reader = () => {
  const host = {
    ...NavicReaderContentInteractionMethods,
    chapter: 'a',
    drawn: new Set(),
    async applyHighlight({ cfi }) {
      await null
      if (cfi.startsWith(this.chapter)) this.drawn.add(cfi)
    },
    view: { deleteAnnotation: async ({ value }) => host.drawn.delete(value) },
    async mount(chapter) {
      host.chapter = chapter
      host.drawn = new Set()
      await host.onOverlayCreated({ index: 0 })
    },
  }
  return host
}
const marks = (...cfis) => cfis.map(cfi => ({ id: cfi, cfi }))

test('everyChapterShowsItsMarksAgain', async () => {
  const host = reader()
  await host.applyHighlights(marks('a1', 'a2', 'b1'))
  assert.deepEqual([...host.drawn], ['a1', 'a2'])
  await host.mount('b')
  assert.deepEqual([...host.drawn], ['b1'])
  await host.mount('a')
  assert.deepEqual([...host.drawn], ['a1', 'a2'])
})

test('aDeletedMarkStaysAwayInEveryChapter', async () => {
  const host = reader()
  await host.applyHighlights(marks('a1', 'b1', 'b2'))
  await host.applyHighlights(marks('b2'))
  assert.deepEqual([...host.drawn], [])
  await host.mount('b')
  assert.deepEqual([...host.drawn], ['b2'])
})

test('aNewListStopsTheOldOne', async () => {
  const host = reader()
  const old = host.applyHighlights(marks('a1', 'a2', 'a3'))
  await host.applyHighlights(marks('a3'))
  await old
  await host.mount('a')
  assert.deepEqual([...host.drawn], ['a3'])
})

test('withoutMarksAChapterStaysEmpty', async () => {
  const host = reader()
  await host.mount('a')
  assert.deepEqual([...host.drawn], [])
})
