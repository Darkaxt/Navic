// Paints a page's Bindery paper plan (Task 7d) into two canvases, as the approved lab draws it
// (docs/superpowers/prototypes/reader-paper-styles/index.html), split around the text:
// - `under` (a multiply layer): the liquids and marks, the burn's scorch and the wear's hinge shade.
//   Multiply commutes, so multiplying them over the text gives the lab's "under the text" result.
// - `over` (a normal layer above the text): wear with the burn's scorch, the char rim, all of it kept
//   to the surviving sheet M (the page minus the wear, liquid and burn cuts); where the sheet is cut
//   away, the leaves below (their own paper, wear, cuts and burn, darker per step, fanned outwards)
//   over the charred board or the gap, with the sheet's shadow cast on them.
//   A cased book (a binding kit) lies on its open case instead: where the wear or burn cut the page
//   away the case itself shows (a masked copy of it, placeCaseWindow), with the sheet's shadow on it;
//   only the inner cuts show the leaf right below.
// Templates are decoded once per page size and kept by URL under a byte budget (Bindery's texture
// memory note). The lab's pixel sizes (blur, shadow) are scaled from its 300 px page.
import { ReaderPaperCanvasContext, normalizePaperStock } from './navic-reader-paper-effects.js'
import { drawReaderPaperLeaf, loadReaderPaperStockTexture } from './navic-reader-paper-stock.js'
import {
  PlanBelowFan,
  PlanBelowGap,
  PlanBelowShade,
  PlanBurnBoard,
  readerPlanPageMirrored,
  readerPlanPageUrls,
} from './navic-reader-paper-plan.js'

const LabPageWidth = 300
// Leaves below show only in cut strips, darkened: half resolution (Bindery: "at reduced size").
const PlanLeafScale = 0.5
const PlanTemplateBudgetBytes = 128 * 1024 * 1024

export const ReaderPaperPlanCanvasAttribute = 'data-navic-paper-plan-canvas'
export const ReaderPaperPlanStateAttribute = 'data-navic-paper-plan-state'
export const ReaderPaperPlanKeyAttribute = 'data-navic-paper-plan-key'

const canvasOf = (width, height) => {
  const canvas = document.createElement('canvas')
  canvas.width = Math.max(1, Math.round(width))
  canvas.height = Math.max(1, Math.round(height))
  return canvas
}

// --- Decoded images -------------------------------------------------------------------------

const sourceImages = new Map()
const loadSource = url => {
  let entry = sourceImages.get(url)
  if (!entry) {
    entry = new Promise(resolve => {
      const image = new Image()
      image.decoding = 'async'
      image.onload = () => resolve(image)
      image.onerror = () => resolve(null)
      image.src = url
    })
    sourceImages.set(url, entry)
  }
  return entry
}

// Page-sized templates: url|fit|WxH -> canvas, least recently used first.
const templates = new Map()
let templateBytes = 0
const rememberTemplate = (key, canvas) => {
  templates.set(key, canvas)
  templateBytes += canvas.width * canvas.height * 4
  for (const [old, cached] of templates) {
    if (templateBytes <= PlanTemplateBudgetBytes) break
    templates.delete(old)
    templateBytes -= cached.width * cached.height * 4
  }
}

/**
 * A full-page template at W x H: `stretch` fills the page (wear, burn, rim, cuts, board), `cover`
 * covers it centred at the template's aspect (liquids and their cuts). Null when it failed.
 */
const pageTemplate = async (url, fit, width, height) => {
  const key = `${url}|${fit}|${width}x${height}`
  const cached = templates.get(key)
  if (cached) {
    templates.delete(key)
    templates.set(key, cached)
    return cached
  }
  const image = await loadSource(url)
  if (!image) return null
  const iw = image.naturalWidth || image.width
  const ih = image.naturalHeight || image.height
  if (!(iw > 0) || !(ih > 0)) return null
  const canvas = canvasOf(width, height)
  const ctx = canvas.getContext('2d', ReaderPaperCanvasContext)
  if (fit === 'cover') {
    const scale = Math.max(width / iw, height / ih)
    ctx.drawImage(image, (width - iw * scale) / 2, (height - ih * scale) / 2, iw * scale, ih * scale)
  } else {
    ctx.drawImage(image, 0, 0, width, height)
  }
  // The full-size decode is not kept: only marks (small) stay as images.
  sourceImages.delete(url)
  if (!templates.has(key)) rememberTemplate(key, canvas)
  return canvas
}

// --- Drawing --------------------------------------------------------------------------------

// The plan's frame: mirrored on a left-hand page, flipped vertically on flipY, about the page.
const framed = (ctx, width, height, mirrored, flipY, draw) => {
  ctx.save()
  ctx.translate(width / 2, height / 2)
  ctx.scale(mirrored ? -1 : 1, flipY ? -1 : 1)
  ctx.translate(-width / 2, -height / 2)
  draw()
  ctx.restore()
}

const drawLiquidsAndMarks = async (ctx, page, width, height, mirrored) => {
  const unit = width / LabPageWidth
  for (const mark of page.marks) {
    if (mark.liquid) {
      const template = await pageTemplate(mark.url, 'cover', width, height)
      if (!template) continue
      ctx.save()
      ctx.globalCompositeOperation = 'multiply'
      ctx.globalAlpha = mark.opacity
      if (mark.blur > 0) ctx.filter = `blur(${(mark.blur * unit).toFixed(2)}px)`
      framed(ctx, width, height, mirrored, mark.flipY, () => ctx.drawImage(template, 0, 0, width, height))
      ctx.restore()
      continue
    }
    const image = await loadSource(mark.url)
    const iw = image?.naturalWidth || image?.width
    const ih = image?.naturalHeight || image?.height
    if (!(iw > 0) || !(ih > 0) || !(mark.width > 0)) continue
    const w = mark.width * width
    const h = w * ih / iw
    ctx.save()
    ctx.globalCompositeOperation = 'multiply'
    ctx.globalAlpha = mark.opacity
    if (mark.blur > 0) ctx.filter = `blur(${(mark.blur * unit).toFixed(2)}px)`
    ctx.translate((mirrored ? 1 - mark.x : mark.x) * width, mark.y * height)
    if (mirrored) ctx.scale(-1, 1)
    ctx.rotate(mark.rotation * Math.PI / 180)
    ctx.drawImage(image, -w / 2, -h / 2, w, h)
    ctx.restore()
  }
}

const drawBurnScorch = async (ctx, burn, width, height, mirrored) => {
  const template = burn ? await pageTemplate(burn.url, 'stretch', width, height) : null
  if (!template) return
  ctx.save()
  ctx.globalCompositeOperation = 'multiply'
  ctx.globalAlpha = burn.alpha
  framed(ctx, width, height, mirrored, burn.flipY, () => ctx.drawImage(template, 0, 0, width, height))
  ctx.restore()
}

// The spine edge is sewn into the binding: the wear cut deckles the head, tail and fore-edge only,
// so the two pages of a spread meet at the gutter. Fully kept within PlanSpineBound of the page
// width from the spine; from there to PlanSpineFade the head and tail tears grow back to their full
// depth (taperSpine), their edges crisp: a faded cut left see-through paper over the case.
export const PlanSpineBound = 0.03
export const PlanSpineFade = 0.12
// The wear toning is drawn this much (of the page width) past the spine, so its own deckled outline
// and rim fall off the page: otherwise a pale, untoned strip shows down the gutter.
export const PlanSpineWearReach = 0.04
// The hinge: a narrow neutral multiply shade at the spine, so the fold is the paper's own colour, a
// little darker, on every stock (a tinted shade reads as a colour band on cool papers).
export const PlanSpineShade = 0.025
const shadeSpine = (ctx, width, height, mirrored) => {
  const spineX = mirrored ? width : 0
  const gradient = ctx.createLinearGradient(spineX, 0, spineX + (mirrored ? -1 : 1) * PlanSpineShade * width, 0)
  gradient.addColorStop(0, 'rgb(215,215,215)')
  gradient.addColorStop(1, 'rgb(255,255,255)')
  ctx.save()
  ctx.globalCompositeOperation = 'multiply'
  ctx.fillStyle = gradient
  ctx.fillRect(0, 0, width, height)
  ctx.restore()
}
// How far (share of the page height) the head and tail tears are pushed off the page at the spine
// bound (quadratic toward PlanSpineFade): a typical tear curves off the edge over ~3% of the width.
export const PlanSpineTaperReach = 0.04
// Narrow columns (canvas px) for the taper: each is one vertical stretch, so the tears' depth steps
// by less than a device pixel between columns.
const PlanSpineTaperColumn = 2

// The wear cut (`cut`, page space) tapered along the spine. The recto's spine is its left edge; a
// mirrored (left-hand) page's is its right edge. Each column between PlanSpineBound and PlanSpineFade
// is stretched about the page's middle so its head and tail tears slide off the page (shallower
// toward the spine, edges crisp); within PlanSpineBound nothing is cut.
const taperSpine = (cut, width, height, mirrored) => {
  const out = canvasOf(width, height)
  const octx = out.getContext('2d', ReaderPaperCanvasContext)
  const bound = PlanSpineBound * width
  const fade = PlanSpineFade * width
  // The untouched part beyond the fade.
  const keepX = mirrored ? 0 : fade
  octx.drawImage(cut, keepX, 0, width - fade, height, keepX, 0, width - fade, height)
  for (let d = bound; d < fade; d += PlanSpineTaperColumn) {
    const w = Math.min(PlanSpineTaperColumn, fade - d)
    const x = mirrored ? width - d - w : d
    const g = (d + w / 2 - bound) / (fade - bound)
    const stretch = 1 + 2 * PlanSpineTaperReach * (1 - g) * (1 - g)
    const h = height * stretch
    octx.drawImage(cut, x, 0, w, height, x, (height - h) / 2, w, h)
  }
  return out
}
const spineBoundCut = (template, width, height, mirrored, flipY) => {
  const layer = canvasOf(width, height)
  const lctx = layer.getContext('2d', ReaderPaperCanvasContext)
  framed(lctx, width, height, mirrored, flipY, () => lctx.drawImage(template, 0, 0, width, height))
  return taperSpine(layer, width, height, mirrored)
}

// Cuts out of ctx (destination-out): the wear cut, the liquid cuts (flipped on alternate leaves
// below: the same water reached the block's edge) and the burn cut.
const cutOut = async (ctx, { wear, burn, cuts }, width, height, mirrored, flipCuts = false) => {
  // inFrame: the template is in plan space (mirrored and flipped here); otherwise in page space.
  const apply = (template, flipY, inFrame = true) => {
    if (!template) return
    ctx.save()
    ctx.globalAlpha = 1
    ctx.filter = 'none'
    ctx.globalCompositeOperation = 'destination-out'
    if (inFrame) framed(ctx, width, height, mirrored, flipY, () => ctx.drawImage(template, 0, 0, width, height))
    else ctx.drawImage(template, 0, 0, width, height)
    ctx.restore()
  }
  if (wear?.cut) {
    const template = await pageTemplate(wear.cut, 'stretch', width, height)
    if (template) apply(spineBoundCut(template, width, height, mirrored, wear.flipY), false, false)
  }
  for (const cut of cuts) apply(await pageTemplate(cut.url, 'cover', width, height), cut.flipY !== flipCuts)
  if (burn?.cut) apply(await pageTemplate(burn.cut, 'stretch', width, height), burn.flipY)
}

// The sheet's own wear, scorched where the page burned, then the char rim, on ctx.
// `shade`: the hinge shade multiplies over opaque paper only (a leaf below). On the transparent
// `over` canvas a multiply fill paints its own colour: opaque white over the text. There the shade
// goes in the `under` (multiply) layer instead.
const drawWearAndRim = async (ctx, wear, burn, width, height, mirrored, shade = true) => {
  const wearTemplate = wear ? await pageTemplate(wear.url, 'stretch', width, height) : null
  if (wearTemplate) {
    const layer = canvasOf(ctx.canvas.width, ctx.canvas.height)
    const lctx = layer.getContext('2d', ReaderPaperCanvasContext)
    // The wear toning reaches the spine: clearing it left a pale untoned strip down the gutter. In
    // plan space the spine is x = 0, so the template starts PlanSpineWearReach before it.
    const reach = PlanSpineWearReach * width
    framed(lctx, width, height, mirrored, wear.flipY, () => lctx.drawImage(wearTemplate, -reach, 0, width + reach, height))
    const burnTemplate = burn ? await pageTemplate(burn.url, 'stretch', width, height) : null
    if (burnTemplate) {
      // Multiply the scorch into the wear only: scorch over white, multiplied, kept to the wear.
      const scorch = canvasOf(width, height)
      const sctx = scorch.getContext('2d', ReaderPaperCanvasContext)
      sctx.fillStyle = '#fff'
      sctx.fillRect(0, 0, width, height)
      sctx.globalAlpha = burn.alpha
      framed(sctx, width, height, mirrored, burn.flipY, () => sctx.drawImage(burnTemplate, 0, 0, width, height))
      const scorched = canvasOf(width, height)
      const tctx = scorched.getContext('2d', ReaderPaperCanvasContext)
      tctx.drawImage(layer, 0, 0)
      tctx.globalCompositeOperation = 'multiply'
      tctx.drawImage(scorch, 0, 0)
      tctx.globalCompositeOperation = 'destination-in'
      tctx.drawImage(layer, 0, 0)
      ctx.drawImage(scorched, 0, 0, width, height)
    } else {
      ctx.drawImage(layer, 0, 0, width, height)
    }
  }
  const rim = burn?.rim ? await pageTemplate(burn.rim, 'stretch', width, height) : null
  if (rim) framed(ctx, width, height, mirrored, burn.flipY, () => ctx.drawImage(rim, 0, 0, width, height))
  if (wear && shade) shadeSpine(ctx, width, height, mirrored)
}

/**
 * A leaf's face, uncut: its paper (stock and plan texture), its wear toning, scorch and char rim,
 * on `canvas` at its size. Shared by the leaves below a cut page and the case's page blocks.
 */
export const drawReaderPlanLeafFace = async (canvas, { page, paper = '', wear = null, burn = null }, stock, mirrored) => {
  const { width, height } = canvas
  drawReaderPaperLeaf(canvas, {
    stock,
    key: `plan|${page}`,
    width,
    height,
    texture: paper ? await loadReaderPaperStockTexture(paper) : null,
  })
  const ctx = canvas.getContext('2d', ReaderPaperCanvasContext)
  await drawWearAndRim(ctx, wear, burn, width, height, mirrored)
  await drawBurnScorch(ctx, burn, width, height, mirrored)
  if (burn?.rim) {
    const rim = await pageTemplate(burn.rim, 'stretch', width, height)
    if (rim) framed(ctx, width, height, mirrored, burn.flipY, () => ctx.drawImage(rim, 0, 0, width, height))
  }
  return canvas
}

// Leaves below: url|page|k|parts|size -> composited leaf (paper, wear, cuts, burn, shade).
const leaves = new Map()
const LeafCacheSize = 18
const leafCanvas = async (leaf, page, stock, rtl, width, height) => {
  const key = JSON.stringify([leaf, page.cuts, stock, rtl, width, height])
  const cached = leaves.get(key)
  if (cached) return cached
  const mirrored = readerPlanPageMirrored(leaf.page, rtl)
  const canvas = await drawReaderPlanLeafFace(canvasOf(width, height), leaf, stock, mirrored)
  const ctx = canvas.getContext('2d', ReaderPaperCanvasContext)
  await cutOut(ctx, { wear: leaf.wear, burn: leaf.burn, cuts: page.cuts }, width, height, mirrored, (leaf.k & 1) === 1)
  ctx.globalCompositeOperation = 'source-atop'
  ctx.fillStyle = `rgba(0,0,0,${PlanBelowShade * leaf.k})`
  ctx.fillRect(0, 0, width, height)
  leaves.set(key, canvas)
  if (leaves.size > LeafCacheSize) leaves.delete(leaves.keys().next().value)
  return canvas
}

// What the cuts reveal, drawn into the cleared pixels of ctx (destination-over).
// `cased`: the page lies on its case (owner: no square under the page, no dark lines at the head):
// no stage fill, no board, no fanned leaves; the leaf right below shows in the inner cuts only.
const drawBelow = async (ctx, page, sheet, stock, rtl, width, height, mirrored, belowText = null, cased = false) => {
  const below = canvasOf(width, height)
  const bctx = below.getContext('2d', ReaderPaperCanvasContext)
  if (!cased) {
    bctx.fillStyle = page.burn ? PlanBurnBoard : PlanBelowGap
    bctx.fillRect(0, 0, width, height)
    const board = page.burn?.board ? await pageTemplate(page.burn.board, 'stretch', width, height) : null
    if (board) framed(bctx, width, height, mirrored, false, () => bctx.drawImage(board, 0, 0, width, height))
  }
  // Each leaf lies a little further out towards the fore-edge and the tail than the one above it.
  const fore = mirrored ? -1 : 1
  const fan = cased ? 0 : PlanBelowFan * width
  const leafWidth = Math.max(1, Math.round(width * PlanLeafScale))
  const leafHeight = Math.max(1, Math.round(height * PlanLeafScale))
  // The book's first and last leaves have no leaves below, only the pastedown on the board: a
  // plain leaf, so their border wear does not open onto the dark stage as a black line.
  const pastedown = page.burn ? [] : [{ page: -1, k: 1, wear: null, burn: null, paper: '' }]
  const stack = cased
    ? (page.cuts.length ? page.below.filter(leaf => leaf.k === 1) : [])
    : (page.below.length ? page.below : pastedown)
  for (const leaf of stack) {
    const canvas = await leafCanvas(leaf, page, stock, rtl, leafWidth, leafHeight)
    // The leaf right under the page carries its real text (owner: a cut shows the content
    // underneath), printed on that leaf only, at full resolution.
    const text = leaf.k === 1 && belowText ? await belowText(width, height) : null
    let drawn = canvas
    if (text) {
      drawn = canvasOf(width, height)
      const dctx = drawn.getContext('2d', ReaderPaperCanvasContext)
      dctx.drawImage(canvas, 0, 0, width, height)
      dctx.globalCompositeOperation = 'source-atop'
      dctx.drawImage(text, 0, 0)
    }
    bctx.drawImage(drawn, fore * fan * leaf.k, 0.6 * fan * leaf.k, width, height)
  }
  if (cased && stack.length) {
    // Keep the leaf to the inner cuts: under the worn or burnt border lies the case.
    const kept = canvasOf(width, height)
    const kctx = kept.getContext('2d', ReaderPaperCanvasContext)
    kctx.fillStyle = '#000'
    kctx.fillRect(0, 0, width, height)
    await cutOut(kctx, { wear: null, burn: null, cuts: page.cuts }, width, height, mirrored)
    bctx.save()
    bctx.globalCompositeOperation = 'destination-out'
    bctx.drawImage(kept, 0, 0)
    bctx.restore()
  }
  // The sheet's soft shadow on them (light from the head-left). A cased page lies flat on its block
  // and leaves its worn or burnt border transparent (owner): what lies under it (the block's leaves,
  // or the board at the book's ends) shows as it is.
  if (!cased) {
    const unit = width / LabPageWidth
    const shadow = canvasOf(width, height)
    const shctx = shadow.getContext('2d', ReaderPaperCanvasContext)
    shctx.filter = `blur(${(1.2 * unit).toFixed(2)}px)`
    shctx.drawImage(sheet, 0.8 * unit, 1 * unit, width, height)
    shctx.filter = 'none'
    shctx.globalCompositeOperation = 'source-in'
    shctx.fillStyle = 'rgba(0,0,0,0.45)'
    shctx.fillRect(0, 0, width, height)
    bctx.globalCompositeOperation = 'source-atop'
    bctx.drawImage(shadow, 0, 0)
  }
  // Only where the sheet is gone.
  bctx.globalCompositeOperation = 'destination-out'
  bctx.drawImage(sheet, 0, 0)
  ctx.save()
  ctx.globalCompositeOperation = 'destination-over'
  ctx.drawImage(below, 0, 0, width, height)
  ctx.restore()
}

// The case shows through a cased page's cuts at this share of the page's resolution (its edge lies
// under the wear rim).
const CaseMaskScale = 0.5

/** Opaque where the sheet is cut away, at CaseMaskScale, as a PNG data URL. */
const caseMaskOf = (sheet, width, height) => {
  const mask = canvasOf(width * CaseMaskScale, height * CaseMaskScale)
  const mctx = mask.getContext('2d', ReaderPaperCanvasContext)
  mctx.fillStyle = '#000'
  mctx.fillRect(0, 0, mask.width, mask.height)
  mctx.globalCompositeOperation = 'destination-out'
  mctx.drawImage(sheet, 0, 0, mask.width, mask.height)
  return mask.toDataURL('image/png')
}

/**
 * Paints `kind` ('under' or 'over') of a plan page into canvas (CSS pixel sized). `cased`: the page
 * lies on its case; `onCaseMask` then receives where the case shows through (caseMaskOf).
 */
export const drawReaderPaperPlan = async (canvas, kind, page, { stock, rtl = false, belowText = null, cased = false, onCaseMask = null }) => {
  const width = canvas.width
  const height = canvas.height
  const ctx = canvas.getContext('2d', ReaderPaperCanvasContext)
  ctx.setTransform(1, 0, 0, 1, 0, 0)
  ctx.clearRect(0, 0, width, height)
  const mirrored = readerPlanPageMirrored(page.page, rtl)
  if (kind === 'under') {
    await drawLiquidsAndMarks(ctx, page, width, height, mirrored)
    await drawBurnScorch(ctx, page.burn, width, height, mirrored)
    if (page.wear) shadeSpine(ctx, width, height, mirrored)
    return canvas
  }
  // The surviving sheet: the page minus every cut.
  const sheet = canvasOf(width, height)
  const shctx = sheet.getContext('2d', ReaderPaperCanvasContext)
  shctx.fillStyle = '#000'
  shctx.fillRect(0, 0, width, height)
  await cutOut(shctx, page, width, height, mirrored)
  await drawWearAndRim(ctx, page.wear, page.burn, width, height, mirrored, false)
  ctx.save()
  ctx.globalCompositeOperation = 'destination-in'
  ctx.drawImage(sheet, 0, 0)
  ctx.restore()
  if (page.below.length || page.wear?.cut || page.burn?.cut || page.cuts.length) {
    await drawBelow(ctx, page, sheet, stock, rtl, width, height, mirrored, belowText, cased)
    if (cased && onCaseMask && (page.wear?.cut || page.burn?.cut || page.cuts.length)) onCaseMask(caseMaskOf(sheet, width, height))
  }
  return canvas
}

/**
 * One leaf of the case's page block (navic-reader-binding-block.js): opaque where the leaf survives
 * its wear and burn cuts, at width x height, its corners rounded by `radius`.
 */
export const readerPaperLeafSheet = async ({ wear = null, burn = null }, width, height, mirrored, radius = 0) => {
  const sheet = canvasOf(width, height)
  const ctx = sheet.getContext('2d', ReaderPaperCanvasContext)
  ctx.fillStyle = '#000'
  if (radius > 0 && typeof ctx.roundRect === 'function') {
    ctx.beginPath()
    ctx.roundRect(0, 0, sheet.width, sheet.height, radius)
    ctx.fill()
  } else {
    ctx.fillRect(0, 0, sheet.width, sheet.height)
  }
  await cutOut(ctx, { wear, burn, cuts: [] }, sheet.width, sheet.height, mirrored)
  return sheet
}

// --- Cut masks for the page curl ----------------------------------------------------------------

// Owner: the cut regions are transparent while the leaf curls (the page underneath shows). The curl
// asks for a page's surviving sheet; the first call starts the paint, later calls return it.
const cutMasks = new Map()
const CutMaskCacheSize = 16

/**
 * Page's cut mask at width x height: { state: 'ready', png } (opaque where the sheet survives,
 * transparent in the cuts), { state: 'pending' } while it paints, or { state: 'none' } when the
 * page has no cuts.
 */
export const requestReaderPaperCutMask = (page, { rtl = false, width, height }) => {
  if (!page || (!page.wear?.cut && !page.burn?.cut && !page.cuts.length)) return { state: 'none' }
  const w = Math.max(1, Math.round(width))
  const h = Math.max(1, Math.round(height))
  const key = JSON.stringify([page.page, page.wear, page.burn, page.cuts, !!rtl, w, h])
  let entry = cutMasks.get(key)
  if (!entry) {
    entry = { state: 'pending' }
    cutMasks.set(key, entry)
    if (cutMasks.size > CutMaskCacheSize) cutMasks.delete(cutMasks.keys().next().value)
    const sheet = canvasOf(w, h)
    const ctx = sheet.getContext('2d', ReaderPaperCanvasContext)
    ctx.fillStyle = '#000'
    ctx.fillRect(0, 0, w, h)
    cutOut(ctx, page, w, h, readerPlanPageMirrored(page.page, rtl))
      .then(() => {
        entry.png = sheet.toDataURL('image/png')
        entry.state = 'ready'
      })
      .catch(() => { entry.state = 'none' })
  }
  return entry.state === 'ready' ? { state: 'ready', png: entry.png } : { state: entry.state }
}

// --- Painted images handed to the page ------------------------------------------------------

// A big painted image (the case's page blocks, ~3.6 MB as a PNG data: URL) goes to the page as a
// blob: URL. A data: URL in a style is serialized and parsed again on every raster's decoration
// proof (#89: ~15 s of a cold open). Blob URLs are local to one document, so proofs and
// fingerprints name the image by its stable identity instead (readerStablePaintedUrls).
const paintedUrls = new Map()
const PaintedUrlPattern = /blob:[^"')\s]+/g

// The PNG encoder worker (navic-reader-png-worker.js), started on first use; null where workers,
// OffscreenCanvas or ImageBitmap are missing or the worker failed, and the page encodes itself.
let pngWorker
const pngJobs = new Map()
let pngJobId = 0
const pngEncoder = () => {
  if (pngWorker !== undefined) return pngWorker
  pngWorker = null
  if (typeof Worker !== 'function' || typeof OffscreenCanvas !== 'function' || typeof createImageBitmap !== 'function') return null
  try {
    pngWorker = new Worker(new URL('./navic-reader-png-worker.js', import.meta.url))
  } catch {
    return null
  }
  pngWorker.onmessage = ({ data }) => {
    const job = pngJobs.get(data.id)
    pngJobs.delete(data.id)
    job?.(data.blob || null)
  }
  pngWorker.onerror = () => {
    pngWorker?.terminate()
    pngWorker = null
    for (const job of pngJobs.values()) job(null)
    pngJobs.clear()
  }
  return pngWorker
}

const encodeInWorker = async canvas => {
  const worker = pngEncoder()
  if (!worker) return null
  try {
    const bitmap = await createImageBitmap(canvas)
    const id = ++pngJobId
    return await new Promise(resolve => {
      pngJobs.set(id, resolve)
      worker.postMessage({ id, bitmap }, [bitmap])
    })
  } catch {
    return null
  }
}

/** The canvas as a PNG blob: URL known by `identity` (a data: URL where blobs are unavailable). */
export const readerPaintedImageUrl = async (canvas, identity) => {
  const canBlob = typeof URL.createObjectURL === 'function'
  const blob = canBlob
    ? (await encodeInWorker(canvas)) ||
      (typeof canvas.toBlob === 'function' ? await new Promise(resolve => canvas.toBlob(resolve, 'image/png')) : null)
    : null
  if (!blob) return canvas.toDataURL('image/png')
  const url = URL.createObjectURL(blob)
  paintedUrls.set(url, String(identity))
  return url
}

/** Frees a URL from readerPaintedImageUrl once nothing shows it. */
export const releaseReaderPaintedImageUrl = url => {
  if (url && paintedUrls.delete(url)) URL.revokeObjectURL(url)
}

/** Text with each painted blob: URL replaced by its identity, the same in every document. */
export const readerStablePaintedUrls = text => {
  const value = String(text ?? '')
  return paintedUrls.size && value.includes('blob:')
    ? value.replace(PaintedUrlPattern, url => paintedUrls.has(url) ? `navic-painted:${paintedUrls.get(url)}` : url)
    : value
}

// --- Artwork canvases -----------------------------------------------------------------------

// Paints in flight, so a page raster waits for them instead of capturing a half-painted page.
const pendingPaints = new Set()
export const ReaderPaperPlanWaitMillis = 6000

/** Resolves once the plan paints started so far have finished (at most ReaderPaperPlanWaitMillis). */
export const readerPaperPlanPaintsSettled = async () => {
  if (!pendingPaints.size) return true
  let timer
  const settled = await Promise.race([
    Promise.all(Array.from(pendingPaints)).then(() => true),
    new Promise(resolve => { timer = setTimeout(() => resolve(false), ReaderPaperPlanWaitMillis) }),
  ])
  clearTimeout(timer)
  return settled
}

/** Makes page rasters wait for another paint of the page's paper (the case's page blocks). */
export const trackReaderPaperPlanPaint = promise => {
  const tracked = Promise.resolve(promise).catch(() => {}).then(() => { pendingPaints.delete(tracked) })
  pendingPaints.add(tracked)
  return tracked
}

/** True while a plan canvas in root is still painting. */
export const readerPaperPlanPending = (root = document) =>
  !!root.querySelector?.(`canvas[${ReaderPaperPlanStateAttribute}="pending"]`)

const setState = (canvas, state, signature) => {
  canvas.setAttribute(ReaderPaperPlanStateAttribute, state)
  // The raster decoration proof reads className, not data attributes.
  canvas.className = `navic-paper-plan ${state} ${signature}`
}

const painted = new Map()
const PaintedCacheSize = 12
const rememberPainted = (signature, canvas) => {
  painted.delete(signature)
  painted.set(signature, canvas)
  for (const [key, cached] of painted) {
    if (painted.size <= PaintedCacheSize) break
    if (!cached.isConnected) painted.delete(key)
  }
}

const placeCanvas = (artwork, canvas) => {
  canvas.setAttribute(ReaderPaperPlanCanvasAttribute, 'true')
  canvas.setAttribute('aria-hidden', 'true')
  for (const [name, value] of Object.entries({
    position: 'absolute', left: '0px', top: '0px', width: '100%', height: '100%', display: 'block', 'pointer-events': 'none',
  })) canvas.style.setProperty(name, value, 'important')
  const current = artwork.querySelector?.(`[${ReaderPaperPlanCanvasAttribute}]`)
  if (current === canvas) return
  if (current) current.replaceWith(canvas)
  else artwork.append(canvas)
}

export const ReaderPaperPlanCaseAttribute = 'data-navic-paper-plan-case'

/**
 * Lays `caseCopy()` (the case, placed for this page) under the plan canvas in `artwork`, masked to
 * the page's cuts (`mask`, a caseMaskOf URL); removes it when there is no mask or no case.
 */
const placeCaseWindow = (artwork, mask, caseCopy) => {
  const current = artwork.querySelector?.(`[${ReaderPaperPlanCaseAttribute}]`)
  const copy = mask && caseCopy ? caseCopy() : null
  if (!copy) {
    current?.remove?.()
    return
  }
  const view = current || document.createElement('div')
  view.setAttribute(ReaderPaperPlanCaseAttribute, 'true')
  view.setAttribute('aria-hidden', 'true')
  const image = `url("${mask}")`
  for (const [name, value] of Object.entries({
    position: 'absolute', left: '0px', top: '0px', width: '100%', height: '100%', overflow: 'hidden', 'pointer-events': 'none',
    '-webkit-mask-size': '100% 100%', 'mask-size': '100% 100%', '-webkit-mask-repeat': 'no-repeat', 'mask-repeat': 'no-repeat',
  })) view.style.setProperty(name, value, 'important')
  if (view.navicCaseMask !== mask) {
    view.navicCaseMask = mask
    view.style.setProperty('-webkit-mask-image', image, 'important')
    view.style.setProperty('mask-image', image, 'important')
  }
  view.replaceChildren(copy)
  if (artwork.firstChild !== view) artwork.prepend(view)
}

/** A stable short signature of what a plan canvas shows. */
export const readerPaperPlanSignature = (kind, page, { stock, rtl, planId, width, height, belowKey = '', cased = false }) => {
  const text = JSON.stringify([kind, planId || '', normalizePaperStock(stock), !!rtl, width, height, page, belowKey, !!cased])
  let hash = 2166136261
  for (let i = 0; i < text.length; i++) {
    hash ^= text.charCodeAt(i)
    hash = Math.imul(hash, 16777619) >>> 0
  }
  return `p${page.page}-${hash.toString(16)}`
}

/**
 * Puts a plan page's `kind` canvas into `artwork` (width/height in CSS pixels), painting it once;
 * a page that comes back reuses its pixels. Removes the canvas when the page draws nothing.
 * `caseCopy` (a cased book's `over` page): returns a copy of the case placed for this page, shown
 * through the page's cuts.
 */
export const paintReaderPaperPlanArtwork = (artwork, kind, page, { stock, rtl = false, planId = '', width, height, belowText = null, belowKey = '', caseCopy = null }) => {
  if (!artwork) return null
  const current = artwork.querySelector?.(`[${ReaderPaperPlanCanvasAttribute}]`)
  const drawsNothing = !page || (kind === 'under'
    ? !page.marks.length && !page.burn && !page.wear
    : !page.wear && !page.burn && !page.cuts.length)
  if (drawsNothing) {
    current?.remove?.()
    placeCaseWindow(artwork, null, null)
    return null
  }
  const cased = kind === 'over' && !!caseCopy
  const w = Math.max(1, Math.round(width))
  const h = Math.max(1, Math.round(height))
  const signature = readerPaperPlanSignature(kind, page, { stock, rtl, planId, width: w, height: h, belowKey, cased })
  if (current?.getAttribute(ReaderPaperPlanKeyAttribute) === signature) {
    // The case under the page changes with progress (its blocks): refresh the copy.
    if (current.getAttribute(ReaderPaperPlanStateAttribute) === 'ready') placeCaseWindow(artwork, current.navicCaseMask, caseCopy)
    return current
  }
  let canvas = painted.get(signature)
  if (canvas) {
    if (canvas.isConnected) {
      const copy = canvasOf(canvas.width, canvas.height)
      copy.getContext('2d', ReaderPaperCanvasContext).drawImage(canvas, 0, 0)
      copy.setAttribute(ReaderPaperPlanKeyAttribute, signature)
      setState(copy, 'ready', signature)
      copy.navicCaseMask = canvas.navicCaseMask
      canvas = copy
    } else {
      rememberPainted(signature, canvas)
    }
    placeCanvas(artwork, canvas)
    placeCaseWindow(artwork, canvas.navicCaseMask, caseCopy)
    return canvas
  }
  canvas = canvasOf(w, h)
  canvas.setAttribute(ReaderPaperPlanKeyAttribute, signature)
  setState(canvas, 'pending', signature)
  placeCanvas(artwork, canvas)
  placeCaseWindow(artwork, null, null)
  // Paint off screen, then show the finished page in one step.
  const work = canvasOf(w, h)
  const onCaseMask = cased ? mask => { canvas.navicCaseMask = mask } : null
  const paint = drawReaderPaperPlan(work, kind, page, { stock, rtl, belowText, cased, onCaseMask })
    .then(() => {
      const ctx = canvas.getContext('2d', ReaderPaperCanvasContext)
      ctx.clearRect(0, 0, w, h)
      ctx.drawImage(work, 0, 0)
      if (canvas.parentNode === artwork) placeCaseWindow(artwork, canvas.navicCaseMask, caseCopy)
    })
    .catch(() => {})
    .then(() => {
      setState(canvas, 'ready', signature)
      rememberPainted(signature, canvas)
      pendingPaints.delete(paint)
    })
  pendingPaints.add(paint)
  return canvas
}

/** Starts decoding a plan page's templates early (the next pages). */
export const preloadReaderPaperPlanPage = page => {
  for (const url of readerPlanPageUrls(page)) void loadSource(url)
}
