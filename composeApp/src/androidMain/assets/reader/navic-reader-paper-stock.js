// Per-page stock paper (Task 7b), ported from the tuning lab's drawStock
// (docs/superpowers/prototypes/reader-paper-styles/index.html): a cover-fit texture whose crop slides
// per page, grain, foxing, the stock's edge toning, and procedural hexagons on polymer.
//
// The page below is already painted in the stock colour, and every paper layer multiplies over the
// text (the #58 paper/text split relies on that). So the canvas holds the paper divided by the stock
// colour: multiplied over the stock-coloured page, it gives the lab's paper exactly, except grain
// brighter than the stock, which multiply cannot add.
import { PaperDefaultParams, PaperStockBase, ReaderPaperCanvasContext, normalizePaperStock, paperHash } from './navic-reader-paper-effects.js'

// The donor texture's strength: a plan stock texture (Bindery) as agreed on the lab, the bundled
// pool more gently, as the lab's modern fallback.
export const ReaderPaperStockTextureAlpha = Object.freeze({ plan: 0.85, bundled: 0.5 })

const seeded = seed => {
  let state = paperHash(`polymer|${seed}`) || 1
  return () => {
    state ^= state << 13; state >>>= 0
    state ^= state >>> 17
    state ^= state << 5; state >>>= 0
    return state / 4294967296
  }
}

const polymerTiles = new Map()
const polymerTile = (cellPx, contrast, seed) => {
  const key = `${cellPx}|${contrast}|${seed}`
  if (polymerTiles.has(key)) return polymerTiles.get(key)
  const size = 512
  const canvas = document.createElement('canvas')
  canvas.width = canvas.height = size
  const ctx = canvas.getContext('2d', ReaderPaperCanvasContext)
  const random = seeded(seed)
  ctx.fillStyle = `rgb(${PaperStockBase.polymer.rgb.join(',')})`
  ctx.fillRect(0, 0, size, size)
  // Flat-top hexagons with jittered vertices and a stroke that thins with the cell.
  const r = Math.max(1.5, cellPx), w = r * 1.5, h = Math.sqrt(3) * r
  ctx.lineWidth = Math.min(1, Math.max(0.35, r / 7))
  for (let col = -1; col * w < size + w; col++) {
    for (let row = -1; row * h < size + h; row++) {
      const cx = col * w, cy = row * h + (col % 2 ? h / 2 : 0)
      const shade = 120 + Math.round(random() * 40)
      ctx.strokeStyle = `rgba(${shade}, ${shade + 8}, ${shade + 16}, ${contrast * (0.7 + random() * 0.6)})`
      ctx.beginPath()
      for (let i = 0; i < 6; i++) {
        const angle = Math.PI / 3 * i, jitter = r * 0.06 * (random() - 0.5)
        const x = cx + (r + jitter) * Math.cos(angle), y = cy + (r + jitter) * Math.sin(angle)
        if (i === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y)
      }
      ctx.closePath()
      ctx.stroke()
    }
  }
  // Rare hairline scratches.
  for (let i = 0; i < 2; i++) {
    const x = random() * size, y = random() * size, length = size * (0.08 + random() * 0.2), angle = random() * Math.PI
    ctx.strokeStyle = `rgba(255, 255, 255, ${0.35 + random() * 0.3})`
    ctx.lineWidth = 0.6
    ctx.beginPath(); ctx.moveTo(x, y); ctx.lineTo(x + Math.cos(angle) * length, y + Math.sin(angle) * length); ctx.stroke()
  }
  polymerTiles.set(key, canvas)
  return canvas
}

// The rim runs round the leaf's three outer edges; `spine` ('left'/'right') is the edge in the fold,
// which stays clean so the gutter shows no colour fringe.
const drawPolymerSheen = (ctx, width, height, strength = 0.35, spine = null) => {
  const band = Math.max(3, Math.round(Math.min(width, height) * 0.012))
  const gradient = ctx.createLinearGradient(0, 0, width, height)
  gradient.addColorStop(0, `rgba(120, 200, 255, ${strength})`)
  gradient.addColorStop(0.35, `rgba(200, 140, 255, ${strength * 0.8})`)
  gradient.addColorStop(0.7, `rgba(120, 255, 210, ${strength * 0.8})`)
  gradient.addColorStop(1, `rgba(255, 210, 140, ${strength})`)
  ctx.save()
  ctx.strokeStyle = gradient
  ctx.lineWidth = band
  const h = band / 2
  if (spine === 'right') {
    ctx.beginPath(); ctx.moveTo(width, h); ctx.lineTo(h, h); ctx.lineTo(h, height - h); ctx.lineTo(width, height - h); ctx.stroke()
  } else if (spine === 'left') {
    ctx.beginPath(); ctx.moveTo(0, h); ctx.lineTo(width - h, h); ctx.lineTo(width - h, height - h); ctx.lineTo(0, height - h); ctx.stroke()
  } else {
    ctx.strokeRect(h, h, width - band, height - band)
  }
  ctx.restore()
}

// The texture covers the page at its own aspect; the crop window slides with the page key.
const drawCover = (ctx, image, width, height, key) => {
  const iw = image.naturalWidth || image.width, ih = image.naturalHeight || image.height
  if (!(iw > 0) || !(ih > 0)) return
  const scale = Math.max(width / iw, height / ih), w = iw * scale, h = ih * scale
  const h32 = paperHash(`cover|${key}`)
  ctx.drawImage(image, -(w - width) * ((h32 % 1000) / 1000), -(h - height) * (((h32 >>> 10) % 1000) / 1000), w, h)
}

/**
 * Paints one page's stock paper, divided by the stock colour, into `canvas` (sized by the caller in
 * device pixels; `width`/`height` are CSS pixels). `texture` is a loaded image or null.
 */
export const drawReaderPaperStock = (canvas, { stock, key, width, height, texture = null, textureAlpha = ReaderPaperStockTextureAlpha.bundled, spine = null, sheen = true }) => {
  const name = normalizePaperStock(stock)
  const base = PaperStockBase[name]
  const ctx = canvas.getContext('2d', ReaderPaperCanvasContext)
  const sx = canvas.width / width, sy = canvas.height / height
  ctx.setTransform(sx, 0, 0, sy, 0, 0)
  ctx.globalAlpha = 1
  ctx.globalCompositeOperation = 'source-over'
  ctx.fillStyle = `rgb(${base.rgb.join(',')})`
  ctx.fillRect(0, 0, width, height)
  if (name === 'polymer') {
    const params = PaperDefaultParams.stocks.polymer
    ctx.fillStyle = ctx.createPattern(polymerTile(params.hexCellPx, params.hexContrast, paperHash(key) % 3), 'repeat')
    ctx.fillRect(0, 0, width, height)
    if (sheen) drawPolymerSheen(ctx, width, height, 0.35, spine)
  } else if (texture) {
    ctx.save(); ctx.globalAlpha = textureAlpha; ctx.globalCompositeOperation = 'multiply'
    drawCover(ctx, texture, width, height, key)
    ctx.restore()
  }
  // Foxing freckles (rag/pulp age marks), fixed per page.
  for (let i = 0, count = Math.round(base.foxing * 14); i < count; i++) {
    const h = paperHash(`fox|${key}|${i}`)
    const x = (h % 1000) / 1000 * width, y = ((h >>> 10) % 1000) / 1000 * height, r = 1 + (h >>> 20) % 4
    ctx.fillStyle = `rgba(150, 96, 48, ${0.08 + ((h >>> 24) % 10) / 100})`
    ctx.beginPath(); ctx.arc(x, y, r, 0, Math.PI * 2); ctx.fill()
  }
  // The stock's gentle edge toning (wear is the plan's border damage, drawn with the effects).
  if (base.edge > 0) {
    const g = ctx.createRadialGradient(width / 2, height / 2, Math.min(width, height) * 0.35, width / 2, height / 2, Math.max(width, height) * 0.62)
    g.addColorStop(0, 'rgba(70, 40, 15, 0)')
    g.addColorStop(1, `rgba(70, 40, 15, ${base.edge})`)
    ctx.fillStyle = g
    ctx.fillRect(0, 0, width, height)
  }
  ctx.setTransform(1, 0, 0, 1, 0, 0)
  // Grain, then the division by the stock colour, in one pass.
  const image = ctx.getImageData(0, 0, canvas.width, canvas.height)
  const data = image.data
  const amount = name === 'polymer' ? 0 : base.grain
  // A pool scan's tone balance rides on the division (see readerPaperToneRatio).
  const tone = name === 'polymer' || !texture ? [1, 1, 1] : readerPaperToneRatio(stockTextureMean(texture), readerPaperStockToneTarget(texture), textureAlpha)
  const [br, bg, bb] = base.rgb.map((value, i) => value / tone[i])
  let s = paperHash(`grain|${name}|${key}`) || 1
  for (let i = 0; i < data.length; i += 4) {
    let n = 0
    if (amount > 0) {
      s ^= s << 13; s >>>= 0; s ^= s >>> 17; s ^= s << 5; s >>>= 0
      n = ((s / 4294967296) - 0.5) * 255 * amount
    }
    data[i] = (data[i] + n) * 255 / br
    data[i + 1] = (data[i + 1] + n) * 255 / bg
    data[i + 2] = (data[i + 2] + n * 0.9) * 255 / bb
    data[i + 3] = 255
  }
  ctx.putImageData(image, 0, 0)
  return canvas
}

// A book's plan papers are scans of one stock, but each scan was lit differently (one of the
// vellum scans is grey where the others are cream), so facing pages differed in tone. Each pool
// scan is balanced to the pool's average colour: the texture's mean factor after the multiply,
// 1 - a + a*m, becomes 1 - a + a*T, per channel. Grain and fibres keep their own contrast.
export const readerPaperToneRatio = (mean, target, alpha) => {
  if (!mean || !target || !(alpha > 0)) return [1, 1, 1]
  return mean.map((m, i) => (1 - alpha + alpha * target[i]) / (1 - alpha + alpha * m))
}

// A texture's mean colour (0..1 per channel), measured once on a small copy.
const stockTextureMeans = new WeakMap()
const stockTextureMean = image => {
  if (!image) return null
  if (stockTextureMeans.has(image)) return stockTextureMeans.get(image)
  let mean = null
  try {
    const size = 64
    const canvas = document.createElement('canvas')
    canvas.width = canvas.height = size
    const ctx = canvas.getContext('2d', ReaderPaperCanvasContext)
    ctx.drawImage(image, 0, 0, size, size)
    const data = ctx.getImageData(0, 0, size, size).data
    const sum = [0, 0, 0]
    for (let i = 0; i < data.length; i += 4) { sum[0] += data[i]; sum[1] += data[i + 1]; sum[2] += data[i + 2] }
    mean = sum.map(value => value / (data.length / 4) / 255)
  } catch {
    mean = null
  }
  stockTextureMeans.set(image, mean)
  return mean
}

// The current book's plan papers (Bindery scans), set from its plan.
let stockPool = { key: '', urls: [] }
export const setReaderPaperStockPool = urls => {
  const list = [...new Set((urls || []).filter(Boolean))].sort()
  const key = list.join('|')
  if (key === stockPool.key) return
  stockPool = { key, urls: list }
  for (const url of list) stockTexture(url)
}
const stockPoolEntries = () => stockPool.urls.map(stockTexture)
const stockPoolPending = () => stockPoolEntries().filter(entry => entry.state === 'pending')

/** The pool's average colour, when `image` is one of the pool's decoded scans; otherwise null. */
export const readerPaperStockToneTarget = image => {
  if (stockPoolPending().length) return null
  const ready = stockPoolEntries().filter(entry => entry.state === 'ready')
  if (!ready.some(entry => entry.image === image)) return null
  const means = ready.map(entry => stockTextureMean(entry.image)).filter(Boolean)
  if (!means.length) return null
  return [0, 1, 2].map(i => means.reduce((sum, mean) => sum + mean[i], 0) / means.length)
}

// Donor textures, decoded once per URL. `waiters` repaint pages that were drawn before the decode.
const stockTextures = new Map()
const stockTexture = url => {
  if (!url) return null
  let entry = stockTextures.get(url)
  if (!entry) {
    const image = new Image()
    entry = { image, state: 'pending', waiters: new Set() }
    stockTextures.set(url, entry)
    const settle = state => () => {
      entry.state = state
      const waiters = Array.from(entry.waiters)
      entry.waiters.clear()
      for (const waiter of waiters) waiter()
    }
    image.onload = settle('ready')
    image.onerror = settle('failed')
    image.decoding = 'async'
    image.src = url
  }
  return entry
}

/**
 * Resolves to the decoded texture image, or null when it failed or there is none. A pool scan
 * waits for the whole pool, which sets its tone.
 */
export const loadReaderPaperStockTexture = url => new Promise(resolve => {
  const entry = stockTexture(url)
  if (!entry) return resolve(null)
  const settle = () => {
    const pending = [entry, ...(stockPool.urls.includes(url) ? stockPoolPending() : [])].find(item => item.state === 'pending')
    if (pending) pending.waiters.add(settle)
    else resolve(entry.state === 'ready' ? entry.image : null)
  }
  settle()
})

/**
 * A leaf of paper (the stock colour included, unlike the page canvas): the leaves under a cut
 * page (Task 7d). `width`/`height` are the leaf's canvas pixels. A leaf only shows through damage,
 * so polymer's lit rim (the top sheet's edge) stays off: in a cut it read as a coloured stripe.
 */
export const drawReaderPaperLeaf = (canvas, { stock, key, width, height, texture = null }) => {
  drawReaderPaperStock(canvas, { stock, key, width, height, texture, textureAlpha: ReaderPaperStockTextureAlpha.plan, sheen: false })
  const ctx = canvas.getContext('2d', ReaderPaperCanvasContext)
  ctx.save()
  ctx.globalCompositeOperation = 'multiply'
  ctx.fillStyle = `rgb(${PaperStockBase[normalizePaperStock(stock)].rgb.join(',')})`
  ctx.fillRect(0, 0, canvas.width, canvas.height)
  ctx.restore()
  return canvas
}

/** Starts decoding the given texture URLs so the first pages rarely paint without their texture. */
export const preloadReaderPaperStockTextures = urls => {
  for (const url of urls || []) stockTexture(url)
}

// Painted pages, most recent last. A page that comes back (the leaf turned back, the moving layer
// showing the same page) reuses its pixels instead of repainting.
const ReaderPaperStockCanvasCacheSize = 8
const stockCanvases = new Map()
const rememberStockCanvas = (signature, canvas) => {
  stockCanvases.delete(signature)
  stockCanvases.set(signature, canvas)
  for (const [key, cached] of stockCanvases) {
    if (stockCanvases.size <= ReaderPaperStockCanvasCacheSize) break
    if (!cached.isConnected) stockCanvases.delete(key)
  }
}

const ReaderPaperStockCanvasAttribute = 'data-navic-paper-stock-canvas'

// The page's real paper (stock colour x its stock canvas: grain, texture, foxing, edge toning) under
// a viewport rect, as a JPEG data URL, so the native living-plate overlay can multiply its printed
// frames into the same paper the still plate shows through (Task 7c). Null without a stock canvas.
const PlatePaperCrops = new WeakMap()
export const readerPlatePaperCrop = (rect, stockRgb, doc = document) => {
  const cx = rect.left + rect.width / 2
  const cy = rect.top + rect.height / 2
  for (const canvas of doc.querySelectorAll(`canvas[${ReaderPaperStockCanvasAttribute}]`)) {
    if (canvas.dataset.navicPaperStockState !== 'ready' || !(canvas.width > 0) || !(canvas.height > 0)) continue
    // The canvas fills its page artwork; a mirrored or turned artwork keeps the same box.
    const box = canvas.getBoundingClientRect()
    if (!(box.width > 0) || cx < box.left || cx > box.right || cy < box.top || cy > box.bottom) continue
    const transform = String(canvas.parentElement?.style?.transform || '')
    const turned = transform.includes('rotate(180deg)')
    const flipX = transform.includes('scaleX(-1)') !== turned
    const flipY = turned
    const kx = canvas.width / box.width
    const ky = canvas.height / box.height
    const u = (rect.left - box.left) / box.width
    const v = (rect.top - box.top) / box.height
    const sw = rect.width * kx
    const sh = rect.height * ky
    const sx = (flipX ? 1 - u - rect.width / box.width : u) * canvas.width
    const sy = (flipY ? 1 - v - rect.height / box.height : v) * canvas.height
    const cw = Math.max(1, Math.round(sw))
    const ch = Math.max(1, Math.round(sh))
    const key = `${canvas.dataset.navicPaperStockKey}|${stockRgb.join(',')}|${Math.round(sx)},${Math.round(sy)},${cw}x${ch}|${flipX}${flipY}`
    let crops = PlatePaperCrops.get(canvas)
    if (!crops) PlatePaperCrops.set(canvas, crops = new Map())
    const cached = crops.get(key)
    if (cached) return cached
    try {
      const crop = doc.createElement('canvas')
      crop.width = cw
      crop.height = ch
      const ctx = crop.getContext('2d', ReaderPaperCanvasContext)
      ctx.save()
      ctx.translate(flipX ? cw : 0, flipY ? ch : 0)
      ctx.scale(flipX ? -1 : 1, flipY ? -1 : 1)
      ctx.drawImage(canvas, sx, sy, sw, sh, 0, 0, cw, ch)
      ctx.restore()
      ctx.globalCompositeOperation = 'multiply'
      ctx.fillStyle = `rgb(${stockRgb.join(',')})`
      ctx.fillRect(0, 0, cw, ch)
      const url = crop.toDataURL('image/jpeg', 0.9)
      if (crops.size >= 4) crops.delete(crops.keys().next().value)
      crops.set(key, url)
      return url
    } catch {
      return null
    }
  }
  return null
}

const placeStockCanvas = (artwork, canvas) => {
  canvas.setAttribute(ReaderPaperStockCanvasAttribute, 'true')
  canvas.setAttribute('aria-hidden', 'true')
  for (const [name, value] of Object.entries({
    position: 'absolute', left: '0px', top: '0px', width: '100%', height: '100%', display: 'block', 'pointer-events': 'none',
  })) canvas.style.setProperty(name, value, 'important')
  const current = artwork.querySelector?.(`[${ReaderPaperStockCanvasAttribute}]`)
  if (current === canvas) return
  if (current) current.replaceWith(canvas)
  else artwork.append(canvas)
}

export const readerCssLength = (value, total) => {
  const text = String(value ?? '').trim()
  const number = Number.parseFloat(text)
  if (!Number.isFinite(number)) return total
  return text.endsWith('%') ? total * number / 100 : number
}

/**
 * Puts one page's stock paper into `artwork` as a canvas the page's CSS size (`width`/`height` may
 * be CSS lengths relative to the viewport). The canvas carries its signature and paint state, so the
 * paper split fingerprint (#58) changes when the paper does.
 */
export const paintReaderPaperStockArtwork = (artwork, {
  stock, key, width, height, viewportWidth, viewportHeight, textureUrl = '', textureAlpha = ReaderPaperStockTextureAlpha.bundled, spine = null,
}) => {
  if (!artwork) return null
  const w = Math.max(1, Math.round(readerCssLength(width, viewportWidth)))
  const h = Math.max(1, Math.round(readerCssLength(height, viewportHeight)))
  const name = normalizePaperStock(stock)
  const url = name === 'polymer' ? '' : textureUrl
  const pooled = Boolean(url) && stockPool.urls.includes(url)
  const signature = `${name}|${key}|${w}x${h}|${url}|${textureAlpha}|${spine || ''}|${pooled ? paperHash(stockPool.key) : ''}`
  const existing = artwork.querySelector?.(`[${ReaderPaperStockCanvasAttribute}]`)
  if (existing?.dataset.navicPaperStockKey === signature) return existing
  let canvas = stockCanvases.get(signature)
  if (canvas) {
    if (canvas.isConnected) {
      const copy = document.createElement('canvas')
      copy.width = canvas.width
      copy.height = canvas.height
      copy.getContext('2d', ReaderPaperCanvasContext).drawImage(canvas, 0, 0)
      copy.dataset.navicPaperStockKey = signature
      copy.dataset.navicPaperStockState = canvas.dataset.navicPaperStockState
      canvas = copy
    } else {
      rememberStockCanvas(signature, canvas)
    }
    placeStockCanvas(artwork, canvas)
    return canvas
  }
  canvas = document.createElement('canvas')
  canvas.width = w
  canvas.height = h
  canvas.dataset.navicPaperStockKey = signature
  const texture = stockTexture(url)
  const paint = () => {
    if (canvas.dataset.navicPaperStockKey !== signature) return
    const pending = [texture, ...(pooled ? stockPoolPending() : [])].find(item => item?.state === 'pending')
    const ready = !pending
    drawReaderPaperStock(canvas, {
      stock: name, key, width: w, height: h,
      texture: texture?.state === 'ready' ? texture.image : null,
      textureAlpha, spine,
    })
    canvas.dataset.navicPaperStockState = ready ? 'ready' : 'pending'
    if (ready) rememberStockCanvas(signature, canvas)
    else pending.waiters.add(paint)
  }
  paint()
  placeStockCanvas(artwork, canvas)
  return canvas
}
