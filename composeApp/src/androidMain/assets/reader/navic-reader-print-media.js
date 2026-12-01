// Printed media (Task 7c): the lab's printPlate (docs/superpowers/prototypes/reader-paper-styles/
// index.html) for every picture in a content document, so pictures print into the paper instead of
// sitting on it as white boxes.
//
// Each picture gets its own SVG colour filter: per channel, divide by the picture's ground (the mean
// of its brightest 2%), clamp, lay the stock's ink veil (white at 1 - ink), then take the stock colour.
// The paper layer multiplies over everything with the paper divided by the stock colour, so a picture
// ends as paper x levelled, veiled picture: the lab's print. A filter, not a replaced image, so layout
// never changes and nothing waits for a second decode. Values agreed on the lab (eBook Backend,
// 2026-12-01). Lab difference: the lab softens the paper grain under a picture's light areas (a 3 px
// blur of the page through a mask); here the paper's own grain shows there.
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

/** The two linear stages of the print, per channel: levelling, then veil and stock colour. */
export const readerPrintTransfer = (ground, stock) => {
  const base = PaperStockBase[normalizePaperStock(stock)]
  return {
    level: ground.map(value => 1 / Math.max(value, 1 / 255)),
    slope: base.rgb.map(value => base.ink * value / 255),
    intercept: base.rgb.map(value => (1 - base.ink) * value / 255),
  }
}

const SvgNs = 'http://www.w3.org/2000/svg'
export const ReaderPrintFiltersAttribute = 'data-navic-print-filters'
const PrintFilterAttribute = 'data-navic-print-filter'
const PrintGroundAttribute = 'data-navic-print-ground'
const PrintMediaSelector = 'img, svg image'
const LivingGreyAttribute = 'data-navic-living-grey'
const GroundSampleSide = 256

const filterHost = doc => {
  let host = doc.body?.querySelector?.(`svg[${ReaderPrintFiltersAttribute}]`)
  if (host) return host
  host = doc.createElementNS(SvgNs, 'svg')
  host.setAttribute(ReaderPrintFiltersAttribute, 'true')
  host.setAttribute('aria-hidden', 'true')
  host.setAttribute('width', '0')
  host.setAttribute('height', '0')
  host.setAttribute('style', 'position:absolute!important;width:0!important;height:0!important;overflow:hidden!important;pointer-events:none!important')
  doc.body?.append(host)
  return host
}

const transferStage = (doc, values) => {
  const stage = doc.createElementNS(SvgNs, 'feComponentTransfer')
  for (const [index, channel] of ['R', 'G', 'B'].entries()) {
    const func = doc.createElementNS(SvgNs, `feFunc${channel}`)
    func.setAttribute('type', 'linear')
    func.setAttribute('slope', values.slope[index].toFixed(5))
    func.setAttribute('intercept', (values.intercept?.[index] ?? 0).toFixed(5))
    stage.append(func)
  }
  return stage
}

const writeFilter = (doc, id, ground, stock) => {
  const host = filterHost(doc)
  let filter = host.querySelector(`[id="${id}"]`)
  if (!filter) {
    filter = doc.createElementNS(SvgNs, 'filter')
    filter.setAttribute('id', id)
    filter.setAttribute('color-interpolation-filters', 'sRGB')
    filter.setAttribute('x', '0'); filter.setAttribute('y', '0')
    filter.setAttribute('width', '1'); filter.setAttribute('height', '1')
    filter.setAttribute('filterUnits', 'objectBoundingBox')
    host.append(filter)
  }
  const transfer = readerPrintTransfer(ground, stock)
  filter.replaceChildren(
    transferStage(doc, { slope: transfer.level }),
    transferStage(doc, { slope: transfer.slope, intercept: transfer.intercept }),
  )
}

const pictureGround = image => {
  const width = image.naturalWidth || image.width?.baseVal?.value || 0
  const height = image.naturalHeight || image.height?.baseVal?.value || 0
  if (!(width > 0) || !(height > 0)) return null
  const scale = Math.min(1, GroundSampleSide / Math.max(width, height))
  const canvas = image.ownerDocument.createElement('canvas')
  canvas.width = Math.max(1, Math.round(width * scale))
  canvas.height = Math.max(1, Math.round(height * scale))
  try {
    const context = canvas.getContext('2d', { willReadFrequently: true })
    context.drawImage(image, 0, 0, canvas.width, canvas.height)
    return readerPlateGround(context.getImageData(0, 0, canvas.width, canvas.height).data)
  } catch {
    // A picture the page may not read (another origin) is printed without levelling.
    return [1, 1, 1]
  }
}

const applyFilterStyle = (image, id) => {
  const value = image.hasAttribute(LivingGreyAttribute) ? `grayscale(1) url(#${id})` : `url(#${id})`
  if (image instanceof image.ownerDocument.defaultView.SVGElement) image.setAttribute('filter', `url(#${id})`)
  else image.style.setProperty('filter', value, 'important')
}

/**
 * Prints every picture of a content document into the given stock. Safe to call again (a new stock
 * rewrites the filters; a picture keeps its measured ground).
 */
export const printReaderDocumentMedia = (doc, stock) => {
  if (!doc?.body) return 0
  const images = Array.from(doc.querySelectorAll(PrintMediaSelector))
  if (images.length === 0) return 0
  let next = doc.querySelectorAll(`[${PrintFilterAttribute}]`).length
  for (const image of images) {
    let id = image.getAttribute(PrintFilterAttribute)
    if (!id) {
      id = `navic-print-${next++}`
      image.setAttribute(PrintFilterAttribute, id)
    }
    const known = image.getAttribute(PrintGroundAttribute)
    writeFilter(doc, id, known ? known.split(',').map(Number) : [1, 1, 1], stock)
    applyFilterStyle(image, id)
    if (known) continue
    const measure = () => {
      if (image.getAttribute(PrintFilterAttribute) !== id) return
      const ground = pictureGround(image)
      if (!ground) return
      image.setAttribute(PrintGroundAttribute, ground.map(value => value.toFixed(4)).join(','))
      writeFilter(doc, id, ground, doc.documentElement?.dataset?.navicReaderPaperStock || stock)
    }
    const loaded = image.tagName?.toLowerCase() === 'img' ? image.complete && image.naturalWidth > 0 : false
    if (loaded) measure()
    else image.addEventListener('load', measure, { once: true })
  }
  return images.length
}
