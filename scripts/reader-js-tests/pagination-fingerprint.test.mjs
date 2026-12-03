import { test } from 'node:test'
import assert from 'node:assert/strict'

const { readerPaginationFingerprint } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-pagination-model.js')

const render = { publicationKey: 'book', viewportWidth: 1691, viewportHeight: 1056, runtimeVersion: 'r' }

// I Am Legend: a page map measured while its image-only first section still rendered as pages 1-2
// stayed cached after that section became a suppressed cover, so the book kept 216 pages.
test('suppressedCoverSectionsChangeTheFingerprint', () => {
  assert.notEqual(readerPaginationFingerprint({ ...render, coverSections: [0] }), readerPaginationFingerprint(render))
})

test('booksWithoutSuppressedCoversKeepTheirFingerprint', () => {
  assert.equal(readerPaginationFingerprint({ ...render, coverSections: [] }), readerPaginationFingerprint(render))
})

test('coverSectionOrderDoesNotMatter', () => {
  assert.equal(
    readerPaginationFingerprint({ ...render, coverSections: [2, 0] }),
    readerPaginationFingerprint({ ...render, coverSections: [0, 2] }),
  )
})

// A cased book lays its text inside the binding's page, so its page map is measured afresh.
test('casedTextBoxChangesTheFingerprint', () => {
  const box = { foliateGap: '2%', foliateContentGap: '6%' }
  const plain = readerPaginationFingerprint({ ...render, adaptivePageBox: box })
  assert.equal(readerPaginationFingerprint({ ...render, adaptivePageBox: { ...box, folioBottomPx: 40 } }), plain)
  assert.notEqual(readerPaginationFingerprint({ ...render, adaptivePageBox: { ...box, topMarginPx: 75, bottomMarginPx: 94 } }), plain)
})
