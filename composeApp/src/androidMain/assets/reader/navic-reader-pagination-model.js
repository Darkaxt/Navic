import {
  readerHrefMatches,
  stableHash,
} from './navic-reader-identity.js'

export {
  readerPageLocatorForVisualIndex,
  readerPageTurnPlan,
  readerPhysicalPageSide,
} from './navic-reader-page-turn-model.js'

export const ReaderPaginationProfileVersion = 'navic-pagination-v1'

const readerPaginationNumber = (value, fallback = null) => {
  const number = Number(value)
  return Number.isFinite(number) ? number : fallback
}

const readerPaginationInteger = (value, fallback = null) => {
  const number = readerPaginationNumber(value)
  return Number.isFinite(number) ? Math.round(number) : fallback
}

export const readerPaginationRenderState = input => ({
  version: ReaderPaginationProfileVersion,
  publicationKey: String(input?.publicationKey || ''),
  contentKey: String(input?.contentKey || ''),
  viewportWidth: readerPaginationInteger(input?.viewportWidth, 0),
  viewportHeight: readerPaginationInteger(input?.viewportHeight, 0),
  deviceScaleFactor: readerPaginationNumber(input?.deviceScaleFactor, 1),
  orientation: String(input?.orientation || ''),
  spreadMode: String(input?.spreadMode || ''),
  flowMode: String(input?.flowMode || ''),
  fontSource: String(input?.fontSource || ''),
  fontFamily: String(input?.fontFamily || ''),
  customFontFamily: String(input?.customFontFamily || ''),
  customFontUrl: String(input?.customFontUrl || ''),
  fontSizePercent: readerPaginationInteger(input?.fontSizePercent, 140),
  lineHeight: readerPaginationNumber(input?.lineHeight, 1),
  paragraphSpacingPercent: readerPaginationInteger(input?.paragraphSpacingPercent, 0),
  marginPercent: readerPaginationInteger(input?.marginPercent, 0),
  fontWeight: readerPaginationNumber(input?.fontWeight, 400),
  letterSpacing: readerPaginationNumber(input?.letterSpacing, 0),
  wordSpacing: readerPaginationNumber(input?.wordSpacing, 0),
  sideMargin: readerPaginationNumber(input?.sideMargin, 6),
  topMargin: readerPaginationNumber(input?.topMargin, 90),
  bottomMargin: readerPaginationNumber(input?.bottomMargin, 50),
  indent: readerPaginationNumber(input?.indent, 0),
  headingFontSize: readerPaginationNumber(input?.headingFontSize, 1),
  adaptivePageBox: {
    maxInlineSize: String(input?.adaptivePageBox?.maxInlineSize || ''),
    maxBlockSize: String(input?.adaptivePageBox?.maxBlockSize || ''),
    maxColumnCount: String(input?.adaptivePageBox?.maxColumnCount || ''),
    columnThreshold: String(input?.adaptivePageBox?.columnThreshold || ''),
    foliateGap: String(input?.adaptivePageBox?.foliateGap || ''),
    foliateContentGap: String(input?.adaptivePageBox?.foliateContentGap || ''),
    // A cased book's text box (binding lab); omitted otherwise, keeping other fingerprints valid.
    ...(typeof input?.adaptivePageBox?.topMarginPx === 'number'
      ? {
          topMarginPx: input.adaptivePageBox.topMarginPx,
          bottomMarginPx: Number(input.adaptivePageBox.bottomMarginPx),
        }
      : {}),
  },
  publisherCss: String(input?.publisherCss || ''),
  direction: String(input?.direction || ''),
  runtimeVersion: String(input?.runtimeVersion || ''),
  // A chapter plate adds a page, so a book with plates on and off needs two cached profiles.
  // Omitted when there are none, which keeps every existing plate-free fingerprint valid.
  ...(input?.illustrationsDigest && input.illustrationsDigest !== 'none'
    ? { illustrationsDigest: String(input.illustrationsDigest) }
    : {}),
  // A section suppressed as the cover has no pages, so it changes the page map. Omitted when there
  // are none, like illustrationsDigest.
  ...(Array.isArray(input?.coverSections) && input.coverSections.length
    ? { coverSections: input.coverSections.map(Number).sort((a, b) => a - b) }
    : {}),
})

export const readerPaginationFingerprint = input =>
  `${ReaderPaginationProfileVersion}:${stableHash(JSON.stringify(readerPaginationRenderState(input)))}`

export const readerBuildPaginationProfile = ({ fingerprint = '', chapters = [], render = null } = {}) => {
  const normalizedChapters = []
  let pageStartIndex = 0
  for (const chapter of chapters || []) {
    const pageCount = Math.max(0, Math.floor(Number(chapter?.pageCount) || 0))
    if (pageCount <= 0) continue
    const spineIndex = Math.max(0, Math.floor(Number(chapter?.spineIndex) || normalizedChapters.length))
    const source = chapter?.source === 'estimated' ? 'estimated' : 'observed'
    const normalized = {
      spineIndex,
      href: String(chapter?.href || ''),
      title: String(chapter?.title || ''),
      pageStartIndex,
      pageCount,
      source,
    }
    normalizedChapters.push(normalized)
    pageStartIndex += pageCount
  }
  const observedChapterCount = normalizedChapters.filter(chapter => chapter.source === 'observed').length
  const estimatedChapterCount = normalizedChapters.length - observedChapterCount
  return {
    version: ReaderPaginationProfileVersion,
    fingerprint: String(fingerprint || ''),
    render: render ? readerPaginationRenderState(render) : null,
    pageCount: Math.max(1, pageStartIndex),
    observedChapterCount,
    estimatedChapterCount,
    chapters: normalizedChapters,
  }
}

export const readerPaginationProfileWithObservedChapterCount = (
  profile,
  { spineIndex, pageCount } = {}
) => {
  const requestedSpineIndex = Number(spineIndex)
  const observedPageCount = Number(pageCount)
  if (
    !profile?.chapters?.length ||
    !Number.isInteger(requestedSpineIndex) ||
    requestedSpineIndex < 0 ||
    !Number.isInteger(observedPageCount) ||
    observedPageCount <= 0
  ) return null

  const chapter = profile.chapters.find(candidate =>
    Number(candidate?.spineIndex) === requestedSpineIndex
  )
  if (
    !chapter ||
    Number(chapter.pageCount) === observedPageCount
  ) return null

  return readerBuildPaginationProfile({
    fingerprint: profile.fingerprint,
    render: profile.render,
    chapters: profile.chapters.map(candidate =>
      Number(candidate?.spineIndex) === requestedSpineIndex
        ? {
            ...candidate,
            pageCount: observedPageCount,
            source: 'observed',
          }
        : candidate
    ),
  })
}

/**
 * Readable units per page pooled over every laid-out chapter (`{ size, pageCount }`), so unmeasured
 * chapters are estimated from the book's density rather than one chapter's (a nearly empty title
 * page or a footnote page would skew the whole book's page total). Null when nothing is measured.
 */
export const readerPaginationPooledUnitsPerPage = measured => {
  let units = 0
  let pages = 0
  for (const entry of measured || []) {
    const size = Number(entry?.size)
    const count = Number(entry?.pageCount)
    if (!(size > 0) || !(count > 0)) continue
    units += size
    pages += count
  }
  return pages > 0 ? units / pages : null
}

export const readerPaginationObservedChapterEntries = profile =>
  (profile?.chapters || [])
    .filter(chapter => chapter?.source === 'observed')
    .map((chapter, index) => {
      const spineIndex = Math.max(0, Math.floor(Number(chapter?.spineIndex) || index))
      const href = String(chapter?.href || '')
      const pageCount = Math.max(0, Math.floor(Number(chapter?.pageCount) || 0))
      return {
        key: `${spineIndex}:${href}`,
        spineIndex,
        href,
        pageCount,
      }
    })
    .filter(entry => entry.href && entry.pageCount > 0)

export const readerPaginationChapterForHref = (profile, href) => {
  const requestedHref = String(href || '')
  if (!requestedHref) return null
  return (profile?.chapters || []).find(chapter => readerHrefMatches(requestedHref, chapter.href)) || null
}

export const readerPaginationChapterForSpineIndex = (profile, spineIndex) => {
  const requestedSpineIndex = Number(spineIndex)
  if (!Number.isFinite(requestedSpineIndex)) return null
  const normalizedSpineIndex = Math.max(0, Math.floor(requestedSpineIndex))
  return (profile?.chapters || []).find(chapter => {
    const chapterSpineIndex = Number(chapter?.spineIndex)
    return Number.isFinite(chapterSpineIndex) && Math.floor(chapterSpineIndex) === normalizedSpineIndex
  }) || null
}

export const readerPaginationPositionForLocator = (profile, locator = {}) => {
  const chapter =
    readerPaginationChapterForSpineIndex(profile, locator?.spineIndex) ||
    readerPaginationChapterForHref(profile, locator?.href)
  if (!chapter) return null
  const chapterPageCount = Math.max(1, Math.floor(Number(chapter.pageCount) || 1))
  const rawChapterIndex = Number(locator?.chapterPageIndex)
  const chapterPageIndex = Number.isFinite(rawChapterIndex)
    ? Math.min(chapterPageCount - 1, Math.max(0, Math.floor(rawChapterIndex)))
    : 0
  const pageCount = Math.max(1, Math.floor(Number(profile?.pageCount) || chapterPageCount))
  const pageIndex = Math.min(
    pageCount - 1,
    Math.max(0, Math.floor(Number(chapter.pageStartIndex) || 0) + chapterPageIndex)
  )
  return {
    pageIndex,
    pageCount,
    pageCountSource: 'pagination-profile',
    chapterPageIndex,
    chapterPageCount,
    progress: pageCount > 1 ? pageIndex / (pageCount - 1) : 0,
  }
}
