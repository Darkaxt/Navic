import { test } from 'node:test'
import assert from 'node:assert/strict'

const makeStyle = () => {
  const props = new Map()
  return new Proxy({
    setProperty(name, value, priority = '') { props.set(name, { value: String(value), priority }) },
    getPropertyValue(name) { return props.get(name)?.value ?? '' },
    getPropertyPriority(name) { return props.get(name)?.priority ?? '' },
    removeProperty(name) { props.delete(name) },
  }, {
    set(target, key, value) {
      if (key in target) target[key] = value
      else props.set(String(key), { value: String(value), priority: '' })
      return true
    },
    get(target, key) {
      if (key in target) return target[key]
      return props.get(String(key))?.value ?? ''
    },
  })
}

class FakeElement {
  constructor(tag = 'foliate-fxl') {
    this.tagName = tag.toUpperCase()
    this.localName = tag.toLowerCase()
    this.style = makeStyle()
    this.dataset = {}
    this.children = []
    this.attributes = new Map()
    this.listeners = new Map()
  }
  append(...nodes) {
    for (const node of nodes) this.children.push(node)
  }
  replaceChildren(...nodes) {
    this.children = [...nodes]
  }
  querySelectorAll(selector) {
    const out = []
    const walk = nodes => {
      for (const node of nodes) {
        if (node.localName === selector) out.push(node)
        if (node.children?.length) walk(node.children)
      }
    }
    walk(this.children)
    return out
  }
  setAttribute(name, value) {
    const prev = this.attributes.get(name) ?? null
    this.attributes.set(name, String(value))
    this.attributeChangedCallback?.(name, prev, String(value))
  }
  getAttribute(name) {
    return this.attributes.get(name) ?? null
  }
  removeAttribute(name) {
    const prev = this.attributes.get(name) ?? null
    this.attributes.delete(name)
    this.attributeChangedCallback?.(name, prev, null)
  }
  addEventListener(type, fn, options) {
    const list = this.listeners.get(type) ?? []
    list.push({ fn, once: Boolean(options?.once) })
    this.listeners.set(type, list)
  }
  dispatchEvent(event) {
    const list = this.listeners.get(event.type) ?? []
    this.listeners.set(event.type, list.filter(entry => !entry.once))
    for (const entry of list) entry.fn(event)
    return true
  }
  attachShadow() {
    this._shadow = new FakeElement('shadow-root')
    return this._shadow
  }
  getBoundingClientRect() {
    return this._rect ?? { width: 1480, height: 924 }
  }
}

class FakeIframe extends FakeElement {
  constructor() {
    super('iframe')
    this._src = ''
  }
  get src() { return this._src }
  set src(value) {
    this._src = value
    const pageIndex = Number(String(value).replace('page:', ''))
    const img = { naturalWidth: 900, naturalHeight: 1300, complete: true, async decode() {} }
    this.contentDocument = {
      documentElement: { localName: 'html', dataset: {}, style: makeStyle() },
      body: { textContent: '', style: makeStyle(), setAttribute() {} },
      images: [img],
      querySelector: sel => (sel === 'img' ? img : null),
      __pageIndex: pageIndex,
    }
    queueMicrotask(() => this.dispatchEvent({ type: 'load' }))
  }
}

globalThis.HTMLElement = FakeElement
globalThis.ResizeObserver = class { observe() {} unobserve() {} }
globalThis.CustomEvent = class {
  constructor(type, init = {}) {
    this.type = type
    this.detail = init.detail
  }
}
globalThis.customElements = { define() {} }
globalThis.document = {
  documentElement: new FakeElement('html'),
  body: new FakeElement('body'),
  getElementById: () => null,
  createElement: tag => (tag === 'iframe' ? new FakeIframe() : new FakeElement(tag)),
}
globalThis.window = {
  innerWidth: 1480,
  innerHeight: 924,
  NavicReaderHost: { postMessage() {} },
}
globalThis.requestAnimationFrame = () => 0

const { FixedLayout } =
  await import('../../composeApp/src/androidMain/assets/reader/vendor/foliate-js/fixed-layout.js')
const { NavicReaderPageTurnMethods } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-page-turns.js')
const { NavicReaderPaginationMethods } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-pagination.js')
const { NavicReaderViewportMethods } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-viewport.js')
const { NavicReaderShellCoverMethods } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-shell-cover.js')
const { NavicReaderAppearanceMethods } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-appearance.js')
const {
  readerSurfaceSpreadMode,
  readerSurfaceSpreadGutterVisible,
} = await import('../../composeApp/src/androidMain/assets/reader/navic-reader-paper-surface.js')

const visiblePageIndices = renderer => {
  const out = []
  for (const wrapper of renderer._shadow.children) {
    if (wrapper.localName !== 'div' || wrapper.style.display === 'none') continue
    const iframe = wrapper.children.find(child => child.localName === 'iframe')
    if (!iframe || iframe.style.display === 'none') continue
    const pageIndex = iframe.contentDocument?.__pageIndex
    if (Number.isInteger(pageIndex)) out.push(pageIndex)
  }
  return out
}

const createComicRuntime = ({ pageCount, width, height, dir = 'ltr', spread = undefined }) => {
  window.innerWidth = width
  window.innerHeight = height
  const book = {
    dir,
    rendition: spread ? { layout: 'pre-paginated', spread } : { layout: 'pre-paginated' },
    sections: Array.from({ length: pageCount }, (_, i) => ({
      id: `p${String(i + 1).padStart(2, '0')}.png`,
      load: async () => `page:${i}`,
    })),
  }
  const renderer = new FixedLayout()
  renderer._rect = { width, height }
  renderer.open(book)
  const relocations = []
  const history = []
  const runtime = {
    ...NavicReaderPageTurnMethods,
    ...NavicReaderPaginationMethods,
    ...NavicReaderViewportMethods,
    ...NavicReaderShellCoverMethods,
    ...NavicReaderAppearanceMethods,
    readerSettings: {},
    readerDirectionModeValue: dir,
    fixedLayoutNavigationPageIndex: null,
    fixedLayoutNavigationDirection: null,
    currentPagePosition: null,
    lastRelocateDetail: null,
    pageTurnQueue: [],
    suppressedCoverSectionIndexes: new Set(),
    embeddedCoverSuppressedSectionIndexes: new Set(),
    contentDocuments: () => [],
    canReturnToShellCover: () => false,
    cancelControlledRelocation() {},
    renderSurfacePaperTextureLayers() {},
    renderTapZoneOverlayLayer() {},
    scheduleCommittedRelocation() {},
    logContentLayout() {},
    view: {
      style: makeStyle(),
      isFixedLayout: true,
      book,
      renderer,
      history: { pushState: state => history.push(state) },
      async goTo() { return false },
    },
  }
  // Mirrors navic-reader.js onLoad -> applyReaderViewportLayout -> setAttribute('zoom', ...).
  renderer.addEventListener('load', () => {
    runtime.applyReaderViewportLayout('load')
    runtime.applyReaderDirection(runtime.readerDirectionModeValue, false)
  })
  renderer.addEventListener('relocate', event => {
    runtime.lastRelocateDetail = event.detail
    const pos = runtime.fixedLayoutPagePosition(event.detail)
    runtime.currentPagePosition = pos
    runtime.syncFixedLayoutNavigationPageIndex(pos)
    relocations.push(pos)
  })
  return { runtime, renderer, book, relocations, history }
}

for (const [label, opts] of [
  ['landscape LTR even (6)', { pageCount: 6, width: 1480, height: 924, dir: 'ltr' }],
  ['landscape LTR odd (5)', { pageCount: 5, width: 1480, height: 924, dir: 'ltr' }],
  ['landscape RTL even (6)', { pageCount: 6, width: 1480, height: 924, dir: 'rtl' }],
  ['landscape RTL odd (5)', { pageCount: 5, width: 1480, height: 924, dir: 'rtl' }],
  ['portrait LTR even (6)', { pageCount: 6, width: 924, height: 1480, dir: 'ltr' }],
  ['portrait LTR odd (5)', { pageCount: 5, width: 924, height: 1480, dir: 'ltr' }],
  ['portrait RTL even (6)', { pageCount: 6, width: 924, height: 1480, dir: 'rtl' }],
  ['portrait RTL odd (5)', { pageCount: 5, width: 924, height: 1480, dir: 'rtl' }],
]) {
  test(`comic visits every page once forward and back: ${label}`, async () => {
    const { runtime, renderer } = createComicRuntime(opts)
    await renderer.goTo({ index: 0 })

    const forwardScreens = [visiblePageIndices(renderer)]
    const assertReportedOnScreen = () => {
      const visible = visiblePageIndices(renderer)
      const reported = runtime.currentPagePosition?.pageIndex
      assert.ok(visible.includes(reported), `reported page ${reported} must be on screen [${visible}]`)
      assert.equal(renderer.index, reported)
    }
    assertReportedOnScreen()

    for (let step = 0; step < opts.pageCount + 2; step++) {
      const prev = visiblePageIndices(renderer)
      const moved = await runtime.performPageTurn('next')
      if (!moved) break
      const next = visiblePageIndices(renderer)
      assert.notDeepEqual(next, prev, 'every turn must change what is shown')
      assertReportedOnScreen()
      forwardScreens.push(next)
    }

    const forwardSeen = forwardScreens.flat().sort((a, b) => a - b)
    const expected = Array.from({ length: opts.pageCount }, (_, i) => i)
    assert.deepEqual(forwardSeen, expected, 'forward pass must see every page exactly once')

    const backwardScreens = [visiblePageIndices(renderer)]
    for (let step = 0; step < opts.pageCount + 2; step++) {
      const prev = visiblePageIndices(renderer)
      const moved = await runtime.performPageTurn('previous')
      if (!moved) break
      const next = visiblePageIndices(renderer)
      assert.notDeepEqual(next, prev, 'every backward turn must change what is shown')
      assertReportedOnScreen()
      backwardScreens.push(next)
    }

    const backwardSeen = backwardScreens.flat().sort((a, b) => a - b)
    assert.deepEqual(backwardSeen, expected, 'backward pass must see every page exactly once')
    assert.deepEqual(visiblePageIndices(renderer), [0], 'backward pass must return to page 0')
  })
}

test('reopening a comic at any saved page shows and reports that page', async () => {
  for (const [width, height] of [[1480, 924], [924, 1480]]) {
    for (const dir of ['ltr', 'rtl']) {
      for (let saved = 0; saved < 6; saved++) {
        const { runtime, renderer } = createComicRuntime({ pageCount: 6, width, height, dir })
        await renderer.goTo({ index: saved })
        const visible = visiblePageIndices(renderer)
        assert.ok(visible.includes(saved), `saved page ${saved} must be visible in [${visible}]`)
        assert.equal(renderer.index, saved)
        assert.equal(runtime.currentPagePosition?.pageIndex, saved)
      }
    }
  }
})

test('applyReaderViewportLayout keeps flex display on foliate-fxl and block on paginator', () => {
  const { runtime, renderer } = createComicRuntime({ pageCount: 6, width: 1480, height: 924 })
  runtime.applyReaderViewportLayout('view-opened')
  assert.equal(renderer.style.getPropertyValue('display'), 'flex')

  const paginator = new FakeElement('foliate-paginator')
  runtime.view.isFixedLayout = false
  runtime.view.renderer = paginator
  runtime.applyReaderViewportLayout('view-opened')
  assert.equal(paginator.style.getPropertyValue('display'), 'block')
})

test('applyReaderDirection rebuilds comic spreads when toggling LTR to RTL', async () => {
  const { runtime, renderer } = createComicRuntime({ pageCount: 6, width: 1480, height: 924, dir: 'ltr' })
  await renderer.goTo({ index: 1 })
  assert.equal(renderer.rtl, false)
  assert.deepEqual(visiblePageIndices(renderer), [1, 2])

  runtime.applyReaderDirection('rtl', true)
  await new Promise(resolve => setTimeout(resolve, 10))
  assert.equal(renderer.rtl, true)
  // In RTL, spread 1 has page 3 (index 2) on the left and page 2 (index 1) on the right.
  assert.deepEqual(visiblePageIndices(renderer), [2, 1])
  assert.equal(renderer.index, 1)
})

test('a comic without a direction opens right to left at its saved page', async () => {
  for (const [width, height, shown] of [[1480, 924, [4, 3]], [924, 1480, [3]]]) {
    // The reader's saved direction is known, the book was just opened left to right.
    const { runtime, renderer, relocations } = createComicRuntime({ pageCount: 6, width, height, dir: '' })
    runtime.readerDirectionModeValue = 'rtl'
    runtime.currentPagePosition = { pageIndex: 5, pageCount: 6 } // of the book before
    runtime.applyReaderDirection('rtl')
    await renderer.goTo({ index: 3 })
    assert.deepEqual(relocations.map(pos => pos?.pageIndex), [3])
    assert.deepEqual(visiblePageIndices(renderer), shown)
    assert.equal(await runtime.performPageTurn('next'), true)
    assert.equal(renderer.index, width > height ? 5 : 4)
  }
})

test('a spread that finishes loading after the direction changed reports nothing', async () => {
  const { runtime, renderer, relocations } = createComicRuntime({ pageCount: 6, width: 1480, height: 924 })
  const loading = renderer.goTo({ index: 3 })
  await Promise.resolve()
  runtime.applyReaderDirection('rtl')
  await loading
  await new Promise(resolve => setTimeout(resolve, 20))
  assert.ok(relocations.length > 0)
  assert.ok(relocations.every(pos => pos?.pageIndex === 3), JSON.stringify(relocations))
  assert.deepEqual(visiblePageIndices(renderer), [4, 3])
})

test('a direction change while the next spread loads keeps the page asked for', async () => {
  for (const [width, height] of [[1480, 924], [924, 1480]]) {
    for (const [dir, other] of [['ltr', 'rtl'], ['rtl', 'ltr']]) {
      for (let from = 0; from < 6; from++) {
        for (let to = 0; to < 6; to++) {
          const { runtime, renderer, relocations } = createComicRuntime({ pageCount: 6, width, height, dir })
          await renderer.goTo({ index: from })
          relocations.length = 0
          const loading = renderer.goTo({ index: to })
          await Promise.resolve()
          assert.equal(renderer.index, to, `${dir} ${width}: ${from} to ${to} while loading`)
          runtime.applyReaderDirection(other)
          await loading
          await new Promise(resolve => setTimeout(resolve, 1))
          assert.equal(renderer.index, to)
          assert.ok(visiblePageIndices(renderer).includes(to), `${dir} ${width}: ${from} to ${to}`)
          assert.ok(relocations.every(pos => pos?.pageIndex === to), JSON.stringify(relocations))
        }
      }
    }
  }
})

test('turning on while a spread loads in portrait goes to its other page', async () => {
  for (const dir of ['ltr', 'rtl']) {
    const { renderer, relocations } = createComicRuntime({ pageCount: 6, width: 924, height: 1480, dir })
    await renderer.goTo({ index: 0 })
    relocations.length = 0
    let loading = renderer.goTo({ index: 3 })
    await Promise.resolve()
    await renderer.next()
    await renderer.goTo({ index: 4 })
    assert.deepEqual(relocations, [], 'a page is reported once it shows')
    await loading
    assert.deepEqual(relocations.map(pos => pos?.pageIndex), [4])
    assert.equal(renderer.index, 4)
    assert.deepEqual(visiblePageIndices(renderer), [4])
    loading = renderer.goTo({ index: 2 })
    await Promise.resolve()
    await renderer.prev()
    await loading
    assert.deepEqual(visiblePageIndices(renderer), [1])
  }
})

test('a comic page called cover is a page like the others', async () => {
  const { runtime, renderer, book } = createComicRuntime({ pageCount: 3, width: 1480, height: 924 })
  book.sections[0].id = '00-cover.jpg'
  await renderer.goTo({ index: 0 })
  assert.equal(runtime.detailTargetsCover({ index: 0 }), false)
  assert.deepEqual(runtime.coverSectionEntries(), [])
  runtime.view.isFixedLayout = false
  assert.equal(runtime.detailTargetsCover({ index: 0 }), true)
})

test('fixed-layout PDF pages one by one and has no open-book spine in landscape', async () => {
  const { runtime, renderer } = createComicRuntime({
    pageCount: 4,
    width: 1480,
    height: 924,
    spread: 'none',
  })
  await renderer.goTo({ index: 0 })
  assert.deepEqual(visiblePageIndices(renderer), [0])
  assert.equal(await runtime.performPageTurn('next'), true)
  assert.deepEqual(visiblePageIndices(renderer), [1])
  assert.equal(renderer.index, 1)
  assert.equal(await runtime.performPageTurn('previous'), true)
  assert.deepEqual(visiblePageIndices(renderer), [0])

  const pdfSpreadMode = readerSurfaceSpreadMode({
    flowMode: 'paginated',
    width: 1480,
    height: 924,
    fixedLayoutSpread: 'none',
  })
  assert.equal(pdfSpreadMode, 'single')
  assert.equal(readerSurfaceSpreadGutterVisible({
    settings: { pageEdgesEnabled: true },
    spreadMode: pdfSpreadMode,
  }), false)

  const comicSpreadMode = readerSurfaceSpreadMode({
    flowMode: 'paginated',
    width: 1480,
    height: 924,
    fixedLayoutSpread: null,
  })
  assert.equal(comicSpreadMode, 'spread')
  assert.equal(readerSurfaceSpreadGutterVisible({
    settings: { pageEdgesEnabled: true },
    spreadMode: comicSpreadMode,
  }), true)
})

test('cover suppression never hides page 0 of a fixed-layout comic', () => {
  const { runtime } = createComicRuntime({ pageCount: 6, width: 1480, height: 924 })
  const img = { naturalWidth: 900, naturalHeight: 1300, getAttribute: () => null }
  const doc = {
    title: '',
    documentElement: { dataset: {}, style: makeStyle(), getAttribute: () => null },
    body: { textContent: '', style: makeStyle(), getAttribute: () => null, setAttribute() {} },
    images: [img],
  }
  assert.equal(runtime.suppressLoadedCoverDocument(doc, 0), false)
  assert.equal(runtime.suppressLoadedEmbeddedCoverPage(doc, 0), false)
})
