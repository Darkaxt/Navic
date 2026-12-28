import {
  post,
  readerContentIsChapter,
  readerHrefComparable,
  readerHrefMatches,
  readerMediaOverlayClampRangeBeforeNextCue,
  readerMediaOverlayNormalizedTextMap,
  readerMediaOverlayRawOffsetForNormalizedOffset,
  readerMediaOverlayResolvedTextRange,
  readerMediaOverlayTextEntries,
  readerMediaOverlayTextPoint,
  readerSectionIndexForHref,
  stableHash,
} from './navic-reader-helpers.js'
import { readerTrace } from './navic-reader-bridge-core.js'
import {
  readerMediaOverlayHighlightColorForSettings,
  readerMediaOverlayHighlightDrawForSettings,
} from './navic-reader-overlay-paint.js'
import {
  ReaderCueV1DomUtf16Mode,
  ReaderWordSyncV1ExtractedUtf8Mode,
  retryReaderWordSyncOverlayFragment,
  routeReaderOverlayCoordinateMode,
  validatedReaderOverlayCoordinateMode,
} from './navic-reader-wordsync-provenance.js'

export const ReaderMediaOverlayPlayedRangeKeyPrefix = 'navic-media-overlay-played-'

function mediaOverlayFollowShouldDeferForUserRelocation() {
  const reason = String(this.controlledRelocateReason || '').trim()
  return Boolean(reason) && reason !== 'media-overlay-follow'
}

function exactWordSyncBoundarySequence(fragment) {
  const sequence = fragment?.wordBoundarySequence
  return Number.isSafeInteger(sequence) && sequence >= 0 ? sequence : null
}

function exactWordSyncOverlayRelocationIsUnsettled() {
  return Boolean(this.activeExactWordSyncRelocation)
}

function beginExactWordSyncOverlayRelocation() {
  const previousEpoch = Number(this.exactWordSyncRelocationEpoch) || 0
  if (
    !Number.isSafeInteger(previousEpoch) || previousEpoch < 0 ||
    previousEpoch >= Number.MAX_SAFE_INTEGER
  ) {
    this.activeExactWordSyncRelocation = null
    this.deferredExactWordSyncOverlay = null
    return null
  }
  const epoch = previousEpoch + 1
  this.exactWordSyncRelocationEpoch = epoch
  this.activeExactWordSyncRelocation = {
    epoch,
    foliateSessionId: this.foliateSessionId,
  }
  this.deferredExactWordSyncOverlay = null
  return epoch
}

// A presentation (Apply) carries its cue ordinal, which is not comparable with the word boundary
// sequences recorded by a clear; only word progress is fenced by it (#24).
function deferExactWordSyncOverlayFragment(fragment, { presentation = false } = {}) {
  if (validatedReaderOverlayCoordinateMode(fragment) !== ReaderWordSyncV1ExtractedUtf8Mode) {
    return false
  }
  const boundarySequence = exactWordSyncBoundarySequence(fragment)
  if (boundarySequence == null) return true
  const cleared = this.exactWordSyncClearedPresentation
  if (
    !presentation &&
    cleared?.overlayRequestId === fragment.overlayRequestId &&
    boundarySequence <= cleared.boundarySequence
  ) return true
  if (!this.exactWordSyncOverlayRelocationIsUnsettled()) return false
  const activeRequestId = this.exactWordSyncActiveRequestId ??
    this.mediaOverlayActiveFragment?.overlayRequestId ??
    this.deferredExactWordSyncOverlay?.fragment?.overlayRequestId
  if (
    activeRequestId != null &&
    fragment.overlayRequestId !== activeRequestId
  ) {
    if (
      !Number.isSafeInteger(fragment.overlayRequestId) ||
      !Number.isSafeInteger(activeRequestId) ||
      fragment.overlayRequestId < activeRequestId
    ) return true
  }
  const relocation = this.activeExactWordSyncRelocation
  if (relocation.foliateSessionId !== this.foliateSessionId) {
    this.activeExactWordSyncRelocation = null
    this.deferredExactWordSyncOverlay = null
    return true
  }
  const pending = this.deferredExactWordSyncOverlay
  if (
    pending?.epoch === relocation.epoch &&
    pending?.foliateSessionId === relocation.foliateSessionId
  ) {
    const pendingRequestId = pending.fragment?.overlayRequestId
    const requestMatches = pendingRequestId === fragment.overlayRequestId
    if (
      Number.isSafeInteger(pendingRequestId) &&
      Number.isSafeInteger(fragment.overlayRequestId) &&
      fragment.overlayRequestId < pendingRequestId
    ) return true
    if (requestMatches && pending.boundarySequence > boundarySequence) return true
  }
  this.deferredExactWordSyncOverlay = {
    epoch: relocation.epoch,
    foliateSessionId: relocation.foliateSessionId,
    boundarySequence,
    fragment,
    presentation,
  }
  this.exactWordSyncActiveRequestId = fragment.overlayRequestId
  return true
}

function completeExactWordSyncOverlayRelocation(epoch) {
  const relocation = this.activeExactWordSyncRelocation
  if (!relocation || relocation.epoch !== epoch) return false
  this.activeExactWordSyncRelocation = null
  const pending = this.deferredExactWordSyncOverlay
  this.deferredExactWordSyncOverlay = null
  if (
    !pending || pending.epoch !== epoch ||
    pending.foliateSessionId !== this.foliateSessionId
  ) return false
  return retryReaderWordSyncOverlayFragment(this, pending.fragment)
}

function dropDeferredExactWordSyncOverlayFragment() {
  const dropped = this.deferredExactWordSyncOverlay != null ||
    this.activeExactWordSyncRelocation != null
  this.deferredExactWordSyncOverlay = null
  this.activeExactWordSyncRelocation = null
  return dropped
}

function clearExactWordSyncOverlayPresentation(
  overlayRequestId,
  clearedThroughBoundarySequence,
) {
  const activeRequestId = this.exactWordSyncActiveRequestId ??
    this.mediaOverlayActiveFragment?.overlayRequestId
  if (
    !Number.isSafeInteger(overlayRequestId) ||
    !Number.isSafeInteger(clearedThroughBoundarySequence) ||
    activeRequestId !== overlayRequestId
  ) return false
  const pending = this.deferredExactWordSyncOverlay
  if (
    pending?.fragment?.overlayRequestId === overlayRequestId &&
    pending.presentation !== true &&
    pending.boundarySequence <= clearedThroughBoundarySequence
  ) {
    this.deferredExactWordSyncOverlay = null
  }
  this.exactWordSyncClearedPresentation = {
    overlayRequestId,
    boundarySequence: Math.max(
      this.exactWordSyncClearedPresentation?.overlayRequestId === overlayRequestId
        ? this.exactWordSyncClearedPresentation.boundarySequence
        : -1,
      clearedThroughBoundarySequence,
    ),
  }
  this.clearOverlay({ preserveActiveFragment: true })
  return true
}

function mediaOverlayFragmentHasTextRange(fragment) {
  return routeReaderOverlayCoordinateMode(fragment, {
    raw: () => true,
    cue: () => {
      const textStart = Number(fragment?.textStart)
      const textEnd = Number(fragment?.textEnd)
      return Number.isFinite(textStart) && Number.isFinite(textEnd) && textEnd > textStart
    },
    reject: () => false,
  })
}

function mediaOverlayPlayedKeyForFragment(fragment) {
  return `${this.mediaOverlayPlayedKeyPrefix}${stableHash([
    fragment?.textHref || '',
    fragment?.fragmentId || '',
    fragment?.clipBeginSeconds ?? '',
    fragment?.clipEndSeconds ?? '',
    fragment?.textStart ?? '',
    fragment?.textEnd ?? '',
    fragment?.ebookText || '',
  ].join('|'))}`
}

function postOverlayFragmentInactive(fragment, reason) {
  post({
    type: 'overlayFragmentInactive',
    fragmentId: fragment?.fragmentId || null,
    overlayRequestId: fragment?.overlayRequestId ?? null,
    coordinateMode: fragment?.coordinateMode ?? null,
    reason,
  })
}

function mediaOverlayAnimationKeyForFragment(fragment) {
  if (!fragment) return ''
  return [
    fragment.textHref || '',
    fragment.resourceHref || '',
    fragment.clipBeginSeconds ?? '',
    fragment.clipEndSeconds ?? '',
    fragment.textStart ?? '',
    fragment.textEnd ?? '',
    fragment.ebookText || '',
  ].join('|')
}

function isSmilFragmentIdOverlay(fragment) {
  if (validatedReaderOverlayCoordinateMode(fragment) !== ReaderCueV1DomUtf16Mode) return false
  if (typeof fragment?.fragmentId !== 'string' || !fragment.fragmentId.trim()) return false
  const textStart = Number(fragment?.textStart)
  const textEnd = Number(fragment?.textEnd)
  return !(Number.isFinite(textStart) && Number.isFinite(textEnd) && textEnd > textStart)
}

function resolveMediaOverlayFragmentElement(content, fragment) {
  if (!isSmilFragmentIdOverlay(fragment) || !content?.doc) return null
  if (!readerContentIsChapter(this.view?.book?.sections, content, fragment.textHref)) return null
  const element = content.doc.getElementById?.(fragment.fragmentId)
  if (!element) return { chapterMatched: true, element: null }
  const entries = readerMediaOverlayTextEntries(content.doc)
  let firstEntry = null
  let lastEntry = null
  for (const entry of entries) {
    if (entry.end <= entry.start) continue
    if (typeof element.contains === 'function' ? element.contains(entry.node) : entry.node === element) {
      if (!firstEntry) firstEntry = entry
      lastEntry = entry
    }
  }
  if (!firstEntry || !lastEntry || lastEntry.end <= firstEntry.start) {
    return { chapterMatched: true, element, textStart: null, textEnd: null }
  }
  return {
    chapterMatched: true,
    element,
    textStart: firstEntry.start,
    textEnd: lastEntry.end,
    firstEntry,
    lastEntry,
  }
}

// Neither an element, a text range nor a quote: there is no place for a mark, on any page.
function mediaOverlayFragmentNamesNoText(fragment) {
  if (validatedReaderOverlayCoordinateMode(fragment) !== ReaderCueV1DomUtf16Mode) return false
  if (typeof fragment?.fragmentId === 'string' && fragment.fragmentId.trim()) return false
  if (typeof fragment?.ebookText === 'string' && fragment.ebookText.trim()) return false
  return !(Number(fragment?.textEnd) > Number(fragment?.textStart))
}

function mediaOverlayFragmentElementStatus(fragment) {
  if (mediaOverlayFragmentNamesNoText(fragment)) return { status: 'missing-element' }
  if (!isSmilFragmentIdOverlay(fragment)) return null
  let chapterMatched = false
  for (const content of this.contentEntries?.() || []) {
    const resolved = resolveMediaOverlayFragmentElement.call(this, content, fragment)
    if (!resolved) continue
    chapterMatched = true
    if (resolved.firstEntry && resolved.lastEntry) {
      return { status: 'found', content, ...resolved }
    }
  }
  return { status: chapterMatched ? 'missing-element' : 'chapter-not-mounted' }
}

// The ids with text of a chapter that isn't open, as the page would show it. Null: not in the book.
function mediaOverlayClosedChapterIds(textHref) {
  const view = this.view
  const section = view?.book?.sections?.[readerSectionIndexForHref(view.book.sections, textHref) ?? -1]
  if (typeof section?.createDocument !== 'function') return Promise.resolve(null)
  if (this.mediaOverlayClosedChapter?.section !== section) {
    const ids = Promise.resolve()
      .then(() => section.createDocument())
      .then(doc => new Set(Array.from(doc.querySelectorAll('[id]'))
        .filter(element => element.textContent?.trim())
        .map(element => element.id)))
      .catch(() => null)
    this.mediaOverlayClosedChapter = { section, ids }
  }
  return this.mediaOverlayClosedChapter.ids
}

// The sentence isn't on the visible page. 'outside-visible-page' makes the app turn the page or
// pause, so a sentence no chapter has must never be reported that way.
async function refuseMediaOverlayOutsideVisiblePage(fragment) {
  const refuse = reason => {
    readerTrace(`media-overlay-follow:${reason}`, { state: 'rejected', matched: false, reason })
    this.settlePlayedMediaOverlayFragments(fragment)
    this.rejectOverlayFragment(fragment, reason)
  }
  if (this.mediaOverlayFragmentElementStatus(fragment)?.status !== 'chapter-not-mounted') {
    refuse('outside-visible-page')
    return
  }
  const { mediaOverlayApplyEpoch: epoch, view } = this
  const ids = await this.mediaOverlayClosedChapterIds(fragment.textHref)
  if (epoch !== this.mediaOverlayApplyEpoch || view !== this.view) return
  if (this.mediaOverlayFragmentElementStatus(fragment)?.status !== 'chapter-not-mounted') {
    await this.applyOverlayFragment(fragment)
    return
  }
  refuse(ids?.has(fragment.fragmentId) ? 'outside-visible-page' : 'missing-fragment-element')
}

function mediaOverlayFragmentAlreadyVisible(fragment) {
  const coordinateMode = validatedReaderOverlayCoordinateMode(fragment)
  if (!coordinateMode) return false
  if (coordinateMode === ReaderWordSyncV1ExtractedUtf8Mode) {
    return this.rawTextProvenance.rangeIsVisible(fragment, this.committedVisibleTextRange)
  }
  let textStart = Number(fragment?.textStart)
  let textEnd = Number(fragment?.textEnd)
  if (!Number.isFinite(textStart) || !Number.isFinite(textEnd) || textEnd <= textStart) {
    const elementStatus = this.mediaOverlayFragmentElementStatus?.(fragment)
    if (elementStatus?.status !== 'found') return false
    textStart = elementStatus.textStart
    textEnd = elementStatus.textEnd
  }
  const visibleRange = this.currentVisibleTextRangeForHref?.(fragment?.textHref || '')
  if (!visibleRange) return false
  return textEnd > Number(visibleRange.visibleStart) && textStart < Number(visibleRange.visibleEnd)
}

function mediaOverlayFragmentProgressAlreadyVisible(fragment) {
  return this.mediaOverlayFragmentAlreadyVisible(fragment)
}

function mediaOverlayFragmentsShareChapter(left, right) {
  const sections = this.view?.book?.sections
  const leftIndex = readerSectionIndexForHref(sections, left?.textHref)
  const rightIndex = readerSectionIndexForHref(sections, right?.textHref)
  if (leftIndex == null || rightIndex == null) return readerHrefMatches(left?.textHref, right?.textHref)
  return leftIndex >= 0 && leftIndex === rightIndex
}

function mediaOverlayTextStartOf(fragment) {
  if (this.mediaOverlayFragmentHasTextRange(fragment)) return Number(fragment.textStart)
  const status = this.mediaOverlayFragmentElementStatus(fragment)
  return status?.status === 'found' ? status.textStart : NaN
}

// Whether [played] is [current] or a sentence after it, in the order of the book. Clip times only
// compare within one audio file: the next chapter, or the next file of this one, starts at 0 again.
function mediaOverlayFragmentLiesAtOrAfter(played, current) {
  if (!mediaOverlayFragmentsShareChapter.call(this, played, current)) {
    const sections = this.view?.book?.sections
    const playedIndex = readerSectionIndexForHref(sections, played?.textHref) ?? -1
    const currentIndex = readerSectionIndexForHref(sections, current?.textHref) ?? -1
    return playedIndex >= 0 && currentIndex >= 0 && playedIndex > currentIndex
  }
  const playedClip = Number(played?.clipBeginSeconds ?? NaN)
  const currentClip = Number(current?.clipBeginSeconds ?? NaN)
  if (
    readerHrefComparable(played?.resourceHref) === readerHrefComparable(current?.resourceHref) &&
    Number.isFinite(playedClip) && Number.isFinite(currentClip)
  ) return playedClip >= currentClip
  return mediaOverlayTextStartOf.call(this, played) >= mediaOverlayTextStartOf.call(this, current)
}

function rememberPlayedMediaOverlayFragment(previousFragment, nextFragment) {
  if (!this.readerMediaOverlayPersistentPlayed()) return
  if (!previousFragment) return
  if (!this.mediaOverlayFragmentHasTextRange(previousFragment) && !isSmilFragmentIdOverlay(previousFragment)) return
  if (nextFragment && mediaOverlayFragmentLiesAtOrAfter.call(this, previousFragment, nextFragment)) return
  const key = this.mediaOverlayPlayedKeyForFragment(previousFragment)
  this.mediaOverlayPlayedFragments.set(key, {
    ...previousFragment,
    textProgressEnd: previousFragment.textEnd,
    textProgressFraction: 1,
  })
}

function prunePlayedMediaOverlayFragments(fragment) {
  if (!fragment?.textHref) return
  for (const [key, played] of Array.from(this.mediaOverlayPlayedFragments.entries())) {
    if (!mediaOverlayFragmentLiesAtOrAfter.call(this, played, fragment)) continue
    this.mediaOverlayPlayedFragments.delete(key)
    for (const content of this.contentEntries()) content.overlayer?.remove?.(key)
  }
}

// The narration moves to [fragment]: sentences from there on lose their mark, the one it leaves keeps it.
function settlePlayedMediaOverlayFragments(fragment) {
  this.prunePlayedMediaOverlayFragments(fragment)
  this.rememberPlayedMediaOverlayFragment(this.mediaOverlayActiveFragment, fragment)
}

function paintPlayedMediaOverlayFragments() {
  for (const [key, fragment] of this.mediaOverlayPlayedFragments.entries()) {
    this.highlightMediaOverlayTextRange({
      ...fragment,
      overlayKey: key,
      suppressDiagnostic: true,
      textProgressEnd: fragment.textEnd,
      textProgressFraction: 1,
    })
  }
  this.mediaOverlayActiveRanges = []
}

function readerMediaOverlayPersistentPlayed(settings = this.readerSettings) {
  return settings?.whispersyncHighlightLoading === 'persistent-played-text'
}

function resolveCanonicalCueTextRange(content, cue) {
  const provenance = this.rawTextProvenance
  if (!provenance || typeof provenance.resolveRange !== 'function' ||
    typeof provenance.resolvedRangeMatchesText !== 'function') return null
  const locator = typeof cue?.ebookText === 'string' ? cue.ebookText : ''
  if (!locator.trim()) return null
  const range = provenance.resolveRange({ ...cue, ebookText: undefined })
  if (!range || range.collapsed || range.startContainer?.ownerDocument !== content?.doc) return null
  if (!provenance.resolvedRangeMatchesText(range, locator, cue)) return null
  return { range }
}

function resolveMediaOverlayTextRange(content, fragment, paintEnd = fragment?.textEnd) {
  if (fragment?.coordinateMode === ReaderWordSyncV1ExtractedUtf8Mode) {
    return resolveCanonicalCueTextRange.call(this, content, fragment)
  }
  if (!validatedReaderOverlayCoordinateMode(fragment)) return null
  const textStart = Number(fragment?.textStart)
  const textEnd = Number(fragment?.textEnd)
  if (!Number.isFinite(textStart) || !Number.isFinite(textEnd) || textEnd <= textStart) {
    const resolved = resolveMediaOverlayFragmentElement.call(this, content, fragment)
    if (!resolved?.firstEntry || !resolved?.lastEntry || !content?.doc?.createRange) return null
    try {
      const range = content.doc.createRange()
      range.setStart(resolved.firstEntry.node, 0)
      range.setEnd(resolved.lastEntry.node, resolved.lastEntry.text.length)
      if (range.collapsed) return null
      return {
        range,
        resolvedRange: {
          textStart: resolved.textStart,
          textEnd: resolved.textEnd,
          matched: true,
          locator: 'fragment-id',
        },
        resolvedPaintEnd: resolved.textEnd,
        resolvedRawPaintEnd: resolved.textEnd,
        textStart: resolved.textStart,
        textEnd: resolved.textEnd,
      }
    } catch (_) {
      return null
    }
  }
  if (!readerContentIsChapter(this.view?.book?.sections, content, fragment.textHref)) return null
  const entries = readerMediaOverlayTextEntries(content?.doc)
  if (!entries.length) return null
  const normalizedMap = readerMediaOverlayNormalizedTextMap(entries)
  const resolvedRangeBeforeClamp = readerMediaOverlayResolvedTextRange(
    normalizedMap,
    textStart,
    textEnd,
    fragment.ebookText
  )
  if (!resolvedRangeBeforeClamp) return null
  const hasNextTextRange = Number.isFinite(Number(fragment.nextTextStart)) &&
    Number.isFinite(Number(fragment.nextTextEnd)) &&
    Number(fragment.nextTextEnd) > Number(fragment.nextTextStart)
  const nextRange = hasNextTextRange &&
    (!fragment.nextTextHref || !fragment.textHref ||
      mediaOverlayFragmentsShareChapter.call(this, fragment, { textHref: fragment.nextTextHref }))
    ? readerMediaOverlayResolvedTextRange(
      normalizedMap,
      fragment.nextTextStart,
      fragment.nextTextEnd,
      fragment.nextEbookText
    )
    : null
  const resolvedRange = readerMediaOverlayClampRangeBeforeNextCue(
    normalizedMap,
    resolvedRangeBeforeClamp,
    nextRange
  )
  const resolvedPaintEnd = this.mediaOverlayPaintEndForResolvedRange(
    textStart,
    textEnd,
    Math.min(textEnd, Math.max(textStart + 1, Number(paintEnd))),
    resolvedRange.normalizedTextStart,
    resolvedRange.normalizedTextEnd,
    fragment
  )
  const resolvedRawPaintEnd = readerMediaOverlayRawOffsetForNormalizedOffset(
    normalizedMap,
    resolvedPaintEnd,
    'end'
  )
  const start = readerMediaOverlayTextPoint(entries, Math.floor(resolvedRange.textStart))
  const end = readerMediaOverlayTextPoint(
    entries,
    Math.ceil(Math.min(resolvedRange.textEnd, resolvedRawPaintEnd))
  )
  if (!start || !end || !content?.doc?.createRange) return null
  try {
    const range = content.doc.createRange()
    range.setStart(start.node, start.offset)
    range.setEnd(end.node, end.offset)
    if (range.collapsed) return null
    return { range, resolvedRange, resolvedPaintEnd, resolvedRawPaintEnd, textStart, textEnd }
  } catch (_) {
    return null
  }
}

function readerMediaOverlayHighlightColor(settings = this.readerSettings) {
  return readerMediaOverlayHighlightColorForSettings(settings)
}

function readerMediaOverlayHighlightDraw(settings = this.readerSettings) {
  return readerMediaOverlayHighlightDrawForSettings(settings)
}

export const NavicReaderMediaOverlayMethods = {
  mediaOverlayFollowShouldDeferForUserRelocation,
  exactWordSyncOverlayRelocationIsUnsettled,
  beginExactWordSyncOverlayRelocation,
  deferExactWordSyncOverlayFragment,
  completeExactWordSyncOverlayRelocation,
  dropDeferredExactWordSyncOverlayFragment,
  clearExactWordSyncOverlayPresentation,
  mediaOverlayFragmentHasTextRange,
  mediaOverlayPlayedKeyForFragment,
  mediaOverlayAnimationKeyForFragment,
  postOverlayFragmentInactive,
  mediaOverlayFragmentElementStatus,
  mediaOverlayClosedChapterIds,
  refuseMediaOverlayOutsideVisiblePage,
  mediaOverlayFragmentAlreadyVisible,
  mediaOverlayFragmentProgressAlreadyVisible,
  rememberPlayedMediaOverlayFragment,
  prunePlayedMediaOverlayFragments,
  settlePlayedMediaOverlayFragments,
  paintPlayedMediaOverlayFragments,
  resolveMediaOverlayTextRange,
  readerMediaOverlayPersistentPlayed,
  readerMediaOverlayHighlightColor,
  readerMediaOverlayHighlightDraw,
}
