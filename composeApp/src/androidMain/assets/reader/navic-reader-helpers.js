import {
  KomikkuNavigationRegionLeft,
  KomikkuNavigationRegionNext,
  KomikkuNavigationRegionPrevious,
  KomikkuNavigationRegionRight,
  ReaderDirectionRtl,
  ReaderFlowPagedVertical,
  ReaderFontSourceCustom,
  ReaderFontSourceNavic,
  ReaderMovingPageBorderOverlayLayerSelector,
  ReaderMovingPagePaperTextureLayerSelector,
  ReaderMovingPageStainOverlayLayerSelector,
  ReaderMovingPageSpreadGutterOverlayLayerSelector,
  ReaderPageBorderOverlayAssets,
  ReaderPageBorderOverlayVariantCount,
  ReaderPageEdgeRimOverlayAssets,
  ReaderPageEdgeOverlayAssets,
  ReaderPageEdgeOverlayVariantCount,
  ReaderPageEdgeWearOverlayAssets,
  ReaderPageNumberLayerSelector,
  ReaderPageStainOverlayAssets,
  ReaderPageStainOverlayVariantCount,
  ReaderPaperPlanOverLayerSelector,
  ReaderPaperPlanUnderLayerSelector,
  ReaderPaperTextureAssets,
  ReaderPaperTextureVariantCount,
  ReaderShellCoverLayerSelector,
  ReaderShellCoverTransitionMs,
  ReaderSpreadGutterHighlightOverlayAssets,
  ReaderSpreadGutterOverlayAssets,
  ReaderSpreadGutterOverlayVariantCount,
  ReaderSurfacePageBorderOverlayLayerSelector,
  ReaderSurfacePageStainOverlayLayerSelector,
  ReaderSurfacePaperTextureLayerSelector,
  ReaderSurfaceSpreadGutterOverlayLayerSelector,
  ReaderTapZoneOverlayLayerSelector,
  readerCssQuotedString,
  readerCustomFontFamily,
  readerCustomFontUrl,
  readerEffectiveFontFamily,
  readerFlowMode,
  readerFontFormat,
  readerFontSource,
  readerPaperStockKey,
  readerPaperPalette,
} from './navic-reader-settings-core.js'
import {
  readerCoverBackdropEnabled,
  readerPaperLayoutProfile,
  readerPortraitBindingHintBoxShadow,
  readerSurfaceBackCoverBackground,
  readerSurfacePageDecorationGeometry,
} from './navic-reader-paper-surface.js'
import { readerBindingCaseCopy, readerBindingGutterBackground, readerBindingKit, updateReaderBindingLayer } from './navic-reader-binding.js'
import { readerBindingBlockPainter } from './navic-reader-binding-block.js'
import { readerSlotPages } from './navic-reader-paper-plan-slots.js'
import { readerPageSlotFrame, readerPageSlotFrameStyles, readerPageSlotOffset } from './navic-reader-paper-slot-frame.js'
import {
  ReaderPaperStockTextureAlpha,
  paintReaderPaperStockArtwork,
  preloadReaderPaperStockTextures,
  readerCssLength,
} from './navic-reader-paper-stock.js'
import { readerPaperPlan } from './navic-reader-paper-plan.js'
import { paintReaderPaperPlanArtwork } from './navic-reader-paper-plan-paint.js'
import {
  closestElement,
  komikkuNavigationRegions,
  readerMediaSelector,
} from './navic-reader-media.js'
import {
  stableHash,
} from './navic-reader-identity.js'
import {
  overlayClass,
  readerRoot,
} from './navic-reader-bridge-core.js'

export * from './navic-reader-bridge-core.js'
export * from './navic-reader-settings-core.js'
export * from './navic-reader-media.js'
export * from './navic-reader-identity.js'
export * from './navic-reader-pagination-model.js'
export * from './navic-reader-paper-surface.js'
export * from './navic-reader-typography.js'
export * from './navic-reader-paper-plan-slots.js'

export const readerAssetUrl = path => new URL(path, import.meta.url).href
export const ReaderShellCoverProgressThreshold = 0.0015

export const readerTokenText = value => {
  if (value == null) return ''
  if (Array.isArray(value)) return value.map(readerTokenText).join(' ')
  if (typeof value === 'object') return Object.values(value).map(readerTokenText).join(' ')
  return String(value)
}

export const readerMediaOverlayTextEntries = doc => {
  const root = doc?.body
  if (!root || !doc.createTreeWalker) return []
  const nodeFilter = doc.defaultView?.NodeFilter || NodeFilter
  const walker = doc.createTreeWalker(root, nodeFilter.SHOW_TEXT)
  const entries = []
  let offset = 0
  let node = walker.nextNode()
  while (node) {
    const text = node.nodeValue || ''
    const start = offset
    const end = start + text.length
    entries.push({ node, start, end, text })
    offset = end
    node = walker.nextNode()
  }
  return entries
}

export const readerMediaOverlayTextPoint = (entries, requestedOffset) => {
  if (!entries.length) return null
  const last = entries[entries.length - 1]
  const offset = Math.max(0, Math.min(last.end, requestedOffset))
  for (const entry of entries) {
    if (offset >= entry.start && offset <= entry.end) {
      return {
        node: entry.node,
        offset: Math.max(0, Math.min(entry.text.length, offset - entry.start)),
      }
    }
  }
  return {
    node: last.node,
    offset: last.text.length,
  }
}

const readerMediaOverlayWordCharPattern = /[\p{L}\p{N}]/u
const readerMediaOverlayMarkPattern = /\p{M}/gu
export const ReaderMediaOverlayTextSearchPaddingMinimum = 96

const readerMediaOverlayAppendComparable = (state, value, rawOffset, rawEndOffset = rawOffset + 1) => {
  if (!value) return
  if (value === ' ') {
    if (!state.text || state.text.endsWith(' ')) return
    state.text += ' '
    state.offsets.push(rawOffset)
    state.endOffsets.push(rawEndOffset)
    return
  }
  state.text += value
  state.offsets.push(rawOffset)
  state.endOffsets.push(rawEndOffset)
}

const readerMediaOverlayComparableTextWithOffsets = (text, absoluteStart = 0) => {
  const state = { text: '', offsets: [], endOffsets: [] }
  const rawText = String(text || '')
  let rawOffset = 0
  for (const char of rawText) {
    const absoluteRawStart = absoluteStart + rawOffset
    const absoluteRawEnd = absoluteRawStart + char.length
    const normalized = char
      .normalize('NFKD')
      .replace(readerMediaOverlayMarkPattern, '')
      .toLowerCase()
    let appendedWordChar = false
    for (const normalizedChar of normalized) {
      if (readerMediaOverlayWordCharPattern.test(normalizedChar)) {
        readerMediaOverlayAppendComparable(state, normalizedChar, absoluteRawStart, absoluteRawEnd)
        appendedWordChar = true
      }
    }
    if (!appendedWordChar) {
      readerMediaOverlayAppendComparable(state, ' ', absoluteRawStart, absoluteRawEnd)
    }
    rawOffset += char.length
  }
  while (state.text.startsWith(' ')) {
    state.text = state.text.slice(1)
    state.offsets.shift()
    state.endOffsets.shift()
  }
  while (state.text.endsWith(' ')) {
    state.text = state.text.slice(0, -1)
    state.offsets.pop()
    state.endOffsets.pop()
  }
  return state
}

export const readerMediaOverlayNormalizedTextMap = entries => {
  if (!Array.isArray(entries) || !entries.length) return { text: '', offsets: [], endOffsets: [] }
  return readerMediaOverlayComparableTextWithOffsets(entries.map(entry => entry.text || '').join(''))
}

export const readerMediaOverlayRawOffsetForNormalizedOffset = (normalizedMap, requestedOffset, edge = 'start') => {
  const map = normalizedMap || {}
  const textLength = map.text?.length || 0
  if (!textLength) return 0
  const offset = Number.isFinite(Number(requestedOffset)) ? Number(requestedOffset) : 0
  if (edge === 'end') {
    const endIndex = Math.max(0, Math.min(textLength, Math.ceil(offset)))
    if (endIndex <= 0) return map.offsets[0] ?? 0
    return map.endOffsets[endIndex - 1] ?? ((map.offsets[endIndex - 1] ?? 0) + 1)
  }
  const startIndex = Math.max(0, Math.min(textLength - 1, Math.floor(offset)))
  return map.offsets[startIndex] ?? 0
}

export const readerMediaOverlayClosestTextMatch = (normalizedText, normalizedSpokenText, preferredCenter) => {
  if (!normalizedText || !normalizedSpokenText) return null
  let searchFrom = 0
  let best = null
  while (searchFrom <= normalizedText.length) {
    const matchIndex = normalizedText.indexOf(normalizedSpokenText, searchFrom)
    if (matchIndex < 0) break
    const normalizedTextStart = matchIndex
    const normalizedTextEnd = matchIndex + normalizedSpokenText.length
    if (normalizedTextEnd > normalizedTextStart) {
      const centerDistance = Math.abs(((normalizedTextStart + normalizedTextEnd) / 2) - preferredCenter)
      if (!best || centerDistance < best.centerDistance) best = { normalizedTextStart, normalizedTextEnd, centerDistance }
    }
    searchFrom = matchIndex + 1
  }
  return best
}

export const readerMediaOverlayEbookTextCandidates = ebookText => {
  const comparableEbook = readerMediaOverlayComparableTextWithOffsets(String(ebookText || '').trim())
  const text = comparableEbook.text || ''
  if (!text) return []
  const candidates = [{ text, locator: 'ebook-text', priority: 0 }]
  const minimumSuffixLength = Math.max(16, Math.min(48, Math.floor(text.length * 0.35)))
  for (let index = 0; index < text.length; index += 1) {
    if (text[index] !== ' ') continue
    const suffix = text.slice(index + 1).trim()
    if (suffix.length < minimumSuffixLength || suffix.length >= text.length) continue
    candidates.push({
      text: suffix,
      locator: 'ebook-text-suffix',
      priority: 1,
    })
  }
  return candidates
}

export const readerMediaOverlayResolvedTextRange = (normalizedMap, _textStart, _textEnd, ebookText) => {
  const map = Array.isArray(normalizedMap) ? readerMediaOverlayNormalizedTextMap(normalizedMap) : (normalizedMap || {})
  const mapLength = map.text?.length || 0
  const locatorText = String(ebookText || '').trim()
  const candidate = readerMediaOverlayEbookTextCandidates(locatorText)
    .find(current => current.priority === 0)
  if (!mapLength || !candidate?.text) return null
  const normalizedTextStart = map.text.indexOf(candidate.text)
  if (normalizedTextStart < 0 || map.text.indexOf(candidate.text, normalizedTextStart + 1) >= 0) {
    return null
  }
  const normalizedTextEnd = normalizedTextStart + candidate.text.length
  const resolvedStart = readerMediaOverlayRawOffsetForNormalizedOffset(map, normalizedTextStart, 'start')
  const resolvedEnd = readerMediaOverlayRawOffsetForNormalizedOffset(map, normalizedTextEnd, 'end')
  if (!Number.isFinite(resolvedStart) || !Number.isFinite(resolvedEnd) || resolvedEnd <= resolvedStart) {
    return null
  }
  return {
    textStart: resolvedStart,
    textEnd: resolvedEnd,
    normalizedTextStart,
    normalizedTextEnd,
    matched: true,
    locator: candidate.locator,
  }
}

export const readerMediaOverlayClampRangeBeforeNextCue = (normalizedMap, range, nextRange) => {
  const map = Array.isArray(normalizedMap) ? readerMediaOverlayNormalizedTextMap(normalizedMap) : (normalizedMap || {})
  const mapLength = map.text?.length || 0
  const nextStart = Number(nextRange?.normalizedTextStart)
  const currentStart = Number(range?.normalizedTextStart)
  const currentEnd = Number(range?.normalizedTextEnd)
  if (
    !Number.isFinite(nextStart) ||
      !Number.isFinite(currentStart) ||
      !Number.isFinite(currentEnd)
  ) {
    return range
  }
  if (range?.locator === 'offset' && nextStart <= currentStart && nextStart > 0) {
    const currentLength = Math.max(1, currentEnd - currentStart)
    const anchoredEnd = Math.max(0, Math.min(mapLength, nextStart))
    const anchoredStart = Math.max(0, anchoredEnd - currentLength)
    const textStart = readerMediaOverlayRawOffsetForNormalizedOffset(map, anchoredStart, 'start')
    const textEnd = readerMediaOverlayRawOffsetForNormalizedOffset(map, nextStart, 'start')
    if (Number.isFinite(textStart) && Number.isFinite(textEnd) && textEnd > textStart) {
      return {
        ...range,
        textStart,
        textEnd,
        normalizedTextStart: anchoredStart,
        normalizedTextEnd: anchoredEnd,
        clampedByNextCue: true,
        locator: 'next-anchor-gap',
      }
    }
  }
  if (nextStart <= currentStart || nextStart >= currentEnd) return range
  const textEnd = readerMediaOverlayRawOffsetForNormalizedOffset(map, nextStart, 'start')
  return {
    ...range,
    textEnd: Math.max(range.textStart, textEnd),
    normalizedTextEnd: nextStart,
    clampedByNextCue: true,
  }
}

export const readerMediaOverlayTextOffsetForRange = (doc, range) => {
  const container = range?.startContainer
  const startOffset = Number(range?.startOffset)
  if (!doc || !container || !Number.isFinite(startOffset)) return null
  const entries = readerMediaOverlayTextEntries(doc)
  const entry = entries.find(candidate => candidate.node === container)
  if (!entry) return null
  return entry.start + Math.max(0, Math.min(entry.text.length, Math.floor(startOffset)))
}

export const readerSectionTokenText = section =>
  [
    section?.id,
    section?.href,
    section?.label,
    section?.title,
    section?.type,
    section?.properties,
  ].map(readerTokenText).filter(Boolean).join(' ')

export const readerSectionLooksLikeCover = (section, index = 0) => {
  const tokens = readerSectionTokenText(section).toLowerCase()
  if (!tokens) return false
  return /(^|[\s._/-])(cover|cubierta|portada)([\s._/-]|$)|cover-image|coverpage|cover.xhtml|frontcover|cubierta.xhtml|portada.xhtml/.test(tokens) ||
    (index === 0 && /(cover|cubierta|portada)/.test(tokens))
}

// imageSize: the first image's measured size, for documents whose image is not decoded (or not
// rendered at all) yet, where naturalWidth is still 0.
export const readerContentDocumentLooksLikeCover = (doc, section, index = 0, imageSize = null) => {
  if (!doc || index !== 0) return false
  if (readerSectionLooksLikeCover(section, index)) return true
  const text = doc.body?.textContent?.replace(/\s+/g, ' ').trim() || ''
  const images = Array.from(doc.images || [])
  if (text.length > 40 || images.length < 1 || images.length > 2) return false
  const tokenText = [
    doc.title,
    doc.documentElement?.getAttribute?.('epub:type'),
    doc.body?.getAttribute?.('epub:type'),
    ...images.map(image => [
      image.getAttribute('src'),
      image.getAttribute('alt'),
      image.getAttribute('title'),
      image.getAttribute('aria-label'),
    ].filter(Boolean).join(' ')),
  ].filter(Boolean).join(' ').toLowerCase()
  if (/cover|frontcover|cover-image|coverpage|cubierta|portada/.test(tokenText)) return true
  const image = images[0]
  const width = Number(image.getAttribute('width') || imageSize?.width || image.naturalWidth)
  const height = Number(image.getAttribute('height') || imageSize?.height || image.naturalHeight)
  const aspect = width > 0 ? height / width : 0
  return Number.isFinite(aspect) && aspect >= 1.15 && aspect <= 1.85
}

const readerElementText = element =>
  element?.textContent?.replace(/\s+/g, ' ').trim() || ''

const readerElementContainsMedia = element =>
  Boolean(element?.matches?.('img,svg,object,picture') || element?.querySelector?.('img,svg,object,picture'))

const readerFirstMeaningfulBodyElement = doc => {
  for (const element of Array.from(doc?.body?.children || [])) {
    if (element.tagName === 'BR') continue
    if (readerElementText(element) || readerElementContainsMedia(element)) return element
  }
  return null
}

const readerImageAspect = image => {
  const width = Number(image?.getAttribute?.('width') || image?.naturalWidth)
  const height = Number(image?.getAttribute?.('height') || image?.naturalHeight)
  return width > 0 ? { width, height, aspect: height / width } : null
}

const readerCoverTokenPattern = /(^|[\s._/-])(cover|cubierta|portada)([\s._/-]|$)|cover-image|coverpage|cover.xhtml|frontcover|cubierta.xhtml|portada.xhtml/

export const readerEmbeddedCoverImage = (doc, section = null, index = 0) => {
  if (!doc?.body || index !== 0 || doc.documentElement?.dataset?.navicEmbeddedCoverSuppressed === 'true') return null
  const first = readerFirstMeaningfulBodyElement(doc)
  if (!first || readerElementText(first).length > 40) return null
  const image = first.matches?.('img') ? first : first.querySelector?.('img')
  const coverTokenText = [
    readerSectionTokenText(section),
    doc.title,
    doc.documentElement?.getAttribute?.('epub:type'),
    doc.body?.getAttribute?.('epub:type'),
    image?.getAttribute?.('src'),
    image?.getAttribute?.('alt'),
    image?.getAttribute?.('title'),
    image?.getAttribute?.('aria-label'),
  ].filter(Boolean).join(' ').toLowerCase()
  if (!readerCoverTokenPattern.test(coverTokenText)) return null
  const metrics = readerImageAspect(image)
  if (!image || !metrics || !Number.isFinite(metrics.aspect)) return null
  const largeEnough = metrics.width >= 480 || metrics.height >= 640
  if (!largeEnough || metrics.aspect < 1.1 || metrics.aspect > 1.9) return null
  return image
}

export const suppressReaderEmbeddedCoverPage = (doc, section = null, index = 0) => {
  const image = readerEmbeddedCoverImage(doc, section, index)
  if (!image) return false
  const body = doc.body
  const parent = image.parentElement
  const hideTarget = parent && parent !== body && !readerElementText(parent) && parent.children.length <= 2
    ? parent
    : image
  const hidden = [hideTarget]
  let sibling = hideTarget.nextSibling
  for (let count = 0; sibling && count < 4; count += 1) {
    const current = sibling
    sibling = sibling.nextSibling
    const isWhitespace = current.nodeType === Node.TEXT_NODE && !String(current.textContent || '').trim()
    const isBreak = current.nodeType === Node.ELEMENT_NODE && current.tagName === 'BR'
    if (!isWhitespace && !isBreak) break
    hidden.push(current)
  }
  doc.documentElement.dataset.navicEmbeddedCoverSuppressed = 'true'
  body?.setAttribute?.('data-navic-embedded-cover-suppressed', 'true')
  for (const node of hidden) {
    if (node.nodeType !== Node.ELEMENT_NODE) {
      node.textContent = ''
      continue
    }
    node.setAttribute('data-navic-embedded-cover-hidden', 'true')
    setStylesImportant(node, {
      display: 'none',
      visibility: 'hidden',
      width: '0',
      height: '0',
      margin: '0',
      padding: '0',
    })
  }
  return true
}

export const readerSectionIsReadable = section =>
  Boolean(section) && section.linear !== 'no'

export const isInteractiveReaderTarget = target =>
  Boolean(closestElement(target, `a,button,input,textarea,select,summary,[role="button"],${readerMediaSelector}`))

export const readerTargetInsideShellCover = target =>
  Boolean(closestElement(target, ReaderShellCoverLayerSelector))

export const readerPaperTexturePageLocator = detail => {
  const pageIndex = Number(detail?.pageIndex)
  if (Number.isFinite(pageIndex)) {
    return `page:${Math.max(0, Math.floor(pageIndex))}`
  }
  const cfi = String(detail?.cfi || '').trim()
  if (cfi) return `cfi:${cfi}`
  const progress = Number(detail?.fraction ?? detail?.progress ?? detail?.totalProgress)
  if (Number.isFinite(progress)) return `progress:${Math.round(Math.min(1, Math.max(0, progress)) * 100000)}`
  const href = String(detail?.href || detail?.tocItem?.href || '').trim()
  return href ? `href:${href}` : 'section'
}

// #58: pages draw their paper from a small shared pool, so a cached page can be stored as text
// coverage over one of a few shared paper captures. The page locator still selects the pool slot.
export const ReaderPaperPoolSize = 8

export const readerPaperTextureVariantKey = (publicationUrl, section, index, detail = {}) =>
  `paper-pool:${stableHash([
    publicationUrl || 'publication',
    Number.isFinite(index) ? index : 'unknown',
    section?.href || section?.id || section?.label || '',
    readerPaperTexturePageLocator(detail),
  ].join('|')) % ReaderPaperPoolSize}`

export const readerSurfaceTextureVariantForPage = (key, assets, variantCount) => {
  const variant = stableHash(key) % variantCount
  const textureIndex = variant % assets.length
  const rotate180 = Math.floor(variant / assets.length) % 2 === 1
  const mirrored = Math.floor(variant / (assets.length * 2)) % 2 === 1
  return {
    textureIndex,
    asset: assets[textureIndex],
    rotate180,
    mirrored,
  }
}

export const readerPaperTextureVariantForPage = key =>
  readerSurfaceTextureVariantForPage(`${key}|paper-base`, ReaderPaperTextureAssets, ReaderPaperTextureVariantCount)

export const readerPageBorderOverlayVariantForPage = key =>
  readerSurfaceTextureVariantForPage(
    `${key}|page-edge`,
    ReaderPageBorderOverlayAssets,
    ReaderPageBorderOverlayVariantCount
  )

export const readerPageEdgeOverlayVariantForPage = key =>
  readerSurfaceTextureVariantForPage(
    `${key}|page-edge`,
    ReaderPageEdgeOverlayAssets,
    ReaderPageEdgeOverlayVariantCount
  )

export const readerPageStainOverlayVariantForPage = key =>
  readerSurfaceTextureVariantForPage(
    `${key}|page-stain`,
    ReaderPageStainOverlayAssets,
    ReaderPageStainOverlayVariantCount
  )

export const readerSpreadGutterOverlayVariantForPage = key =>
  readerSurfaceTextureVariantForPage(
    `${key}|spread-gutter`,
    ReaderSpreadGutterOverlayAssets,
    ReaderSpreadGutterOverlayVariantCount
  )

const readerPaperTextureSlotDetail = (detail = {}, pageIndex = null, pageCount = null, section = null) => {
  const next = { ...detail }
  if (section?.href || section?.id) {
    next.href = section.href || section.id
  }
  if (Number.isFinite(pageIndex)) {
    next.pageIndex = Math.max(0, Math.floor(pageIndex))
  } else {
    delete next.pageIndex
  }
  if (Number.isFinite(pageCount)) {
    next.pageCount = Math.max(1, Math.floor(pageCount))
  } else {
    delete next.pageCount
  }
  return next
}

export const readerAdjacentPaperTextureSlots = ({
  publicationUrl,
  sections = [],
  index = 0,
  detail = {},
  pagePosition = null,
  resolveVariant = readerPaperTextureVariantForPage,
} = {}) => {
  const currentIndex = Number.isFinite(Number(index)) ? Math.max(0, Math.floor(Number(index))) : 0
  const pageIndex = Number(pagePosition?.pageIndex)
  const pageCount = Number(pagePosition?.pageCount)
  const hasPagePosition = Number.isFinite(pageIndex) && Number.isFinite(pageCount) && pageCount > 0
  const sectionFor = sectionIndex => sections?.[sectionIndex]
  const slotFor = (slot, sectionIndex, slotPageIndex = null) => {
    const section = sectionFor(sectionIndex)
    const slotDetail = hasPagePosition || Number.isFinite(slotPageIndex)
      ? readerPaperTextureSlotDetail(
        detail,
        Number.isFinite(slotPageIndex) ? slotPageIndex : pageIndex,
        sectionIndex === currentIndex ? pageCount : null,
        section
      )
      : readerPaperTextureSlotDetail(detail, null, null, section)
    const key = readerPaperTextureVariantKey(publicationUrl, section, sectionIndex, slotDetail)
    return {
      slot,
      key,
      variant: resolveVariant(key),
    }
  }
  const slots = [slotFor('current', currentIndex, hasPagePosition ? pageIndex : null)]
  const previousPageIndex = hasPagePosition && pageIndex > 0 ? pageIndex - 1 : null
  const nextPageIndex = hasPagePosition && pageIndex + 1 < pageCount ? pageIndex + 1 : null
  if (previousPageIndex != null) {
    slots.unshift(slotFor('previous', currentIndex, previousPageIndex))
  } else if (currentIndex > 0) {
    slots.unshift(slotFor('previous', currentIndex - 1, null))
  }
  if (nextPageIndex != null) {
    slots.push(slotFor('next', currentIndex, nextPageIndex))
  } else if (currentIndex + 1 < sections.length) {
    slots.push(slotFor('next', currentIndex + 1, null))
  }
  return slots
}

const readerSpreadTextureSlotPageAttribute = 'data-navic-surface-texture-slot-page'
export const readerSpreadPageTextureSlots = (textureSlots, resolveVariant, spreadMode) => {
  if (spreadMode !== 'spread') return textureSlots || []
  return (textureSlots || []).map(slot => {
    if (!slot?.key) return slot
    return {
      ...slot,
      spreadPages: [
        { page: 'left', key: `${slot.key}|left`, variant: resolveVariant(`${slot.key}|left`) },
        { page: 'right', key: `${slot.key}|right`, variant: resolveVariant(`${slot.key}|right`) },
      ],
    }
  })
}

export const readerPaperTextureTransform = variant => {
  const transforms = []
  if (variant?.mirrored) transforms.push('scaleX(-1)')
  if (variant?.rotate180) transforms.push('rotate(180deg)')
  return transforms.length ? transforms.join(' ') : 'none'
}

/**
 * The canvas side of a spread page's fold ('left'/'right'), or null for a single page. The page's
 * fold is on screen side right (left page) or left (right page); readerPaperTextureTransform flips
 * the artwork horizontally when exactly one of `mirrored`/`rotate180` is set.
 */
export const readerPaperCanvasSpine = (page, variant) => {
  const screen = page === 'left' ? 'right' : page === 'right' ? 'left' : null
  if (!screen) return null
  const flipped = Boolean(variant?.mirrored) !== Boolean(variant?.rotate180)
  return flipped ? (screen === 'left' ? 'right' : 'left') : screen
}

export const readerSurfaceTextureSlotTransform = ({
  slot = 'current',
  scrollOffset = null,
  width = 0,
  height = 0,
  flowMode,
  readerDirection,
} = {}) => {
  const x = Number(scrollOffset?.x)
  const y = Number(scrollOffset?.y)
  const offsetX = Number.isFinite(x) ? Math.round(x) : 0
  const offsetY = Number.isFinite(y) ? Math.round(y) : 0
  const horizontal = flowMode !== ReaderFlowPagedVertical
  const nextSign = horizontal && readerDirection === ReaderDirectionRtl ? -1 : 1
  const slotSign = slot === 'next' ? nextSign : slot === 'previous' ? -nextSign : 0
  const slotX = horizontal ? Math.round(Number(width) || 0) * slotSign : 0
  const slotY = horizontal ? 0 : Math.round(Number(height) || 0) * slotSign
  return `translate3d(${offsetX + slotX}px, ${offsetY + slotY}px, 0)`
}

export const readerPaperTextureCssOffset = value => {
  const offset = Number(value)
  if (!Number.isFinite(offset) || offset === 0) return '+ 0px'
  return offset < 0 ? `- ${Math.abs(offset)}px` : `+ ${offset}px`
}

export const readerPaperTextureBackgroundPosition = scrollOffset => {
  const x = Number(scrollOffset?.x)
  const y = Number(scrollOffset?.y)
  const xPx = Number.isFinite(x) ? Math.round(x) : 0
  const yPx = Number.isFinite(y) ? Math.round(y) : 0
  return `calc(50% ${readerPaperTextureCssOffset(xPx)}) calc(50% ${readerPaperTextureCssOffset(yPx)})`
}

export {
  readerPageDragPreviewMotion,
  readerPaperTextureDragDirection,
  readerSurfacePaperTextureScrollOffset,
} from './navic-reader-motion.js'

export const readerSurfacePaperTextureOpacity = settings =>
  settings?.paperTextureEnabled === false ? '0' : '1'

// A Bindery plan (7d) that draws stains or edges replaces the bundled overlays of that kind.
const readerPlanDraws = (settings, kind) => {
  const effects = readerPaperPlan(settings)?.effects || []
  return kind === 'edges'
    ? effects.some(effect => effect?.wear || effect?.burn)
    : effects.some(effect => Array.isArray(effect?.episodes) && effect.episodes.length > 0)
}

export const readerSurfacePageBorderOverlayOpacity = settings =>
  settings?.pageEdgesEnabled === false || readerPlanDraws(settings, 'edges') ? '0' : '0.58'

export const readerSurfacePageStainOverlayOpacity = settings =>
  settings?.paperStainsEnabled === false || readerPlanDraws(settings, 'stains') ? '0' : '0.38'

export const readerSurfaceSpreadGutterOverlayOpacity = settings =>
  settings?.pageEdgesEnabled === false ? '0' : '0.5'

export const readerSurfacePageBorderOverlayFilter = () => 'contrast(1.3) saturate(1.06)'

export const readerSurfacePageStainOverlayFilter = () => 'contrast(1.16) saturate(1.03)'

const readerOverlaySiblingAsset = (variant, siblingAssets) => {
  const textureIndex = Number(variant?.textureIndex)
  if (Number.isFinite(textureIndex) && siblingAssets?.[textureIndex]) return siblingAssets[textureIndex]
  return variant?.asset || ''
}

export const readerPageEdgeWearOverlayAsset = variant =>
  readerOverlaySiblingAsset(variant, ReaderPageEdgeWearOverlayAssets)

export const readerPageEdgeRimOverlayAsset = variant =>
  readerOverlaySiblingAsset(variant, ReaderPageEdgeRimOverlayAssets)

export const readerSpreadGutterHighlightOverlayAsset = variant =>
  readerOverlaySiblingAsset(variant, ReaderSpreadGutterHighlightOverlayAssets)

export const readerSurfacePageBorderOverlayBackgroundImage = borderOverlayVariant => {
  if (!borderOverlayVariant?.asset) return 'none'
  const wearAsset = readerPageEdgeWearOverlayAsset(borderOverlayVariant)
  const rimAsset = readerPageEdgeRimOverlayAsset(borderOverlayVariant)
  return [
    `url("${readerAssetUrl(wearAsset)}")`,
    `url("${readerAssetUrl(rimAsset)}")`,
  ].join(', ')
}

export const readerPaperTextureBackgroundImage = textureVariant =>
  textureVariant?.asset ? `url("${readerAssetUrl(textureVariant.asset)}")` : 'none'

export const readerSurfacePageStainOverlayBackgroundImage = stainOverlayVariant =>
  stainOverlayVariant?.asset ? `url("${readerAssetUrl(stainOverlayVariant.asset)}")` : 'none'

export const readerSurfaceSpreadGutterOverlayBackgroundImage = gutterOverlayVariant => {
  if (!gutterOverlayVariant?.asset) return 'none'
  const shadowAsset = gutterOverlayVariant.asset
  const highlightAsset = readerSpreadGutterHighlightOverlayAsset(gutterOverlayVariant)
  return [
    `url("${readerAssetUrl(shadowAsset)}")`,
    `url("${readerAssetUrl(highlightAsset)}")`,
  ].join(', ')
}

export const readerPageNumberPageCount = (pagePosition, fallbackPageCount = null) => {
  const pageCount = pagePosition?.pageCount
  if (Number.isFinite(pageCount) && pageCount > 0) return Math.floor(pageCount)
  if (Number.isFinite(fallbackPageCount) && fallbackPageCount > 0) return Math.floor(fallbackPageCount)
  return null
}

export const readerPageNumberPositionWithPageCount = (pagePosition, fallbackPageCount = null) => {
  if (!pagePosition) return null
  const prefersFallbackPageCount = pagePosition.pageCountSource === 'section'
  const fallback = Number(fallbackPageCount)
  const pageCount = prefersFallbackPageCount && Number.isFinite(fallback) && fallback > 0
      ? Math.floor(fallback)
      : readerPageNumberPageCount(pagePosition)
  if (!Number.isFinite(pageCount) || pageCount <= 0) return pagePosition
  return {
    ...pagePosition,
    pageIndex: Number.isFinite(Number(pagePosition.pageIndex))
      ? Math.min(pageCount - 1, Math.max(0, Math.floor(Number(pagePosition.pageIndex))))
      : pagePosition.pageIndex,
    pageCount,
  }
}

export const readerPageNumberLabel = pagePosition => {
  const pageIndex = pagePosition?.pageIndex
  if (!Number.isFinite(pageIndex) || pageIndex < 0) return ''
  const currentPage = pageIndex + 1
  const pageCount = readerPageNumberPageCount(pagePosition)
  if (!Number.isFinite(pageCount) || pageCount <= 0) return ''
  return `${currentPage} / ${pageCount}`
}

// Renders a page-number presentation into a layer. Shared by the live reader and the passive
// raster document, so page rasters carry the same labels as the live page (#31).
export const applyReaderPageNumberLayer = (layer, presentation) => {
  const {
    spreadSlots,
    labels,
    pageCount,
    fontFamily,
    fontWeight,
    letterSpacing,
    wordSpacing,
    blendMode,
    color,
    fontSize,
    bottom,
    edgeInset = null,
  } = presentation
  // At the outer edge each label is pinned to its side instead of centred.
  const edge = Number.isFinite(edgeInset)
  const side = slot => (edge && slot !== 'center' ? `${edgeInset}px` : null)
  if (spreadSlots) {
    layer.replaceChildren()
    for (const label of labels) {
      const slot = document.createElement('span')
      slot.setAttribute('data-navic-page-number-slot', label.slot)
      slot.setAttribute('aria-hidden', 'true')
      slot.textContent = label.text
      setStylesImportant(slot, {
        position: 'absolute',
        left: edge ? (label.slot === 'left' ? side('left') : 'auto') : label.slot === 'left' ? '25%' : '75%',
        right: edge && label.slot === 'right' ? side('right') : 'auto',
        bottom: '0',
        transform: edge ? 'none' : 'translateX(-50%)',
        background: 'transparent',
        border: '0',
        padding: '0',
        margin: '0',
        'white-space': 'nowrap',
      })
      layer.append(slot)
    }
  } else {
    layer.textContent = labels[0]?.text || ''
  }
  layer.dataset.navicPageNumberTotal = String(pageCount || '')
  setStylesImportant(layer, {
    position: 'fixed',
    left: spreadSlots ? '0' : edge ? (labels[0]?.slot === 'left' ? side('left') : 'auto') : '50%',
    right: spreadSlots ? '0' : edge && labels[0]?.slot === 'right' ? side('right') : 'auto',
    bottom,
    transform: spreadSlots || edge ? 'none' : 'translateX(-50%)',
    'z-index': '2147483644',
    'pointer-events': 'none',
    'user-select': 'none',
    color,
    opacity: '1',
    'mix-blend-mode': blendMode,
    'font-family': fontFamily,
    'font-size': fontSize,
    'font-style': 'normal',
    'font-weight': String(fontWeight),
    'font-variant-numeric': 'normal',
    'line-height': '1',
    'letter-spacing': `${letterSpacing}px`,
    'word-spacing': `${wordSpacing}px`,
    height: spreadSlots ? '1rem' : 'auto',
    background: 'transparent',
    border: '0',
    padding: '0',
    margin: '0',
  })
}

// Every stock is a light paper: page numbers print into it like the text (owner: the text's colour).
export const readerPageNumberBlendMode = () => 'multiply'

export const ensureReaderSurfaceTextureLayer = () => {
  let layer = readerRoot.querySelector?.(ReaderSurfacePaperTextureLayerSelector)
  if (!layer) {
    layer = document.createElement('div')
    layer.dataset.navicSurfacePaperTextureLayer = 'true'
    layer.setAttribute('aria-hidden', 'true')
    readerRoot.append(layer)
  }
  return layer
}

export const ensureReaderSurfaceTextureSlot = (layer, slotName, attributeName) => {
  const selector = `[${attributeName}="${slotName}"]`
  let slot = layer?.querySelector?.(selector)
  if (!slot) {
    slot = document.createElement('div')
    slot.setAttribute(attributeName, slotName)
    slot.setAttribute('aria-hidden', 'true')
    layer.append(slot)
  }
  return slot
}

export const ensureReaderSurfaceTextureSlotArtwork = (slot, page = 'full') => {
  const selector = `[data-navic-surface-texture-slot-artwork="true"][${readerSpreadTextureSlotPageAttribute}="${page}"]`
  let artwork = slot?.querySelector?.(selector)
  if (!artwork) {
    artwork = document.createElement('div')
    artwork.dataset.navicSurfaceTextureSlotArtwork = 'true'
    artwork.setAttribute(readerSpreadTextureSlotPageAttribute, page)
    artwork.setAttribute('aria-hidden', 'true')
    slot.append(artwork)
  }
  return artwork
}

export const pruneReaderSurfaceTextureSlotArtwork = (slotLayer, pages) => {
  const active = new Set(pages)
  for (const artwork of Array.from(slotLayer?.querySelectorAll?.('[data-navic-surface-texture-slot-artwork="true"]') || [])) {
    if (!active.has(artwork.getAttribute(readerSpreadTextureSlotPageAttribute) || 'full')) artwork.remove()
  }
}

export const pruneReaderSurfaceTextureSlots = (layer, textureSlots, attributeName) => {
  const active = new Set((textureSlots || []).map(slot => slot?.slot).filter(Boolean))
  for (const slot of Array.from(layer?.querySelectorAll?.(`[${attributeName}]`) || [])) {
    if (!active.has(slot.getAttribute(attributeName))) slot.remove()
  }
}

export const ensureReaderSurfaceBorderOverlayLayer = () => {
  let layer = readerRoot.querySelector?.(ReaderSurfacePageBorderOverlayLayerSelector)
  if (!layer) {
    layer = document.createElement('div')
    layer.dataset.navicSurfacePageBorderOverlayLayer = 'true'
    layer.setAttribute('aria-hidden', 'true')
    readerRoot.append(layer)
  }
  return layer
}

export const ensureReaderSurfaceStainOverlayLayer = () => {
  let layer = readerRoot.querySelector?.(ReaderSurfacePageStainOverlayLayerSelector)
  if (!layer) {
    layer = document.createElement('div')
    layer.dataset.navicSurfacePageStainOverlayLayer = 'true'
    layer.setAttribute('aria-hidden', 'true')
    readerRoot.append(layer)
  }
  return layer
}

export const ensureReaderMovingPageTextureLayer = () => {
  let layer = readerRoot.querySelector?.(ReaderMovingPagePaperTextureLayerSelector)
  if (!layer) {
    layer = document.createElement('div')
    layer.dataset.navicMovingPagePaperTextureLayer = 'true'
    layer.setAttribute('aria-hidden', 'true')
    readerRoot.append(layer)
  }
  return layer
}

export const ensureReaderMovingPageBorderOverlayLayer = () => {
  let layer = readerRoot.querySelector?.(ReaderMovingPageBorderOverlayLayerSelector)
  if (!layer) {
    layer = document.createElement('div')
    layer.dataset.navicMovingPageBorderOverlayLayer = 'true'
    layer.setAttribute('aria-hidden', 'true')
    readerRoot.append(layer)
  }
  return layer
}

export const ensureReaderMovingPageStainOverlayLayer = () => {
  let layer = readerRoot.querySelector?.(ReaderMovingPageStainOverlayLayerSelector)
  if (!layer) {
    layer = document.createElement('div')
    layer.dataset.navicMovingPageStainOverlayLayer = 'true'
    layer.setAttribute('aria-hidden', 'true')
    readerRoot.append(layer)
  }
  return layer
}

export const ensureReaderMovingPageSpreadGutterOverlayLayer = () => {
  let layer = readerRoot.querySelector?.(ReaderMovingPageSpreadGutterOverlayLayerSelector)
  if (!layer) {
    layer = document.createElement('div')
    layer.dataset.navicMovingPageSpreadGutterOverlayLayer = 'true'
    layer.setAttribute('aria-hidden', 'true')
    readerRoot.append(layer)
  }
  return layer
}

export const ensureReaderSurfaceSpreadGutterOverlayLayer = () => {
  let layer = readerRoot.querySelector?.(ReaderSurfaceSpreadGutterOverlayLayerSelector)
  if (!layer) {
    layer = document.createElement('div')
    layer.dataset.navicSurfaceSpreadGutterOverlayLayer = 'true'
    layer.setAttribute('aria-hidden', 'true')
    readerRoot.append(layer)
  }
  return layer
}

export const ensureReaderPageNumberLayer = () => {
  let layer = readerRoot.querySelector?.(ReaderPageNumberLayerSelector)
  if (!layer) {
    layer = document.createElement('div')
    layer.dataset.navicPageNumberLayer = 'true'
    layer.setAttribute('aria-hidden', 'true')
    readerRoot.append(layer)
  }
  return layer
}

export const ensureReaderShellCoverLayer = () => {
  let layer = readerRoot.querySelector?.(ReaderShellCoverLayerSelector)
  if (!layer) {
    layer = document.createElement('div')
    layer.dataset.navicShellCoverLayer = 'true'
    layer.setAttribute('aria-label', 'Book cover')
    readerRoot.append(layer)
  }
  return layer
}

export const ensureReaderShellCoverBackdrop = layer => {
  let backdrop = layer?.querySelector?.('[data-navic-shell-cover-backdrop="true"]')
  if (!backdrop) {
    backdrop = document.createElement('div')
    backdrop.dataset.navicShellCoverBackdrop = 'true'
    backdrop.setAttribute('aria-hidden', 'true')
    layer?.append?.(backdrop)
  }
  return backdrop
}

export const ensureReaderShellCoverImage = layer => {
  let image = layer?.querySelector?.('[data-navic-shell-cover-image="true"]')
  if (!image) {
    image = document.createElement('img')
    image.dataset.navicShellCoverImage = 'true'
    image.decoding = 'async'
    image.loading = 'eager'
    layer?.append?.(image)
  }
  return image
}

export const updateReaderShellCoverLayer = (layer, coverUrl, settings, title = '') => {
  if (!layer || !coverUrl) return
  const { width, height } = readerViewportSize()
  const widthPx = `${width}px`
  const heightPx = `${height}px`
  const backdrop = ensureReaderShellCoverBackdrop(layer)
  const image = ensureReaderShellCoverImage(layer)
  if (image.getAttribute('src') !== coverUrl) image.setAttribute('src', coverUrl)
  image.setAttribute('alt', title || 'Book cover')
  setStylesImportant(layer, {
    position: 'fixed',
    inset: '0px',
    width: widthPx,
    'min-width': widthPx,
    height: heightPx,
    'min-height': heightPx,
    'z-index': '2147483643',
    display: 'grid',
    'align-items': 'center',
    'justify-content': 'center',
    overflow: 'hidden',
    background: 'linear-gradient(180deg, #16130f 0%, #100e0a 58%, #080705 100%)',
    'background-color': '#100e0a',
    color: '#ffffff',
    padding: '0px',
    'box-sizing': 'border-box',
    opacity: '1',
    transform: 'translateX(0) scale(1)',
    'transform-origin': 'center',
    transition: `opacity ${ReaderShellCoverTransitionMs}ms ease, transform ${ReaderShellCoverTransitionMs}ms ease`,
    'pointer-events': 'auto',
    'touch-action': 'manipulation',
  })
  if (readerCoverBackdropEnabled(settings)) {
    setStylesImportant(backdrop, {
      display: 'block',
      position: 'absolute',
      inset: '0px',
      width: '100%',
      height: '100%',
      'background-image': `linear-gradient(rgba(0,0,0,.34), rgba(0,0,0,.46)), url("${coverUrl}")`,
      'background-size': 'cover, cover',
      'background-position': 'center center, center center',
      'background-repeat': 'no-repeat, no-repeat',
      filter: 'blur(30px) saturate(1.08)',
      transform: 'scale(1.1)',
      opacity: '0.86',
      'z-index': '0',
      'pointer-events': 'none',
    })
  } else {
    setStylesImportant(backdrop, {
      display: 'none',
      'background-image': 'none',
    })
  }
  setStylesImportant(image, {
    display: 'block',
    'grid-area': '1 / 1',
    width: '100%',
    height: '100%',
    'max-width': '100%',
    'max-height': '100%',
    'object-fit': 'contain',
    'object-position': 'center center',
    background: 'transparent',
    'background-color': 'transparent',
    margin: '0',
    padding: '0',
    border: '0',
    'box-shadow': 'none',
    'z-index': '1',
  })
  // Expanded (CoverX) landscape covers fill the screen, centre-cropped (#25).
  const fillExpandedCover = () => {
    if (image.naturalWidth > image.naturalHeight) image.style.setProperty('object-fit', 'cover', 'important')
  }
  if (image.complete) fillExpandedCover()
  else image.onload = fillExpandedCover
}

export const updateReaderStaticPaperBackingLayer = (layer, textureSlots, settings, decorationGeometry = null) => {
  if (!layer || !Array.isArray(textureSlots) || !textureSlots.some(slot => slot?.variant?.asset)) return
  const { width, height } = readerViewportSize()
  const widthPx = `${width}px`
  const heightPx = `${height}px`
  const palette = readerPaperPalette(settings?.paperStock)
  const backCoverVisible = decorationGeometry?.backCoverVisible === true
  // A plan with a case kit draws the open case (navic-reader-binding.js) in place of the board strip.
  const binding = backCoverVisible && readerBindingKit(settings) != null && updateReaderBindingLayer(layer, {
    settings,
    width,
    height,
    spread: decorationGeometry?.boundedSpread === true,
    progress: decorationGeometry?.bookProgress ?? 0,
    bookPages: decorationGeometry?.bookPages ?? null,
    coverTint: decorationGeometry?.coverTint || null,
    paintBlock: readerBindingBlockPainter(settings, decorationGeometry?.bookPages),
  })
  if (!binding && layer.hasAttribute('data-navic-binding-kit')) updateReaderBindingLayer(layer, { settings: null })
  const backCoverBackground = binding ? 'none' : readerSurfaceBackCoverBackground(settings, decorationGeometry)
  setStylesImportant(layer, {
    position: 'fixed',
    inset: '0px',
    width: widthPx,
    'min-width': widthPx,
    height: heightPx,
    'min-height': heightPx,
    'z-index': backCoverVisible ? '2147483629' : '0',
    'pointer-events': 'none',
    background: backCoverVisible ? backCoverBackground : palette.background,
    'background-color': backCoverVisible ? 'transparent' : palette.background,
    'background-image': backCoverVisible ? backCoverBackground : 'none',
    'background-size': backCoverVisible ? '100% 100%' : 'auto',
    'background-position': backCoverVisible ? 'center center' : '0px 0px',
    'background-repeat': 'no-repeat',
    opacity: '1',
    'mix-blend-mode': 'normal',
    overflow: 'hidden',
    transform: 'none',
    'box-shadow': 'none',
  })
  if (backCoverVisible) layer.setAttribute('data-navic-surface-back-cover-plane', 'true')
  else layer.removeAttribute('data-navic-surface-back-cover-plane')
  layer.dataset.navicStaticPaperBackingAsset = ''
  layer.dataset.navicStaticPaperBackingOwner = 'margin'
}

export const updateReaderSurfaceTextureLayer = (layer, textureSlots, settings, scrollOffset = null, flowMode = '', readerDirection = '', decorationGeometry = null) => {
  if (!layer || !Array.isArray(textureSlots) || !textureSlots.some(slot => slot?.variant?.asset)) return
  preloadReaderPaperStockTextures(ReaderPaperTextureAssets.map(readerAssetUrl))
  const { width, height } = readerViewportSize()
  const widthPx = `${width}px`
  const heightPx = `${height}px`
  setStylesImportant(layer, {
    position: 'fixed',
    inset: '0px',
    width: widthPx,
    'min-width': widthPx,
    height: heightPx,
    'min-height': heightPx,
    'z-index': '2147483630',
    'pointer-events': 'none',
    'background-color': 'transparent',
    opacity: readerSurfacePaperTextureOpacity(settings),
    'mix-blend-mode': 'multiply',
    overflow: 'hidden',
    transform: 'none',
  })
  pruneReaderSurfaceTextureSlots(layer, textureSlots, 'data-navic-surface-paper-texture-slot')
  for (const slot of textureSlots) {
    if (!slot?.variant?.asset) continue
    const slotLayer = ensureReaderSurfaceTextureSlot(layer, slot.slot || 'current', 'data-navic-surface-paper-texture-slot')
    const pages = readerSlotPages(slot)
    pruneReaderSurfaceTextureSlotArtwork(slotLayer, pages.map(page => page.page))
    slotLayer.dataset.navicSurfacePaperTextureKey = slot.key || ''
    slotLayer.dataset.navicSurfacePaperTextureAsset = slot.variant.asset || ''
    const frame = readerPageSlotFrame(pages.map(page => page.page), decorationGeometry, width, height)
    setStylesImportant(slotLayer, {
      position: 'absolute',
      ...readerPageSlotFrameStyles(frame),
      transform: readerSurfaceTextureSlotTransform({ slot: slot.slot, scrollOffset, width, height, flowMode, readerDirection }),
      'transform-origin': 'center',
      'will-change': 'transform',
    })
    for (const page of pages) {
      if (!page?.variant?.asset) continue
      const artwork = ensureReaderSurfaceTextureSlotArtwork(slotLayer, page.page)
      const pageBounds = decorationGeometry?.pages?.[page.page] || null
      const pageWidth = pageBounds?.width || (page.page === 'full' ? widthPx : '50%')
      const pageLeft = pageBounds?.left || (page.page === 'right' ? '50%' : '0px')
      // A cased book's page sits inside its binding (navic-reader-paper-surface.js).
      const pageTop = pageBounds?.top || '0px'
      const pageHeight = pageBounds?.height || heightPx
      const layoutProfile = decorationGeometry?.layoutProfile || null
      setStylesImportant(artwork, {
        position: 'absolute',
        top: readerPageSlotOffset(pageTop, frame.top, height),
        bottom: 'auto',
        left: readerPageSlotOffset(pageLeft, frame.left, width),
        width: `${readerCssLength(pageWidth, width)}px`,
        height: `${readerCssLength(pageHeight, height)}px`,
        'background-image': 'none',
        'background-color': 'transparent',
        overflow: 'hidden',
        transform: readerPaperTextureTransform(page.variant),
        'transform-origin': 'center',
        'box-shadow': readerPortraitBindingHintBoxShadow(settings, layoutProfile),
      })
      // The page's own stock paper (Task 7b): the bundled donor texture slides per page under the
      // stock's grain, foxing and edge toning; polymer is procedural. A Bindery plan's own paper
      // replaces the donor (7d).
      paintReaderPaperStockArtwork(artwork, {
        stock: settings?.paperStock,
        key: page.key || slot.key || '',
        width: pageWidth,
        height: readerCssLength(pageHeight, height),
        viewportWidth: width,
        viewportHeight: height,
        textureUrl: page.planPaperUrl || readerAssetUrl(page.variant.asset),
        textureAlpha: page.planPaperUrl ? ReaderPaperStockTextureAlpha.plan : ReaderPaperStockTextureAlpha.bundled,
        // A spread page's inner edge sits in the fold (polymer keeps no sheen there), named in the
        // canvas's own space: the artwork box above flips it horizontally on mirrored xor rotate180.
        spine: readerPaperCanvasSpine(page.page, page.variant),
      })
    }
  }
}

export const ensureReaderPaperPlanLayer = (selector, dataName) => {
  let layer = readerRoot.querySelector?.(selector)
  if (!layer) {
    layer = document.createElement('div')
    layer.dataset[dataName] = 'true'
    layer.setAttribute('aria-hidden', 'true')
    readerRoot.append(layer)
  }
  return layer
}

export const ensureReaderPaperPlanUnderLayer = () =>
  ensureReaderPaperPlanLayer(ReaderPaperPlanUnderLayerSelector, 'navicPaperPlanUnderLayer')

export const ensureReaderPaperPlanOverLayer = () =>
  ensureReaderPaperPlanLayer(ReaderPaperPlanOverLayerSelector, 'navicPaperPlanOverLayer')

export const removeReaderPaperPlanLayers = (root = readerRoot) => {
  root?.querySelector?.(ReaderPaperPlanUnderLayerSelector)?.remove?.()
  root?.querySelector?.(ReaderPaperPlanOverLayerSelector)?.remove?.()
}

/**
 * One of the plan's two layers over the page (7d): `under` multiplies the liquids, marks and scorch
 * into the page (so they sit under the text), `over` lays the wear, rim and cut-away sheet on top of
 * it. Slots move with the paper like the texture layer.
 */
export const updateReaderPaperPlanLayer = (layer, kind, textureSlots, settings, scrollOffset = null, flowMode = '', readerDirection = '', decorationGeometry = null, pageOptions = null) => {
  if (!layer) return
  const { width, height } = readerViewportSize()
  const widthPx = `${width}px`
  const heightPx = `${height}px`
  const plan = readerPaperPlan(settings)
  setStylesImportant(layer, {
    position: 'fixed',
    inset: '0px',
    width: widthPx,
    'min-width': widthPx,
    height: heightPx,
    'min-height': heightPx,
    'z-index': kind === 'under' ? '2147483630' : '2147483633',
    'pointer-events': 'none',
    'background-color': 'transparent',
    'mix-blend-mode': kind === 'under' ? 'multiply' : 'normal',
    overflow: 'hidden',
    transform: 'none',
  })
  const attribute = `data-navic-paper-plan-${kind}-slot`
  const slots = (textureSlots || []).filter(slot => readerSlotPages(slot || {}).some(page => page?.planPage))
  pruneReaderSurfaceTextureSlots(layer, slots, attribute)
  for (const slot of slots) {
    const slotLayer = ensureReaderSurfaceTextureSlot(layer, slot.slot || 'current', attribute)
    const pages = readerSlotPages(slot).filter(page => page?.planPage)
    pruneReaderSurfaceTextureSlotArtwork(slotLayer, pages.map(page => page.page))
    const frame = readerPageSlotFrame(pages.map(page => page.page), decorationGeometry, width, height)
    setStylesImportant(slotLayer, {
      position: 'absolute',
      ...readerPageSlotFrameStyles(frame),
      transform: readerSurfaceTextureSlotTransform({ slot: slot.slot, scrollOffset, width, height, flowMode, readerDirection }),
      'transform-origin': 'center',
      'will-change': 'transform',
    })
    for (const page of pages) {
      const artwork = ensureReaderSurfaceTextureSlotArtwork(slotLayer, page.page)
      const pageBounds = decorationGeometry?.pages?.[page.page] || null
      const pageWidth = pageBounds?.width || (page.page === 'full' ? widthPx : '50%')
      const pageLeft = pageBounds?.left || (page.page === 'right' ? '50%' : '0px')
      // A cased book's page sits inside its binding (navic-reader-paper-surface.js).
      const pageTop = pageBounds?.top || '0px'
      const pageHeight = pageBounds?.height || heightPx
      setStylesImportant(artwork, {
        position: 'absolute',
        top: readerPageSlotOffset(pageTop, frame.top, height),
        bottom: 'auto',
        left: readerPageSlotOffset(pageLeft, frame.left, width),
        width: `${readerCssLength(pageWidth, width)}px`,
        height: `${readerCssLength(pageHeight, height)}px`,
        'background-color': 'transparent',
        overflow: 'hidden',
      })
      // A cased book's page lies on its case: its cuts show the case (navic-reader-binding.js).
      const caseCopy = kind === 'over' && decorationGeometry?.backCoverVisible === true && readerBindingKit(settings) != null
        ? () => readerBindingCaseCopy(readerRoot, readerCssLength(pageLeft, width), readerCssLength(pageTop, height))
        : null
      paintReaderPaperPlanArtwork(artwork, kind, page.planPage, {
        caseCopy,
        stock: settings?.paperStock,
        rtl: readerDirection === ReaderDirectionRtl,
        planId: plan?.planId || '',
        width: readerCssLength(pageWidth, width),
        height: readerCssLength(pageHeight, height),
        ...(kind === 'over' && pageOptions ? pageOptions(page, readerCssLength(pageLeft, width), readerCssLength(pageWidth, width), readerCssLength(pageHeight, height), readerCssLength(pageTop, height)) : {}),
      })
    }
  }
}

export const updateReaderMovingPageTextureLayer = (layer, textureSlots, settings, scrollOffset = null, flowMode = '', readerDirection = '', decorationGeometry = null) =>
  updateReaderSurfaceTextureLayer(layer, textureSlots, settings, scrollOffset, flowMode, readerDirection, decorationGeometry)

export const updateReaderSurfaceBorderOverlayLayer = (layer, borderOverlaySlots, settings, scrollOffset = null, flowMode = '', readerDirection = '', decorationGeometry = null) => {
  if (!layer || !Array.isArray(borderOverlaySlots) || !borderOverlaySlots.some(slot => slot?.variant?.asset)) return
  const { width, height } = readerViewportSize()
  const widthPx = `${width}px`
  const heightPx = `${height}px`
  setStylesImportant(layer, {
    position: 'fixed',
    inset: '0px',
    width: widthPx,
    'min-width': widthPx,
    height: heightPx,
    'min-height': heightPx,
    'z-index': '2147483631',
    'pointer-events': 'none',
    'background-color': 'transparent',
    opacity: readerSurfacePageBorderOverlayOpacity(settings),
    filter: readerSurfacePageBorderOverlayFilter(settings),
    'mix-blend-mode': 'multiply',
    overflow: 'hidden',
    transform: 'none',
  })
  pruneReaderSurfaceTextureSlots(layer, borderOverlaySlots, 'data-navic-surface-page-border-overlay-slot')
  for (const slot of borderOverlaySlots) {
    if (!slot?.variant?.asset) continue
    const slotLayer = ensureReaderSurfaceTextureSlot(layer, slot.slot || 'current', 'data-navic-surface-page-border-overlay-slot')
    const pages = slot.spreadPages?.length ? slot.spreadPages : [{ page: 'full', key: slot.key, variant: slot.variant }]
    pruneReaderSurfaceTextureSlotArtwork(slotLayer, pages.map(page => page.page))
    slotLayer.dataset.navicSurfacePageBorderOverlayKey = slot.key || ''
    slotLayer.dataset.navicSurfacePageBorderOverlayAsset = slot.variant.asset || ''
    const frame = readerPageSlotFrame(pages.map(page => page.page), decorationGeometry, width, height)
    setStylesImportant(slotLayer, {
      position: 'absolute',
      ...readerPageSlotFrameStyles(frame),
      transform: readerSurfaceTextureSlotTransform({ slot: slot.slot, scrollOffset, width, height, flowMode, readerDirection }),
      'transform-origin': 'center',
      'will-change': 'transform',
    })
    for (const page of pages) {
      if (!page?.variant?.asset) continue
      const artwork = ensureReaderSurfaceTextureSlotArtwork(slotLayer, page.page)
      const pageBounds = decorationGeometry?.pages?.[page.page] || null
      const pageWidth = pageBounds?.width || (page.page === 'full' ? widthPx : '50%')
      const pageLeft = pageBounds?.left || (page.page === 'right' ? '50%' : '0px')
      // A cased book's page sits inside its binding (navic-reader-paper-surface.js).
      const pageTop = pageBounds?.top || '0px'
      const pageHeight = pageBounds?.height || heightPx
      setStylesImportant(artwork, {
        position: 'absolute',
        top: readerPageSlotOffset(pageTop, frame.top, height),
        bottom: 'auto',
        left: readerPageSlotOffset(pageLeft, frame.left, width),
        width: `${readerCssLength(pageWidth, width)}px`,
        height: `${readerCssLength(pageHeight, height)}px`,
        'background-image': readerSurfacePageBorderOverlayBackgroundImage(page.variant),
        'background-size': '100% 100%, 100% 100%',
        'background-position': [
          readerPaperTextureBackgroundPosition(null),
          readerPaperTextureBackgroundPosition(null),
        ].join(', '),
        'background-repeat': 'no-repeat, no-repeat',
        'background-blend-mode': 'multiply, screen',
        'background-color': 'transparent',
        transform: readerPaperTextureTransform(page.variant),
        'transform-origin': 'center',
      })
    }
  }
}

export const updateReaderMovingPageBorderOverlayLayer = (layer, borderOverlaySlots, settings, scrollOffset = null, flowMode = '', readerDirection = '', decorationGeometry = null) =>
  updateReaderSurfaceBorderOverlayLayer(layer, borderOverlaySlots, settings, scrollOffset, flowMode, readerDirection, decorationGeometry)

export const updateReaderSurfaceStainOverlayLayer = (layer, stainOverlaySlots, settings, scrollOffset = null, flowMode = '', readerDirection = '', decorationGeometry = null) => {
  if (!layer || !Array.isArray(stainOverlaySlots) || !stainOverlaySlots.some(slot => slot?.variant?.asset)) return
  const { width, height } = readerViewportSize()
  const widthPx = `${width}px`
  const heightPx = `${height}px`
  setStylesImportant(layer, {
    position: 'fixed',
    inset: '0px',
    width: widthPx,
    'min-width': widthPx,
    height: heightPx,
    'min-height': heightPx,
    'z-index': '2147483630',
    'pointer-events': 'none',
    'background-color': 'transparent',
    opacity: readerSurfacePageStainOverlayOpacity(settings),
    filter: readerSurfacePageStainOverlayFilter(settings),
    'mix-blend-mode': 'multiply',
    overflow: 'hidden',
    transform: 'none',
  })
  pruneReaderSurfaceTextureSlots(layer, stainOverlaySlots, 'data-navic-surface-page-stain-overlay-slot')
  for (const slot of stainOverlaySlots) {
    if (!slot?.variant?.asset) continue
    const slotLayer = ensureReaderSurfaceTextureSlot(layer, slot.slot || 'current', 'data-navic-surface-page-stain-overlay-slot')
    const pages = slot.spreadPages?.length ? slot.spreadPages : [{ page: 'full', key: slot.key, variant: slot.variant }]
    pruneReaderSurfaceTextureSlotArtwork(slotLayer, pages.map(page => page.page))
    slotLayer.dataset.navicSurfacePageStainOverlayKey = slot.key || ''
    slotLayer.dataset.navicSurfacePageStainOverlayAsset = slot.variant.asset || ''
    const frame = readerPageSlotFrame(pages.map(page => page.page), decorationGeometry, width, height)
    setStylesImportant(slotLayer, {
      position: 'absolute',
      ...readerPageSlotFrameStyles(frame),
      transform: readerSurfaceTextureSlotTransform({ slot: slot.slot, scrollOffset, width, height, flowMode, readerDirection }),
      'transform-origin': 'center',
      'will-change': 'transform',
    })
    for (const page of pages) {
      if (!page?.variant?.asset) continue
      const artwork = ensureReaderSurfaceTextureSlotArtwork(slotLayer, page.page)
      const pageBounds = decorationGeometry?.pages?.[page.page] || null
      const pageWidth = pageBounds?.width || (page.page === 'full' ? widthPx : '50%')
      const pageLeft = pageBounds?.left || (page.page === 'right' ? '50%' : '0px')
      // A cased book's page sits inside its binding (navic-reader-paper-surface.js).
      const pageTop = pageBounds?.top || '0px'
      const pageHeight = pageBounds?.height || heightPx
      setStylesImportant(artwork, {
        position: 'absolute',
        top: readerPageSlotOffset(pageTop, frame.top, height),
        bottom: 'auto',
        left: readerPageSlotOffset(pageLeft, frame.left, width),
        width: `${readerCssLength(pageWidth, width)}px`,
        height: `${readerCssLength(pageHeight, height)}px`,
        'background-image': readerSurfacePageStainOverlayBackgroundImage(page.variant),
        'background-size': '100% 100%',
        'background-position': readerPaperTextureBackgroundPosition(null),
        'background-repeat': 'no-repeat',
        'background-color': 'transparent',
        transform: readerPaperTextureTransform(page.variant),
        'transform-origin': 'center',
      })
    }
  }
}

export const updateReaderMovingPageStainOverlayLayer = (layer, stainOverlaySlots, settings, scrollOffset = null, flowMode = '', readerDirection = '', decorationGeometry = null) =>
  updateReaderSurfaceStainOverlayLayer(layer, stainOverlaySlots, settings, scrollOffset, flowMode, readerDirection, decorationGeometry)

export const updateReaderSurfaceSpreadGutterOverlayLayer = (layer, spreadGutterOverlaySlots, settings, scrollOffset = null, flowMode = '', readerDirection = '', decorationGeometry = null) => {
  if (!layer || !Array.isArray(spreadGutterOverlaySlots) || !spreadGutterOverlaySlots.some(slot => slot?.variant?.asset)) return
  const settledCurrentSlot = scrollOffset === null && spreadGutterOverlaySlots.every(slot => slot?.slot === 'current')
  const { width, height } = readerViewportSize()
  // A cased book draws the binding lab's gutter (pages curving into the spine) in place of the artwork.
  const lab = decorationGeometry?.backCoverVisible === true && readerBindingGutterBackground({
    settings, width, height, spread: decorationGeometry?.boundedSpread === true, progress: decorationGeometry?.bookProgress ?? 0,
    bookPages: decorationGeometry?.bookPages ?? null, devicePixelRatio: window.devicePixelRatio,
  })
  layer.dataset.navicBindingGutter = lab ? lab.shade.toFixed(3) : ''
  const widthPx = `${width}px`
  const heightPx = `${height}px`
  setStylesImportant(layer, {
    position: 'fixed',
    inset: '0px',
    width: widthPx,
    'min-width': widthPx,
    height: heightPx,
    'min-height': heightPx,
    'z-index': '2147483632',
    'pointer-events': 'none',
    'background-color': 'transparent',
    opacity: lab && settings?.pageEdgesEnabled !== false ? '1' : readerSurfaceSpreadGutterOverlayOpacity(settings),
    filter: lab ? 'none' : readerSurfacePageBorderOverlayFilter(settings),
    'mix-blend-mode': lab ? 'normal' : 'multiply',
    overflow: 'hidden',
    transform: 'none',
  })
  pruneReaderSurfaceTextureSlots(layer, spreadGutterOverlaySlots, 'data-navic-surface-spread-gutter-overlay-slot')
  for (const slot of spreadGutterOverlaySlots) {
    if (!slot?.variant?.asset) continue
    const slotLayer = ensureReaderSurfaceTextureSlot(layer, slot.slot || 'current', 'data-navic-surface-spread-gutter-overlay-slot')
    const artwork = ensureReaderSurfaceTextureSlotArtwork(slotLayer)
    slotLayer.dataset.navicSurfaceSpreadGutterOverlayKey = slot.key || ''
    slotLayer.dataset.navicSurfaceSpreadGutterOverlayAsset = slot.variant.asset || ''
    setStylesImportant(slotLayer, {
      position: 'absolute',
      inset: '0px',
      width: widthPx,
      height: heightPx,
      transform: settledCurrentSlot ? 'none' : readerSurfaceTextureSlotTransform({ slot: slot.slot, scrollOffset, width, height, flowMode, readerDirection }),
      'transform-origin': 'center',
      'will-change': settledCurrentSlot ? 'auto' : 'transform',
    })
    setStylesImportant(artwork, {
      position: 'absolute',
      inset: '0px',
      width: widthPx,
      height: heightPx,
      'background-image': lab ? lab.image : readerSurfaceSpreadGutterOverlayBackgroundImage(slot.variant),
      'background-size': lab ? lab.size : '100% 100%, 100% 100%',
      'background-position': lab ? lab.position : [
        readerPaperTextureBackgroundPosition(null),
        readerPaperTextureBackgroundPosition(null),
      ].join(', '),
      'background-repeat': 'no-repeat, no-repeat',
      'background-blend-mode': lab ? 'normal' : 'multiply, screen',
      'background-color': 'transparent',
      transform: lab ? 'none' : readerPaperTextureTransform(slot.variant),
      'transform-origin': 'center',
    })
  }
}

export const updateReaderMovingPageSpreadGutterOverlayLayer = (layer, spreadGutterOverlaySlots, settings, scrollOffset = null, flowMode = '', readerDirection = '', decorationGeometry = null) =>
  updateReaderSurfaceSpreadGutterOverlayLayer(layer, spreadGutterOverlaySlots, settings, scrollOffset, flowMode, readerDirection, decorationGeometry)

export const readerTapZoneOverlayLabel = type => {
  switch (type) {
    case KomikkuNavigationRegionPrevious:
      return 'Previous'
    case KomikkuNavigationRegionNext:
      return 'Next'
    case KomikkuNavigationRegionLeft:
      return 'Left'
    case KomikkuNavigationRegionRight:
      return 'Right'
    default:
      return 'Menu'
  }
}

export const readerTapZoneOverlayColor = type => {
  switch (type) {
    case KomikkuNavigationRegionPrevious:
    case KomikkuNavigationRegionLeft:
      return 'rgba(255, 128, 128, 0.24)'
    case KomikkuNavigationRegionNext:
    case KomikkuNavigationRegionRight:
      return 'rgba(96, 165, 250, 0.24)'
    default:
      return 'rgba(250, 204, 21, 0.24)'
  }
}

export const readerTapZoneOverlayRegions = (tapZoneMode, smallerTapZone, flowMode) => [
  ...komikkuNavigationRegions(tapZoneMode, smallerTapZone, flowMode),
]

export const ensureTapZoneOverlayLayer = () => {
  let layer = readerRoot.querySelector?.(ReaderTapZoneOverlayLayerSelector)
  if (!layer) {
    layer = document.createElement('div')
    layer.dataset.navicTapZoneOverlayLayer = 'true'
    layer.setAttribute('aria-hidden', 'true')
    readerRoot.append(layer)
  }
  return layer
}

export const updateTapZoneOverlayLayer = (
  layer,
  settings = {},
  tapZoneMode,
  smallerTapZone,
  flowMode,
  surfaceRect
) => {
  if (!layer) return
  const showTapZones = settings.showTapZones === true
  if (!showTapZones) {
    layer.remove()
    return
  }
  const rect = surfaceRect || {
    left: 0,
    top: 0,
    width: window.innerWidth || 1,
    height: window.innerHeight || 1,
  }
  setStylesImportant(layer, {
    position: 'fixed',
    left: `${Math.round(rect.left)}px`,
    top: `${Math.round(rect.top)}px`,
    width: `${Math.max(1, Math.round(rect.width))}px`,
    height: `${Math.max(1, Math.round(rect.height))}px`,
    'z-index': '2147483647',
    'pointer-events': 'none',
    overflow: 'hidden',
    contain: 'layout paint',
  })
  const children = readerTapZoneOverlayRegions(tapZoneMode, smallerTapZone, flowMode).map(region => {
    const element = document.createElement('div')
    element.textContent = readerTapZoneOverlayLabel(region.type)
    setStylesImportant(element, {
      position: 'absolute',
      left: `${Math.max(0, region.left * 100)}%`,
      top: `${Math.max(0, region.top * 100)}%`,
      width: `${Math.max(0, (region.right - region.left) * 100)}%`,
      height: `${Math.max(0, (region.bottom - region.top) * 100)}%`,
      display: 'grid',
      'place-items': 'center',
      'box-sizing': 'border-box',
      border: '1px solid rgba(255, 255, 255, 0.72)',
      background: readerTapZoneOverlayColor(region.type),
      color: '#ffffff',
      'font-family': 'system-ui, sans-serif',
      'font-size': '12px',
      'font-weight': '700',
      'text-shadow': '0 1px 2px rgba(0, 0, 0, 0.8)',
      'text-transform': 'uppercase',
      'letter-spacing': '0',
      'pointer-events': 'none',
    })
    return element
  })
  layer.replaceChildren(...children)
}

export const isParagraphCandidate = element =>
  Boolean(element?.matches?.('p,[role="doc-p"],div'))

export const isReaderParagraphBlock = element => {
  if (!isParagraphCandidate(element)) return false
  if (element.matches?.('figure,figcaption,blockquote,pre,code,nav,ol,ul,li,table,thead,tbody,tfoot,tr,td,th,h1,h2,h3,h4,h5,h6')) {
    return false
  }
  if (element.querySelector?.(readerMediaSelector)) return false
  const text = element.textContent?.replace(/\s+/g, ' ').trim() || ''
  if (text.length < 2) return false
  for (const child of element.children || []) {
    if (isParagraphCandidate(child) && (child.textContent?.trim()?.length || 0) > 0) return false
  }
  return true
}

export const classifyReaderParagraphBlocks = doc => {
  if (!doc?.querySelectorAll) return
  for (const element of doc.querySelectorAll('p,[role="doc-p"],div')) {
    if (isReaderParagraphBlock(element)) {
      element.dataset.navicParagraphBlock = 'true'
    } else if (element.dataset?.navicParagraphBlock === 'true') {
      delete element.dataset.navicParagraphBlock
    }
  }
}

export const setStylesImportant = (element, styles) => {
  if (!element) return
  for (const [property, value] of Object.entries(styles)) {
    element.style.setProperty(property, value, 'important')
  }
}

let readerViewportOverrideValue = null

// Computes layout for a remembered viewport of the other orientation (#57 "Both layouts"),
// so the existing geometry and fingerprint functions describe it without a rotation.
export const withReaderViewportOverride = (viewport, compute) => {
  const previous = readerViewportOverrideValue
  readerViewportOverrideValue = viewport
  try {
    return compute()
  } finally {
    readerViewportOverrideValue = previous
  }
}

export const readerViewportSize = () => {
  if (readerViewportOverrideValue) {
    return {
      width: Math.max(1, Math.round(Number(readerViewportOverrideValue.width) || 1)),
      height: Math.max(1, Math.round(Number(readerViewportOverrideValue.height) || 1)),
    }
  }
  const viewport = window.visualViewport
  const width = Math.max(
    1,
    Math.round(viewport?.width || window.innerWidth || document.documentElement.clientWidth || 0)
  )
  const height = Math.max(
    1,
    Math.round(viewport?.height || window.innerHeight || document.documentElement.clientHeight || 0)
  )
  return { width, height }
}

export const readerStartLocatorHasPosition = startLocator =>
  Boolean(
    startLocator?.cfi ||
    startLocator?.href ||
    Number.isFinite(Number(startLocator?.progress))
  )

export const flattenReaderNavigationItems = items => {
  const results = []
  const append = item => {
    if (!item) return
    results.push(item)
    for (const subitem of item.subitems || []) append(subitem)
  }
  for (const item of items || []) append(item)
  return results
}

export const readerNavigationItemMatches = (left, right) => {
  if (!left || !right) return false
  if (left === right) return true
  if (left.id != null && right.id != null && left.id === right.id) return true
  return Boolean(left.href && right.href && left.href === right.href && left.label === right.label)
}


export const normalizeSearchResult = (result, startIndex, view) => {
  if (!result || result === 'done' || result.progress != null) return []
  const sectionTitle = result.label || result.sectionTitle
  const items = result.subitems || [result]
  return items
    .filter(item => item?.cfi || item?.href)
    .map((item, index) => {
      const excerpt = normalizeExcerpt(item.excerpt)
      const cfi = item.cfi
      return {
        id: item.id || cfi || item.href || `search-${startIndex + index}`,
        cfi,
        href: item.href || hrefForCfi(view, cfi),
        excerpt,
        sectionTitle,
      }
    })
}

export const normalizeExcerpt = excerpt => {
  if (!excerpt) return undefined
  if (typeof excerpt === 'string') return excerpt
  return [excerpt.pre, excerpt.match, excerpt.post]
    .filter(Boolean)
    .join('')
    .replace(/\s+/g, ' ')
    .trim()
}

export const hrefForCfi = (view, cfi) => {
  if (!view || !cfi) return undefined
  try {
    const parsed = view.resolveCFI?.(cfi)
    const section = view.book?.sections?.[parsed?.index]
    return section?.href
  } catch {
    return undefined
  }
}

export const flattenTocItems = (items, level = 0, path = 'toc') =>
  (items || []).flatMap((item, index) => {
    const id = `${path}-${index}`
    const title = tocLabel(item)
    const href = item?.href
    const row = title || href
      ? [{ id: item?.id || href || id, title: title || href, href, level }]
      : []
    return [
      ...row,
      ...flattenTocItems(item?.subitems || [], level + 1, id),
    ]
  })

export const tocLabel = item => {
  const label = item?.label || item?.title
  if (!label) return undefined
  if (typeof label === 'string') return label.trim() || undefined
  if (typeof label === 'object') {
    const value = Object.values(label).find(value => typeof value === 'string' && value.trim())
    return value?.trim()
  }
  return String(label).trim() || undefined
}
