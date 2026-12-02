# Book binding lab ("tie the pages to the book")

The owner asked for something that ties the reader's pages to a physical book. This lab is used to
agree the look and the values before any reader code changes.

Serve it locally and open it:

```
cd docs/superpowers/prototypes/reader-book-binding
python -m http.server 8765 --bind 127.0.0.1
# http://127.0.0.1:8765/
```

- **Presets:** Today (no binding), Cloth case, Leather, Paperback.
- **Boards:** the case visible around the page block. You can set the material, colour, squares
  (how far the boards stick out), corners, texture, edge wear and drop shadow.
- **Page block:** the leaf edges stacked under each page. The left block grows and the right block
  shrinks as reading progresses. There is also a tail (bottom) block, the leaf line width and the
  edge light.
- **Gutter:** the shadow where the pages curve into the spine, plus a bulge highlight and an optional
  headband.
- **Screenshot:** drop a tablet screenshot (2960×1848) to see real pages inside the binding.
- **Export params:** copies the agreed values as JSON. Those values become the reader's defaults.

The sample text is the public-domain opening of Moby-Dick.
