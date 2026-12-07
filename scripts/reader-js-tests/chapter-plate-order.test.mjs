import { test } from 'node:test'
import assert from 'node:assert/strict'

globalThis.document ??= { querySelectorAll: () => [], querySelector: () => null, createElement: () => ({ getContext: () => null }) }
const { applyReaderIllustrationPlate } = await import('../../composeApp/src/androidMain/assets/reader/navic-reader-render-profile.js')

// Just enough DOM for chapter plates: elements with attributes, styles and ordered children.
const element = localName => {
  const attributes = new Map()
  const properties = new Map()
  const node = {
    nodeType: 1,
    localName,
    childNodes: [],
    parentNode: null,
    dataset: {},
    style: {
      setProperty: (name, value) => properties.set(name, value),
      getPropertyValue: name => properties.get(name) ?? '',
    },
    setAttribute: (name, value) => attributes.set(name, String(value)),
    getAttribute: name => attributes.get(name) ?? null,
    hasAttribute: name => attributes.has(name),
    removeAttribute: name => attributes.delete(name),
    get firstChild() { return node.childNodes[0] ?? null },
    get firstElementChild() { return node.childNodes.find(child => child.nodeType === 1) ?? null },
    append: child => node.insertBefore(child, null),
    insertBefore: (child, before) => {
      child.parentNode = node
      const at = before ? node.childNodes.indexOf(before) : -1
      if (at < 0) node.childNodes.push(child)
      else node.childNodes.splice(at, 0, child)
      return child
    },
    remove: () => {
      const siblings = node.parentNode?.childNodes
      if (siblings) siblings.splice(siblings.indexOf(node), 1)
      node.parentNode = null
    },
    querySelector: selector => node.querySelectorAll(selector)[0] ?? null,
    querySelectorAll: selector => {
      const match = selector.match(/\[([\w-]+)\]/)
      const all = []
      const walk = parent => {
        for (const child of parent.childNodes) {
          if (child.nodeType !== 1) continue
          if (match && child.hasAttribute(match[1])) all.push(child)
          walk(child)
        }
      }
      walk(node)
      return all
    },
  }
  return node
}

const book = {
  sections: [{ id: 'OEBPS/ch01.xhtml' }],
  resources: {
    spine: [{ idref: 'ch01' }],
    getItemByID: id => (id === 'ch01' ? { href: 'OEBPS/ch01.xhtml' } : null),
  },
}

const plate = sceneId => ({
  sceneId,
  spineIndex: 0,
  ebookHref: 'OEBPS/ch01.xhtml',
  position: 'plate-before-chapter',
  ebookStart: 0,
  width: 1024,
  height: 1536,
  imageUrl: `https://appassets.androidplatform.net/reader-cache/reader-illustrations/${sceneId}.webp`,
})

// Bindery's floor plan of Neville's house goes before the chapter 1 plate in the same spine item:
// both open the chapter, in index order, before the chapter's own text.
test('twoChapterPlatesInOneSpineItemKeepTheIndexOrder', () => {
  const doc = { createElement: element, body: element('body') }
  const heading = doc.body.append(element('h1'))
  const settings = { illustrations: { digest: 'd1', placements: [plate('floor-plan'), plate('ch01')] } }

  applyReaderIllustrationPlate(doc, settings, 0, book)

  const order = doc.body.childNodes.map(node => node.getAttribute('data-navic-illustration') ?? node.localName)
  assert.deepEqual(order, ['floor-plan', 'ch01', 'h1'])
  assert.equal(doc.body.childNodes[2], heading)

  // A second pass (re-theme) keeps the mapped plates where they are.
  applyReaderIllustrationPlate(doc, settings, 0, book)
  assert.deepEqual(
    doc.body.childNodes.map(node => node.getAttribute('data-navic-illustration') ?? node.localName),
    ['floor-plan', 'ch01', 'h1'],
  )
})
