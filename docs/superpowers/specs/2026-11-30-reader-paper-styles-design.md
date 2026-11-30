# Reader paper by period, effects by genre: design

Status: agreed in conversation on 2026-11-30. The owner waived document approval ("you know what bindery will implement and how navic must reflect it").

## Intent

The reader's paper should fit the book. Covers, illustrated editions with living plates, and WordSync
already make each book its own object. The paper is the last generic surface. The paper
stock should belong to the book's period, and marks on it should belong to its genre. A medieval
fantasy should read on vellum, and *I Am Legend* on 1950s pulp paper with the odd dried blood stain.
The aim is atmosphere you notice without it getting in the way of reading.

## Goals

- Two independent axes, composed per book:
  - **paper stock**, chosen by period;
  - **effects**, chosen by genre and mood. They combine freely, so no priority order is needed.
- Automatic choice from Bindery metadata. A Bindery per-book override covers curated editions, and a Navic per-book
  menu lets the reader replace either axis.
- Stocks and effects are data. Adding one is a Bindery table edit plus a texture folder, with no app release.
- Physical behaviour where it matters:
  - show-through on thin stock;
  - liquids that soak through and seep into the following pages, visible on the curl's reverse side, with seepage
    governed by the stock's porosity.
- Every look is agreed on an HTML tuning page before it reaches the reader.

## Non-goals

- PDFs and CBZ. They have no page curl or prepared pages, and keep today's behaviour.
- Animated or time-based effects, such as blood that grows while you read. That would be a separate effect with its own lab.
- Changes to typography, themes or the existing three paper switches (the WordSync highlight is the one exception, see below).

## Anti-goals (failure even if it "works")

- Anything that hurts readability: dense marks under the text block, moiré, or strong contrast.
  (Revised 2026-11-30: a faint edge-soaked water stain or scorch may reach under the text, as in real
  water damage; margin marks still never do.)
- Effects everywhere. Blood on every page is wallpaper, not atmosphere.
- Flicker: a page must look identical every time you return to it.
- Fake show-through (baked pseudo-script) that never matches the real text.

## Axis 1: paper stock (by period)

| Stock | Period | Look | Porosity | Show-through |
|---|---|---|---|---|
| vellum | myth, medieval, fantasy worlds | warm hide-like stock, thick grain, darkened rubbed edges | medium | strongest (next page) |
| rag | written before ~1900 | cream cotton paper, soft deckled edges, light foxing freckles | medium | slight (next page) |
| pulp | written ~1900–1970 | yellowed wood-pulp, coarse fibres, browned margins | high | slight (next page) |
| modern | written after ~1970, default | today's built-in set | medium | none |
| polymer | science-fiction settings | cool white sheet, faint jittered hexagon micro-cells instead of fibres (about 2–3% contrast), thin iridescent edge sheen, rare hairline scratches | none | e-ink ghosting of the previous page |
| austerity | dystopian, retro-future | flat grey recycled stock, uneven fibre | high | none |

Period rule:
- Fantasy and science fiction follow their **setting**: fantasy gets vellum, science fiction gets polymer, and dystopian gets austerity.
- Everything else follows **when the book was first written** (first-publication year): before 1900 gets rag,
  1900–1970 gets pulp, later gets modern.
- Examples:
  - *LotR*: vellum;
  - *I Am Legend*: pulp;
  - *Frankenstein*: rag;
  - *1984*: austerity;
  - a 2010 thriller: modern.

## Axis 2: effects (by genre and mood, combinable)

| Effect | Source | Look |
|---|---|---|
| blood | horror, paranormal | splatter events in the corners and margins, dried oxblood to rust-brown, soak-through and seepage |
| water | sea, nautical, exploration | salt tide-marks, water rings, sun-bleached edge; soak-through and seepage |
| soot | post-apocalyptic, war | ash smudges and fingerprints, scorched edge spots; no seepage |
| wear | "dark" or "tense" among the top moods | rougher, darker edges and more creasing on the chosen stock |

Examples:
- *I Am Legend*: pulp + blood (+ wear);
- *Dracula*: rag + blood;
- horror-fantasy: vellum + blood;
- *1984*: austerity;
- a sea adventure: rag or pulp by era, + water;
- SF horror: polymer + blood, where the blood sits on the surface and never seeps.

Unknown stock values render as modern, and unknown effects are ignored. Either way, Bindery can add entries before the app knows them.

## Approaches considered

- **Texture source**
  - Chosen: hybrid.
    - Owner-downloaded donor images from Magnific (ex-Freepik), processed by script, for realistic material: parchment, blood, foxing, newsprint, water.
    - Procedural generation for polymer (hexagons, sheen, scratches).
    - GPT image renders from scratch only for gaps.
  - Rejected: pure procedural for everything, because it looks synthetic, the "clean redraw" problem.
  - Rejected: licensed stock only, which leaves gaps with no source.
- **Style model**
  - Chosen: two axes, stock by period and effects by genre.
  - Rejected: one style per book with a genre priority order. That forces false choices (a horror-fantasy is vellum *and* blood) and multiplies texture sets.
- **Where the decision lives**
  - Chosen: Bindery decides the default, Bindery can override per book, Navic renders, and the Navic per-book menu wins over all.
  - Rejected: a Navic-side genre map, since Bindery owns the metadata.
- **Show-through**
  - Chosen: the real adjacent page from the prepared page images, mirrored and blurred at low strength.
  - Rejected: baked fake script.
  - Rejected: real transparency to the app background, which looks wrong.

## Contract with Bindery

- On OPDS publications and manifests:
  - `properties.paperStock`: a string, omitted when modern;
  - `properties.paperEffects`: a string array, omitted when empty;
  - `properties.paperSource: {stock: "override"|"setting"|"era", effects: "override"|"genre"}` for diagnostics.
- Default comes from Hardcover cached_tags ranked genres and moods (top 3) and the first-publication year,
  following the two tables above. Tolkien LoC subjects are a second vellum signal.
- Overrides: nullable `books.paper_stock` and `books.paper_effects` (JSON array), set through the book API
  and by the illustration publisher. The 2026-11-29 override list is re-expressed on these columns.
- Textures:
  - `GET /opds/paper-styles` returns `{version, stocks:{<stock>:{files, params}}, effects:{<effect>:{files, params}}}`.
    Each file entry is `{role, variant, href, sha256, bytes, type}`.
  - Files are served from `GET /opds/paper-styles/files/{sha256}`, immutable and behind X-Api-Key.
  - On disk:
    - `<config>/paper-styles/stocks/<stock>/<role>-<NN>.webp`, with roles paper, edge, rim and stain (age marks such as foxing);
    - `<config>/paper-styles/effects/<effect>/<role>-<NN>.webp`, with roles mark and edge;
    - an optional `params.json` per folder, copied in as `params`.
  - A missing stock role falls back to the built-in modern set.

## Texture licensing constraints (Magnific terms, November 2026)

- Donor files and anything derived from them never enter the public Navic repository. They live only
  on the private Bindery, served to the owner's devices.
- Credit Magnific and the author for free files: keep a `CREDITS.md` per folder with the page URLs.
  A Premium download removes the credit requirement.
- No AI processing of donors (their terms forbid ML/AI use): ordinary image processing only.
- The owner chose to have donors fetched through the browser, into `D:/Projects/Navic-paper-donors/<stock-or-effect>/`,
  with each page URL recorded. `SHORTLIST.md` there lists every candidate for owner review.
  Magnific allows only 3 downloads without signing in, so the rest need a signed-in session.

## Navic behaviour

- **Resolution.**
  - The book's stock and effects come from, in order: the Navic per-book choice, then the Bindery publication properties, then modern with no effects.
  - Navic fetches the index once, then downloads and keeps each sha it needs, persistent like book data.
  - A stock or effect whose files are missing is skipped (modern paper is used).
  - The three existing switches (texture, edges, stains) keep applying on top.
- **Per-book menu.** A Paper section on the reader's "For this book" settings page has:
  - a stock chip row, plus Automatic;
  - effect toggles, plus Automatic;
  - the automatic value shown as the default.
  The choice is stored with the other per-book reader settings and stays local to the device.
- **Variants.** Per page, the existing stable hash picks the variant, rotation and mirror, as today.
- **Strengths** come from the stock's and effect's `params`, then the theme multipliers that already exist.
- **Effect events (blood, water; soot without seepage).**
  - Occur on about 1 page in 6–8 (`params.eventRate`), decided by a stable hash of (book, page).
  - Each event has a source mark, a corner or margin anchor, rotation, mirror and scale. Margin marks never sit under the text block.
  - Revised 2026-11-30 after the owner's review ("the effects are unrealistic and lame"; blood needs "much more
    variation in shapes and sizes"; water "would be more like the page borders absorbing liquid"; wear must be
    real border damage, not a shadow):
    - Blood comes in six families (drop, spatter, drip, smear, mist, pool), a skewed size range (0.3–2×, mostly
      small), squash/stretch, and 0–3 satellite splats per event. Seepage repeats the whole cluster.
    - Water and soot may instead soak in from a page edge (`edgeShare`): a tinted body bounded by a wandering
      tide line with nested older lines (water) or a browned, burnt-away rim (scorch). These edge stains may reach
      faintly under the text. They are anchored to the trim they soak from and keep the same shape while seeping.
    - Wear is physical damage drawn last, cutting the sheet's outline: frayed trim, chips, small tears,
      dog-eared corners that persist across neighbouring leaves, thumb grime on the fore-edge, and creases.
      It stays procedural.
    - Stains render from real photo assets when present: full-page `effects/<effect>/overlay-0N.webp` (multiply,
      straight alpha, cover-fit, per-event variant, 0/180° turn and mirror) for edge stains and
      `mark-0N.webp` for margin marks, listed in `manifest.json` (role, anchor). The procedural drawers in
      `navic-reader-paper-draw.js` are the fallback while an effect has no assets.
  - Blood is mostly dried oxblood to rust-brown; bright red is rare and low strength.
  - Seepage: page n+k shows the same mark at strength × (effect `seepDecay` × stock `porosity`)^k, blurred more each step.
    It is mirrored horizontally on odd k, for up to `params.seepPages` pages (2–3), then clean pages follow.
    With porosity 0 (polymer), nothing seeps and nothing soaks through.
- **Curl reverse face.** Today it is a flat colour (`reverseFaceColorArgb` in
  `ReaderPageTurnBitmapSource.android.kt`). It becomes the stock with the page's own marks mirrored (soak-through, scaled by porosity),
  plus the page's text mirrored at the stock's show-through strength.
- **WordSync highlight follows the paper.**
  - Each stock's `params.highlight` gives the highlight a tint, a blend mode and a shape that suit the paper.
    Placeholder ideas, to be agreed on the tuning page:
    - vellum: a rubricated red-brown ink wash;
    - rag: a soft pencil underline wash;
    - pulp: a yellow crayon marker;
    - austerity: a flat grey bar;
    - polymer: a soft, edgeless purple backlight under the word (owner, 2026-11-30: "some clean purple shadow under the words, like background light").
  - It applies while the highlight colour setting is on a new "Match paper" choice, which becomes the default.
    Picking any explicit colour in the existing picker overrides it, as today.
  - The highlight never sits under a seeped mark at a strength that hides the word.
- **Show-through on the resting page.** The next page's prepared image is the page's physical reverse side.
  It is drawn mirrored and blurred under the text at the stock's show-through strength.
  Polymer instead draws the previous page, unmirrored, as e-ink ghosting.
  It is absent when that image is not prepared, never faked.

## Tuning page (gate before any reader change)

A standalone HTML lab:
- **Pages:** real text in Sepia, Light and Dark for every stock, with any combination of effects switched on.
- **Sliders** for every param: opacities, eventRate, seepDecay, porosity, seepPages, showThrough, hex contrast and cell size.
- **WordSync highlight:** a playing word per stock, shown against effect marks.
- **Page-flip strip:** events and seepage across 8 consecutive pages.

Agreed values are written into each folder's `params.json`. The first piece is the polymer candidates side by side
(hexagons, e-ink, brushed film); the owner chose hexagons + e-ink ghosting.

## Order of work

1. Send Bindery the two-axis contract; it re-shapes its in-progress implementation.
2. Tuning page with polymer (procedural, no donors) and the page-flip strip using placeholder marks.
3. Donor shopping list per stock and effect. The owner downloads; processing scripts produce WebP tiles and overlays.
4. Agree looks on the tuning page; write `params.json`; deliver folders to Bindery.
5. Navic: resolution, download and cache, the per-book Paper menu, variant and strength wiring, effect events and seepage, and the paper-matched WordSync highlight.
6. Navic: curl reverse face and resting-page show-through.
7. Signed release, then tablet acceptance on:
   - *I Am Legend* (pulp + blood);
   - *LotR* (vellum);
   - an SF title (polymer);
   - *1984* (austerity).

## Left to the builder

- Exact variant counts per role (target 4 each, about 3–4 MB per stock or effect).
- Era boundaries can shift after Bindery reports the counts per stock.
- WebP quality, tile sizes and the native compositing path for show-through, provided the frame budget of the curl holds.
- Strength defaults are placeholders until agreed on the tuning page.
