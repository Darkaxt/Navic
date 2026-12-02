// Show-through layer (7e): places the reverse side's text (navic-reader-paper-show-through.js)
// in per-page slots that move with the paper, in the live reader and the passive raster WebView.
import { ReaderDirectionRtl, ReaderPaperShowThroughLayerSelector } from './navic-reader-settings-core.js'
import { readerCssLength } from './navic-reader-paper-stock.js'
import { readerRoot } from './navic-reader-bridge-core.js'
import {
  paintReaderPaperShowThroughArtwork,
  readerShowThroughGeometry,
  readerShowThroughPage,
  readerShowThroughStyle,
} from './navic-reader-paper-show-through.js'
import {
  ReaderPaperPlanSlotOffsets,
  ensureReaderPaperPlanLayer,
  ensureReaderSurfaceTextureSlot,
  ensureReaderSurfaceTextureSlotArtwork,
  pruneReaderSurfaceTextureSlotArtwork,
  pruneReaderSurfaceTextureSlots,
  readerSlotPages,
  readerSurfaceTextureSlotTransform,
  readerViewportSize,
  setStylesImportant,
} from './navic-reader-helpers.js'

/**
 * Show-through (7e) for each texture slot page: `showThrough` (readerShowThroughPage), the page's
 * reverse side (polymer: the previous page) when both lie in the laid-out section. Needs the
 * book-wide position (the pagination profile) and the same position inside its section.
 */
export const readerPaperShowThroughTextureSlots = (textureSlots, { settings, pagePosition, spreadMode, rtl = false }) => {
  const style = settings?.paperTextureEnabled === false ? null : readerShowThroughStyle(settings?.paperStock)
  if (!style || pagePosition?.pageCountSource !== 'pagination-profile') return textureSlots
  const showFor = (offset, side) => readerShowThroughPage({
    style,
    ordinal: pagePosition.pageIndex,
    count: pagePosition.pageCount,
    chapterPageIndex: pagePosition.chapterPageIndex,
    chapterPageCount: pagePosition.chapterPageCount,
    spread: spreadMode === 'spread',
    side,
    rtl,
    offset,
  })
  return (textureSlots || []).map(slot => {
    const offset = ReaderPaperPlanSlotOffsets[slot?.slot]
    if (offset == null) return slot
    if (slot.spreadPages?.length) {
      return { ...slot, spreadPages: slot.spreadPages.map(page => ({ ...page, showThrough: showFor(offset, page.page) })) }
    }
    return { ...slot, showThrough: showFor(offset, 'full') }
  })
}

export const readerPaperShowThroughSlotsDraw = textureSlots =>
  (textureSlots || []).some(slot => readerSlotPages(slot || {}).some(page => page?.showThrough))

export const ensureReaderPaperShowThroughLayer = () =>
  ensureReaderPaperPlanLayer(ReaderPaperShowThroughLayerSelector, 'navicPaperShowThroughLayer')

export const removeReaderPaperShowThroughLayer = (root = readerRoot) => {
  root?.querySelector?.(ReaderPaperShowThroughLayerSelector)?.remove?.()
}

/**
 * The show-through layer (7e): the reverse side's text, multiplied into each page between the
 * plan's under and over layers, in slots that move with the paper. `renderer` is the foliate
 * paginator whose section `spineIndex` holds the pages; without it laid out, nothing is drawn.
 */
export const updateReaderPaperShowThroughLayer = (layer, textureSlots, settings, renderer, spineIndex = null, scrollOffset = null, flowMode = '', readerDirection = '', decorationGeometry = null) => {
  if (!layer) return
  const { width, height } = readerViewportSize()
  const widthPx = `${width}px`
  const heightPx = `${height}px`
  const rtl = readerDirection === ReaderDirectionRtl
  const style = readerShowThroughStyle(settings?.paperStock)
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
    'mix-blend-mode': 'multiply',
    overflow: 'hidden',
    transform: 'none',
  })
  const attribute = 'data-navic-paper-show-through-slot'
  const slots = (textureSlots || []).filter(slot => readerSlotPages(slot || {}).some(page => page?.showThrough))
  const perOrdinal = readerSlotPages(slots[0] || {}).find(page => page?.showThrough)?.showThrough?.perOrdinal || 1
  const geometry = slots.length ? readerShowThroughGeometry(renderer, { spineIndex, perOrdinal, rtl }) : null
  const drawn = geometry ? slots : []
  pruneReaderSurfaceTextureSlots(layer, drawn, attribute)
  for (const slot of drawn) {
    const slotLayer = ensureReaderSurfaceTextureSlot(layer, slot.slot || 'current', attribute)
    const pages = readerSlotPages(slot).filter(page => page?.showThrough)
    pruneReaderSurfaceTextureSlotArtwork(slotLayer, pages.map(page => page.page))
    setStylesImportant(slotLayer, {
      position: 'absolute',
      inset: '0px',
      width: widthPx,
      height: heightPx,
      transform: readerSurfaceTextureSlotTransform({ slot: slot.slot, scrollOffset, width, height, flowMode, readerDirection }),
      'transform-origin': 'center',
      'will-change': 'transform',
    })
    for (const page of pages) {
      const artwork = ensureReaderSurfaceTextureSlotArtwork(slotLayer, page.page)
      const pageBounds = decorationGeometry?.pages?.[page.page] || null
      const pageWidth = pageBounds?.width || (page.page === 'full' ? widthPx : '50%')
      const pageLeft = pageBounds?.left || (page.page === 'right' ? '50%' : '0px')
      setStylesImportant(artwork, {
        position: 'absolute',
        top: '0px',
        bottom: '0px',
        left: pageLeft,
        width: pageWidth,
        height: heightPx,
        'background-color': 'transparent',
        overflow: 'hidden',
      })
      paintReaderPaperShowThroughArtwork(artwork, page.showThrough, {
        style,
        geometry,
        left: readerCssLength(pageLeft, width),
        width: readerCssLength(pageWidth, width),
        height,
      })
    }
  }
}
