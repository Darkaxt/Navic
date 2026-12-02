import { Overlayer } from './vendor/foliate-js/overlayer.js'
import { PaperDefaultParams, normalizePaperStock, paperHighlightStyle } from './navic-reader-paper-effects.js'

export const ReaderMediaOverlayRangeAttribute = 'data-navic-media-overlay-range'
export const ReaderMediaOverlayActiveRangeKey = 'navic-media-overlay-active'

const ReaderSvgNamespace = 'http://www.w3.org/2000/svg'

export const readerCssColorFromArgb = (argb, fallback) => {
  const value = Number(argb)
  if (!Number.isFinite(value)) return fallback
  const unsigned = value >>> 0
  const alpha = ((unsigned >>> 24) & 255) / 255
  const red = (unsigned >>> 16) & 255
  const green = (unsigned >>> 8) & 255
  const blue = unsigned & 255
  return `rgba(${red}, ${green}, ${blue}, ${Math.round(alpha * 1000) / 1000})`
}

export const readerMediaOverlayUnwrapRangeMarker = marker => {
  const parent = marker?.parentNode
  if (!parent) return false
  while (marker.firstChild) {
    parent.insertBefore(marker.firstChild, marker)
  }
  parent.removeChild(marker)
  parent.normalize?.()
  return true
}

// WordSync highlight groups currently drawn. The live page-turn check masks their screen boxes:
// the cached page raster never carries the playing highlight, so those pixels cannot match.
const readerMediaOverlayPaintedGroups = new Set()

const trackReaderMediaOverlayGroup = group => {
  readerMediaOverlayPaintedGroups.add(group)
  return group
}

// How far a paper highlight's filter (backlight blur, glow shadow) paints past its shapes' boxes.
const ReaderMediaOverlaySpreadAttribute = 'data-navic-highlight-spread'

// Untransformed boxes (the flow head's scaleX keeps growing after this is read) in viewport CSS px.
export const readerMediaOverlayPaintedViewportRects = () => {
  const rects = []
  for (const group of readerMediaOverlayPaintedGroups) {
    if (!group?.isConnected) {
      readerMediaOverlayPaintedGroups.delete(group)
      continue
    }
    const matrix = group.getScreenCTM?.()
    if (!matrix) continue
    const spread = Math.max(0, Number(group.getAttribute?.(ReaderMediaOverlaySpreadAttribute)) || 0)
    for (const shape of Array.from(group.children || [])) {
      let box = null
      try {
        box = shape.getBBox?.()
      } catch (_) {
        box = null
      }
      if (!box || !(box.width > 0) || !(box.height > 0)) continue
      const x = box.x - spread
      const y = box.y - spread
      const left = matrix.a * x + matrix.c * y + matrix.e
      const top = matrix.b * x + matrix.d * y + matrix.f
      const width = (box.width + spread * 2) * Math.abs(matrix.a)
      const height = (box.height + spread * 2) * Math.abs(matrix.d)
      if ([left, top, width, height].every(Number.isFinite)) rects.push({ left, top, width, height })
    }
  }
  return rects
}

export const readerDrawMediaOverlaySelection = (rects, options = {}) => {
  const { color = 'red', padding = 0 } = options
  const group = document.createElementNS(ReaderSvgNamespace, 'g')
  group.setAttribute('fill', color)
  group.style.mixBlendMode = 'var(--overlayer-highlight-blend-mode, normal)'
  for (const { left, top, height, width } of rects) {
    const element = document.createElementNS(ReaderSvgNamespace, 'rect')
    element.setAttribute('x', left - padding)
    element.setAttribute('y', top - padding)
    element.setAttribute('height', height + padding * 2)
    element.setAttribute('width', width + padding * 2)
    group.append(element)
  }
  return trackReaderMediaOverlayGroup(group)
}

export const readerDrawMediaOverlayMarker = (rects, options = {}) => {
  const { color = 'red', padding = 0 } = options
  const group = document.createElementNS(ReaderSvgNamespace, 'g')
  group.setAttribute('fill', color)
  group.style.mixBlendMode = 'var(--overlayer-highlight-blend-mode, normal)'
  for (const { left, top, height, width } of rects) {
    const markerTop = top - padding
    const markerLeft = left - padding
    const markerWidth = width + padding * 2
    const markerHeight = height + padding * 2
    const slant = Math.min(Math.max(markerHeight * 0.36, 2), 12)
    const element = document.createElementNS(ReaderSvgNamespace, 'polygon')
    element.setAttribute(
      'points',
      [
        `${markerLeft + slant},${markerTop}`,
        `${markerLeft + markerWidth},${markerTop}`,
        `${markerLeft + markerWidth - slant},${markerTop + markerHeight}`,
        `${markerLeft},${markerTop + markerHeight}`,
      ].join(' ')
    )
    group.append(element)
  }
  return trackReaderMediaOverlayGroup(group)
}

// "Match paper": the playing word takes the current stock's tint, blend and shape (the tuning lab's
// drawHighlight). Kotlin's readerEffectiveWhispersyncHighlight mirrors this for the native rasters.
// Shapes stay <rect>s: the WordSync flow head grows each shape by its width attribute.
export const readerDrawMediaOverlayPaperHighlight = (rects, options = {}) => {
  const { color = 'red', padding = 0, shape = 'wash', blend = 'normal' } = options
  const group = document.createElementNS(ReaderSvgNamespace, 'g')
  group.setAttribute('fill', color)
  // Multiply needs the overlayer SVG not to be an isolated group to darken the page beneath it.
  group.style.mixBlendMode = blend || 'normal'
  let spread = 0
  if (shape === 'backlight') {
    // A soft, edgeless light behind the word: a pill blurred about a quarter of the line height.
    const lineHeight = (Number(rects[0]?.height) || 16) + padding * 2
    const blur = Math.round(Math.min(8, Math.max(3, lineHeight / 4)) * 10) / 10
    group.style.filter = `blur(${blur}px)`
    spread = blur * 3
  } else if (shape === 'glow') {
    group.style.filter = `drop-shadow(0 0 4px ${color})`
    spread = 12
  }
  if (spread > 0) group.setAttribute(ReaderMediaOverlaySpreadAttribute, String(spread))
  for (const rect of rects) {
    const left = rect.left - padding
    const top = rect.top - padding
    const width = rect.width + padding * 2
    const height = rect.height + padding * 2
    const box = shape === 'underline'
      ? { x: left - 1, y: top + height - 1, width: width + 2, height: 2.2, radius: 1.1 }
      : shape === 'bar'
        ? { x: left - 2, y: top - 1, width: width + 4, height: height + 2 }
        : shape === 'glow'
          ? { x: left - 2, y: top, width: width + 4, height }
          : shape === 'backlight'
            ? { x: left - 5, y: top, width: width + 10, height, radius: height / 2 }
            : { x: left - 3, y: top - 1, width: width + 6, height: height + 2, radius: 5 }
    const element = document.createElementNS(ReaderSvgNamespace, 'rect')
    element.setAttribute('x', box.x)
    element.setAttribute('y', box.y)
    element.setAttribute('width', box.width)
    element.setAttribute('height', box.height)
    if (box.radius) element.setAttribute('rx', box.radius)
    group.append(element)
  }
  return trackReaderMediaOverlayGroup(group)
}

// The stock's highlight while "Match paper" is on; null keeps the reader's chosen colour and style.
export const readerWhispersyncPaperHighlight = settings =>
  settings?.whispersyncHighlightMatchPaper === true
    ? paperHighlightStyle(PaperDefaultParams.stocks[normalizePaperStock(settings?.paperStock)])
    : null

export const readerMediaOverlayHighlightColorForSettings = settings =>
  readerWhispersyncPaperHighlight(settings)?.color ??
    readerCssColorFromArgb(settings?.whispersyncHighlightColorArgb, 'rgba(246, 195, 67, 0.4)')

export const readerMediaOverlayHighlightDrawForSettings = settings => {
  const paper = readerWhispersyncPaperHighlight(settings)
  if (paper) {
    return (rects, options = {}) =>
      readerDrawMediaOverlayPaperHighlight(rects, { ...options, shape: paper.shape, blend: paper.blend })
  }
  return settings?.whispersyncHighlightStyle === 'marker'
    ? readerDrawMediaOverlayMarker
    : readerDrawMediaOverlaySelection
}

export const readerDrawWhispersyncCueOrdinal = (rects, options = {}) => {
  const group = document.createElementNS(ReaderSvgNamespace, 'g')
  const first = rects[0]
  if (!first) return group
  const sourceOrdinal = Number(options.sourceOrdinal)
  const radius = 7
  const centerX = first.left + radius
  const centerY = first.top - 3
  const circle = (state, ringRadius, attributes = {}) => {
    const element = document.createElementNS(ReaderSvgNamespace, 'circle')
    element.setAttribute('cx', centerX)
    element.setAttribute('cy', centerY)
    element.setAttribute('r', ringRadius)
    if (state) element.setAttribute('data-navic-cue-visual-state', state)
    for (const [name, value] of Object.entries(attributes)) element.setAttribute(name, value)
    group.append(element)
    return element
  }
  group.setAttribute('data-navic-cue-source-ordinal', String(sourceOrdinal))
  group.setAttribute('data-navic-cue-baseline-offset', String(centerY - first.bottom))
  group.setAttribute('role', 'button')
  group.style.pointerEvents = 'all'
  group.style.cursor = 'pointer'

  circle('mapped', radius, {
    fill: options.audioActive ? 'rgba(27, 138, 88, 0.96)' : 'rgba(34, 34, 34, 0.88)',
    stroke: 'rgba(255, 255, 255, 0.96)',
    'stroke-width': '1',
  })
  if (options.audioActive) {
    circle('audio-active', radius - 2, {
      fill: 'rgba(47, 191, 113, 0.9)',
      stroke: 'none',
    })
  }
  if (options.renderedHighlight) {
    circle('rendered-highlight', radius - 1, {
      fill: 'none',
      stroke: '#e879f9',
      'stroke-width': '1.8',
    })
  }
  if (options.prepared) {
    circle('prepared', radius + 2, {
      fill: 'none',
      stroke: '#38bdf8',
      'stroke-width': '1.5',
    })
  }
  if (options.requested) {
    circle('requested', radius + 4, {
      fill: 'none',
      stroke: '#fbbf24',
      'stroke-width': '1.7',
      'stroke-dasharray': '3 2',
    })
  }

  const circumference = 2 * Math.PI * (radius + 6)
  const determinateRing = circle(null, radius + 6, {
    fill: 'none',
    stroke: '#f8fafc',
    'stroke-width': '2',
    'stroke-linecap': 'round',
    'stroke-dasharray': String(circumference),
    'stroke-dashoffset': String(circumference),
    'data-navic-cue-hold-ring': 'determinate',
    'data-navic-cue-hold-progress-state': 'idle',
    opacity: '0',
  })
  determinateRing.style.transformOrigin = `${centerX}px ${centerY}px`
  determinateRing.style.transform = 'rotate(-90deg)'

  const pendingRing = circle(null, radius + 6, {
    fill: 'none',
    stroke: '#fbbf24',
    'stroke-width': '2',
    'stroke-linecap': 'round',
    'stroke-dasharray': '5 4',
    'data-navic-cue-hold-ring': 'indeterminate',
    'data-navic-cue-hold-ring-visible': 'false',
    opacity: '0',
  })
  const spin = document.createElementNS(ReaderSvgNamespace, 'animateTransform')
  spin.setAttribute('attributeName', 'transform')
  spin.setAttribute('type', 'rotate')
  spin.setAttribute('from', `0 ${centerX} ${centerY}`)
  spin.setAttribute('to', `360 ${centerX} ${centerY}`)
  spin.setAttribute('dur', '0.8s')
  spin.setAttribute('repeatCount', 'indefinite')
  pendingRing.append(spin)

  const label = document.createElementNS(ReaderSvgNamespace, 'text')
  label.setAttribute('x', centerX)
  label.setAttribute('y', centerY)
  label.setAttribute('fill', options.labelColor || '#fff')
  label.setAttribute('font-size', '7')
  label.setAttribute('font-family', 'sans-serif')
  label.setAttribute('font-weight', '700')
  label.setAttribute('text-anchor', 'middle')
  label.setAttribute('dominant-baseline', 'central')
  label.setAttribute('pointer-events', 'none')
  label.textContent = String(sourceOrdinal)
  group.append(label)
  return group
}

export const readerDrawNoteAnnotation = (rects, options = {}) => {
  const group = document.createElementNS(ReaderSvgNamespace, 'g')
  group.setAttribute('data-navic-note-annotation', 'true')
  group.append(
    Overlayer.highlight(rects, options),
    Overlayer.squiggly(rects, {
      color: options.noteColor || options.color || '#b86e00',
      width: 1.6,
      padding: 2,
      writingMode: options.writingMode,
    })
  )
  return group
}
