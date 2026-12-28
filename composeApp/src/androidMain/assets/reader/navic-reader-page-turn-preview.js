import {
  ReaderDirectionRtl,
  ReaderLogicalDirectionNext,
  ReaderLogicalDirectionPrevious,
  readerPageLocatorForVisualIndex,
  readerPageTurnPlan,
  readerPhysicalPageSide,
} from './navic-reader-page-turn-model.js'
import {
  readerAdaptiveFoliatePageBox,
  readerPaperLayoutProfile,
  readerRoot,
  readerSurfacePageDecorationGeometry,
  readerSurfaceSpreadMode,
  readerTrace,
  readerIllustrationsDigest,
  readerIllustrationPlacements,
  readerViewportSize,
  setStylesImportant,
  readerPageNumberLookKey,
} from './navic-reader-helpers.js'
import { readerPaperPalette } from './navic-reader-settings.js'
import { readerBindingCaptureRects } from './navic-reader-binding.js'
import { stableHash } from './navic-reader-identity.js'
import { readerPaperPlanDigest } from './navic-reader-paper-plan.js'
import { waitForReaderViewPrints } from './navic-reader-print-media.js'
import {
  readerCommitRenderedDestination,
  readerForgetRenderedDestinationCommit,
  readerRememberRenderedDestinationCommit,
  readerRenderedDestinationCommitIsValid,
  readerRenderedDestinationCommitMatches,
  readerRenderedDestinationCommitOwnerIsValid,
} from './navic-reader-paginator-commit.js'
import {
  ReaderPageTurnPresentationScopePreview,
  issueReaderPageTurnPresentationReceipt,
  readerPageTurnPresentationReceiptMatches,
} from './navic-reader-page-turn-presentation.js'

const ReaderPageTurnMaximumPaginationProfileRepairs = 2
const ReaderPageTurnMaximumCommitTransactionAttempts = 3
const ReaderPageRasterTargetAuthorityCurrentLive = 'CurrentLive'
const ReaderPageRasterTargetAuthorityOffscreenPassive = 'OffscreenPassive'

const readerPageTurnPreviewMutationGenerationIsValid = value =>
  Number.isSafeInteger(value) && value > 0

const readerPageTurnPreviewMutationGenerationIsCurrent = (runtime, generation) =>
  readerPageTurnPreviewMutationGenerationIsValid(generation) &&
  runtime.foregroundMutationGeneration === generation

const readerPageTurnPreviewMutationGenerationCanBeAdopted = (runtime, generation) => {
  if (!readerPageTurnPreviewMutationGenerationIsValid(generation)) return false
  const current = readerPageTurnPreviewMutationGenerationIsValid(
    runtime.foregroundMutationGeneration
  ) ? runtime.foregroundMutationGeneration : 0
  return generation >= current
}

const readerAdoptPageTurnPreviewMutationGeneration = (runtime, generation) => {
  if (!readerPageTurnPreviewMutationGenerationCanBeAdopted(runtime, generation)) return false
  runtime.foregroundMutationGeneration = generation
  return true
}

const readerPageTurnPreviewTraceState = state => ({
  status: state?.status || 'missing',
  generation: Number(state?.generation),
  pageIndex: Number(state?.pageIndex),
  spineIndex: Number(state?.spineIndex),
  chapterPageIndex: Number(state?.chapterPageIndex),
  chapterPageCount: Number(state?.chapterPageCount),
  cursor: Number(state?.cursor),
  total: Number(state?.total),
  transactionAttempts: Number(state?.transactionAttempts),
  profileRepairs: Number(state?.profileRepairs),
})

export async function readerGoToExactVisualPage(view, locator, reason = 'page-turn:exact') {
  return readerCommitRenderedDestination(
    view?.renderer,
    locator.spineIndex,
    locator.chapterPageIndex,
    reason
  )
}

async function resolvePageTurnPreviewLocator(
  view,
  pageIndex,
  reason,
  label,
  isCurrent = () => true,
  initialTransactionAttempts = 0,
  initialProfileRepairs = 0
) {
  let profileRepairs = Math.max(0, Math.floor(Number(initialProfileRepairs) || 0))
  let transactionAttempts = Math.max(0, Math.floor(Number(initialTransactionAttempts) || 0))
  while (transactionAttempts < ReaderPageTurnMaximumCommitTransactionAttempts) {
    if (!isCurrent()) return null
    const locator = readerPageLocatorForVisualIndex(
      this.paginationProfile,
      pageIndex
    )
    if (!locator) {
      throw new Error(
        `${label} page ${pageIndex} is unavailable`
      )
    }

    this.applyReaderViewportLayoutToProfilerView(
      view,
      this.readerSettings
    )
    const result = await readerCommitRenderedDestination(
      view?.renderer,
      locator.spineIndex,
      locator.chapterPageIndex,
      reason
    )
    transactionAttempts += 1
    if (!isCurrent()) return null
    if (result.status === 'unsupported') {
      return Object.freeze({
        status: 'unsupported',
        locator: null,
        actualPosition: null,
        receipt: null,
        transactionAttempts,
        profileRepairs,
      })
    }

    const receiptIsValid = readerRenderedDestinationCommitIsValid(view?.renderer, result)
    const expectedPosition = {
      index: locator.spineIndex,
      pageIndex: locator.chapterPageIndex,
      pageCount: locator.chapterPageCount,
    }
    if (
      result.status === 'committed' &&
      receiptIsValid &&
      readerRenderedDestinationCommitMatches(result, expectedPosition)
    ) {
      // The preview page is captured as the turn's raster: its pictures must be printed (Task 7c).
      // A print swaps a picture's source at its displayed size, so the committed layout holds.
      await waitForReaderViewPrints(view)
      if (!isCurrent()) return null
      return Object.freeze({
        status: 'committed',
        locator,
        actualPosition: result.position,
        receipt: result.receipt,
        transactionAttempts,
        profileRepairs,
      })
    }

    const actualPosition = receiptIsValid ? result.position : null
    const canRepairProfile =
      profileRepairs < ReaderPageTurnMaximumPaginationProfileRepairs &&
      Number(actualPosition?.index) === Number(locator.spineIndex) &&
      Number(actualPosition?.pageCount) !== Number(locator.chapterPageCount)
    if (
      canRepairProfile &&
      this.repairPaginationProfileFromExactPosition?.(
        locator,
        actualPosition
      )
    ) {
      profileRepairs += 1
      continue
    }
    if (result.status === 'invalidated') continue
    if (result.status === 'cancelled' && !isCurrent()) return null

    throw new Error(
      `${label} position for page ${pageIndex} was not committed`
    )
  }

  throw new Error(
    `${label} pagination for page ${pageIndex} did not stabilize`
  )
}

async function ensurePageTurnPreviewRenderer() {
  if (
    this.pageTurnPreviewView &&
    this.pageTurnPreviewPublicationUrl === this.publicationUrl
  ) return this.pageTurnPreviewView

  if (this.pageTurnPreviewView || this.pageTurnPreviewPublicationUrl) {
    this.destroyPageTurnPreviewRenderer('publication-replaced')
  }
  if (!this.publicationUrl) return null

  const previewView = document.createElement('foliate-view')
  previewView.dataset.navicPageTurnPreview = 'true'
  previewView.setAttribute('data-navic-page-turn-preview', 'true')
  previewView.setAttribute('aria-hidden', 'true')
  previewView.addEventListener('load', event => {
    const detail = event.detail || {}
    this.applyDocumentTheme(detail.doc, this.readerSettings, detail.index)
  })
  this.pageTurnPreviewView = previewView
  this.pageTurnPreviewPublicationUrl = this.publicationUrl
  readerRoot.append(previewView)
  this.applyReaderViewportLayoutToProfilerView(previewView, this.readerSettings)
  try {
    await previewView.open(this.publicationUrl)
    if (this.pageTurnPreviewView !== previewView) {
      previewView.close?.()
      previewView.remove?.()
      return null
    }
    this.applyReaderViewportLayoutToProfilerView(previewView, this.readerSettings)
    readerTrace('page-turn-preview:opened', {
      generation: this.pageTurnPreviewGeneration,
    })
    return previewView
  } catch (error) {
    if (this.pageTurnPreviewView === previewView) {
      this.pageTurnPreviewView = null
      this.pageTurnPreviewPublicationUrl = ''
    }
    previewView.close?.()
    previewView.remove?.()
    throw error
  }
}

function forgetPageTurnPreviewCommitment(state) {
  if (state && typeof state === 'object') readerForgetRenderedDestinationCommit(state)
}

function restartInvalidatedPageTurnPreviewCommitment(state) {
  if (
    !state ||
    state.status !== 'ready' ||
    state.generation !== this.pageTurnPreviewGeneration ||
    !readerPageTurnPreviewMutationGenerationIsCurrent(
      this,
      state.foregroundMutationGeneration
    )
  ) return false
  const transactionAttempts = Math.max(0, Math.floor(Number(state.transactionAttempts) || 0))
  const profileRepairs = Math.max(0, Math.floor(Number(state.profileRepairs) || 0))
  const batch = this.pageTurnPreviewBatchStateValue
  const belongsToBatch = batch?.status === 'ready' && (
    batch === state ||
    batch.itemToken === state.token ||
    batch.itemToken === state.itemToken
  )
  this.clearPageTurnPreviewPresentationReceipt()
  forgetPageTurnPreviewCommitment(this.pageTurnPreviewStateValue)
  forgetPageTurnPreviewCommitment(batch)

  if (belongsToBatch) {
    if (transactionAttempts >= ReaderPageTurnMaximumCommitTransactionAttempts) {
      this.pageTurnPreviewStateValue = null
      this.pageTurnPreviewBatchStateValue = Object.freeze({
        token: batch.token,
        generation: batch.generation,
        foregroundMutationGeneration: batch.foregroundMutationGeneration,
        status: 'failed',
        cursor: batch.cursor,
        total: batch.total,
        pageIndexes: batch.pageIndexes,
        pageIndex: batch.pageIndex,
        transactionAttempts,
        profileRepairs,
        message: 'Passive raster commitment was invalidated',
      })
      return true
    }
    const generation = ++this.pageTurnPreviewGeneration
    this.pageTurnPreviewStateValue = Object.freeze({
      token: batch.itemToken,
      generation,
      foregroundMutationGeneration: batch.foregroundMutationGeneration,
      status: 'preparing',
      pageIndex: batch.pageIndex,
      transactionAttempts,
      profileRepairs,
    })
    this.pageTurnPreviewBatchStateValue = Object.freeze({
      token: batch.token,
      generation,
      foregroundMutationGeneration: batch.foregroundMutationGeneration,
      status: 'preparing',
      cursor: batch.cursor,
      total: batch.total,
      pageIndexes: batch.pageIndexes,
      pageIndex: batch.pageIndex,
      transactionAttempts,
      profileRepairs,
    })
    void this.preparePageTurnPreviewBatchItem(
      generation,
      batch.token,
      batch.cursor,
      transactionAttempts,
      profileRepairs,
      batch.foregroundMutationGeneration
    )
    return true
  }

  if (transactionAttempts >= ReaderPageTurnMaximumCommitTransactionAttempts) {
    this.pageTurnPreviewStateValue = Object.freeze({
      token: state.token,
      generation: state.generation,
      foregroundMutationGeneration: state.foregroundMutationGeneration,
      status: 'failed',
      pageIndex: state.pageIndex,
      transactionAttempts,
      profileRepairs,
      message: 'Passive preview commitment was invalidated',
    })
    return true
  }
  const generation = ++this.pageTurnPreviewGeneration
  this.pageTurnPreviewStateValue = Object.freeze({
    token: state.token,
    generation,
    foregroundMutationGeneration: state.foregroundMutationGeneration,
    status: 'preparing',
    pageIndex: state.pageIndex,
    transactionAttempts,
    profileRepairs,
  })
  void this.preparePageTurnPreview(
    generation,
    state.token,
    state.pageIndex,
    transactionAttempts,
    profileRepairs,
    state.foregroundMutationGeneration
  )
  return true
}

function pageTurnPreviewState(token = '') {
  const requestedToken = String(token || '')
  let state = this.pageTurnPreviewStateValue
  if (!state || (requestedToken && state.token !== requestedToken)) {
    return Object.freeze({ token: requestedToken, status: 'missing' })
  }
  if (!readerPageTurnPreviewMutationGenerationIsCurrent(
    this,
    state.foregroundMutationGeneration
  )) return Object.freeze({ token: requestedToken, status: 'missing' })
  if (
    state.status === 'ready' &&
    !readerRenderedDestinationCommitOwnerIsValid(state)
  ) {
    this.restartInvalidatedPageTurnPreviewCommitment(state)
    state = this.pageTurnPreviewStateValue
  }
  return state || Object.freeze({ token: requestedToken, status: 'missing' })
}

function clearPageTurnPreviewPresentationReceipt() {
  const cleared = this.pageTurnPreviewPresentationReceiptValue != null
  this.pageTurnPreviewPresentationReceiptValue = null
  return cleared
}

function issuePageTurnPreviewPresentationReceipt(target) {
  if (!readerPageTurnPreviewMutationGenerationIsCurrent(
    this,
    target?.foregroundMutationGeneration
  )) return null
  const receipt = issueReaderPageTurnPresentationReceipt(
    target,
    this.pageTurnPresentationSequence
  )
  this.pageTurnPresentationSequence = receipt.presentationSequence
  this.pageTurnPreviewPresentationReceiptValue = receipt
  return receipt
}

function pageTurnPreviewPresentationReceipt() {
  const receipt = this.pageTurnPreviewPresentationReceiptValue
  const state = this.pageTurnPreviewStateValue
  if (
    state?.status === 'ready' &&
    !readerRenderedDestinationCommitOwnerIsValid(state)
  ) {
    this.restartInvalidatedPageTurnPreviewCommitment(state)
    this.clearPageTurnPreviewPresentationReceipt()
    return null
  }
  if (
    !receipt ||
    !state ||
    state.status !== 'ready' ||
    state.generation !== this.pageTurnPreviewGeneration ||
    !readerPageTurnPreviewMutationGenerationIsCurrent(
      this,
      state.foregroundMutationGeneration
    ) ||
    !this.pageTurnPreviewView ||
    this.pageTurnPreviewExposedToken !== state.token
  ) {
    this.clearPageTurnPreviewPresentationReceipt()
    return null
  }
  const target = {
    scope: ReaderPageTurnPresentationScopePreview,
    token: state.token,
    pageIndex: state.pageIndex,
    previewGeneration: state.generation,
    foregroundMutationGeneration: state.foregroundMutationGeneration,
  }
  if (!readerPageTurnPresentationReceiptMatches(receipt, target)) {
    this.clearPageTurnPreviewPresentationReceipt()
    return null
  }
  return receipt
}

const readerCssColorToArgb = color => {
  const normalized = String(color || '').trim()
  const rgb = /^#[0-9a-f]{6}$/i.test(normalized)
    ? parseInt(normalized.slice(1), 16)
    : /^#[0-9a-f]{3}$/i.test(normalized)
      ? parseInt(normalized.slice(1).split('').map(value => `${value}${value}`).join(''), 16)
      : 0xead9ae
  return (0xff000000 | rgb) >>> 0
}

function pageTurnCaptureGeometry(visualPageOrdinal = null) {
  const viewport = readerViewportSize()
  const pageBox = readerAdaptiveFoliatePageBox(viewport, this.readerSettings)
  const spreadMode = readerSurfaceSpreadMode({
    flowMode: this.readerFlowModeValue,
    width: viewport.width,
    height: viewport.height,
    fixedLayoutSpread: this.view?.isFixedLayout === true
      ? (this.view?.book?.rendition?.spread ?? this.view?.renderer?.spread ?? null)
      : null,
  })
  const layoutProfile = readerPaperLayoutProfile({
    flowMode: this.readerFlowModeValue,
    width: viewport.width,
    height: viewport.height,
    spreadMode,
  })
  const geometry = readerSurfacePageDecorationGeometry({
    settings: this.readerSettings,
    spreadMode,
    foliateGap: pageBox.foliateGap,
    shellCoverVisible: this.shellCoverVisible,
    coverTint: this.shellCoverDominantColor,
    layoutProfile,
    viewport,
    devicePixelRatio: window.devicePixelRatio,
  })
  const percentPixels = (value, axisSize) => {
    const text = String(value || '').trim()
    if (text.endsWith('%')) return Number.parseFloat(text) * axisSize / 100
    return Number.parseFloat(text) || 0
  }
  const pageRect = (role, page) => ({
    role,
    left: percentPixels(page?.left, viewport.width),
    top: 0,
    width: percentPixels(page?.width, viewport.width),
    height: viewport.height,
  })
  // A book with a case kit turns paper-only leaves over the case (navic-reader-binding.js); each
  // page's rects follow its own place in the book.
  const position = this.currentPagePosition
  const ordinal = Number.isFinite(Number(visualPageOrdinal)) && visualPageOrdinal !== null
    ? Number(visualPageOrdinal)
    : Number(position?.pageIndex)
  const count = position?.pageCountSource === 'pagination-profile' ? Number(position?.pageCount) : NaN
  const binding = geometry.backCoverVisible
    ? readerBindingCaptureRects({
      settings: this.readerSettings,
      width: viewport.width,
      height: viewport.height,
      spread: spreadMode === 'spread',
      progress: count > 1 && Number.isFinite(ordinal) ? ordinal / (count - 1) : 0,
      bookPages: count > 1 ? count * (spreadMode === 'spread' ? 2 : 1) : null,
      devicePixelRatio: window.devicePixelRatio,
    })
    : null
  const pages = binding
    ? binding.pages
    : spreadMode === 'spread'
      ? [pageRect('left', geometry.pages.left), pageRect('right', geometry.pages.right)]
      : [pageRect('full', geometry.pages.full)]
  const background = readerPaperPalette(this.readerSettings?.paperStock).background
  const reverseFaceColorArgb = readerCssColorToArgb(background)
  return {
    viewportWidth: viewport.width,
    viewportHeight: viewport.height,
    mode: spreadMode === 'spread' ? 'spread' : 'single',
    pages,
    ...(binding ? { bounds: binding.bounds } : {}),
    reverseFaceColorArgb,
  }
}

function pageTurnRasterDescriptor(pageIndex) {
  const normalizedPageIndex = Math.max(0, Math.floor(Number(pageIndex)))
  const readyState = this.pageTurnPreviewStateValue?.status === 'ready' &&
    this.pageTurnPreviewStateValue.pageIndex === normalizedPageIndex
    ? this.pageTurnPreviewStateValue
    : this.pageTurnPreviewBatchStateValue?.status === 'ready' &&
        this.pageTurnPreviewBatchStateValue.pageIndex === normalizedPageIndex
      ? this.pageTurnPreviewBatchStateValue
      : null
  if (
    readyState &&
    !readerPageTurnPreviewMutationGenerationIsCurrent(
      this,
      readyState.foregroundMutationGeneration
    )
  ) return null
  if (readyState && !readerRenderedDestinationCommitOwnerIsValid(readyState)) {
    this.restartInvalidatedPageTurnPreviewCommitment(readyState)
    return null
  }
  const locator = readerPageLocatorForVisualIndex(this.paginationProfile, normalizedPageIndex)
  if (!locator) return null
  const geometry = this.pageTurnCaptureGeometry(normalizedPageIndex)
  const render = this.paginationProfile?.render || null
  const settings = this.readerSettings || {}
  const layoutState = {
    render,
    mode: geometry.mode,
    pages: geometry.pages,
    viewportWidth: geometry.viewportWidth,
    viewportHeight: geometry.viewportHeight,
  }
  const decorationState = {
    paperStock: settings.paperStock || '',
    paperTextureEnabled: settings.paperTextureEnabled !== false,
    pageEdgesEnabled: settings.pageEdgesEnabled !== false,
    paperStainsEnabled: settings.paperStainsEnabled !== false,
    paperPlan: readerPaperPlanDigest(settings),
    coverBackdropEnabled: settings.coverBackdropEnabled !== false,
    illustrationsDigest: readerIllustrationsDigest(settings),
    livingPlateGrey: readerIllustrationPlacements(settings)
      .filter(placement => placement.livingPlayable === true)
      .map(placement => placement.sceneId)
      .join(','),  // Mirrors readerLivingPlateGreyKey (navic-reader-render-profile.js).
    pageNumberLook: readerPageNumberLookKey(settings),
    // Mirrors ReaderContentRenderRevision (navic-reader-render-profile.js).
    contentRenderRevision: 37,
  }
  return Object.freeze({
    publicationUrl: String(this.publicationUrl || ''),
    paginationFingerprint: String(this.paginationFingerprint || ''),
    layoutFingerprint: stableHash(JSON.stringify(layoutState)),
    decorationFingerprint: stableHash(JSON.stringify(decorationState)),
    viewportWidth: Math.max(1, Math.round(Number(geometry.viewportWidth) || 1)),
    viewportHeight: Math.max(1, Math.round(Number(geometry.viewportHeight) || 1)),
    pageCount: Math.max(1, Math.floor(Number(this.currentPagePosition?.pageCount) || 1)),
    spineIndex: locator.spineIndex,
    href: locator.href,
    chapterPageIndex: locator.chapterPageIndex,
    chapterPageCount: locator.chapterPageCount,
    visualPageOrdinal: locator.pageIndex,
  })
}

// `layout` (from readerAlternateLayout) plans the other orientation: every target is passive (#57).
function pageTurnRasterPreparationPlan(pageIndexOverride = null, layout = null) {
  const geometry = layout ? layout.captureGeometry : this.pageTurnCaptureGeometry()
  const layoutMode = geometry.mode
  const readerDirection = this.effectiveReaderDirection?.() || this.readerDirectionModeValue
  // One raster per page index; in spread mode an index is a whole spread, so adjacent indices
  // are the adjacent spreads.
  const step = 1
  const requestedCenter = Number(pageIndexOverride)
  const pageCount = Math.max(1, Math.floor(Number(
    layout ? layout.profile.pageCount : this.currentPagePosition?.pageCount
  ) || 1))
  const centerPageIndex = Number.isFinite(requestedCenter)
    ? Math.max(0, Math.min(pageCount - 1, Math.floor(requestedCenter)))
    : Math.max(0, Math.min(pageCount - 1, Math.floor(Number(this.currentPagePosition?.pageIndex) || 0)))
  const planProfile = layout ? layout.profile : this.paginationProfile
  const chapters = Array.isArray(planProfile?.chapters)
    ? planProfile.chapters
    : []
  const currentChapterIndex = chapters.findIndex(chapter => {
    const pageStartIndex = Math.max(0, Math.floor(Number(chapter?.pageStartIndex) || 0))
    const chapterPageCount = Math.max(0, Math.floor(Number(chapter?.pageCount) || 0))
    return chapterPageCount > 0 &&
      centerPageIndex >= pageStartIndex &&
      centerPageIndex < pageStartIndex + chapterPageCount
  })
  const targets = []
  const seen = new Set()
  const addTarget = (
    pageIndex,
    priority,
    authority = ReaderPageRasterTargetAuthorityOffscreenPassive
  ) => {
    const normalized = Math.floor(Number(pageIndex))
    if (!Number.isFinite(normalized) || normalized < 0 || normalized >= pageCount || seen.has(normalized)) return
    seen.add(normalized)
    targets.push(Object.freeze({ pageIndex: normalized, priority, authority }))
  }
  const physicalPagesInRange = (start, end, reverse = false) => {
    const pages = []
    const pageStartIndex = Math.max(0, Math.floor(Number(start) || 0))
    const pageEndIndex = Math.min(pageCount, Math.max(pageStartIndex, Math.floor(Number(end) || 0)))
    for (let pageIndex = pageStartIndex; pageIndex < pageEndIndex; pageIndex += 1) {
      if (Math.abs(pageIndex - centerPageIndex) % step === 0) pages.push(pageIndex)
    }
    return reverse ? pages.reverse() : pages
  }
  const chapterPages = chapter => {
    const pageStartIndex = Math.max(0, Math.floor(Number(chapter?.pageStartIndex) || 0))
    const chapterPageCount = Math.max(0, Math.floor(Number(chapter?.pageCount) || 0))
    return physicalPagesInRange(pageStartIndex, pageStartIndex + chapterPageCount)
  }

  addTarget(centerPageIndex, 'current', layout ? ReaderPageRasterTargetAuthorityOffscreenPassive : ReaderPageRasterTargetAuthorityCurrentLive)
  addTarget(centerPageIndex + step, 'next-transition')
  addTarget(centerPageIndex - step, 'previous-transition')
  addTarget(centerPageIndex + step * 2, 'next-lookahead')
  addTarget(centerPageIndex + step * 3, 'next-lookahead')
  addTarget(centerPageIndex + step * 4, 'next-lookahead')
  addTarget(centerPageIndex + step * 5, 'next-lookahead')
  addTarget(centerPageIndex - step * 2, 'previous-lookahead')
  addTarget(centerPageIndex - step * 3, 'previous-lookahead')
  addTarget(centerPageIndex - step * 4, 'previous-lookahead')
  addTarget(centerPageIndex - step * 5, 'previous-lookahead')
  const currentChapter = currentChapterIndex >= 0 ? chapters[currentChapterIndex] : null
  const previousChapter = currentChapterIndex > 0 ? chapters[currentChapterIndex - 1] : null
  const nextChapter = currentChapterIndex >= 0 ? chapters[currentChapterIndex + 1] : null
  if (currentChapterIndex >= 0) {
    chapterPages(currentChapter)
      .forEach(pageIndex => addTarget(pageIndex, 'current-chapter'))
    chapterPages(nextChapter)
      .forEach(pageIndex => addTarget(pageIndex, 'next-chapter'))
    chapterPages(previousChapter).reverse()
      .forEach(pageIndex => addTarget(pageIndex, 'previous-chapter'))
  }
  const chapterStart = chapter => chapter
    ? Math.max(0, Math.floor(Number(chapter.pageStartIndex) || 0))
    : -1
  const chapterCount = chapter => Math.max(0, Math.floor(Number(chapter?.pageCount) || 0))
  return Object.freeze({
    context: Object.freeze({
      centerPageIndex,
      pageCount,
      layoutMode,
      readerDirection,
      step,
      currentChapterIndex,
      currentChapterPageStartIndex: chapterStart(currentChapter),
      currentChapterPageCount: chapterCount(currentChapter),
      previousChapterPageStartIndex: chapterStart(previousChapter),
      previousChapterPageCount: chapterCount(previousChapter),
      nextChapterPageStartIndex: chapterStart(nextChapter),
      nextChapterPageCount: chapterCount(nextChapter),
      chapterRanges: Object.freeze(
        chapters.map(chapter => Object.freeze([chapterStart(chapter), chapterCount(chapter)]))
      ),
    }),
    captureGeometry: geometry,
    targets: Object.freeze(targets),
  })
}

function pageTurnPreviewContext() {
  return Object.freeze({
    pageIndex: Number(this.currentPagePosition?.pageIndex),
    pageCount: Number(this.currentPagePosition?.pageCount),
    layoutMode: this.pageTurnCaptureGeometry().mode,
    previewGeneration: this.pageTurnPreviewGeneration,
    previewState: this.pageTurnPreviewStateValue,
  })
}

function pageTurnTransitionPlan(physicalDirection = '', currentPageIndexOverride = null) {
  const geometry = this.pageTurnCaptureGeometry()
  const readerDirection = this.effectiveReaderDirection?.() || this.readerDirectionModeValue
  const towardLeft = physicalDirection === 'toward-left'
  const logicalDirection = readerDirection === ReaderDirectionRtl
    ? towardLeft ? ReaderLogicalDirectionPrevious : ReaderLogicalDirectionNext
    : towardLeft ? ReaderLogicalDirectionNext : ReaderLogicalDirectionPrevious
  const overridePageIndex = Number(currentPageIndexOverride)
  const currentPageIndex = Number.isFinite(Number(currentPageIndexOverride))
    ? overridePageIndex
    : Number(this.currentPagePosition?.pageIndex)
  return readerPageTurnPlan({
    currentPageIndex: currentPageIndex,
    pageCount: this.currentPagePosition?.pageCount,
    layoutMode: geometry.mode,
    logicalDirection,
    currentPageSide: readerPhysicalPageSide({
      pageIndex: currentPageIndex,
      readerDirection,
    }),
    readerDirection,
  })
}

function beginPageTurnPreviewPreparation(
  token,
  pageIndex,
  foregroundMutationGeneration
) {
  const requestedToken = String(token || '')
  if (!readerPageTurnPreviewMutationGenerationCanBeAdopted(
    this,
    foregroundMutationGeneration
  )) return Object.freeze({ token: requestedToken, status: 'missing' })
  if (this.pageTurnPreviewStateValue || this.pageTurnPreviewBatchStateValue) {
    this.restorePageTurnLiveComposition()
  }
  readerAdoptPageTurnPreviewMutationGeneration(
    this,
    foregroundMutationGeneration
  )
  this.clearPageTurnPreviewPresentationReceipt()
  forgetPageTurnPreviewCommitment(this.pageTurnPreviewStateValue)
  forgetPageTurnPreviewCommitment(this.pageTurnPreviewBatchStateValue)
  this.pageTurnPreviewStateValue = null
  this.pageTurnPreviewBatchStateValue = null
  const generation = ++this.pageTurnPreviewGeneration
  this.pageTurnPreviewStateValue = Object.freeze({
    token: requestedToken,
    generation,
    foregroundMutationGeneration,
    status: 'preparing',
    pageIndex: Number(pageIndex),
    transactionAttempts: 0,
    profileRepairs: 0,
  })
  void this.preparePageTurnPreview(
    generation,
    requestedToken,
    pageIndex,
    0,
    0,
    foregroundMutationGeneration
  )
  return this.pageTurnPreviewStateValue
}

async function preparePageTurnPreview(
  generation,
  token,
  pageIndex,
  initialTransactionAttempts = 0,
  initialProfileRepairs = 0,
  foregroundMutationGeneration = null
) {
  const isCurrent = () =>
    generation === this.pageTurnPreviewGeneration &&
    readerPageTurnPreviewMutationGenerationIsCurrent(
      this,
      foregroundMutationGeneration
    )
  try {
    const previewView = await this.ensurePageTurnPreviewRenderer()
    if (!isCurrent()) return
    if (!previewView) throw new Error('Passive preview renderer is unavailable')
    const commitment = await this.resolvePageTurnPreviewLocator(
      previewView,
      pageIndex,
      'page-turn-preview',
      'Passive preview',
      isCurrent,
      initialTransactionAttempts,
      initialProfileRepairs
    )
    if (!isCurrent()) return
    if (!commitment) return
    if (commitment.status === 'unsupported') {
      this.pageTurnPreviewStateValue = Object.freeze({
        token,
        generation,
        foregroundMutationGeneration,
        status: 'unsupported',
        pageIndex: Number(pageIndex),
        transactionAttempts: commitment.transactionAttempts,
        profileRepairs: commitment.profileRepairs,
      })
      return
    }
    const locator = commitment.locator
    const state = Object.freeze({
      token,
      generation,
      foregroundMutationGeneration,
      status: 'ready',
      pageIndex: locator.pageIndex,
      spineIndex: locator.spineIndex,
      href: locator.href,
      chapterPageIndex: locator.chapterPageIndex,
      chapterPageCount: locator.chapterPageCount,
      transactionAttempts: commitment.transactionAttempts,
      profileRepairs: commitment.profileRepairs,
    })
    if (!readerRememberRenderedDestinationCommit(
      state,
      previewView.renderer,
      commitment.receipt
    )) {
      if (commitment.transactionAttempts < ReaderPageTurnMaximumCommitTransactionAttempts) {
        this.pageTurnPreviewStateValue = Object.freeze({
          token,
          generation,
          foregroundMutationGeneration,
          status: 'preparing',
          pageIndex: Number(pageIndex),
          transactionAttempts: commitment.transactionAttempts,
          profileRepairs: commitment.profileRepairs,
        })
        return this.preparePageTurnPreview(
          generation,
          token,
          pageIndex,
          commitment.transactionAttempts,
          commitment.profileRepairs,
          foregroundMutationGeneration
        )
      }
      throw new Error('Passive preview commitment was invalidated')
    }
    forgetPageTurnPreviewCommitment(this.pageTurnPreviewStateValue)
    this.pageTurnPreviewStateValue = state
    readerTrace('page-turn-preview:ready', readerPageTurnPreviewTraceState(this.pageTurnPreviewStateValue))
  } catch (error) {
    if (!isCurrent()) return
    this.pageTurnPreviewStateValue = Object.freeze({
      token,
      generation,
      foregroundMutationGeneration,
      status: 'failed',
      pageIndex: Number(pageIndex),
      message: error?.message || String(error),
    })
    readerTrace('page-turn-preview:failed', readerPageTurnPreviewTraceState(this.pageTurnPreviewStateValue))
  }
}

function pageTurnPreviewBatchState(token = '') {
  const requestedToken = String(token || '')
  let state = this.pageTurnPreviewBatchStateValue
  if (!state || (requestedToken && state.token !== requestedToken)) {
    return Object.freeze({ token: requestedToken, status: 'missing' })
  }
  if (!readerPageTurnPreviewMutationGenerationIsCurrent(
    this,
    state.foregroundMutationGeneration
  )) return Object.freeze({ token: requestedToken, status: 'missing' })
  if (
    state.status === 'ready' &&
    !readerRenderedDestinationCommitOwnerIsValid(state)
  ) {
    this.restartInvalidatedPageTurnPreviewCommitment(state)
    state = this.pageTurnPreviewBatchStateValue
  }
  return state || Object.freeze({ token: requestedToken, status: 'missing' })
}

function beginPageTurnPreviewBatch(
  token,
  pageIndexes = [],
  foregroundMutationGeneration
) {
  const requestedToken = String(token || '')
  if (!readerPageTurnPreviewMutationGenerationCanBeAdopted(
    this,
    foregroundMutationGeneration
  )) return Object.freeze({ token: requestedToken, status: 'missing' })
  if (this.pageTurnPreviewStateValue || this.pageTurnPreviewBatchStateValue) {
    this.restorePageTurnLiveComposition()
  }
  readerAdoptPageTurnPreviewMutationGeneration(
    this,
    foregroundMutationGeneration
  )
  this.clearPageTurnPreviewPresentationReceipt()
  forgetPageTurnPreviewCommitment(this.pageTurnPreviewStateValue)
  forgetPageTurnPreviewCommitment(this.pageTurnPreviewBatchStateValue)
  this.pageTurnPreviewStateValue = null
  this.pageTurnPreviewBatchStateValue = null
  const requestedPageIndexes = Array.from(new Set(
    (Array.isArray(pageIndexes) ? pageIndexes : [])
      .map(value => Number(value))
      .filter(Number.isFinite)
      .map(value => Math.max(0, Math.floor(value)))
  ))
  const generation = ++this.pageTurnPreviewGeneration
  this.pageTurnPreviewBatchStateValue = Object.freeze({
    token: requestedToken,
    generation,
    foregroundMutationGeneration,
    status: requestedPageIndexes.length ? 'preparing' : 'complete',
    cursor: 0,
    total: requestedPageIndexes.length,
    pageIndexes: requestedPageIndexes,
    transactionAttempts: 0,
    profileRepairs: 0,
  })
  if (requestedPageIndexes.length) {
    void this.preparePageTurnPreviewBatchItem(
      generation,
      requestedToken,
      0,
      0,
      0,
      foregroundMutationGeneration
    )
  }
  return this.pageTurnPreviewBatchStateValue
}

async function preparePageTurnPreviewBatchItem(
  generation,
  token,
  cursor,
  initialTransactionAttempts = 0,
  initialProfileRepairs = 0,
  foregroundMutationGeneration = null
) {
  const isCurrent = () =>
    generation === this.pageTurnPreviewGeneration &&
    readerPageTurnPreviewMutationGenerationIsCurrent(
      this,
      foregroundMutationGeneration
    )
  const state = this.pageTurnPreviewBatchState(token)
  if (
    state.generation !== generation ||
    state.cursor !== cursor ||
    state.foregroundMutationGeneration !== foregroundMutationGeneration ||
    !isCurrent()
  ) return
  const pageIndex = state.pageIndexes[cursor]
  try {
    const previewView = await this.ensurePageTurnPreviewRenderer()
    if (!isCurrent()) return
    if (!previewView) throw new Error('Passive raster renderer is unavailable')
    const commitment = await this.resolvePageTurnPreviewLocator(
      previewView,
      pageIndex,
      'page-turn-raster-batch',
      'Passive raster',
      isCurrent,
      initialTransactionAttempts,
      initialProfileRepairs
    )
    if (!isCurrent()) return
    if (!commitment) return
    if (commitment.status === 'unsupported') {
      this.pageTurnPreviewStateValue = null
      this.pageTurnPreviewBatchStateValue = Object.freeze({
        token,
        generation,
        foregroundMutationGeneration,
        status: 'cancelled',
        cursor,
        total: state.total,
        pageIndexes: state.pageIndexes,
        transactionAttempts: commitment.transactionAttempts,
        profileRepairs: commitment.profileRepairs,
      })
      return
    }
    const locator = commitment.locator
    const itemToken = `${token}:${generation}:${cursor}:${locator.pageIndex}`
    const identity = Object.freeze({
      token: itemToken,
      generation,
      foregroundMutationGeneration,
      status: 'ready',
      pageIndex: locator.pageIndex,
      visualPageOrdinal: locator.pageIndex,
      spineIndex: locator.spineIndex,
      href: locator.href,
      chapterPageIndex: locator.chapterPageIndex,
      chapterPageCount: locator.chapterPageCount,
      transactionAttempts: commitment.transactionAttempts,
      profileRepairs: commitment.profileRepairs,
    })
    const batchState = Object.freeze({
      ...state,
      ...identity,
      token,
      itemToken,
      cursor,
    })
    const identityRemembered = readerRememberRenderedDestinationCommit(
      identity,
      previewView.renderer,
      commitment.receipt
    )
    const batchRemembered = identityRemembered && readerRememberRenderedDestinationCommit(
      batchState,
      previewView.renderer,
      commitment.receipt
    )
    if (!batchRemembered) {
      forgetPageTurnPreviewCommitment(identity)
      forgetPageTurnPreviewCommitment(batchState)
      if (commitment.transactionAttempts < ReaderPageTurnMaximumCommitTransactionAttempts) {
        this.pageTurnPreviewBatchStateValue = Object.freeze({
          token,
          generation,
          foregroundMutationGeneration,
          status: 'preparing',
          cursor,
          total: state.total,
          pageIndexes: state.pageIndexes,
          transactionAttempts: commitment.transactionAttempts,
          profileRepairs: commitment.profileRepairs,
        })
        return this.preparePageTurnPreviewBatchItem(
          generation,
          token,
          cursor,
          commitment.transactionAttempts,
          commitment.profileRepairs,
          foregroundMutationGeneration
        )
      }
      throw new Error('Passive raster commitment was invalidated')
    }
    forgetPageTurnPreviewCommitment(this.pageTurnPreviewStateValue)
    forgetPageTurnPreviewCommitment(this.pageTurnPreviewBatchStateValue)
    this.pageTurnPreviewStateValue = identity
    this.pageTurnPreviewBatchStateValue = batchState
    readerTrace('page-turn-raster-batch:ready', readerPageTurnPreviewTraceState(this.pageTurnPreviewBatchStateValue))
  } catch (error) {
    if (!isCurrent()) return
    forgetPageTurnPreviewCommitment(this.pageTurnPreviewStateValue)
    forgetPageTurnPreviewCommitment(this.pageTurnPreviewBatchStateValue)
    this.pageTurnPreviewStateValue = null
    this.pageTurnPreviewBatchStateValue = Object.freeze({
      ...state,
      status: 'failed',
      pageIndex,
      paginationReady: this.isCompletePaginationProfile?.(this.paginationProfile) === true,
      message: error?.message || String(error),
    })
    readerTrace('page-turn-raster-batch:failed', readerPageTurnPreviewTraceState(this.pageTurnPreviewBatchStateValue))
  }
}

function advancePageTurnPreviewBatch(
  token,
  pageIndex,
  foregroundMutationGeneration
) {
  const state = this.pageTurnPreviewBatchState(token)
  const completedPageIndex = Math.max(0, Math.floor(Number(pageIndex)))
  if (
    state.status !== 'ready' ||
    state.pageIndex !== completedPageIndex ||
    state.foregroundMutationGeneration !== foregroundMutationGeneration ||
    !readerPageTurnPreviewMutationGenerationIsCurrent(
      this,
      foregroundMutationGeneration
    )
  ) return state
  this.clearPageTurnPreviewPresentationReceipt()
  forgetPageTurnPreviewCommitment(this.pageTurnPreviewStateValue)
  forgetPageTurnPreviewCommitment(state)
  const nextCursor = state.cursor + 1
  if (nextCursor >= state.total) {
    this.pageTurnPreviewBatchStateValue = Object.freeze({
      token: state.token,
      generation: state.generation,
      foregroundMutationGeneration: state.foregroundMutationGeneration,
      status: 'complete',
      cursor: nextCursor,
      total: state.total,
      pageIndexes: state.pageIndexes,
    })
  } else {
    this.pageTurnPreviewBatchStateValue = Object.freeze({
      token: state.token,
      generation: state.generation,
      foregroundMutationGeneration: state.foregroundMutationGeneration,
      status: 'preparing',
      cursor: nextCursor,
      total: state.total,
      pageIndexes: state.pageIndexes,
    })
    void this.preparePageTurnPreviewBatchItem(
      state.generation,
      state.token,
      nextCursor,
      0,
      0,
      state.foregroundMutationGeneration
    )
  }
  return this.pageTurnPreviewBatchStateValue
}

function cancelPageTurnPreviewBatch(
  token = '',
  foregroundMutationGeneration = null
) {
  const state = this.pageTurnPreviewBatchState(token)
  if (
    state.status === 'missing' ||
    state.foregroundMutationGeneration !== foregroundMutationGeneration ||
    !readerPageTurnPreviewMutationGenerationIsCurrent(
      this,
      foregroundMutationGeneration
    )
  ) return false
  const generation = ++this.pageTurnPreviewGeneration
  this.restorePageTurnLiveComposition()
  forgetPageTurnPreviewCommitment(this.pageTurnPreviewStateValue)
  forgetPageTurnPreviewCommitment(this.pageTurnPreviewBatchStateValue)
  this.pageTurnPreviewStateValue = null
  this.pageTurnPreviewBatchStateValue = Object.freeze({
    token: state.token,
    generation,
    foregroundMutationGeneration,
    status: 'cancelled',
    cursor: state.cursor ?? 0,
    total: state.total ?? 0,
    pageIndexes: state.pageIndexes ?? [],
  })
  readerTrace('page-turn-raster-batch:cancelled', readerPageTurnPreviewTraceState(this.pageTurnPreviewBatchStateValue))
  return true
}

function exposePageTurnPreviewFinal(
  token = '',
  foregroundMutationGeneration = null
) {
  const state = this.pageTurnPreviewState(token)
  const previewView = this.pageTurnPreviewView
  if (
    state.status !== 'ready' ||
    state.foregroundMutationGeneration !== foregroundMutationGeneration ||
    !readerPageTurnPreviewMutationGenerationIsCurrent(
      this,
      foregroundMutationGeneration
    ) ||
    !previewView ||
    !this.view
  ) return false
  this.pageTurnPreviewLiveVisibility = this.view.style.getPropertyValue('visibility')
  this.pageTurnPreviewLiveOpacity = this.view.style.getPropertyValue('opacity')
  this.pageTurnPreviewLivePagePosition = this.currentPagePosition
  this.pageTurnPreviewDecorationPageIndex = state.pageIndex
  const previewPagePosition = Object.freeze({
    ...(this.currentPagePosition || {}),
    pageIndex: state.pageIndex,
  })
  this.updateReaderPageNumberLayer(previewPagePosition)
  this.renderSurfacePaperTextureLayers()
  setStylesImportant(this.view, {
    visibility: 'hidden',
    opacity: '0',
  })
  const { width, height } = this.pageDragPreviewDimensions()
  setStylesImportant(previewView, {
    position: 'fixed',
    inset: '0px',
    display: 'block',
    width: `${width}px`,
    'min-width': `${width}px`,
    height: `${height}px`,
    'min-height': `${height}px`,
    overflow: 'hidden',
    visibility: 'visible',
    opacity: '1',
    'pointer-events': 'none',
    'z-index': '1',
  })
  this.pageTurnPreviewExposedToken = state.token
  this.pageTurnPreviewExposedMutationGeneration =
    state.foregroundMutationGeneration
  this.clearPageTurnLivePresentationReceipt()
  readerTrace('page-turn-preview:exposed', readerPageTurnPreviewTraceState(state))
  return true
}

function confirmPageTurnPreviewPresentation(
  token = '',
  foregroundMutationGeneration = null
) {
  const state = this.pageTurnPreviewState(token)
  const previewView = this.pageTurnPreviewView
  if (
    state.status !== 'ready' ||
    !previewView ||
    !this.view ||
    state.foregroundMutationGeneration !== foregroundMutationGeneration ||
    this.pageTurnPreviewExposedMutationGeneration !==
      foregroundMutationGeneration ||
    !readerPageTurnPreviewMutationGenerationIsCurrent(
      this,
      foregroundMutationGeneration
    ) ||
    this.pageTurnPreviewExposedToken !== state.token
  ) return false
  const previewStyle = window.getComputedStyle(previewView)
  const liveStyle = window.getComputedStyle(this.view)
  if (
    previewStyle.display === 'none' ||
    previewStyle.visibility !== 'visible' ||
    Number.parseFloat(previewStyle.opacity || '0') <= 0 ||
    liveStyle.visibility !== 'hidden' ||
    Number.parseFloat(liveStyle.opacity || '1') > 0
  ) return false
  this.issuePageTurnPreviewPresentationReceipt({
    scope: ReaderPageTurnPresentationScopePreview,
    token: state.token,
    pageIndex: state.pageIndex,
    previewGeneration: state.generation,
    foregroundMutationGeneration: state.foregroundMutationGeneration,
  })
  readerTrace('page-turn-preview:confirmed', readerPageTurnPreviewTraceState(state))
  return true
}

function restorePageTurnLiveComposition(
  token = '',
  foregroundMutationGeneration = null
) {
  const requestedToken = String(token || '')
  const restoringExposedPreview = Boolean(this.pageTurnPreviewExposedToken)
  const expectedMutationGeneration = restoringExposedPreview
    ? this.pageTurnPreviewExposedMutationGeneration
    : this.pageTurnPreviewStateValue?.foregroundMutationGeneration ??
      this.pageTurnPreviewBatchStateValue?.foregroundMutationGeneration
  const requestedMutationGeneration = foregroundMutationGeneration ??
    expectedMutationGeneration
  if (
    !readerPageTurnPreviewMutationGenerationIsCurrent(
      this,
      requestedMutationGeneration
    ) ||
    (
      expectedMutationGeneration != null &&
      requestedMutationGeneration !== expectedMutationGeneration
    )
  ) return false
  if (
    requestedToken &&
    this.pageTurnPreviewExposedToken &&
    requestedToken !== this.pageTurnPreviewExposedToken
  ) return false
  const previewView = this.pageTurnPreviewView
  if (previewView) {
    setStylesImportant(previewView, {
      visibility: 'hidden',
      opacity: '0',
      'pointer-events': 'none',
      'z-index': '-1',
    })
  }
  const retainedLivePositionIsCurrent = restoringExposedPreview &&
    this.pageTurnLivePresentationTargetMatchesCurrent(
      this.pageTurnLivePresentationTargetValue
    )
  const restoredLivePagePosition = retainedLivePositionIsCurrent
    ? this.currentPagePosition
    : this.pageTurnPreviewLivePagePosition
  if (restoredLivePagePosition) {
    this.updateReaderPageNumberLayer(restoredLivePagePosition)
  }
  if (this.view) {
    if (this.pageTurnPreviewLiveVisibility) {
      this.view.style.setProperty('visibility', this.pageTurnPreviewLiveVisibility, 'important')
    } else {
      this.view.style.removeProperty('visibility')
    }
    if (this.pageTurnPreviewLiveOpacity) {
      this.view.style.setProperty('opacity', this.pageTurnPreviewLiveOpacity, 'important')
    } else {
      this.view.style.removeProperty('opacity')
    }
  }
  this.pageTurnPreviewLiveVisibility = ''
  this.pageTurnPreviewLiveOpacity = ''
  this.pageTurnPreviewExposedToken = ''
  this.pageTurnPreviewExposedMutationGeneration = null
  this.clearPageTurnPreviewPresentationReceipt()
  this.pageTurnPreviewLivePagePosition = null
  this.pageTurnPreviewDecorationPageIndex = null
  this.renderSurfacePaperTextureLayers()
  if (restoringExposedPreview) this.restorePageTurnLivePresentationReceipt()
  readerTrace('page-turn-preview:restored', {
    restoredExposedPreview: restoringExposedPreview,
  })
  return true
}

function refreshPageTurnPreviewPresentation(
  settings = this.readerSettings
) {
  this.pageTurnPreviewGeneration += 1
  this.restorePageTurnLiveComposition()
  this.clearPageTurnPreviewPresentationReceipt()
  this.clearPageTurnLivePresentationTarget()
  forgetPageTurnPreviewCommitment(this.pageTurnPreviewStateValue)
  forgetPageTurnPreviewCommitment(this.pageTurnPreviewBatchStateValue)
  this.pageTurnPreviewStateValue = null
  this.pageTurnPreviewBatchStateValue = null
  const previewView = this.pageTurnPreviewView
  const contents = previewView?.renderer?.getContents?.() || []
  for (const content of contents) {
    this.applyDocumentTheme(content.doc, settings, content.index)
  }
  readerTrace('page-turn-preview:presentation-refreshed', {
    generation: this.pageTurnPreviewGeneration,
  })
}

function destroyPageTurnPreviewRenderer(reason = 'destroy') {
  this.pageTurnPreviewGeneration += 1
  this.restorePageTurnLiveComposition()
  this.clearPageTurnPreviewPresentationReceipt()
  this.clearPageTurnLivePresentationTarget()
  forgetPageTurnPreviewCommitment(this.pageTurnPreviewStateValue)
  forgetPageTurnPreviewCommitment(this.pageTurnPreviewBatchStateValue)
  const previewView = this.pageTurnPreviewView
  this.pageTurnPreviewView = null
  this.pageTurnPreviewPublicationUrl = ''
  this.pageTurnPreviewStateValue = null
  this.pageTurnPreviewBatchStateValue = null
  if (previewView) {
    previewView.close?.()
    previewView.remove?.()
  }
  readerTrace('page-turn-preview:destroyed', { reason })
}

export const NavicReaderPageTurnPreviewMethods = {
  ensurePageTurnPreviewRenderer,
  resolvePageTurnPreviewLocator,
  beginPageTurnPreviewPreparation,
  preparePageTurnPreview,
  pageTurnCaptureGeometry,
  pageTurnRasterDescriptor,
  pageTurnRasterPreparationPlan,
  beginPageTurnPreviewBatch,
  preparePageTurnPreviewBatchItem,
  pageTurnPreviewBatchState,
  restartInvalidatedPageTurnPreviewCommitment,
  advancePageTurnPreviewBatch,
  cancelPageTurnPreviewBatch,
  pageTurnPreviewState,
  clearPageTurnPreviewPresentationReceipt,
  issuePageTurnPreviewPresentationReceipt,
  pageTurnPreviewPresentationReceipt,
  pageTurnPreviewContext,
  pageTurnTransitionPlan,
  exposePageTurnPreviewFinal,
  confirmPageTurnPreviewPresentation,
  restorePageTurnLiveComposition,
  refreshPageTurnPreviewPresentation,
  destroyPageTurnPreviewRenderer,
}
