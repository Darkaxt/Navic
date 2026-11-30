import { test } from 'node:test'
import assert from 'node:assert/strict'

// navic-reader-helpers.js touches the page at import time; an inert stand-in is enough for the pure heuristics.
const inert = () => new Proxy(function () {}, {
  get: (_, key) => (key === Symbol.toPrimitive ? () => '' : inert()),
  apply: () => inert(),
  construct: () => inert(),
})
globalThis.document = inert()
globalThis.window = globalThis

const { readerContentDocumentLooksLikeCover } =
  await import('../../composeApp/src/androidMain/assets/reader/navic-reader-helpers.js')

const image = (attributes = {}) => ({
  naturalWidth: 0,
  naturalHeight: 0,
  getAttribute: name => attributes[name] ?? null,
})

// Bindery-made I Am Legend: spine[0] chapter0001.xhtml is one unlabeled <img> without size attributes.
const doc = ({ text = '', images = [image({ src: '../Images/image00001.png', alt: '' })], title = 'I Am Legend' } = {}) => ({
  title,
  documentElement: { getAttribute: () => null },
  body: { textContent: text, getAttribute: () => null },
  images,
})
const section = { id: 'OEBPS/Text/chapter0001.xhtml' }

test('undecodedUnlabeledImageIsNotRecognisedWithoutSize', () => {
  assert.equal(readerContentDocumentLooksLikeCover(doc(), section, 0), false)
})

test('measuredPortraitImageOnlyFirstSectionIsCover', () => {
  assert.equal(readerContentDocumentLooksLikeCover(doc(), section, 0, { width: 311, height: 475 }), true)
})

test('measuredLandscapeImageIsNotCover', () => {
  assert.equal(readerContentDocumentLooksLikeCover(doc(), section, 0, { width: 800, height: 500 }), false)
})

test('textOrLaterSectionsAreNotCover', () => {
  const size = { width: 311, height: 475 }
  assert.equal(readerContentDocumentLooksLikeCover(doc({ text: 'Chapter One. ON THOSE CLOUDY DAYS, Robert Neville was never sure' }), section, 0, size), false)
  assert.equal(readerContentDocumentLooksLikeCover(doc(), section, 1, size), false)
})

test('sizeAttributesStillWinOverMeasurement', () => {
  const sized = doc({ images: [image({ src: 'x.png', width: '1000', height: '600' })] })
  assert.equal(readerContentDocumentLooksLikeCover(sized, section, 0, { width: 311, height: 475 }), false)
})
