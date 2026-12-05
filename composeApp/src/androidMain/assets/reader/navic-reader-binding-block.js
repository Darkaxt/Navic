// The case's page blocks as a stack of real leaves: each leaf has the book's wear and burn cuts
// (its corners rounded), the stack leans a little and its lines are uneven. A block is painted once
// per shape and reused (deepest leaf first; a thinner block drops leaves from the bottom). The leaves
// are the book's own paper. Under a worn or burnt page lies the board (navic-reader-binding.js).
import { readerBindingCaseWear } from './navic-reader-binding.js'
import { paperHash } from './navic-reader-paper-effects.js'
import {
  drawReaderPlanLeafFace, readerPaintedImageUrl, readerPaperLeafSheet, releaseReaderPaintedImageUrl, trackReaderPaperPlanPaint,
} from './navic-reader-paper-plan-paint.js'
import { readerPaperPlan, readerPlanBurn, readerPlanPaperUrl, readerPlanWear } from './navic-reader-paper-plan.js'

export const ReaderBlockLine = '#857256'
// The paper of the strips' leaves is painted at this share of the page's resolution.
const ReaderBlockPaperScale = 0.5
// Corner radius of a leaf without cuts, in lab px.
export const ReaderBlockCornerRadius = 5
// Per-leaf lean (x shift per px of height) and tone range: "not perfectly vertical".
export const ReaderBlockLean = 0.0012
export const ReaderBlockTone = [0.92, 1.04]
// How far a leaf's edge line shows round its light face, in leaf steps (at least one device px):
// on every side, so each leaf keeps its border at the head and the spine side too.
export const ReaderBlockFace = 0.4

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

// A leaf's whole worn shape (its own cuts, rounded corners) in the line colour and in the paper, at
// device px, cached per shape: the block's edge follows the tears instead of a straight band.
// Keyed by the cuts' shapes only: a page's burn strength, overlay and rim do not change its outline,
// and keying by them made nearly every leaf a miss (#89).
export const readerBlockLeafShapeKey = (cut, page, mirrored, radius, paperKey) => JSON.stringify([
  cut?.wear?.cut || '', !!cut?.wear?.flipY, cut?.burn?.cut || '', !!cut?.burn?.flipY,
  page.width, page.height, mirrored, radius, paperKey,
])

const leafShape = async (cut, page, mirrored, radius, paper) => {
  const key = readerBlockLeafShapeKey(cut, page, mirrored, radius, paper.key)
  let entry = masks.get(key)
  if (entry) {
    // Most recently used last, so the shapes a block keeps reusing stay cached.
    masks.delete(key)
    masks.set(key, entry)
  } else {
    entry = (async () => {
      const sheet = await readerPaperLeafSheet(cut, page.width, page.height, mirrored, radius)
      return { line: tinted(sheet, ReaderBlockLine), leaf: papered(sheet, await paper.canvas) }
    })()
    masks.set(key, entry)
    if (masks.size > MaskCacheSize) masks.delete(masks.keys().next().value)
  }
  return entry
}

// The block as one image over spec.stackBox: every leaf whole, deepest first, each shifted outward
// and down by its offset under the page (the page covers them; its cuts show their torn edges and,
// beyond them, the board).
const paintBlock = async (spec, cuts, scale, paperOf, key) => {
  const s = v => v * scale
  const leaves = readerBlockLeaves(spec)
  const page = { width: s(spec.page.width), height: s(spec.page.height) }
  const out = canvas(s(spec.stackBox.w), s(spec.stackBox.h))
  const ctx = out.getContext('2d')
  const left = spec.side === 'left'
  const ox = s(spec.page.left - spec.stackBox.x)
  const oy = s(spec.page.top - spec.stackBox.y)
  const radius = s(ReaderBlockCornerRadius * spec.unit)
  const step = spec.block / spec.leaves
  const bottomStep = spec.bottom / spec.leaves
  const paperPage = leaves[0]?.page ?? 0
  const paper = { key: paperPage, canvas: paperOf(paperPage, left, page.width * ReaderBlockPaperScale, page.height * ReaderBlockPaperScale) }
  // Deepest leaf first: its edge line spread round it on every side, then its face, then the leaf
  // above covers it.
  const edge = Math.max(1, s(ReaderBlockFace * Math.min(step, bottomStep || step)))
  const around = [[-edge, 0], [edge, 0], [0, -edge], [0, edge]]
  for (let index = leaves.length - 1; index >= 0; index--) {
    const leaf = leaves[index]
    const shape = await leafShape(cuts(leaf.page), page, left, radius, paper)
    const x = ox + (left ? -s(leaf.dx) : s(leaf.dx))
    const y = oy + s(leaf.dy)
    ctx.save()
    ctx.filter = `brightness(${leaf.tone.toFixed(3)})`
    // Not perfectly vertical: each leaf leans a little about mid-height.
    ctx.setTransform(1, 0, leaf.lean, 1, -leaf.lean * (oy + page.height / 2), 0)
    for (const [ex, ey] of around) ctx.drawImage(shape.line, x + ex, y + ey)
    ctx.drawImage(shape.leaf, x, y)
    ctx.restore()
  }
  return { stack: await readerPaintedImageUrl(out, `block:${key}:stack`) }
}

/**
 * The block painter for updateReaderBindingLayer: spec => { key, stack }, the block's image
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
      round(spec.stackBox.w), round(spec.stackBox.h),
      scale, cutKeys, stock || '', plan?.papers || [],
    ])).toString(36)
    let entry = blocks.get(key)
    if (!entry) {
      entry = { stack: null }
      blocks.set(key, entry)
      if (blocks.size > BlockCacheSize) {
        const oldest = blocks.keys().next().value
        releaseReaderPaintedImageUrl(blocks.get(oldest)?.stack)
        blocks.delete(oldest)
      }
      trackReaderPaperPlanPaint(paintBlock(spec, cuts, scale, paperOf, key).then(urls => {
        if (blocks.get(key) !== entry) {
          // Evicted while painting: nothing will show it.
          releaseReaderPaintedImageUrl(urls.stack)
          return
        }
        Object.assign(entry, urls)
        for (const part of ['stack']) {
          if (!urls[part]) continue
          for (const el of document.querySelectorAll(`[data-navic-binding-block="${key}:${part}"]`)) {
            el.style.background = `url("${urls[part]}") 0 0 / 100% 100% no-repeat`
          }
        }
      }).catch(() => { blocks.delete(key) }))
    }
    return { key, stack: entry.stack }
  }
}
