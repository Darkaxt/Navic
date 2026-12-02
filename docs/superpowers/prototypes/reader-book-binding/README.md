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
- **Case art (kits):** an open, empty case image (GPT) cut into left board, spine and right board,
  drawn as 9-slices so corners, mitres and spine caps keep their size while the edges stretch. The kit
  images stay private (D:/Projects/Navic-paper-donors/binding/kits, served on 127.0.0.1:8766 by
  E:/Temp/navic-paper/binding/cors_server.py); each piece has a `-mask.png` of its cover material.
- **Cover colour:** the reader's back-cover rule still applies: the book cover's dominant colour tints
  the cover material only (colour blend over the mask, keeping the art's light and grain).
- **Margin (frame):** one visible back-cover margin for every case and all four sides (24 tablet px,
  agreed 2026-12-02). Each kit records its art's cover band per side (`band`, source px, measured where
  the cover material meets the pastedown) and each side is scaled by margin / band, so different art
  shows the same margin. The slice (`frame`) must contain the whole band.
- **Case wear:** each material has a base wear level, raised by the book's paper effects (wear,
  liquid, burn) and a scale slider. The kit's GPT worn variant (`<piece>-worn.png`, same geometry)
  fades in with the level; burn and liquid marks are drawn on the cover material only.
- **Leaf edges:** the page-block edges show a darker line between signatures and fine lines between
  leaves; signatures too thin to draw one by one are merged.
- **Back cover turn-ins (drawn mode):** the cover material folds over the board edge and fills the visible back
  cover up to the board, so the board sits where the fold ends. Each corner has a mitre from the
  cover corner to the board corner, with the head/tail flap lying over the side flap.
- **Gutter:** the shadow where the pages curve into the spine, plus a bulge highlight and an optional
  headband. Its depth depends on the open spread: full in most spreads, flat at a signature's centre
  (pages per signature slider), where the sewing thread shows, and a little flatter at the book's
  middle. The spread buttons step two pages at a time.
- **Screenshot:** drop a tablet screenshot (2960×1848) to see real pages inside the binding.
- **Export params:** copies the agreed values as JSON. Those values become the reader's defaults.

The sample text is the public-domain opening of Moby-Dick.
