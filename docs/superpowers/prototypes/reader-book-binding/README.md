# Book binding lab ("tie the pages to the book")

The owner asked for something that ties the reader's pages to a physical book. This lab is used to
agree the look and the values before any reader code changes.

Serve it locally and open it:

```
cd docs/superpowers/prototypes/reader-book-binding
python -m http.server 8765 --bind 127.0.0.1
# http://127.0.0.1:8765/
```

- **Presets, one per paper material** (plan v5 `material`): paper = cloth case, pulp = paperback,
  sized/vellum = leather, polymer = slate. "Today" is no binding.
- **Boards:** the case around the page block: material, colour, side squares, narrow head/tail
  squares, corners, texture, edge wear and drop shadow.
- **Book thickness:** the library 3D cover's `bookThicknessFraction` (6% of the cover width per
  100 pages, clamped 6-60%) times a screen scale. It sets the spine and headband width and the
  leaf-edge blocks; progress moves leaves from the right-hand block to the left-hand one.
- **Gutter:** the shadow where the pages curve into the spine, plus a bulge highlight and an optional
  headband.
- **Screenshot:** drop a tablet screenshot (2960×1848) to see real pages inside the binding.
- **Export params:** copies the agreed values as JSON. Those values become the reader's defaults.

The sample text is the public-domain opening of Moby-Dick.
