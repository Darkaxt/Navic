const parseViewport = str => str
    ?.split(/[,;\s]/) // NOTE: technically, only the comma is valid
    ?.filter(x => x)
    ?.map(x => x.split('=').map(x => x.trim()))

const toViewport = viewport => {
    if (typeof viewport === 'string') {
        const parsed = parseViewport(viewport)
        return parsed ? Object.fromEntries(parsed) : null
    }
    return viewport
}

const getViewport = async (doc, viewport) => {
    // use `viewBox` for SVG
    if (doc.documentElement.localName === 'svg') {
        const [, , width, height] = doc.documentElement
            .getAttribute('viewBox')?.split(/\s/) ?? []
        return { width, height }
    }

    // get `viewport` `meta` element
    const meta = parseViewport(doc.querySelector('meta[name="viewport"]')
        ?.getAttribute('content'))
    if (meta) return Object.fromEntries(meta)

    // fallback to book's viewport
    const defaultViewport = toViewport(viewport)
    if (defaultViewport) return defaultViewport

    // if no viewport (possibly with image directly in spine), get image size
    const img = doc.querySelector('img')
    if (img) {
        if ((!img.naturalWidth || !img.naturalHeight) && typeof img.decode === 'function') {
            try {
                await img.decode()
            } catch (error) {
                console.warn('[FoliateFXL] image decode before viewport measurement failed', error)
            }
        }
        return { width: img.naturalWidth, height: img.naturalHeight }
    }

    // just show *something*, i guess...
    console.warn(new Error('Missing viewport properties'))
    return { width: 1000, height: 2000 }
}

const normalizeFrameSize = (size, fallback = 1000) => {
    const value = parseFloat(size)
    if (Number.isFinite(value) && value > 0) return value
    const fallbackValue = parseFloat(fallback)
    return Number.isFinite(fallbackValue) && fallbackValue > 0 ? fallbackValue : 1000
}

const normalizedFitWidthRatio = (value, fallback = 1) => {
    const ratio = parseFloat(value)
    if (Number.isFinite(ratio) && ratio > 0 && ratio <= 1) return ratio
    return fallback
}

const normalizedPageGap = value => {
    const gap = parseFloat(value)
    if (Number.isFinite(gap) && gap >= 0 && gap <= 512) return gap
    return 0
}

const hostStyles = `:host {
    width: 100%;
    height: 100%;
    display: flex;
    justify-content: center;
    align-items: flex-start;
    overflow: auto;
}`

const applyShadowStyles = root => {
    if ('adoptedStyleSheets' in root && typeof CSSStyleSheet !== 'undefined') {
        const sheet = new CSSStyleSheet()
        sheet.replaceSync(hostStyles)
        root.adoptedStyleSheets = [sheet]
    } else {
        const style = document.createElement('style')
        style.textContent = hostStyles
        root.append(style)
    }
}

const visibleViewport = rect => {
    const visualViewport = globalThis.visualViewport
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

export class FixedLayout extends HTMLElement {
    static observedAttributes = ['zoom', 'page-gap', 'crop-borders']
    #root = this.attachShadow({ mode: 'closed' })
    #observer = new ResizeObserver(() => this.#render())
    #spreads
    #index = -1
    defaultViewport
    spread
    #portrait = false
    #left
    #right
    #center
    #side
    // The side asked for: it names the page while its spread is still loading.
    #askedSide
    // Counts the spreads asked for: a load that was overtaken draws and reports nothing.
    #load = 0
    #overtake = () => {}
    #zoom
    #pageGap = 0
    #cropBorders = false
    constructor() {
        super()

        applyShadowStyles(this.#root)

        this.#observer.observe(this)
    }
    attributeChangedCallback(name, _, value) {
        switch (name) {
            case 'zoom':
                this.#zoom = value !== 'fit-width' && value !== 'fit-page' && value !== 'fit-height'
                    ? parseFloat(value) : value
                this.#render()
                break
            case 'page-gap':
                this.#pageGap = normalizedPageGap(value)
                this.#render()
                break
            case 'crop-borders':
                this.#cropBorders = value === '' || value === 'true'
                this.#render()
                break
        }
    }
    #clearFrames() {
        const preservedStyles = Array.from(this.#root.querySelectorAll('style'))
        this.#root.replaceChildren(...preservedStyles)
    }
    async #createFrame({ index, src: srcOption }) {
        const srcOptionIsString = typeof srcOption === 'string'
        const src = srcOptionIsString ? srcOption : srcOption?.src
        const onZoom = srcOptionIsString ? null : srcOption?.onZoom
        const inlineImage = !srcOptionIsString && srcOption?.type === 'image'
        const element = document.createElement('div')
        if (inlineImage) {
            const image = document.createElement('img')
            element.append(image)
            Object.assign(image.style, {
                border: '0',
                display: 'none',
                objectFit: 'fill',
                transformOrigin: 'top left',
            })
            this.#root.append(element)
            if (!src) return { blank: true, element, image }
            return new Promise((resolve, reject) => {
                image.addEventListener('load', () => {
                    const frameWidth = normalizeFrameSize(srcOption?.width ?? image.naturalWidth)
                    const frameHeight = normalizeFrameSize(srcOption?.height ?? image.naturalHeight, frameWidth * 1.5)
                    console.info(`[FoliateFXL] inline-image-loaded index=${index} width=${frameWidth} height=${frameHeight} imageNatural=${image.naturalWidth}x${image.naturalHeight}`)
                    resolve({
                        element, image,
                        width: frameWidth,
                        height: frameHeight,
                        inlineImage: true,
                        fitWidthRatio: srcOption?.fitWidthRatio,
                    })
                }, { once: true })
                image.addEventListener('error', () => {
                    reject(new Error(`Failed to load fixed-layout image for section ${index}`))
                }, { once: true })
                image.src = src
            })
        }
        const iframe = document.createElement('iframe')
        element.append(iframe)
        Object.assign(iframe.style, {
            border: '0',
            display: 'none',
            overflow: 'hidden',
        })
        // `allow-scripts` is needed for events because of WebKit bug
        // https://bugs.webkit.org/show_bug.cgi?id=218086
        iframe.setAttribute('sandbox', 'allow-same-origin allow-scripts')
        iframe.setAttribute('scrolling', 'no')
        iframe.setAttribute('part', 'filter')
        this.#root.append(element)
        if (!src) return { blank: true, element, iframe }
        return new Promise(resolve => {
            iframe.addEventListener('load', async () => {
                const doc = iframe.contentDocument
                this.dispatchEvent(new CustomEvent('load', { detail: { doc, index } }))
                const { width, height } = await getViewport(doc, this.defaultViewport)
                const frameWidth = normalizeFrameSize(width)
                const frameHeight = normalizeFrameSize(height, frameWidth * 1.5)
                const img = doc?.querySelector('img')
                const imageState = img
                    ? ` imageComplete=${img.complete} imageNatural=${img.naturalWidth}x${img.naturalHeight}`
                    : ' image=none'
                console.info(`[FoliateFXL] frame-loaded index=${index} width=${frameWidth} height=${frameHeight}${imageState}`)
                resolve({
                    element, iframe,
                    width: frameWidth,
                    height: frameHeight,
                    onZoom,
                })
            }, { once: true })
            iframe.src = src
        })
    }
    #render(side = this.#side) {
        if (!side) return
        const left = this.#left ?? {}
        const right = this.#center ?? this.#right ?? {}
        const target = side === 'left' ? left : right
        const rect = this.getBoundingClientRect()
        const viewport = visibleViewport(rect)
        const portrait = this.spread !== 'both' && this.spread !== 'portrait'
            && viewport.height > viewport.width
        this.#portrait = portrait
        const viewportWidth = normalizeFrameSize(viewport.width)
        const viewportHeight = normalizeFrameSize(viewport.height, 2000)
        const blankWidth = normalizeFrameSize(left.width ?? right.width)
        const blankHeight = normalizeFrameSize(left.height ?? right.height, blankWidth * 1.5)
        const targetWidth = normalizeFrameSize(target.width ?? blankWidth, blankWidth)
        const targetHeight = normalizeFrameSize(target.height ?? blankHeight, blankHeight)
        const leftWidth = normalizeFrameSize(left.width ?? blankWidth, blankWidth)
        const leftHeight = normalizeFrameSize(left.height ?? blankHeight, blankHeight)
        const rightWidth = normalizeFrameSize(right.width ?? blankWidth, blankWidth)
        const rightHeight = normalizeFrameSize(right.height ?? blankHeight, blankHeight)
        const fitWidthRatio = normalizedFitWidthRatio(target.fitWidthRatio)
        const viewportFitWidth = viewportWidth * fitWidthRatio

        const scale = typeof this.#zoom === 'number' && !isNaN(this.#zoom)
            ? this.#zoom
            : this.#zoom === 'fit-width' ? (portrait || this.#center
                ? viewportFitWidth / targetWidth
                : viewportWidth / (leftWidth + rightWidth))
            : this.#zoom === 'fit-height' ? (portrait || this.#center
                ? viewportHeight / targetHeight
                : viewportHeight / Math.max(leftHeight, rightHeight))
            : (portrait || this.#center
                ? Math.min(
                    viewportFitWidth / targetWidth,
                    viewportHeight / targetHeight)
                : Math.min(
                    viewportWidth / (leftWidth + rightWidth),
                    viewportHeight / Math.max(leftHeight, rightHeight)))

        const safeScale = Number.isFinite(scale) && scale > 0 ? scale : 1
        if (safeScale !== scale) {
            console.warn(`[FoliateFXL] invalid-scale width=${viewportWidth} height=${viewportHeight} targetWidth=${targetWidth} targetHeight=${targetHeight} scale=${scale}`)
        }
        console.info(
            `[FoliateFXL] layout rect=${viewport.rectWidth}x${viewport.rectHeight} ` +
            `visualViewport=${viewport.visualWidth}x${viewport.visualHeight} ` +
            `dpr=${viewport.devicePixelRatio} viewport=${viewportWidth}x${viewportHeight}`
        )
        console.debug(`[FoliateFXL] render side=${side} viewport=${viewportWidth}x${viewportHeight} target=${targetWidth}x${targetHeight} scale=${safeScale}`)

        const transform = frame => {
            let { element, iframe, image, width, height, blank, onZoom, inlineImage } = frame
            const frameWidth = normalizeFrameSize(width, blankWidth)
            const frameHeight = normalizeFrameSize(height, blankHeight)
            const cropScale = this.#cropBorders ? 1.045 : 1
            if (inlineImage && image) {
                Object.assign(image.style, {
                    width: `${frameWidth * safeScale}px`,
                    height: `${frameHeight * safeScale}px`,
                    display: blank ? 'none' : 'block',
                    transform: this.#cropBorders ? `scale(${cropScale})` : 'none',
                    transformOrigin: 'center center',
                })
            } else {
                if (onZoom) onZoom({ doc: frame.iframe.contentDocument, scale: safeScale })
                const iframeScale = onZoom ? safeScale : 1
                Object.assign(iframe.style, {
                    width: `${frameWidth * iframeScale}px`,
                    height: `${frameHeight * iframeScale}px`,
                    transform: onZoom ? 'none' : `scale(${safeScale})`,
                    transformOrigin: 'top left',
                    display: blank ? 'none' : 'block',
                })
            }
            Object.assign(element.style, {
                width: `${frameWidth * safeScale}px`,
                height: `${frameHeight * safeScale}px`,
                overflow: 'hidden',
                display: 'block',
                flexShrink: '0',
                marginBlock: `${this.#pageGap}px`,
                marginInline: this.#center || portrait ? 'auto' : '0',
            })
            if (portrait && frame !== target) {
                element.style.display = 'none'
            }
        }
        if (this.#center) {
            transform(this.#center)
        } else {
            if (this.#left) transform(left)
            if (this.#right) transform(right)
        }
    }
    async #showSpread({ left, right, center, load }) {
        if (load !== this.#load) return
        this.#clearFrames()
        if (center) {
            const frame = await this.#createFrame(center)
            if (load !== this.#load) return
            this.#center = frame
        } else {
            const frame = await this.#createFrame(left)
            if (load !== this.#load) return
            this.#left = frame
            const other = await this.#createFrame(right)
            if (load !== this.#load) return
            this.#right = other
        }
        this.#settle()
    }
    #settle() {
        this.#side = this.#center ? 'center'
            : this.#left.blank ? 'right'
            : this.#right.blank ? 'left' : this.#askedSide
        this.#render()
    }
    #goLeft() {
        if (this.#center || this.#left?.blank) return
        if (this.#portrait && this.#left?.element?.style?.display === 'none') {
            this.#side = 'left'
            this.#render()
            return true
        }
        return this.#askWhileLoading('left')
    }
    #goRight() {
        if (this.#center || this.#right?.blank) return
        if (this.#portrait && this.#right?.element?.style?.display === 'none') {
            this.#side = 'right'
            this.#render()
            return true
        }
        return this.#askWhileLoading('right')
    }
    #askWhileLoading(side) {
        const { left, right } = this.#spreads[this.#index] ?? {}
        if (this.#side || !this.#portrait || !left || !right || side === this.#askedSide) return
        this.#askedSide = side
        return true
    }
    open(book) {
        this.book = book
        this.#index = -1
        this.#load++
        this.#overtake()
        const { rendition } = book
        this.spread = rendition?.spread
        this.defaultViewport = rendition?.viewport

        const rtl = book.dir === 'rtl'
        const ltr = !rtl
        this.rtl = rtl

        if (rendition?.spread === 'none')
            this.#spreads = book.sections.map(section => ({ center: section }))
        else this.#spreads = book.sections.reduce((arr, section, i) => {
            const last = arr[arr.length - 1]
            const { pageSpread } = section
            const newSpread = () => {
                const spread = {}
                arr.push(spread)
                return spread
            }
            if (pageSpread === 'center') {
                const spread = last.left || last.right ? newSpread() : last
                spread.center = section
            }
            else if (pageSpread === 'left') {
                const spread = last.center || last.left || ltr && i ? newSpread() : last
                spread.left = section
            }
            else if (pageSpread === 'right') {
                const spread = last.center || last.right || rtl && i ? newSpread() : last
                spread.right = section
            }
            else if (ltr) {
                if (last.center || last.right) newSpread().left = section
                else if (last.left || !i) last.right = section
                else last.left = section
            }
            else {
                if (last.center || last.left) newSpread().right = section
                else if (last.right || !i) last.left = section
                else last .right = section
            }
            return arr
        }, [{}])
    }
    get index() {
        const spread = this.#spreads?.[this.#index]
        if (!spread) return -1
        const section = spread.center ?? ((this.#side ?? this.#askedSide) === 'left'
            ? spread.left ?? spread.right : spread.right ?? spread.left)
        return this.book.sections.indexOf(section)
    }
    adjacentPageIndex(direction, currentIndex = this.index) {
        const sections = this.book?.sections
        if (!sections?.length || !this.#spreads?.length) return null
        const forward = direction === 'next'
        if (this.#portrait) {
            const target = currentIndex + (forward ? 1 : -1)
            return target >= 0 && target < sections.length ? target : null
        }
        const current = this.getSpreadOf(sections[currentIndex])
        const spreadIndex = current ? current.index : this.#index
        const nextSpread = this.#spreads[spreadIndex + (forward ? 1 : -1)]
        if (!nextSpread) return null
        const section = nextSpread.center ?? (forward
            ? (this.rtl ? nextSpread.right ?? nextSpread.left : nextSpread.left ?? nextSpread.right)
            : (this.rtl ? nextSpread.left ?? nextSpread.right : nextSpread.right ?? nextSpread.left))
        const target = sections.indexOf(section)
        return target >= 0 ? target : null
    }
    #reportLocation(reason) {
        if (this.#side) this.dispatchEvent(new CustomEvent('relocate', { detail:
            { reason, range: null, index: this.index, fraction: 0, size: 1 } }))
    }
    getSpreadOf(section) {
        const spreads = this.#spreads
        for (let index = 0; index < spreads.length; index++) {
            const { left, right, center } = spreads[index]
            if (left === section) return { index, side: 'left' }
            if (right === section) return { index, side: 'right' }
            if (center === section) return { index, side: 'center' }
        }
    }
    async goToSpread(index, side, reason) {
        if (index < 0 || index > this.#spreads.length - 1) return false
        this.#askedSide = side
        if (index === this.#index) {
            if (this.#side) this.#settle()
            this.#reportLocation(reason)
            return
        }
        this.#index = index
        // The pages on screen no longer count.
        this.#left = this.#right = this.#center = this.#side = null
        const load = ++this.#load
        this.#overtake()
        // A frame that is taken away never loads, so an overtaken load has to be told.
        const overtaken = new Promise(resolve => { this.#overtake = resolve })
        await Promise.race([this.#loadSpread(this.#spreads[index], load), overtaken])
        if (load !== this.#load) return
        this.#reportLocation(reason)
    }
    async #loadSpread(spread, load) {
        const frame = async section => ({
            index: this.book.sections.indexOf(section),
            src: await section?.load?.(),
        })
        if (spread.center) await this.#showSpread({ center: await frame(spread.center), load })
        else await this.#showSpread({ left: await frame(spread.left), right: await frame(spread.right), load })
    }
    async select(target) {
        await this.goTo(target)
        // TODO
    }
    async goTo(target) {
        const { book } = this
        const resolved = await target
        const section = book.sections[resolved.index]
        if (!section) return
        const { index, side } = this.getSpreadOf(section)
        await this.goToSpread(index, side)
    }
    async next() {
        const s = this.rtl ? this.#goLeft() : this.#goRight()
        if (s) this.#reportLocation('page')
        else return this.goToSpread(this.#index + 1, this.rtl ? 'right' : 'left', 'page')
    }
    async prev() {
        const s = this.rtl ? this.#goRight() : this.#goLeft()
        if (s) this.#reportLocation('page')
        else return this.goToSpread(this.#index - 1, this.rtl ? 'left' : 'right', 'page')
    }
    getContents() {
        return Array.from(this.#root.querySelectorAll('iframe'), frame => ({
            doc: frame.contentDocument,
            // TODO: index, overlayer
        }))
    }
    destroy() {
        this.#observer.unobserve(this)
    }
}

customElements.define('foliate-fxl', FixedLayout)
