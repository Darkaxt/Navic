import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

globalThis.document = { body: {}, getElementById: () => null }
globalThis.window = { NavicReaderHost: { postMessage() {} } }

const { NavicReaderMediaOverlayMethods } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-media-overlay.js')
const wordSync =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-wordsync-provenance.js')
const location = readFileSync(
  new URL('../../composeApp/src/androidMain/assets/reader/navic-reader-location.js', import.meta.url), 'utf8'
).replaceAll('\r\n', '\n')
const reader = readFileSync(
  new URL('../../composeApp/src/androidMain/assets/reader/navic-reader.js', import.meta.url), 'utf8'
).replaceAll('\r\n', '\n')
const { readerContentIsChapter, readerSectionHref } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-identity.js')

const createFakeDoc = sentences => {
  const byId = new Map()
  const textNodes = []
  for (const sentence of sentences) {
    const childNodes = sentence.parts.map(text => ({ nodeType: 3, nodeValue: text }))
    const element = {
      id: sentence.id,
      contains(node) {
        return childNodes.includes(node)
      },
    }
    byId.set(sentence.id, element)
    textNodes.push(...childNodes)
  }
  return {
    body: {},
    defaultView: { NodeFilter: { SHOW_TEXT: 4 } },
    getElementById(id) {
      return byId.get(id) || null
    },
    createTreeWalker() {
      let index = -1
      return {
        nextNode() {
          index += 1
          return index < textNodes.length ? textNodes[index] : null
        },
      }
    },
    createRange() {
      const range = {
        startContainer: null,
        startOffset: 0,
        endContainer: null,
        endOffset: 0,
        get collapsed() {
          return this.startContainer === this.endContainer && this.startOffset === this.endOffset
        },
        setStart(node, offset) {
          this.startContainer = node
          this.startOffset = offset
        },
        setEnd(node, offset) {
          this.endContainer = node
          this.endOffset = offset
        },
      }
      return range
    },
    textNodes,
  }
}

const createRuntime = ({ visibleStart, visibleEnd, doc, href = 'EPUB/c1.xhtml' }) => {
  // As Foliate's EPUB book and paginator give them: the path is the section's id, contents carry none.
  const content = { index: 0, doc }
  const runtime = {
    ...NavicReaderMediaOverlayMethods,
    view: { book: { sections: [{ id: href }] } },
    contentEntries: () => [content],
    currentVisibleTextRangeForHref: targetHref =>
      targetHref.endsWith('c1.xhtml') ? { textHref: href, visibleStart, visibleEnd } : null,
  }
  return { runtime, content }
}

test('smilFragmentVisibilityResolvesElementInMountedChapter', () => {
  const doc = createFakeDoc([
    { id: 's1', parts: ['First sentence.'] },
    { id: 's2', parts: ['Second ', 'sentence.'] },
    { id: 's3', parts: ['Third sentence on page two.'] },
  ])
  // Page 1 shows s1 (0..15) and s2 (15..31); s3 (31..58) is on page 2.
  const { runtime } = createRuntime({ visibleStart: 0, visibleEnd: 31, doc })

  assert.equal(
    runtime.mediaOverlayFragmentAlreadyVisible({ textHref: 'EPUB/c1.xhtml', fragmentId: 's1' }),
    true
  )
  assert.equal(
    runtime.mediaOverlayFragmentAlreadyVisible({ textHref: 'EPUB/c1.xhtml', fragmentId: 's2' }),
    true
  )
  assert.equal(
    runtime.mediaOverlayFragmentAlreadyVisible({ textHref: 'EPUB/c1.xhtml', fragmentId: 's3' }),
    false
  )
  assert.equal(
    runtime.mediaOverlayFragmentElementStatus({ textHref: 'EPUB/c1.xhtml', fragmentId: 's3' }).status,
    'found'
  )
})

test('smilFragmentResolvesMultiNodeElementToDomRange', () => {
  const doc = createFakeDoc([
    { id: 's1', parts: ['First sentence.'] },
    { id: 's2', parts: ['Second ', 'sentence.'] },
  ])
  const { runtime, content } = createRuntime({ visibleStart: 0, visibleEnd: 31, doc })

  const resolved = runtime.resolveMediaOverlayTextRange(content, {
    textHref: 'EPUB/c1.xhtml',
    fragmentId: 's2',
  })
  assert.ok(resolved, 'expected SMIL fragment to resolve to a range')
  assert.equal(resolved.textStart, 15)
  assert.equal(resolved.textEnd, 31)
  assert.equal(resolved.range.startContainer, doc.textNodes[1])
  assert.equal(resolved.range.startOffset, 0)
  assert.equal(resolved.range.endContainer, doc.textNodes[2])
  assert.equal(resolved.range.endOffset, 'sentence.'.length)
  assert.equal(resolved.resolvedRange.locator, 'fragment-id')
})

test('smilFragmentNamingMissingElementInMountedChapterIsRefusedWithoutError', () => {
  const doc = createFakeDoc([
    { id: 's1', parts: ['First sentence.'] },
  ])
  const { runtime, content } = createRuntime({ visibleStart: 0, visibleEnd: 15, doc })

  const missing = { textHref: 'EPUB/c1.xhtml', fragmentId: 'does-not-exist' }
  assert.equal(runtime.mediaOverlayFragmentElementStatus(missing).status, 'missing-element')
  assert.equal(runtime.mediaOverlayFragmentAlreadyVisible(missing), false)
  assert.equal(runtime.resolveMediaOverlayTextRange(content, missing), null)

  const otherChapter = { textHref: 'EPUB/c2.xhtml', fragmentId: 's1' }
  assert.equal(runtime.mediaOverlayFragmentElementStatus(otherChapter).status, 'chapter-not-mounted')
  assert.equal(runtime.mediaOverlayFragmentAlreadyVisible(otherChapter), false)
})

test('wordSyncFragmentsKeepTheirExactPath', () => {
  const doc = createFakeDoc([{ id: 's1', parts: ['First sentence.'] }])
  let rawRangeVisibleCalls = 0
  const { runtime } = createRuntime({ visibleStart: 0, visibleEnd: 15, doc })
  runtime.rawTextProvenance = {
    rangeIsVisible() {
      rawRangeVisibleCalls += 1
      return true
    },
  }
  runtime.committedVisibleTextRange = { visibleStart: 0, visibleEnd: 15 }

  const rawFragment = {
    coordinateMode: 'wordsync-v1-extracted-utf8',
    textHref: 'EPUB/c1.xhtml',
    rawProvenanceId: 'prov-1',
    rawSpineIndex: 0,
    rawByteStart: 0,
    rawByteEnd: 5,
  }
  assert.equal(runtime.mediaOverlayFragmentAlreadyVisible(rawFragment), true)
  assert.equal(rawRangeVisibleCalls, 1)
})

test('aSentenceThatNamesNoTextIsRefusedInsteadOfLookedForOnAnotherPage', () => {
  const doc = createFakeDoc([{ id: 's1', parts: ['First sentence.'] }])
  const { runtime } = createRuntime({ visibleStart: 0, visibleEnd: 15, doc })
  const status = fragment => runtime.mediaOverlayFragmentElementStatus(fragment)?.status ?? null

  assert.equal(status({ textHref: 'EPUB/c1.xhtml' }), 'missing-element')
  assert.equal(status({ textHref: 'EPUB/c2.xhtml', fragmentId: ' ' }), 'missing-element')
  // An element of a chapter that isn't open may well exist; ranges and quotes have their own checks.
  assert.equal(status({ textHref: 'EPUB/c2.xhtml', fragmentId: 's9' }), 'chapter-not-mounted')
  assert.equal(status({ textHref: 'EPUB/c1.xhtml', textStart: 0, textEnd: 5 }), null)
  assert.equal(status({ textHref: 'EPUB/c1.xhtml', ebookText: 'First' }), null)
})

const createFollowRuntime = ({ closed, visibleStart = 0, visibleEnd = 15 }) => {
  const doc = createFakeDoc([{ id: 's1', parts: ['First sentence.'] }, { id: 's2', parts: ['Second one.'] }])
  const { runtime, content } = createRuntime({ visibleStart, visibleEnd, doc })
  let loads = 0
  runtime.view.book.sections.push({
    id: 'EPUB/c2.xhtml',
    async createDocument() {
      loads += 1
      if (closed instanceof Error) throw closed
      return { querySelectorAll: () => closed }
    },
  })
  const refusals = []
  Object.assign(runtime, {
    mediaOverlayPlayedFragments: new Map(),
    mediaOverlayPlayedKeyPrefix: 'played-',
    readerSettings: { whispersyncHighlightLoading: 'persistent-played-text' },
    rejectOverlayFragment: (fragment, reason) => refusals.push(`${fragment.fragmentId}:${reason}`),
  })
  return { runtime, content, refusals, loads: () => loads }
}

test('aMissingSentenceOfAChapterThatIsNotOpenNeverTurnsThePage', async () => {
  const closed = [{ id: 'a1', textContent: 'Text.' }, { id: 'empty', textContent: ' ' }]
  const { runtime, refusals, loads } = createFollowRuntime({ closed })
  const refuse = (fragmentId, textHref = 'EPUB/c2.xhtml') =>
    runtime.refuseMediaOverlayOutsideVisiblePage({ textHref, fragmentId })
  await refuse('a1')
  await refuse('gone')
  await refuse('empty')
  assert.equal(loads(), 1, 'one look at the chapter serves all its sentences')
  await refuse('a1', 'EPUB/no-such-chapter.xhtml')
  await refuse('s2', 'EPUB/c1.xhtml')
  assert.deepEqual(refusals, [
    'a1:outside-visible-page',
    'gone:missing-fragment-element',
    'empty:missing-fragment-element',
    'a1:missing-fragment-element',
    's2:outside-visible-page',
  ])

  const broken = createFollowRuntime({ closed: new Error('unreadable') })
  await broken.runtime.refuseMediaOverlayOutsideVisiblePage({ textHref: 'EPUB/c2.xhtml', fragmentId: 'a1' })
  assert.deepEqual(broken.refusals, ['a1:missing-fragment-element'])
})

test('aNewerSentenceOrAnOpenedChapterSupersedesTheLookInAClosedOne', async () => {
  const { runtime, content, refusals } = createFollowRuntime({ closed: [] })
  const fragment = { textHref: 'EPUB/c2.xhtml', fragmentId: 'a1' }
  let pending = runtime.refuseMediaOverlayOutsideVisiblePage(fragment)
  runtime.mediaOverlayApplyEpoch = 7
  await pending
  assert.deepEqual(refusals, [], 'a late answer must not clear the newer mark')

  const applied = []
  runtime.applyOverlayFragment = async next => { applied.push(next.fragmentId) }
  pending = runtime.refuseMediaOverlayOutsideVisiblePage(fragment)
  content.index = 1
  await pending
  assert.deepEqual([applied, refusals], [['a1'], []])
})

test('playedSentencesOfABookWithItsOwnNarrationStayMarked', async () => {
  const { runtime, content } = createFollowRuntime({ closed: [] })
  const s1 = { textHref: 'EPUB/c1.xhtml', fragmentId: 's1', clipBeginSeconds: 0, clipEndSeconds: 3 }
  const s2 = { textHref: 'EPUB/c1.xhtml', fragmentId: 's2', clipBeginSeconds: 3, clipEndSeconds: 6 }
  const played = () => Array.from(runtime.mediaOverlayPlayedFragments.values(), fragment => fragment.fragmentId)

  runtime.rememberPlayedMediaOverlayFragment(s1, s2)
  assert.deepEqual(played(), ['s1'])
  const [kept] = runtime.mediaOverlayPlayedFragments.values()
  assert.equal(runtime.resolveMediaOverlayTextRange(content, kept).textEnd, 15)
  assert.notEqual(runtime.mediaOverlayPlayedKeyForFragment(s1), runtime.mediaOverlayPlayedKeyForFragment(s2))
  runtime.prunePlayedMediaOverlayFragments(s1)
  assert.deepEqual(played(), [], 'going back takes the later marks away')

  // The last sentence of a page is kept too, although the next one is on another page.
  runtime.mediaOverlayActiveFragment = s1
  await runtime.refuseMediaOverlayOutsideVisiblePage(s2)
  assert.deepEqual(played(), ['s1'])

  runtime.mediaOverlayPlayedFragments.clear()
  runtime.readerSettings = { whispersyncHighlightLoading: 'current-cue' }
  runtime.rememberPlayedMediaOverlayFragment(s1, s2)
  assert.deepEqual(played(), [])
})

test('anIdThatTwoChaptersShareBelongsToTheChapterTheNarrationNames', async () => {
  const closed = [{ id: 's1', textContent: 'The other first sentence.' }]
  const { runtime, content, refusals } = createFollowRuntime({ closed })
  const other = { textHref: 'EPUB/c2.xhtml', fragmentId: 's1' }
  assert.equal(runtime.mediaOverlayFragmentElementStatus(other).status, 'chapter-not-mounted')
  assert.equal(runtime.resolveMediaOverlayTextRange(content, other), null)
  assert.equal(runtime.resolveMediaOverlayTextRange(content, { ...other, textStart: 0, textEnd: 5 }), null)
  await runtime.refuseMediaOverlayOutsideVisiblePage(other)
  assert.deepEqual(refusals, ['s1:outside-visible-page'])
})

test('theVisibleTextOfTheOpenChapterIsNeverThatOfAnotherOne', () => {
  const body = location.slice(
    location.indexOf('function currentVisibleTextRangeForHref'), location.indexOf('\nfunction beginControlledRelocation')
  )
  const visibleTextRange = new Function(
    'readerContentIsChapter', 'readerSectionHref', 'readerRangeDocument',
    'readerVisibleTextRangeForDocument', 'readerVisibleTextRangeForDomRange', `${body}; return currentVisibleTextRangeForHref`
  )(readerContentIsChapter, readerSectionHref, () => null, () => ({ visibleStart: 0, visibleEnd: 9 }), () => null)
  const runtimeWith = section => ({
    view: { book: { sections: [section] }, renderer: { getContents: () => [{ index: 0, doc: {} }] } },
  })
  const epub = runtimeWith({ id: 'EPUB/c1.xhtml' })
  assert.equal(visibleTextRange.call(epub, 'EPUB/c1.xhtml#s1').textHref, 'EPUB/c1.xhtml')
  assert.equal(visibleTextRange.call(epub, 'EPUB/c2.xhtml'), undefined)
  const twins = { view: {
    book: { sections: [{ id: 'notes/body.xhtml' }, { id: 'body.xhtml' }] },
    renderer: { getContents: () => [{ index: 0, doc: {} }] },
  } }
  assert.equal(visibleTextRange.call(twins, 'body.xhtml'), undefined, 'a longer path ending alike is another chapter')
  assert.equal(visibleTextRange.call(twins, 'notes/body.xhtml').textHref, 'notes/body.xhtml')
  // Formats that number their sections keep answering for the place asked about.
  assert.equal(visibleTextRange.call(runtimeWith({ id: 0 }), 'part').textHref, 'part')
})

// The drawing methods of the reader itself, on an overlayer that lists what is drawn.
const createDrawingRuntime = () => {
  const method = (name, prefix = '') => {
    const start = reader.search(new RegExp(`\\n  ${prefix}${name}\\([^\\n]*\\) \\{\\n`))
    assert.ok(start >= 0, name)
    return reader.slice(start, reader.indexOf('\n  }\n', start) + 5)
  }
  const names = [
    'paintActiveMediaOverlayFragment', 'rejectOverlayFragment', 'highlightMediaOverlayTextRange',
    'clampedMediaOverlayProgressEnd', 'clearOverlay',
  ]
  const constants = {
    ...wordSync,
    ReaderMediaOverlayActiveRangeKey: 'active',
    ReaderMediaOverlayRangeAttribute: 'data-range',
    overlayClass: 'overlay',
    readerTrace() {},
    readerMediaOverlayUnwrapRangeMarker: () => false,
    post() {},
  }
  const methods = new Function(
    ...Object.keys(constants),
    `return { ${[...names.map(name => method(name)), method('applyOverlayFragment', 'async ')].join(',')} }`
  )(...Object.values(constants))
  const { runtime, content } = createFollowRuntime({ closed: [], visibleEnd: 26 })
  const drawn = new Map()
  content.doc.querySelectorAll = () => []
  content.overlayer = { add: (key, range) => drawn.set(key, range), remove: key => drawn.delete(key) }
  const inactive = []
  delete runtime.rejectOverlayFragment
  Object.assign(runtime, methods, {
    readerMediaOverlayHighlightColor: () => 'yellow',
    readerMediaOverlayHighlightDraw: () => () => {},
    contentDocuments: () => [content.doc],
    mediaOverlayActiveFragment: null,
    mediaOverlayActiveRanges: [],
    stopMediaOverlayProgressAnimation() {},
    startMediaOverlayProgressAnimation() {},
    postMediaOverlayRangeDiagnostic() {},
    postCueOverlayFragmentActive() {},
    postOverlayFragmentInactive: (fragment, reason) => inactive.push(`${fragment.fragmentId}:${reason}`),
  })
  const marks = () => Array.from(drawn, ([key, range]) =>
    `${key === 'active' ? 'now' : 'played'}:${range.startContainer.nodeValue}`).sort()
  return { runtime, marks, inactive }
}

test('theMarksOnThePageAreThoseOfTheSentencesReadSoFar', async () => {
  const { runtime, marks, inactive } = createDrawingRuntime()
  const s1 = { textHref: 'EPUB/c1.xhtml', fragmentId: 's1', clipBeginSeconds: 0, clipEndSeconds: 3 }
  const s2 = { textHref: 'EPUB/c1.xhtml', fragmentId: 's2', clipBeginSeconds: 3, clipEndSeconds: 6 }
  const next = { textHref: 'EPUB/c2.xhtml', fragmentId: 'a1', clipBeginSeconds: 0, clipEndSeconds: 3 }
  const missing = { textHref: 'EPUB/c1.xhtml', fragmentId: 'gone', clipBeginSeconds: 6, clipEndSeconds: 9 }

  await runtime.applyOverlayFragment(s1)
  await runtime.applyOverlayFragment(s2)
  assert.deepEqual(marks(), ['now:Second one.', 'played:First sentence.'])
  await runtime.applyOverlayFragment(missing)
  assert.deepEqual(marks(), ['played:First sentence.', 'played:Second one.'], 'a sentence without text ends no mark')
  await runtime.applyOverlayFragment(s1)
  assert.deepEqual(marks(), ['now:First sentence.'], 'going back removes the later drawings')

  // The next sentence of this chapter is on the next page: the one just read stays marked.
  await runtime.applyOverlayFragment(s2)
  runtime.currentVisibleTextRangeForHref = () => ({ visibleStart: 0, visibleEnd: 15 })
  await runtime.applyOverlayFragment(s1)
  await runtime.applyOverlayFragment(s2)
  assert.deepEqual(marks(), ['played:First sentence.'])
  assert.deepEqual(inactive, ['gone:missing-fragment-element', 's2:outside-visible-page'])

  runtime.readerSettings = { whispersyncHighlightLoading: 'current-cue' }
  await runtime.applyOverlayFragment(s1)
  await runtime.applyOverlayFragment(s2)
  assert.deepEqual(marks(), [])
  await runtime.applyOverlayFragment(next)
  assert.deepEqual(marks(), [])
})

test('aPathThatEndsLikeAnotherOneIsAnotherChapter', async () => {
  const { runtime } = createRuntime({ visibleStart: 0, visibleEnd: 15, doc: createFakeDoc([{ id: 's1', parts: ['Note one.'] }]) })
  const closed = id => ({ id, createDocument: async () => ({ querySelectorAll: () => [{ id: 'only', textContent: 'x' }] }) })
  runtime.view.book.sections = [closed('notes/body.xhtml'), closed('body.xhtml'), closed('OPS/last.xhtml')]
  // The notes are open, the narration names the body: neither a shared nor its own id is found there.
  for (const fragmentId of ['s1', 'only']) {
    assert.equal(runtime.mediaOverlayFragmentElementStatus({ textHref: 'body.xhtml', fragmentId }).status, 'chapter-not-mounted')
  }
  assert.equal(runtime.mediaOverlayFragmentElementStatus({ textHref: 'notes/body.xhtml', fragmentId: 's1' }).status, 'found')
  await runtime.mediaOverlayClosedChapterIds('body.xhtml')
  assert.equal(runtime.mediaOverlayClosedChapter.section.id, 'body.xhtml')
  await runtime.mediaOverlayClosedChapterIds('last.xhtml')
  assert.equal(runtime.mediaOverlayClosedChapter.section.id, 'OPS/last.xhtml', 'a shortened path still names its only chapter')
})

test('aLongerPathThanAnyOfTheBookNamesNoChapter', async () => {
  const { runtime } = createRuntime({ visibleStart: 0, visibleEnd: 15, doc: createFakeDoc([{ id: 's1', parts: ['Body.'] }]), href: 'body.xhtml' })
  const missing = { textHref: 'notes/body.xhtml', fragmentId: 's1' }
  assert.equal(runtime.mediaOverlayFragmentElementStatus(missing).status, 'chapter-not-mounted')
  assert.equal(await runtime.mediaOverlayClosedChapterIds(missing.textHref), null)
})

test('marksFollowTheBookAcrossChaptersAndAudioFiles', async () => {
  const { runtime, marks } = createDrawingRuntime()
  runtime.view.book.sections = [{ id: 'EPUB/c1.xhtml' }, { id: 'EPUB/c2.xhtml', createDocument: async () => ({
    querySelectorAll: () => [{ id: 'a1', textContent: 'x' }],
  }) }]
  const s1 = { textHref: 'EPUB/c1.xhtml', resourceHref: 'one.mp3', fragmentId: 's1', clipBeginSeconds: 50, clipEndSeconds: 53 }
  const s2 = { textHref: 'EPUB/c1.xhtml', resourceHref: 'two.mp3', fragmentId: 's2', clipBeginSeconds: 0, clipEndSeconds: 3 }
  const next = { textHref: 'EPUB/c2.xhtml', resourceHref: 'three.mp3', fragmentId: 'a1', clipBeginSeconds: 0, clipEndSeconds: 3 }
  const both = ['now:Second one.', 'played:First sentence.']

  await runtime.applyOverlayFragment(s1)
  await runtime.applyOverlayFragment(s2)
  assert.deepEqual(marks(), both, 'the second audio file starts at 0 again')
  await runtime.applyOverlayFragment(s2)
  assert.deepEqual(marks(), both, 'the same sentence again is not one read before')
  await runtime.applyOverlayFragment(next)
  assert.deepEqual(marks(), ['played:First sentence.', 'played:Second one.'], 'paused at the end of the chapter')
  await runtime.applyOverlayFragment(s1)
  assert.deepEqual(marks(), ['now:First sentence.'], 'going back unmarks what comes after')
})

test('turningTheScreenReturnsToTheNarratedSentenceOnlyWhileItIsOnThePage', () => {
  const document = { defaultView: { Range: { START_TO_END: 1, END_TO_START: 3 } } }
  const range = (start, end) => ({
    start, end, collapsed: start === end, startContainer: { ownerDocument: document, isConnected: true },
    compareBoundaryPoints(how, other) { return how === 3 ? this.start - other.end : this.end - other.start },
  })
  const sentence = range(0, 15)
  const anchorWithPage = (page, now) => {
    const anchors = []
    const anchored = wordSync.anchorReaderRelayoutToLiveOverlay({
      mediaOverlayActiveFragment: { textHref: 'EPUB/c1.xhtml', fragmentId: 's1' },
      mediaOverlayActiveRanges: [sentence],
      committedVisibleTextRange: page,
      view: { renderer: {
        anchorRelayoutToRange: chosen => anchors.push(chosen) === 1,
        currentVisibleRange: () => now ?? null,
      } },
    })
    return [anchored, anchors]
  }
  assert.deepEqual(anchorWithPage({ domRange: range(0, 60) }), [true, [sentence]])
  assert.deepEqual(anchorWithPage({ domRange: range(10, 60) }), [true, [sentence]], 'its end is still on the page')
  assert.deepEqual(anchorWithPage({ domRange: range(15, 60) }), [false, []], 'the reader scrolled past it')
  assert.deepEqual(anchorWithPage(null), [false, []])
  // The page reported last is up to half a second old: what the renderer shows now decides.
  assert.deepEqual(anchorWithPage({ domRange: range(0, 60) }, range(60, 120)), [false, []])
  assert.deepEqual(anchorWithPage({ domRange: range(60, 120) }, range(0, 60)), [true, [sentence]])
})

test('turningTheScreenRightAfterAMoveKeepsTheNewPlaceNotTheOneReportedLast', async () => {
  const { anchorReaderRelayoutToReadingStart } =
    await import('../../composeApp/src/androidMain/assets/reader/navic-reader-viewport.js')
  const document = {}
  const place = name => {
    const range = { name, startContainer: { ownerDocument: document, isConnected: true }, startOffset: 0 }
    range.comparePoint = node => node === range.startContainer ? 0 : 1
    range.cloneRange = () => range
    return range
  }
  const [before, now] = [place('before'), place('now')]
  const turn = (runtime, shown) => {
    const anchors = []
    Object.assign(runtime, {
      committedVisibleTextRange: { domRange: before },
      view: { renderer: {
        currentVisibleRange: () => shown,
        anchorRelayoutToRange: chosen => anchors.push(chosen.name) > 0,
      } },
    })
    anchorReaderRelayoutToReadingStart(runtime)
    return anchors
  }
  assert.deepEqual(turn({}, now), ['now'])
  assert.deepEqual(turn({ relayoutReadingStart: before }, now), ['now'])
  assert.deepEqual(turn({ relayoutReadingStart: now }, now), ['now'], 'a second turn keeps the first one\'s place')
  assert.deepEqual(turn({}, null), ['before'], 'a renderer that cannot tell leaves the reported page')
})
