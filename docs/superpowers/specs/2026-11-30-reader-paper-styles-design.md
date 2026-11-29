# Reader paper styles by genre: design

Status: agreed in conversation on 2026-11-30, awaiting owner approval of this document.

## Intent

The reader's paper should fit the book. Covers, illustrated editions with living plates, and WordSync
already make each book its own object. The paper is the last generic surface. A medieval
fantasy should read on vellum, and a zombie novel on weathered paper with the odd dried blood
stain. The aim is atmosphere that you notice without it getting in the way of reading.

## Goals

- Each book gets a paper style chosen automatically from its genres, with a per-book override.
- Styles are data: adding one is a Bindery table edit plus a texture folder, with no app release.
- Physical behaviour where it matters: show-through on thin stock, and blood that soaks through
  and seeps into the following pages, visible on the curl's reverse side.
- Every look is agreed on an HTML tuning page before it reaches the reader.

## Non-goals

- PDFs and CBZ. They have no page curl or prepared pages, and keep today's behaviour.
- Animated or time-based effects, such as blood that grows while you read. That would be a separate effect with its own lab.
- Changes to typography, themes or the existing three paper switches.

## Anti-goals (failure even if it "works")

- Anything that hurts readability: marks under the text block, moiré, or strong contrast.
- Stains everywhere. Blood on every page is wallpaper, not atmosphere.
- Flicker: a page must look identical every time you return to it.
- Fake show-through (baked pseudo-script) that never matches the real text.

## Styles (vocabulary v1)

| Style | Genres (Bindery table, top-3 Hardcover tags) | Look |
|---|---|---|
| classic | default, YA, unmatched | today's built-in set |
| vellum | high fantasy, medieval, myth | warm hide-like stock, thick grain, darkened rubbed edges, strongest show-through, ink-blot soak marks |
| weathered | horror, paranormal, post-apocalyptic | creased tan stock, dark vignetted torn edges, blood events (below) |
| foxed | Victorian, gothic, 19th-century classics | cream paper, rust-brown foxing freckles, soft deckled edges, slight show-through |
| pulp | noir, crime, hardboiled | yellowed acidic newsprint, coarse fibres, browned margins, slight show-through |
| crisp | science fiction | cool white polymer sheet, faint jittered hexagon micro-cells instead of fibres (about 2–3% contrast), thin iridescent edge sheen, rare hairline scratches; e-ink ghosting of the previous page as its show-through |
| utilitarian | dystopian | flat grey recycled stock, uneven fibre, no stains |
| voyage | sea, exploration, adventure | sun-bleached edges, salt tide-marks, water rings that soak through |

Unknown values render as classic, so Bindery can add styles before the app knows them.

## Approaches considered

- **Texture source**
  - Chosen: hybrid.
    - Owner-downloaded donor images from Magnific (ex-Freepik), processed by script, for realistic material: parchment, blood, foxing, newsprint.
    - Procedural generation for crisp (hexagons, sheen, scratches).
    - GPT image renders from scratch only for gaps.
  - Rejected: pure procedural for everything, because it looks synthetic, the "clean redraw" problem.
  - Rejected: licensed stock only, which leaves gaps with no source.
- **Where the style decision lives**
  - Chosen: Bindery, with Navic rendering it.
  - Rejected: a Navic-side genre map, since Bindery owns the metadata.
  - Rejected: a per-book manual choice only, because it covers too few books.
- **Show-through**
  - Chosen: the real next or previous page from the prepared page images, mirrored and blurred at low strength.
  - Rejected: baked fake script.
  - Rejected: real transparency to the app background, which looks wrong.

## Contract with Bindery (agreed; Bindery implementing since 2026-11-30)

- `properties.paperStyle` on OPDS publications and manifests, omitted when classic.
  `paperStyleSource: "override" | "genre"` is included for diagnostics.
- Default comes from Hardcover cached_tags ranked genres and moods, using table B (top 3).
  Weathered is horror, paranormal and post-apocalyptic only. Dystopian maps to utilitarian, never weathered.
  Tolkien LoC subjects are a second vellum signal.
- Override: nullable `books.paper_style`, set through the book API and the illustration publisher.
  The first override list was sent on 2026-11-29.
- Textures:
  - `GET /opds/paper-styles` returns `{version, styles:{<style>:{files:[{role, variant, href, sha256, bytes, type}], params}}}`.
  - Files are served from `GET /opds/paper-styles/files/{sha256}`, immutable and behind X-Api-Key.
  - On disk they live at `<config>/paper-styles/<style>/<role>-<NN>.webp`, with an optional `params.json` copied in as `params`.
  - Roles: paper, edge, wear, rim, stain. A missing role falls back to the built-in classic set.

## Texture licensing constraints (Magnific terms, November 2026)

- Donor files and anything derived from them never enter the public Navic repository. They live only
  on the private Bindery, served to the owner's devices.
- Credit Magnific and the author for free files: keep a `CREDITS.md` per style folder
  with the page URLs. A Premium download removes the credit requirement.
- No AI processing of donors (their terms forbid ML/AI use): ordinary image processing only.
- The owner downloads donors by hand (their terms forbid automated downloads), into
  `D:/Projects/Navic-paper-donors/<style>/`, with each page URL recorded.

## Navic behaviour

- **Style resolution.** Navic reads `paperStyle` from the opened book's publication. It fetches the index once, then downloads
  and keeps each sha it needs, persistent like book data. A style whose files are missing renders classic.
  The three existing switches (texture, edges, stains) keep applying on top.
- **Variants.** Per page, the existing stable hash picks the variant, rotation and mirror, as today.
- **Strengths** come from the style's `params`, then the theme multipliers that already exist.
- **Blood events (weathered).**
  - Occur on about 1 page in 6–8 (`params.stainRate`), decided by a stable hash of (book, page).
  - Each event has a source splatter, a corner or margin anchor, rotation, mirror and scale. It never sits under the text block.
  - Mostly dried oxblood to rust-brown; bright red is rare and low strength.
  - Seepage: page n+k shows the same blot at strength × `params.seepDecay^k`, blurred more each step.
    It is mirrored horizontally on odd k, for 2–3 pages (`params.seepPages`), then clean pages follow.
- **Curl reverse face.** Today it is a flat colour (`reverseFaceColorArgb` in
  `ReaderPageTurnBitmapSource.android.kt`). It becomes the paper with the page's own stains mirrored (soak-through),
  plus the page's text mirrored at `params.showThrough` strength.
- **Show-through on the resting page.** The next page's prepared image (its physical reverse side; the previous page for crisp e-ink ghosting) is drawn mirrored and blurred under the
  text at `params.showThrough` (vellum strongest, foxed and pulp slight, crisp uses the previous page as
  e-ink ghosting, the others none). It is absent when that image is not prepared, never faked.
- Water rings (voyage) and ink blots (vellum) reuse the blood-event model with their own params.

## Tuning page (gate before any reader change)

A standalone HTML lab shows real text pages in Sepia, Light and Dark for each style. It has sliders for every
param: opacities, stainRate, seepDecay, seepPages, showThrough, hex contrast and cell size. A page-flip
strip shows events and seepage across 8 consecutive pages. Agreed values are written into each style's
`params.json`. The first piece is a side-by-side of the crisp candidates (hexagons, e-ink, brushed film); the owner
chose hexagons + e-ink ghosting.

## Order of work

1. Tuning page with crisp (procedural, no donors) and the page-flip strip using placeholder stains.
2. Donor shopping list per style. The owner downloads; processing scripts produce WebP tiles and overlays.
3. Agree looks on the tuning page; write `params.json`; deliver folders to Bindery.
4. Navic: style resolution, download and cache, variant and strength wiring, blood events and seepage.
5. Navic: curl reverse face and resting-page show-through.
6. Signed release, then tablet acceptance on I Am Legend (weathered), LotR (vellum) and an SF title (crisp).

## Left to the builder

- Exact variant counts per role (target 4 each, about 3–4 MB per style).
- WebP quality, tile sizes and the native compositing path for show-through, provided the frame budget of the curl holds.
- Strength defaults are placeholders until agreed on the tuning page.
