// Paper by period (stock) and marks by genre (effects): every deterministic decision lives here.
// Pure and DOM-free so the reader runtime and the HTML tuning lab
// (docs/superpowers/prototypes/reader-paper-styles/) share it exactly.
// Spec: docs/superpowers/specs/2026-11-30-reader-paper-styles-design.md

// Paper canvases are CPU-backed: the live page-turn capture draws the WebView into a software
// bitmap, which cannot read GPU-accelerated canvases (the landing page curled without paper).
export const ReaderPaperCanvasContext = Object.freeze({ willReadFrequently: true })

export const PaperStocks = Object.freeze(['vellum', 'rag', 'pulp', 'modern', 'polymer', 'austerity'])
export const PaperEffects = Object.freeze(['blood', 'water', 'soot', 'wear', 'ink'])
export const PaperDefaultStock = 'modern'
// The stock is the reader's whole look (the reader themes were dropped, owner 2026-12-01): the page
// colour under the donor texture, grain, edge toning, foxing, and `ink`, the density at which media
// prints into the paper. Values agreed on the tuning lab (reader-paper-styles/index.html).
export const PaperInk = '#262220'
export const PaperStockBase = Object.freeze({
  vellum: Object.freeze({ rgb: [254, 244, 246], grain: 0.06, edge: 0.16, foxing: 0, ink: 0.9, accent: '#8a5a2b' }),
  rag: Object.freeze({ rgb: [242, 233, 212], grain: 0.05, edge: 0.14, foxing: 0.6, ink: 0.9, accent: '#8a5a2b' }),
  pulp: Object.freeze({ rgb: [233, 219, 193], grain: 0.08, edge: 0.24, foxing: 0.15, ink: 0.84, accent: '#8a5526' }),
  modern: Object.freeze({ rgb: [250, 247, 240], grain: 0.03, edge: 0.06, foxing: 0, ink: 0.95, accent: '#5b6fed' }),
  polymer: Object.freeze({ rgb: [244, 247, 250], grain: 0, edge: 0, foxing: 0, ink: 0.97, accent: '#8b5cf6' }),
  austerity: Object.freeze({ rgb: [225, 217, 200], grain: 0.09, edge: 0.10, foxing: 0, ink: 0.82, accent: '#6e6e6e' }),
})
// Every effect is drawn procedurally (navic-reader-paper-draw.js); `variant` picks the family.
// Edge-soaked water and scorched soot are not families: the event's `edge` decides those.
export const PaperBloodFamilies = Object.freeze(['drop', 'spatter', 'drip', 'smear', 'mist', 'pool'])
export const PaperWaterFamilies = Object.freeze(['bloom', 'ring', 'drops'])
export const PaperSootFamilies = Object.freeze(['print', 'smudge'])

// Placeholder values until the owner agrees them on the tuning lab; the agreed values arrive as
// each Bindery folder's params.json and override these field by field.
export const PaperDefaultParams = Object.freeze({
  stocks: {
    vellum: { porosity: 0.5, showThrough: 0.07, ghost: 0, highlight: { rgb: [140, 46, 30], alpha: { light: 0.24, sepia: 0.28, dark: 0.42 }, blend: 'multiply', shape: 'wash' } },
    rag: { porosity: 0.5, showThrough: 0.04, ghost: 0, highlight: { rgb: [92, 74, 58], alpha: { light: 0.5, sepia: 0.55, dark: 0.6 }, blend: 'multiply', shape: 'underline' } },
    pulp: { porosity: 0.8, showThrough: 0.04, ghost: 0, highlight: { rgb: [236, 196, 52], alpha: { light: 0.38, sepia: 0.42, dark: 0.36 }, blend: 'multiply', shape: 'wash' } },
    modern: { porosity: 0.5, showThrough: 0, ghost: 0, highlight: { rgb: [246, 195, 67], alpha: { light: 0.4, sepia: 0.4, dark: 0.4 }, blend: 'normal', shape: 'wash' } },
    polymer: { porosity: 0, showThrough: 0, ghost: 0.14, hexCellPx: 2.8, hexContrast: 0.025, // Owner: "some clean purple shadow under the words, like background light".
      highlight: { rgb: [139, 92, 246], alpha: { light: 0.5, sepia: 0.5, dark: 0.6 }, blend: 'normal', shape: 'backlight' } },
    austerity: { porosity: 0.8, showThrough: 0, ghost: 0, highlight: { rgb: [110, 110, 110], alpha: { light: 0.3, sepia: 0.32, dark: 0.45 }, blend: 'multiply', shape: 'bar' } },
  },
  effects: {
    blood: { event: true, eventRate: 1 / 7, strength: 0.55, strengthJitter: 0.3, seeps: true, seepDecay: 0.55, seepPages: 3, blurPx: 0.5, blurStepPx: 2.5, scale: 1, variants: 12, freshPercent: 8,
      // Owner: much more variation in shapes and sizes. Sizes skew small with the odd big splash;
      // shapes squash along a random axis; an event can throw smaller satellite splats nearby.
      scaleMin: 0.3, scaleMax: 2, scaleSkew: 1.8, stretchMin: 0.45, clusterMax: 3,
      // A share of events soak in from a border (overlay assets), seeping through the next leaves.
      edgeShare: 0.3, edgeDepthMin: 0.06, edgeDepthMax: 0.3, edgeExtentMin: 0.25, edgeExtentMax: 0.8, tideLinesMax: 2 },
    // Water: tide-lined blooms, broken cup rings and rimmed drops in the margins, or a stain soaked
    // in from a page border (edgeShare of events) that goes through the next leaves.
    water: { event: true, eventRate: 1 / 8, strength: 0.55, strengthJitter: 0.3, seeps: true, seepDecay: 0.75, seepPages: 3, blurPx: 0.3, blurStepPx: 1.2, scale: 1, variants: 3, freshPercent: 0,
      scaleMin: 0.4, scaleMax: 1.8, scaleSkew: 1.4, stretchMin: 0.7, clusterMax: 2,
      edgeShare: 0.45, edgeDepthMin: 0.08, edgeDepthMax: 0.4, edgeExtentMin: 0.3, edgeExtentMax: 1, tideLinesMax: 3 },
    // Soot: sooty fingerprints and ash smudges in the margins, or a scorch burnt in from an edge.
    soot: { event: true, eventRate: 1 / 7, strength: 0.5, strengthJitter: 0.3, seeps: false, seepDecay: 0, seepPages: 0, blurPx: 0.3, blurStepPx: 0, scale: 0.8, variants: 2, freshPercent: 0,
      scaleMin: 0.4, scaleMax: 1.2, scaleSkew: 1.3, stretchMin: 0.6, clusterMax: 1,
      edgeShare: 0.35, edgeDepthMin: 0.02, edgeDepthMax: 0.07, edgeExtentMin: 0.08, edgeExtentMax: 0.3, tideLinesMax: 0 },
    // Wear is a whole-book modifier: real border damage (fray, chips, tears, dog-ears, thumb grime,
    // creases) decided per page by paperWearForPage, never a vignette.
    wear: { event: false, edgeBoost: 0.6, creaseOpacity: 0.12, fray: 0.5, chipMax: 3, tearRate: 0.08, dogEarRate: 0.2, thumb: 0.5, creaseRate: 0.15, foxing: 0.5 },
  },
})

const MarkSizeFraction = 0.18
const MarkMinScale = 0.5
const MarkMinSidePx = 24
const MarkMinVisibleFraction = 0.03
const MarkPadPx = 4
const SatelliteMinSidePx = 10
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

const clamp01 = value => Math.min(1, Math.max(0, Number.isFinite(value) ? value : 0))

// Size factor: uniform 0.75-1.25 unless the effect widens it; scaleSkew > 1 favours small marks.
const eventScale = (params, u) => {
  const min = Number(params.scaleMin ?? 0.75)
  const max = Number(params.scaleMax ?? 1.25)
  const skew = Math.max(0.1, Number(params.scaleSkew) || 1)
  return (min + (max - min) * u ** skew) * (Number(params.scale) || 1)
}

// Smaller splats thrown around the main one: each its own shape, size, turn and direction.
const eventSatellites = (key, params, variants) => {
  const max = Math.max(0, Math.floor(Number(params.clusterMax) || 0))
  const count = Math.floor(unit(key, 'cluster') * (max + 1))
  const out = []
  for (let i = 0; i < count; i++) {
    const k = `${key}|sat${i}`
    out.push({
      variant: paperHash(`${k}|variant`) % variants,
      size: 0.2 + 0.45 * unit(k, 'size'),
      angle: unit(k, 'angle') * Math.PI * 2,
      distance: 0.45 + 0.6 * unit(k, 'distance'),
      rotationDeg: Math.round(unit(k, 'rotation') * 360),
      mirror: unit(k, 'mirror') < 0.5,
      stretch: 1 - (1 - clamp01(Number(params.stretchMin ?? 1))) * unit(k, 'stretch'),
    })
  }
  return out
}

// Edge stain geometry: which border, where along it (0 = spine end, or top for the fore-edge),
// how much of it and how deep it soaks in (fractions of the page's short side).
const EdgeSides = Object.freeze(['top', 'bottom', 'outer'])
const eventEdge = (key, params) => {
  const extentMin = Number(params.edgeExtentMin ?? 0.2), extentMax = Number(params.edgeExtentMax ?? 0.8)
  const depthMin = Number(params.edgeDepthMin ?? 0.05), depthMax = Number(params.edgeDepthMax ?? 0.2)
  const extent = extentMin + (extentMax - extentMin) * unit(key, 'edge-extent')
  const side = EdgeSides[paperHash(`${key}|edge-side`) % EdgeSides.length]
  // Liquid and fire favour the outer corners: half the stains are pushed against one.
  const cornered = unit(key, 'edge-corner') < 0.5
  const cornerAt = side === 'outer' ? (unit(key, 'edge-end') < 0.5 ? extent / 2 : 1 - extent / 2) : 1 - extent / 2
  return {
    side,
    at: cornered ? cornerAt : extent / 2 + (1 - extent) * unit(key, 'edge-at'),
    extent,
    depth: depthMin + (depthMax - depthMin) * unit(key, 'edge-depth'),
    tideLines: Math.floor(unit(key, 'edge-tides') * (Math.max(0, Math.floor(Number(params.tideLinesMax) || 0)) + 1)),
  }
}

// Page-space box of an edge stain (for clipping and tests); `outer` is the fore-edge side.
const edgeRect = (edge, box, outer) => {
  const short = Math.min(box.w, box.h)
  const depth = Math.round(edge.depth * short * 1.35)
  if (edge.side === 'outer') {
    const h = Math.round(edge.extent * box.h)
    return { x: outer === 'left' ? 0 : box.w - depth, y: Math.round(edge.at * box.h - h / 2), w: depth, h }
  }
  const w = Math.round(edge.extent * box.w)
  const centre = outer === 'left' ? box.w - edge.at * box.w : edge.at * box.w
  return { x: Math.round(centre - w / 2), y: edge.side === 'top' ? 0 : box.h - depth, w, h: depth }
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
    scale: eventScale(params, unit(key, 'scale')),
    // 1 = round; lower squashes the mark along its rotated axis (it never grows past its square).
    stretch: 1 - (1 - clamp01(Number(params.stretchMin ?? 1))) * unit(key, 'stretch'),
    satellites: eventSatellites(key, params, variants),
    strength: (Number(params.strength) || 0) * (1 - jitter * unit(key, 'strength')),
    edge: unit(key, 'edge') < (Number(params.edgeShare) || 0) ? eventEdge(key, params) : null,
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

// A satellite sits around the main mark's centre; it is dropped if it would touch the text block
// (plus pad) or fall off the page entirely.
const placeSatellite = (satellite, main, pageBox, textBox) => {
  const side = Math.floor(main.w * satellite.size)
  if (side < SatelliteMinSidePx) return null
  const cx = main.x + main.w / 2 + Math.cos(satellite.angle) * satellite.distance * main.w
  const cy = main.y + main.h / 2 + Math.sin(satellite.angle) * satellite.distance * main.h
  const rect = { x: Math.round(cx - side / 2), y: Math.round(cy - side / 2), w: side, h: side }
  const padded = { x: textBox.x - MarkPadPx, y: textBox.y - MarkPadPx, w: textBox.w + 2 * MarkPadPx, h: textBox.h + 2 * MarkPadPx }
  if (overlaps(rect, padded) || !overlaps(rect, pageBox)) return null
  return rect
}

const overlaps = (a, b) => a.x < b.x + b.w && a.x + a.w > b.x && a.y < b.y + b.h && a.y + a.h > b.y

const validBox = box => box && [box.x ?? 0, box.y ?? 0, box.w, box.h].every(Number.isFinite) && box.w > 0 && box.h > 0

export const paperMarksForPage = ({
  bookKey = '',
  pageIndex = 0,
  effects = [],
  effectParams = {},
  stockParams = {},
  pageBox = null,
  textBox = null,
  outer = 'right',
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
      const strength = event.strength * decay ** k
      if (k > 0 && !(strength > 0.005)) continue
      const blurPx = (Number(params.blurPx) || 0) + k * (Number(params.blurStepPx) || 0)
      const seed = `${bookKey}|${effect}|${sourcePage}`
      if (event.edge) {
        // Soaked in from the border, it goes through the stack in the same place (positions are
        // relative to spine and fore-edge), so following leaves carry it unmirrored. It may reach
        // under the text, faintly, as real water damage does.
        marks.push({
          // rotation (0/180 by half-turns) and mirror only pick how a full-page overlay is laid down.
          effect, sourcePage, k, part: 0, strength, blurPx, mirror: event.mirror,
          rect: edgeRect(event.edge, box, outer), edge: event.edge,
          variant: event.variant, rotationDeg: event.rotationDeg < 180 ? 0 : 180, stretch: 1, tint: event.tint, seed,
        })
        continue
      }
      const rect = placeMark(event, box, textBox)
      if (!rect) continue
      // Seepage shows the reverse of the stain: odd pages mirror every part of it across the
      // page's vertical axis. Renderers rotate and then mirror in the mark's own frame, so a
      // page-space mirror is a toggled mirror with the rotation negated (otherwise a rotated
      // drip would come out upside down).
      const reverse = k % 2 === 1
      const flip = mirror => reverse ? !mirror : mirror
      const turn = rotationDeg => reverse ? (360 - rotationDeg) % 360 : rotationDeg
      const parts = [{ part: 0, rect, variant: event.variant, rotationDeg: event.rotationDeg, mirror: event.mirror, stretch: event.stretch }]
      event.satellites.forEach((satellite, index) => {
        const satelliteRect = placeSatellite(satellite, rect, box, textBox)
        if (satelliteRect) parts.push({ part: index + 1, rect: satelliteRect, ...satellite })
      })
      for (const part of parts) {
        marks.push({
          effect,
          sourcePage,
          k,
          part: part.part,
          strength,
          blurPx,
          mirror: flip(part.mirror),
          rect: part.rect,
          variant: part.variant,
          rotationDeg: turn(part.rotationDeg),
          stretch: part.stretch,
          tint: event.tint,
          seed: `${seed}|${part.part}`,
        })
      }
    }
  }
  return marks
}

// Wear for one page. Damage a real book shares across neighbouring leaves is keyed by book
// (where the thumb dirties the fore-edge) or by runs of pages (a dog-ear folds 1-3 leaves).
export const paperWearForPage = ({ bookKey = '', pageIndex = 0, params = null } = {}) => {
  if (!params || !(pageIndex >= 0)) return null
  const key = `${bookKey}|wear|${pageIndex}`
  const chips = []
  const chipCount = Math.floor(unit(key, 'chips') * (Math.max(0, Math.floor(Number(params.chipMax) || 0)) + 1))
  for (let i = 0; i < chipCount; i++) {
    const k = `${key}|chip${i}`
    chips.push({
      side: EdgeSides[paperHash(`${k}|side`) % EdgeSides.length],
      at: unit(k, 'at'),
      depth: 0.004 + 0.016 * unit(k, 'depth'),
      width: 0.02 + 0.06 * unit(k, 'width'),
      // Lopsided flanks, rounded (low) to pointed (high) profile, ragged floor phase.
      skew: unit(k, 'skew') * 2 - 1,
      power: 0.5 + 1.4 * unit(k, 'power'),
      phase: unit(k, 'phase') * Math.PI * 2,
    })
  }
  const tears = []
  if (unit(key, 'tear') < (Number(params.tearRate) || 0)) {
    tears.push({
      side: EdgeSides[paperHash(`${key}|tear-side`) % EdgeSides.length],
      at: 0.15 + 0.7 * unit(key, 'tear-at'),
      length: 0.02 + 0.045 * unit(key, 'tear-length'),
      angleDeg: Math.round((unit(key, 'tear-angle') - 0.5) * 50),
    })
  }
  // A dog-ear folds one leaf's corner forward: its front page shows the flap lying on the page,
  // its back page shows the corner missing. Leaves are (even, odd) page pairs.
  const RunPages = 6
  const block = Math.floor(pageIndex / RunPages)
  const earKey = `${bookKey}|wear|ear${block}`
  let dogEar = null
  if (unit(earKey, 'ear') < (Number(params.dogEarRate) || 0)) {
    const start = block * RunPages + 2 * Math.floor(unit(earKey, 'start') * 3)
    if (pageIndex === start || pageIndex === start + 1) {
      // Unequal legs give a fold at its own angle (about 25-65 degrees); bend bows the fold line.
      const size = 0.07 + 0.07 * unit(earKey, 'size')
      const angle = (25 + 40 * unit(earKey, 'angle')) * Math.PI / 180
      dogEar = {
        corner: unit(earKey, 'corner') < 0.65 ? 'top' : 'bottom',
        size,
        legAlong: size * Math.SQRT2 * Math.cos(angle),
        legDown: size * Math.SQRT2 * Math.sin(angle),
        bend: (unit(earKey, 'bend') - 0.5) * 0.16,
        under: pageIndex === start + 1,
      }
    }
  }
  const creases = []
  if (unit(key, 'crease') < (Number(params.creaseRate) || 0)) {
    creases.push({
      corner: unit(key, 'crease-corner') < 0.5 ? 'top' : 'bottom',
      at: 0.4 * unit(key, 'crease-at'),
      length: 0.08 + 0.17 * unit(key, 'crease-length'),
      curve: (unit(key, 'crease-curve') - 0.5) * 0.6,
    })
  }
  return {
    seed: paperHash(key),
    fray: Math.max(0, Number(params.fray) || 0) * 0.012,
    edge: Math.max(0, Number(params.edgeBoost) || 0),
    chips,
    tears,
    dogEar,
    thumb: Math.max(0, Number(params.thumb) || 0),
    thumbAt: 0.5 + 0.3 * unit(`${bookKey}|wear`, 'thumb'),
    foxing: Math.max(0, Number(params.foxing ?? 0.5) || 0),
    creases,
    creaseOpacity: Math.max(0, Number(params.creaseOpacity) || 0),
  }
}

export const paperHighlightStyle = stockParams => {
  const highlight = stockParams?.highlight || PaperDefaultParams.stocks.modern.highlight
  const rgb = Array.isArray(highlight.rgb) && highlight.rgb.length === 3 ? highlight.rgb : [246, 195, 67]
  const alpha = Number(highlight.alpha?.light ?? highlight.alpha ?? 0.4)
  return {
    color: `rgba(${rgb.map(v => Math.round(v)).join(', ')}, ${Math.round(alpha * 1000) / 1000})`,
    // Every stock is a light sheet (the themes are gone): take the light-paper blend.
    blend: (typeof highlight.blend === 'object' ? highlight.blend?.light : highlight.blend) || 'normal',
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
