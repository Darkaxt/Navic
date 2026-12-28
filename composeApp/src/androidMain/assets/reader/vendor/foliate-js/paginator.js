const wait = ms => new Promise(resolve => setTimeout(resolve, ms))
const exactNavigationUnlockPollMs = 16
const exactNavigationUnlockTimeoutMs = 5000
// Smallest share of its full height a document figure may shrink to (#fitNavicDocumentFigures).
const NavicDocumentFigureMinFitScale = 0.7

const textPageCommitInvalidationReasons = new Set([
    'attribute-change',
    'style-change',
    'explicit-render',
    'container-resize',
    'visual-viewport-resize',
    'view-expansion',
    'view-replaced',
    'view-discarded',
    'section-committed',
    'section-replaced',
    'position-moved',
    'paginator-destroyed',
])

const frozenTextPageCommitResult = ({
    status,
    requestedIndex,
    requestedPageIndex,
    position = null,
    receipt = null,
    reason,
}) => Object.freeze({
    status,
    requestedIndex,
    requestedPageIndex,
    position,
    receipt,
    reason,
})

const debounce = (f, wait, immediate) => {
    let timeout
    return (...args) => {
        const later = () => {
            timeout = null
            if (!immediate) f(...args)
        }
        const callNow = immediate && !timeout
        if (timeout) clearTimeout(timeout)
        timeout = setTimeout(later, wait)
        if (callNow) f(...args)
    }
}

const lerp = (min, max, x) => x * (max - min) + min
const easeOutQuad = x => 1 - (1 - x) * (1 - x)
const animate = (a, b, duration, ease, render) => new Promise(resolve => {
    let start
    const step = now => {
        start ??= now
        const fraction = Math.min(1, (now - start) / duration)
        render(lerp(a, b, ease(fraction)))
        if (fraction < 1) requestAnimationFrame(step)
        else resolve()
    }
    requestAnimationFrame(step)
})

// collapsed range doesn't return client rects sometimes (or always?)
// try make get a non-collapsed range or element
const uncollapse = range => {
    if (!range?.collapsed) return range
    const { endOffset, endContainer } = range
    if (endContainer.nodeType === 1) {
        const node = endContainer.childNodes[endOffset]
        if (node?.nodeType === 1) return node
        return endContainer
    }
    if (endOffset + 1 < endContainer.length) range.setEnd(endContainer, endOffset + 1)
    else if (endOffset > 1) range.setStart(endContainer, endOffset - 1)
    else return endContainer.parentNode
    return range
}

// Client rect used to scroll to an anchor (element or range). Returns undefined
// when the anchor is not a range/element (fraction anchors), null when it has no
// rect. An element-bounded range such as an image-only section's
// (wrapper,0)-(img,0) fully contains no node, so Range.getClientRects() is empty;
// its boundary elements were fully visible on the recorded page, so use them.
export const anchorClientRect = anchor => {
    const target = uncollapse(anchor)
    const rects = target?.getClientRects?.()
    if (!rects) return undefined
    const visible = r => r.width > 0 && r.height > 0
    // when the start of the range is immediately after a hyphen in the
    // previous column, there is an extra zero width rect in that column
    const rect = Array.from(rects).find(visible) || rects[0]
    if (rect) return rect
    if (!target.startContainer) return null
    for (const node of [target.startContainer, target.endContainer]) {
        const element = node?.nodeType === 1 ? node : node?.parentElement
        const boundaryRect = Array.from(element?.getClientRects?.() ?? []).find(visible)
        if (boundaryRect) return boundaryRect
    }
    return null
}

const makeRange = (doc, node, start, end = start) => {
    const range = doc.createRange()
    range.setStart(node, start)
    range.setEnd(node, end)
    return range
}

// use binary search to find an offset value in a text node
const bisectNode = (doc, node, cb, start = 0, end = node.nodeValue.length) => {
    if (end - start === 1) {
        const result = cb(makeRange(doc, node, start), makeRange(doc, node, end))
        return result < 0 ? start : end
    }
    const mid = Math.floor(start + (end - start) / 2)
    const result = cb(makeRange(doc, node, start, mid), makeRange(doc, node, mid, end))
    return result < 0 ? bisectNode(doc, node, cb, start, mid)
        : result > 0 ? bisectNode(doc, node, cb, mid, end) : mid
}

const { SHOW_ELEMENT, SHOW_TEXT, SHOW_CDATA_SECTION,
    FILTER_ACCEPT, FILTER_REJECT, FILTER_SKIP } = NodeFilter

const filter = SHOW_ELEMENT | SHOW_TEXT | SHOW_CDATA_SECTION

// needed cause there seems to be a bug in `getBoundingClientRect()` in Firefox
// where it fails to include rects that have zero width and non-zero height
// (CSSOM spec says "rectangles [...] of which the height or width is not zero")
// which makes the visible range include an extra space at column boundaries
const getBoundingClientRect = target => {
    let top = Infinity, right = -Infinity, left = Infinity, bottom = -Infinity
    for (const rect of target.getClientRects()) {
        left = Math.min(left, rect.left)
        top = Math.min(top, rect.top)
        right = Math.max(right, rect.right)
        bottom = Math.max(bottom, rect.bottom)
    }
    return new DOMRect(left, top, right - left, bottom - top)
}

// Navic plates (navic-reader-render-profile.js) are injected figures that CFIs skip, so a
// range inside one has no path and collapses to the section start: a position saved on a
// plate page reopened at the chapter's first page. A plate-only page is located instead by
// the gap the plate fills in the book text (end of the text before it to the start of the
// text after it); restoring a text-free range that holds a plate scrolls to the plate.
const navicPlateOf = node =>
    (node?.nodeType === 1 ? node : node?.parentElement)?.closest?.('[data-navic-illustration]') ?? null

const navicPlateGapRange = (doc, plate) => {
    const walker = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT, {
        acceptNode: node => node.nodeValue.trim() && !navicPlateOf(node)
            ? NodeFilter.FILTER_ACCEPT : NodeFilter.FILTER_SKIP,
    })
    let before = null
    let after = null
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
        const position = plate.compareDocumentPosition(node)
        if (position & Node.DOCUMENT_POSITION_PRECEDING) before = node
        else if (position & Node.DOCUMENT_POSITION_FOLLOWING) { after = node; break }
    }
    const range = doc.createRange()
    if (before) range.setStart(before, before.nodeValue.length)
    else range.setStart(doc.body, 0)
    if (after) range.setEnd(after, 0)
    else range.setEnd(doc.body, doc.body.childNodes.length)
    return range
}

export const navicPlateAnchor = anchor => {
    if (!anchor?.commonAncestorContainer || anchor.collapsed || anchor.toString().trim()) return null
    const root = anchor.commonAncestorContainer
    const element = root.nodeType === 1 ? root : root.parentElement
    const plates = element?.querySelectorAll?.('figure[data-navic-illustration]') ?? []
    return Array.from(plates).find(plate =>
        anchor.intersectsNode(plate) && plate.getClientRects().length > 0) ?? null
}

const getVisibleRange = (doc, start, end, mapRect) => {
    // first get all visible nodes
    const acceptNode = node => {
        const name = node.localName?.toLowerCase()
        // ignore all scripts, styles, and their children
        if (name === 'script' || name === 'style') return FILTER_REJECT
        if (node.nodeType === 1) {
            const { left, right } = mapRect(node.getBoundingClientRect())
            // no need to check child nodes if it's completely out of view
            if (right < start || left > end) return FILTER_REJECT
            // elements must be completely in view to be considered visible
            // because you can't specify offsets for elements
            if (left >= start && right <= end) return FILTER_ACCEPT
            // TODO: it should probably allow elements that do not contain text
            // because they can exceed the whole viewport in both directions
            // especially in scrolled mode
        } else {
            // ignore empty text nodes
            if (!node.nodeValue?.trim()) return FILTER_SKIP
            // create range to get rect
            const range = doc.createRange()
            range.selectNodeContents(node)
            const { left, right } = mapRect(range.getBoundingClientRect())
            // it's visible if any part of it is in view
            if (right >= start && left <= end) return FILTER_ACCEPT
        }
        return FILTER_SKIP
    }
    if (!doc) return
    const walker = doc.createTreeWalker(doc.body, filter, { acceptNode })
    const nodes = []
    for (let node = walker.nextNode(); node; node = walker.nextNode())
        nodes.push(node)

    // Navic: plates carry no CFI path; locate a page by its book text, or a plate-only page
    // by the gap its plate fills.
    const textNodes = nodes.filter(node => !navicPlateOf(node))
    if (nodes.length && !textNodes.length) {
        const plate = navicPlateOf(nodes[0])
        if (nodes.every(node => navicPlateOf(node) === plate)) return navicPlateGapRange(doc, plate)
    }
    if (textNodes.length) nodes.splice(0, nodes.length, ...textNodes)

    // we're only interested in the first and last visible nodes
    const from = nodes[0] ?? doc.body
    const to = nodes[nodes.length - 1] ?? from

    // find the offset at which visibility changes
    const startOffset = from.nodeType === 1 ? 0
        : bisectNode(doc, from, (a, b) => {
            const p = mapRect(getBoundingClientRect(a))
            const q = mapRect(getBoundingClientRect(b))
            if (p.right < start && q.left > start) return 0
            return q.left > start ? -1 : 1
        })
    const endOffset = to.nodeType === 1 ? 0
        : bisectNode(doc, to, (a, b) => {
            const p = mapRect(getBoundingClientRect(a))
            const q = mapRect(getBoundingClientRect(b))
            if (p.right < end && q.left > end) return 0
            return q.left > end ? -1 : 1
        })

    const range = doc.createRange()
    range.setStart(from, startOffset)
    range.setEnd(to, endOffset)
    return range
}

const selectionIsBackward = sel => {
    const range = document.createRange()
    range.setStart(sel.anchorNode, sel.anchorOffset)
    range.setEnd(sel.focusNode, sel.focusOffset)
    return range.collapsed
}

const setSelectionTo = (target, collapse) => {
    let range
    if (target.startContainer) range = target.cloneRange()
    else if (target.nodeType) {
        range = document.createRange()
        range.selectNode(target)
    }
    if (range) {
        const sel = range.startContainer.ownerDocument.defaultView.getSelection()
        sel.removeAllRanges()
        if (collapse === -1) range.collapse(true)
        else if (collapse === 1) range.collapse()
        sel.addRange(range)
    }
}

const documentStyleRoot = doc =>
    doc?.body?.nodeType === 1
        ? doc.body
        : doc?.documentElement?.nodeType === 1
            ? doc.documentElement
            : null

const getDirection = doc => {
    const { defaultView } = doc
    const body = documentStyleRoot(doc)
    if (!defaultView || !body) return { vertical: false, rtl: false }
    const { writingMode, direction } = defaultView.getComputedStyle(body)
    const vertical = writingMode === 'vertical-rl'
        || writingMode === 'vertical-lr'
    const rtl = body.dir === 'rtl'
        || direction === 'rtl'
        || doc.documentElement.dir === 'rtl'
    return { vertical, rtl }
}

const getBackground = doc => {
    const body = documentStyleRoot(doc)
    const root = doc?.documentElement?.nodeType === 1 ? doc.documentElement : body
    if (!doc.defaultView || !body) return ''
    const bodyStyle = doc.defaultView.getComputedStyle(body)
    return bodyStyle.backgroundColor === 'rgba(0, 0, 0, 0)'
        && bodyStyle.backgroundImage === 'none'
        ? doc.defaultView.getComputedStyle(root).background
        : bodyStyle.background
}

const makeMarginals = (length, part) => Array.from({ length }, () => {
    const div = document.createElement('div')
    const child = document.createElement('div')
    div.append(child)
    child.setAttribute('part', part)
    return div
})

const setStylesImportant = (el, styles) => {
    if (!el?.style) return
    const style = el.style
    for (const [k, v] of Object.entries(styles)) style.setProperty(k, v, 'important')
}

const normalizeFrameSize = (size, fallback = 1000) => {
    const value = parseFloat(size)
    if (Number.isFinite(value) && value > 0) return value
    const fallbackValue = parseFloat(fallback)
    return Number.isFinite(fallbackValue) && fallbackValue > 0 ? fallbackValue : 1000
}

// Navic #70: a detached (off-screen profiler) paginator lays out at its own size; the window's
// visual viewport belongs to the live reader and may be in the other orientation.
const visibleViewport = (rect, detached = false) => {
    const visualViewport = detached ? null : globalThis.visualViewport
    const rectWidth = normalizeFrameSize(rect.width)
    const rectHeight = normalizeFrameSize(rect.height, 2000)
    const visualWidth = visualViewport ? normalizeFrameSize(visualViewport.width, rectWidth) : rectWidth
    const visualHeight = visualViewport ? normalizeFrameSize(visualViewport.height, rectHeight) : rectHeight
    return {
        width: Math.min(rectWidth, visualWidth),
        height: Math.min(rectHeight, visualHeight),
        rectWidth,
        rectHeight,
        visualWidth,
        visualHeight,
        devicePixelRatio: globalThis.devicePixelRatio || 1,
    }
}

const roundedRect = rect => rect
    ? `${Math.round(rect.left)},${Math.round(rect.top)},${Math.round(rect.width)}x${Math.round(rect.height)}`
    : 'missing'

const firstTextLayout = doc => {
    const body = documentStyleRoot(doc)
    if (!body) return null
    const walker = doc.createTreeWalker(body, SHOW_TEXT, {
        acceptNode: node => node.nodeValue?.trim() ? FILTER_ACCEPT : FILTER_SKIP,
    })
    const node = walker.nextNode()
    if (!node) return null
    const range = doc.createRange()
    range.selectNodeContents(node)
    const element = node.parentElement
    const style = element ? doc.defaultView.getComputedStyle(element) : null
    return {
        rect: range.getBoundingClientRect(),
        color: style?.color,
        display: style?.display,
        visibility: style?.visibility,
        opacity: style?.opacity,
    }
}

const logPaginatorContentLayout = (index, view, container, flow) => {
    const doc = view?.document
    if (!doc) {
        console.warn(`[FoliatePaginator] content-layout index=${index} doc=missing`)
        return
    }
    const frame = doc.defaultView?.frameElement
    const frameRect = frame?.getBoundingClientRect?.()
    const body = documentStyleRoot(doc)
    const root = doc?.documentElement?.nodeType === 1 ? doc.documentElement : body
    if (!body || !root) {
        console.warn(`[FoliatePaginator] content-layout index=${index} body=missing`)
        return
    }
    const bodyRect = body.getBoundingClientRect?.()
    const rootRect = root.getBoundingClientRect?.()
    const containerRect = container?.getBoundingClientRect?.()
    const bodyStyle = doc.defaultView.getComputedStyle(body)
    const rootStyle = doc.defaultView.getComputedStyle(root)
    const firstText = firstTextLayout(doc)
    const textLength = body.textContent?.replace(/\s+/g, ' ').trim().length ?? 0
    console.info(
        `[FoliatePaginator] content-layout index=${index} flow=${flow} ` +
        `container=${roundedRect(containerRect)} iframe=${roundedRect(frameRect)} ` +
        `html=${roundedRect(rootRect)} body=${roundedRect(bodyRect)} textLength=${textLength} ` +
        `firstText=${roundedRect(firstText?.rect)} firstTextColor=${firstText?.color || 'missing'} ` +
        `firstTextDisplay=${firstText?.display || 'missing'} firstTextVisibility=${firstText?.visibility || 'missing'} ` +
        `firstTextOpacity=${firstText?.opacity || 'missing'} ` +
        `color=${bodyStyle.color} background=${bodyStyle.backgroundColor || rootStyle.backgroundColor}`
    )
}

const loadIframeSource = async (iframe, src) => {
    if (src.startsWith('blob:')) {
        try {
            const response = await fetch(src)
            if (response.ok) {
                const html = await response.text()
                iframe.removeAttribute('src')
                iframe.srcdoc = html
                console.info(`[FoliatePaginator] iframe-srcdoc-loaded bytes=${html.length}`)
                return
            }
            console.warn(`[FoliatePaginator] iframe-srcdoc-fetch status=${response.status}`)
        } catch (error) {
            console.warn('[FoliatePaginator] iframe-srcdoc-fetch-failed', error)
        }
    }
    iframe.removeAttribute('srcdoc')
    iframe.src = src
}

class View {
    #observer = new ResizeObserver(() => this.expand())
    #element = document.createElement('div')
    #iframe = document.createElement('iframe')
    #contentRange = document.createRange()
    #overlayer
    #overlayerLayout = null
    #vertical = false
    #rtl = false
    #column = true
    #size
    #layout = {}
    #layoutSignature
    #destroyed = false
    #committed = false
    #cancelLoad
    constructor({ container, onBeforeExpand, onExpand }) {
        this.container = container
        this.onBeforeExpand = onBeforeExpand
        this.onExpand = onExpand
        this.#iframe.setAttribute('part', 'filter')
        this.#element.append(this.#iframe)
        Object.assign(this.#element.style, {
            boxSizing: 'content-box',
            position: 'relative',
            overflow: 'hidden',
            flex: '0 0 auto',
            width: '100%', height: '100%',
            display: 'flex',
            justifyContent: 'center',
            alignItems: 'center',
        })
        Object.assign(this.#iframe.style, {
            overflow: 'hidden',
            border: '0',
            display: 'none',
            width: '100%', height: '100%',
        })
        // `allow-scripts` is needed for events because of WebKit bug
        // https://bugs.webkit.org/show_bug.cgi?id=218086
        this.#iframe.setAttribute('sandbox', 'allow-same-origin allow-scripts')
        this.#iframe.setAttribute('scrolling', 'no')
    }
    get element() {
        return this.#element
    }
    get document() {
        return this.#iframe.contentDocument
    }
    get committed() {
        return this.#committed
    }
    markCommitted() {
        this.#committed = true
    }
    async load(src, afterLoad, beforeRender) {
        if (typeof src !== 'string') throw new Error(`${src} is not string`)
        return new Promise((resolve, reject) => {
            const fail = error => {
                this.#cancelLoad = null
                reject(error)
            }
            this.#cancelLoad = () => {
                this.#cancelLoad = null
                resolve(false)
            }
            this.#iframe.addEventListener('load', () => {
                if (this.#destroyed) {
                    this.#cancelLoad?.()
                    return
                }
                try {
                    const doc = this.document
                    afterLoad?.(doc)

                    // it needs to be visible for Firefox to get computed style
                    this.#iframe.style.display = 'block'
                    const { vertical, rtl } = getDirection(doc)
                    this.docBackground = getBackground(doc)
                    doc.body.style.background = 'none'
                    const background = this.docBackground
                    this.#iframe.style.display = 'none'

                    this.#vertical = vertical
                    this.#rtl = rtl

                    this.#contentRange.selectNodeContents(doc.body)
                    const layout = beforeRender?.({ vertical, rtl, background })
                    // Navic: keep the iframe invisible (visibility, not display — display must
                    // stay 'block' so foliate can still measure columns) while render() applies
                    // the page margins/columns, then reveal on the next frame once layout has
                    // committed. This closes the flash of unstyled, margin-less text when a new
                    // chapter section first paints.
                    this.#iframe.style.visibility = 'hidden'
                    this.#iframe.style.display = 'block'
                    this.render(layout)
                    this.#observer.observe(doc.body)
                    requestAnimationFrame(() => {
                        this.#iframe.style.visibility = ''
                    })

                    // the resize observer above doesn't work in Firefox
                    // (see https://bugzilla.mozilla.org/show_bug.cgi?id=1832939)
                    // until the bug is fixed we can at least account for font load
                    doc.fonts.ready.then(() => this.expand())

                    this.#cancelLoad = null
                    resolve(true)
                } catch (error) {
                    fail(error)
                }
            }, { once: true })
            this.#iframe.addEventListener('error', () => {
                fail(new Error('Failed to load iframe source'))
            }, { once: true })
            loadIframeSource(this.#iframe, src).catch(fail)
        })
    }
    render(layout) {
        if (!layout || !this.document) return
        this.#column = layout.flow !== 'scrolled'
        this.#layout = layout
        if (this.#column) this.columnize(layout)
        else this.scrolled(layout)
    }
    scrolled({ margin, gap, columnWidth }) {
        const vertical = this.#vertical
        const doc = this.document
        setStylesImportant(doc.documentElement, {
            'box-sizing': 'border-box',
            'padding': vertical ? `${margin*1.5}px ${gap}px` : `0 ${gap}px`,
            'column-width': 'auto',
            'height': 'auto',
            'width': 'auto',
        })
        setStylesImportant(doc.body, {
            [vertical ? 'max-height' : 'max-width']: `${columnWidth}px`,
            'margin': 'auto',
        })
        this.setImageSize()
        this.expand()
    }
    columnize({ width, height, margin, gap, columnWidth }) {
        const vertical = this.#vertical
        this.#size = vertical ? height : width

        const doc = this.document
        setStylesImportant(doc.documentElement, {
            'box-sizing': 'border-box',
            'column-width': `${Math.trunc(columnWidth)}px`,
            'column-gap': vertical ? `${margin}px` : `${gap}px`,
            'column-fill': 'auto',
            ...(vertical
                ? { 'width': `${width}px` }
                : { 'height': `${height}px` }),
            'padding': vertical ? `${margin / 2}px ${gap}px` : `0 ${gap / 2}px`,
            'overflow': 'hidden',
            // force wrap long words
            'overflow-wrap': 'break-word',
            // reset some potentially problematic props
            'position': 'static', 'border': '0', 'margin': '0',
            'max-height': 'none', 'max-width': 'none',
            'min-height': 'none', 'min-width': 'none',
            // fix glyph clipping in WebKit
            '-webkit-line-box-contain': 'block glyphs replaced',
        })
        setStylesImportant(doc.body, {
            'max-height': 'none',
            'max-width': 'none',
            'margin': '0',
        })
        this.setImageSize()
        this.expand()
    }
    setImageSize() {
        const { width, height, margin } = this.#layout
        const vertical = this.#vertical
        const doc = this.document
        const body = documentStyleRoot(doc)
        if (!body) return
        for (const el of body.querySelectorAll('img, svg, video')) {
            // Navic chapter plates size themselves to the whole page (navic-reader-render-profile.js)
            if (el.hasAttribute('data-navic-illustration-image')) continue
            // preserve max size if they are already set
            const { maxHeight, maxWidth } = doc.defaultView.getComputedStyle(el)
            setStylesImportant(el, {
                'max-height': vertical
                    ? (maxHeight !== 'none' && maxHeight !== '0px' ? maxHeight : '100%')
                    : `${height - margin * 2}px`,
                'max-width': vertical
                    ? `${width - margin * 2}px`
                    : (maxWidth !== 'none' && maxWidth !== '0px' ? maxWidth : '100%'),
                'object-fit': 'contain',
                'page-break-inside': 'avoid',
                'break-inside': 'avoid',
                'box-sizing': 'border-box',
            })
        }
    }
    expand() {
        if (this.#destroyed) return false
        const doc = this.document
        const documentElement = doc?.documentElement
        const contentRoot = documentStyleRoot(doc)
        if (!documentElement?.isConnected || !contentRoot?.isConnected) return false
        this.#fitNavicDocumentFigures()
        this.#alignNavicIllustrationPlates()
        this.#contentRange.selectNodeContents(contentRoot)

        const side = this.#column
            ? (this.#vertical ? 'height' : 'width')
            : (this.#vertical ? 'width' : 'height')
        const otherSide = this.#column
            ? (this.#vertical ? 'width' : 'height')
            : (this.#vertical ? 'height' : 'width')
        let contentSize
        let pageCount
        let expandedSize
        let padding
        if (this.#column) {
            const contentRect = this.#contentRange.getBoundingClientRect()
            const rootRect = documentElement.getBoundingClientRect()
            // offset caused by column break at the start of the page
            // which seem to be supported only by WebKit and only for horizontal writing
            const contentStart = this.#vertical ? 0
                : this.#rtl ? rootRect.right - contentRect.right : contentRect.left - rootRect.left
            contentSize = contentStart + contentRect[side]
            pageCount = Math.ceil(contentSize / this.#size)
            expandedSize = pageCount * this.#size
            padding = '0'
        } else {
            contentSize = documentElement.getBoundingClientRect()[side]
            pageCount = 0
            expandedSize = contentSize
            const { margin, gap } = this.#layout
            padding = this.#vertical ? `0 ${gap}px` : `${margin}px 0`
        }

        const rounded = value => Number.isFinite(value)
            ? Math.round(value * 1000) / 1000
            : 0
        const pageAxisSize = this.#column
            ? this.#size
            : this.container.getBoundingClientRect()[this.#vertical ? 'width' : 'height']
        const signature = JSON.stringify([
            this.#column ? 'paginated' : 'scrolled',
            this.#vertical ? 'vertical' : 'horizontal',
            this.#rtl ? 'rtl' : 'ltr',
            rounded(pageAxisSize),
            rounded(expandedSize),
            pageCount,
            this.#column ? null : [
                padding,
                rounded(this.#layout.margin),
                rounded(this.#layout.gap),
                rounded(this.#layout.columnWidth),
            ],
        ])
        if (signature === this.#layoutSignature) {
            // Navic: the text can have moved within the same number of pages (a font size).
            this.#overlayer?.redraw()
            return false
        }
        if (this.onBeforeExpand?.(signature) === false || this.#destroyed) return false

        this.#element.style.padding = padding
        this.#iframe.style[side] = `${expandedSize}px`
        this.#element.style[side] = this.#column
            ? `${expandedSize + this.#size * 2}px`
            : `${expandedSize}px`
        this.#iframe.style[otherSide] = '100%'
        this.#element.style[otherSide] = '100%'
        if (this.#column) documentElement.style[side] = `${this.#size}px`
        this.#overlayerLayout = {
            padding,
            side,
            expandedSize,
            left: this.#column && !this.#vertical ? `${this.#size}px` : '0',
            top: this.#column && this.#vertical ? `${this.#size}px` : '0',
        }
        this.#applyOverlayerLayout()
        this.#layoutSignature = signature
        if (this.#committed) this.onExpand()
        return true
    }
    // Navic mid-chapter document figures (#82, navic-reader-render-profile.js) shrink slightly to
    // stay under the text before them: a figure pushed to the next column by a lack of room is
    // fitted into the room left in the previous column when that is at least
    // NavicDocumentFigureMinFitScale of its full height. Each pass first restores the full size, so
    // the result depends only on the layout and the resize this causes re-expands without change.
    #fitNavicDocumentFigures() {
        const doc = this.document
        const figures = doc?.querySelectorAll?.('figure[data-navic-document-figure]') || []
        if (!figures.length) return
        for (const figure of figures) {
            const image = figure.querySelector('img[data-navic-document-figure-image]')
            if (image) image.style.removeProperty('width')
        }
        const { height, columnWidth, gap } = this.#layout || {}
        const pitch = columnWidth + gap
        if (!this.#column || this.#vertical || !(pitch > 0) || !(height > 0)) return
        const view = doc.defaultView
        const rootTop = doc.documentElement.getBoundingClientRect().top
        for (const figure of figures) {
            const image = figure.querySelector('img[data-navic-document-figure-image]')
            if (!image) continue
            // the end of the text before the figure, which may sit inside a wrapper (a letter's
            // div): the last line box laid out before it, in whichever column that is
            const range = doc.createRange()
            range.setStart(doc.body, 0)
            range.setEndBefore(figure)
            const before = Array.from(range.getClientRects()).filter(rect => rect.height > 0).pop()
            if (!before) continue
            const box = figure.getBoundingClientRect()
            const imageBox = image.getBoundingClientRect()
            if (!(imageBox.height > 0) || Math.abs(box.left - before.left) < pitch / 2) continue
            const figureStyle = view.getComputedStyle(figure)
            // box.top - rootTop: the wrapper padding/border above the figure at its column's top
            const room = rootTop + height - before.bottom - (box.top - rootTop) -
                (parseFloat(figureStyle.marginTop) || 0) - (parseFloat(figureStyle.marginBottom) || 0) - 2
            const scale = room / imageBox.height
            if (scale < NavicDocumentFigureMinFitScale || scale >= 1) continue
            image.style.setProperty('width', `${Math.floor(imageBox.width * scale)}px`, 'important')
        }
    }
    // Navic mid-chapter plates (navic-reader-render-profile.js) face their text in a two-page
    // spread: each plate must start a left (even) column. Its hidden blank-page spacer shifts it by
    // exactly one column, so a plate on an odd column toggles its spacer. Idempotent, so the
    // resize this causes re-expands without further change.
    #alignNavicIllustrationPlates() {
        const doc = this.document
        const spacers = doc?.querySelectorAll?.('[data-navic-illustration-spacer]') || []
        if (!spacers.length) return
        const { width, columnWidth, gap } = this.#layout || {}
        const pitch = columnWidth + gap
        const spread = this.#column && !this.#vertical && !this.#rtl &&
            pitch > 0 && Math.round(width / pitch) === 2
        if (!spread) {
            for (const spacer of spacers) spacer.setAttribute('data-navic-illustration-spacer', 'off')
            return
        }
        for (const figure of doc.querySelectorAll('figure[data-navic-illustration-block]')) {
            const spacer = figure.previousElementSibling
            if (!spacer?.hasAttribute('data-navic-illustration-spacer')) continue
            const rootLeft = doc.documentElement.getBoundingClientRect().left
            const column = Math.round((figure.getBoundingClientRect().left - rootLeft - gap / 2) / pitch)
            if (column % 2 === 0) continue
            const on = spacer.getAttribute('data-navic-illustration-spacer') === 'on'
            spacer.setAttribute('data-navic-illustration-spacer', on ? 'off' : 'on')
        }
    }
    // The overlay must sit over the iframe (one padding page in), not at the element's origin.
    // An overlayer attached after the last expand() gets the current geometry here; otherwise a
    // section that never re-expands (one spread, e.g. a foreword) paints every highlight a page
    // to the left, off screen.
    #applyOverlayerLayout() {
        const layout = this.#overlayerLayout
        if (!this.#overlayer || !layout) return
        const style = this.#overlayer.element.style
        style.margin = layout.padding
        style.left = layout.left
        style.top = layout.top
        style[layout.side] = `${layout.expandedSize}px`
        this.#overlayer.redraw()
    }
    set overlayer(overlayer) {
        this.#overlayer = overlayer
        this.#element.append(overlayer.element)
        this.#applyOverlayerLayout()
    }
    get overlayer() {
        return this.#overlayer
    }
    destroy() {
        this.#destroyed = true
        this.#cancelLoad?.()
        this.#observer.disconnect()
    }
}

// NOTE: everything here assumes the so-called "negative scroll type" for RTL
export class Paginator extends HTMLElement {
    static observedAttributes = [
        'flow', 'gap', 'content-gap', 'margin',
        'top-margin', 'bottom-margin',
        'max-inline-size', 'max-block-size', 'max-column-count', 'column-threshold',
    ]
    #root = this.attachShadow({ mode: 'closed' })
    #observer = new ResizeObserver(() => this.#handleContainerResize())
    #containerLayoutSignature
    #top
    #background
    #container
    #containers = []
    // Navic: the previous section's view stays painted (in the other container) until the next
    // section has loaded, laid out and scrolled to its anchor, so a section turn never shows a
    // blank page in between.
    #retiredView = null
    #header
    #footer
    #view
    #vertical = false
    #rtl = false
    #margin = 0
    #index = -1
    #loadedSectionIndex = -1
    #navigationGeneration = 0
    #layoutGeneration = 0
    #viewGeneration = 0
    #commitSequence = 0
    #activeTextPageCommitReceipt = null
    #textPageVisibleContent = new WeakMap()
    #anchor = 0 // anchor view to a fraction (0-1), Range, or Element
    // Navic: where the app itself last put the page; a scroll that ends elsewhere is the user's.
    // A flag stayed set when nothing moved (an edge turn), and swallowed the next real scroll.
    #anchoredPosition = null
    #userScrollPending = false // a scroll of the user's that the listener below has not reported yet
    #locked = false // while true, prevent any further navigation
    #destroyed = false
    #styles
    #styleMap = new WeakMap()
    #mediaQuery = matchMedia('(prefers-color-scheme: dark)')
    #mediaQueryListener
    #visualViewportResizeListener
    #scrollBounds
    #touchState
    #touchScrolled
    #lastVisibleRange
    constructor() {
        super()
        this.#root.innerHTML = `<style>
        :host {
            display: block;
            container-type: size;
        }
        :host, #top {
            box-sizing: border-box;
            position: relative;
            overflow: hidden;
            width: 100%;
            height: 100%;
        }
        #top {
            --_gap: 7%;
            --_content-gap: var(--_gap);
            --_margin: 48px;
            --_top-margin: var(--_margin);
            --_bottom-margin: var(--_margin);
            --_max-inline-size: 720px;
            --_max-block-size: 1440px;
            --_max-column-count: 2;
            --_max-column-count-portrait: 1;
            --_max-column-count-spread: var(--_max-column-count);
            --_half-gap: calc(var(--_gap) / 2);
            --_max-width: calc(var(--_max-inline-size) * var(--_max-column-count-spread));
            --_max-height: var(--_max-block-size);
            display: grid;
            grid-template-columns:
                minmax(var(--_half-gap), 1fr)
                var(--_half-gap)
                minmax(0, calc(var(--_max-width) - var(--_gap)))
                var(--_half-gap)
                minmax(var(--_half-gap), 1fr);
            grid-template-rows:
                minmax(var(--_top-margin), 1fr)
                minmax(0, var(--_max-height))
                minmax(var(--_bottom-margin), 1fr);
            &.vertical {
                --_max-column-count-spread: var(--_max-column-count-portrait);
                --_max-width: var(--_max-block-size);
                --_max-height: calc(var(--_max-inline-size) * var(--_max-column-count-spread));
            }
            @container (orientation: portrait) {
                & {
                    --_max-column-count-spread: var(--_max-column-count-portrait);
                }
                &.vertical {
                    --_max-column-count-spread: var(--_max-column-count);
                }
            }
        }
        #background {
            grid-column: 1 / -1;
            grid-row: 1 / -1;
        }
        .container {
            grid-column: 2 / 5;
            grid-row: 2;
            overflow: hidden;
        }
        :host([flow="scrolled"]) .container {
            grid-column: 1 / -1;
            grid-row: 1 / -1;
            overflow: auto;
        }
        #header {
            grid-column: 3 / 4;
            grid-row: 1;
        }
        #footer {
            grid-column: 3 / 4;
            grid-row: 3;
            align-self: end;
        }
        #header, #footer {
            display: grid;
        }
        #header {
            height: var(--_top-margin);
        }
        #footer {
            height: var(--_bottom-margin);
        }
        :is(#header, #footer) > * {
            display: flex;
            align-items: center;
            min-width: 0;
        }
        :is(#header, #footer) > * > * {
            width: 100%;
            overflow: hidden;
            white-space: nowrap;
            text-overflow: ellipsis;
            text-align: center;
            font-size: .75em;
            opacity: .6;
        }
        </style>
        <div id="top">
            <div id="background" part="filter"></div>
            <div id="header"></div>
            <div id="container" class="container" part="container"></div>
            <div id="container-next" class="container" part="container"></div>
            <div id="footer"></div>
        </div>
        `

        this.#top = this.#root.getElementById('top')
        this.#background = this.#root.getElementById('background')
        this.#container = this.#root.getElementById('container')
        this.#containers = [this.#container, this.#root.getElementById('container-next')]
        this.#header = this.#root.getElementById('header')
        this.#footer = this.#root.getElementById('footer')

        this.#observer.observe(this)
        this.#observer.observe(this.#container)
        for (const container of this.#containers) {
            const scrollTarget = () => container === this.#container
            container.addEventListener('scroll', () => {
                if (!scrollTarget()) return
                this.#userScrollPending = this.scrolled && this.#anchoredPosition !== this.containerPosition
                this.dispatchEvent(new Event('scroll'))
            })
            container.addEventListener('scroll', debounce(() => {
                if (!scrollTarget()) return
                if (this.scrolled && this.#userScrollPending) this.#afterScroll('scroll')
            }, 250))
        }

        const opts = { passive: false }
        this.addEventListener('touchstart', this.#onTouchStart.bind(this), opts)
        this.addEventListener('touchmove', this.#onTouchMove.bind(this), opts)
        this.addEventListener('touchend', this.#onTouchEnd.bind(this))
        this.addEventListener('load', ({ detail: { doc } }) => {
            doc.addEventListener('touchstart', this.#onTouchStart.bind(this), opts)
            doc.addEventListener('touchmove', this.#onTouchMove.bind(this), opts)
            doc.addEventListener('touchend', this.#onTouchEnd.bind(this))
        })

        this.addEventListener('relocate', ({ detail }) => {
            if (detail.reason === 'selection') setSelectionTo(this.#anchor, 0)
            else if (detail.reason === 'navigation') {
                if (this.#anchor === 1) setSelectionTo(detail.range, 1)
                else if (typeof this.#anchor === 'number')
                    setSelectionTo(detail.range, -1)
                else setSelectionTo(this.#anchor, -1)
            }
        })
        const checkPointerSelection = debounce((range, sel) => {
            if (!sel.rangeCount) return
            const selRange = sel.getRangeAt(0)
            const backward = selectionIsBackward(sel)
            if (backward && selRange.compareBoundaryPoints(Range.START_TO_START, range) < 0)
                this.prev()
            else if (!backward && selRange.compareBoundaryPoints(Range.END_TO_END, range) > 0)
                this.next()
        }, 700)
        this.addEventListener('load', ({ detail: { doc } }) => {
            let isPointerSelecting = false
            doc.addEventListener('pointerdown', () => isPointerSelecting = true)
            doc.addEventListener('pointerup', () => isPointerSelecting = false)
            let isKeyboardSelecting = false
            doc.addEventListener('keydown', () => isKeyboardSelecting = true)
            doc.addEventListener('keyup', () => isKeyboardSelecting = false)
            doc.addEventListener('selectionchange', () => {
                if (this.scrolled) return
                const range = this.#lastVisibleRange
                if (!range) return
                const sel = doc.getSelection()
                if (!sel.rangeCount) return
                if (isPointerSelecting && sel.type === 'Range')
                    checkPointerSelection(range, sel)
                else if (isKeyboardSelecting) {
                    const selRange = sel.getRangeAt(0).cloneRange()
                    const backward = selectionIsBackward(sel)
                    if (!backward) selRange.collapse()
                    this.#scrollToAnchor(selRange)
                }
            })
            doc.addEventListener('focusin', e => this.scrolled ? null :
                // NOTE: `requestAnimationFrame` is needed in WebKit
                requestAnimationFrame(() => this.#scrollToAnchor(e.target)))
        })

        this.#mediaQueryListener = () => {
            if (!this.#view) return
            this.#replaceBackground(this.#view.docBackground, this.columnCount)
        }
        this.#mediaQuery.addEventListener('change', this.#mediaQueryListener)
        this.#visualViewportResizeListener = debounce(() => {
            this.commitTextPageAnchor()
            this.render('visual-viewport-resize')
        }, 100)
        globalThis.visualViewport?.addEventListener('resize', this.#visualViewportResizeListener)
    }
    #dispatchTextPageCommitInvalidated(receipt, reason, layoutGeneration) {
        const detail = Object.freeze({
            commitSequence: receipt.commitSequence,
            layoutGeneration,
            previousLayoutGeneration: receipt.layoutGeneration,
            reason,
            viewGeneration: receipt.viewGeneration,
        })
        this.dispatchEvent(new CustomEvent('text-page-commit-invalidated', { detail }))
    }
    #invalidateTextPageCommit(reason) {
        if (!textPageCommitInvalidationReasons.has(reason))
            throw new TypeError(`Unknown text-page commit invalidation reason: ${reason}`)
        const receipt = this.#activeTextPageCommitReceipt
        if (!receipt) return false
        this.#activeTextPageCommitReceipt = null
        this.#dispatchTextPageCommitInvalidated(receipt, reason, this.#layoutGeneration)
        return true
    }
    #advanceTextLayoutGeneration(reason) {
        if (!textPageCommitInvalidationReasons.has(reason))
            throw new TypeError(`Unknown text-page commit invalidation reason: ${reason}`)
        const receipt = this.#activeTextPageCommitReceipt
        if (receipt) this.#activeTextPageCommitReceipt = null
        const nextLayoutGeneration = this.#layoutGeneration + 1
        this.#layoutGeneration = nextLayoutGeneration
        if (receipt)
            this.#dispatchTextPageCommitInvalidated(receipt, reason, nextLayoutGeneration)
        return this.#layoutGeneration
    }
    attributeChangedCallback(name, oldValue, value) {
        if (oldValue === value) return
        this.commitTextPageAnchor()
        this.#advanceTextLayoutGeneration('attribute-change')
        switch (name) {
            case 'flow':
                this.#renderCurrentView()
                break
            case 'gap':
            case 'content-gap':
            case 'margin':
            case 'top-margin':
            case 'max-block-size':
            case 'bottom-margin':
            case 'max-column-count':
            case 'column-threshold':
                this.#top.style.setProperty('--_' + name, value)
                this.#renderCurrentView()
                break
            case 'max-inline-size':
                // needs explicit render as it doesn't necessarily resize
                this.#top.style.setProperty('--_' + name, value)
                this.#renderCurrentView()
                break
        }
    }
    open(book) {
        if (this.sections) {
            this.commitTextPageAnchor()
            this.#advanceTextLayoutGeneration('section-replaced')
            ++this.#navigationGeneration
            if (this.#view) this.#discardCandidateView(this.#view)
            else {
                this.#index = -1
                const loadedSectionIndex = this.#loadedSectionIndex
                this.#loadedSectionIndex = -1
                this.sections?.[loadedSectionIndex]?.unload?.()
            }
        }
        this.bookDir = book.dir
        this.sections = book.sections
        book.transformTarget?.addEventListener('data', ({ detail }) => {
            if (detail.type !== 'text/css') return
            const w = innerWidth
            const h = innerHeight
            detail.data = Promise.resolve(detail.data).then(data => data
                // unprefix as most of the props are (only) supported unprefixed
                .replace(/(?<=[{\s;])-epub-/gi, '')
                // replace vw and vh as they cause problems with layout
                .replace(/(\d*\.?\d+)vw/gi, (_, d) => parseFloat(d) * w / 100 + 'px')
                .replace(/(\d*\.?\d+)vh/gi, (_, d) => parseFloat(d) * h / 100 + 'px')
                // `page-break-*` unsupported in columns; replace with `column-break-*`
                .replace(/page-break-(after|before|inside)\s*:/gi, (_, x) =>
                    `-webkit-column-break-${x}:`)
                .replace(/break-(after|before|inside)\s*:\s*(avoid-)?page/gi, (_, x, y) =>
                    `break-${x}: ${y ?? ''}column`))
        })
    }
    #retireView(view) {
        this.#releaseRetiredView()
        view.destroy()
        this.#retiredView = view
        const retiredContainer = this.#container
        this.#container = this.#containers.find(container => container !== retiredContainer)
        this.#observer.unobserve(retiredContainer)
        this.#observer.observe(this.#container)
        retiredContainer.style.zIndex = '1'
        retiredContainer.style.pointerEvents = 'none'
        this.#container.style.zIndex = ''
        this.#container.style.visibility = 'hidden'
    }
    #releaseRetiredView() {
        this.#container.style.visibility = ''
        const retired = this.#retiredView
        if (!retired) return
        this.#retiredView = null
        retired.element.parentNode.style.zIndex = ''
        retired.element.parentNode.style.pointerEvents = ''
        retired.element.remove()
    }
    #createView() {
        this.#advanceTextLayoutGeneration('view-replaced')
        this.#userScrollPending = false
        if (this.#view) {
            if (this.#view.committed) this.#retireView(this.#view)
            else {
                this.#view.destroy()
                this.#view.element.remove()
            }
        }
        ++this.#viewGeneration
        const view = new View({
            container: this,
            onBeforeExpand: () => {
                if (this.#destroyed || view !== this.#view) return false
                const layoutGeneration = this.#advanceTextLayoutGeneration('view-expansion')
                return !this.#destroyed && view === this.#view &&
                    layoutGeneration === this.#layoutGeneration
            },
            // Navic: a late image must not pull the page back to where the user just scrolled from.
            // Renders (a turned screen, a setting) still restore the anchor themselves.
            // The scroll is then reported wherever it ends, as the chapter's length changed.
            onExpand: () => this.#userScrollPending
                ? this.#anchoredPosition = null : this.#scrollToAnchor(this.#anchor),
        })
        this.#view = view
        this.#container.append(view.element)
        return view
    }
    #discardCandidateView(view) {
        if (view !== this.#view) return
        this.#advanceTextLayoutGeneration('view-discarded')
        ++this.#viewGeneration
        view.destroy()
        view.element.remove()
        this.#releaseRetiredView()
        this.#view = null
        this.#index = -1
        const loadedSectionIndex = this.#loadedSectionIndex
        this.#loadedSectionIndex = -1
        this.sections?.[loadedSectionIndex]?.unload?.()
    }
    #replaceBackground(background, columnCount) {
        const doc = this.#view?.document
        if (!doc) return
        const root = doc?.documentElement?.nodeType === 1 ? doc.documentElement : documentStyleRoot(doc)
        if (!root || !doc.defaultView) return
        const htmlStyle = doc.defaultView.getComputedStyle(root)
        const themeBgColor = htmlStyle.getPropertyValue('--theme-bg-color')
        if (background && themeBgColor) {
            const parsedBackground = background.split(/\s(?=(?:url|rgb|hsl|#[0-9a-fA-F]{3,6}))/)
            parsedBackground[0] = themeBgColor
            background = parsedBackground.join(' ')
        }
        if (/cover.*fixed|fixed.*cover/.test(background)) {
            background = background.replace('cover', 'auto 100%').replace('fixed', '')
        }
        this.#background.innerHTML = ''
        this.#background.style.display = 'grid'
        this.#background.style.gridTemplateColumns = `repeat(${columnCount}, 1fr)`
        for (let i = 0; i < columnCount; i++) {
            const column = document.createElement('div')
            column.style.background = background
            column.style.width = '100%'
            column.style.height = '100%'
            this.#background.appendChild(column)
        }
    }
    #currentContainerLayoutSignature() {
        const hostRect = this.getBoundingClientRect()
        const containerRect = this.#container.getBoundingClientRect()
        const viewport = visibleViewport(hostRect, this.hasAttribute('detached-viewport'))
        const rounded = value => Math.round(value * 1000) / 1000
        return JSON.stringify([
            rounded(hostRect.width),
            rounded(hostRect.height),
            rounded(containerRect.width),
            rounded(containerRect.height),
            rounded(viewport.visualWidth),
            rounded(viewport.visualHeight),
        ])
    }
    #recordContainerLayoutSignature() {
        this.#containerLayoutSignature = this.#currentContainerLayoutSignature()
    }
    #handleContainerResize() {
        const nextSignature = this.#currentContainerLayoutSignature()
        if (nextSignature === this.#containerLayoutSignature) return
        if (!this.#view) {
            this.#containerLayoutSignature = nextSignature
            return
        }
        this.render('container-resize')
    }
    #applyVisibleViewport() {
        const rect = this.getBoundingClientRect()
        const viewport = visibleViewport(rect, this.hasAttribute('detached-viewport'))
        this.#top.style.width = `${viewport.width}px`
        this.#top.style.height = `${viewport.height}px`
        console.info(
            `[FoliatePaginator] layout rect=${viewport.rectWidth}x${viewport.rectHeight} ` +
            `visualViewport=${viewport.visualWidth}x${viewport.visualHeight} ` +
            `dpr=${viewport.devicePixelRatio} top=${viewport.width}x${viewport.height} ` +
            `flow=${this.getAttribute('flow') || 'paginated'}`
        )
        return viewport
    }
    #beforeRender({ vertical, rtl, background }) {
        this.#vertical = vertical
        this.#rtl = rtl
        this.#top.classList.toggle('vertical', vertical)

        this.#applyVisibleViewport()
        const { width, height } = this.#container.getBoundingClientRect()
        const size = vertical ? height : width

        const style = getComputedStyle(this.#top)
        const maxInlineSize = parseFloat(style.getPropertyValue('--_max-inline-size'))
        const columnThreshold = parseFloat(style.getPropertyValue('--_column-threshold')) || maxInlineSize
        const maxColumnCount = parseInt(style.getPropertyValue('--_max-column-count-spread'))
        const topMargin = parseFloat(style.getPropertyValue('--_top-margin'))
        const bottomMargin = parseFloat(style.getPropertyValue('--_bottom-margin'))
        const margin = Number.isFinite(topMargin)
            ? topMargin
            : parseFloat(style.getPropertyValue('--_margin'))
        this.#margin = margin

        const outerGap = parseFloat(style.getPropertyValue('--_gap')) / 100
        const contentGap = parseFloat(style.getPropertyValue('--_content-gap')) / 100
        const g = Number.isFinite(contentGap) ? contentGap : outerGap
        // The gap will be a percentage of the #container, not the whole view.
        // This means the outer padding will be bigger than the column gap. Let
        // `a` be the gap percentage. The actual percentage for the column gap
        // will be (1 - a) * a. Let us call this `b`.
        //
        // To make them the same, we start by shrinking the outer padding
        // setting to `b`, but keep the column gap setting the same at `a`. Then
        // the actual size for the column gap will be (1 - b) * a. Repeating the
        // process again and again, we get the sequence
        //     x₁ = (1 - b) * a
        //     x₂ = (1 - x₁) * a
        //     ...
        // which converges to x = (1 - x) * a. Solving for x, x = a / (1 + a).
        // So to make the spacing even, we must shrink the outer padding with
        //     f(x) = x / (1 + x).
        // But we want to keep the outer padding, and make the inner gap bigger.
        // So we apply the inverse, f⁻¹ = -x / (x - 1) to the column gap.
        const gap = -g / (g - 1) * size

        const flow = this.getAttribute('flow')
        if (flow === 'scrolled') {
            // FIXME: vertical-rl only, not -lr
            this.setAttribute('dir', vertical ? 'rtl' : 'ltr')
            this.#top.style.padding = '0'
            const columnWidth = maxInlineSize

            this.heads = null
            this.feet = null
            this.#header.replaceChildren()
            this.#footer.replaceChildren()

            return { flow, margin, gap, columnWidth }
        }

        const divisor = maxColumnCount === 0
            ? Math.min(2, Math.ceil(size / columnThreshold))
            : maxColumnCount
        const columnWidth = vertical ? (size / divisor - margin) : (size / divisor - gap)
        this.setAttribute('dir', rtl ? 'rtl' : 'ltr')

        // set background to `doc` background
        // this is needed because the iframe does not fill the whole element
        this.columnCount = divisor
        this.#replaceBackground(background, this.columnCount)

        const marginalDivisor = vertical
            ? Math.min(2, Math.ceil(width / columnThreshold))
            : divisor
        const marginalStyle = {
            gridTemplateColumns: `repeat(${marginalDivisor}, 1fr)`,
            gap: `${gap}px`,
            direction: this.bookDir === 'rtl' ? 'rtl' : 'ltr',
        }
        Object.assign(this.#header.style, marginalStyle)
        Object.assign(this.#footer.style, marginalStyle)
        const heads = makeMarginals(marginalDivisor, 'head')
        const feet = makeMarginals(marginalDivisor, 'foot')
        this.heads = heads.map(el => el.children[0])
        this.feet = feet.map(el => el.children[0])
        this.#header.replaceChildren(...heads)
        this.#footer.replaceChildren(...feet)

        return { height, width, margin, gap, columnWidth }
    }
    #renderCurrentView() {
        const view = this.#view
        if (!view) return false
        view.render(this.#beforeRender({
            vertical: this.#vertical,
            rtl: this.#rtl,
        }))
        if (view.committed && view === this.#view) this.#scrollToAnchor(this.#anchor)
        this.#recordContainerLayoutSignature()
        return view === this.#view
    }
    render(reason = 'explicit-render') {
        if (!this.#view) return false
        const invalidationReason = reason === 'container-resize'
            || reason === 'visual-viewport-resize'
            ? reason
            : 'explicit-render'
        this.#advanceTextLayoutGeneration(invalidationReason)
        return this.#renderCurrentView()
    }
    get scrolled() {
        return this.getAttribute('flow') === 'scrolled'
    }
    get scrollProp() {
        const { scrolled } = this
        return this.#vertical ? (scrolled ? 'scrollLeft' : 'scrollTop')
            : scrolled ? 'scrollTop' : 'scrollLeft'
    }
    get sideProp() {
        const { scrolled } = this
        return this.#vertical ? (scrolled ? 'width' : 'height')
            : scrolled ? 'height' : 'width'
    }
    get size() {
        return this.#container.getBoundingClientRect()[this.sideProp]
    }
    get viewSize() {
        return this.#view.element.getBoundingClientRect()[this.sideProp]
    }
    get start() {
        return Math.abs(this.#container[this.scrollProp])
    }
    get end() {
        return this.start + this.size
    }
    get page() {
        return Math.floor(((this.start + this.end) / 2) / this.size)
    }
    get pages() {
        return Math.round(this.viewSize / this.size)
    }
    exactTextPagePosition() {
        if (this.#destroyed || this.scrolled || !this.#view?.committed) return null
        const pageIndex = this.page - 1
        const pageCount = this.pages - 2
        if (!Number.isInteger(pageIndex) || !Number.isInteger(pageCount) ||
            pageIndex < 0 || pageCount <= 0 || pageIndex >= pageCount) return null
        return Object.freeze({
            index: this.#index,
            pageIndex: this.page - 1,
            pageCount: this.pages - 2,
        })
    }
    // this is the current position of the container
    get containerPosition() {
        return this.#container[this.scrollProp]
    }

    // this is the new position of the containr
    set containerPosition(newVal) {
        this.#invalidateTextPageCommit('position-moved')
        this.#container[this.scrollProp] = newVal
    }

    scrollBy(dx, dy) {
        const delta = this.#vertical ? dy : dx
        const [offset, a, b] = this.#scrollBounds
        const rtl = this.#rtl
        const min = rtl ? offset - b : offset - a
        const max = rtl ? offset + a : offset + b
        this.containerPosition = Math.max(min, Math.min(max,
            this.containerPosition + delta))
    }

    snap(vx, vy) {
        const velocity = this.#vertical ? vy : vx
        const [offset, a, b] = this.#scrollBounds
        const { start, end, pages, size } = this
        const min = Math.abs(offset) - a
        const max = Math.abs(offset) + b
        const d = velocity * (this.#rtl ? -size : size)
        const page = Math.floor(
            Math.max(min, Math.min(max, (start + end) / 2
                + (isNaN(d) ? 0 : d))) / size)

        this.#scrollToPage(page, 'snap').then(() => {
            const dir = page <= 0 ? -1 : page >= pages - 1 ? 1 : null
            if (dir) return this.#goTo({
                index: this.#adjacentIndex(dir),
                anchor: dir < 0 ? () => 1 : () => 0,
            })
        })
    }
    #onTouchStart(e) {
        const touch = e.changedTouches[0]
        this.#touchState = {
            x: touch?.screenX, y: touch?.screenY,
            t: e.timeStamp,
            vx: 0, xy: 0,
        }
    }
    #onTouchMove(e) {
        const state = this.#touchState
        if (state.pinched) return
        state.pinched = globalThis.visualViewport.scale > 1
        if (this.scrolled || state.pinched) return
        if (e.touches.length > 1) {
            if (this.#touchScrolled) e.preventDefault()
            return
        }
        const doc = this.#view?.document
        const selection = doc?.getSelection()
        if (selection && selection.rangeCount > 0 && !selection.isCollapsed) {
            return
        }
        e.preventDefault()
        const touch = e.changedTouches[0]
        const x = touch.screenX, y = touch.screenY
        const dx = state.x - x, dy = state.y - y
        const dt = e.timeStamp - state.t
        state.x = x
        state.y = y
        state.t = e.timeStamp
        state.vx = dx / dt
        state.vy = dy / dt
        this.#touchScrolled = true
        if (Math.abs(dx) >= Math.abs(dy)) {
            this.scrollBy(dx, 0)
        } else if (Math.abs(dy) > Math.abs(dx)) {
            this.scrollBy(0, dy)
        }
    }
    #onTouchEnd() {
        this.#touchScrolled = false
        if (this.scrolled) return

        // XXX: Firefox seems to report scale as 1... sometimes...?
        // at this point I'm basically throwing `requestAnimationFrame` at
        // anything that doesn't work
        requestAnimationFrame(() => {
            if (globalThis.visualViewport.scale === 1)
                this.snap(this.#touchState.vx, this.#touchState.vy)
        })
    }
    // allows one to process rects as if they were LTR and horizontal
    #getRectMapper() {
        if (this.scrolled) {
            const size = this.viewSize
            const margin = this.#margin
            return this.#vertical
                ? ({ left, right }) =>
                    ({ left: size - right - margin, right: size - left - margin })
                : ({ top, bottom }) => ({ left: top + margin, right: bottom + margin })
        }
        const pxSize = this.pages * this.size
        return this.#rtl
            ? ({ left, right }) =>
                ({ left: pxSize - right, right: pxSize - left })
            : this.#vertical
                ? ({ top, bottom }) => ({ left: top, right: bottom })
                : f => f
    }
    async #scrollToRect(rect, reason) {
        if (this.scrolled) {
            const offset = this.#getRectMapper()(rect).left - this.#margin
            return this.#scrollTo(offset, reason)
        }
        const offset = this.#getRectMapper()(rect).left
        return this.#scrollToPage(Math.floor(offset / this.size) + (this.#rtl ? -1 : 1), reason)
    }
    async #scrollTo(offset, reason, smooth) {
        this.#invalidateTextPageCommit('position-moved')
        const { size } = this
        if (this.containerPosition === offset) {
            this.#scrollBounds = [offset, this.atStart ? 0 : size, this.atEnd ? 0 : size]
            this.#afterScroll(reason)
            return
        }
        // FIXME: vertical-rl only, not -lr
        if (this.scrolled && this.#vertical) offset = -offset
        if ((reason === 'snap' || smooth) && this.hasAttribute('animated')) return animate(
            this.containerPosition, offset, 300, easeOutQuad,
            x => this.containerPosition = x,
        ).then(() => {
            this.#scrollBounds = [offset, this.atStart ? 0 : size, this.atEnd ? 0 : size]
            this.#afterScroll(reason)
        })
        else {
            this.containerPosition = offset
            this.#scrollBounds = [offset, this.atStart ? 0 : size, this.atEnd ? 0 : size]
            this.#afterScroll(reason)
        }
    }
    async #scrollToPage(page, reason, smooth) {
        const offset = this.size * (this.#rtl ? -page : page)
        return this.#scrollTo(offset, reason, smooth)
    }
    async scrollToAnchor(anchor, select) {
        return this.#scrollToAnchor(anchor, select ? 'selection' : 'navigation')
    }
    // Navic #51: the next relayout restores this range (the live Whispersync word), not the
    // first visible text. Only sets the anchor; the relayout's render scrolls to it.
    anchorRelayoutToRange(range) {
        if (!this.#view?.committed || !range?.startContainer?.isConnected ||
            range.startContainer.ownerDocument !== this.#view.document) return false
        this.#anchor = range
        return true
    }
    // Navic: the text on screen now. The app hears of a move up to half a second later. While a scroll
    // of the user's is unreported it is measured, else it is the last place reached.
    currentVisibleRange() {
        if (!this.#view?.committed) return null
        const range = this.#userScrollPending ? this.#getVisibleRange() : this.#lastVisibleRange
        return range?.startContainer?.ownerDocument === this.#view.document ? range : null
    }
    commitTextPageAnchor() {
        if (!Number.isInteger(Number(this.#anchor?.textPageIndex))) return false
        const range = this.#lastVisibleRange
        if (!range?.startContainer?.isConnected) return false
        this.#anchor = range
        return true
    }
    async #scrollToAnchor(anchor, reason = 'anchor') {
        this.#invalidateTextPageCommit('position-moved')
        this.#anchor = anchor
        const exactTextPageIndex = Number(anchor?.textPageIndex)
        if (anchor?.textPageIndex != null) {
            if (!Number.isInteger(exactTextPageIndex) || exactTextPageIndex < 0) return
            await this.#scrollToPage(exactTextPageIndex + 1, reason)
            return
        }
        const rect = anchorClientRect(navicPlateAnchor(anchor) ?? anchor)
        // if anchor is an element or a range
        if (rect !== undefined) {
            if (!rect) return
            await this.#scrollToRect(rect, reason)
            return
        }
        // if anchor is a fraction
        if (this.scrolled) {
            await this.#scrollTo(anchor * this.viewSize, reason)
            return
        }
        const { pages } = this
        if (!pages) return
        const textPages = pages - 2
        const newPage = Math.round(anchor * (textPages - 1))
        await this.#scrollToPage(newPage + 1, reason)
    }
    #getVisibleRange() {
        if (this.scrolled) return getVisibleRange(this.#view.document,
            this.start + this.#margin, this.end - this.#margin, this.#getRectMapper())
        const size = this.#rtl ? -this.size : this.size
        return getVisibleRange(this.#view.document,
            this.start - size, this.end - size, this.#getRectMapper())
    }
    #normalizedVisibleText() {
        try {
            const range = this.#getVisibleRange()
            if (!range?.startContainer?.isConnected ||
                !range?.endContainer?.isConnected) return null
            return String(range.toString())
                .normalize('NFKC')
                .replace(/\s+/gu, ' ')
                .trim()
        } catch {
            return null
        }
    }
    #rememberTextPageVisibleContent(receipt) {
        const normalized = this.#normalizedVisibleText()
        if (normalized == null) return false
        this.#textPageVisibleContent.set(receipt, normalized)
        return true
    }
    #afterScroll(reason) {
        if (!this.#view?.committed) return
        this.#userScrollPending = false
        const range = this.#getVisibleRange()
        this.#lastVisibleRange = range
        // don't set new anchor if relocation was to scroll to anchor
        if (reason !== 'selection' && reason !== 'navigation' && reason !== 'anchor' &&
            !String(reason || '').startsWith('page-turn')) {
            this.#anchor = range
            this.#anchoredPosition = null
        } else this.#anchoredPosition = this.containerPosition

        const index = this.#index
        const detail = { reason, range, index }
        if (this.scrolled) detail.fraction = this.start / this.viewSize
        else if (this.pages > 0) {
            const { page, pages } = this
            this.#header.style.visibility = page > 1 ? 'visible' : 'hidden'
            detail.fraction = (page - 1) / (pages - 2)
            detail.size = 1 / (pages - 2)
        }
        this.dispatchEvent(new CustomEvent('relocate', { detail }))
    }
    async #display(promise) {
        const { index, src, anchor, generation, onLoad, onCancel, select } = await promise
        if (this.#destroyed || generation !== this.#navigationGeneration) {
            onCancel?.()
            return false
        }
        if (!src && onCancel) {
            onCancel()
            return false
        }
        const hasFocus = this.#view?.document?.hasFocus()
        if (src) {
            const view = this.#createView()
            const afterLoad = doc => {
                if (doc.head) {
                    const $styleBefore = doc.createElement('style')
                    doc.head.prepend($styleBefore)
                    const $style = doc.createElement('style')
                    doc.head.append($style)
                    this.#styleMap.set(doc, [$styleBefore, $style])
                }
            }
            const beforeRender = this.#beforeRender.bind(this)
            let loaded
            try {
                loaded = await view.load(src, afterLoad, beforeRender)
            } catch (error) {
                onCancel?.()
                this.#discardCandidateView(view)
                throw error
            }
            if (!loaded || this.#destroyed ||
                generation !== this.#navigationGeneration || view !== this.#view) {
                onCancel?.()
                this.#discardCandidateView(view)
                return false
            }
            this.#advanceTextLayoutGeneration('section-committed')
            this.#index = index
            view.markCommitted()
            onLoad?.({ doc: view.document, index })
            if (this.#destroyed || generation !== this.#navigationGeneration ||
                view !== this.#view) return false
            logPaginatorContentLayout(index, view, this.#container, this.getAttribute('flow') || 'paginated')
            this.dispatchEvent(new CustomEvent('create-overlayer', {
                detail: {
                    doc: view.document, index,
                    attach: overlayer => view.overlayer = overlayer,
                },
            }))
            if (this.#destroyed || generation !== this.#navigationGeneration ||
                view !== this.#view) return false
            this.setStyles(this.#styles)
        }
        if (this.#destroyed || generation !== this.#navigationGeneration ||
            index !== this.#index || !this.#view?.committed) return false
        await this.scrollToAnchor((typeof anchor === 'function'
            ? anchor(this.#view.document) : anchor) ?? 0, select)
        if (this.#destroyed || generation !== this.#navigationGeneration ||
            index !== this.#index || !this.#view?.committed) return false
        this.#releaseRetiredView()
        if (hasFocus) this.focusView()
        return true
    }
    #canGoToIndex(index) {
        return index >= 0 && index <= this.sections.length - 1
    }
    async #goTo({ index, anchor, select },
        generation = ++this.#navigationGeneration) {
        if (this.#destroyed || generation !== this.#navigationGeneration) return false
        if (index === this.#index && this.#view?.committed)
            return await this.#display({ index, anchor, generation, select })
        else {
            const targetSection = this.sections[index]
            let ownsTargetSection = true
            const onLoad = detail => {
                if (!ownsTargetSection) return
                ownsTargetSection = false
                const loadedSectionIndex = this.#loadedSectionIndex
                this.#loadedSectionIndex = index
                this.sections[loadedSectionIndex]?.unload?.()
                this.dispatchEvent(new CustomEvent('load', { detail }))
            }
            const onCancel = () => {
                if (!ownsTargetSection) return
                ownsTargetSection = false
                targetSection?.unload?.()
            }
            return await this.#display(Promise.resolve()
                .then(() => targetSection.load())
                .then(src => ({
                    index, src, anchor, generation, onLoad, onCancel, select,
                }))
                .catch(e => {
                    onCancel()
                    console.warn(e)
                    console.warn(new Error(`Failed to load section ${index}`))
                    throw e
                }))
        }
    }
    async goTo(target) {
        if (this.#locked) return false
        const generation = ++this.#navigationGeneration
        const resolved = await target
        if (this.#canGoToIndex(resolved.index)) return this.#goTo(resolved, generation)
        return false
    }
    async #acquireExactNavigationLock() {
        const deadline = performance.now() + exactNavigationUnlockTimeoutMs
        while (!this.#destroyed && this.#locked && performance.now() < deadline)
            await wait(exactNavigationUnlockPollMs)
        if (this.#destroyed) return false
        if (this.#locked)
            throw new Error('Exact page navigation timed out waiting for paginator unlock')
        this.#locked = true
        return true
    }
    #interruptedTextPageCommit({
        requestedIndex,
        requestedPageIndex,
        navigationGeneration,
        sections,
        section,
        view,
        viewGeneration,
        layoutGeneration,
    }) {
        const result = (status, reason) => frozenTextPageCommitResult({
            status,
            requestedIndex,
            requestedPageIndex,
            reason,
        })
        if (this.#destroyed) return result('cancelled', 'paginator-destroyed')
        if (this.sections !== sections || sections?.[requestedIndex] !== section)
            return result('cancelled', 'section-replaced')
        if (navigationGeneration !== this.#navigationGeneration)
            return result('cancelled', 'navigation-superseded')
        if (this.scrolled) return result('unsupported', 'unsupported-flow')
        if (view && (view !== this.#view || viewGeneration !== this.#viewGeneration || !view.committed))
            return result('invalidated', 'layout-invalidated')
        if (layoutGeneration != null && layoutGeneration !== this.#layoutGeneration)
            return result('invalidated', 'layout-invalidated')
        return null
    }
    async commitRenderedDestination(index, pageIndex, reason = 'navigation') {
        return this.commitTextPage(index, pageIndex, reason)
    }
    validateRenderedDestinationCommit(receipt) {
        return this.validateTextPageCommit(receipt)
    }
    async commitTextPage(index, pageIndex, reason = 'navigation') {
        if (!Number.isInteger(index) || index < 0 ||
            !Number.isInteger(pageIndex) || pageIndex < 0)
            throw new TypeError('Text-page section and page coordinates must be non-negative integers')
        if (this.scrolled) return frozenTextPageCommitResult({
            status: 'unsupported',
            requestedIndex: index,
            requestedPageIndex: pageIndex,
            reason: 'unsupported-flow',
        })
        if (!await this.#acquireExactNavigationLock()) return frozenTextPageCommitResult({
            status: 'cancelled',
            requestedIndex: index,
            requestedPageIndex: pageIndex,
            reason: 'paginator-destroyed',
        })

        const sections = this.sections
        const section = sections?.[index]
        const navigationGeneration = ++this.#navigationGeneration
        const ownership = (extra = {}) => this.#interruptedTextPageCommit({
            requestedIndex: index,
            requestedPageIndex: pageIndex,
            navigationGeneration,
            sections,
            section,
            ...extra,
        })
        try {
            if (this.scrolled) return frozenTextPageCommitResult({
                status: 'unsupported',
                requestedIndex: index,
                requestedPageIndex: pageIndex,
                reason: 'unsupported-flow',
            })
            if (!section) return frozenTextPageCommitResult({
                status: 'cancelled',
                requestedIndex: index,
                requestedPageIndex: pageIndex,
                reason: 'section-replaced',
            })

            let loaded = true
            if (index !== this.#index || !this.#view?.committed)
                loaded = await this.#goTo({ index, anchor: 0 }, navigationGeneration)
            if (!loaded) return ownership()
                ?? frozenTextPageCommitResult({
                    status: 'cancelled',
                    requestedIndex: index,
                    requestedPageIndex: pageIndex,
                    reason: 'navigation-superseded',
                })

            const view = this.#view
            const viewGeneration = this.#viewGeneration
            let interrupted = ownership({ view, viewGeneration })
            if (interrupted) return interrupted

            view.expand()
            this.#recordContainerLayoutSignature()
            const fontLayoutGeneration = this.#layoutGeneration
            await view.document?.fonts?.ready
            interrupted = ownership({
                view,
                viewGeneration,
                layoutGeneration: fontLayoutGeneration,
            })
            if (interrupted) return interrupted

            this.#renderCurrentView()
            await Promise.resolve()
            interrupted = ownership({ view, viewGeneration })
            if (interrupted) return interrupted
            const layoutGeneration = this.#layoutGeneration
            const measuredPageCount = this.pages - 2
            const actualTargetPageIndex = measuredPageCount > 0
                ? Math.min(pageIndex, measuredPageCount - 1)
                : pageIndex
            const actualTargetAnchor = Object.freeze({
                textPageIndex: actualTargetPageIndex,
            })
            await this.#scrollToAnchor(actualTargetAnchor, reason)
            interrupted = ownership({ view, viewGeneration, layoutGeneration })
            if (interrupted) return interrupted

            const position = this.exactTextPagePosition()
            if (!position) return frozenTextPageCommitResult({
                status: 'invalidated',
                requestedIndex: index,
                requestedPageIndex: pageIndex,
                reason: 'layout-invalidated',
            })
            const receipt = Object.freeze({
                layoutGeneration,
                viewGeneration,
                commitSequence: ++this.#commitSequence,
                flow: 'paginated',
                index: position.index,
                pageIndex: position.pageIndex,
                pageCount: position.pageCount,
            })
            this.#activeTextPageCommitReceipt = receipt
            this.#rememberTextPageVisibleContent(receipt)
            const committed = position.index === index && position.pageIndex === pageIndex
            return frozenTextPageCommitResult({
                status: committed ? 'committed' : 'mismatch',
                requestedIndex: index,
                requestedPageIndex: pageIndex,
                position,
                receipt,
                reason: committed ? 'exact-position' : 'coordinate-mismatch',
            })
        } finally {
            this.#locked = false
        }
    }
    validateTextPageCommit(receipt) {
        if (!receipt || this.#destroyed || this.scrolled ||
            receipt !== this.#activeTextPageCommitReceipt)
            return false
        if (receipt.layoutGeneration !== this.#layoutGeneration ||
            receipt.viewGeneration !== this.#viewGeneration ||
            receipt.commitSequence !== this.#commitSequence ||
            receipt.flow !== 'paginated' ||
            receipt.index !== this.#index ||
            !this.#view?.committed) return false
        const position = this.exactTextPagePosition()
        return position?.index === receipt.index &&
            position.pageIndex === receipt.pageIndex &&
            position.pageCount === receipt.pageCount
    }
    validateTextPageVisibleContent(receipt) {
        if (!this.validateTextPageCommit(receipt) ||
            !this.#textPageVisibleContent.has(receipt)) return false
        const current = this.#normalizedVisibleText()
        return current != null && current === this.#textPageVisibleContent.get(receipt)
    }
    async goToTextPage(index, pageIndex, reason = 'navigation') {
        const result = await this.commitTextPage(index, pageIndex, reason)
        return result.status === 'committed'
    }
    // Receipt for the text page already on screen, without navigating. Plain relocations
    // (open, next/prev, TOC) settle without commitTextPage; this binds them to the same
    // generation-scoped receipt, which any later move, layout or view change invalidates.
    // Returns the still-valid active receipt unchanged so an exact commit is never displaced.
    commitCurrentTextPage() {
        if (this.#locked) return null
        const active = this.#activeTextPageCommitReceipt
        if (active && this.validateTextPageCommit(active)) return active
        const position = this.exactTextPagePosition()
        if (!position) return null
        const current = Object.freeze({
            layoutGeneration: this.#layoutGeneration,
            viewGeneration: this.#viewGeneration,
            commitSequence: ++this.#commitSequence,
            flow: 'paginated',
            index: position.index,
            pageIndex: position.pageIndex,
            pageCount: position.pageCount,
        })
        this.#activeTextPageCommitReceipt = current
        this.#rememberTextPageVisibleContent(current)
        return current
    }
    #scrollPrev(distance) {
        if (!this.#view) return true
        if (this.scrolled) {
            if (this.start > 0) return this.#scrollTo(
                Math.max(0, this.start - (distance ?? this.size)), null, true)
            return !this.atStart
        }
        if (this.atStart) return
        const page = this.page - 1
        return this.#scrollToPage(page, 'page', true).then(() => page <= 0)
    }
    #scrollNext(distance) {
        if (!this.#view) return true
        if (this.scrolled) {
            if (this.viewSize - this.end > 2) return this.#scrollTo(
                Math.min(this.viewSize, distance ? this.start + distance : this.end), null, true)
            return !this.atEnd
        }
        if (this.atEnd) return
        const page = this.page + 1
        const pages = this.pages
        return this.#scrollToPage(page, 'page', true).then(() => page >= pages - 1)
    }
    get atStart() {
        return this.#adjacentIndex(-1) == null && this.page <= 1
    }
    get atEnd() {
        return this.#adjacentIndex(1) == null && this.page >= this.pages - 2
    }
    #adjacentIndex(dir) {
        for (let index = this.#index + dir; this.#canGoToIndex(index); index += dir)
            if (this.sections[index]?.linear !== 'no') return index
    }
    async #turnPage(dir, distance) {
        if (this.#locked || (this.#view && !this.#view.committed) ||
            (!this.#view && dir < 0)) return false
        this.#locked = true
        const generation = ++this.#navigationGeneration
        try {
            const prev = dir === -1
            const shouldGo = await (prev ? this.#scrollPrev(distance) : this.#scrollNext(distance))
            if (shouldGo) {
                const committed = await this.#goTo({
                    index: this.#adjacentIndex(dir),
                    anchor: prev ? () => 1 : () => 0,
                }, generation)
                if (!committed) return false
            }
            if (shouldGo || !this.hasAttribute('animated')) await wait(100)
            if (this.#destroyed || generation !== this.#navigationGeneration) return false
            return true
        } finally {
            this.#locked = false
        }
    }
    async prev(distance) {
        return await this.#turnPage(-1, distance)
    }
    async next(distance) {
        return await this.#turnPage(1, distance)
    }
    prevSection() {
        return this.goTo({ index: this.#adjacentIndex(-1) })
    }
    nextSection() {
        return this.goTo({ index: this.#adjacentIndex(1) })
    }
    firstSection() {
        const index = this.sections.findIndex(section => section.linear !== 'no')
        return this.goTo({ index })
    }
    lastSection() {
        const index = this.sections.findLastIndex(section => section.linear !== 'no')
        return this.goTo({ index })
    }
    getContents() {
        if (this.#view?.committed) return [{
            index: this.#index,
            overlayer: this.#view.overlayer,
            doc: this.#view.document,
        }]
        return []
    }
    setStyles(styles) {
        const styleText = value => value == null ? '' : String(value)
        const nextStyles = Array.isArray(styles)
            ? [styleText(styles[0]), styleText(styles[1])]
            : ['', styleText(styles)]
        const view = this.#view
        const $$styles = this.#styleMap.get(view?.document)
        const appliedStyles = $$styles
            ? [$$styles[0].textContent, $$styles[1].textContent]
            : Array.isArray(this.#styles)
                ? [styleText(this.#styles[0]), styleText(this.#styles[1])]
                : ['', styleText(this.#styles)]
        if (nextStyles[0] === appliedStyles[0] && nextStyles[1] === appliedStyles[1]) {
            this.#styles = styles
            return false
        }

        this.commitTextPageAnchor()
        this.#advanceTextLayoutGeneration('style-change')
        this.#styles = styles
        if (!$$styles) return true
        const [$beforeStyle, $style] = $$styles
        $beforeStyle.textContent = nextStyles[0]
        $style.textContent = nextStyles[1]

        // NOTE: needs `requestAnimationFrame` in Chromium
        requestAnimationFrame(() => {
            if (view !== this.#view) return
            this.#replaceBackground(view.docBackground, this.columnCount)
        })

        // needed because the resize observer doesn't work in Firefox
        view?.document?.fonts?.ready?.then(() => view.expand())
        return true
    }
    focusView() {
        this.#view.document.defaultView.focus()
    }
    destroy() {
        if (this.#destroyed) return
        this.#advanceTextLayoutGeneration('paginator-destroyed')
        ++this.#viewGeneration
        this.#destroyed = true
        ++this.#navigationGeneration
        this.#observer.disconnect()
        if (this.#visualViewportResizeListener) {
            globalThis.visualViewport?.removeEventListener('resize', this.#visualViewportResizeListener)
        }
        this.#view?.destroy()
        this.#view = null
        this.#releaseRetiredView()
        this.#index = -1
        const loadedSectionIndex = this.#loadedSectionIndex
        this.#loadedSectionIndex = -1
        this.sections?.[loadedSectionIndex]?.unload?.()
        this.#mediaQuery.removeEventListener('change', this.#mediaQueryListener)
    }
}

customElements.define('foliate-paginator', Paginator)
