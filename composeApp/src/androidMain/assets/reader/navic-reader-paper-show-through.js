// Show-through on the resting page (Task 7e): a thin stock shows the real text of the page's
// physical reverse side, mirrored and blurred, at the stock's `showThrough` alpha; polymer instead
// ghosts the previous page, unmirrored, at its `ghost` alpha (the approved lab's drawShowThrough,
// docs/superpowers/prototypes/reader-paper-styles/index.html). The text is rebuilt from the same
// section's laid-out DOM: foliate lays the whole section out in one iframe in CSS columns, so the
// pages next to a page in its section are already rendered. Across a section boundary (or on page
// 0, whose reverse is the cover) there is no source and nothing is drawn: never faked.
//
// Pages: p is the book-wide physical page, as in navic-reader-paper-plan.js. Leaves are
// (2n - 1, 2n) in both reading directions (the side follows the parity), so the reverse of an odd
// page is p + 1 and of an even page p - 1.
import { PaperDefaultParams, ReaderPaperCanvasContext, normalizePaperStock } from './navic-reader-paper-effects.js'
import { readerPlanPagePosition } from './navic-reader-paper-plan.js'

export const ReaderShowThroughBlurPx = 1.1
// Owner (2026-12-03, ghost lab tile C "Liquid Glass"): the polymer ghost is a frosted haze, not faded
// text: a wide blur plus a light copy offset up-left (the glass edge) that reads as refraction.
export const ReaderShowThroughGhostBlurPx = 5
export const ReaderShowThroughGlassEdge = 0.6
export const ReaderShowThroughGlassOffsetPx = -1.5

/** How a stock shows another page: its alpha, blur and whether it mirrors; null when it does not. */
export const readerShowThroughStyle = stock => {
  const key = normalizePaperStock(stock)
  const params = PaperDefaultParams.stocks[key] || {}
  const ghost = Number(params.ghost) || 0
  if (ghost > 0) return { stock: key, mirror: false, alpha: ghost, blurPx: ReaderShowThroughGhostBlurPx, edge: ReaderShowThroughGlassEdge }
  const alpha = Number(params.showThrough) || 0
  return alpha > 0 ? { stock: key, mirror: true, alpha, blurPx: ReaderShowThroughBlurPx, edge: 0 } : null
}

/** The other side of page p's leaf, or null for page 0 (its reverse is the cover). */
export const readerReversePageIndex = p => {
  if (!Number.isSafeInteger(p) || p <= 0) return null
  return p % 2 === 1 ? p + 1 : p - 1
}

/** The page whose text page p shows (its reverse, or p - 1 for a ghost), or null. */
export const readerShowThroughSourcePage = (p, count, style) => {
  if (!style || !Number.isSafeInteger(p) || p < 0 || !(count > 0) || p >= count) return null
  const source = style.mirror ? readerReversePageIndex(p) : p - 1
  return source != null && source >= 0 && source < count ? source : null
}

/**
 * Page and source of a slot page, with their columns in the section's layout, or null when the
 * page shows nothing or either page lies outside the laid-out section. `ordinal`/`count` are the
 * book-wide position (spreads in a spread layout), `chapterPageIndex`/`chapterPageCount` the same
 * position inside its section, `offset` the slot's ordinal offset and `side` its spread page.
 */
export const readerShowThroughPage = ({ style, ...position }) => {
  if (!style) return null
  return readerSectionPage(position, (page, count) => readerShowThroughSourcePage(page, count, style))
}

/** The page lying under page p in the closed block (the next leaf's same side): p + 2 or p - 2. */
export const readerCutBelowSourcePage = (p, count) => {
  if (!Number.isSafeInteger(p) || p < 0 || !(count > 0) || p >= count) return null
  const source = p + (p % 2 === 1 ? 2 : -2)
  return source >= 0 && source < count ? source : null
}

/**
 * What a cut in a slot page reveals (owner: the cut regions show the content underneath): the
 * page under it, with its column, when both lie in the laid-out section; null otherwise.
 */
export const readerCutBelowPage = position => readerSectionPage(position, readerCutBelowSourcePage)

const readerSectionPage = ({
  ordinal, count, chapterPageIndex, chapterPageCount, spread = false, side = 'full', rtl = false, offset = 0,
}, sourceOf) => {
  const base = Math.floor(Number(ordinal))
  const local = Math.floor(Number(chapterPageIndex))
  const localCount = Math.floor(Number(chapterPageCount))
  if (!Number.isSafeInteger(base) || !Number.isSafeInteger(local) || local < 0) return null
  if (!Number.isSafeInteger(localCount) || localCount <= 0 || local >= localCount) return null
  const position = readerPlanPagePosition({ ordinal: base + offset, count, spread, page: side, rtl })
  if (!position) return null
  const source = sourceOf(position.page, position.count)
  if (source == null) return null
  const perOrdinal = spread ? 2 : 1
  // The section's first physical page; sections start on a new page (a new spread).
  const first = (base - local) * perOrdinal
  const columns = localCount * perOrdinal
  const column = position.page - first
  const sourceColumn = source - first
  if (column < 0 || column >= columns || sourceColumn < 0 || sourceColumn >= columns) return null
  return { page: position.page, source, column, sourceColumn, perOrdinal }
}

/** Left edge of a section column in the section document (right-to-left columns run leftwards). */
export const readerShowThroughColumnLeft = ({ column, pitch, documentWidth, rtl = false }) =>
  rtl ? documentWidth - (column + 1) * pitch : column * pitch

/** Which visual column of the screen a page's column takes, 0 being the leftmost. */
export const readerShowThroughVisualColumn = (column, perOrdinal, rtl = false) => {
  const index = column % perOrdinal
  return rtl ? perOrdinal - 1 - index : index
}

/** A rect at x = u, width w seen from behind its page box: x = pageWidth - u - w. */
export const readerShowThroughMirrorX = (u, width, pageWidth) => pageWidth - u - width

// --- Section geometry -------------------------------------------------------------------------

const documentIds = new WeakMap()
let nextDocumentId = 1
const documentId = doc => {
  let id = documentIds.get(doc)
  if (!id) {
    id = nextDocumentId++
    documentIds.set(doc, id)
  }
  return id
}

/**
 * The laid-out section of a paginated, horizontal foliate renderer, or null: its document, the
 * column pitch, the section width, and where its columns sit on screen (`columnsLeft`: the left of
 * the visible page box; `top`: the frame's top). `layoutKey` changes when the text reflows.
 */
export const readerShowThroughGeometry = (renderer, { spineIndex = null, perOrdinal = 1, rtl = false } = {}) => {
  try {
    if (!renderer || renderer.scrolled || renderer.sideProp !== 'width') return null
    if ((renderer.getAttribute?.('dir') === 'rtl') !== !!rtl) return null
    const content = (renderer.getContents?.() || []).find(entry =>
      entry?.doc && (spineIndex == null || Number(entry.index) === Number(spineIndex)))
    const doc = content?.doc
    const win = doc?.defaultView
    const frame = win?.frameElement
    if (!doc?.body || !frame?.isConnected) return null
    const columnCount = Number(renderer.columnCount)
    if (columnCount !== perOrdinal) return null
    const size = Number(renderer.size)
    const documentWidth = Number(win.innerWidth)
    const height = Number(win.innerHeight)
    if (!(size > 0) || !(documentWidth > 0) || !(height > 0)) return null
    const pitch = size / columnCount
    // The container is centred in the paginator's grid: its left is the visible page box's.
    const host = renderer.getBoundingClientRect()
    const frameRect = frame.getBoundingClientRect()
    const body = win.getComputedStyle(doc.body)
    const layoutKey = [
      documentId(doc), Math.round(documentWidth), Math.round(size), Math.round(height),
      body.font, body.lineHeight, body.letterSpacing, body.wordSpacing, body.textAlign,
    ].join('|')
    return {
      doc,
      pitch,
      documentWidth,
      height,
      rtl: !!rtl,
      columnsLeft: host.left + (host.width - size) / 2,
      top: frameRect.top,
      layoutKey,
    }
  } catch (_) {
    return null
  }
}

// --- Text ---------------------------------------------------------------------------------------

const SkippedTags = new Set(['SCRIPT', 'STYLE', 'NOSCRIPT', 'TEMPLATE', 'TITLE'])

const transformed = (text, transform) => {
  if (transform === 'uppercase') return text.toUpperCase()
  if (transform === 'lowercase') return text.toLowerCase()
  if (transform === 'capitalize') return text.charAt(0).toUpperCase() + text.slice(1)
  return text
}

const overlaps = (rect, left, right) => rect.width > 0 && rect.right > left && rect.left < right

/**
 * The words laid out in the document box [left, right) (document coordinates), each with its rect,
 * font and colour. A word broken over lines is taken a character at a time.
 */
const wordsInBox = (doc, left, right) => {
  const view = doc.defaultView
  const words = []
  const styles = new Map()
  const range = doc.createRange()
  const walker = doc.createTreeWalker(doc.body, 4 /* NodeFilter.SHOW_TEXT */)
  const push = (node, start, end, style) => {
    range.setStart(node, start)
    range.setEnd(node, end)
    const rects = range.getClientRects()
    if (rects.length !== 1) return false
    const rect = rects[0]
    const centre = rect.left + rect.width / 2
    if (rect.width > 0 && centre >= left && centre < right) {
      words.push({
        text: transformed(node.nodeValue.slice(start, end), style.transform),
        left: rect.left,
        top: rect.top,
        width: rect.width,
        height: rect.height,
        font: style.font,
        color: style.color,
      })
    }
    return true
  }
  for (let node = walker.nextNode(); node; node = walker.nextNode()) {
    const text = node.nodeValue
    const parent = node.parentElement
    if (!text || !parent || !/\S/.test(text) || SkippedTags.has(parent.tagName.toUpperCase())) continue
    range.selectNodeContents(node)
    if (!overlaps(range.getBoundingClientRect(), left, right)) continue
    let style = styles.get(parent)
    if (!style) {
      const computed = view.getComputedStyle(parent)
      style = {
        hidden: computed.visibility !== 'visible' || Number(computed.opacity) === 0,
        font: `${computed.fontStyle} ${computed.fontVariantCaps === 'small-caps' ? 'small-caps ' : ''}` +
          `${computed.fontWeight} ${computed.fontSize} ${computed.fontFamily}`,
        color: computed.color,
        transform: computed.textTransform,
      }
      styles.set(parent, style)
    }
    if (style.hidden) continue
    for (const match of text.matchAll(/\S+/g)) {
      const start = match.index
      const end = start + match[0].length
      if (push(node, start, end, style)) continue
      for (let index = start; index < end; index++) push(node, index, index + 1, style)
    }
  }
  range.detach?.()
  return words
}

/**
 * Draws the source column's text, as laid out, into a canvas of the column's size made by the
 * section's own document (so its web fonts resolve). Coordinates are column-local.
 */
const drawColumnText = (doc, { left, pitch, height }) => {
  const canvas = doc.createElement('canvas')
  canvas.width = Math.max(1, Math.ceil(pitch))
  canvas.height = Math.max(1, Math.ceil(height))
  const ctx = canvas.getContext('2d', ReaderPaperCanvasContext)
  if (!ctx) return canvas
  ctx.textBaseline = 'alphabetic'
  for (const word of wordsInBox(doc, left, left + pitch)) {
    ctx.font = word.font
    ctx.fillStyle = word.color
    const metrics = ctx.measureText(word.text)
    if (!(metrics.width > 0)) continue
    const ascent = Number(metrics.fontBoundingBoxAscent) || word.height * 0.8
    const descent = Number(metrics.fontBoundingBoxDescent) || word.height * 0.2
    // The range box is the glyphs' content area: the baseline sits its ascent below the top.
    const baseline = word.top + (word.height - ascent - descent) / 2 + ascent
    const stretch = Math.min(1.4, Math.max(0.7, word.width / metrics.width))
    ctx.save()
    ctx.translate(word.left - left, baseline)
    ctx.scale(stretch, 1)
    ctx.fillText(word.text, 0, 0)
    ctx.restore()
  }
  return canvas
}

/** Paints a show-through page into canvas (CSS pixel sized), as the lab's drawShowThrough. */
export const drawReaderPaperShowThrough = async (canvas, job) => {
  const { geometry, page, style, originX } = job
  const originY = job.originY ?? geometry.top
  const { doc } = geometry
  try {
    await doc.fonts?.ready
  } catch (_) {
    // Fonts that fail to load lay out (and draw) in their fallbacks.
  }
  const ctx = canvas.getContext('2d', ReaderPaperCanvasContext)
  ctx.setTransform(1, 0, 0, 1, 0, 0)
  ctx.clearRect(0, 0, canvas.width, canvas.height)
  if (!doc.defaultView?.frameElement?.isConnected) return canvas
  const left = readerShowThroughColumnLeft({
    column: page.sourceColumn,
    pitch: geometry.pitch,
    documentWidth: geometry.documentWidth,
    rtl: geometry.rtl,
  })
  const text = drawColumnText(doc, { left, pitch: geometry.pitch, height: geometry.height })
  if (!style.mirror && style.edge > 0) {
    // The glass edge: the same text in white, a little less blurred, offset up-left under the ghost.
    const light = doc.createElement('canvas')
    light.width = text.width
    light.height = text.height
    const lightCtx = light.getContext('2d', ReaderPaperCanvasContext)
    if (lightCtx) {
      lightCtx.drawImage(text, 0, 0)
      lightCtx.globalCompositeOperation = 'source-in'
      lightCtx.fillStyle = '#ffffff'
      lightCtx.fillRect(0, 0, light.width, light.height)
      ctx.save()
      ctx.globalAlpha = Math.min(1, style.alpha * 4 * style.edge)
      ctx.filter = `blur(${style.blurPx * 0.8}px)`
      ctx.translate(originX + ReaderShowThroughGlassOffsetPx, originY + ReaderShowThroughGlassOffsetPx)
      ctx.drawImage(light, 0, 0)
      ctx.restore()
    }
  }
  ctx.save()
  ctx.globalAlpha = style.alpha
  ctx.filter = `blur(${style.blurPx}px)`
  if (style.mirror) {
    // Seen from behind: x -> pitch - x across the page's own column box.
    ctx.translate(originX + geometry.pitch, originY)
    ctx.scale(-1, 1)
  } else {
    ctx.translate(originX, originY)
  }
  ctx.drawImage(text, 0, 0)
  ctx.restore()
  return canvas
}

// --- Artwork canvases -------------------------------------------------------------------------

/**
 * The text of a cut's page below (readerCutBelowPage), as laid out, unblurred and opaque, in a
 * page-sized canvas placed like the resting page's own column: null when its section is gone.
 */
export const drawReaderCutBelowText = async ({ geometry, page, originX, originY = geometry.top }, width, height) => {
  const { doc } = geometry
  try {
    await doc.fonts?.ready
  } catch (_) {
    // Fonts that fail to load lay out (and draw) in their fallbacks.
  }
  if (!doc.defaultView?.frameElement?.isConnected) return null
  const left = readerShowThroughColumnLeft({
    column: page.sourceColumn,
    pitch: geometry.pitch,
    documentWidth: geometry.documentWidth,
    rtl: geometry.rtl,
  })
  const text = drawColumnText(doc, { left, pitch: geometry.pitch, height: geometry.height })
  const canvas = canvasOf(width, height)
  canvas.getContext('2d', ReaderPaperCanvasContext).drawImage(text, originX, originY)
  return canvas
}

/** Where page's own column sits in an artwork whose viewport left is `left`. */
export const readerShowThroughOriginX = (page, geometry, left) =>
  geometry.columnsLeft + readerShowThroughVisualColumn(page.column, page.perOrdinal, geometry.rtl) * geometry.pitch - left

export const ReaderPaperShowThroughCanvasAttribute = 'data-navic-paper-show-through-canvas'
export const ReaderPaperShowThroughStateAttribute = 'data-navic-paper-show-through-state'
export const ReaderPaperShowThroughKeyAttribute = 'data-navic-paper-show-through-key'
export const ReaderPaperShowThroughWaitMillis = 6000

// Paints in flight, so a page raster waits for them instead of capturing a half-painted page.
const pendingPaints = new Set()

/** Resolves once the show-through paints started so far have finished (bounded). */
export const readerPaperShowThroughPaintsSettled = async () => {
  if (!pendingPaints.size) return true
  let timer
  const settled = await Promise.race([
    Promise.all(Array.from(pendingPaints)).then(() => true),
    new Promise(resolve => { timer = setTimeout(() => resolve(false), ReaderPaperShowThroughWaitMillis) }),
  ])
  clearTimeout(timer)
  return settled
}

const canvasOf = (width, height) => {
  const canvas = document.createElement('canvas')
  canvas.width = Math.max(1, Math.round(width))
  canvas.height = Math.max(1, Math.round(height))
  return canvas
}

const setState = (canvas, state, signature) => {
  canvas.setAttribute(ReaderPaperShowThroughStateAttribute, state)
  // The raster decoration proof reads className, not data attributes.
  canvas.className = `navic-paper-show-through ${state} ${signature}`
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
  canvas.setAttribute(ReaderPaperShowThroughCanvasAttribute, 'true')
  canvas.setAttribute('aria-hidden', 'true')
  for (const [name, value] of Object.entries({
    position: 'absolute', left: '0px', top: '0px', width: '100%', height: '100%', display: 'block', 'pointer-events': 'none',
  })) canvas.style.setProperty(name, value, 'important')
  const current = artwork.querySelector?.(`[${ReaderPaperShowThroughCanvasAttribute}]`)
  if (current === canvas) return
  if (current) current.replaceWith(canvas)
  else artwork.append(canvas)
}

/** A stable short signature of what a show-through canvas shows. */
export const readerPaperShowThroughSignature = (page, { style, layoutKey, originX, top, pitch, width, height }) => {
  const text = JSON.stringify([
    page.page, page.source, page.column, page.sourceColumn, style.stock, style.alpha, style.mirror, style.blurPx, style.edge,
    layoutKey, Math.round(originX), Math.round(top), Math.round(pitch * 100), width, height,
  ])
  let hash = 2166136261
  for (let i = 0; i < text.length; i++) {
    hash ^= text.charCodeAt(i)
    hash = Math.imul(hash, 16777619) >>> 0
  }
  return `p${page.page}-${hash.toString(16)}`
}

/**
 * Puts page's show-through canvas into `artwork` (left/width/height in CSS pixels, the artwork's
 * viewport box), painting it once; a page that comes back reuses its pixels. Removes the canvas
 * when the page shows nothing or its section is not laid out.
 */
export const paintReaderPaperShowThroughArtwork = (artwork, page, { style, geometry, left, top = 0, width, height }) => {
  if (!artwork) return null
  const current = artwork.querySelector?.(`[${ReaderPaperShowThroughCanvasAttribute}]`)
  if (!page || !style || !geometry) {
    current?.remove?.()
    return null
  }
  const w = Math.max(1, Math.round(width))
  const h = Math.max(1, Math.round(height))
  // Where the page's own column sits in the artwork, as if it were the resting page.
  const originX = readerShowThroughOriginX(page, geometry, left)
  // ...and its top, for a cased book's page that starts below the viewport top.
  const originY = geometry.top - (Number(top) || 0)
  const signature = readerPaperShowThroughSignature(page, {
    style, layoutKey: geometry.layoutKey, originX, top: originY, pitch: geometry.pitch, width: w, height: h,
  })
  if (current?.getAttribute(ReaderPaperShowThroughKeyAttribute) === signature) return current
  let canvas = painted.get(signature)
  if (canvas) {
    if (canvas.isConnected) {
      const copy = canvasOf(canvas.width, canvas.height)
      copy.getContext('2d', ReaderPaperCanvasContext).drawImage(canvas, 0, 0)
      copy.setAttribute(ReaderPaperShowThroughKeyAttribute, signature)
      setState(copy, 'ready', signature)
      canvas = copy
    } else {
      rememberPainted(signature, canvas)
    }
    placeCanvas(artwork, canvas)
    return canvas
  }
  canvas = canvasOf(w, h)
  canvas.setAttribute(ReaderPaperShowThroughKeyAttribute, signature)
  setState(canvas, 'pending', signature)
  placeCanvas(artwork, canvas)
  // Paint off screen, then show the finished page in one step.
  const work = canvasOf(w, h)
  const paint = drawReaderPaperShowThrough(work, { geometry, page, style, originX, originY })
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
