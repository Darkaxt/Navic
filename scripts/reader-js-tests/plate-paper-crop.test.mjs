import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readerPlatePaperCrop } from '../../composeApp/src/androidMain/assets/reader/navic-reader-paper-stock.js'

// A stock canvas 200x100 px shown in a 400x200 CSS box at (100, 50), and a crop canvas recording draws.
const fixture = (transform = '') => {
  const calls = []
  const stock = {
    width: 200, height: 100,
    dataset: { navicPaperStockState: 'ready', navicPaperStockKey: `k${transform}` },
    parentElement: { style: { transform } },
    getBoundingClientRect: () => ({ left: 100, top: 50, right: 500, bottom: 250, width: 400, height: 200 }),
  }
  const doc = {
    querySelectorAll: () => [stock],
    createElement: () => {
      const crop = { width: 0, height: 0 }
      crop.getContext = () => new Proxy({}, {
        get: (target, name) => name in target ? target[name] : (...args) => calls.push([name, crop.width, crop.height, ...args]),
        set: (target, name, value) => { target[name] = value; calls.push([`=${String(name)}`, value]); return true },
      })
      crop.toDataURL = type => `data:${type};base64,AAAA`
      return crop
    },
  }
  return { doc, calls }
}

test('theCropIsThePaperUnderThePlateTimesTheStock', () => {
  const { doc, calls } = fixture()
  const url = readerPlatePaperCrop({ left: 140, top: 70, width: 100, height: 60 }, [233, 219, 193], doc)
  assert.equal(url, 'data:image/jpeg;base64,AAAA')
  const draw = calls.find(call => call[0] === 'drawImage')
  assert.deepEqual(draw.slice(1, 3), [50, 30], 'canvas resolution, not CSS size')
  assert.deepEqual(draw.slice(4), [20, 10, 50, 30, 0, 0, 50, 30])
  assert.ok(calls.some(call => call[0] === '=globalCompositeOperation' && call[1] === 'multiply'))
  assert.ok(calls.some(call => call[0] === '=fillStyle' && call[1] === 'rgb(233,219,193)'))
})

test('aMirroredPageIsCroppedFromTheOtherSide', () => {
  const { doc, calls } = fixture('scaleX(-1)')
  readerPlatePaperCrop({ left: 140, top: 70, width: 100, height: 60 }, [255, 255, 255], doc)
  const draw = calls.find(call => call[0] === 'drawImage')
  assert.deepEqual(draw.slice(4, 8), [130, 10, 50, 30], 'u = 0.1 of a mirrored page reads from 1 - 0.1 - 0.25')
  assert.ok(calls.some(call => call[0] === 'scale' && call[3] === -1 && call[4] === 1))
})

test('aTurnedPageFlipsBothWays', () => {
  const { doc, calls } = fixture('rotate(180deg)')
  readerPlatePaperCrop({ left: 140, top: 70, width: 100, height: 60 }, [255, 255, 255], doc)
  const draw = calls.find(call => call[0] === 'drawImage')
  assert.deepEqual(draw.slice(4, 8).map(Math.round), [130, 60, 50, 30])
})

test('noPaperOutsideAnyStockCanvas', () => {
  const { doc } = fixture()
  assert.equal(readerPlatePaperCrop({ left: 600, top: 300, width: 50, height: 50 }, [255, 255, 255], doc), null)
})
