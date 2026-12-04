import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readerPaginationPooledUnitsPerPage } from '../../composeApp/src/androidMain/assets/reader/navic-reader-pagination-model.js'

test('unmeasured chapters use the density of every laid-out chapter, not just the open one', () => {
  // A nearly empty title page (2 pages for 300 units) beside a full chapter (40 pages for 60000).
  const measured = [{ size: 300, pageCount: 2 }, { size: 60000, pageCount: 40 }, { size: 9000, pageCount: 0 }]
  assert.equal(readerPaginationPooledUnitsPerPage(measured), 60300 / 42)
  // The title page alone would make a 120000-unit book 800 pages; pooled it is about 84.
  assert.equal(Math.ceil(120000 / readerPaginationPooledUnitsPerPage(measured)), 84)
})

test('nothing measured gives null, so the caller keeps its own fallback', () => {
  assert.equal(readerPaginationPooledUnitsPerPage([]), null)
  assert.equal(readerPaginationPooledUnitsPerPage([{ size: 0, pageCount: 3 }, { size: 500, pageCount: 0 }]), null)
  assert.equal(readerPaginationPooledUnitsPerPage(null), null)
})
