export const readerHrefComparable = value => {
  const text = String(value || '').trim().split('#')[0].replace(/\\/g, '/')
  if (!text) return ''
  try {
    return decodeURIComponent(text).replace(/^\.?\//, '').replace(/^\/+/, '').toLowerCase()
  } catch (_) {
    return text.replace(/^\.?\//, '').replace(/^\/+/, '').toLowerCase()
  }
}

export const readerHrefMatches = (left, right) => {
  const first = readerHrefComparable(left)
  const second = readerHrefComparable(right)
  if (!first || !second) return false
  return first === second || first.endsWith(`/${second}`) || second.endsWith(`/${first}`)
}

// The path of a chapter. Foliate's EPUB sections carry it in `id`; other formats number their ids.
export const readerSectionHref = section =>
  section?.href || (typeof section?.id === 'string' ? section.id : '')

const sectionIndexes = new WeakMap()

// The one section a path names: the exact path first, else the only one it is a shortened form of.
// Never the reverse: a longer path names a chapter this book lacks. -1: none, or it could be several.
// Null: this format gives its sections no path.
export const readerSectionIndexForHref = (sections, href) => {
  const target = readerHrefComparable(href)
  if (!target || !Array.isArray(sections)) return null
  let known = sectionIndexes.get(sections)
  if (!known) {
    known = { paths: sections.map(section => readerHrefComparable(readerSectionHref(section))), indexes: new Map() }
    sectionIndexes.set(sections, known)
  }
  if (!known.paths.some(Boolean)) return null
  if (!known.indexes.has(target)) {
    let index = known.paths.indexOf(target)
    if (index < 0) {
      const similar = known.paths.flatMap((path, at) => path.endsWith(`/${target}`) ? [at] : [])
      if (similar.length === 1) index = similar[0]
    }
    known.indexes.set(target, index)
  }
  return known.indexes.get(target)
}

// Whether an open chapter is the one a path names. Without section paths, its own href decides.
export const readerContentIsChapter = (sections, content, href) => {
  if (!href) return true
  const index = readerSectionIndexForHref(sections, href)
  const contentIndex = Number(content?.index)
  if (index != null && content?.index != null && Number.isFinite(contentIndex)) {
    return index === Math.floor(contentIndex)
  }
  return !content?.href || readerHrefMatches(content.href, href)
}

export const readerHrefMatchesSection = (href, section) =>
  Boolean(section) && [
    section.href,
    section.id,
    section.url,
    section.name,
  ].some(candidate => readerHrefMatches(href, candidate))

export const stableHash = value => {
  const text = String(value || '')
  let hash = 2166136261
  for (let index = 0; index < text.length; index += 1) {
    hash ^= text.charCodeAt(index)
    hash = Math.imul(hash, 16777619)
  }
  return hash >>> 0
}
