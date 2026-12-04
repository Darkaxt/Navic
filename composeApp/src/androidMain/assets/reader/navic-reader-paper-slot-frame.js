import { readerCssLength } from './navic-reader-paper-stock.js'

/**
 * A page-bound slot's box: the union of its pages' boxes, in viewport px. Off-screen renders (CDP
 * captures and the passive raster's virtual display) squash a composited slot's content into its
 * painted bounds when the slot's box is larger, so a cased book's paper came out about 2.5% small
 * with a band of bare stock around it (#88). The slot is sized to its pages instead.
 */
export const readerPageSlotFrame = (pageNames, decorationGeometry, width, height) => {
  const boxes = (pageNames || []).map(name => {
    const bounds = decorationGeometry?.pages?.[name] || null
    const left = readerCssLength(bounds?.left || (name === 'right' ? '50%' : '0px'), width)
    const top = readerCssLength(bounds?.top || '0px', height)
    const boxWidth = readerCssLength(bounds?.width || (name === 'full' ? `${width}px` : '50%'), width)
    const boxHeight = readerCssLength(bounds?.height || `${height}px`, height)
    return { left, top, right: left + boxWidth, bottom: top + boxHeight }
  })
  if (!boxes.length) return { left: 0, top: 0, width, height }
  const left = Math.min(...boxes.map(box => box.left))
  const top = Math.min(...boxes.map(box => box.top))
  return {
    left,
    top,
    width: Math.max(...boxes.map(box => box.right)) - left,
    height: Math.max(...boxes.map(box => box.bottom)) - top,
  }
}

export const readerPageSlotFrameStyles = frame => ({
  inset: 'auto',
  left: `${frame.left}px`,
  top: `${frame.top}px`,
  width: `${frame.width}px`,
  height: `${frame.height}px`,
})

/** A page's offset inside its slot frame (`value` is a viewport CSS length). */
export const readerPageSlotOffset = (value, frameStart, total) => `${readerCssLength(value, total) - frameStart}px`
