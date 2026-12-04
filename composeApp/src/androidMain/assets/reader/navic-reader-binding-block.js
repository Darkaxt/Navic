// The case's page blocks as a stack of real leaves: each leaf has the book's wear and burn cuts
// (its corners rounded), the stack leans a little and its lines are uneven. A block is painted once
// per shape and reused (deepest leaf first; a thinner block drops leaves from the bottom). The leaves
// are the book's own paper, and the top ones also lie under the page, where its worn or burnt
// corners show them instead of the bare board.
import { readerBindingCaseWear } from './navic-reader-binding.js'
import { paperHash } from './navic-reader-paper-effects.js'
import { drawReaderPlanLeafFace, readerPaperLeafSheet, trackReaderPaperPlanPaint } from './navic-reader-paper-plan-paint.js'
import { PlanBelowShade, readerPaperPlan, readerPlanBurn, readerPlanPaperUrl, readerPlanWear } from './navic-reader-paper-plan.js'

export const ReaderBlockLine = '#857256'
// Leaves painted under the page (the deepest of them uncut: the rest of the block), their scale and
// their shade per leaf of depth (half the cut page's below-leaf shade: at full shade the uncut
// leaf read as a dark band round every worn edge).
export const ReaderBlockUnderLeaves = 3
export const ReaderBlockUnderShade = PlanBelowShade / 2
const ReaderBlockUnderScale = 0.5
// Corner radius of a leaf without cuts, in lab px.
export const ReaderBlockCornerRadius = 5
// Per-leaf lean (x shift per px of height) and tone range: "not perfectly vertical".
export const ReaderBlockLean = 0.0012
export const ReaderBlockTone = [0.92, 1.04]
// How far a leaf's light face sits inside its edge line, in leaf steps.
export const ReaderBlockFace = 0.4
// A leaf's cuts are pressed into the thin block: at full depth a page's ragged edge (tens of px)
// would cross every line of the block, so a leaf's typical edge wear is squeezed to this many leaf
// steps (its worn corners keep their larger, rounded retreat).
export const ReaderBlockRagged = 0.8
const ReaderBlockEdgeScan = 240

const blocks = new Map()
const BlockCacheSize = 12
const masks = new Map()
const MaskCacheSize = 24
const papers = new Map()
const PaperCacheSize = 8

/** A fixed pseudo-random stream per side, so every book reuses the same leaf jitter. */
const random = seed => {
  let state = paperHash(seed) || 1
  return () => {
    state = Math.imul(state ^ (state >>> 15), 0x2c1b3c6d) >>> 0
    state = (state + 0x6d2b79f5) >>> 0
    return state / 4294967296
  }
}

/**
 * The leaves of a block, top (under the page) first: their outward and downward offsets (CSS px),
 * lean, tone and the plan page whose cuts they carry.
 */
export const readerBlockLeaves = spec => {
  const next = random(`navic-block-${spec.side}`)
  const step = spec.block / spec.leaves
  const bottomStep = spec.bottom / spec.leaves
  const leaves = []
  for (let i = 1; i <= spec.leaves; i++) {
    leaves.push({
      dx: Math.max(0, i * step + (next() - 0.5) * 0.6 * step),
      dy: i * bottomStep,
      lean: (next() * 2 - 1) * ReaderBlockLean,
      tone: ReaderBlockTone[0] + next() * (ReaderBlockTone[1] - ReaderBlockTone[0]),
      page: spec.side === 'left' ? 2 * i + 2 : 2 * i + 1,
    })
  }
  return leaves
}

const canvas = (w, h) => {
  const el = document.createElement('canvas')
  el.width = Math.max(1, Math.round(w))
  el.height = Math.max(1, Math.round(h))
  return el
}

const tinted = (source, colour) => {
  const out = canvas(source.width, source.height)
  const ctx = out.getContext('2d')
  ctx.drawImage(source, 0, 0)
  ctx.globalCompositeOperation = 'source-in'
  ctx.fillStyle = colour
  ctx.fillRect(0, 0, out.width, out.height)
  return out
}

// One leaf's face as the page below a cut shows it (paper, wear toning, scorch), at width x height:
// the block's edges take the same tone as the page's edge.
const paperLeaf = (stock, leaf, mirrored, width, height) => {
  const key = JSON.stringify([stock, leaf, mirrored, Math.round(width), Math.round(height)])
  let entry = papers.get(key)
  if (!entry) {
    entry = drawReaderPlanLeafFace(canvas(width, height), leaf, stock, mirrored)
    papers.set(key, entry)
    if (papers.size > PaperCacheSize) papers.delete(papers.keys().next().value)
  }
  return entry
}

// The sheet's shape filled with the paper.
const papered = (sheet, paper) => {
  const out = canvas(sheet.width, sheet.height)
  const ctx = out.getContext('2d')
  ctx.drawImage(sheet, 0, 0)
  ctx.globalCompositeOperation = 'source-in'
  ctx.drawImage(paper, 0, 0, out.width, out.height)
  return out
}

// The median depth (px) of the sheet's cut along its outer edge: side (rows from the fore-edge) or
// bottom (columns from the tail), scanning up to ReaderBlockEdgeScan px in.
const edgeDepth = (sheet, part, mirrored) => {
  const side = part === 'side'
  const scan = Math.min(ReaderBlockEdgeScan, side ? sheet.width : sheet.height)
  const ctx = sheet.getContext('2d', { willReadFrequently: true })
  const x0 = side ? (mirrored ? 0 : sheet.width - scan) : 0
  const y0 = side ? 0 : sheet.height - scan
  const w = side ? scan : sheet.width
  const h = side ? sheet.height : scan
  const data = ctx.getImageData(x0, y0, w, h).data
  const depths = []
  const lines = side ? h : w
  for (let line = 0; line < lines; line += 4) {
    let depth = 0
    for (; depth < scan; depth++) {
      const x = side ? (mirrored ? depth : w - 1 - depth) : line
      const y = side ? line : h - 1 - depth
      if (data[(y * w + x) * 4 + 3] >= 128) break
    }
    if (depth < scan) depths.push(depth)
  }
  depths.sort((a, b) => a - b)
  return depths.length ? depths[depths.length >> 1] : 0
}

// A leaf's outer bands (side: the fore-edge strip, full height; bottom: the tail strip, full width),
// each in the paper and the line colour, at device px.
const leafBands = async (cut, page, sideW, bottomH, mirrored, radius, amp, paper) => {
  const key = JSON.stringify([cut, page.width, page.height, sideW, bottomH, mirrored, radius, amp, paper.key])
  let entry = masks.get(key)
  if (!entry) {
    entry = (async () => {
      const sheet = await readerPaperLeafSheet(cut, page.width, page.height, mirrored, radius)
      const squeeze = part => Math.min(1, amp[part] / Math.max(1, edgeDepth(sheet, part, mirrored)))
      const across = Math.min(sheet.width, sideW / squeeze('side'))
      const rise = Math.min(sheet.height, bottomH / squeeze('bottom'))
      const crop = source => {
        const side = canvas(sideW, source.height)
        side.getContext('2d').drawImage(source, mirrored ? 0 : source.width - across, 0, across, side.height, 0, 0, side.width, side.height)
        const bottom = canvas(source.width, bottomH)
        bottom.getContext('2d').drawImage(source, 0, source.height - rise, bottom.width, rise, 0, 0, bottom.width, bottom.height)
        return { side, bottom }
      }
      const shape = crop(sheet)
      const leaf = crop(papered(sheet, await paper.canvas))
      return {
        side: { leaf: leaf.side, line: tinted(shape.side, ReaderBlockLine) },
        bottom: { leaf: leaf.bottom, line: tinted(shape.bottom, ReaderBlockLine) },
      }
    })()
    masks.set(key, entry)
    if (masks.size > MaskCacheSize) masks.delete(masks.keys().next().value)
  }
  return entry
}

// The top leaves under the page (CSS box spec.underBox), deepest first and darker with depth, each
// shifted outward and down by its offset. The page's cut corners show them, not the board.
const paintUnder = async (spec, leaves, cuts, scale, paperOf) => {
  const u = scale * ReaderBlockUnderScale
  const out = canvas(spec.underBox.w * u, spec.underBox.h * u)
  const ctx = out.getContext('2d')
  const left = spec.side === 'left'
  const real = spec.underLeaves ?? Infinity
  const count = Math.min(leaves.length, ReaderBlockUnderLeaves, real)
  if (count <= 0) return null
  const radius = ReaderBlockCornerRadius * spec.unit * u
  for (let index = count - 1; index >= 0; index--) {
    const leaf = leaves[index]
    // The deepest stands for the rest of the block (uncut) unless it is the book's last leaf.
    const deepest = index === count - 1 && real > count
    const sheet = await readerPaperLeafSheet(deepest ? {} : cuts(leaf.page), out.width, out.height, left, radius)
    const face = papered(sheet, await paperOf(leaf.page, left, out.width, out.height))
    const fctx = face.getContext('2d')
    fctx.globalCompositeOperation = 'source-atop'
    fctx.fillStyle = `rgba(0,0,0,${ReaderBlockUnderShade * (index + 1)})`
    fctx.fillRect(0, 0, face.width, face.height)
    ctx.drawImage(face, (left ? -leaf.dx : leaf.dx) * u, leaf.dy * u)
  }
  return out.toDataURL('image/png')
}

const paintBlock = async (spec, cuts, scale, paperOf) => {
  const s = v => v * scale
  const leaves = readerBlockLeaves(spec)
  const page = { width: s(spec.page.width), height: s(spec.page.height) }
  const sideBand = canvas(s(spec.sideBox.w), s(spec.sideBox.h))
  const bottomBand = canvas(s(spec.bottomBox.w), s(spec.bottomBox.h))
  const sctx = sideBand.getContext('2d')
  const bctx = bottomBand.getContext('2d')
  const left = spec.side === 'left'
  const radius = s(ReaderBlockCornerRadius * spec.unit)
  const step = spec.block / spec.leaves
  const bottomStep = spec.bottom / spec.leaves
  const bandPage = leaves[0]?.page ?? 0
  const bandPaper = { key: bandPage, canvas: paperOf(bandPage, left, page.width * ReaderBlockUnderScale, page.height * ReaderBlockUnderScale) }
  // Deepest leaf first: its line, then its face a little inside it, then the leaf above covers it.
  for (let index = leaves.length - 1; index >= 0; index--) {
    const leaf = leaves[index]
    const bands = await leafBands(cuts(leaf.page), page, sideBand.width, bottomBand.height, left, radius, { side: s(ReaderBlockRagged * step), bottom: s(ReaderBlockRagged * bottomStep) }, bandPaper)
    for (const [kind, inset] of [['line', 0], ['leaf', ReaderBlockFace]]) {
      const dx = s(leaf.dx - inset * step)
      const dy = s(leaf.dy - inset * bottomStep)
      const filter = `brightness(${leaf.tone.toFixed(3)})`
      // Side strip: the leaf's outer edge sits dx beyond the page's edge, leaning about mid-height.
      const side = bands.side[kind]
      sctx.save()
      sctx.filter = filter
      sctx.setTransform(1, 0, leaf.lean, 1, -leaf.lean * page.height / 2, 0)
      sctx.drawImage(side, left ? sideBand.width - dx : dx - side.width, dy)
      sctx.restore()
      // Bottom strip: the leaf reaches from the spine to its outer edge, dy below the page.
      const bottom = bands.bottom[kind]
      bctx.save()
      bctx.filter = filter
      bctx.drawImage(bottom, left ? -dx : 0, dy - bottom.height, page.width + dx, bottom.height)
      bctx.restore()
    }
  }
  return {
    side: sideBand.toDataURL('image/png'),
    bottom: bottomBand.toDataURL('image/png'),
    under: spec.underBox ? await paintUnder(spec, leaves, cuts, scale, paperOf) : null,
  }
}

/**
 * The block painter for updateReaderBindingLayer: spec => { key, side, bottom, under }, the parts' image
 * URLs once painted (null while painting; the strips marked with the key get them when done).
 */
export const readerBindingBlockPainter = (settings, bookPages) => {
  if (typeof document === 'undefined') return null
  const plan = readerPaperPlan(settings)
  const wear = readerBindingCaseWear(settings)
  const scale = Math.max(1, Number(globalThis.devicePixelRatio) || 1)
  const stock = settings?.paperStock
  return spec => {
    const count = Math.max(2 * spec.leaves + 2, Number(bookPages) || 0)
    const cuts = p => ({
      wear: plan && wear.wear ? readerPlanWear(plan, p) : null,
      burn: plan && wear.burn ? readerPlanBurn(plan, p, count) : null,
    })
    const paperOf = (p, mirrored, width, height) =>
      paperLeaf(stock, { page: p, paper: plan ? readerPlanPaperUrl(plan, p) : '', ...cuts(p) }, mirrored, width, height)
    const cutKeys = readerBlockLeaves(spec).map(leaf => {
      const c = cuts(leaf.page)
      return [c.wear?.cut || '', !!c.wear?.flipY, c.burn?.cut || '', !!c.burn?.flipY].join(',')
    })
    const round = v => Math.round(v * scale)
    const key = paperHash(JSON.stringify([
      spec.side, spec.leaves, round(spec.block), round(spec.bottom), round(spec.page.width), round(spec.page.height),
      round(spec.sideBox.w), round(spec.sideBox.h), round(spec.bottomBox.w), round(spec.bottomBox.h),
      round(spec.underBox?.w || 0), round(spec.underBox?.h || 0), Math.min(ReaderBlockUnderLeaves, spec.underLeaves ?? ReaderBlockUnderLeaves), scale, cutKeys, stock || '', plan?.papers || [],
    ])).toString(36)
    let entry = blocks.get(key)
    if (!entry) {
      entry = { side: null, bottom: null, under: null }
      blocks.set(key, entry)
      if (blocks.size > BlockCacheSize) blocks.delete(blocks.keys().next().value)
      trackReaderPaperPlanPaint(paintBlock(spec, cuts, scale, paperOf).then(urls => {
        Object.assign(entry, urls)
        for (const part of ['side', 'bottom', 'under']) {
          if (!urls[part]) continue
          for (const el of document.querySelectorAll(`[data-navic-binding-block="${key}:${part}"]`)) {
            el.style.background = `url("${urls[part]}") 0 0 / 100% 100% no-repeat`
          }
        }
      }).catch(() => { blocks.delete(key) }))
    }
    return { key, side: entry.side, bottom: entry.bottom, under: entry.under }
  }
}
