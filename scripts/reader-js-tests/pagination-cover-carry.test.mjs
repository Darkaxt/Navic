import { test } from 'node:test'
import assert from 'node:assert/strict'

// The pagination module only needs a bare DOM to load.
globalThis.window ??= globalThis
globalThis.document ??= {
  body: {}, documentElement: {}, createElement: () => ({ style: {}, dataset: {} }), querySelector: () => null, addEventListener() {},
}

const { NavicReaderPaginationMethods: methods } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-pagination.js')
const { readerPaginationFingerprint, readerBuildPaginationProfile } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-pagination-model.js')

const render = { publicationKey: 'book', viewportWidth: 1280, viewportHeight: 800, runtimeVersion: 'r' }

const reader = covers => {
  const self = {
    ...methods,
    suppressedCoverSectionIndexes: new Set(covers),
    written: null,
    readerPaginationRenderMetadata(coverSections = self.suppressedCoverSectionIndexes) {
      return { ...render, coverSections: [...coverSections] }
    },
    writeCachedPaginationProfile(profile) { self.written = profile },
  }
  return self
}

// Measured at open, before the image-only first section was recognised as the cover.
const measured = reader([])
const measuredFingerprint = readerPaginationFingerprint(measured.readerPaginationRenderMetadata())
const complete = measured.paginationProfileWithCommitReceiptAuthority(readerBuildPaginationProfile({
  fingerprint: measuredFingerprint,
  chapters: [
    { spineIndex: 0, href: 'cover.html', pageCount: 2, source: 'observed' },
    { spineIndex: 1, href: 'title.html', pageCount: 1, source: 'observed' },
    { spineIndex: 2, href: 'one.html', pageCount: 40, source: 'observed' },
    { spineIndex: 3, href: 'two.html', pageCount: 30, source: 'observed' },
  ],
  render: measured.readerPaginationRenderMetadata(),
}))

test('a late cover keeps the measured page map without the cover pages', () => {
  const live = reader([0])
  const fingerprint = readerPaginationFingerprint(live.readerPaginationRenderMetadata())
  assert.notEqual(fingerprint, measuredFingerprint)
  const carried = live.readerPaginationProfileAcrossCoverChange(complete, fingerprint)
  assert.equal(carried.pageCount, 71)
  assert.equal(carried.fingerprint, fingerprint)
  assert.equal(carried.estimatedChapterCount, 0)
  assert.deepEqual(carried.chapters.map(chapter => [chapter.spineIndex, chapter.pageStartIndex]), [[1, 0], [2, 1], [3, 41]])
  assert.ok(live.isCompletePaginationProfile(carried))
  assert.equal(live.written, carried)
})

test('any other layout change still needs a fresh measurement', () => {
  const live = reader([0])
  live.readerPaginationRenderMetadata = (coverSections = live.suppressedCoverSectionIndexes) =>
    ({ ...render, fontSizePercent: 150, coverSections: [...coverSections] })
  const fingerprint = readerPaginationFingerprint(live.readerPaginationRenderMetadata())
  assert.equal(live.readerPaginationProfileAcrossCoverChange(complete, fingerprint), null)
  // An estimated profile is never carried either.
  const estimated = { ...complete, estimatedChapterCount: 3 }
  assert.equal(reader([0]).readerPaginationProfileAcrossCoverChange(estimated, fingerprint), null)
  // No new cover: nothing to carry.
  assert.equal(reader([]).readerPaginationProfileAcrossCoverChange(complete, measuredFingerprint), null)
})

// Tom Bombadil: the profiler already skipped the cover section, so only the fingerprint moved.
test('a late cover the measurement never counted keeps the whole page map', () => {
  const live = reader([0])
  const fingerprint = readerPaginationFingerprint(live.readerPaginationRenderMetadata())
  const withoutCover = { ...complete, chapters: complete.chapters.filter(chapter => chapter.spineIndex !== 0) }
  const carried = live.readerPaginationProfileAcrossCoverChange(withoutCover, fingerprint)
  assert.equal(carried.pageCount, 71)
  assert.equal(carried.fingerprint, fingerprint)
})
