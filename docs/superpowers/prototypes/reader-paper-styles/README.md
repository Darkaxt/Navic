# Reader paper styles lab

Tuning lab for paper stocks (by period) and effects (by genre and mood). It imports the
production modules `composeApp/src/androidMain/assets/reader/navic-reader-paper-effects.js`
(placement, seepage, wear decisions, highlight styles) and `navic-reader-paper-draw.js` (procedural
stains and page wear), so what the lab shows is exactly what the reader will draw.

Spec: `docs/superpowers/specs/2026-11-30-reader-paper-styles-design.md`.

## Serve

ES modules need http, not `file://`. From the repository root:

```
python -m http.server 8765 --bind 127.0.0.1
```

Open `http://127.0.0.1:8765/docs/superpowers/prototypes/reader-paper-styles/index.html`.

Query parameters:

- `?donors=<url>`: base URL of processed donor folders (`<url>/stocks/<stock>/paper-01.webp`, `paper-02.webp`, the Bindery layout). Donor images are
  never committed to this repository; serve them separately, e.g. a second `http.server` on the
  private donor folder. Without it, donor stocks fall back to a flat swatch with procedural grain.
  When `<url>/manifest.json` lists `effects/<effect>/overlay-0N.webp` (role `overlay`) or `mark-0N.webp`
  (role `mark`), those photo stains replace the procedural ones for that effect.
- `?start=<page>`: first page of the 8-page strip.

## Review checklist

1. Each stock in Sepia, Light and Dark: text stays readable; grain and edges feel like the period.
2. Blood, water and soot: clean pages in between; margin marks never over text; edge soaks hug a trim and stay faint under text.
   Blood varies in family, size and stretch, with satellite splats. Wear frays and chips the outline, with tears and dog-ears.
3. Seepage: the following pages show a fainter, blurrier, mirrored echo, and it stops.
4. Show-through (vellum, rag, pulp) and polymer ghosting: visible when looked for, never distracting.
5. WordSync highlight per stock ("Match paper") in all three themes.
6. When happy, press "Export params" and send the JSON: it becomes each Bindery folder's `params.json`.

Procedural stains are the fallback until the photo overlays and marks land in the donor output.
