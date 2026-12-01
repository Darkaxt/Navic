// Procedural polymer stock: a cool white sheet with faint jittered hexagon micro-cells,
// a thin iridescent edge sheen and rare hairline scratches. No donor images.
import { paperHash } from '../../../../composeApp/src/androidMain/assets/reader/navic-reader-paper-effects.js'

const seeded = seed => {
  let state = paperHash(`polymer|${seed}`) || 1
  return () => {
    state ^= state << 13; state >>>= 0
    state ^= state >>> 17
    state ^= state << 5; state >>>= 0
    return state / 4294967296
  }
}

// Tiles are cached by their arguments: every page and each leaf below it draws the same few tiles.
const tiles = new Map()
export const generatePolymerTile = ({ size = 512, cellPx = 14, contrast = 0.025, scratchDensity = 0.6, seed = 1 } = {}) => {
  const key = `${size}|${cellPx}|${contrast}|${scratchDensity}|${seed}`
  if (!tiles.has(key)) tiles.set(key, drawPolymerTile(size, cellPx, contrast, scratchDensity, seed))
  return tiles.get(key)
}
const drawPolymerTile = (size, cellPx, contrast, scratchDensity, seed) => {
  const canvas = document.createElement('canvas')
  canvas.width = canvas.height = size
  const ctx = canvas.getContext('2d')
  const random = seeded(seed)
  ctx.fillStyle = 'rgb(244, 247, 250)'
  ctx.fillRect(0, 0, size, size)
  // Hexagon cells: flat-top grid, each vertex jittered, outlined with a barely-there stroke that thins
  // with the cell, so small cells keep the sheet's tone instead of greying it.
  const r = Math.max(1.5, cellPx)
  const w = r * 1.5
  const h = Math.sqrt(3) * r
  ctx.lineWidth = Math.min(1, Math.max(0.35, r / 7))
  for (let col = -1; col * w < size + w; col++) {
    for (let row = -1; row * h < size + h; row++) {
      const cx = col * w
      const cy = row * h + (col % 2 ? h / 2 : 0)
      const shade = 120 + Math.round(random() * 40)
      ctx.strokeStyle = `rgba(${shade}, ${shade + 8}, ${shade + 16}, ${contrast * (0.7 + random() * 0.6)})`
      ctx.beginPath()
      for (let i = 0; i < 6; i++) {
        const angle = Math.PI / 3 * i
        const jitter = r * 0.06 * (random() - 0.5)
        const x = cx + (r + jitter) * Math.cos(angle)
        const y = cy + (r + jitter) * Math.sin(angle)
        if (i === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y)
      }
      ctx.closePath()
      ctx.stroke()
    }
  }
  // Rare hairline scratches.
  const scratches = Math.round(scratchDensity * 4)
  for (let i = 0; i < scratches; i++) {
    const x = random() * size
    const y = random() * size
    const length = size * (0.08 + random() * 0.2)
    const angle = random() * Math.PI
    ctx.strokeStyle = `rgba(255, 255, 255, ${0.35 + random() * 0.3})`
    ctx.lineWidth = 0.6
    ctx.beginPath()
    ctx.moveTo(x, y)
    ctx.lineTo(x + Math.cos(angle) * length, y + Math.sin(angle) * length)
    ctx.stroke()
  }
  return canvas
}

// Thin iridescent sheen along the page edge (drawn over the page, inside its bounds).
export const drawPolymerSheen = (ctx, width, height, strength = 0.35) => {
  const band = Math.max(3, Math.round(Math.min(width, height) * 0.012))
  const gradient = ctx.createLinearGradient(0, 0, width, height)
  gradient.addColorStop(0, `rgba(120, 200, 255, ${strength})`)
  gradient.addColorStop(0.35, `rgba(200, 140, 255, ${strength * 0.8})`)
  gradient.addColorStop(0.7, `rgba(120, 255, 210, ${strength * 0.8})`)
  gradient.addColorStop(1, `rgba(255, 210, 140, ${strength})`)
  ctx.save()
  ctx.strokeStyle = gradient
  ctx.lineWidth = band
  ctx.strokeRect(band / 2, band / 2, width - band, height - band)
  ctx.restore()
}
