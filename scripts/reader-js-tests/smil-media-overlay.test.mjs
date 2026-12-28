import { test } from 'node:test'
import assert from 'node:assert/strict'

globalThis.document = { body: {}, getElementById: () => null }
globalThis.window = { NavicReaderHost: { postMessage() {} } }

const { NavicReaderMediaOverlayMethods } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-media-overlay.js')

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
  const content = { index: 0, href, doc }
  const runtime = {
    ...NavicReaderMediaOverlayMethods,
    view: { book: { sections: [{ href }] } },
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
