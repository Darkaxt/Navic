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
