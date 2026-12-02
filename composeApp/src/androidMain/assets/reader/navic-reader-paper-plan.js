// Bindery paper plan v5 (Task 7d): which liquids, wear, burn and leaves below each page shows.
// The geometry follows the approved lab (docs/superpowers/prototypes/reader-paper-styles/index.html:
// drawPlan, drawLeafBurn, drawLeafWear, drawBelow) and Bindery's docs/paper-plan.md. DOM-free.
//
// Pages: p is the book-wide physical page (0-based) and N the book's page count in the current layout.
// A page's side follows readerPhysicalPageSide: left-to-right, page 0 sits on the left (the cover is
// the right-hand page before it); right-to-left, page 0 sits on the right. The plan is authored as a
// recto (spine on the left): a left-hand page is its mirror. Leaf n is a right-hand page and the
// left-hand page on its back, so p belongs to leaf floor((p + 1) / 2). The leaves under a page lie on
// its own side of the spine: p + 2, p + 4, ... under odd pages, p - 2, ... under even ones, either way.
import { paperHash } from './navic-reader-paper-effects.js'

export const ReaderPaperPlanVersion = 5
export const PlanBelowDepth = 3
export const PlanBelowFan = 0.006
export const PlanBurnBoard = '#2b2019'
// What shows where every leaf below is cut away too (the lab's stage).
export const PlanBelowGap = '#15171a'
export const PlanBelowShade = 0.14

export const readerPaperPlan = settings => {
  const plan = settings?.paperPlan
  return plan && typeof plan === 'object' && Number(plan.version) === ReaderPaperPlanVersion ? plan : null
}

/** A short digest of the drawn plan, for raster fingerprints (a new plan retires cached pages). */
export const readerPaperPlanDigest = settings => {
  const plan = readerPaperPlan(settings)
  return plan ? paperHash(JSON.stringify(plan)).toString(16) : ''
}

export const readerPlanPageSide = (p, rtl = false) => ((p % 2 === 0) !== rtl ? 'left' : 'right')
export const readerPlanPageMirrored = (p, rtl = false) => readerPlanPageSide(p, rtl) === 'left'
export const readerPlanLeaf = p => Math.floor((p + 1) / 2)
export const readerPlanPageOf = (at, count) => Math.min(count - 1, Math.max(0, Math.floor(Number(at) * count)))

/**
 * The physical page and page count for a reader position. `ordinal` and `count` count spreads in a
 * spread layout; `page` is 'left', 'right' or 'full'. Null when the position is not book-wide.
 */
export const readerPlanPagePosition = ({ ordinal, count, spread = false, page = 'full', rtl = false }) => {
  const index = Math.floor(Number(ordinal))
  const total = Math.floor(Number(count))
  if (!Number.isSafeInteger(index) || index < 0 || !Number.isSafeInteger(total) || total <= 0) return null
  if (!spread) return { page: index, count: total }
  const first = index * 2
  const second = page === 'right' ? !rtl : rtl
  return { page: first + (second ? 1 : 0), count: total * 2 }
}

const effectOf = (plan, name) => (plan?.effects || []).find(effect => effect?.name === name) || null
const hasJitter = page => 'dx' in page || 'dy' in page || 'rotation' in page

/**
 * The liquid and mark episodes painted on page p (multiplied under the text in the lab's order),
 * plus the liquid cuts every page of those episodes trims, for the enabled effect names.
 */
export const readerPlanPageMarks = (plan, p, count, effects) => {
  const marks = []
  const cuts = []
  for (const effect of plan?.effects || []) {
    if (!effects.has(effect?.name)) continue
    for (const episode of effect.episodes || []) {
      const k = p - readerPlanPageOf(episode.at, count)
      const page = Array.isArray(episode.pages) ? episode.pages[k] : null
      if (k < 0 || !page) continue
      const reprint = k > 0 && hasJitter(page)
      const liquid = reprint ? null : episode.liquid || null
      const flipY = !!liquid?.flipY
      if (liquid?.cut) cuts.push({ url: liquid.cut, flipY })
      const url = liquid ? liquid.file : episode.file
      if (!url) continue
      marks.push({
        effect: effect.name,
        url,
        liquid: !!liquid,
        flipY,
        opacity: Number(page.opacity) || 0,
        // Soak-through softens through the leaf; fingertip re-prints stay sharp.
        blur: k > 0 && !hasJitter(page) ? Math.min(3, 0.8 * k) : 0,
        x: Number(episode.x) + (Number(page.dx) || 0),
        y: Number(episode.y) + (Number(page.dy) || 0),
        width: Number(episode.width) || 0,
        rotation: (Number(episode.rotation) || 0) + (Number(page.rotation) || 0),
      })
    }
  }
  return { marks, cuts }
}

/** Leaf p's wear: the variant's layer and cut URLs and its vertical flip, or null. */
export const readerPlanWear = (plan, p) => {
  const wear = effectOf(plan, 'wear')?.wear
  const leaves = wear?.leaves || []
  if (!leaves.length) return null
  const leaf = leaves[readerPlanLeaf(p) % leaves.length]
  const variant = wear.variants?.[leaf?.variant]
  if (!variant?.file) return null
  return { url: variant.file, cut: variant.cut || null, flipY: !!leaf.flipY }
}

/** Linear interpolation through the burn's book-position curve. */
export const readerPlanBurnCurve = (points, at) => {
  const sorted = [...(points || [])].sort((a, b) => a.at - b.at)
  if (!sorted.length) return 1
  if (at <= sorted[0].at) return sorted[0].value
  for (let i = 1; i < sorted.length; i++) {
    const a = sorted[i - 1]
    const b = sorted[i]
    if (at <= b.at) return a.value + (b.value - a.value) * ((at - a.at) / Math.max(1e-6, b.at - a.at))
  }
  return sorted[sorted.length - 1].value
}

/** Leaf p's burn: overlay, rim and cut URLs, flip and the overlay's alpha, or null. */
export const readerPlanBurn = (plan, p, count) => {
  const burn = effectOf(plan, 'soot')?.burn
  const leaves = burn?.leaves || []
  if (!leaves.length) return null
  const leaf = leaves[readerPlanLeaf(p) % leaves.length]
  const variant = burn.variants?.[leaf?.variant]
  if (!variant?.file) return null
  return {
    url: variant.file,
    rim: variant.rim || null,
    cut: variant.cut || null,
    flipY: !!leaf.flipY,
    alpha: Math.min(1, (Number(leaf.intensity) || 1) * readerPlanBurnCurve(burn.intensity, p / count)),
    board: burn.board || null,
  }
}

/** The leaves under page p, deepest first: their pages and depth k (3..1). */
export const readerPlanBelowPages = (p, count) => {
  const step = p % 2 === 1 ? 2 : -2
  const pages = []
  for (let k = PlanBelowDepth; k >= 1; k--) {
    const page = p + step * k
    if (page >= 0 && page < count) pages.push({ page, k })
  }
  return pages
}

/** The plan's stock paper for page p (the lab's pick), or ''. */
export const readerPlanPaperUrl = (plan, p) => {
  const papers = Array.isArray(plan?.papers) ? plan.papers.filter(Boolean) : []
  return papers.length ? papers[paperHash(`v|${p}`) % papers.length] : ''
}

/**
 * Everything page p draws from the plan, for the enabled switches: `stains` (liquids and marks)
 * and `edges` (wear and burn). Null when the page draws nothing.
 */
export const readerPlanPage = (plan, p, count, { stains = true, edges = true } = {}) => {
  if (!plan || !Number.isSafeInteger(p) || p < 0 || !(count > 0) || p >= count) return null
  const effects = new Set()
  if (stains) for (const name of ['blood', 'water', 'ink', 'soot']) effects.add(name)
  const { marks, cuts } = readerPlanPageMarks(plan, p, count, effects)
  const wear = edges ? readerPlanWear(plan, p) : null
  const burn = edges ? readerPlanBurn(plan, p, count) : null
  if (!marks.length && !cuts.length && !wear && !burn) return null
  const below = wear || burn || cuts.length
    ? readerPlanBelowPages(p, count).map(({ page, k }) => ({
      page,
      k,
      wear: wear ? readerPlanWear(plan, page) : null,
      burn: burn ? readerPlanBurn(plan, page, count) : null,
      paper: readerPlanPaperUrl(plan, page),
    }))
    : []
  return { page: p, count, marks, cuts, wear, burn, below }
}

/** The URLs a page's plan draws (to decode them before painting). */
export const readerPlanPageUrls = page => {
  if (!page) return []
  const urls = new Set()
  for (const mark of page.marks) urls.add(mark.url)
  for (const cut of page.cuts) urls.add(cut.url)
  for (const part of [page.wear, page.burn, ...page.below.flatMap(leaf => [leaf.wear, leaf.burn])]) {
    if (!part) continue
    urls.add(part.url)
    if (part.cut) urls.add(part.cut)
    if (part.rim) urls.add(part.rim)
  }
  if (page.burn?.board) urls.add(page.burn.board)
  return Array.from(urls).filter(Boolean)
}
