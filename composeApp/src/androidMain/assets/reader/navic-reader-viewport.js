import {
  readerFlowMode,
  readerFoliateFlow,
} from './navic-reader-settings.js'
import {
  log,
  readerAdaptiveFoliatePageBox,
  readerFoliateBottomMargin,
  readerFoliateTopMargin,
  readerTrace,
  readerViewportSize,
  setStylesImportant,
  updateReaderShellCoverLayer,
} from './navic-reader-helpers.js'
import { anchorReaderRelayoutToLiveOverlay, readerRelayoutVisibleRange } from './navic-reader-wordsync-provenance.js'

const ReaderPdfFitWidth = 'width'
const ReaderPdfFitPage = 'page'
const ReaderPdfFitHeight = 'height'
const ReaderPdfFitOriginal = 'original'
const ReaderPdfPageGapMaxPercent = 48

const applyReaderFoliateGap = (renderer, pageBox) => {
  if (!renderer) return
  const resolvedGap = pageBox?.foliateGap
  if (resolvedGap) renderer.setAttribute('gap', resolvedGap)
  else renderer.removeAttribute('gap')
  const resolvedContentGap = pageBox?.foliateContentGap
  if (resolvedContentGap) renderer.setAttribute('content-gap', resolvedContentGap)
  else renderer.removeAttribute('content-gap')
}

export const normalizedReaderPdfFitMode = value =>
  [ReaderPdfFitWidth, ReaderPdfFitPage, ReaderPdfFitHeight, ReaderPdfFitOriginal].includes(value)
    ? value
    : ReaderPdfFitWidth

const readerPdfZoomAttribute = value => {
  switch (normalizedReaderPdfFitMode(value)) {
    case ReaderPdfFitPage:
      return 'fit-page'
    case ReaderPdfFitHeight:
      return 'fit-height'
    case ReaderPdfFitOriginal:
      return '1'
    case ReaderPdfFitWidth:
    default:
      return 'fit-width'
  }
}

export const normalizedReaderPdfPageGapPercent = value => {
  const gap = Number.parseInt(value, 10)
  if (!Number.isFinite(gap)) return 0
  return Math.min(ReaderPdfPageGapMaxPercent, Math.max(0, gap))
}

// #53: a layout-only change keeps the reading position the reader chose. A relayout records where the
// visible text started and later relayouts reuse it while it is still on the page, so a rotation
// round-trip returns to the same spread. Navigating away moves it off the page, which replaces it.
const readerRangeStartWithin = (range, container) => {
  if (!range?.startContainer?.isConnected || !container?.startContainer?.isConnected ||
    range.startContainer.ownerDocument !== container.startContainer.ownerDocument) return false
  try {
    return container.comparePoint(range.startContainer, range.startOffset) === 0
  } catch (_) {
    return false
  }
}

export function anchorReaderRelayoutToReadingStart(runtime) {
  const committed = readerRelayoutVisibleRange(runtime)
  const stored = runtime.relayoutReadingStart || null
  const kept = readerRangeStartWithin(stored, committed)
  const range = kept ? stored : committed?.startContainer?.isConnected ? committed.cloneRange() : null
  runtime.relayoutReadingStart = range
  const anchored = range ? runtime.view?.renderer?.anchorRelayoutToRange?.(range) === true : false
  log(`relayout-reading-anchor:${kept ? 1 : 0},${anchored ? 1 : 0}`)
}

// #75: the WebView's own size. A dialog's keyboard can shrink only the visual viewport, and one real
// resize fires both the window and the visualViewport listener.
const readerLayoutViewportKey = () =>
  `${Math.round(window.innerWidth || 0)}x${Math.round(window.innerHeight || 0)}`

function applyReaderViewportLayout(label = 'unknown', options = {}) {
  const layoutViewport = readerLayoutViewportKey()
  if (label === 'resize') {
    if (layoutViewport === this.readerLayoutViewport) {
      log(`viewport-layout:resize-unchanged,${layoutViewport}`)
      return
    }
    this.whispersyncCueMap?.clear()
    if (!anchorReaderRelayoutToLiveOverlay(this)) anchorReaderRelayoutToReadingStart(this)
    this.clearPaginationProfileOwnership('viewport-resize')
    this.destroyPageTurnPreviewRenderer('viewport-resize')
  }
  this.readerLayoutViewport = layoutViewport
  const { width, height } = readerViewportSize()
  const widthPx = `${width}px`
  const heightPx = `${height}px`
  setStylesImportant(document.documentElement, {
    width: '100%',
    height: heightPx,
    'min-height': heightPx,
    margin: '0px',
    overflow: 'hidden',
  })
  setStylesImportant(document.body, {
    position: 'fixed',
    inset: '0px',
    display: 'block',
    width: widthPx,
    'min-width': widthPx,
    height: heightPx,
    'min-height': heightPx,
    margin: '0px',
    overflow: 'hidden',
  })
  setStylesImportant(this.view, {
    position: 'fixed',
    inset: '0px',
    display: 'block',
    width: widthPx,
    'min-width': widthPx,
    height: heightPx,
    'min-height': heightPx,
    overflow: 'hidden',
  })
  const renderer = this.view?.renderer
  const fixedLayout = this.view?.isFixedLayout === true || renderer?.localName === 'foliate-fxl'
  const pageBox = readerAdaptiveFoliatePageBox({ width, height }, this.readerSettings)
  setStylesImportant(renderer, {
    position: 'absolute',
    inset: '0px',
    // foliate-fxl lays out two-page spreads side by side via its flex host.
    display: fixedLayout ? 'flex' : 'block',
    width: widthPx,
    'min-width': widthPx,
    height: heightPx,
    'min-height': heightPx,
    overflow: fixedLayout ? 'auto' : 'hidden',
  })
  if (renderer && !fixedLayout) {
    renderer.setAttribute('max-inline-size', pageBox.maxInlineSize)
    renderer.setAttribute('max-block-size', pageBox.maxBlockSize)
    renderer.setAttribute('max-column-count', pageBox.maxColumnCount)
    renderer.setAttribute('column-threshold', pageBox.columnThreshold)
    renderer.setAttribute('top-margin', readerFoliateTopMargin(pageBox, this.readerSettings))
    renderer.setAttribute('bottom-margin', readerFoliateBottomMargin(pageBox, this.readerSettings))
    applyReaderFoliateGap(renderer, pageBox)
    renderer.dataset.navicAdaptivePageBox = JSON.stringify(pageBox)
    // Also here: applySettings runs before the renderer exists when a book opens.
    renderer.setAttribute('flow', readerFoliateFlow(readerFlowMode(this.readerSettings)))
  }
  this.applyPdfImageSettings(this.readerSettings)
  if (renderer) {
    if (options.renderSynchronously) renderer.render?.()
    else requestAnimationFrame(() => renderer?.render?.())
  }
  if (this.shellCoverVisible && this.shellCoverLayer && this.shellCoverBlobUrl) {
    updateReaderShellCoverLayer(
      this.shellCoverLayer,
      this.shellCoverBlobUrl,
      this.readerSettings,
      this.view?.book?.metadata?.title || ''
    )
  }
  if (label === 'resize' && this.currentPagePosition) {
    this.updateSurfacePaperTexture(
      this.lastRelocateDetail || {},
      this.currentPagePosition,
      'viewport-layout:resize'
    )
  } else {
    this.renderSurfacePaperTextureLayers()
  }
  this.renderTapZoneOverlayLayer()
  this.preloadPageDragPreviewTargets?.(`viewport-layout:${label}`)
  log(`viewport-layout:${label},${width}x${height},${layoutViewport}`)
  if (label === 'resize') {
    this.startCompletePaginationProfileReplacementAfterLayout('viewport-resize')
  }
}


function applyReaderViewportLayoutToProfilerView(profileView, settings = this.readerSettings) {
  if (!profileView) return
  const { width, height } = readerViewportSize()
  const widthPx = `${width}px`
  const heightPx = `${height}px`
  setStylesImportant(profileView, {
    position: 'fixed',
    inset: '0px',
    display: 'block',
    width: widthPx,
    'min-width': widthPx,
    height: heightPx,
    'min-height': heightPx,
    overflow: 'hidden',
    visibility: 'hidden',
    opacity: '0',
    'pointer-events': 'none',
    'z-index': '-1',
  })
  const renderer = profileView?.renderer
  const pageBox = readerAdaptiveFoliatePageBox({ width, height }, settings)
  setStylesImportant(renderer, {
    position: 'absolute',
    inset: '0px',
    display: 'block',
    width: widthPx,
    'min-width': widthPx,
    height: heightPx,
    'min-height': heightPx,
    overflow: 'hidden',
  })
  if (renderer) {
    // The profiler is never on screen: it must not be clipped to the live window (#70).
    renderer.setAttribute('detached-viewport', '')
    renderer.setAttribute('max-inline-size', pageBox.maxInlineSize)
    renderer.setAttribute('max-block-size', pageBox.maxBlockSize)
    renderer.setAttribute('max-column-count', pageBox.maxColumnCount)
    renderer.setAttribute('column-threshold', pageBox.columnThreshold)
    renderer.setAttribute('top-margin', readerFoliateTopMargin(pageBox, settings))
    renderer.setAttribute('bottom-margin', readerFoliateBottomMargin(pageBox, settings))
    applyReaderFoliateGap(renderer, pageBox)
    renderer.dataset.navicAdaptivePageBox = JSON.stringify(pageBox)
  }
  renderer?.setAttribute?.('flow', readerFoliateFlow(readerFlowMode(settings)))
  renderer?.render?.()
}


function applyPdfImageSettings(settings = this.readerSettings) {
  const renderer = this.view?.renderer
  if (!renderer || this.view?.isFixedLayout !== true) return
  const fitMode = normalizedReaderPdfFitMode(settings?.pdfFitMode)
  const cropBorders = settings?.pdfCropBorders === true
  const gapPercent = normalizedReaderPdfPageGapPercent(settings?.pdfPageGapPercent)
  const viewport = readerViewportSize()
  const gapPx = Math.round(Math.max(1, viewport.height || 0) * gapPercent / 100)
  renderer.setAttribute('zoom', readerPdfZoomAttribute(fitMode))
  renderer.setAttribute('page-gap', String(gapPx))
  if (cropBorders) renderer.setAttribute('crop-borders', 'true')
  else renderer.removeAttribute('crop-borders')
  renderer.setAttribute('data-navic-pdf-fit-mode', fitMode)
  renderer.setAttribute('data-navic-pdf-crop-borders', cropBorders ? 'true' : 'false')
  renderer.setAttribute('data-navic-pdf-page-gap-percent', String(gapPercent))
  renderer.setAttribute('data-navic-pdf-page-gap-px', String(gapPx))
  renderer.style.setProperty('--reader-pdf-page-gap', `${gapPx}px`)
  renderer.style.setProperty('--reader-pdf-crop-scale', cropBorders ? '1.045' : '1')
  readerTrace('pdf-settings:apply', {
    fitMode,
    zoom: renderer.getAttribute('zoom'),
    cropBorders,
    gapPercent,
    gapPx,
  })
}

export const NavicReaderViewportMethods = {
  applyReaderViewportLayout,
  applyReaderViewportLayoutToProfilerView,
  applyPdfImageSettings,
}
