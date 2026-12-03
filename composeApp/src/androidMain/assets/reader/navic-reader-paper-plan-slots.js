// Which Bindery paper-plan page each texture slot (and each curling leaf) shows.
import { ReaderDirectionRtl } from './navic-reader-settings-core.js'
import { readerPaperPlan, readerPlanPage, readerPlanPagePosition, readerPlanPaperUrl } from './navic-reader-paper-plan.js'
import { preloadReaderPaperPlanPage, requestReaderPaperCutMask } from './navic-reader-paper-plan-paint.js'
import { setReaderPaperStockPool } from './navic-reader-paper-stock.js'

export const readerSlotPages = slot => slot.spreadPages?.length
  ? slot.spreadPages
  : [{ page: 'full', key: slot.key, variant: slot.variant, planPage: slot.planPage, planPaperUrl: slot.planPaperUrl, showThrough: slot.showThrough }]

export const ReaderPaperPlanSlotOffsets = Object.freeze({ previous: -1, current: 0, next: 1 })

/**
 * The Bindery plan (7d) for each texture slot page: `planPage` (readerPlanPage) and `planPaperUrl`.
 * Only a book-wide position (the pagination profile) places a plan page; otherwise slots are kept.
 */
export const readerPaperPlanTextureSlots = (textureSlots, { settings, pagePosition, spreadMode, rtl = false }) => {
  const plan = readerPaperPlan(settings)
  if (!plan || pagePosition?.pageCountSource !== 'pagination-profile') return textureSlots
  setReaderPaperStockPool(plan.papers)
  const base = Math.floor(Number(pagePosition.pageIndex))
  const switches = { stains: settings?.paperStainsEnabled !== false, edges: settings?.pageEdgesEnabled !== false }
  const planFor = (offset, page) => {
    const position = readerPlanPagePosition({
      ordinal: base + offset,
      count: pagePosition.pageCount,
      spread: spreadMode === 'spread',
      page,
      rtl,
    })
    if (!position) return { planPage: null, planPaperUrl: '' }
    const planPage = readerPlanPage(plan, position.page, position.count, switches)
    if (planPage) preloadReaderPaperPlanPage(planPage)
    return { planPage, planPaperUrl: readerPlanPaperUrl(plan, position.page) }
  }
  return (textureSlots || []).map(slot => {
    const offset = ReaderPaperPlanSlotOffsets[slot?.slot]
    if (offset == null) return slot
    if (slot.spreadPages?.length) {
      return { ...slot, spreadPages: slot.spreadPages.map(page => ({ ...page, ...planFor(offset, page.page) })) }
    }
    return { ...slot, ...planFor(offset, 'full') }
  })
}

/**
 * The cut mask (requestReaderPaperCutMask) of the page in leaf `role` ('left'/'right'/'full') of
 * visual ordinal `ordinal`, for the page curl; { state: 'none' } without a plan or cuts.
 */
export const readerPaperCutMaskFor = ({ settings, pagePosition, spreadMode, rtl = false }, ordinal, role, width, height) => {
  const plan = readerPaperPlan(settings)
  if (!plan || pagePosition?.pageCountSource !== 'pagination-profile') return { state: 'none' }
  const position = readerPlanPagePosition({
    ordinal,
    count: pagePosition.pageCount,
    spread: spreadMode === 'spread',
    page: role,
    rtl,
  })
  if (!position) return { state: 'none' }
  const switches = { stains: settings?.paperStainsEnabled !== false, edges: settings?.pageEdgesEnabled !== false }
  const page = readerPlanPage(plan, position.page, position.count, switches)
  return requestReaderPaperCutMask(page, { rtl, width, height })
}

export const readerPaperPlanSlotsDraw = textureSlots =>
  (textureSlots || []).some(slot => readerSlotPages(slot || {}).some(page => page?.planPage))

/** readerPaperCutMaskFor for the live reader runtime (the page curl's bridge call). */
export const readerRuntimePaperCutMask = (runtime, ordinal, role, width, height) => readerPaperCutMaskFor({
  settings: runtime.readerSettings,
  pagePosition: runtime.surfacePaperPagePosition || runtime.currentPagePosition,
  spreadMode: runtime.surfaceSpreadMode,
  rtl: (runtime.effectiveReaderDirection?.() || runtime.readerDirectionModeValue) === ReaderDirectionRtl,
}, Number(ordinal), String(role), Number(width), Number(height))
