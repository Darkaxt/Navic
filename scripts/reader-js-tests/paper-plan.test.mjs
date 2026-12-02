import { test } from 'node:test'
import assert from 'node:assert/strict'
import {
  readerPaperPlan,
  readerPaperPlanDigest,
  readerPlanBelowPages,
  readerPlanBurn,
  readerPlanBurnCurve,
  readerPlanLeaf,
  readerPlanPage,
  readerPlanPageMarks,
  readerPlanPageMirrored,
  readerPlanPagePosition,
  readerPlanPageSide,
  readerPlanPageUrls,
  readerPlanPaperUrl,
  readerPlanWear,
} from '../../composeApp/src/androidMain/assets/reader/navic-reader-paper-plan.js'

const plan = {
  version: 5,
  planId: 'p1',
  papers: ['paper-a', 'paper-b'],
  effects: [
    {
      name: 'blood',
      episodes: [{
        at: 0.1, file: 'mark', x: 0.4, y: 0.5, width: 0.3, rotation: 10,
        liquid: { file: 'liquid', cut: 'liquid-cut', flipY: true },
        pages: [{ opacity: 1 }, { opacity: 0.6 }, { opacity: 0.5, dx: 0.01, rotation: 5 }],
      }],
    },
    {
      name: 'wear',
      episodes: [],
      wear: {
        variants: [{ file: 'wear-0', cut: 'wear-cut-0' }, { file: 'wear-1', cut: null }],
        leaves: [{ variant: 0 }, { variant: 1, flipY: true }],
      },
    },
    {
      name: 'soot',
      episodes: [],
      burn: {
        variants: [{ file: 'burn-0', rim: 'rim-0', cut: 'burn-cut-0' }],
        leaves: [{ variant: 0, intensity: 0.5 }],
        intensity: [{ at: 1, value: 1 }, { at: 0, value: 0.2 }],
        board: 'board',
      },
    },
  ],
}

test('only a v5 plan is drawn, and its digest follows its content', () => {
  assert.equal(readerPaperPlan({ paperPlan: plan }), plan)
  assert.equal(readerPaperPlan({ paperPlan: { ...plan, version: 4 } }), null)
  assert.equal(readerPaperPlan({}), null)
  assert.equal(readerPaperPlanDigest({}), '')
  assert.notEqual(readerPaperPlanDigest({ paperPlan: plan }), readerPaperPlanDigest({ paperPlan: { ...plan, planId: 'p2' } }))
})

test('pages sit on alternate sides; a left-hand page mirrors the plan', () => {
  assert.equal(readerPlanPageSide(0), 'left')
  assert.equal(readerPlanPageSide(1), 'right')
  assert.equal(readerPlanPageSide(0, true), 'right')
  assert.equal(readerPlanPageMirrored(2), true)
  assert.equal(readerPlanPageMirrored(3), false)
  assert.deepEqual([0, 1, 2, 3, 4].map(readerPlanLeaf), [0, 1, 1, 2, 2])
})

test('a spread position maps to its two physical pages', () => {
  assert.deepEqual(readerPlanPagePosition({ ordinal: 3, count: 10 }), { page: 3, count: 10 })
  assert.deepEqual(readerPlanPagePosition({ ordinal: 2, count: 10, spread: true, page: 'left' }), { page: 4, count: 20 })
  assert.deepEqual(readerPlanPagePosition({ ordinal: 2, count: 10, spread: true, page: 'right' }), { page: 5, count: 20 })
  assert.deepEqual(readerPlanPagePosition({ ordinal: 2, count: 10, spread: true, page: 'left', rtl: true }), { page: 5, count: 20 })
  assert.equal(readerPlanPageSide(4, true), 'right')
  assert.equal(readerPlanPagePosition({ ordinal: -1, count: 10 }), null)
  assert.equal(readerPlanPagePosition({ ordinal: 1, count: undefined }), null)
})

test('an episode soaks through the next leaf, then re-prints from fingertips', () => {
  const effects = new Set(['blood'])
  const count = 20
  assert.deepEqual(readerPlanPageMarks(plan, 1, count, effects), { marks: [], cuts: [] })
  const first = readerPlanPageMarks(plan, 2, count, effects)
  assert.equal(first.marks.length, 1)
  assert.deepEqual(first.marks[0], {
    effect: 'blood', url: 'liquid', liquid: true, flipY: true, opacity: 1, blur: 0,
    x: 0.4, y: 0.5, width: 0.3, rotation: 10,
  })
  assert.deepEqual(first.cuts, [{ url: 'liquid-cut', flipY: true }])
  const soaked = readerPlanPageMarks(plan, 3, count, effects).marks[0]
  assert.equal(soaked.liquid, true)
  assert.equal(soaked.opacity, 0.6)
  assert.equal(soaked.blur, 0.8)
  const reprint = readerPlanPageMarks(plan, 4, count, effects)
  assert.equal(reprint.cuts.length, 0)
  assert.equal(reprint.marks[0].url, 'mark')
  assert.equal(reprint.marks[0].liquid, false)
  assert.equal(reprint.marks[0].blur, 0)
  assert.ok(Math.abs(reprint.marks[0].x - 0.41) < 1e-9)
  assert.equal(reprint.marks[0].rotation, 15)
  assert.deepEqual(readerPlanPageMarks(plan, 5, count, effects).marks, [])
  assert.deepEqual(readerPlanPageMarks(plan, 2, count, new Set()).marks, [])
})

test('wear and burn follow the leaf, the burn along the book curve', () => {
  assert.deepEqual(readerPlanWear(plan, 0), { url: 'wear-0', cut: 'wear-cut-0', flipY: false })
  assert.deepEqual(readerPlanWear(plan, 2), { url: 'wear-1', cut: null, flipY: true })
  assert.equal(readerPlanBurnCurve([{ at: 1, value: 1 }, { at: 0, value: 0.2 }], 0.5), 0.6000000000000001)
  assert.equal(readerPlanBurnCurve([], 0.5), 1)
  const burn = readerPlanBurn(plan, 10, 20)
  assert.equal(burn.url, 'burn-0')
  assert.equal(burn.rim, 'rim-0')
  assert.equal(burn.board, 'board')
  assert.ok(Math.abs(burn.alpha - 0.3) < 1e-9)
})

test('the leaves below lie on the page side of the spine, deepest first', () => {
  assert.deepEqual(readerPlanBelowPages(3, 20), [{ page: 9, k: 3 }, { page: 7, k: 2 }, { page: 5, k: 1 }])
  assert.deepEqual(readerPlanBelowPages(2, 20), [{ page: 0, k: 1 }])
  assert.deepEqual(readerPlanBelowPages(17, 20), [{ page: 19, k: 1 }])
})

test('a page gathers its plan by switch and is null when it draws nothing', () => {
  const page = readerPlanPage(plan, 2, 20)
  assert.equal(page.marks.length, 1)
  assert.ok(page.wear && page.burn)
  assert.deepEqual(page.below.map(leaf => leaf.page), [0])
  assert.equal(page.below[0].paper, readerPlanPaperUrl(plan, 0))
  assert.ok(['paper-a', 'paper-b'].includes(page.below[0].paper))
  const noStains = readerPlanPage(plan, 2, 20, { stains: false })
  assert.equal(noStains.marks.length, 0)
  assert.equal(noStains.cuts.length, 0)
  const noEdges = readerPlanPage(plan, 2, 20, { edges: false })
  assert.equal(noEdges.wear, null)
  assert.equal(noEdges.burn, null)
  assert.equal(readerPlanPage(plan, 9, 20, { edges: false }), null)
  assert.equal(readerPlanPage(plan, 20, 20), null)
  assert.equal(readerPlanPage(null, 2, 20), null)
  const urls = readerPlanPageUrls(page)
  for (const url of ['liquid', 'liquid-cut', 'wear-1', 'burn-0', 'rim-0', 'burn-cut-0', 'board', 'wear-0', 'wear-cut-0']) {
    assert.ok(urls.includes(url), url)
  }
})
