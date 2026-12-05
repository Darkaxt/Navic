// Encodes painted canvases as PNG off the page's main thread (navic-reader-paper-plan-paint.js):
// the case's page blocks cost seconds of main-thread encoding per cold open otherwise (#89).
self.onmessage = async ({ data: { id, bitmap } }) => {
  try {
    const canvas = new OffscreenCanvas(bitmap.width, bitmap.height)
    canvas.getContext('2d').drawImage(bitmap, 0, 0)
    bitmap.close()
    self.postMessage({ id, blob: await canvas.convertToBlob({ type: 'image/png' }) })
  } catch (error) {
    self.postMessage({ id, error: String(error?.message || error) })
  }
}
