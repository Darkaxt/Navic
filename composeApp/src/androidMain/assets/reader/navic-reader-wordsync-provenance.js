import { log, post } from './navic-reader-helpers.js'
import { readerRoot } from './navic-reader-bridge-core.js'
import { readerMediaOverlayPaintedViewportRects } from './navic-reader-overlay-paint.js'
import { readerWordSyncNextAnchor, readerWordSyncPersistentStartByte } from './navic-reader-wordsync-anchor.js'

export const ReaderCueV1DomUtf16Mode = 'cue-v1-dom-utf16'
export const ReaderWordSyncV1ExtractedUtf8Mode = 'wordsync-v1-extracted-utf8'

const ReaderRawSourceByteLimit = 16 * 1024 * 1024
const CanonicalSha256 = /^sha256:[0-9a-f]{64}$/
const WordTokenPattern = /[A-Za-z0-9]+(?:['’][A-Za-z0-9]+)?/gu
const UnicodeWordTokenPattern = /[\p{L}\p{N}](?:[\p{L}\p{N}\p{M}]|['’](?=[\p{L}\p{N}]))*/gu
const NumericEntityPattern = /&#(?:[xX][0-9A-Fa-f]+|[0-9]+);?/g
const AsciiWhitespacePattern = /[\t\n\f\r ]+/g
const ScriptOpeningTag = '<script'
const ScriptClosingTag = '</script>'
const StyleOpeningTag = '<style'
const StyleClosingTag = '</style>'
const SelectedClosingTags = [
  '</p>', '</h1>', '</h2>', '</h3>', '</h4>', '</h5>', '</h6>',
  '</div>', '</section>', '</li>', '</br>',
]
const GoC1ReplacementTable = [
  0x20ac, 0x0081, 0x201a, 0x0192, 0x201e, 0x2026, 0x2020, 0x2021,
  0x02c6, 0x2030, 0x0160, 0x2039, 0x0152, 0x008d, 0x017d, 0x008f,
  0x0090, 0x2018, 0x2019, 0x201c, 0x201d, 0x2022, 0x2013, 0x2014,
  0x02dc, 0x2122, 0x0161, 0x203a, 0x0153, 0x009d, 0x017e, 0x0178,
]
const RawFragmentFields = [
  'wordBoundarySequence', 'rawProvenanceId', 'rawSpineIndex', 'rawByteStart', 'rawByteEnd',
  'rawProgressByteEnd', 'rawProgressFraction',
]
const LegacyRawForbiddenFields = [
  'fragmentId', 'textStart', 'textEnd', 'textProgressEnd', 'textProgressFraction',
  'ebookText', 'epubText', 'nextTextHref', 'nextTextStart', 'nextTextEnd', 'nextEbookText',
]

const exactNonBlankString = value =>
  typeof value === 'string' && value !== '' && value === value.trim()
const nonNegativeInteger = value => Number.isInteger(value) && value >= 0
const hasValue = (object, key) => object?.[key] !== undefined && object?.[key] !== null

export const validatedReaderOverlayCoordinateMode = fragment => {
  if (!fragment || typeof fragment !== 'object') return null
  const mode = fragment.coordinateMode == null
    ? ReaderCueV1DomUtf16Mode
    : fragment.coordinateMode
  if (mode === ReaderCueV1DomUtf16Mode) {
    return RawFragmentFields.some(key => hasValue(fragment, key)) ? null : mode
  }
  if (mode !== ReaderWordSyncV1ExtractedUtf8Mode) return null
  if (LegacyRawForbiddenFields.some(key => hasValue(fragment, key))) return null
  if (!exactNonBlankString(fragment.textHref)) return null
  if (!exactNonBlankString(fragment.rawProvenanceId)) return null
  if (!nonNegativeInteger(fragment.rawSpineIndex)) return null
  if (hasValue(fragment, 'wordBoundarySequence') && !nonNegativeInteger(fragment.wordBoundarySequence)) return null
  if (!nonNegativeInteger(fragment.rawByteStart)) return null
  if (!nonNegativeInteger(fragment.rawByteEnd) || fragment.rawByteEnd <= fragment.rawByteStart) return null
  if (
    hasValue(fragment, 'rawProgressByteEnd') &&
    (!Number.isInteger(fragment.rawProgressByteEnd) ||
      fragment.rawProgressByteEnd < fragment.rawByteStart ||
      fragment.rawProgressByteEnd > fragment.rawByteEnd)
  ) return null
  if (
    hasValue(fragment, 'rawProgressFraction') &&
    (!Number.isFinite(fragment.rawProgressFraction) ||
      fragment.rawProgressFraction < 0 || fragment.rawProgressFraction > 1)
  ) return null
  return mode
}

// The page a relayout starts from: what the renderer shows now, else the page it reported last.
export const readerRelayoutVisibleRange = runtime =>
  runtime?.view?.renderer?.currentVisibleRange?.() || runtime?.committedVisibleTextRange?.domRange || null

const readerRangeOverlapsVisible = (range, visibleRange) => {
  const committedRange = visibleRange?.domRange || visibleRange
  if (!range || !committedRange ||
    range.startContainer?.ownerDocument !== committedRange.startContainer?.ownerDocument) return false
  try {
    const RangeClass = range.startContainer.ownerDocument.defaultView?.Range || globalThis.Range
    return range.compareBoundaryPoints(RangeClass.END_TO_START, committedRange) < 0 &&
      range.compareBoundaryPoints(RangeClass.START_TO_END, committedRange) > 0
  } catch (_) {
    return false
  }
}

// #51: while Whispersync presents a visible word, a relayout (rotation) restores the page holding it.
// Logs `wordsync-relayout-anchor:<fragment>,<visible>,<range>,<anchored>` (0/1 each).
export const anchorReaderRelayoutToLiveOverlay = runtime => {
  const fragment = runtime?.mediaOverlayActiveFragment
  if (!fragment) {
    log('wordsync-relayout-anchor:0,0,0,0')
    return false
  }
  let visible = 0
  const page = readerRelayoutVisibleRange(runtime)
  const range = routeReaderOverlayCoordinateMode(fragment, {
    raw: () => {
      visible = runtime.rawTextProvenance?.rangeIsVisible?.(fragment, page) ? 1 : 0
      return visible ? runtime.rawTextProvenance.resolveRange(fragment) || null : null
    },
    cue: () => {
      const active = runtime.mediaOverlayActiveRanges?.find(candidate => candidate && !candidate.collapsed)
      visible = active && readerRangeOverlapsVisible(active, page) ? 1 : 0
      return visible ? active : null
    },
    reject: () => null,
  })
  const anchored = range ? runtime.view?.renderer?.anchorRelayoutToRange?.(range) === true : false
  log(`wordsync-relayout-anchor:1,${visible},${range ? 1 : 0},${anchored ? 1 : 0}`)
  return anchored
}

export const routeReaderOverlayCoordinateMode = (fragment, handlers) => {
  const mode = validatedReaderOverlayCoordinateMode(fragment)
  if (mode === ReaderWordSyncV1ExtractedUtf8Mode) return handlers.raw(fragment)
  if (mode === ReaderCueV1DomUtf16Mode) return handlers.cue(fragment)
  return handlers.reject(fragment)
}

// The current word's audio span (smoothed flow times from the native boundary scheduler): the head
// sweeps across the word over that span instead of the whole word appearing at once.
export const ReaderWordSyncFlowHeadKeySuffix = ':flow-head'

const readerWordSyncFlowNow = () =>
  typeof performance !== 'undefined' && typeof performance.now === 'function' ? performance.now() : Date.now()

const readerWordSyncFlowTiming = fragment => {
  const begin = Number(fragment?.clipBeginSeconds)
  const end = Number(fragment?.clipEndSeconds)
  const speed = Number(fragment?.playbackSpeed) > 0 ? Number(fragment.playbackSpeed) : 1
  if (!Number.isFinite(begin) || !Number.isFinite(end) || end <= begin) return null
  const durationMs = (end - begin) * 1000 / speed
  const fraction = Number(fragment?.rawProgressFraction)
  const elapsedMs = Number.isFinite(fraction) ? Math.max(0, Math.min(1, fraction)) * durationMs : 0
  return { durationMs, elapsedMs, startedAt: readerWordSyncFlowNow() }
}

// Wraps a highlight draw so each drawn shape grows left to right over its share of the word's
// span; redraws (relayout) resume from the current audio time, not from the word start.
export const readerWordSyncFlowDraw = (draw, flow) => (rects, options) => {
  const group = draw(rects, options)
  const shapes = Array.from(group?.children || [])
  if (!flow || shapes.length === 0 || typeof shapes[0].animate !== 'function') return group
  if (options?.writingMode && !String(options.writingMode).startsWith('horizontal')) return group
  const elapsedMs = flow.elapsedMs + Math.max(0, readerWordSyncFlowNow() - flow.startedAt)
  if (elapsedMs >= flow.durationMs) return group
  const widths = shapes.map(shape => Math.max(0, Number(shape.getAttribute('width')) || 0))
  const total = widths.reduce((sum, width) => sum + width, 0)
  let offset = 0
  shapes.forEach((shape, index) => {
    const share = total > 0 ? widths[index] / total : 1 / shapes.length
    const from = Math.min(1, offset)
    const to = Math.max(from, Math.min(1, offset + share))
    offset += share
    shape.style.transformBox = 'fill-box'
    shape.style.transformOrigin = 'left center'
    const animation = shape.animate([
      { transform: 'scaleX(0)', offset: 0 },
      { transform: 'scaleX(0)', offset: from },
      { transform: 'scaleX(1)', offset: to },
      { transform: 'scaleX(1)', offset: 1 },
    ], { duration: flow.durationMs, easing: 'linear', fill: 'forwards' })
    animation.currentTime = elapsedMs
  })
  return group
}

export const paintReaderWordSyncOverlayTextRange = (runtime, fragment, overlayKey, { startByte = null, flow = false } = {}) => {
  const mode = validatedReaderOverlayCoordinateMode(fragment)
  if (mode === ReaderCueV1DomUtf16Mode) return null
  if (mode !== ReaderWordSyncV1ExtractedUtf8Mode) return false
  return runtime.rawTextProvenance.paint(fragment, runtime.contentEntries(), {
    overlayKey: fragment?.overlayKey || overlayKey,
    visibleRange: runtime.committedVisibleTextRange,
    startByte,
    flow: flow ? readerWordSyncFlowTiming(fragment) : null,
    draw: runtime.readerMediaOverlayHighlightDraw(),
    options: {
      color: runtime.readerMediaOverlayHighlightColor(),
      writingMode: runtime.view?.renderer?.writingMode,
    },
  })
}

export const paintReaderWordSyncActiveOverlay = (runtime, fragment, overlayKey) => {
  if (validatedReaderOverlayCoordinateMode(fragment) !== ReaderWordSyncV1ExtractedUtf8Mode) return null
  runtime.clearOverlay({ preservePlayed: false, preserveAnimation: true })
  const persistent = runtime.readerMediaOverlayPersistentPlayed?.() === true
  const startByte = readerWordSyncPersistentStartByte(
    runtime.wordSyncPlayedAnchor, fragment, runtime.committedVisibleTextRange, persistent
  )
  const highlighted = paintReaderWordSyncOverlayTextRange(runtime, fragment, overlayKey, { startByte, flow: true })
  runtime.mediaOverlayActiveFragment = highlighted ? fragment : null
  if (highlighted) {
    runtime.wordSyncPlayedAnchor = readerWordSyncNextAnchor(
      runtime.wordSyncPlayedAnchor, fragment, startByte, persistent
    )
    logReaderWordSyncSegment(runtime, fragment)
  }
  return highlighted
}

// Numeric-only segment trace (no publication text):
// sequence,previousSequence,rawByteStart,rawByteEnd,clipBeginMs,persistentAnchorByteStart (-1 = none).
// Lets frame/log comparison show the matcher jumping forward then backward, or the page anchor resetting.
const logReaderWordSyncSegment = (runtime, fragment) => {
  const sequence = Number(fragment.wordBoundarySequence)
  if (!Number.isInteger(sequence) || sequence === runtime.lastWordSyncSegmentSequence) return
  const previous = Number.isInteger(runtime.lastWordSyncSegmentSequence) ? runtime.lastWordSyncSegmentSequence : -1
  runtime.lastWordSyncSegmentSequence = sequence
  const clipMs = Number.isFinite(Number(fragment.clipBeginSeconds))
    ? Math.round(Number(fragment.clipBeginSeconds) * 1000)
    : -1
  const anchorStart = runtime.wordSyncPlayedAnchor?.rawByteStart ?? -1
  log(`wordsync-segment:${sequence},${previous},${fragment.rawByteStart},${fragment.rawByteEnd},${clipMs},${anchorStart}`)
  try {
    logReaderWordSyncPaintProbe(runtime, sequence)
  } catch (_) {}
}

// Numeric-only paint probe, once per segment (no publication text). The accepted overlay logs
// only prove the SVG was handed a shape; this tells why a painted highlight is not seen:
// sequence,svgConnected,svgChildren,rectCount,headCenterX,headCenterY,inViewport,inFrame,
// ancestorHidden,opacityProductMilli,fillAlphaMilli,headScaleXMilli,ownContainerZ,
// ownContainerVisible,otherContainerChildren,otherContainerZ,otherContainerVisible,
// coveringCount,coveringMask (1 drag preview, 2-64 paper layers, 128 other, -1 = unknown).
const ReaderWordSyncPaintProbeLayerCodes = Object.freeze({
  navicPageDragPreviewLayer: 1,
  navicSurfacePaperTextureLayer: 2,
  navicSurfacePageBorderOverlayLayer: 4,
  navicSurfacePageStainOverlayLayer: 8,
  navicSurfaceSpreadGutterOverlayLayer: 16,
  navicShellCoverLayer: 32,
  navicMovingPagePaperTextureLayer: 64,
})

const readerWordSyncProbeInteger = value => Number.isFinite(value) ? Math.round(value) : -1

const logReaderWordSyncPaintProbe = (runtime, sequence) => {
  const entries = Array.from(runtime.contentEntries?.() || [])
  const entry = entries.find(content => content?.overlayer?.element?.childElementCount > 0) ?? entries[0]
  const svg = entry?.overlayer?.element ?? null
  const rects = readerMediaOverlayPaintedViewportRects() ?? []
  const head = rects[rects.length - 1] ?? null
  const cx = head ? head.left + head.width / 2 : -1
  const cy = head ? head.top + head.height / 2 : -1
  const inViewport = head && cx >= 0 && cy >= 0 && cx < innerWidth && cy < innerHeight ? 1 : 0
  const frame = entry?.doc?.defaultView?.frameElement?.getBoundingClientRect?.()
  const inFrame = frame && head &&
    cx >= frame.left && cx < frame.right && cy >= frame.top && cy < frame.bottom ? 1 : 0
  let opacity = svg ? 1 : 0
  let readerLayer = null
  for (let node = svg; node && node !== readerRoot; node = node.parentElement || node.getRootNode?.()?.host) {
    opacity *= parseFloat(getComputedStyle(node).opacity) || 0
    if (node.parentElement === readerRoot) readerLayer = node
  }
  const svgStyle = svg ? getComputedStyle(svg) : null
  const ancestorHidden = !svg || svgStyle.visibility !== 'visible' ||
    !(svg.getBoundingClientRect().width > 0) ? 1 : 0
  const group = svg?.lastElementChild ?? null
  const fill = group ? getComputedStyle(group).fill : ''
  const fillMatch = /rgba?\(([^)]+)\)/.exec(fill)
  const fillParts = fillMatch ? fillMatch[1].split(',') : null
  const fillAlpha = fillParts ? (fillParts[3] !== undefined ? parseFloat(fillParts[3]) : 1) : NaN
  const shape = group?.firstElementChild ?? null
  const transform = shape ? getComputedStyle(shape).transform : 'none'
  const scaleX = !transform || transform === 'none'
    ? 1
    : parseFloat(transform.slice(transform.indexOf('(') + 1))
  const own = svg?.parentElement?.parentElement ?? null
  const other = own?.parentElement
    ? Array.from(own.parentElement.children).find(child => child !== own && child.classList?.contains('container'))
    : null
  const zIndex = element => parseInt(element?.style?.zIndex, 10) || 0
  const visible = element => element && getComputedStyle(element).visibility === 'visible' ? 1 : 0
  let coveringCount = 0
  let coveringMask = readerLayer && head ? 0 : -1
  if (readerLayer && head) {
    const readerZ = parseInt(getComputedStyle(readerLayer).zIndex, 10) || 0
    let afterReader = false
    for (const child of Array.from(readerRoot.children)) {
      if (child === readerLayer) {
        afterReader = true
        continue
      }
      const style = getComputedStyle(child)
      if (style.display === 'none' || style.visibility !== 'visible' || !(parseFloat(style.opacity) > 0)) continue
      const rect = child.getBoundingClientRect()
      if (cx < rect.left || cx >= rect.right || cy < rect.top || cy >= rect.bottom) continue
      const childZ = parseInt(style.zIndex, 10) || 0
      if (childZ > readerZ || (childZ === readerZ && afterReader)) {
        coveringCount += 1
        const key = Object.keys(ReaderWordSyncPaintProbeLayerCodes).find(name => name in (child.dataset || {}))
        coveringMask |= key ? ReaderWordSyncPaintProbeLayerCodes[key] : 128
      }
    }
  }
  const fields = [
    sequence,
    svg?.isConnected ? 1 : 0,
    svg ? svg.childElementCount : -1,
    rects.length,
    readerWordSyncProbeInteger(cx),
    readerWordSyncProbeInteger(cy),
    inViewport,
    inFrame,
    ancestorHidden,
    readerWordSyncProbeInteger(opacity * 1000),
    readerWordSyncProbeInteger(fillAlpha * 1000),
    readerWordSyncProbeInteger(scaleX * 1000),
    zIndex(own),
    visible(own),
    other ? other.childElementCount : -1,
    other ? zIndex(other) : -1,
    other ? visible(other) : -1,
    coveringCount,
    coveringMask,
  ]
  log(`wordsync-paint-probe:${fields.join(',')}`)
}

export const rejectReaderWordSyncOverlay = (runtime, fragment, reason) => {
  if (fragment?.coordinateMode !== ReaderWordSyncV1ExtractedUtf8Mode) return false
  runtime.clearOverlay({ preservePlayed: false })
  runtime.postOverlayFragmentInactive(fragment, reason)
  return true
}

const descriptorFingerprint = value => {
  if (typeof value === 'string') return value.trim()
  return nonNegativeInteger(value) ? String(value) : ''
}

const readerLivePresentationAnchorAuthority = runtime => {
  if (typeof runtime?.pageTurnLivePresentationAnchorAuthority === 'function') {
    return runtime.pageTurnLivePresentationAnchorAuthority() || null
  }
  const presentation = runtime?.pageTurnLivePresentationReceipt?.() || null
  const canonicalCommit = presentation
    ? runtime?.pageTurnTextPageCommitIdentity?.() || null
    : null
  return presentation && canonicalCommit
    ? { presentation, canonicalCommit }
    : null
}

// Names the first fail-closed guard that refused an overlay anchor. The guard names are a fixed
// vocabulary (no publication text), so the native console projector can surface them in logcat.
const rejectWordSyncAnchor = guard => {
  log(`wordsync-anchor-reject:${guard}`)
  return null
}

// Numeric-only geometry for an off-page anchor (no publication text):
// rawByteStart,rawByteEnd;frameLeft,frameTop;rectLeft,rectTop,rectRight,rectBottom;pageLeft,pageTop,pageWidth,pageHeight|...
const logWordSyncAnchorGeometry = (fragment, ranges, pages) => {
  const n = value => (Number.isFinite(Number(value)) ? Math.round(Number(value)) : -1)
  const range = ranges[0]
  const frameRect = (range?.startContainer?.ownerDocument || range?.commonAncestorContainer?.ownerDocument)
    ?.defaultView?.frameElement?.getBoundingClientRect?.()
  const rect = range?.getClientRects?.()?.[0]
  const pageText = pages.map(page => [page?.left, page?.top, page?.width, page?.height].map(n).join(',')).join('|')
  log(`wordsync-anchor-geometry:${n(fragment?.rawByteStart)},${n(fragment?.rawByteEnd)};` +
    `${n(frameRect?.left)},${n(frameRect?.top)};` +
    `${[rect?.left, rect?.top, rect?.right, rect?.bottom].map(n).join(',')};${pageText}`)
}

const liveAnchorAuthorityAbsenceGuard = runtime => {
  if (runtime?.pageTurnPreviewExposedToken) return 'authority-preview-exposed'
  if (!runtime?.pageTurnLivePresentationTargetValue) return 'authority-target-absent'
  if (!runtime?.pageTurnLivePresentationReceiptValue) return 'authority-receipt-absent'
  return 'authority-receipt-mismatch'
}

const readerMediaOverlayAnchorReceiptFromPresentation = (
  runtime,
  fragment,
  ranges,
  presentation,
  canonicalCommit
) => {
  const boundarySequence = fragment?.wordBoundarySequence ?? fragment?.overlayRequestId
  if (!nonNegativeInteger(boundarySequence)) return rejectWordSyncAnchor('boundary-sequence')
  if (
    presentation?.scope !== 'live' ||
    !exactNonBlankString(presentation.token) ||
    !exactNonBlankString(presentation.foliateSessionId) ||
    !nonNegativeInteger(presentation.pageIndex) ||
    !nonNegativeInteger(presentation.rasterGeneration) ||
    !nonNegativeInteger(presentation.textureGeneration) ||
    !Number.isSafeInteger(presentation.foregroundMutationGeneration) ||
    presentation.foregroundMutationGeneration <= 0 ||
    !Number.isSafeInteger(presentation.presentationSequence) ||
    presentation.presentationSequence <= 0
  ) return rejectWordSyncAnchor('presentation')
  const pagePosition = runtime.currentPagePosition
  const currentPageIndex = Number(pagePosition?.pageIndex)
  const currentSpineIndex = Number(pagePosition?.spineIndex)
  if (
    !Number.isSafeInteger(currentPageIndex) ||
    currentPageIndex !== presentation.pageIndex ||
    !nonNegativeInteger(currentSpineIndex)
  ) return rejectWordSyncAnchor('page-position')
  const descriptor = runtime.pageTurnRasterDescriptor?.(presentation.pageIndex)
  const paginationFingerprint = descriptorFingerprint(descriptor?.paginationFingerprint)
  const layoutFingerprint = descriptorFingerprint(descriptor?.layoutFingerprint)
  const decorationFingerprint = descriptorFingerprint(descriptor?.decorationFingerprint)
  if (
    descriptor?.visualPageOrdinal !== presentation.pageIndex ||
    descriptor?.spineIndex !== currentSpineIndex ||
    !paginationFingerprint ||
    !layoutFingerprint ||
    !decorationFingerprint
  ) return rejectWordSyncAnchor('raster-descriptor')
  if (
    !nonNegativeInteger(canonicalCommit?.layoutGeneration) ||
    !nonNegativeInteger(canonicalCommit?.viewGeneration) ||
    !nonNegativeInteger(canonicalCommit?.commitSequence) ||
    canonicalCommit?.flow !== 'paginated' ||
    canonicalCommit?.index !== currentSpineIndex ||
    !nonNegativeInteger(canonicalCommit?.pageIndex) ||
    !Number.isSafeInteger(canonicalCommit?.pageCount) ||
    canonicalCommit.pageCount <= 0 ||
    canonicalCommit.pageIndex >= canonicalCommit.pageCount ||
    canonicalCommit.pageIndex !== descriptor.chapterPageIndex ||
    canonicalCommit.pageCount !== descriptor.chapterPageCount
  ) return rejectWordSyncAnchor('canonical-commit')
  const captureGeometry = runtime.pageTurnCaptureGeometry?.()
  const pages = Array.isArray(captureGeometry?.pages) ? captureGeometry.pages : []
  if (
    !Number.isFinite(captureGeometry?.viewportWidth) ||
    captureGeometry.viewportWidth <= 0 ||
    !Number.isFinite(captureGeometry?.viewportHeight) ||
    captureGeometry.viewportHeight <= 0 ||
    !['single', 'spread'].includes(captureGeometry?.mode) ||
    pages.length === 0
  ) return rejectWordSyncAnchor('capture-geometry')
  const resolvedRanges = Array.isArray(ranges)
    ? ranges.filter(range => range && typeof range.getClientRects === 'function')
    : []
  if (resolvedRanges.length === 0) return rejectWordSyncAnchor('range-unresolved')
  const pageLocalRects = []
  for (const range of resolvedRanges) {
    const rangeDocument = range.startContainer?.ownerDocument ||
      range.commonAncestorContainer?.ownerDocument
    const rangeFrame = rangeDocument?.defaultView?.frameElement
    const frameRect = rangeFrame?.getBoundingClientRect?.()
    const frameLeft = rangeFrame ? Number(frameRect?.left) : 0
    const frameTop = rangeFrame ? Number(frameRect?.top) : 0
    if (!Number.isFinite(frameLeft) || !Number.isFinite(frameTop)) return rejectWordSyncAnchor('frame-offset')
    for (const clientRect of Array.from(range.getClientRects())) {
      const clientLeft = Number(clientRect?.left) + frameLeft
      const clientTop = Number(clientRect?.top) + frameTop
      const clientRight = Number(clientRect?.right) + frameLeft
      const clientBottom = Number(clientRect?.bottom) + frameTop
      if (
        ![clientLeft, clientTop, clientRight, clientBottom].every(Number.isFinite) ||
        clientRight <= clientLeft || clientBottom <= clientTop
      ) continue
      for (const page of pages) {
        const pageLeft = Number(page?.left)
        const pageTop = Number(page?.top)
        const pageWidth = Number(page?.width)
        const pageHeight = Number(page?.height)
        if (
          !['full', 'left', 'right'].includes(page?.role) ||
          ![pageLeft, pageTop, pageWidth, pageHeight].every(Number.isFinite) ||
          pageWidth <= 0 || pageHeight <= 0
        ) return rejectWordSyncAnchor('page-geometry')
        const left = Math.max(clientLeft, pageLeft)
        const top = Math.max(clientTop, pageTop)
        const right = Math.min(clientRight, pageLeft + pageWidth)
        const bottom = Math.min(clientBottom, pageTop + pageHeight)
        if (right <= left || bottom <= top) continue
        pageLocalRects.push({
          role: page.role,
          left: left - pageLeft,
          top: top - pageTop,
          width: right - left,
          height: bottom - top,
        })
      }
    }
  }
  if (pageLocalRects.length === 0) {
    logWordSyncAnchorGeometry(fragment, resolvedRanges, pages)
    return rejectWordSyncAnchor('range-off-page')
  }
  const previousAnchorGeneration = Number(runtime.wordSyncAnchorGeneration) || 0
  if (!nonNegativeInteger(previousAnchorGeneration) || previousAnchorGeneration >= Number.MAX_SAFE_INTEGER) {
    return rejectWordSyncAnchor('anchor-generation')
  }
  const anchorGeneration = previousAnchorGeneration + 1
  runtime.wordSyncAnchorGeneration = anchorGeneration
  return {
    foliateSessionId: presentation.foliateSessionId,
    destinationCommitToken: presentation.token,
    visualPageOrdinal: presentation.pageIndex,
    spineIndex: currentSpineIndex,
    rasterGeneration: presentation.rasterGeneration,
    textureGeneration: presentation.textureGeneration,
    presentationMutationGeneration: presentation.foregroundMutationGeneration,
    presentationSequence: presentation.presentationSequence,
    anchorGeneration,
    boundarySequence,
    layoutGeneration: canonicalCommit.layoutGeneration,
    viewGeneration: canonicalCommit.viewGeneration,
    commitSequence: canonicalCommit.commitSequence,
    committedSpineIndex: canonicalCommit.index,
    committedChapterPageIndex: canonicalCommit.pageIndex,
    committedChapterPageCount: canonicalCommit.pageCount,
    paginationFingerprint,
    layoutFingerprint,
    readerSettingsRasterKey: decorationFingerprint,
    captureGeometry,
    pageLocalRects,
  }
}

export const readerMediaOverlayAnchorReceipt = (runtime, fragment, ranges) => {
  const authority = readerLivePresentationAnchorAuthority(runtime)
  return readerMediaOverlayAnchorReceiptFromPresentation(
    runtime,
    fragment,
    ranges,
    authority?.presentation,
    authority?.canonicalCommit
  )
}

// The current word alone, in the receipt's page-local space: the native flow mask sweeps it in
// over the word's audio time while the rest of the persistent span stays read.
const withReaderWordSyncHeadRects = (runtime, fragment, receipt) => {
  if (!receipt) return receipt
  // The whole fragment (not progress-cut): the native head uniform sweeps it in over its audio span.
  const head = runtime.rawTextProvenance.resolveRange(fragment, {
    visibleRange: runtime.committedVisibleTextRange,
  })
  const pages = Array.isArray(receipt.captureGeometry?.pages) ? receipt.captureGeometry.pages : []
  const rangeDocument = head?.startContainer?.ownerDocument || head?.commonAncestorContainer?.ownerDocument
  const rangeFrame = rangeDocument?.defaultView?.frameElement
  const frameRect = rangeFrame?.getBoundingClientRect?.()
  const frameLeft = rangeFrame ? Number(frameRect?.left) : 0
  const frameTop = rangeFrame ? Number(frameRect?.top) : 0
  const pageLocalHeadRects = []
  if (head && typeof head.getClientRects === 'function' && Number.isFinite(frameLeft) && Number.isFinite(frameTop)) {
    for (const clientRect of Array.from(head.getClientRects())) {
      const clientLeft = Number(clientRect?.left) + frameLeft
      const clientTop = Number(clientRect?.top) + frameTop
      const clientRight = Number(clientRect?.right) + frameLeft
      const clientBottom = Number(clientRect?.bottom) + frameTop
      if (
        ![clientLeft, clientTop, clientRight, clientBottom].every(Number.isFinite) ||
        clientRight <= clientLeft || clientBottom <= clientTop
      ) continue
      for (const page of pages) {
        const pageLeft = Number(page?.left)
        const pageTop = Number(page?.top)
        const pageWidth = Number(page?.width)
        const pageHeight = Number(page?.height)
        if (
          !['full', 'left', 'right'].includes(page?.role) ||
          ![pageLeft, pageTop, pageWidth, pageHeight].every(Number.isFinite) ||
          pageWidth <= 0 || pageHeight <= 0
        ) continue
        const left = Math.max(clientLeft, pageLeft)
        const top = Math.max(clientTop, pageTop)
        const right = Math.min(clientRight, pageLeft + pageWidth)
        const bottom = Math.min(clientBottom, pageTop + pageHeight)
        if (right <= left || bottom <= top) continue
        pageLocalHeadRects.push({
          role: page.role,
          left: left - pageLeft,
          top: top - pageTop,
          width: right - left,
          height: bottom - top,
        })
      }
    }
  }
  return { ...receipt, pageLocalHeadRects }
}

// The native page mask is what the reader sees, so it must cover the same persistent span the DOM
// overlay paints (page anchor to live progress), not only the current segment.
const readerWordSyncReceiptRange = (runtime, fragment) => runtime.rawTextProvenance.resolveRange(fragment, {
  applyProgress: true,
  visibleRange: runtime.committedVisibleTextRange,
  startByte: readerWordSyncPersistentStartByte(
    runtime.wordSyncPlayedAnchor,
    fragment,
    runtime.committedVisibleTextRange,
    runtime.readerMediaOverlayPersistentPlayed?.() === true
  ),
})

const readerWordSyncAnchorReceiptFromAuthority = (
  runtime,
  fragment,
  authority
) => {
  const range = readerWordSyncReceiptRange(runtime, fragment)
  return withReaderWordSyncHeadRects(runtime, fragment, readerMediaOverlayAnchorReceiptFromPresentation(
    runtime,
    fragment,
    range ? [range] : [],
    authority?.presentation,
    authority?.canonicalCommit
  ))
}

export const readerWordSyncAnchorReceipt = (runtime, fragment) => {
  const range = readerWordSyncReceiptRange(runtime, fragment)
  const authority = readerLivePresentationAnchorAuthority(runtime)
  if (!authority) return rejectWordSyncAnchor(liveAnchorAuthorityAbsenceGuard(runtime))
  return withReaderWordSyncHeadRects(runtime, fragment, readerMediaOverlayAnchorReceiptFromPresentation(
    runtime,
    fragment,
    range ? [range] : [],
    authority.presentation,
    authority.canonicalCommit
  ))
}

export const postReaderWordSyncOverlayActive = (
  runtime,
  fragment,
  postEvent = post,
  anchorReceipt = readerWordSyncAnchorReceipt(runtime, fragment)
) => {
  runtime.exactWordSyncActiveRequestId = fragment?.overlayRequestId ?? null
  if (!anchorReceipt) return null
  postEvent({
    type: 'overlayFragmentActive',
    ...fragment,
    anchorReceipt,
  })
  return anchorReceipt
}

const republishReaderMediaOverlayAnchorFromAuthority = (
  runtime,
  authority,
  postEvent
) => {
  const fragment = runtime?.mediaOverlayActiveFragment
  const mode = validatedReaderOverlayCoordinateMode(fragment)
  if (mode === ReaderWordSyncV1ExtractedUtf8Mode) {
    const anchorReceipt = readerWordSyncAnchorReceiptFromAuthority(
      runtime,
      fragment,
      authority
    )
    return postReaderWordSyncOverlayActive(
      runtime,
      fragment,
      postEvent,
      anchorReceipt
    ) != null
  }
  if (mode !== ReaderCueV1DomUtf16Mode) return false
  const anchorReceipt = readerMediaOverlayAnchorReceiptFromPresentation(
    runtime,
    fragment,
    runtime.mediaOverlayActiveRanges,
    authority?.presentation,
    authority?.canonicalCommit
  )
  if (!anchorReceipt) return false
  postEvent({
    type: 'overlayFragmentActive',
    ...fragment,
    anchorReceipt,
  })
  return true
}

export const republishReaderMediaOverlayAnchor = (
  runtime,
  postEvent = post
) => {
  const authority = readerLivePresentationAnchorAuthority(runtime)
  return authority
    ? republishReaderMediaOverlayAnchorFromAuthority(runtime, authority, postEvent)
    : false
}

export const readerLivePresentationReceiptAndRepublishActiveMediaOverlayAnchor = (
  runtime,
  postEvent = post
) => {
  const authority = readerLivePresentationAnchorAuthority(runtime)
  if (authority) {
    republishReaderMediaOverlayAnchorFromAuthority(runtime, authority, postEvent)
  }
  return authority?.presentation || null
}

const presentReaderWordSyncOverlayFragment = (runtime, fragment) => {
  runtime.exactWordSyncActiveRequestId = fragment.overlayRequestId
  if (!runtime.rawTextProvenance.rangeIsVisible(fragment, runtime.committedVisibleTextRange)) {
    return 'outside-visible-page'
  }
  const anchorReceipt = readerWordSyncAnchorReceipt(runtime, fragment)
  if (!anchorReceipt) return 'anchor-rejected'
  if (!runtime.paintActiveMediaOverlayFragment(fragment)) return 'paint-rejected'
  postReaderWordSyncOverlayActive(runtime, fragment, post, anchorReceipt)
  return null
}

export const retryReaderWordSyncOverlayFragment = (runtime, fragment) =>
  validatedReaderOverlayCoordinateMode(fragment) === ReaderWordSyncV1ExtractedUtf8Mode &&
  presentReaderWordSyncOverlayFragment(runtime, fragment) == null

// A cue progress that cannot be shown or painted is rejected. One exact word progress that cannot
// be resolved, shown or painted keeps the same-request presentation instead of tearing it down and
// pausing playback (#24). Numeric trace only: reason,sequence,start,end,resolved,failure,byteLength.
export const refuseReaderWordSyncProgress = (runtime, fragment, rawMode, reason, previousFragment) => {
  if (!rawMode) return void runtime.rejectOverlayFragment(fragment, reason)
  const provenance = runtime.rawTextProvenance
  const resolved = provenance.resolveRange(fragment) ? 1 : 0
  const [failure, byteLength] = resolved ? [0, -1] : provenance.rangeFailure(fragment)
  log(`wordsync-progress-degraded:${reason},${fragment.wordBoundarySequence ?? -1},${fragment.rawByteStart ?? -1},${fragment.rawByteEnd ?? -1},${resolved},${failure},${byteLength}`)
  if (!previousFragment || runtime.mediaOverlayActiveFragment === previousFragment) return
  runtime.paintActiveMediaOverlayFragment(previousFragment)
}

export const applyReaderWordSyncOverlayFragment = (runtime, fragment) => {
  const mode = validatedReaderOverlayCoordinateMode(fragment)
  if (mode === ReaderCueV1DomUtf16Mode) return false
  if (mode !== ReaderWordSyncV1ExtractedUtf8Mode) {
    runtime.rejectOverlayFragment(fragment, 'invalid-coordinate-mode')
    return true
  }
  if (runtime.deferExactWordSyncOverlayFragment?.(fragment, { presentation: true }) === true) return true
  const rejectionReason = presentReaderWordSyncOverlayFragment(runtime, fragment)
  if (rejectionReason) runtime.rejectOverlayFragment(fragment, rejectionReason)
  return true
}

const isGoSpace = codePoint =>
  (codePoint >= 0x09 && codePoint <= 0x0d) || codePoint === 0x20 ||
  codePoint === 0x85 || codePoint === 0xa0 || codePoint === 0x1680 ||
  (codePoint >= 0x2000 && codePoint <= 0x200a) || codePoint === 0x2028 ||
  codePoint === 0x2029 || codePoint === 0x202f || codePoint === 0x205f ||
  codePoint === 0x3000

const goTrimSpace = value => {
  let start = 0
  let end = value.length
  while (start < end) {
    const codePoint = value.codePointAt(start)
    if (!isGoSpace(codePoint)) break
    start += codePoint > 0xffff ? 2 : 1
  }
  while (end > start) {
    const trailing = value.charCodeAt(end - 1)
    const codePoint = trailing >= 0xdc00 && trailing <= 0xdfff && end > 1
      ? value.codePointAt(end - 2)
      : trailing
    if (!isGoSpace(codePoint)) break
    end -= codePoint > 0xffff ? 2 : 1
  }
  return start === 0 && end === value.length ? value : value.slice(start, end)
}

const decodeGoNumericEntity = entity => {
  const hexadecimal = entity.length > 2 && (entity[2] === 'x' || entity[2] === 'X')
  const digitStart = hexadecimal ? 3 : 2
  const digitEnd = entity.endsWith(';') ? entity.length - 1 : entity.length
  const base = hexadecimal ? 16 : 10
  let value = 0
  let overflow = false
  for (let index = digitStart; index < digitEnd; index += 1) {
    const digit = Number.parseInt(entity[index], base)
    if (value > Math.floor((0x10ffff - digit) / base)) overflow = true
    else if (!overflow) value = value * base + digit
  }
  const codePoint = overflow || value === 0 || (value >= 0xd800 && value <= 0xdfff)
    ? 0xfffd
    : value >= 0x80 && value <= 0x9f
      ? GoC1ReplacementTable[value - 0x80]
      : value
  return String.fromCodePoint(codePoint)
}

const browserUnescapeNamedEntities = value => {
  if (!value.includes('&')) return value
  const parsed = new DOMParser().parseFromString(`<body>${value}</body>`, 'text/html')
  return parsed.body.textContent || ''
}

const goHtmlUnescapeString = value => {
  let output = ''
  let sourceIndex = 0
  NumericEntityPattern.lastIndex = 0
  for (const match of value.matchAll(NumericEntityPattern)) {
    output += browserUnescapeNamedEntities(value.slice(sourceIndex, match.index))
    output += decodeGoNumericEntity(match[0])
    sourceIndex = match.index + match[0].length
  }
  output += browserUnescapeNamedEntities(value.slice(sourceIndex))
  return output
}

const foldedCharacterEquals = (left, right) =>
  left === right || left.toLowerCase() === right.toLowerCase() ||
  left.toUpperCase() === right.toUpperCase()

const matchesFoldedLiteralAt = (source, index, literal) => {
  if (index < 0 || index + literal.length > source.length) return false
  for (let offset = 0; offset < literal.length; offset += 1) {
    if (!foldedCharacterEquals(source[index + offset], literal[offset])) return false
  }
  return true
}

const foldedLiteralPositions = (source, literal) => {
  const positions = []
  let scanIndex = 0
  while (scanIndex < source.length) {
    const candidate = source.indexOf('<', scanIndex)
    if (candidate < 0) break
    if (matchesFoldedLiteralAt(source, candidate, literal)) positions.push(candidate)
    scanIndex = candidate + 1
  }
  return positions
}

const replaceScriptAndStyleElements = source => {
  const scriptClosings = foldedLiteralPositions(source, ScriptClosingTag)
  const styleClosings = foldedLiteralPositions(source, StyleClosingTag)
  let scriptClosingIndex = 0
  let styleClosingIndex = 0
  let copyStart = 0
  let scanIndex = 0
  const output = []
  while (scanIndex < source.length) {
    if (source[scanIndex] !== '<') {
      scanIndex += 1
      continue
    }
    const isScript = matchesFoldedLiteralAt(source, scanIndex, ScriptOpeningTag)
    const isStyle = !isScript && matchesFoldedLiteralAt(source, scanIndex, StyleOpeningTag)
    if (!isScript && !isStyle) {
      scanIndex += 1
      continue
    }
    const openingTag = isScript ? ScriptOpeningTag : StyleOpeningTag
    const closingTag = isScript ? ScriptClosingTag : StyleClosingTag
    const closingPositions = isScript ? scriptClosings : styleClosings
    let closingIndex = isScript ? scriptClosingIndex : styleClosingIndex
    const minimumClosingIndex = scanIndex + openingTag.length
    while (closingIndex < closingPositions.length &&
      closingPositions[closingIndex] < minimumClosingIndex) closingIndex += 1
    if (isScript) scriptClosingIndex = closingIndex
    else styleClosingIndex = closingIndex
    if (closingIndex >= closingPositions.length) {
      scanIndex += 1
      continue
    }
    output.push(source.slice(copyStart, scanIndex), ' ')
    scanIndex = closingPositions[closingIndex] + closingTag.length
    copyStart = scanIndex
  }
  if (!output.length) return source
  output.push(source.slice(copyStart))
  return output.join('')
}

const replaceSelectedClosingTags = source => {
  let copyStart = 0
  let scanIndex = 0
  const output = []
  while (scanIndex < source.length) {
    if (source[scanIndex] !== '<') {
      scanIndex += 1
      continue
    }
    const tag = SelectedClosingTags.find(candidate =>
      matchesFoldedLiteralAt(source, scanIndex, candidate))
    if (!tag) {
      scanIndex += 1
      continue
    }
    output.push(source.slice(copyStart, scanIndex), '. ')
    scanIndex += tag.length
    copyStart = scanIndex
  }
  if (!output.length) return source
  output.push(source.slice(copyStart))
  return output.join('')
}

const replaceGenericTags = source => {
  let copyStart = 0
  let scanIndex = 0
  const output = []
  while (scanIndex < source.length) {
    const openingIndex = source.indexOf('<', scanIndex)
    if (openingIndex < 0) break
    const closingIndex = source.indexOf('>', openingIndex + 1)
    if (closingIndex < 0) break
    if (closingIndex === openingIndex + 1) {
      scanIndex = closingIndex + 1
      continue
    }
    output.push(source.slice(copyStart, openingIndex), ' ')
    scanIndex = closingIndex + 1
    copyStart = scanIndex
  }
  if (!output.length) return source
  output.push(source.slice(copyStart))
  return output.join('')
}

export const extractBinderyV1Text = source => {
  let text = replaceScriptAndStyleElements(source)
  text = replaceSelectedClosingTags(text)
  text = replaceGenericTags(text)
  text = goHtmlUnescapeString(text)
  text = text.replace(AsciiWhitespacePattern, ' ')
  return goTrimSpace(text)
}

const tokenizeText = (text, pattern) => {
  const encoder = new TextEncoder()
  const tokens = []
  let characterIndex = 0
  let byteOffset = 0
  pattern.lastIndex = 0
  for (const match of text.matchAll(pattern)) {
    const start = match.index
    const end = start + match[0].length
    byteOffset += encoder.encode(text.slice(characterIndex, start)).length
    const byteStart = byteOffset
    byteOffset += encoder.encode(text.slice(start, end)).length
    tokens.push({ index: tokens.length, text: match[0], byteStart, byteEnd: byteOffset })
    characterIndex = end
  }
  byteOffset += encoder.encode(text.slice(characterIndex)).length
  return { byteLength: byteOffset, tokens }
}

const tokenizeExtractedText = text => tokenizeText(text, WordTokenPattern)
const tokenizeUnicodeText = text => tokenizeText(text, UnicodeWordTokenPattern)

const nodeIsInExcludedElement = node => {
  let element = node?.nodeType === 1 ? node : node?.parentElement || node?.parentNode
  while (element?.nodeType === 1) {
    const name = String(element.localName || element.nodeName || '').toLowerCase()
    if (name === 'script' || name === 'style') return true
    element = element.parentElement || element.parentNode
  }
  return false
}

const textNodeIsExcluded = node => nodeIsInExcludedElement(node)

// Chapter illustration plates (render profile, Darkaxt/Navic#74) are reader chrome inserted into
// the section body: they carry no book text, so they never move WordSync byte offsets.
const ReaderIllustrationPlateAttribute = 'data-navic-illustration'

const nodeIsInIllustrationPlate = node => {
  let element = node?.nodeType === 1 ? node : node?.parentElement || node?.parentNode
  while (element?.nodeType === 1) {
    if (element.hasAttribute?.(ReaderIllustrationPlateAttribute)) return true
    element = element.parentElement || element.parentNode
  }
  return false
}

const mutationCanChangeDocumentTokens = mutation => {
  if (nodeIsInExcludedElement(mutation?.target)) return false
  if (nodeIsInIllustrationPlate(mutation?.target)) return false
  if (mutation?.type === 'characterData') return true
  if (mutation?.type !== 'childList') return false
  return [...(mutation.addedNodes || []), ...(mutation.removedNodes || [])]
    .some(node => !nodeIsInExcludedElement(node) && !nodeIsInIllustrationPlate(node) &&
      (node?.nodeType === 1 || node?.nodeType === 3 || node?.nodeType === 4))
}

const SelectedClosingElementNames = new Set([
  'p', 'h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'div', 'section', 'li',
])

const projectionPoint = (node, offset) => ({ node, offset })

const appendProjectionText = (atoms, value, startPoint, endPoint) => {
  for (let offset = 0; offset < value.length;) {
    const codePoint = value.codePointAt(offset)
    const width = codePoint > 0xffff ? 2 : 1
    atoms.push({
      text: value.slice(offset, offset + width),
      startPoint: startPoint(offset),
      endPoint: endPoint(offset + width),
    })
    offset += width
  }
}

const appendSyntheticProjectionText = (atoms, value, startPoint, endPoint = startPoint) =>
  appendProjectionText(atoms, value, () => startPoint, () => endPoint)

const rawDomProjectionAtoms = doc => {
  const root = doc?.documentElement
  if (!root) return []
  const atoms = []
  const visit = node => {
    if (node?.nodeType === 3 || node?.nodeType === 4) {
      if (textNodeIsExcluded(node)) return
      const value = node.nodeValue || ''
      appendProjectionText(
        atoms,
        value,
        offset => projectionPoint(node, offset),
        offset => projectionPoint(node, offset)
      )
      return
    }
    if (node?.nodeType !== 1) {
      const parent = node?.parentNode
      if (!parent) return
      const index = Array.prototype.indexOf.call(parent.childNodes || [], node)
      if (index >= 0) {
        appendSyntheticProjectionText(
          atoms,
          ' ',
          projectionPoint(parent, index),
          projectionPoint(parent, index + 1)
        )
      }
      return
    }
    if (node.hasAttribute?.(ReaderIllustrationPlateAttribute)) return
    const name = String(node.localName || node.nodeName || '').toLowerCase()
    const parent = node.parentNode
    const siblingIndex = parent
      ? Array.prototype.indexOf.call(parent.childNodes || [], node)
      : -1
    if (name === 'script' || name === 'style') {
      const start = parent && siblingIndex >= 0
        ? projectionPoint(parent, siblingIndex)
        : projectionPoint(node, 0)
      const end = parent && siblingIndex >= 0
        ? projectionPoint(parent, siblingIndex + 1)
        : projectionPoint(node, node.childNodes?.length || 0)
      appendSyntheticProjectionText(atoms, ' ', start, end)
      return
    }
    appendSyntheticProjectionText(atoms, ' ', projectionPoint(node, 0))
    for (const child of Array.from(node.childNodes || [])) visit(child)
    const closingPoint = projectionPoint(node, node.childNodes?.length || 0)
    appendSyntheticProjectionText(
      atoms,
      SelectedClosingElementNames.has(name) ? '. ' : ' ',
      closingPoint
    )
  }
  visit(root)
  return atoms
}

const asciiWhitespaceAtom = atom => /^[\t\n\f\r ]$/u.test(atom.text)

const normalizeDomProjectionAtoms = (doc, extracted) => {
  const rawAtoms = rawDomProjectionAtoms(doc)
  const collapsed = []
  for (let index = 0; index < rawAtoms.length;) {
    const atom = rawAtoms[index]
    if (!asciiWhitespaceAtom(atom)) {
      collapsed.push(atom)
      index += 1
      continue
    }
    let endIndex = index + 1
    while (endIndex < rawAtoms.length && asciiWhitespaceAtom(rawAtoms[endIndex])) endIndex += 1
    collapsed.push({
      text: ' ',
      startPoint: atom.startPoint,
      endPoint: rawAtoms[endIndex - 1].endPoint,
    })
    index = endIndex
  }
  let start = 0
  let end = collapsed.length
  while (start < end && isGoSpace(collapsed[start].text.codePointAt(0))) start += 1
  while (end > start && isGoSpace(collapsed[end - 1].text.codePointAt(0))) end -= 1
  let atoms = collapsed.slice(start, end)
  const projected = atoms.map(atom => atom.text).join('')
  if (projected !== extracted && extracted.endsWith(projected)) {
    const prefix = extracted.slice(0, extracted.length - projected.length)
    if (/^﻿ ?$/u.test(prefix)) {
      const rootPoint = projectionPoint(doc.documentElement, 0)
      const prefixAtoms = []
      appendSyntheticProjectionText(prefixAtoms, prefix, rootPoint)
      atoms = prefixAtoms.concat(atoms)
    }
  }
  return atoms
}

const setPointByte = (byNode, point, byteOffset, preferMaximum) => {
  let byOffset = byNode.get(point.node)
  if (!byOffset) {
    byOffset = new Map()
    byNode.set(point.node, byOffset)
  }
  const previous = byOffset.get(point.offset)
  if (previous == null || (preferMaximum ? byteOffset > previous : byteOffset < previous)) {
    byOffset.set(point.offset, byteOffset)
  }
}

const exactDomProjection = (doc, extracted) => {
  const atoms = normalizeDomProjectionAtoms(doc, extracted)
  if (atoms.map(atom => atom.text).join('') !== extracted) return null
  const encoder = new TextEncoder()
  const startPointByByte = new Map()
  const endPointByByte = new Map()
  const startByteByNode = new Map()
  const endByteByNode = new Map()
  let byteOffset = 0
  for (const atom of atoms) {
    const byteStart = byteOffset
    const byteEnd = byteStart + encoder.encode(atom.text).length
    atom.byteStart = byteStart
    atom.byteEnd = byteEnd
    if (!startPointByByte.has(byteStart)) startPointByByte.set(byteStart, atom.startPoint)
    endPointByByte.set(byteEnd, atom.endPoint)
    setPointByte(startByteByNode, atom.startPoint, byteStart, false)
    setPointByte(endByteByNode, atom.endPoint, byteEnd, true)
    byteOffset = byteEnd
  }
  const atomByteStarts = Object.freeze(atoms.map(atom => atom.byteStart))
  return {
    atoms,
    atomByteStarts,
    byteLength: byteOffset,
    startPointByByte,
    endPointByByte,
    startByteByNode,
    endByteByNode,
  }
}

// Mid-chapter illustration plates (plate-before-block) are anchored at the extracted-text byte of
// the first letter or digit of their block. Map it on the document's own projection (plates skip
// themselves): the atom at that byte must start a word in a text node, or nothing is placed.
const ReaderWordStartAtomPattern = /^[\p{L}\p{N}]$/u

const utf8ByteLength = text => {
  let length = 0
  for (const character of text) {
    const codePoint = character.codePointAt(0)
    length += codePoint < 0x80 ? 1 : codePoint < 0x800 ? 2 : codePoint < 0x10000 ? 3 : 4
  }
  return length
}

export const readerExtractedByteWordStartPoint = (doc, byteOffset) => {
  if (!doc?.documentElement || !Number.isSafeInteger(byteOffset) || byteOffset < 0) return null
  let byte = 0
  let previous = null
  for (const atom of normalizeDomProjectionAtoms(doc, '')) {
    if (byte > byteOffset) return null
    if (byte === byteOffset) {
      const node = atom.startPoint?.node
      if (!ReaderWordStartAtomPattern.test(atom.text)) return null
      if (previous && ReaderWordStartAtomPattern.test(previous.text)) return null
      return node?.nodeType === 3 || node?.nodeType === 4 ? atom.startPoint : null
    }
    byte += utf8ByteLength(atom.text)
    previous = atom
  }
  return null
}

const pointByte = (byNode, node, offset) => byNode.get(node)?.get(offset)

// Page boundaries often fall inside a collapsed whitespace run or on an element-level offset, which
// no projection atom starts or ends at exactly. Resolve such a boundary to the nearest projected
// atom inside the range: the first atom starting at/after a start boundary, or the last atom ending
// at/before an end boundary. Atoms are in document order, so a binary search over them is exact.
const nearestAtomByte = (projection, doc, node, offset, edge) => {
  const atoms = projection?.atoms
  if (!atoms?.length || typeof doc?.createRange !== 'function') return null
  const probe = doc.createRange()
  // -1: boundary before the atom point, 0: equal, 1: after.
  const compareBoundary = point => {
    probe.setStart(point.node, point.offset)
    probe.collapse(true)
    return probe.comparePoint(node, offset)
  }
  try {
    if (edge === 'start') {
      let lo = 0
      let hi = atoms.length
      while (lo < hi) {
        const mid = (lo + hi) >> 1
        if (compareBoundary(atoms[mid].startPoint) <= 0) hi = mid
        else lo = mid + 1
      }
      return lo < atoms.length ? atoms[lo].byteStart : null
    }
    let lo = -1
    let hi = atoms.length - 1
    while (lo < hi) {
      const mid = (lo + hi + 1) >> 1
      if (compareBoundary(atoms[mid].endPoint) >= 0) lo = mid
      else hi = mid - 1
    }
    return lo >= 0 ? atoms[lo].byteEnd : null
  } catch (_) {
    return null
  }
}

const projectionAtomIndexForByteStart = (projection, byteStart) => {
  let low = 0
  let high = projection.atomByteStarts.length
  while (low < high) {
    const middle = Math.floor((low + high) / 2)
    if (projection.atomByteStarts[middle] < byteStart) low = middle + 1
    else high = middle
  }
  return projection.atomByteStarts[low] === byteStart ? low : -1
}

const projectionTextForByteRange = (projection, byteStart, byteEnd) => {
  if (!nonNegativeInteger(byteStart) || !nonNegativeInteger(byteEnd) || byteEnd <= byteStart) return null
  const startIndex = projectionAtomIndexForByteStart(projection, byteStart)
  if (startIndex < 0) return null
  let cursor = byteStart
  let text = ''
  for (let index = startIndex; index < projection.atoms.length; index += 1) {
    const atom = projection.atoms[index]
    if (atom.byteStart >= byteEnd) break
    if (atom.byteStart !== cursor || atom.byteEnd > byteEnd) return null
    text += atom.text
    cursor = atom.byteEnd
  }
  return cursor === byteEnd ? text : null
}

const sha256 = async bytes => {
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', bytes))
  return `sha256:${Array.from(digest, byte => byte.toString(16).padStart(2, '0')).join('')}`
}

const validDescriptor = descriptor =>
  descriptor && typeof descriptor === 'object' &&
  exactNonBlankString(descriptor.id) && exactNonBlankString(descriptor.href) &&
  nonNegativeInteger(descriptor.spineIndex) &&
  typeof descriptor.sourceHash === 'string' && CanonicalSha256.test(descriptor.sourceHash) &&
  typeof descriptor.extractedTextHash === 'string' && CanonicalSha256.test(descriptor.extractedTextHash) &&
  nonNegativeInteger(descriptor.byteLength) && nonNegativeInteger(descriptor.tokenCount)

const exactSectionMapping = (book, descriptor) => {
  const resources = book?.resources
  if (!resources || !Array.isArray(resources.spine) || typeof resources.getItemByID !== 'function') return null
  if (!Array.isArray(book.sections)) return null
  let compactIndex = 0
  let target = null
  resources.spine.forEach((spineItem, spineIndex) => {
    const item = resources.getItemByID(spineItem?.idref)
    if (!item) return
    const section = book.sections[compactIndex]
    if (spineIndex === descriptor.spineIndex) target = { compactIndex, spineIndex, item, section }
    compactIndex += 1
  })
  if (!target || target.item?.href !== descriptor.href || target.section?.id !== descriptor.href) return null
  if (target.section?.href != null && target.section.href !== descriptor.href) return null
  return target
}

const loadedContentForMapping = (contents, mapping) =>
  (contents || []).find(content =>
    content?.doc && Number.isInteger(Number(content.index)) &&
    Number(content.index) === mapping.compactIndex
  ) || null

export class ReaderWordSyncProvenanceStore {
  constructor({ postStatus, maxSourceBytes = ReaderRawSourceByteLimit } = {}) {
    this.postStatus = typeof postStatus === 'function' ? postStatus : () => {}
    this.maxSourceBytes = Math.min(ReaderRawSourceByteLimit, Math.max(1, Number(maxSourceBytes) || 0))
    this.descriptors = new Map()
    this.readyById = new Map()
    this.attemptById = new Map()
  }

  clear() {
    for (const ready of this.readyById.values()) ready.observer?.disconnect()
    for (const id of this.descriptors.keys()) this.bumpAttempt(id)
    this.descriptors.clear()
    this.readyById.clear()
  }

  async install(descriptor, book, contents = []) {
    if (!validDescriptor(descriptor)) {
      if (exactNonBlankString(descriptor?.id)) {
        this.bumpAttempt(descriptor.id)
        this.descriptors.delete(descriptor.id)
        this.postRejected(descriptor.id, 'invalid-descriptor')
      }
      return false
    }
    const trusted = Object.freeze({ ...descriptor })
    this.descriptors.set(trusted.id, trusted)
    this.clearReady(trusted.id)
    this.postPending(trusted.id, 'content-not-loaded')
    return this.mapDescriptorSafely(trusted, book, contents)
  }

  async mapLoadedDocuments(book, contents = []) {
    const results = []
    for (const descriptor of this.descriptors.values()) {
      results.push(await this.mapDescriptorSafely(descriptor, book, contents))
    }
    return results.every(Boolean)
  }

  async mapDescriptorSafely(descriptor, book, contents) {
    const attempt = this.bumpAttempt(descriptor.id)
    this.clearReady(descriptor.id)
    try {
      return await this.mapDescriptor(descriptor, book, contents, attempt)
    } catch (_) {
      this.postRejectedIfCurrent(descriptor, attempt, 'source-unavailable')
      return false
    }
  }

  async mapDescriptor(descriptor, book, contents, attempt) {
    const mapping = exactSectionMapping(book, descriptor)
    if (!mapping) {
      this.postRejectedIfCurrent(descriptor, attempt, 'section-mismatch')
      return false
    }
    const content = loadedContentForMapping(contents, mapping)
    if (!content) {
      if (this.isCurrentAttempt(descriptor, attempt)) {
        this.postPending(descriptor.id, 'content-not-loaded')
      }
      return false
    }
    this.postPending(descriptor.id)
    const timing = [performance.now()]
    const mark = () => timing.push(performance.now())
    let bytes
    try {
      const blob = await book.loadBlob(descriptor.href)
      if (!blob || typeof blob.arrayBuffer !== 'function') throw new Error('source unavailable')
      if (Number.isFinite(blob.size) && blob.size > this.maxSourceBytes) {
        this.postRejectedIfCurrent(descriptor, attempt, 'source-too-large')
        return false
      }
      bytes = new Uint8Array(await blob.arrayBuffer())
    } catch (_) {
      this.postRejectedIfCurrent(descriptor, attempt, 'source-unavailable')
      return false
    }
    if (!this.isCurrentAttempt(descriptor, attempt)) return false
    if (bytes.byteLength > this.maxSourceBytes) {
      this.postRejectedIfCurrent(descriptor, attempt, 'source-too-large')
      return false
    }
    mark()
    const sourceHash = await sha256(bytes)
    mark()
    if (!this.isCurrentAttempt(descriptor, attempt)) return false
    if (sourceHash !== descriptor.sourceHash) {
      this.postRejectedIfCurrent(descriptor, attempt, 'source-hash-mismatch')
      return false
    }
    let source
    try {
      source = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes)
    } catch (_) {
      this.postRejectedIfCurrent(descriptor, attempt, 'invalid-utf8')
      return false
    }
    const extracted = extractBinderyV1Text(source)
    const extractedBytes = new TextEncoder().encode(extracted)
    const extractedTextHash = await sha256(extractedBytes)
    if (!this.isCurrentAttempt(descriptor, attempt)) return false
    if (extractedTextHash !== descriptor.extractedTextHash) {
      this.postRejectedIfCurrent(descriptor, attempt, 'extracted-hash-mismatch')
      return false
    }
    if (extractedBytes.byteLength !== descriptor.byteLength) {
      this.postRejectedIfCurrent(descriptor, attempt, 'extracted-length-mismatch')
      return false
    }
    mark()
    const sourceTokenization = tokenizeExtractedText(extracted)
    mark()
    if (sourceTokenization.byteLength !== descriptor.byteLength ||
      sourceTokenization.tokens.length !== descriptor.tokenCount) {
      this.postRejectedIfCurrent(descriptor, attempt, 'token-count-mismatch')
      return false
    }
    const projection = exactDomProjection(content.doc, extracted)
    mark()
    if (!projection || projection.byteLength !== descriptor.byteLength) {
      this.postRejectedIfCurrent(descriptor, attempt, 'token-sequence-mismatch')
      return false
    }
    const projectedTokenization = tokenizeExtractedText(
      projection.atoms.map(atom => atom.text).join('')
    )
    if (projectedTokenization.tokens.length !== descriptor.tokenCount) {
      this.postRejectedIfCurrent(descriptor, attempt, 'token-count-mismatch')
      return false
    }
    if (!this.isCurrentAttempt(descriptor, attempt)) return false
    const tokens = sourceTokenization.tokens.map(sourceToken => {
      const startPoint = projection.startPointByByte.get(sourceToken.byteStart)
      const endPoint = projection.endPointByByte.get(sourceToken.byteEnd)
      return startPoint && endPoint
        ? { ...sourceToken, startPoint, endPoint }
        : null
    })
    const progressTokens = tokenizeUnicodeText(extracted).tokens.map(sourceToken => {
      const startPoint = projection.startPointByByte.get(sourceToken.byteStart)
      const endPoint = projection.endPointByByte.get(sourceToken.byteEnd)
      return startPoint && endPoint
        ? { ...sourceToken, startPoint, endPoint }
        : null
    })
    if (tokens.some(token => token == null) || progressTokens.some(token => token == null)) {
      this.postRejectedIfCurrent(descriptor, attempt, 'token-sequence-mismatch')
      return false
    }
    const ready = {
      descriptor,
      mapping,
      doc: content.doc,
      projection,
      tokens,
      progressTokens,
      valid: true,
      observer: null,
    }
    const Observer = content.doc.defaultView?.MutationObserver || globalThis.MutationObserver
    if (typeof Observer === 'function') {
      ready.observer = new Observer(mutations => {
        if (mutations.some(mutationCanChangeDocumentTokens)) {
          this.invalidateDocument(descriptor.id, ready)
        }
      })
      ready.observer.observe(content.doc.documentElement, {
        subtree: true,
        childList: true,
        characterData: true,
      })
    }
    this.readyById.set(descriptor.id, ready)
    mark()
    log(`provenance-timing:${bytes.byteLength},${timing.slice(1).map((t, i) => Math.round(t - timing[i])).join(',')}`)
    this.postReady(descriptor.id)
    return true
  }

  validateCanonicalCues(cues) {
    if (!Array.isArray(cues) || cues.length === 0) {
      return { status: 'rejected', reason: 'invalid-cue' }
    }
    let previous = null
    for (const cue of cues) {
      const sourceOrdinal = Number(cue?.sourceOrdinal)
      const locator = typeof cue?.ebookText === 'string' ? cue.ebookText : ''
      if (
        !Number.isSafeInteger(sourceOrdinal) || sourceOrdinal < 0 ||
        cue?.coordinateMode !== ReaderWordSyncV1ExtractedUtf8Mode ||
        !exactNonBlankString(cue?.textHref) ||
        !exactNonBlankString(cue?.rawProvenanceId) ||
        !nonNegativeInteger(cue?.rawSpineIndex) ||
        !nonNegativeInteger(cue?.rawByteStart) ||
        !nonNegativeInteger(cue?.rawByteEnd) || cue.rawByteEnd <= cue.rawByteStart ||
        !locator.trim()
      ) return { status: 'rejected', reason: 'invalid-cue' }
      const ready = this.currentReady(cue.rawProvenanceId)
      if (!ready || cue.textHref !== ready.descriptor.href ||
        cue.rawSpineIndex !== ready.descriptor.spineIndex) {
        return { status: 'rejected', reason: 'provenance-unavailable' }
      }
      const range = this.resolveRange({ ...cue, ebookText: undefined })
      if (!range || range.collapsed || !this.resolvedRangeMatchesText(range, locator, cue)) {
        return { status: 'rejected', reason: 'slice-mismatch' }
      }
      if (previous) {
        const sameDocument = range.startContainer?.ownerDocument ===
          previous.range.startContainer?.ownerDocument
        let domDecreased = true
        if (sameDocument) {
          try {
            const RangeClass = range.startContainer.ownerDocument.defaultView?.Range || globalThis.Range
            domDecreased = range.compareBoundaryPoints(
              RangeClass.START_TO_START,
              previous.range
            ) < 0
          } catch (_) {
            domDecreased = true
          }
        }
        if (
          sourceOrdinal <= previous.sourceOrdinal ||
          cue.rawByteStart < previous.rawByteStart ||
          domDecreased
        ) return { status: 'rejected', reason: 'non-monotonic' }
      }
      previous = { sourceOrdinal, rawByteStart: cue.rawByteStart, range }
    }
    return { status: 'ready' }
  }

  // A sentence-level fragment can begin on the previous page. While its progress has not yet
  // reached the visible page, extend the progressed range to the first token that does, so the
  // highlight and its anchor start on the page the reader is looking at.
  progressEndReachingVisibleRange(ready, fragment, endPoint, visibleRange) {
    const visibleDomRange = visibleRange?.domRange || visibleRange
    if (!visibleDomRange || visibleDomRange.startContainer?.ownerDocument !== ready.doc) return null
    const endsAfterVisibleStart = point => {
      try {
        const probe = ready.doc.createRange()
        probe.setStart(point.node, point.offset)
        const RangeClass = ready.doc.defaultView?.Range || globalThis.Range
        return probe.compareBoundaryPoints(RangeClass.START_TO_START, visibleDomRange) > 0
      } catch (_) {
        return null
      }
    }
    const progressReachesVisible = endsAfterVisibleStart(endPoint)
    if (progressReachesVisible !== false) return null
    const firstVisibleToken = ready.progressTokens.find(token =>
      token.byteEnd > fragment.rawByteStart && token.byteStart < fragment.rawByteEnd &&
      endsAfterVisibleStart(token.endPoint) === true)
    return firstVisibleToken?.endPoint || null
  }

  resolveRange(fragment, { applyProgress = false, visibleRange = null, startByte = null } = {}) {
    if (validatedReaderOverlayCoordinateMode(fragment) !== ReaderWordSyncV1ExtractedUtf8Mode) return null
    const ready = this.currentReady(fragment.rawProvenanceId)
    if (!ready || fragment.textHref !== ready.descriptor.href ||
      fragment.rawSpineIndex !== ready.descriptor.spineIndex) return null
    const persistentStartPoint = Number.isInteger(startByte) && startByte <= fragment.rawByteStart
      ? ready.projection.startPointByByte.get(startByte)
      : null
    const startPoint = persistentStartPoint || ready.projection.startPointByByte.get(fragment.rawByteStart)
    const fullEndPoint = ready.projection.endPointByByte.get(fragment.rawByteEnd)
    if (!startPoint || !fullEndPoint) return null
    let endPoint = fullEndPoint
    if (hasValue(fragment, 'rawProgressByteEnd')) {
      const progressPoint = ready.projection.endPointByByte.get(fragment.rawProgressByteEnd)
      if (!progressPoint) return null
      if (applyProgress) endPoint = progressPoint
    } else if (applyProgress && hasValue(fragment, 'rawProgressFraction')) {
      const includedTokens = ready.progressTokens.filter(token =>
        token.byteEnd > fragment.rawByteStart && token.byteStart < fragment.rawByteEnd)
      if (includedTokens.length === 0) return null
      const progressedTokenCount = Math.max(
        1,
        Math.min(
          includedTokens.length,
          Math.ceil(includedTokens.length * fragment.rawProgressFraction)
        )
      )
      const progressToken = includedTokens[progressedTokenCount - 1]
      endPoint = progressToken.endPoint
    }
    if (applyProgress) {
      endPoint = this.progressEndReachingVisibleRange(ready, fragment, endPoint, visibleRange) || endPoint
    }
    const range = ready.doc.createRange()
    try {
      range.setStart(startPoint.node, startPoint.offset)
      range.setEnd(endPoint.node, endPoint.offset)
    } catch (_) {
      this.invalidateDocument(fragment.rawProvenanceId, ready)
      return null
    }
    return range.collapsed ? null : range
  }

  // Side-effect-free classification of an unresolved range (#52): 1 mode, 2 no document, 3 stale
  // document, 4 href/spine, 5 start byte unmapped, 6 end byte unmapped, 7 progress byte unmapped.
  rangeFailure(fragment) {
    if (validatedReaderOverlayCoordinateMode(fragment) !== ReaderWordSyncV1ExtractedUtf8Mode) return [1, -1]
    const ready = this.readyById.get(fragment.rawProvenanceId)
    if (!ready) return [2, -1]
    const byteLength = ready.descriptor.byteLength ?? -1
    if (!ready.valid) return [3, byteLength]
    if (fragment.textHref !== ready.descriptor.href || fragment.rawSpineIndex !== ready.descriptor.spineIndex) return [4, byteLength]
    if (!ready.projection.startPointByByte.has(fragment.rawByteStart)) return [5, byteLength]
    if (!ready.projection.endPointByByte.has(fragment.rawByteEnd)) return [6, byteLength]
    if (hasValue(fragment, 'rawProgressByteEnd') &&
      !ready.projection.endPointByByte.has(fragment.rawProgressByteEnd)) return [7, byteLength]
    return [0, byteLength]
  }

  resolvedRangeMatchesText(range, expectedText, fragment) {
    if (!range || range.collapsed || typeof expectedText !== 'string' || !expectedText.trim()) return false
    const ready = this.readyForRange(range)
    if (!ready || fragment?.rawProvenanceId !== ready.descriptor.id ||
      fragment?.textHref !== ready.descriptor.href ||
      fragment?.rawSpineIndex !== ready.descriptor.spineIndex) return false
    const startPoint = ready.projection.startPointByByte.get(fragment.rawByteStart)
    const endPoint = ready.projection.endPointByByte.get(fragment.rawByteEnd)
    if (!startPoint || !endPoint ||
      range.startContainer !== startPoint.node || range.startOffset !== startPoint.offset ||
      range.endContainer !== endPoint.node || range.endOffset !== endPoint.offset) return false
    const projectedText = projectionTextForByteRange(
      ready.projection,
      fragment.rawByteStart,
      fragment.rawByteEnd
    )
    if (projectedText == null) return false
    const actualTokens = tokenizeUnicodeText(projectedText).tokens
    const expectedTokens = tokenizeUnicodeText(expectedText).tokens
    return actualTokens.length > 0 && actualTokens.length === expectedTokens.length &&
      actualTokens.every((token, index) => token.text === expectedTokens[index].text)
  }

  paint(fragment, contents, { overlayKey = 'navic-media-overlay-active', draw, options, visibleRange, startByte = null, flow = null } = {}) {
    const range = this.resolveRange(fragment, { applyProgress: true, visibleRange, startByte })
    if (!range) return false
    const ready = this.readyById.get(fragment.rawProvenanceId)
    const content = (contents || []).find(candidate =>
      candidate?.doc === ready?.doc && Number(candidate.index) === ready.mapping.compactIndex
    )
    if (!content?.overlayer || typeof content.overlayer.add !== 'function') return false
    const headKey = overlayKey + ReaderWordSyncFlowHeadKeySuffix
    try {
      content.overlayer.remove?.(headKey)
      // The whole current fragment: the flow animation reveals it over the word's audio span. With
      // progress applied it was cut to its first token, so the unaligned sentence tail painted after
      // the word (see ReaderWordSyncBoundary.paintByteEnd) only appeared with the next word.
      const head = flow ? this.resolveRange(fragment, { visibleRange }) : null
      if (!head) {
        content.overlayer.add(overlayKey, range, draw, options)
        return true
      }
      // Already-read text (page anchor up to the current word) stays static; the word sweeps in.
      const played = range.cloneRange()
      played.setEnd(head.startContainer, head.startOffset)
      if (played.collapsed) content.overlayer.remove?.(overlayKey)
      else content.overlayer.add(overlayKey, played, draw, options)
      content.overlayer.add(headKey, head, readerWordSyncFlowDraw(draw, flow), options)
      return true
    } catch (_) {
      return false
    }
  }

  rangeIsVisible(fragment, visibleRange) {
    return readerRangeOverlapsVisible(this.resolveRange(fragment), visibleRange)
  }

  rawFieldsForRange(range) {
    const ready = this.readyForRange(range)
    if (!ready || range.collapsed) return null
    const rawByteStart = pointByte(
      ready.projection.startByteByNode,
      range.startContainer,
      range.startOffset
    ) ?? nearestAtomByte(ready.projection, ready.doc, range.startContainer, range.startOffset, 'start')
    const rawByteEnd = pointByte(
      ready.projection.endByteByNode,
      range.endContainer,
      range.endOffset
    ) ?? nearestAtomByte(ready.projection, ready.doc, range.endContainer, range.endOffset, 'end')
    if (!nonNegativeInteger(rawByteStart) || !nonNegativeInteger(rawByteEnd) ||
      rawByteEnd <= rawByteStart) return null
    return {
      rawProvenanceId: ready.descriptor.id,
      rawSpineIndex: ready.descriptor.spineIndex,
      rawByteStart,
      rawByteEnd,
    }
  }

  rawFieldsForPoint(range) {
    const ready = this.readyForRange(range)
    if (!ready || !range.collapsed) return null
    const startByte = pointByte(
      ready.projection.startByteByNode,
      range.startContainer,
      range.startOffset
    )
    const endByte = pointByte(
      ready.projection.endByteByNode,
      range.startContainer,
      range.startOffset
    )
    const rawByteOffset = startByte ?? endByte
    if (!nonNegativeInteger(rawByteOffset)) return null
    return { rawProvenanceId: ready.descriptor.id, rawByteOffset }
  }

  readyForRange(range) {
    const doc = range?.startContainer?.ownerDocument
    if (!doc || range?.endContainer?.ownerDocument !== doc) return null
    for (const [id, candidate] of this.readyById.entries()) {
      const ready = this.currentReady(id)
      if (ready === candidate && ready.doc === doc) return ready
    }
    return null
  }

  currentReady(id) {
    const ready = this.readyById.get(id)
    if (!ready?.valid) return null
    const pendingMutations = ready.observer?.takeRecords?.() || []
    if (pendingMutations.some(mutationCanChangeDocumentTokens)) {
      this.invalidateDocument(id, ready)
      return null
    }
    return ready
  }

  invalidateDocument(id, ready) {
    if (!ready?.valid || this.readyById.get(id) !== ready) return
    ready.valid = false
    ready.observer?.disconnect()
    this.readyById.delete(id)
    this.bumpAttempt(id)
    this.postRejected(id, 'document-changed')
  }

  clearReady(id) {
    const ready = this.readyById.get(id)
    if (!ready) return
    ready.valid = false
    ready.observer?.disconnect()
    this.readyById.delete(id)
  }

  bumpAttempt(id) {
    const attempt = (this.attemptById.get(id) || 0) + 1
    this.attemptById.set(id, attempt)
    return attempt
  }

  isCurrentAttempt(descriptor, attempt) {
    return this.attemptById.get(descriptor.id) === attempt &&
      this.descriptors.get(descriptor.id) === descriptor
  }

  postRejectedIfCurrent(descriptor, attempt, reason) {
    if (this.isCurrentAttempt(descriptor, attempt)) this.postRejected(descriptor.id, reason)
  }

  postPending(provenanceId, reason) {
    this.postStatus({
      type: 'rawTextProvenanceStatus', provenanceId, status: 'pending',
      ...(reason ? { reason } : {}),
    })
  }

  postReady(provenanceId) {
    this.postStatus({ type: 'rawTextProvenanceStatus', provenanceId, status: 'ready' })
  }

  postRejected(provenanceId, reason) {
    this.clearReady(provenanceId)
    this.postStatus({
      type: 'rawTextProvenanceStatus', provenanceId, status: 'rejected', reason,
    })
  }
}
