// Paper by period (stock) and marks by genre (effects): every deterministic decision lives here.
// Pure and DOM-free so the reader runtime and the HTML tuning lab
// (docs/superpowers/prototypes/reader-paper-styles/) share it exactly.
// Spec: docs/superpowers/specs/2026-11-30-reader-paper-styles-design.md

export const PaperStocks = Object.freeze(['vellum', 'rag', 'pulp', 'modern', 'polymer', 'austerity'])
export const PaperEffects = Object.freeze(['blood', 'water', 'soot', 'wear'])
export const PaperDefaultStock = 'modern'

// Placeholder values until the owner agrees them on the tuning lab; the agreed values arrive as
// each Bindery folder's params.json and override these field by field.
export const PaperDefaultParams = Object.freeze({
  stocks: {
    vellum: { porosity: 0.5, showThrough: 0.07, ghost: 0, highlight: { rgb: [140, 46, 30], alpha: { light: 0.24, sepia: 0.28, dark: 0.42 }, blend: 'multiply', shape: 'wash' } },
    rag: { porosity: 0.5, showThrough: 0.04, ghost: 0, highlight: { rgb: [92, 74, 58], alpha: { light: 0.5, sepia: 0.55, dark: 0.6 }, blend: 'multiply', shape: 'underline' } },
    pulp: { porosity: 0.8, showThrough: 0.04, ghost: 0, highlight: { rgb: [236, 196, 52], alpha: { light: 0.38, sepia: 0.42, dark: 0.36 }, blend: 'multiply', shape: 'wash' } },
    modern: { porosity: 0.5, showThrough: 0, ghost: 0, highlight: { rgb: [246, 195, 67], alpha: { light: 0.4, sepia: 0.4, dark: 0.4 }, blend: 'normal', shape: 'wash' } },
    polymer: { porosity: 0, showThrough: 0, ghost: 0.05, hexCellPx: 14, hexContrast: 0.025, highlight: { rgb: [56, 189, 248], alpha: { light: 0.3, sepia: 0.3, dark: 0.45 }, blend: 'screen', shape: 'glow' } },
    austerity: { porosity: 0.8, showThrough: 0, ghost: 0, highlight: { rgb: [110, 110, 110], alpha: { light: 0.3, sepia: 0.32, dark: 0.45 }, blend: 'multiply', shape: 'bar' } },
  },
  effects: {
    blood: { event: true, eventRate: 1 / 7, strength: 0.55, strengthJitter: 0.3, seeps: true, seepDecay: 0.55, seepPages: 3, blurPx: 0.5, blurStepPx: 2.5, scale: 1, variants: 4, freshPercent: 8 },
    water: { event: true, eventRate: 1 / 8, strength: 0.4, strengthJitter: 0.3, seeps: true, seepDecay: 0.6, seepPages: 2, blurPx: 0.5, blurStepPx: 3, scale: 1.1, variants: 4, freshPercent: 0 },
    soot: { event: true, eventRate: 1 / 7, strength: 0.45, strengthJitter: 0.3, seeps: false, seepDecay: 0, seepPages: 0, blurPx: 0.5, blurStepPx: 0, scale: 0.9, variants: 4, freshPercent: 0 },
    // Wear is a whole-book modifier on the stock's edges and creasing, not an event.
    wear: { event: false, edgeBoost: 0.35, creaseOpacity: 0.12 },
  },
})

const MarkSizeFraction = 0.18
const MarkMinScale = 0.5
const MarkMinSidePx = 24
const MarkMinVisibleFraction = 0.03
const MarkPadPx = 4
const Anchors = Object.freeze(['tl', 'tr', 'bl', 'br', 'top', 'bottom', 'outer'])

export const paperHash = text => {
  let hash = 0x811c9dc5
  const value = String(text)
  for (let index = 0; index < value.length; index++) {
    hash ^= value.charCodeAt(index)
    hash = Math.imul(hash, 0x01000193) >>> 0
  }
  return hash >>> 0
}

const unit = (...parts) => paperHash(parts.join('|')) / 4294967296

export const normalizePaperStock = value => {
  const stock = String(value ?? '').trim().toLowerCase()
  return PaperStocks.includes(stock) ? stock : PaperDefaultStock
}

export const normalizePaperEffects = values => {
  if (!Array.isArray(values)) return []
  const out = []
  for (const value of values) {
    const effect = String(value ?? '').trim().toLowerCase()
    if (PaperEffects.includes(effect) && !out.includes(effect)) out.push(effect)
  }
  return out
}

export const paperEventForPage = ({ bookKey = '', pageIndex = 0, effect = '', params = null } = {}) => {
  if (!params || params.event === false) return null
  const rate = Number(params.eventRate)
  if (!(rate > 0) || !(pageIndex >= 0)) return null
  const key = `${bookKey}|${effect}|${pageIndex}`
  if (unit(key, 'event') >= rate) return null
  const variants = Math.max(1, Math.floor(Number(params.variants) || 1))
  const jitter = Math.min(1, Math.max(0, Number(params.strengthJitter) || 0))
  return {
    effect,
    variant: paperHash(`${key}|variant`) % variants,
    anchor: Anchors[paperHash(`${key}|anchor`) % Anchors.length],
    rotationDeg: Math.round(unit(key, 'rotation') * 360),
    mirror: unit(key, 'mirror') < 0.5,
    scale: (0.75 + 0.5 * unit(key, 'scale')) * (Number(params.scale) || 1),
    strength: (Number(params.strength) || 0) * (1 - jitter * unit(key, 'strength')),
    tint: paperHash(`${key}|tint`) % 100 < (Number(params.freshPercent) || 0) ? 'fresh' : 'dried',
    alongJitter: unit(key, 'along'),
  }
}

const marginBands = (pageBox, textBox) => {
  const right = textBox.x + textBox.w
  const bottom = textBox.y + textBox.h
  return {
    top: { x: 0, y: 0, w: pageBox.w, h: textBox.y, axis: 'x' },
    bottom: { x: 0, y: bottom, w: pageBox.w, h: pageBox.h - bottom, axis: 'x' },
    left: { x: 0, y: 0, w: textBox.x, h: pageBox.h, axis: 'y' },
    right: { x: right, y: 0, w: pageBox.w - right, h: pageBox.h, axis: 'y' },
  }
}

// Candidate bands per anchor, with where along the band the mark sits: 'start', 'end' or 'middle'.
const AnchorCandidates = Object.freeze({
  tl: [['top', 'start'], ['left', 'start']],
  tr: [['top', 'end'], ['right', 'start']],
  bl: [['bottom', 'start'], ['left', 'end']],
  br: [['bottom', 'end'], ['right', 'end']],
  top: [['top', 'middle']],
  bottom: [['bottom', 'middle']],
  outer: [['right', 'middle'], ['left', 'middle']],
})

// Square rect in a margin band. Reader margins are usually narrower than a mark, so the mark may hang
// off the page edge (the renderer clips it there, like a splash cut by the trim) but its inner edge
// always stays MarkPadPx clear of the text block. Bands thinner than MarkMinVisibleFraction of the
// page's short side carry no marks.
const placeMark = (event, pageBox, textBox) => {
  const short = Math.min(pageBox.w, pageBox.h)
  const side = Math.floor(event.scale * MarkSizeFraction * short)
  if (side < MarkMinSidePx) return null
  const minVisible = MarkMinVisibleFraction * short
  const bands = marginBands(pageBox, textBox)
  for (const [bandName, along] of AnchorCandidates[event.anchor] || []) {
    const band = bands[bandName]
    const horizontal = band.axis === 'x'
    const thickness = (horizontal ? band.h : band.w) - MarkPadPx
    const length = horizontal ? band.w : band.h
    if (thickness < minVisible || length < side) continue
    // Across: centred when the band is thick enough, else flush with the text-side pad and overhanging the edge.
    const bandStart = horizontal ? band.y : band.x
    const textSide = bandName === 'top' || bandName === 'left' ? 'end' : 'start'
    const across = thickness >= side
      ? bandStart + (textSide === 'start' ? MarkPadPx : 0) + (thickness - side) / 2
      : textSide === 'end' ? bandStart + thickness - side : bandStart + MarkPadPx
    // Along: corners may overhang the side edge a little; 'middle' stays near the centre.
    const overhang = side * 0.3 * event.alongJitter
    const alongStart = along === 'start'
      ? -overhang
      : along === 'end'
        ? length - side + overhang
        : (length - side) / 2 + (event.alongJitter - 0.5) * 0.3 * (length - side)
    const x = horizontal ? band.x + alongStart : across
    const y = horizontal ? across : band.y + alongStart
    return { x: Math.round(x), y: Math.round(y), w: side, h: side }
  }
  return null
}

const validBox = box => box && [box.x ?? 0, box.y ?? 0, box.w, box.h].every(Number.isFinite) && box.w > 0 && box.h > 0

export const paperMarksForPage = ({
  bookKey = '',
  pageIndex = 0,
  effects = [],
  effectParams = {},
  stockParams = {},
  pageBox = null,
  textBox = null,
} = {}) => {
  if (!validBox(pageBox) || !validBox(textBox)) return []
  const box = { x: 0, y: 0, ...pageBox }
  const porosity = Math.max(0, Number(stockParams?.porosity) || 0)
  const marks = []
  for (const effect of normalizePaperEffects(effects)) {
    const params = effectParams?.[effect]
    if (!params || params.event === false) continue
    const seepPages = params.seeps !== false && porosity > 0 ? Math.max(0, Math.floor(Number(params.seepPages) || 0)) : 0
    const decay = (Number(params.seepDecay) || 0) * porosity
    for (let k = 0; k <= seepPages; k++) {
      const sourcePage = pageIndex - k
      if (sourcePage < 0) break
      const event = paperEventForPage({ bookKey, pageIndex: sourcePage, effect, params })
      if (!event) continue
      const rect = placeMark(event, box, textBox)
      if (!rect) continue
      const strength = event.strength * decay ** k
      if (k > 0 && !(strength > 0.005)) continue
      marks.push({
        effect,
        sourcePage,
        k,
        strength,
        blurPx: (Number(params.blurPx) || 0) + k * (Number(params.blurStepPx) || 0),
        mirror: k % 2 === 1 ? !event.mirror : event.mirror,
        rect,
        variant: event.variant,
        rotationDeg: event.rotationDeg,
        tint: event.tint,
      })
    }
  }
  return marks
}

export const paperHighlightStyle = (stockParams, themeKey = 'light') => {
  const highlight = stockParams?.highlight || PaperDefaultParams.stocks.modern.highlight
  const rgb = Array.isArray(highlight.rgb) && highlight.rgb.length === 3 ? highlight.rgb : [246, 195, 67]
  const alpha = Number(highlight.alpha?.[themeKey] ?? highlight.alpha?.light ?? 0.4)
  return {
    color: `rgba(${rgb.map(v => Math.round(v)).join(', ')}, ${Math.round(alpha * 1000) / 1000})`,
    blend: highlight.blend || 'normal',
    shape: highlight.shape || 'wash',
  }
}

// Agreed params (params.json from Bindery) override the defaults field by field.
export const paperMergedParams = (defaults, overrides) => {
  if (!overrides || typeof overrides !== 'object') return defaults
  const merged = { ...defaults }
  for (const [key, value] of Object.entries(overrides)) {
    merged[key] = value && typeof value === 'object' && !Array.isArray(value) && defaults?.[key] && typeof defaults[key] === 'object'
      ? { ...defaults[key], ...value }
      : value
  }
  return merged
}
