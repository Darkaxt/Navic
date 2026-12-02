// Procedural paper marks: blood drawn from a seed (no donor images) and page-border wear.
// Takes any 2D canvas context (HTMLCanvasElement or OffscreenCanvas), so the reader runtime and
// the tuning lab (docs/superpowers/prototypes/reader-paper-styles/) draw exactly the same marks.
// Decisions (where, which family, which seed) come from navic-reader-paper-effects.js.

import { paperHash, PaperBloodFamilies, PaperWaterFamilies, PaperSootFamilies, ReaderPaperCanvasContext } from './navic-reader-paper-effects.js'

const seeded = seed => {
  let state = paperHash(`draw|${seed}`) || 1
  return () => {
    state ^= state << 13; state >>>= 0
    state ^= state >>> 17
    state ^= state << 5; state >>>= 0
    return state / 4294967296
  }
}

const rgba = (rgb, alpha) => `rgba(${rgb.map(v => Math.round(v)).join(', ')}, ${Math.round(alpha * 1000) / 1000})`
const mix = (a, b, t) => a.map((v, i) => v + (b[i] - v) * t)

const BloodTints = Object.freeze({
  dried: [92, 30, 20],
  rust: [112, 54, 30],
  fresh: [150, 22, 22],
})

// Smooth irregular outline: a few low harmonics with random phases, so edges wobble like a
// liquid boundary instead of jittering point by point.
const outline = (random, harmonics = 6, roughness = 0.16) => {
  const terms = []
  for (let k = 2; k <= harmonics + 1; k++) terms.push({ k, a: roughness * (0.4 + random()) / k, p: random() * Math.PI * 2 })
  return theta => 1 + terms.reduce((sum, t) => sum + t.a * Math.sin(t.k * theta + t.p), 0)
}

const blobPath = (ctx, x, y, radius, shape, stretch = 1, angle = 0, steps = 48) => {
  ctx.beginPath()
  for (let i = 0; i <= steps; i++) {
    const theta = (i / steps) * Math.PI * 2
    const r = radius * shape(theta)
    const lx = Math.cos(theta) * r
    const ly = Math.sin(theta) * r * stretch
    const px = x + lx * Math.cos(angle) - ly * Math.sin(angle)
    const py = y + lx * Math.sin(angle) + ly * Math.cos(angle)
    i ? ctx.lineTo(px, py) : ctx.moveTo(px, py)
  }
  ctx.closePath()
}

// Dried blood on paper: a lighter, mottled body with a darker rim where it dried first.
const driedBlob = (ctx, random, color, x, y, radius, options = {}) => {
  const shape = outline(random, options.harmonics ?? 6, options.roughness ?? 0.16)
  const stretch = options.stretch ?? 1
  const angle = options.angle ?? 0
  blobPath(ctx, x, y, radius, shape, stretch, angle)
  ctx.fillStyle = rgba(color, options.body ?? 0.62)
  ctx.fill()
  if (radius > 3) {
    ctx.lineWidth = Math.max(0.6, radius * 0.09)
    ctx.strokeStyle = rgba(mix(color, [40, 12, 8], 0.35), 0.45)
    ctx.stroke()
    const spots = Math.round(2 + random() * 4)
    for (let i = 0; i < spots; i++) {
      const t = random() * Math.PI * 2
      const d = radius * random() * 0.55
      blobPath(ctx, x + Math.cos(t) * d, y + Math.sin(t) * d * stretch, radius * (0.12 + random() * 0.25), outline(random, 4, 0.3))
      ctx.fillStyle = rgba(random() < 0.5 ? mix(color, [30, 8, 6], 0.4) : mix(color, [190, 120, 100], 0.25), 0.18)
      ctx.fill()
    }
  }
  return shape
}

const dot = (ctx, color, x, y, r, alpha = 0.7) => {
  ctx.beginPath(); ctx.arc(x, y, Math.max(0.35, r), 0, Math.PI * 2)
  ctx.fillStyle = rgba(color, alpha); ctx.fill()
}

// Teardrop pointing along `angle`: the head is where the drop landed, the tail the way it travelled.
const teardrop = (ctx, color, x, y, r, angle, tail, alpha = 0.7) => {
  const cos = Math.cos(angle), sin = Math.sin(angle)
  ctx.beginPath()
  ctx.moveTo(x + cos * (r + tail), y + sin * (r + tail))
  ctx.quadraticCurveTo(x - sin * r * 1.05 + cos * r * 0.4, y + cos * r * 1.05 + sin * r * 0.4, x - cos * r, y - sin * r)
  ctx.quadraticCurveTo(x + sin * r * 1.05 + cos * r * 0.4, y - cos * r * 1.05 + sin * r * 0.4, x + cos * (r + tail), y + sin * (r + tail))
  ctx.fillStyle = rgba(color, alpha); ctx.fill()
}

const drawDrop = (ctx, random, color, side) => {
  const R = side * (0.14 + random() * 0.08)
  const shape = driedBlob(ctx, random, color, 0, 0, R)
  // Crown spines from the impact, some ending in a droplet.
  const spines = Math.round(5 + random() * 11)
  for (let i = 0; i < spines; i++) {
    const t = random() * Math.PI * 2
    const base = R * shape(t) * 0.92
    const length = R * (0.25 + random() * 0.9)
    const width = R * (0.05 + random() * 0.08)
    const x0 = Math.cos(t) * base, y0 = Math.sin(t) * base
    teardrop(ctx, color, x0 + Math.cos(t) * length * 0.5, y0 + Math.sin(t) * length * 0.5, width, t, length * 0.5, 0.6)
    if (random() < 0.45) dot(ctx, color, x0 + Math.cos(t) * (length + width * 3), y0 + Math.sin(t) * (length + width * 3), width * (0.8 + random()), 0.6)
  }
  const satellites = Math.round(4 + random() * 10)
  for (let i = 0; i < satellites; i++) {
    const t = random() * Math.PI * 2
    const d = R * (1.4 + random() * 1.1)
    const r = R * (0.03 + random() * 0.1)
    teardrop(ctx, color, Math.cos(t) * d, Math.sin(t) * d, r, t, r * (0.5 + random() * 2), 0.62)
  }
}

const drawSpatter = (ctx, random, color, side) => {
  const angle = random() * Math.PI * 2
  const cos = Math.cos(angle), sin = Math.sin(angle)
  const span = side * (0.6 + random() * 0.3)
  const drops = Math.round(7 + random() * 14)
  for (let i = 0; i < drops; i++) {
    const along = (i / drops - 0.5) * span + (random() - 0.5) * side * 0.05
    const across = (random() - 0.5) * side * (0.06 + 0.1 * random())
    // Larger and rounder where the swing started; smaller and longer-tailed further out.
    const t = i / drops
    const r = side * (0.045 - 0.032 * t) * (0.6 + random() * 0.8)
    teardrop(ctx, color, cos * along - sin * across, sin * along + cos * across, r, angle, r * (0.6 + 3 * t * random()), 0.66)
  }
  const fine = Math.round(10 + random() * 30)
  for (let i = 0; i < fine; i++) {
    const along = (random() - 0.5) * span * 1.1
    const across = (random() - 0.5) * side * 0.3
    dot(ctx, color, cos * along - sin * across, sin * along + cos * across, side * (0.003 + random() * 0.008), 0.55)
  }
}

const drawDrip = (ctx, random, color, side, gravity) => {
  const R = side * (0.1 + random() * 0.07)
  const gx = Math.cos(gravity), gy = Math.sin(gravity)
  // Start the blob up-slope so the runs have room to fall inside the square.
  const cx = -gx * side * 0.2, cy = -gy * side * 0.2
  driedBlob(ctx, random, color, cx, cy, R)
  const runs = 1 + Math.floor(random() * 3)
  for (let i = 0; i < runs; i++) {
    const offset = (random() - 0.5) * R * 1.4
    const sx = cx - gy * offset, sy = cy + gx * offset
    const length = side * (0.22 + random() * 0.24)
    const width = R * (0.18 + random() * 0.22)
    const wobble = (random() - 0.5) * width * 1.5
    ctx.beginPath()
    const steps = 14
    for (let s = 0; s <= steps; s++) {
      const f = s / steps
      const w = width * (1 - 0.35 * f)
      const lateral = Math.sin(f * Math.PI * 1.5) * wobble
      const x = sx + gx * length * f - gy * (lateral + w / 2)
      const y = sy + gy * length * f + gx * (lateral + w / 2)
      s ? ctx.lineTo(x, y) : ctx.moveTo(x, y)
    }
    for (let s = steps; s >= 0; s--) {
      const f = s / steps
      const w = width * (1 - 0.35 * f)
      const lateral = Math.sin(f * Math.PI * 1.5) * wobble
      ctx.lineTo(sx + gx * length * f - gy * (lateral - w / 2), sy + gy * length * f + gx * (lateral - w / 2))
    }
    ctx.closePath(); ctx.fillStyle = rgba(color, 0.6); ctx.fill()
    // The bead that gathers at the end of a run, darker where it dried thickest.
    const ex = sx + gx * length - gy * Math.sin(Math.PI * 1.5) * wobble
    const ey = sy + gy * length + gx * Math.sin(Math.PI * 1.5) * wobble
    dot(ctx, mix(color, [40, 10, 8], 0.25), ex + gx * width * 0.3, ey + gy * width * 0.3, width * 0.85, 0.72)
  }
}

const drawSmear = (ctx, random, color, side) => {
  const angle = random() * Math.PI * 2
  const cos = Math.cos(angle), sin = Math.sin(angle)
  const length = side * (0.55 + random() * 0.3)
  const width = side * (0.1 + random() * 0.14)
  const streaks = Math.round(8 + random() * 10)
  ctx.lineCap = 'round'
  for (let i = 0; i < streaks; i++) {
    const across = (i / (streaks - 1) - 0.5) * width
    // Each streak starts heavy where the hand landed and thins out along the drag.
    const reach = length * (0.55 + random() * 0.45)
    const start = -length / 2 + random() * width * 0.4
    const segments = 10
    for (let s = 0; s < segments; s++) {
      const f0 = s / segments, f1 = (s + 1) / segments
      const a = start + reach * f0, b = start + reach * f1
      const j0 = (random() - 0.5) * width * 0.04
      ctx.beginPath()
      ctx.moveTo(cos * a - sin * (across + j0), sin * a + cos * (across + j0))
      ctx.lineTo(cos * b - sin * (across + j0), sin * b + cos * (across + j0))
      ctx.lineWidth = (width / streaks) * (1.6 - f0) * (0.6 + random() * 0.8)
      ctx.strokeStyle = rgba(color, (0.45 - 0.35 * f0) * (0.5 + random() * 0.5))
      ctx.stroke()
    }
  }
  driedBlob(ctx, random, color, -cos * length * 0.42, -sin * length * 0.42, width * 0.42, { stretch: 0.7, angle, body: 0.5 })
}

const drawMist = (ctx, random, color, side) => {
  const angle = random() * Math.PI * 2
  const spread = side * (0.18 + random() * 0.16)
  const count = Math.round(120 + random() * 260)
  for (let i = 0; i < count; i++) {
    // Box-Muller: dense centre, sparse fringe, slightly elongated along the spray direction.
    const u = Math.max(1e-6, random()), v = random()
    const m = Math.sqrt(-2 * Math.log(u))
    const a = m * Math.cos(2 * Math.PI * v) * spread * 0.5
    const b = m * Math.sin(2 * Math.PI * v) * spread * 0.32
    const x = a * Math.cos(angle) - b * Math.sin(angle)
    const y = a * Math.sin(angle) + b * Math.cos(angle)
    if (Math.abs(x) > side * 0.48 || Math.abs(y) > side * 0.48) continue
    dot(ctx, color, x, y, side * (0.0025 + random() ** 3 * 0.012), 0.35 + random() * 0.35)
  }
}

const drawPool = (ctx, random, color, side) => {
  const R = side * (0.26 + random() * 0.1)
  driedBlob(ctx, random, color, 0, 0, R, { harmonics: 8, roughness: 0.22, body: 0.5 })
  // A tide line inside, where the pool shrank as it dried.
  blobPath(ctx, side * (random() - 0.5) * 0.04, side * (random() - 0.5) * 0.04, R * (0.6 + random() * 0.15), outline(random, 6, 0.2))
  ctx.lineWidth = Math.max(0.6, R * 0.035); ctx.strokeStyle = rgba(mix(color, [30, 8, 6], 0.4), 0.32); ctx.stroke()
  const lobes = Math.round(1 + random() * 3)
  for (let i = 0; i < lobes; i++) {
    const t = random() * Math.PI * 2
    driedBlob(ctx, random, color, Math.cos(t) * R * 0.95, Math.sin(t) * R * 0.95, R * (0.15 + random() * 0.2), { body: 0.5 })
  }
}

const Drawers = Object.freeze({ drop: drawDrop, spatter: drawSpatter, drip: drawDrip, smear: drawSmear, mist: drawMist, pool: drawPool })

// Draws one blood mark centred in a `side` x `side` square at (0, 0)..(side, side) of `ctx`.
// The same seed always draws the same stain, so seepage pages can show its mirror image.
// gravityDeg: page-down in the mark's own frame (the caller's rotation undone), for drips.
export const drawBloodMark = (ctx, { side, seed, variant = 0, tint = 'dried', gravityDeg = 90 } = {}) => {
  if (!(side > 0)) return
  const random = seeded(`blood|${seed}`)
  const family = PaperBloodFamilies[Math.abs(Math.floor(variant)) % PaperBloodFamilies.length]
  const base = tint === 'fresh' ? BloodTints.fresh : mix(BloodTints.dried, BloodTints.rust, random() * 0.6)
  ctx.save()
  ctx.translate(side / 2, side / 2)
  Drawers[family](ctx, random, base, side, gravityDeg * Math.PI / 180)
  ctx.restore()
}

// ---- Water: pale, mottled bodies bounded by a darker lobed tide line where the dirt collected.

const WaterBody = [168, 136, 88]
const WaterTide = [112, 80, 42]
const BloodSoakBody = [150, 40, 30]
const BloodSoakTide = [90, 18, 14]

const tideBlob = (ctx, random, x, y, radius, options = {}) => {
  const shape = outline(random, options.harmonics ?? 10, options.roughness ?? 0.3)
  blobPath(ctx, x, y, radius, shape, options.stretch ?? 1, options.angle ?? 0, 72)
  ctx.fillStyle = rgba(WaterBody, options.body ?? 0.14); ctx.fill()
  ctx.lineWidth = Math.max(0.7, radius * 0.025); ctx.strokeStyle = rgba(WaterTide, options.tide ?? 0.5); ctx.stroke()
  // Mottled inside: a couple of fainter blooms and a weak inner tide line.
  const inner = Math.round(1 + random() * 3)
  for (let i = 0; i < inner; i++) {
    const t = random() * Math.PI * 2, d = radius * random() * 0.4
    blobPath(ctx, x + Math.cos(t) * d, y + Math.sin(t) * d, radius * (0.25 + random() * 0.35), outline(random, 8, 0.32), 1, 0, 48)
    ctx.fillStyle = rgba(WaterBody, 0.07); ctx.fill()
    if (random() < 0.5) { ctx.lineWidth = 0.6; ctx.strokeStyle = rgba(WaterTide, 0.22); ctx.stroke() }
  }
}

const drawBloom = (ctx, random, side) => {
  tideBlob(ctx, random, 0, 0, side * (0.2 + random() * 0.12))
  if (random() < 0.6) {
    const t = random() * Math.PI * 2
    tideBlob(ctx, random, Math.cos(t) * side * 0.18, Math.sin(t) * side * 0.18, side * (0.1 + random() * 0.1))
  }
}

// A cup ring: uneven thickness, broken in places, sometimes a second offset ring.
const drawRing = (ctx, random, side) => {
  const rings = random() < 0.4 ? 2 : 1
  for (let ring = 0; ring < rings; ring++) {
    const R = side * (0.26 + random() * 0.12)
    const cx = ring ? (random() - 0.5) * side * 0.22 : 0, cy = ring ? (random() - 0.5) * side * 0.22 : 0
    const shape = outline(random, 5, 0.04)
    const heavy = random() * Math.PI * 2
    const gapAt = random() * Math.PI * 2, gap = random() < 0.6 ? 0.3 + random() * 0.9 : 0
    const steps = 90
    ctx.fillStyle = rgba(WaterBody, 0.05)
    blobPath(ctx, cx, cy, R, shape); ctx.fill()
    for (let s = 0; s < steps; s++) {
      const a0 = (s / steps) * Math.PI * 2, a1 = ((s + 1) / steps) * Math.PI * 2
      const fromGap = Math.abs(((a0 - gapAt + Math.PI * 3) % (Math.PI * 2)) - Math.PI)
      if (gap && fromGap < gap / 2) continue
      const weight = 0.5 + 0.5 * Math.cos(a0 - heavy)
      ctx.beginPath()
      ctx.moveTo(cx + Math.cos(a0) * R * shape(a0), cy + Math.sin(a0) * R * shape(a0))
      ctx.lineTo(cx + Math.cos(a1) * R * shape(a1), cy + Math.sin(a1) * R * shape(a1))
      ctx.lineWidth = Math.max(0.6, side * (0.006 + 0.018 * weight))
      ctx.strokeStyle = rgba(WaterTide, 0.2 + 0.35 * weight); ctx.stroke()
    }
  }
  const drops = Math.round(random() * 4)
  for (let i = 0; i < drops; i++) {
    const t = random() * Math.PI * 2, d = side * (0.3 + random() * 0.15)
    tideBlob(ctx, random, Math.cos(t) * d, Math.sin(t) * d, side * (0.02 + random() * 0.04), { harmonics: 6, roughness: 0.2 })
  }
}

const drawWaterDrops = (ctx, random, side) => {
  const count = Math.round(4 + random() * 9)
  for (let i = 0; i < count; i++) {
    const x = (random() - 0.5) * side * 0.75, y = (random() - 0.5) * side * 0.75
    tideBlob(ctx, random, x, y, side * (0.025 + random() ** 2 * 0.09), { harmonics: 7, roughness: 0.22 })
  }
}

const WaterDrawers = Object.freeze({ bloom: drawBloom, ring: drawRing, drops: drawWaterDrops })

export const drawWaterMark = (ctx, { side, seed, variant = 0 } = {}) => {
  if (!(side > 0)) return
  const random = seeded(`water|${seed}`)
  const family = PaperWaterFamilies[Math.abs(Math.floor(variant)) % PaperWaterFamilies.length]
  ctx.save(); ctx.translate(side / 2, side / 2)
  WaterDrawers[family](ctx, random, side)
  ctx.restore()
}

// ---- Soot: sooty fingerprints and ash smudges.

const Soot = [40, 35, 31]

// Loop-pattern ridges: nested distorted ellipses, pressed harder on one side and fading out.
const drawPrint = (ctx, random, side) => {
  const W = side * (0.16 + random() * 0.06), H = W * (1.3 + random() * 0.15)
  const pressure = random() * Math.PI * 2
  const ridges = Math.round(10 + random() * 5)
  const wobble = outline(random, 7, 0.06)
  ctx.lineCap = 'round'
  for (let i = 1; i <= ridges; i++) {
    const f = i / ridges
    const rx = W * f, ry = H * f
    const cy = -H * 0.25 * (1 - f) // the core sits high, as in a loop pattern
    const steps = 48
    for (let s = 0; s < steps; s++) {
      if (random() < 0.08) continue // broken ridges
      const a0 = (s / steps) * Math.PI * 2, a1 = ((s + 1) / steps) * Math.PI * 2
      const press = Math.max(0, 0.35 + 0.65 * Math.cos(a0 - pressure)) * (1 - f * 0.55)
      ctx.beginPath()
      ctx.moveTo(Math.cos(a0) * rx * wobble(a0 + i), cy + Math.sin(a0) * ry * wobble(a0 + i))
      ctx.lineTo(Math.cos(a1) * rx * wobble(a1 + i), cy + Math.sin(a1) * ry * wobble(a1 + i))
      ctx.lineWidth = Math.max(0.5, side * 0.006)
      ctx.strokeStyle = rgba(Soot, 0.55 * press); ctx.stroke()
    }
  }
  const g = ctx.createRadialGradient(0, 0, 0, 0, 0, H * 1.1)
  g.addColorStop(0, rgba(Soot, 0.1)); g.addColorStop(1, rgba(Soot, 0))
  ctx.fillStyle = g; ctx.fillRect(-side / 2, -side / 2, side, side)
}

const drawAsh = (ctx, random, side) => {
  drawSmear(ctx, random, Soot, side)
  for (let i = 0; i < 5; i++) {
    const x = (random() - 0.5) * side * 0.5, y = (random() - 0.5) * side * 0.5, r = side * (0.08 + random() * 0.12)
    const g = ctx.createRadialGradient(x, y, 0, x, y, r)
    g.addColorStop(0, rgba(Soot, 0.14)); g.addColorStop(1, rgba(Soot, 0))
    ctx.fillStyle = g; ctx.fillRect(x - r, y - r, 2 * r, 2 * r)
  }
}

const SootDrawers = Object.freeze({ print: drawPrint, smudge: drawAsh })

export const drawSootMark = (ctx, { side, seed, variant = 0 } = {}) => {
  if (!(side > 0)) return
  const random = seeded(`soot|${seed}`)
  const family = PaperSootFamilies[Math.abs(Math.floor(variant)) % PaperSootFamilies.length]
  ctx.save(); ctx.translate(side / 2, side / 2)
  SootDrawers[family](ctx, random, side)
  ctx.restore()
}

// ---- Edge stains: water soaked in from a border (tide-lined coastline) or soot scorched in.

// Coastline depth along the stained span: several wavelengths, so it wanders like the reference
// water damage instead of tracing a smooth arc. Ends that reach a page corner stay deep (the
// stain wraps the corner); free ends taper to the edge.
const coastline = (random, span, depth, touchesStart, touchesEnd, short) => {
  // Broad lobes scale with the stain's depth; fine ripples keep small absolute amplitudes so the
  // rim wanders like a dried coastline instead of turning into saw teeth on deep stains.
  const waves = [0.5, 0.2, 0.08, 0.03].map((wavelength, i) => ({
    k: (Math.PI * 2) / (wavelength * short), a: [0.2, 0.1, 0.008 * short / Math.max(1, depth), 0.003 * short / Math.max(1, depth)][i], p: random() * Math.PI * 2,
  }))
  return (u, scale = 1, phase = 0) => {
    const t = Math.min(1, Math.max(0, u / span))
    const left = touchesStart ? 1 : Math.sin(Math.min(1, t * 2) * Math.PI / 2) ** 0.7
    const right = touchesEnd ? 1 : Math.sin(Math.min(1, (1 - t) * 2) * Math.PI / 2) ** 0.7
    const noise = waves.reduce((sum, w) => sum + w.a * Math.sin(w.k * u + w.p + phase), 0)
    return Math.max(0, depth * scale * Math.min(left, right) * (0.85 + noise))
  }
}

// mark: a paperMarksForPage entry with `edge`. Draws in page coordinates.
export const drawEdgeStain = (ctx, mark, { width, height, outer = 'right', dark = false } = {}) => {
  const edge = mark?.edge
  if (!edge || !(width > 0) || !(height > 0)) return
  const short = Math.min(width, height)
  const random = seeded(`${mark.effect}-edge|${mark.seed}`)
  const horizontal = edge.side !== 'outer'
  const sideLength = horizontal ? width : height
  const span = edge.extent * sideLength
  const start = edge.at * sideLength - span / 2
  const depth = edge.depth * short
  const shore = coastline(random, span, depth, start <= 1, start + span >= sideLength - 1, short)
  // (u along the stained span, v inward from the edge) -> page coordinates.
  const point = (u, v) => {
    const along = start + u
    if (edge.side === 'outer') return [outer === 'left' ? v : width - v, along]
    const x = outer === 'left' ? width - along : along
    return [x, edge.side === 'top' ? v : height - v]
  }
  const steps = Math.max(24, Math.round(span / 3))
  const region = (scale = 1, phase = 0) => {
    ctx.beginPath()
    const [x0, y0] = point(0, 0); ctx.moveTo(x0, y0)
    for (let s = 0; s <= steps; s++) { const u = (s / steps) * span; const [x, y] = point(u, shore(u, scale, phase)); ctx.lineTo(x, y) }
    const [x1, y1] = point(span, 0); ctx.lineTo(x1, y1)
    ctx.closePath()
  }
  const line = (scale, phase) => {
    ctx.beginPath()
    for (let s = 0; s <= steps; s++) {
      const u = (s / steps) * span; const v = shore(u, scale, phase)
      const [x, y] = point(u, v); s ? ctx.lineTo(x, y) : ctx.moveTo(x, y)
    }
  }
  const alphaScale = dark ? 0.6 : 1
  ctx.save()
  if (mark.effect === 'soot') {
    // Scorch: browned paper fading in from a charred, burnt-away rim.
    ctx.filter = 'blur(3px)'; region(1); ctx.fillStyle = rgba([120, 72, 32], 0.35 * alphaScale); ctx.fill()
    ctx.filter = 'blur(1.5px)'; region(0.55, 1); ctx.fillStyle = rgba([60, 36, 20], 0.55 * alphaScale); ctx.fill()
    ctx.filter = 'none'
    region(0.22, 2); ctx.lineWidth = 1.6; ctx.strokeStyle = rgba([20, 14, 10], 0.75 * alphaScale); ctx.stroke()
    ctx.globalCompositeOperation = 'destination-out'; region(0.2, 2); ctx.fillStyle = '#000'; ctx.fill()
  } else {
    // Water (or soaked blood): a faint tinted body, mottled, bounded by a thin dark tide line with nested older lines.
    const [Body, Tide] = mark.effect === 'blood' ? [BloodSoakBody, BloodSoakTide] : [WaterBody, WaterTide]
    region(1); ctx.fillStyle = rgba(Body, 0.32 * alphaScale); ctx.fill()
    ctx.save(); region(1); ctx.clip()
    for (let i = 0; i < 6; i++) {
      const [x, y] = point(random() * span, random() * depth * 0.8)
      const r = short * (0.04 + random() * 0.1)
      const g = ctx.createRadialGradient(x, y, 0, x, y, r)
      g.addColorStop(0, rgba(random() < 0.5 ? Body : [200, 180, 150], 0.22 * alphaScale)); g.addColorStop(1, rgba(Body, 0))
      ctx.fillStyle = g; ctx.fillRect(x - r, y - r, 2 * r, 2 * r)
    }
    ctx.restore()
    ctx.lineJoin = 'round'
    ctx.filter = 'blur(1.5px)'; line(0.985); ctx.lineWidth = 4; ctx.strokeStyle = rgba(Tide, 0.35 * alphaScale); ctx.stroke()
    ctx.filter = 'none'; line(1); ctx.lineWidth = 1.4; ctx.strokeStyle = rgba(Tide, 0.9 * alphaScale); ctx.stroke()
    for (let i = 1; i <= edge.tideLines; i++) {
      line(1 - 0.2 * i, i * 1.7); ctx.lineWidth = 0.9; ctx.strokeStyle = rgba(Tide, (0.6 - 0.1 * i) * alphaScale); ctx.stroke()
    }
  }
  ctx.restore()
}

// Page-border wear as real damage: a frayed and chipped trim, dog-eared corners, small tears,
// thumb grime on the outer edge and soft creases. `wear` comes from paperWearForPage.
// outer: 'left' or 'right' (the fore-edge). paperRgb: the sheet's measured mean colour (fallback
// fill). reverseImage: optional page-sized render of the sheet's reverse side (its stock), so the
// folded flap shows real paper, mirrored as the back of the leaf, rather than a flat colour.
export const drawPageWear = (ctx, wear, { width, height, outer = 'right', paperRgb = [236, 226, 204], dark = false, reverseImage = null } = {}) => {
  if (!wear || !(width > 0) || !(height > 0)) return
  const short = Math.min(width, height)
  const alphaScale = dark ? 0.5 : 1
  const random = seeded(`wear|${wear.seed}`)
  const fray = Math.max(0, wear.fray) * short
  const outerX = outer === 'left' ? 0 : width
  const innerX = outer === 'left' ? width : 0
  const inward = outer === 'left' ? 1 : -1
  const grime = [78, 56, 34]

  // Edge depth along each worn side: smooth wander + fine fibre jitter + chips as irregular bites.
  const depthAt = (sideName, along, length) => {
    let d = fray * (0.3 + 0.18 * Math.sin(along * 0.07 + wear.seed % 7) + 0.14 * Math.sin(along * 0.019 + wear.seed % 11))
    d += fray * 0.9 * random() ** 1.5
    for (const chip of wear.chips) {
      if (chip.side !== sideName) continue
      // Lopsided: one flank steeper than the other, a ragged floor, and a rounded-to-pointed profile.
      const half = chip.width * short / 2
      const skew = chip.skew ?? 0
      const dx = along - chip.at * length
      const reach = half * (dx < 0 ? 1 + 0.65 * skew : 1 - 0.65 * skew)
      const t = Math.abs(dx) / Math.max(1, reach)
      if (t >= 1) continue
      const phase = chip.phase ?? 0
      const ragged = 1 + 0.3 * Math.sin(dx * 0.55 + phase) + 0.18 * Math.sin(dx * 1.7 + phase * 2.3) + 0.25 * (random() - 0.5)
      d += chip.depth * short * (1 - t * t) ** (chip.power ?? 1) * Math.max(0.2, ragged)
    }
    return Math.max(0, d)
  }

  // Dog-ear: a fold line between a point on the top/bottom trim and one on the fore-edge, at its own
  // angle (unequal legs) and slightly bowed. The corner beyond it is folded away from the outline.
  const ear = (() => {
    const e = wear.dogEar
    if (!e) return null
    const y = e.corner === 'top' ? 0 : height
    const sy = e.corner === 'top' ? 1 : -1
    const along = (e.legAlong ?? e.size) * short
    const down = (e.legDown ?? e.size) * short
    const a = [outerX + inward * along, y]
    const b = [outerX, y + sy * down]
    const len = Math.hypot(b[0] - a[0], b[1] - a[1])
    const normal = [-(b[1] - a[1]) / len, (b[0] - a[0]) / len]
    const fold = []
    const steps = Math.max(8, Math.round(len / 3))
    for (let s = 0; s <= steps; s++) {
      const t = s / steps
      const bow = (e.bend ?? 0) * len * Math.sin(Math.PI * t) + (s && s < steps ? (random() - 0.5) * 0.6 : 0)
      fold.push([a[0] + (b[0] - a[0]) * t + normal[0] * bow, a[1] + (b[1] - a[1]) * t + normal[1] * bow])
    }
    // The flap's tip: the corner reflected across the fold chord.
    const corner = [outerX, y]
    const ux = (b[0] - a[0]) / len, uy = (b[1] - a[1]) / len
    const proj = (corner[0] - a[0]) * ux + (corner[1] - a[1]) * uy
    const foot = [a[0] + ux * proj, a[1] + uy * proj]
    const tip = [2 * foot[0] - corner[0], 2 * foot[1] - corner[1]]
    return { y, sy, a, b, fold, tip, foot, under: !!e.under }
  })()

  // Outline: inner (spine) edge straight, the other three worn, the dog-ear corner folded away.
  const step = 2
  const points = []
  const horizontalSpan = (sideName, yOf, x0, x1) => {
    const dir = Math.sign(x1 - x0) || 1
    for (let x = x0; dir > 0 ? x <= x1 : x >= x1; x += dir * step) points.push([x, yOf(depthAt(sideName, Math.abs(x - innerX), width))])
  }
  const outerSpan = (y0, y1) => {
    const dir = Math.sign(y1 - y0) || 1
    for (let y = y0; dir > 0 ? y <= y1 : y >= y1; y += dir * step) points.push([outerX + inward * depthAt('outer', y, height), y])
  }
  const topEar = ear && ear.y === 0 ? ear : null
  const bottomEar = ear && ear.y === height ? ear : null
  points.push([innerX, 0])
  horizontalSpan('top', d => d, innerX, topEar ? topEar.a[0] : outerX)
  if (topEar) points.push(...topEar.fold)
  outerSpan(topEar ? topEar.b[1] : 0, bottomEar ? bottomEar.b[1] : height)
  if (bottomEar) points.push(...[...bottomEar.fold].reverse())
  horizontalSpan('bottom', d => height - d, bottomEar ? bottomEar.a[0] : outerX, innerX)
  points.push([innerX, height])

  const trace = () => {
    ctx.beginPath()
    points.forEach(([x, y], i) => i ? ctx.lineTo(x, y) : ctx.moveTo(x, y))
    ctx.closePath()
  }

  // Tears: a narrow split in from the trim along a fibrous, wandering path that tapers to nothing.
  const tearShapes = wear.tears.map(tear => {
    const horizontal = tear.side !== 'outer'
    const base = horizontal
      ? [innerX + (outer === 'left' ? -1 : 1) * tear.at * width, tear.side === 'top' ? 0 : height]
      : [outerX, tear.at * height]
    const inDir = horizontal ? [0, tear.side === 'top' ? 1 : -1] : [inward, 0]
    const tilt = tear.angleDeg * Math.PI / 180
    const dir = [inDir[0] * Math.cos(tilt) - inDir[1] * Math.sin(tilt), inDir[0] * Math.sin(tilt) + inDir[1] * Math.cos(tilt)]
    const normal = [-dir[1], dir[0]]
    const length = tear.length * short
    const waves = [0.5, 0.21, 0.08].map((w, i) => ({ k: Math.PI * 2 / (w * length), a: [0.09, 0.05, 0.02][i] * length, p: random() * 6.283 }))
    const open = Math.max(1.2, length * 0.07)
    const spine = []
    const count = Math.max(12, Math.round(length / 2))
    for (let s = 0; s <= count; s++) {
      const f = s / count
      const along = f * length
      const off = waves.reduce((sum, w) => sum + w.a * Math.sin(w.k * along + w.p), 0) * f + (random() - 0.5) * 0.8
      spine.push({ x: base[0] + dir[0] * along + normal[0] * off, y: base[1] + dir[1] * along + normal[1] * off, w: open * (1 - f) ** 1.3 })
    }
    const lip = sign => spine.map(p => [p.x + normal[0] * sign * p.w / 2 + (random() - 0.5) * 0.5, p.y + normal[1] * sign * p.w / 2 + (random() - 0.5) * 0.5])
    return { left: lip(1), right: lip(-1) }
  })

  ctx.save()
  // Cut the sheet to the worn outline; whatever is behind the page shows through the bites.
  ctx.globalCompositeOperation = 'destination-in'
  trace(); ctx.fillStyle = '#000'; ctx.fill()
  ctx.globalCompositeOperation = 'destination-out'
  for (const { left, right } of tearShapes) {
    ctx.beginPath()
    left.forEach(([x, y], i) => i ? ctx.lineTo(x, y) : ctx.moveTo(x, y))
    for (let i = right.length - 1; i >= 0; i--) ctx.lineTo(right[i][0], right[i][1])
    ctx.closePath(); ctx.fill()
  }
  ctx.globalCompositeOperation = 'source-atop'
  // Aged trim (not a vignette): paper browns from the cut edge inwards, with a thin darker rim
  // right on the deckle, and a wide warm toning band.
  const toned = [150, 98, 48]
  ctx.lineJoin = 'round'
  ctx.filter = 'blur(10px)'
  trace(); ctx.lineWidth = Math.max(10, short * 0.09); ctx.strokeStyle = rgba(toned, 0.16 * wear.edge * alphaScale); ctx.stroke()
  ctx.filter = 'blur(2px)'
  trace(); ctx.lineWidth = Math.max(3, short * 0.014); ctx.strokeStyle = rgba(toned, 0.35 * wear.edge * alphaScale); ctx.stroke()
  ctx.filter = 'blur(0.5px)'
  trace(); ctx.lineWidth = Math.max(1.2, short * 0.003); ctx.strokeStyle = rgba([110, 68, 32], 0.6 * wear.edge * alphaScale); ctx.stroke()
  ctx.filter = 'none'

  // Foxing: small rust-brown specks with a soft halo, densest near the trim.
  const foxCount = Math.round((wear.foxing ?? 0) * 40 * (0.5 + random()))
  for (let i = 0; i < foxCount; i++) {
    const inset = short * 0.3 * random() ** 2.2
    const side = random()
    const run = random()
    const [x, y] = side < 0.3 ? [innerX + (outerX - innerX) * run, inset]
      : side < 0.6 ? [innerX + (outerX - innerX) * run, height - inset]
        : side < 0.9 ? [outerX + inward * inset, height * run]
          : [innerX + (outerX - innerX) * random(), height * random()]
    const r = (0.6 + 3.2 * random() ** 3) * short / 600
    const halo = ctx.createRadialGradient(x, y, 0, x, y, r * 3.5)
    halo.addColorStop(0, rgba([165, 105, 50], 0.18 * alphaScale)); halo.addColorStop(1, rgba([165, 105, 50], 0))
    ctx.fillStyle = halo; ctx.fillRect(x - r * 3.5, y - r * 3.5, r * 7, r * 7)
    ctx.beginPath(); ctx.ellipse(x, y, r, r * (0.6 + 0.4 * random()), random() * Math.PI, 0, Math.PI * 2)
    ctx.fillStyle = rgba([118, 66, 28], (0.35 + 0.35 * random()) * alphaScale); ctx.fill()
  }

  // Torn lips: pale broken fibres on one side, a faint shadow on the other; no drawn hairline.
  for (const { left, right } of tearShapes) {
    const lipLine = (pts, color, alpha, lineWidth, blur) => {
      ctx.filter = blur ? `blur(${blur}px)` : 'none'
      ctx.beginPath(); pts.forEach(([x, y], i) => i ? ctx.lineTo(x, y) : ctx.moveTo(x, y))
      ctx.lineWidth = lineWidth; ctx.strokeStyle = rgba(color, alpha * alphaScale); ctx.stroke()
    }
    lipLine(left, [252, 246, 232], 0.75, 1.4, 0.4)
    lipLine(right, [70, 50, 32], 0.22, 1.6, 1)
    ctx.filter = 'none'
  }

  // Thumb grime where pages are turned: a mottled patch on the fore-edge.
  if (wear.thumb > 0) {
    const ty = wear.thumbAt * height
    for (let i = 0; i < 7; i++) {
      const r = short * (0.05 + random() * 0.07)
      const x = outerX + inward * r * (0.2 + random() * 0.6)
      const y = ty + (random() - 0.5) * short * 0.16
      const g = ctx.createRadialGradient(x, y, 0, x, y, r)
      g.addColorStop(0, rgba(grime, 0.1 * wear.thumb * alphaScale))
      g.addColorStop(1, rgba(grime, 0))
      ctx.fillStyle = g; ctx.fillRect(x - r, y - r, 2 * r, 2 * r)
    }
  }

  // Creases: a soft curved fold near a corner, shadow line with a light ridge beside it.
  for (const crease of wear.creases) {
    const y0 = crease.corner === 'top' ? 0 : height
    const sy = crease.corner === 'top' ? 1 : -1
    const a = crease.length * short
    const start = [outerX, y0 + sy * a * (0.4 + crease.at)]
    const end = [outerX + inward * a * (0.6 + crease.at), y0]
    const control = [outerX + inward * a * 0.45 * (1 + crease.curve), y0 + sy * a * 0.45 * (1 + crease.curve)]
    const curve = (dx, dy, color, alpha, lineWidth, blur) => {
      ctx.filter = blur ? `blur(${blur}px)` : 'none'
      ctx.beginPath(); ctx.moveTo(start[0] + dx, start[1] + dy)
      ctx.quadraticCurveTo(control[0] + dx, control[1] + dy, end[0] + dx, end[1] + dy)
      ctx.lineWidth = lineWidth; ctx.strokeStyle = rgba(color, alpha * alphaScale); ctx.stroke()
    }
    curve(0, 0, [70, 50, 32], wear.creaseOpacity * 1.6, 3, 1.5)
    curve(0, 0, [70, 50, 32], wear.creaseOpacity * 3, 0.9, 0)
    curve(-inward * 1.2, sy * 1.2, [255, 252, 244], wear.creaseOpacity * 3.5, 1, 0)
    ctx.filter = 'none'
  }

  // A dog-ear folded behind the page leaves only the bent rim: a soft shadow along the fold.
  if (ear && ear.under) {
    ctx.filter = 'blur(2.5px)'
    ctx.beginPath(); ear.fold.forEach(([x, y], i) => i ? ctx.lineTo(x, y) : ctx.moveTo(x, y))
    ctx.lineWidth = 5; ctx.strokeStyle = rgba([60, 42, 26], 0.3 * alphaScale); ctx.stroke()
    ctx.filter = 'none'
  }
  ctx.restore()

  // A dog-ear folded over the front: a curled flap. Its tip lifts and rolls back (foreshortened),
  // its free edges bow outward and carry the deckle and toned rim, its back darkens as it curls away
  // from the light, and it casts a lifted shadow onto the page.
  if (ear && !ear.under) {
    const tip = [ear.foot[0] + (ear.tip[0] - ear.foot[0]) * 0.8, ear.foot[1] + (ear.tip[1] - ear.foot[1]) * 0.8]
    const first = ear.fold[0], last = ear.fold[ear.fold.length - 1]
    const centre = [(first[0] + last[0] + tip[0]) / 3, (first[1] + last[1] + tip[1]) / 3]
    const edge = (p, q) => {
      const out = []
      const len = Math.hypot(q[0] - p[0], q[1] - p[1]) || 1
      const mid = [(p[0] + q[0]) / 2, (p[1] + q[1]) / 2]
      const outLen = Math.hypot(mid[0] - centre[0], mid[1] - centre[1]) || 1
      const bulge = [mid[0] + (mid[0] - centre[0]) / outLen * len * 0.1, mid[1] + (mid[1] - centre[1]) / outLen * len * 0.1]
      const nx = -(q[1] - p[1]) / len, ny = (q[0] - p[0]) / len
      const n = Math.max(6, Math.round(len / 2))
      for (let s = 1; s < n; s++) {
        const t = s / n
        const j = fray * 0.6 * (random() ** 1.5 - 0.3)
        const bx = (1 - t) ** 2 * p[0] + 2 * (1 - t) * t * bulge[0] + t * t * q[0]
        const by = (1 - t) ** 2 * p[1] + 2 * (1 - t) * t * bulge[1] + t * t * q[1]
        out.push([bx + nx * j, by + ny * j])
      }
      return out
    }
    const free = [...edge(last, tip), tip, ...edge(tip, first)]
    const flap = [...ear.fold, ...free]
    const path = (pts, dx = 0, dy = 0, close = true) => {
      ctx.beginPath(); pts.forEach(([x, y], i) => i ? ctx.lineTo(x + dx, y + dy) : ctx.moveTo(x + dx, y + dy)); if (close) ctx.closePath()
    }
    const away = [tip[0] - ear.foot[0], tip[1] - ear.foot[1]]
    const awayLen = Math.hypot(away[0], away[1]) || 1
    const ux = away[0] / awayLen, uy = away[1] / awayLen
    ctx.save()
    // Lifted shadow: offset further from the fold the higher the tip rides.
    ctx.filter = `blur(${Math.max(3, awayLen * 0.08)}px)`
    path(flap, ux * awayLen * 0.12, uy * awayLen * 0.12); ctx.fillStyle = rgba([40, 28, 18], 0.35 * alphaScale); ctx.fill()
    ctx.filter = 'blur(1.5px)'
    path(flap, ux * 1.5, uy * 1.5); ctx.fillStyle = rgba([40, 28, 18], 0.25 * alphaScale); ctx.fill()
    ctx.filter = 'none'
    if (reverseImage) {
      // The back of the leaf: the stock mirrored across the page, then lit at the fold and
      // shaded toward the lifted tip.
      ctx.save(); path(flap); ctx.clip()
      ctx.save(); ctx.translate(width, 0); ctx.scale(-1, 1); ctx.drawImage(reverseImage, 0, 0, width, height); ctx.restore()
      const shade = ctx.createLinearGradient(ear.foot[0], ear.foot[1], tip[0], tip[1])
      shade.addColorStop(0, 'rgb(255, 255, 255)')
      shade.addColorStop(0.3, rgba(mix([255, 255, 255], [150, 110, 70], dark ? 0.06 : 0.14), 1))
      shade.addColorStop(1, rgba(mix([255, 255, 255], [100, 70, 42], 0.4), 1))
      ctx.globalCompositeOperation = 'multiply'; ctx.fillStyle = shade; ctx.fillRect(0, 0, width, height)
      const light = ctx.createLinearGradient(ear.foot[0], ear.foot[1], tip[0], tip[1])
      light.addColorStop(0, rgba([255, 250, 240], 0.3 * alphaScale)); light.addColorStop(0.35, rgba([255, 250, 240], 0))
      ctx.globalCompositeOperation = 'source-over'; ctx.fillStyle = light; ctx.fillRect(0, 0, width, height)
      ctx.restore()
    } else {
      const back = mix(paperRgb, [150, 110, 70], dark ? 0.06 : 0.14)
      const g = ctx.createLinearGradient(ear.foot[0], ear.foot[1], tip[0], tip[1])
      g.addColorStop(0, rgba(mix(back, [255, 250, 240], 0.3), 1))
      g.addColorStop(0.3, rgba(back, 1))
      g.addColorStop(1, rgba(mix(back, [100, 70, 42], 0.3), 1))
      path(flap); ctx.fillStyle = g; ctx.fill()
    }
    // Toned, deckled rim on the flap's free edges (its thickness catching the light on one side).
    ctx.lineJoin = 'round'
    ctx.filter = 'blur(1.5px)'
    path(free, 0, 0, false); ctx.lineWidth = Math.max(2.5, short * 0.01); ctx.strokeStyle = rgba([150, 98, 48], 0.4 * alphaScale); ctx.stroke()
    ctx.filter = 'blur(0.4px)'
    path(free, 0, 0, false); ctx.lineWidth = 1; ctx.strokeStyle = rgba([105, 66, 32], 0.6 * alphaScale); ctx.stroke()
    // The rounded fold catches light along its ridge.
    path(ear.fold, 0, 0, false)
    ctx.filter = 'blur(0.8px)'; ctx.lineWidth = 2; ctx.strokeStyle = rgba([255, 250, 240], 0.5 * alphaScale); ctx.stroke()
    ctx.filter = 'none'
    ctx.restore()
  }
}

// The page stack under a worn page: where wear cut the outline (fray, chips, tears, a dog-ear's
// missing corner) the next leaves show through, each with its own wear, a little shaded and offset,
// instead of the background. `leaves`: paperWearForPage results, nearest first. Call after
// drawPageWear on the same ctx. leafImages: optional page-sized renders of each leaf's own stock
// (same order as `leaves`); without one a leaf is filled with paperRgb.
export const drawLeavesUnder = (ctx, leaves, { width, height, outer = 'right', paperRgb = [236, 226, 204], dark = false, leafImages = [] } = {}) => {
  if (!(width > 0) || !(height > 0)) return
  const transform = ctx.getTransform()
  leaves.forEach((wear, depth) => {
    if (!wear) return
    const leaf = document.createElement('canvas')
    leaf.width = ctx.canvas.width; leaf.height = ctx.canvas.height
    const lctx = leaf.getContext('2d', ReaderPaperCanvasContext)
    lctx.setTransform(transform)
    // Deeper leaves sit further in the top page's shadow.
    const darken = (dark ? 0.12 : 0.1) * (depth + 1)
    const shade = mix(paperRgb, [60, 44, 28], darken)
    const image = leafImages[depth]
    if (image) {
      lctx.drawImage(image, 0, 0, width, height)
      lctx.globalCompositeOperation = 'multiply'
      lctx.fillStyle = rgba(mix([255, 255, 255], [60, 44, 28], darken), 1); lctx.fillRect(0, 0, width, height)
      lctx.globalCompositeOperation = 'source-over'
    } else {
      lctx.fillStyle = rgba(shade, 1); lctx.fillRect(0, 0, width, height)
    }
    // A leaf below shows its own frayed trim, chips and tears, never a folded flap.
    drawPageWear(lctx, { ...wear, dogEar: null }, { width, height, outer, paperRgb: shade, dark })
    ctx.save()
    ctx.setTransform(1, 0, 0, 1, 0, 0)
    ctx.globalCompositeOperation = 'destination-over'
    const offset = (depth + 1) * Math.max(1, transform.a)
    ctx.drawImage(leaf, (outer === 'left' ? -1 : 1) * offset * 0.5, offset)
    ctx.restore()
  })
}
