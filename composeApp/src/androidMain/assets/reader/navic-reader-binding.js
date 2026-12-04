// The open book's case around the pages (owner-agreed binding lab,
// docs/superpowers/prototypes/reader-book-binding/index.html, values of 2026-12-02/03).
// The case art (kit) comes from Bindery's paper plan v5 `binding` block, stored by the app and
// mapped role -> URL in `paperPlan.binding.images` (left, left-mask, left-worn, left-burnt, spine...).
// A book without a kit keeps the plain board strip. Lengths are in CSS px; the lab's tablet px
// (2960 x 1848) scale by the screen's long side.

export const ReaderBindingLabWidth = 2960
export const ReaderBindingFramePx = 24
// Page block: 10% of the library cover's thickness on screen (calibrated on The Way of Kings).
export const ReaderBindingBlockScreenScale = 0.1
export const ReaderBindingStitchPages = 16
// Case wear from the book's paper effects: normal wear 100%, liquid and burn at the maximum (200%).
export const ReaderBindingCaseWearScale = Object.freeze({ wear: 1, liquid: 2, burn: 2 })

// Per-kit lab preset values (paper -> cloth, pulp -> paperback, sized -> leather, polymer -> slate).
const ReaderBindingKitLook = Object.freeze({
  cloth: { minBlock: 3, bottom: 3, headband: ['#c9a24a', '#7a2420'], gutter: 0.7, bulge: 0.35 },
  paperback: { minBlock: 3, bottom: 3, headband: null, gutter: 0.6, bulge: 0.2 },
  leather: { minBlock: 4, bottom: 4, headband: ['#b08a3e', '#2f3a24'], gutter: 0.75, bulge: 0.4 },
  slate: { minBlock: 2, bottom: 2, headband: null, gutter: 0.5, bulge: 0.15 },
})
// The gutter, where the pages curve down into the spine (lab: width 7% of the spread, flatter at a
// signature's centre spread and in the book's middle).
export const ReaderBindingGutter = Object.freeze({ widthPercent: 7, centreFlat: 0.75, middleFlat: 0.35 })
const ReaderBindingLeaf = '#e3d6ba'
const ReaderBindingLeafGap = '#a8977a'
const ReaderBindingStackLight = 0.88
const ReaderBindingThread = { colour: '#efe6cf', opacity: 0.85 }
// The board under the pages: bare greyboard (the colour of the board the kits' worn corners expose),
// a seamless fibre tile of this many CSS px, tinted with the cover like the case.
export const ReaderBindingBoard = Object.freeze({ colour: [128, 112, 92], tile: 160, grain: 16, fibres: 420 })
let boardTile = null

/** The greyboard tile as a data URL (fixed seed: every book shares it), or '' without a canvas. */
export const readerBindingBoardTile = doc => {
  if (boardTile !== null) return boardTile
  const size = ReaderBindingBoard.tile
  const c = doc?.createElement?.('canvas')
  const ctx = c?.getContext?.('2d')
  if (!ctx) return ''
  c.width = size
  c.height = size
  let state = 0x9e3779b9
  const rnd = () => {
    state = Math.imul(state ^ (state >>> 15), 0x2c1b3c6d) >>> 0
    state = (state + 0x6d2b79f5) >>> 0
    return state / 4294967296
  }
  const [r, g, b] = ReaderBindingBoard.colour
  const image = ctx.createImageData(size, size)
  for (let i = 0; i < image.data.length; i += 4) {
    const n = (rnd() + rnd() - 1) * ReaderBindingBoard.grain
    image.data[i] = r + n
    image.data[i + 1] = g + n
    image.data[i + 2] = b + n * 0.8
    image.data[i + 3] = 255
  }
  ctx.putImageData(image, 0, 0)
  // Pressed fibres, light and dark, drawn at the tile's wrap offsets so the tile stays seamless.
  ctx.lineCap = 'round'
  for (let f = 0; f < ReaderBindingBoard.fibres; f++) {
    const x = rnd() * size
    const y = rnd() * size
    const angle = rnd() * Math.PI
    const length = 2 + rnd() * 9
    const light = rnd() < 0.5
    ctx.strokeStyle = light ? `rgba(196,182,160,${(0.15 + rnd() * 0.25).toFixed(2)})` : `rgba(60,50,40,${(0.12 + rnd() * 0.22).toFixed(2)})`
    ctx.lineWidth = 0.6 + rnd() * 0.8
    for (const ox of [-size, 0, size]) {
      for (const oy of [-size, 0, size]) {
        ctx.beginPath()
        ctx.moveTo(x + ox, y + oy)
        ctx.lineTo(x + ox + Math.cos(angle) * length, y + oy + Math.sin(angle) * length)
        ctx.stroke()
      }
    }
  }
  boardTile = c.toDataURL('image/png')
  return boardTile
}

/** The library 3D cover's thickness (BookCover3D.kt bookThicknessFraction), a share of the cover width. */
export const readerBindingThicknessFraction = pages =>
  Math.min(60, Math.max(6, 6 * (Number(pages) > 0 ? Number(pages) : 300) / 100)) / 100

/**
 * The page count the case's blocks are drawn from: the reader's own page count when it is known
 * (what the page number shows), else the kit's printed pages. Text layout keeps the kit's count so
 * pagination never depends on itself.
 */
export const readerBindingBlockPages = (kit, bookPages) =>
  Number(bookPages) > 1 ? Math.floor(Number(bookPages)) : kit?.pages || 0

/** The plan's case kit, or null when the plan has none or its three base pieces are missing. */
export const readerBindingKit = settings => {
  const plan = settings?.paperPlan
  const binding = plan && typeof plan === 'object' ? plan.binding : null
  const images = binding?.images
  if (!images || !['left', 'spine', 'right'].every(role => typeof images[role] === 'string' && images[role])) return null
  const band = binding.band || {}
  const numbers = [binding.frame, binding.hinge, binding.cap, band.t, band.r, band.b, band.l].map(Number)
  if (!numbers.every(value => Number.isFinite(value) && value > 0)) return null
  const [frame, hinge, cap, t, r, b, l] = numbers
  const look = ReaderBindingKitLook[binding.kit] || ReaderBindingKitLook.cloth
  return {
    name: String(binding.kit || ''),
    frame, hinge, cap,
    band: { t, r, b, l },
    burnt: typeof images['left-burnt'] === 'string' && images['left-burnt'] !== '',
    pages: Number(binding.pages) > 0 ? Math.floor(Number(binding.pages)) : 0,
    images,
    ...look,
  }
}

/**
 * The case's wear from the book's paper effects (a book without them has a clean case): `rub`
 * (handling: worn art, from wear and liquids) and `soot` (dark scorch zones, from burn), 0..1 and 0..2.
 * Liquids follow the stains switch, wear and burn the page-edges switch.
 */
export const readerBindingCaseWear = settings => {
  const plan = settings?.paperPlan
  const names = new Set((plan?.effects || []).filter(Boolean).map(effect => effect.name))
  const stains = settings?.paperStainsEnabled !== false
  const edges = settings?.pageEdgesEnabled !== false
  const wear = edges && names.has('wear')
  const liquid = stains && ['blood', 'water', 'ink'].some(name => names.has(name))
  const burn = edges && (plan?.effects || []).some(effect => effect?.name === 'soot' && effect.burn)
  return {
    wear, liquid, burn,
    rub: Math.min(1, (wear ? 0.6 * ReaderBindingCaseWearScale.wear : 0) + (liquid ? 0.15 * ReaderBindingCaseWearScale.liquid : 0)),
    soot: burn ? ReaderBindingCaseWearScale.burn : 0,
  }
}

/**
 * Where everything sits for a viewport (CSS px). `spread`: a two-page spread with the spine in the
 * middle; otherwise one right-hand page whose case shows at the head, tail and fore-edge (right).
 * `progress` (0..1) moves leaves from the unread block (right) to the read one (left).
 */
export const readerBindingGeometry = ({ width, height, spread, progress = 0, pages = 0, kit = null }) => {
  const W = Math.max(1, Number(width) || 1)
  const H = Math.max(1, Number(height) || 1)
  const unit = Math.max(W, H) / ReaderBindingLabWidth
  const look = kit || ReaderBindingKitLook.cloth
  const at = Math.min(1, Math.max(0, Number(progress) || 0))
  const T = ReaderBindingFramePx * unit
  // Thickness from the page count, as on the library card (a page is half the landscape screen).
  const block = readerBindingThicknessFraction(pages) * (ReaderBindingLabWidth / 2) * unit * ReaderBindingBlockScreenScale
  const minBlock = Math.min(look.minBlock * unit, block / 2)
  const leftBlock = spread ? minBlock + (block - 2 * minBlock) * at : 0
  const rightBlock = minBlock + (block - 2 * minBlock) * (1 - at)
  const bottomBlock = look.bottom * unit
  const left = spread ? T + leftBlock : -1
  const right = W - T - rightBlock
  const top = T
  const pageH = H - T - bottomBlock - top
  const spine = Math.max(12 * unit, block)
  const mid = spread ? W / 2 : 0
  const bookPages = Number(pages) > 0 ? Math.floor(Number(pages)) : 300
  const L = Math.max(2, 2 * Math.round(at * bookPages / 2))
  const inSignature = ((L - 1) % ReaderBindingStitchPages) + 1
  return {
    width: W, height: H, unit, spread: !!spread, progress: at,
    frame: T, block, leftBlock, rightBlock, bottomBlock,
    left, right, top, pageH, spine, mid,
    bookPages, readPages: Math.min(bookPages, L), unreadPages: Math.max(0, bookPages - L),
    // The sewing thread shows only at a signature's centre spread.
    threadVisible: !!spread && inSignature === ReaderBindingStitchPages / 2,
  }
}

/** The gutter shade (0..kit.gutter) at `progress`: the lab's signature-centre and book-middle flattening. */
export const readerBindingGutterShade = (kit, progress, pages) => {
  const look = kit || ReaderBindingKitLook.cloth
  const at = Math.min(1, Math.max(0, Number(progress) || 0))
  const bookPages = Number(pages) > 0 ? Math.floor(Number(pages)) : 300
  const S = ReaderBindingStitchPages
  const L = Math.max(2, 2 * Math.round(at * bookPages / 2))
  const inSignature = ((L - 1) % S) + 1
  const signatureFlat = Math.max(0, 1 - Math.abs(inSignature - S / 2) / 2 * 0.6)
  const middleFlat = Math.max(0, 1 - Math.abs(at - 0.5) / 0.15)
  const flat = Math.max(signatureFlat * ReaderBindingGutter.centreFlat, middleFlat * ReaderBindingGutter.middleFlat)
  return look.gutter * (1 - flat)
}

/**
 * The lab gutter for a cased spread as CSS backgrounds over the viewport (normal blend), or null
 * without a kit or outside a spread: a light bulge then the shadow into the spine, on both pages.
 * Edges snap to device pixels like the page rects (readerBindingPageRects), so both shadows end
 * exactly on the pages' shared edge: an unsnapped spine left the left page's last pixel column
 * half shaded, a light line down the spine.
 */
export const readerBindingGutterBackground = ({ settings, width, height, spread, progress, bookPages = null, devicePixelRatio = 1 }) => {
  const kit = readerBindingKit(settings)
  if (!kit || !spread) return null
  const pages = readerBindingBlockPages(kit, bookPages)
  const g = readerBindingGeometry({ width, height, spread: true, progress, pages, kit })
  const shade = readerBindingGutterShade(kit, g.progress, pages)
  const gw = (g.right - g.left) * ReaderBindingGutter.widthPercent / 100
  const ratio = Math.max(1, Number(devicePixelRatio) || 1)
  const snap = value => Math.round(value * ratio) / ratio
  const spine = snap(g.mid)
  const start = snap(g.mid - gw)
  const end = snap(g.mid + gw)
  const top = snap(g.top)
  const pageH = snap(g.top + g.pageH) - top
  const a = n => Number(n.toFixed(4))
  const stops = `transparent 0, rgba(255,255,255,${a(kit.bulge * 0.1)}) 55%, rgba(40,25,10,${a(shade * 0.22)}) 80%, rgba(20,12,5,${a(shade * 0.62)}) 100%`
  const r = n => `${Number(n.toFixed(4))}px`
  return {
    shade,
    image: `linear-gradient(90deg, ${stops}), linear-gradient(270deg, ${stops})`,
    size: `${r(spine - start)} ${r(pageH)}, ${r(end - spine)} ${r(pageH)}`,
    position: `${r(start)} ${r(top)}, ${r(spine)} ${r(top)}`,
  }
}

const NOISE = `url("data:image/svg+xml,${encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" width="256" height="256"><filter id="n"><feTurbulence type="fractalNoise" baseFrequency="0.035" numOctaves="4" seed="7"/><feColorMatrix values="0 0 0 0 0.35  0 0 0 0 0.3  0 0 0 0 0.24  0 0 0 1.6 -0.55"/></filter><rect width="256" height="256" filter="url(#n)"/></svg>')}")`
// Burn: local scorch zones where the fire reached the closed book's edges (fore-edge corner worst).
// Centre x, y (share of the open case), radii rx, ry (share of its height), strength.
export const ReaderBindingSootZones = Object.freeze([
  [1, 1, 0.3, 0.26, 1], [1, 0.62, 0.05, 0.16, 0.75], [0, 0.86, 0.05, 0.12, 0.6], [0.38, 0, 0.1, 0.03, 0.45],
])
export const readerBindingSootImage = (w, h, k) => {
  const zones = ReaderBindingSootZones.map(([x, y, rx, ry, a], i) => `<radialGradient id="g${i}"><stop offset="0" stop-color="rgb(14,7,2)" stop-opacity="${Math.min(1, a * k).toFixed(3)}"/>` +
    `<stop offset=".55" stop-color="rgb(28,14,5)" stop-opacity="${Math.min(1, a * k * 0.55).toFixed(3)}"/><stop offset="1" stop-color="rgb(28,14,5)" stop-opacity="0"/></radialGradient>` +
    `<ellipse cx="${(x * w).toFixed(1)}" cy="${(y * h).toFixed(1)}" rx="${(rx * h).toFixed(1)}" ry="${(ry * h).toFixed(1)}" fill="url(#g${i})"/>`)
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${w.toFixed(0)}" height="${h.toFixed(0)}">` +
    `<filter id="f" x="0" y="0" width="100%" height="100%"><feTurbulence type="fractalNoise" baseFrequency="0.035" numOctaves="3" seed="11" result="t"/>` +
    `<feDisplacementMap in="SourceGraphic" in2="t" scale="${(h * 0.06).toFixed(0)}" xChannelSelector="R" yChannelSelector="G" result="d"/>` +
    `<feTurbulence type="fractalNoise" baseFrequency="0.09" numOctaves="2" seed="5"/><feColorMatrix values="0 0 0 0 0  0 0 0 0 0  0 0 0 0 0  1.8 0 0 0 -0.35" result="p"/>` +
    `<feComposite in="d" in2="p" operator="in"/></filter><g filter="url(#f)">${zones.join('')}</g></svg>`
  return `url("data:image/svg+xml,${encodeURIComponent(svg)}")`
}

/**
 * The case wear over the whole open case (w x h CSS px) as two layer sets: `dark` multiplies (soot,
 * liquid stains), `light` screens (bleached tide marks). Kit cases show rubbing through their worn art.
 */
export const readerBindingWearLayers = (wear, w, h) => {
  const a = v => (v * wear.rub).toFixed(3)
  const set = () => {
    const images = []
    const sizes = []
    const repeats = []
    return { images, sizes, repeats, add: (image, size = `${w}px ${h}px`, repeat = 'no-repeat') => { images.push(image); sizes.push(size); repeats.push(repeat) } }
  }
  const dark = set()
  const light = set()
  if (wear.soot > 0) dark.add(readerBindingSootImage(w, h, wear.soot))
  if (wear.liquid) {
    dark.add(`radial-gradient(circle ${h * 0.09}px at ${w * 0.81}px ${h * 0.7}px, rgba(70,40,15,${a(0.25)}) 70%, rgba(70,40,15,${a(0.8)}) 92%, transparent 100%)`)
    light.add(`radial-gradient(circle ${h * 0.11}px at ${w * 0.17}px ${h * 0.27}px, transparent 84%, rgba(150,135,110,${a(0.5)}) 92%, transparent 100%)`)
  }
  return { dark, light }
}

/** The spacing of a page block's edge lines: one per signature, merged under 3 lab px. */
export const readerBindingLeafPeriod = (blockPx, pages, unit, leafPx) => {
  const signatures = Math.max(1, pages / ReaderBindingStitchPages)
  const labPeriod = blockPx / unit / signatures
  const merge = labPeriod < 3 ? Math.ceil(3 / labPeriod) : 1
  return Math.max(1.5 * leafPx, labPeriod * merge * unit)
}

/**
 * The page block beside one page and under it (CSS px): the strip boxes outside the page, the page's
 * own rect (its leaves are this size) and how many leaves the block shows (one per edge line).
 * `side`: 'left' (read pages, spread only) or 'right' (unread pages).
 */
export const readerBindingBlockSpec = (g, side, leafPx) => {
  const left = side === 'left'
  const block = left ? g.leftBlock : g.rightBlock
  const pages = left ? g.readPages : g.unreadPages
  const pad = 2 * g.unit
  const pageLeft = left ? g.left : (g.spread ? g.mid : g.left)
  const pageRight = left ? g.mid : g.right
  const period = readerBindingLeafPeriod(block, Math.max(1, pages), g.unit, leafPx)
  return {
    side,
    block,
    bottom: g.bottomBlock,
    pad,
    unit: g.unit,
    leaves: Math.max(1, Math.min(ReaderBindingBlockMaxLeaves, Math.round(block / period))),
    page: { left: pageLeft, top: g.top, width: pageRight - pageLeft, height: g.pageH },
    sideBox: { x: left ? g.left - block - pad : g.right, y: g.top, w: block + pad, h: g.pageH + g.bottomBlock + pad },
    bottomBox: { x: pageLeft, y: g.top + g.pageH, w: pageRight - pageLeft, h: g.bottomBlock + pad },
    // The painted block: the page's rect and the strips beside and below it (its leaves lie under the page).
    stackBox: {
      x: left ? g.left - block - pad : pageLeft, y: g.top,
      w: pageRight - pageLeft + block + pad, h: g.pageH + g.bottomBlock + pad,
    },
  }
}
// The deepest block drawn, in leaves (edge lines): thinner blocks drop leaves from the bottom.
export const ReaderBindingBlockMaxLeaves = 160

/** A repeating leaf-edge pattern for a page-block side (`dir` the CSS gradient direction). */
export const readerBindingStackBackground = (blockPx, pages, dir, unit, leafPx) => {
  const period = readerBindingLeafPeriod(blockPx, pages, unit, leafPx)
  const line = Math.max(0, period - leafPx)
  return `repeating-linear-gradient(${dir}, transparent 0 ${line.toFixed(2)}px, rgba(70,52,30,.6) ${line.toFixed(2)}px ${period.toFixed(2)}px), ` +
    `repeating-linear-gradient(${dir}, ${ReaderBindingLeaf} 0 ${leafPx.toFixed(2)}px, ${ReaderBindingLeafGap} ${leafPx.toFixed(2)}px ${(leafPx * 2).toFixed(2)}px)`
}

/** The page area the case must leave uncovered, as an even-odd clip path (CSS px). */
export const readerBindingClipPath = g => {
  const r = n => Number(n.toFixed(2))
  const pageLeft = g.spread ? g.left : -1
  return `path(evenodd, 'M0 0 H${r(g.width)} V${r(g.height)} H0 Z M${r(pageLeft)} ${r(g.top)} V${r(g.top + g.pageH)} H${r(g.right)} V${r(g.top)} Z')`
}

export const ReaderBindingCaseAttribute = 'data-navic-binding-case'
export const ReaderBindingBlockAttribute = 'data-navic-binding-block'
/** A painted block strip as its CSS background. */
export const readerBindingBlockImage = url => `${cssUrl(url)} 0 0 / 100% 100% no-repeat`

/**
 * A copy of the case drawn in `root` (updateReaderBindingLayer), whole (no page hole) and moved so a
 * page at (left, top) shows the case under it; null when there is no case. A worn page's cuts show it.
 */
export const readerBindingCaseCopy = (root, left, top) => {
  const source = root?.querySelector?.(`[${ReaderBindingCaseAttribute}]`)
  if (!source) return null
  const copy = source.cloneNode(true)
  copy.removeAttribute(ReaderBindingCaseAttribute)
  Object.assign(copy.style, { clipPath: 'none', left: `${-Number(left) || 0}px`, top: `${-Number(top) || 0}px` })
  return copy
}

const cssUrl = url => `url("${String(url).replace(/["\\\n]/g, '')}")`

/**
 * Fill `layer` (a fixed, viewport-sized element) with the case for `settings`. Returns false (and
 * empties the layer) when the plan has no kit, so the caller keeps the plain board.
 */
export const updateReaderBindingLayer = (layer, { settings, width, height, spread, progress, bookPages = null, coverTint = null, paintBlock = null }) => {
  if (!layer) return false
  const kit = readerBindingKit(settings)
  const doc = layer.ownerDocument
  if (!kit || !doc) {
    layer.replaceChildren()
    layer.removeAttribute('data-navic-binding-kit')
    return false
  }
  const g = readerBindingGeometry({ width, height, spread, progress, pages: readerBindingBlockPages(kit, bookPages), kit })
  const wear = readerBindingCaseWear(settings)
  const devicePixel = 1 / Math.max(1, Number(globalThis.devicePixelRatio) || 1)
  const px = v => `${Number(v).toFixed(2)}px`
  const nodes = []
  const box = (x, y, w, h, styles = {}) => {
    const el = doc.createElement('div')
    Object.assign(el.style, { position: 'absolute', left: px(x), top: px(y), width: px(Math.max(0, w)), height: px(Math.max(0, h)), pointerEvents: 'none' }, styles)
    nodes.push(el)
    return el
  }
  const T = g.frame
  const kt = T / kit.band.t
  const kb = T / kit.band.b
  const kl = T / kit.band.l
  const kr = T / kit.band.r
  const wearSets = readerBindingWearLayers(wear, g.width, g.height)
  const image = role => kit.images[role] || ''
  const piece = (x, w, name, [t, r, b, l], [sr, sl]) => {
    const widths = [t * kt, r * sr, b * kb, l * sl].map(px).join(' ')
    const slice = `${t} ${r} ${b} ${l}`
    const kitBox = (url, opacity = 1) => box(x, 0, w, g.height, {
      boxSizing: 'border-box', borderStyle: 'solid', borderColor: 'transparent', borderWidth: widths,
      borderImage: `${cssUrl(url)} ${slice} fill stretch`, opacity: String(opacity),
    })
    kitBox(image(name))
    if (wear.rub > 0 && image(`${name}-worn`)) kitBox(image(`${name}-worn`), Math.min(1, wear.rub).toFixed(2))
    if (wear.soot > 0 && image(`${name}-burnt`)) kitBox(image(`${name}-burnt`), Math.min(1, wear.soot).toFixed(2))
    const mask = image(`${name}-mask`) ? `${cssUrl(image(`${name}-mask`))} ${slice} / ${widths} stretch` : ''
    if (coverTint && mask) {
      box(x, 0, w, g.height, { backgroundColor: coverTint, mixBlendMode: 'color', webkitMaskBoxImage: mask })
    }
    if (wear.rub <= 0 && wear.soot <= 0) return
    for (const [layers, blend] of [[wearSets.dark, 'multiply'], [wearSets.light, 'screen']]) {
      if (!layers.images.length) continue
      const el = box(x, 0, w, g.height, {
        backgroundImage: layers.images.join(', '),
        backgroundSize: layers.sizes.join(', '),
        backgroundPosition: layers.images.map(() => `${px(-x)} 0px`).join(', '),
        backgroundRepeat: layers.repeats.join(', '),
        mixBlendMode: blend,
      })
      if (mask) el.style.webkitMaskBoxImage = mask
    }
  }
  if (g.spread) {
    piece(0, g.mid - g.spine / 2, 'left', [kit.frame, kit.hinge, kit.frame, kit.frame], [kl, kl])
    piece(g.mid + g.spine / 2, g.width - g.mid - g.spine / 2, 'right', [kit.frame, kit.frame, kit.frame, kit.hinge], [kr, kr])
    piece(g.mid - g.spine / 2, g.spine, 'spine', [kit.cap, 0, kit.cap, 0], [0, 0])
  } else {
    // One right-hand page: the right board, its hinge just off the screen's left edge.
    piece(-kit.hinge * kr, g.width + kit.hinge * kr, 'right', [kit.frame, kit.frame, kit.frame, kit.hinge], [kr, kr])
  }
  const leaf = Math.max(devicePixel, g.unit)
  const stack = (x, y, w, h, blockPx, pages, dir) => box(x, y, w, h, {
    background: readerBindingStackBackground(blockPx, pages, dir, g.unit, leaf),
    filter: `brightness(${ReaderBindingStackLight})`,
  })
  // Back cover > board > paper (owner): under each page and its block lies the bare board (greyboard,
  // tinted with the cover like the case), so a worn or burnt page's cuts (the case copy) and the
  // leaves' torn edges show the board's material, not the paper lining the inside of the case.
  const boardTile = readerBindingBoardTile(doc)
  for (const side of g.spread ? ['left', 'right'] : ['right']) {
    const { stackBox: r } = readerBindingBlockSpec(g, side, leaf)
    const [cr, cg, cb] = ReaderBindingBoard.colour
    box(r.x, r.y, r.w, r.h, {
      backgroundColor: `rgb(${cr}, ${cg}, ${cb})`,
      ...(boardTile ? { backgroundImage: cssUrl(boardTile), backgroundSize: `${px(ReaderBindingBoard.tile)} ${px(ReaderBindingBoard.tile)}`, backgroundRepeat: 'repeat' } : {}),
    })
    if (coverTint) box(r.x, r.y, r.w, r.h, { backgroundColor: coverTint, mixBlendMode: 'color' })
  }
  // The blocks as stacked worn leaves (navic-reader-binding-block.js): `paintBlock(spec)` returns
  // { key, stack } with the block's image URL once painted (null until then: the plain lines show).
  const painted = paintBlock ? (g.spread ? ['left', 'right'] : ['right']).map(side => {
    const spec = readerBindingBlockSpec(g, side, leaf)
    return { spec, result: paintBlock(spec) }
  }) : null
  if (painted?.every(entry => entry.result?.key)) {
    for (const { spec, result } of painted) {
      if (result.stack) {
        const rect = spec.stackBox
        const el = box(rect.x, rect.y, rect.w, rect.h, { filter: `brightness(${ReaderBindingStackLight})`, background: readerBindingBlockImage(result.stack) })
        el.setAttribute(ReaderBindingBlockAttribute, `${result.key}:stack`)
        continue
      }
      for (const [part, rect] of [['side', spec.sideBox], ['bottom', spec.bottomBox]]) {
        const el = box(rect.x, rect.y, rect.w, rect.h, { filter: `brightness(${ReaderBindingStackLight})` })
        if (part === 'side') el.setAttribute(ReaderBindingBlockAttribute, `${result.key}:stack`)
        el.style.background = readerBindingStackBackground(part === 'side' ? spec.block : g.bottomBlock, g.bookPages, part === 'side' ? (spec.side === 'left' ? '270deg' : '90deg') : '180deg', g.unit, leaf)
      }
    }
  } else {
    if (g.spread) stack(g.left - g.leftBlock, g.top + 2 * g.unit, g.leftBlock, g.pageH + g.bottomBlock - 2 * g.unit, g.leftBlock, g.readPages, '270deg')
    stack(g.right, g.top + 2 * g.unit, g.rightBlock, g.pageH + g.bottomBlock - 2 * g.unit, g.rightBlock, g.unreadPages, '90deg')
    const bottomLeft = g.spread ? g.left - g.leftBlock * 0.5 : g.left
    stack(bottomLeft, g.top + g.pageH, g.right + g.rightBlock * 0.5 - bottomLeft, g.bottomBlock, g.bottomBlock, g.bookPages, '180deg')
  }
  if (g.spread && kit.headband) {
    const headband = { borderRadius: px(2 * g.unit), background: `repeating-linear-gradient(90deg, ${kit.headband[0]} 0 ${px(3 * g.unit)}, ${kit.headband[1]} ${px(3 * g.unit)} ${px(6 * g.unit)})`, boxShadow: `0 ${px(g.unit)} ${px(2 * g.unit)} rgba(0,0,0,.5)` }
    box(g.mid - g.spine / 2, g.top - 6 * g.unit, g.spine, 7 * g.unit, headband)
    box(g.mid - g.spine / 2, g.top + g.pageH - g.unit, g.spine, 7 * g.unit, headband)
  }
  const caseLayer = doc.createElement('div')
  Object.assign(caseLayer.style, { position: 'absolute', left: '0px', top: '0px', width: px(g.width), height: px(g.height), overflow: 'hidden', pointerEvents: 'none', clipPath: readerBindingClipPath(g) })
  caseLayer.setAttribute(ReaderBindingCaseAttribute, 'true')
  caseLayer.replaceChildren(...nodes)
  const children = [caseLayer]
  if (g.threadVisible) {
    // Sewing stations over the fold: kettle stitches near head and tail plus long stitches.
    const period = g.pageH / 5
    const gap = period * 0.225
    const length = period * 0.55
    const thread = doc.createElement('div')
    Object.assign(thread.style, {
      position: 'absolute', left: px(g.mid - 1.5 * g.unit), top: px(g.top), width: px(3 * g.unit), height: px(g.pageH), pointerEvents: 'none',
      opacity: String(ReaderBindingThread.opacity), filter: 'drop-shadow(0 0 1px rgba(0,0,0,.5))',
      background: `repeating-linear-gradient(180deg, transparent 0 ${px(gap)}, ${ReaderBindingThread.colour} ${px(gap)} ${px(gap + length)}, transparent ${px(gap + length)} ${px(period)})`,
    })
    children.push(thread)
  }
  layer.replaceChildren(...children)
  layer.setAttribute('data-navic-binding-kit', kit.name)
  return true
}

// The lab's page text box (`.page .text` inset 7% 9% 9% 9%) and folio (`bottom: 3.2%`), as shares
// of the page's height (top, bottom, folio) and width (side).
export const ReaderBindingTextInset = Object.freeze({ top: 0.07, side: 0.09, bottom: 0.09 })
export const ReaderBindingFolioBottom = 0.032

/**
 * The Foliate layout that puts a cased book's text where the lab puts it: inside the page, which sits
 * inside the frame and the page blocks. Constant through the book (the blocks are taken at half
 * progress) so pagination never changes with progress. Null without a kit. `spread`: Foliate lays two
 * columns meeting at the spine. Lengths are CSS px; gaps are Foliate's percentages.
 */
export const readerBindingTextLayout = ({ settings, width, height, spread }) => {
  const kit = readerBindingKit(settings)
  if (!kit) return null
  const g = readerBindingGeometry({ width, height, spread, progress: 0.5, pages: kit.pages, kit })
  const pageWidth = spread ? g.mid - g.left : g.right
  const side = ReaderBindingTextInset.side * pageWidth
  const pageBottom = g.top + g.pageH
  // Foliate pads the view by gap/2 at both sides and each column by contentGap'/2, where the
  // content gap is a share of the padded container: G = c / (1 - c) * container (paginator.js).
  // A single page keeps Foliate's symmetric margins, so its text clears the fore-edge side.
  const outer = spread ? g.left : g.width - g.right
  const container = g.width - 2 * outer
  const columnGap = 2 * side
  const percent = value => `${Number((100 * value).toFixed(4))}%`
  return {
    gap: percent(2 * outer / g.width),
    contentGap: percent(columnGap / (container + columnGap)),
    topMargin: Number((g.top + ReaderBindingTextInset.top * g.pageH).toFixed(2)),
    bottomMargin: Number((g.height - pageBottom + ReaderBindingTextInset.bottom * g.pageH).toFixed(2)),
    folioBottom: Number((g.height - pageBottom + ReaderBindingFolioBottom * g.pageH).toFixed(2)),
  }
}

/**
 * Each page's paper rect for a cased book (CSS px, snapped to device pixels like the capture): the
 * page block's top leaf, inside the frame and the blocks. Null without a kit.
 */
export const readerBindingPageRects = ({ settings, width, height, spread, progress, bookPages = null, devicePixelRatio = 1 }) => {
  const kit = readerBindingKit(settings)
  if (!kit) return null
  const g = readerBindingGeometry({ width, height, spread, progress, pages: readerBindingBlockPages(kit, bookPages), kit })
  const ratio = Math.max(1, Number(devicePixelRatio) || 1)
  const snap = value => Math.round(value * ratio) / ratio
  const top = snap(g.top)
  const bottom = snap(g.top + g.pageH)
  const rect = (role, left, right) => ({ role, left: snap(left), top, width: snap(right) - snap(left), height: bottom - top })
  return spread
    ? { left: rect('left', g.left, g.mid), right: rect('right', g.mid, g.right) }
    : { full: rect('full', 0, g.right) }
}

/**
 * The page-turn capture rects for a book with a kit (CSS px): each page is its paper area only, so a
 * turning leaf never carries the case, and `bounds` keeps the whole screen (the case) in the capture.
 * Null without a kit. Page edges snap to device pixels so a page's rects stay the same between turns.
 */
export const readerBindingCaptureRects = ({ settings, width, height, spread, progress, bookPages = null, devicePixelRatio = 1 }) => {
  const rects = readerBindingPageRects({ settings, width, height, spread, progress, bookPages, devicePixelRatio })
  if (!rects) return null
  return {
    pages: spread ? [rects.left, rects.right] : [rects.full],
    bounds: { left: 0, top: 0, width: Math.max(1, Number(width) || 1), height: Math.max(1, Number(height) || 1) },
  }
}
