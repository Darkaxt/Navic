// Printed media (Task 7c): the lab's printPlate (docs/superpowers/prototypes/reader-paper-styles/
// index.html) for every picture in a content document, so pictures print into the paper instead of
// sitting on it as white boxes.
//
// The paper (stock colour, grain, foxing) is drawn under the page's content, so an opaque picture
// would always cover it. Each picture is therefore turned into ink on transparency once, at its
// displayed size: per channel, divide by the picture's ground (the mean of its brightest 2%; dark
// plates skip this) and lay the stock's ink veil, giving V; then alpha = 1 - min(V) and colour =
// stock x (V - min V) / alpha. Drawn normally over paper of the stock colour that is exactly
// paper x V, the lab's multiply; light areas go transparent and show the real grain under them.
// Values agreed on the lab (eBook Backend, 2026-12-01).
import { PaperStockBase, normalizePaperStock } from './navic-reader-paper-effects.js'

export const PlateGroundShare = 0.02
export const PlateGroundMin = 0.75

const luminance = (r, g, b) => 0.299 * r + 0.587 * g + 0.114 * b

/**
 * The picture's ground from RGBA pixels: the mean colour (0..1 per channel) of the brightest
 * PlateGroundShare of opaque pixels, or white when that ground is darker than PlateGroundMin (dark
 * plates keep their colours; they are only veiled and printed).
 */
export const readerPlateGround = data => {
  const hist = new Uint32Array(256)
  let n = 0
  for (let i = 0; i < data.length; i += 4) {
    if (data[i + 3] < 128) continue
    hist[Math.round(luminance(data[i], data[i + 1], data[i + 2]))]++
    n++
  }
  if (n === 0) return [1, 1, 1]
  let cut = 255
  let seen = 0
  while (cut > 0 && seen + hist[cut] < n * PlateGroundShare) seen += hist[cut--]
  const sum = [0, 0, 0]
  let count = 0
  for (let i = 0; i < data.length; i += 4) {
    if (data[i + 3] < 128 || luminance(data[i], data[i + 1], data[i + 2]) < cut - 0.5) continue
    sum[0] += data[i]; sum[1] += data[i + 1]; sum[2] += data[i + 2]
    count++
  }
  const ground = sum.map(value => value / count / 255)
  return luminance(...ground) >= PlateGroundMin ? ground : [1, 1, 1]
}

/** Prints RGBA pixels in place as ink on transparency for the given ground and stock. */
export const readerPrintPixels = (data, ground, stock) => {
  const base = PaperStockBase[normalizePaperStock(stock)]
  const ink = base.ink
  const level = ground.map(value => 1 / Math.max(value, 1 / 255))
  const v = [0, 0, 0]
  for (let i = 0; i < data.length; i += 4) {
    const alpha = data[i + 3]
    if (alpha === 0) continue
    for (let c = 0; c < 3; c++) v[c] = ink * Math.min(1, data[i + c] / 255 * level[c]) + 1 - ink
    const m = Math.min(v[0], v[1], v[2])
    const a = 1 - m
    if (a * alpha < 0.5) {
      data[i + 3] = 0
      continue
    }
    for (let c = 0; c < 3; c++) data[i + c] = Math.round(base.rgb[c] * (v[c] - m) / a)
    data[i + 3] = Math.round(alpha * a)
  }
  return data
}

const PrintSourceAttribute = 'data-navic-print-source'
const PrintStockAttribute = 'data-navic-print-stock'
const PrintedUrls = new WeakMap()
// Prints still running per document, so a page raster can wait for them instead of capturing
// the unprinted picture.
const PendingPrints = new WeakMap()

const trackPrint = doc => {
  let finish
  const done = new Promise(resolve => { finish = resolve })
  let pending = PendingPrints.get(doc)
  if (!pending) PendingPrints.set(doc, pending = new Set())
  pending.add(done)
  return () => {
    pending.delete(done)
    finish()
  }
}

/** Resolves once every picture print started in the document has shown (or given up). */
export const readerDocumentPrintsSettled = doc =>
  Promise.all(Array.from(PendingPrints.get(doc) || []))

export const ReaderPrintWaitMillis = 4000

/**
 * Waits (at most ReaderPrintWaitMillis) for the prints of every document a foliate view shows,
 * so a page captured from it holds printed pictures. True when there were prints to wait for.
 */
export const waitForReaderViewPrints = async view => {
  const docs = (view?.renderer?.getContents?.() || []).map(content => content?.doc).filter(Boolean)
  if (!docs.some(doc => PendingPrints.get(doc)?.size > 0)) return false
  let timer
  await Promise.race([
    Promise.all(docs.map(readerDocumentPrintsSettled)),
    new Promise(resolve => { timer = setTimeout(resolve, ReaderPrintWaitMillis) }),
  ])
  clearTimeout(timer)
  return true
}

// Displayed size in device pixels, never above the picture's own size or the screen.
const printSize = image => {
  const view = image.ownerDocument.defaultView
  const dpr = Math.max(1, Number(view?.devicePixelRatio) || 1)
  const rect = image.getBoundingClientRect?.() || { width: 0, height: 0 }
  const screenSide = Math.max(Number(view?.screen?.width) || 0, Number(view?.screen?.height) || 0) * dpr || 4096
  const shown = rect.width > 0 ? rect.width * dpr : image.naturalWidth
  const scale = Math.min(1, shown / image.naturalWidth, screenSide / Math.max(image.naturalWidth, image.naturalHeight))
  return [Math.max(1, Math.round(image.naturalWidth * scale)), Math.max(1, Math.round(image.naturalHeight * scale))]
}

const printImage = (image, source, stock, finish) => {
  const doc = image.ownerDocument
  const [width, height] = printSize(image)
  const canvas = doc.createElement('canvas')
  canvas.width = width
  canvas.height = height
  let pixels
  try {
    const context = canvas.getContext('2d', { willReadFrequently: true })
    context.drawImage(source, 0, 0, width, height)
    pixels = context.getImageData(0, 0, width, height)
    readerPrintPixels(pixels.data, readerPlateGround(pixels.data), stock)
    context.putImageData(pixels, 0, 0)
  } catch {
    // A picture the page may not read (another origin) stays as it is.
    finish()
    return
  }
  canvas.toBlob(blob => {
    if (!blob || image.getAttribute(PrintStockAttribute) !== stock) {
      finish()
      return
    }
    const url = URL.createObjectURL(blob)
    const previous = PrintedUrls.get(image)
    PrintedUrls.set(image, url)
    // The old picture stays on screen until the printed one has decoded.
    const shown = () => {
      if (previous) URL.revokeObjectURL(previous)
      finish()
    }
    image.addEventListener('load', shown, { once: true })
    image.addEventListener('error', finish, { once: true })
    image.src = url
  }, 'image/png')
}

/**
 * Prints every picture of a content document into the given stock, once per picture and stock.
 * A picture keeps its original source, so a new stock reprints from it.
 */
export const printReaderDocumentMedia = (doc, stock) => {
  if (!doc?.body) return 0
  const key = normalizePaperStock(stock)
  const images = Array.from(doc.querySelectorAll('img'))
  for (const image of images) {
    if (image.getAttribute(PrintStockAttribute) === key) continue
    image.setAttribute(PrintStockAttribute, key)
    const finish = trackPrint(doc)
    const original = image.getAttribute(PrintSourceAttribute)
    if (original) {
      const source = new (doc.defaultView.Image)()
      source.onload = () => {
        if (image.getAttribute(PrintStockAttribute) === key) printImage(image, source, key, finish)
        else finish()
      }
      source.onerror = finish
      source.src = original
      continue
    }
    const start = () => {
      if (image.getAttribute(PrintStockAttribute) !== key || image.hasAttribute(PrintSourceAttribute) ||
        !(image.naturalWidth > 0)) {
        finish()
        return
      }
      image.setAttribute(PrintSourceAttribute, image.currentSrc || image.src)
      image.removeAttribute('srcset')
      printImage(image, image, key, finish)
    }
    if (image.complete) start()
    else {
      image.addEventListener('load', start, { once: true })
      image.addEventListener('error', finish, { once: true })
    }
  }
  return images.length
}
