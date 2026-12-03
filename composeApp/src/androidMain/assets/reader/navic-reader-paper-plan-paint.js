// Paints a page's Bindery paper plan (Task 7d) into two canvases, as the approved lab draws it
// (docs/superpowers/prototypes/reader-paper-styles/index.html), split around the text:
// - `under` (a multiply layer): the liquids and marks, the burn's scorch and the wear's hinge shade.
//   Multiply commutes, so multiplying them over the text gives the lab's "under the text" result.
// - `over` (a normal layer above the text): wear with the burn's scorch, the char rim, all of it kept
//   to the surviving sheet M (the page minus the wear, liquid and burn cuts); where the sheet is cut
//   away, the leaves below (their own paper, wear, cuts and burn, darker per step, fanned outwards)
//   over the charred board or the gap, with the sheet's shadow cast on them.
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
// width from the spine, fading back to the template's cut by PlanSpineFade (long enough that the
// head and tail deckle resumes without a step).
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
// Clears lctx (page space) along the spine. The recto's spine is its left edge; a mirrored
// (left-hand) page's is its right edge.
const clearSpine = (lctx, width, height, mirrored) => {
  const spineX = mirrored ? width : 0
  const towards = mirrored ? -1 : 1
  const gradient = lctx.createLinearGradient(spineX, 0, spineX + towards * PlanSpineFade * width, 0)
  gradient.addColorStop(0, 'rgba(0,0,0,1)')
  gradient.addColorStop(PlanSpineBound / PlanSpineFade, 'rgba(0,0,0,1)')
  gradient.addColorStop(1, 'rgba(0,0,0,0)')
  lctx.save()
  lctx.globalCompositeOperation = 'destination-out'
  lctx.fillStyle = gradient
  lctx.fillRect(0, 0, width, height)
  lctx.restore()
}
const spineBoundCut = (template, width, height, mirrored, flipY) => {
  const layer = canvasOf(width, height)
  const lctx = layer.getContext('2d', ReaderPaperCanvasContext)
  framed(lctx, width, height, mirrored, flipY, () => lctx.drawImage(template, 0, 0, width, height))
  clearSpine(lctx, width, height, mirrored)
  return layer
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

// Leaves below: url|page|k|parts|size -> composited leaf (paper, wear, cuts, burn, shade).
const leaves = new Map()
const LeafCacheSize = 18
const leafCanvas = async (leaf, page, stock, rtl, width, height) => {
  const key = JSON.stringify([leaf, page.cuts, stock, rtl, width, height])
  const cached = leaves.get(key)
  if (cached) return cached
  const mirrored = readerPlanPageMirrored(leaf.page, rtl)
  const canvas = canvasOf(width, height)
  drawReaderPaperLeaf(canvas, {
    stock,
    key: `plan|${leaf.page}`,
    width,
    height,
    texture: leaf.paper ? await loadReaderPaperStockTexture(leaf.paper) : null,
  })
  const ctx = canvas.getContext('2d', ReaderPaperCanvasContext)
  await drawWearAndRim(ctx, leaf.wear, leaf.burn, width, height, mirrored)
  await drawBurnScorch(ctx, leaf.burn, width, height, mirrored)
  if (leaf.burn?.rim) {
    const rim = await pageTemplate(leaf.burn.rim, 'stretch', width, height)
    if (rim) framed(ctx, width, height, mirrored, leaf.burn.flipY, () => ctx.drawImage(rim, 0, 0, width, height))
  }
  await cutOut(ctx, { wear: leaf.wear, burn: leaf.burn, cuts: page.cuts }, width, height, mirrored, (leaf.k & 1) === 1)
  ctx.globalCompositeOperation = 'source-atop'
  ctx.fillStyle = `rgba(0,0,0,${PlanBelowShade * leaf.k})`
  ctx.fillRect(0, 0, width, height)
  leaves.set(key, canvas)
  if (leaves.size > LeafCacheSize) leaves.delete(leaves.keys().next().value)
  return canvas
}

// What the cuts reveal, drawn into the cleared pixels of ctx (destination-over).
const drawBelow = async (ctx, page, sheet, stock, rtl, width, height, mirrored) => {
  const below = canvasOf(width, height)
  const bctx = below.getContext('2d', ReaderPaperCanvasContext)
  bctx.fillStyle = page.burn ? PlanBurnBoard : PlanBelowGap
  bctx.fillRect(0, 0, width, height)
  const board = page.burn?.board ? await pageTemplate(page.burn.board, 'stretch', width, height) : null
  if (board) framed(bctx, width, height, mirrored, false, () => bctx.drawImage(board, 0, 0, width, height))
  // Each leaf lies a little further out towards the fore-edge and the tail than the one above it.
  const fore = mirrored ? -1 : 1
  const fan = PlanBelowFan * width
  const leafWidth = Math.max(1, Math.round(width * PlanLeafScale))
  const leafHeight = Math.max(1, Math.round(height * PlanLeafScale))
  // The book's first and last leaves have no leaves below, only the pastedown on the board: a
  // plain leaf, so their border wear does not open onto the dark stage as a black line.
  const pastedown = page.burn ? [] : [{ page: -1, k: 1, wear: null, burn: null, paper: '' }]
  for (const leaf of page.below.length ? page.below : pastedown) {
    const canvas = await leafCanvas(leaf, page, stock, rtl, leafWidth, leafHeight)
    bctx.drawImage(canvas, fore * fan * leaf.k, 0.6 * fan * leaf.k, width, height)
  }
  // The sheet's soft shadow on them (light from the head-left).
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
  // Only where the sheet is gone.
  bctx.globalCompositeOperation = 'destination-out'
  bctx.drawImage(sheet, 0, 0)
  ctx.save()
  ctx.globalCompositeOperation = 'destination-over'
  ctx.drawImage(below, 0, 0, width, height)
  ctx.restore()
}

/** Paints `kind` ('under' or 'over') of a plan page into canvas (CSS pixel sized). */
export const drawReaderPaperPlan = async (canvas, kind, page, { stock, rtl = false }) => {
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
    await drawBelow(ctx, page, sheet, stock, rtl, width, height, mirrored)
  }
  return canvas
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

/** A stable short signature of what a plan canvas shows. */
export const readerPaperPlanSignature = (kind, page, { stock, rtl, planId, width, height }) => {
  const text = JSON.stringify([kind, planId || '', normalizePaperStock(stock), !!rtl, width, height, page])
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
 */
export const paintReaderPaperPlanArtwork = (artwork, kind, page, { stock, rtl = false, planId = '', width, height }) => {
  if (!artwork) return null
  const current = artwork.querySelector?.(`[${ReaderPaperPlanCanvasAttribute}]`)
  const drawsNothing = !page || (kind === 'under'
    ? !page.marks.length && !page.burn && !page.wear
    : !page.wear && !page.burn && !page.cuts.length)
  if (drawsNothing) {
    current?.remove?.()
    return null
  }
  const w = Math.max(1, Math.round(width))
  const h = Math.max(1, Math.round(height))
  const signature = readerPaperPlanSignature(kind, page, { stock, rtl, planId, width: w, height: h })
  if (current?.getAttribute(ReaderPaperPlanKeyAttribute) === signature) return current
  let canvas = painted.get(signature)
  if (canvas) {
    if (canvas.isConnected) {
      const copy = canvasOf(canvas.width, canvas.height)
      copy.getContext('2d', ReaderPaperCanvasContext).drawImage(canvas, 0, 0)
      copy.setAttribute(ReaderPaperPlanKeyAttribute, signature)
      setState(copy, 'ready', signature)
      canvas = copy
    } else {
      rememberPainted(signature, canvas)
    }
    placeCanvas(artwork, canvas)
    return canvas
  }
  canvas = canvasOf(w, h)
  canvas.setAttribute(ReaderPaperPlanKeyAttribute, signature)
  setState(canvas, 'pending', signature)
  placeCanvas(artwork, canvas)
  // Paint off screen, then show the finished page in one step.
  const work = canvasOf(w, h)
  const paint = drawReaderPaperPlan(work, kind, page, { stock, rtl })
    .then(() => {
      const ctx = canvas.getContext('2d', ReaderPaperCanvasContext)
      ctx.clearRect(0, 0, w, h)
      ctx.drawImage(work, 0, 0)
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
