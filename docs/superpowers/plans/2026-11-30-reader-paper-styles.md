# Reader Paper by Period, Effects by Genre: Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** EPUB books render on paper chosen by period (stock) with genre marks (effects), including seepage, a textured curl back, show-through and a paper-matched WordSync highlight. All of it is driven by Bindery properties, and a Navic per-book menu can replace either axis.

**Architecture:**
- **Shared JS module.** A pure, DOM-free module, `navic-reader-paper-effects.js`, owns every deterministic decision: event schedule, seepage, variant picks and highlight style. Both the reader and the HTML tuning lab import it, so agreed lab values are exactly what ships.
- **Kotlin side.**
  - Resolves the per-book paper profile: Navic override, then Bindery properties, then modern.
  - Downloads content-addressed texture files from `/opds/paper-styles` into managed storage.
  - Hands the JS runtime one `paperProfile` payload of file URLs plus params.
- **Native curl.** It composes the reverse face from the same profile.

**Tech Stack:**
- Kotlin Multiplatform (commonMain plus androidMain), kotlin.test host tests through the Gradle gate.
- Reader JS ES modules, unit-tested with `node --test` through pipeline-gate.
- Texture pipeline: Python 3.11 (`C:/Users/darka/AppData/Local/Programs/Python/Python311/python.exe`) with Pillow 12 and stdlib unittest. There is no numpy.

**Spec:** `docs/superpowers/specs/2026-11-30-reader-paper-styles-design.md`

## Global Constraints

**Vocabulary**
- Stocks: `vellum`, `rag`, `pulp`, `modern`, `polymer`, `austerity`.
- Effects: `blood`, `water`, `soot`, `wear`.
- An unknown stock renders as `modern`. Unknown effects are ignored.

**Bindery fields**
- `properties.paperStock` is a string, omitted when modern.
- `properties.paperEffects` is a string array, omitted when empty.
- `properties.paperSource` is `{stock, effects}`.
- The index is `GET /opds/paper-styles` returning `{version, stocks:{<stock>:{files, params}}, effects:{<effect>:{files, params}}}`.
  Each file is `{role, variant, href, sha256, bytes, type}`.
- Files come from `GET /opds/paper-styles/files/{sha256}`, behind X-Api-Key.
- Stock roles: `paper`, `edge`, `rim`, `stain`. Effect roles: `mark`, `edge`.

**Resolution**
- Order: Navic per-book choice, then Bindery properties, then `modern` with no effects.
- The three existing switches (texture, edges, stains) still apply on top.

**Effect behaviour**
- Events happen on about 1 page in 6–8 (`params.eventRate`). A stable hash of (book, page) decides them.
- Marks go in corners and margins only, never under the text block.
- Seepage: page n+k shows the mark at `strength × (seepDecay × porosity)^k`, blurred more each step and mirrored horizontally on odd k. It lasts up to `seepPages` (2–3) pages.
- Polymer porosity is 0, so nothing seeps and nothing soaks through on polymer.
- Soot never seeps.
- Blood is mostly dried oxblood to rust-brown. Bright red is rare and low strength.

**Show-through and curl**
- Resting page: the next page's prepared raster, mirrored and blurred, at the stock's show-through strength. Polymer uses the previous page, unmirrored, as e-ink ghosting.
- When no raster exists, there is no show-through. Never fake it.
- Curl reverse face: stock texture, plus this page's marks mirrored and scaled by porosity, plus this page's text mirrored at show-through strength.

**WordSync highlight**
- Comes from each stock's `params.highlight`.
- Applies while the new "Match paper" choice is selected, which is the default. An explicit colour pick overrides it.

**Stability and scope**
- A page looks identical every time you return to it.
- PDF and CBZ keep today's behaviour.
- No changes to typography or themes.

**Licensing and storage**
- No Magnific donor or derivative may enter the Navic repo. Processed output lives in `D:/Projects/Navic-paper-donors/out/` and on Bindery only.
- Donor processing is ordinary image processing only, never AI.
- A `CREDITS.md` with page URLs travels with every folder.

**Ways of working**
- No preparation UI on the reading page.
- Keep the curl, WordSync, OpenDyslexic, the existing paper texture and the back cover.
- No new visual effect ships before the owner agrees its values on the tuning lab.

**Release**
- Version scheme: plain semver, versionCode +1.
- Signed release cert SHA-256 `ebbe97087182d720ffcb5125b1050e8adccc5db25b23b5b73c9495b9eaa1dae7`.
- Commits end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Push to `fork` master.

## Review Focus

1. **Bindery has not published textures yet.** The index is the empty `{"version":2,"stocks":{},"effects":{}}`, but books already carry `paperStock: vellum`. Expect today's modern paper, no effect marks, no errors and no repeated fetch loop. Test: Task 5 `emptyIndexResolvesToModernWithoutRetryStorm`.
2. **Offline after a previous download.** Expect cached files to keep rendering the chosen stock, and a failed index fetch not to clear the cache. Test: Task 5 `offlineIndexFailureKeepsCachedProfile`.
3. **Returning to a page, or reopening the book.** Expect the same marks, variant and seep on that page. Test: Task 1 `samePageSameDecorationAcrossCalls`.
4. **The user picked an explicit WordSync colour before this feature.** Expect their colour to be kept, not reset to "Match paper". Test: Task 6 `existingCustomHighlightColourIsPreserved`.
5. **Narrow margins** (large font, phone portrait). Expect marks to shrink or skip rather than overlap the text block. Test: Task 1 `marksNeverIntersectTextBlock`.

---

## Deviations recorded during implementation

These replace the matching task text below.

- **Task 1/2, marks:** reader margins are narrower than a mark, so a mark may hang off the page edge (the page clips it) but never covers the text box. Minimum visible band is `0.03 x` the page's short side (`MarkMinVisibleFraction`), at least `MarkMinSidePx = 24`.
- **Task 3:**
  - `donors.json` names private donor files, so it lives beside them (`D:/Projects/Navic-paper-donors/donors.json`), not in the repo. Entries are `{file, folder, role, ops}` with `ops` a list.
  - `tile` is two separable passes (x then y), each blending with a half-tile-shifted copy. A single 2D mask leaves the shifted copy's centre seam visible along the borders.
  - `tile_is_seamless` compares the wrap-around difference to the tile's own inner adjacent-pixel difference (+3/255), because a noisy texture has no absolute "under 3" neighbour difference.
  - Run the tests as `python -I tools/paper-styles/test_process_donors.py`: `-I` drops the working directory from `sys.path`, so `-m unittest tools/...` cannot import.
- **Task 4:** `BinderyPublication.propertyValues` (`BinderyPropertyBag`) already keeps arrays, so `BinderyDtoMapping` is unchanged and `binderyPaperChoice` takes the bag: `binderyPaperChoice(properties: BinderyPropertyBag?)`. The publication model gains no field; Task 7 calls `binderyPaperChoice(publication.propertyValues)`.
- **Task 5:** the 6 h index TTL and offline last-good copy come from `BinderyRepository.withOptionalCachedJson`, so the repository test covers offline fallback (`offlineIndexFailureFallsBackToModern`, wear kept) rather than fetch counting. A file entry's `type` picks the stored extension (`image/webp|png|jpeg`; missing means webp); hash-mismatched downloads are rejected (`tamperedFileIsRejected`).
- **Task 6:**
  - The per-book override is its own preference, `readerPaperOverridesJson` (`{"<bookId>": {"stock"?, "effects"?}}`), with `ReaderPaperOverride` and `PreferenceManager.readerPaperOverride/setReaderPaperOverride`, not fields on `ReaderSettings`. Per-book `ReaderSettings` only persist under Book scope, so a Global-scope edit would have dropped the paper choice.
  - `readerWhispersyncHighlightMatchPaper` is a tri-state string (`""` unset, `"true"`, `"false"`) and the helper is `effectiveReaderHighlightMatchesPaper(stored: String, colorArgb: Int)`, so an unset value can migrate from the stored colour.
  - The "Automatic" chip does not show the resolved name yet; Task 7 passes it in once the profile is resolved.
- **Task 5/7, paper plan (Bindery deae300, docs/paper-plan.md):** placement comes from `GET /opds/books/{id}/paper-plan`, not from random per-page picks.
  - Fetch it with the paper-styles auth and keep it per book with its `planId` ETag (`If-None-Match` gives 304). Download only the plan's `files` by sha. A 404 or no plan offline falls back to `paperMarksForPage`.
  - Episodes: `at` (0..1) maps to the page containing it in the current layout. `pages[k]` applies to that page + k with its opacity and optional `dx/dy/rotation`. Marks sit at a spine-relative centre (`x` 0 = spine, 1 = fore-edge; `y` 0 = head) with `width` a share of the page width. On a verso, screen x = 1 - x and the image is mirrored in page space. Overlays are whole-page, mirrored on a verso. Soak-through runs (no jitter) blur a little per page; fingertip runs stay sharp.
  - Soot (plan v3): `burn = {variants:[{file, cut}], leaves:[{variant, flipY?, intensity}], intensity:[{at, value}]}`. Leaf n (recto 2n and its verso) uses `leaves[n % length]`, flipped vertically on `flipY`; the verso mirrors its own recto. Burn opacity = leaf intensity x the book-position curve (linear between points); multiply the burn, then `destination-out` the cut at full strength, drawn last. The cleared pixels show the leaves below on the same side of the spine (later rectos under a recto, earlier versos under a verso), each with its own burn and darker per step, three deep, then the board (`destination-over`).
  - New effect `ink` (letters, diaries, poetry, academia) comes only through plans. The Task 6 effect toggles gain Ink.
  - The lab renders plans with `?plan=<book id>`, from `lab-plans.json` (`.paper-plans` junction, fetched plans plus local paths). Checked for books 4075 (blood + wear), 3932 (soot burn) and 3745 (ink).
- **Task 7/8, lab state 2026-12-01 (owner requests relayed by eBook Backend; the lab is the reference):**
  - Generated templates (`templates.json`: burn with rim and cut, wear with cut, water with cut, blood, ink, charred board; material sets by stock: pulp, sized, polymer) replace the burn files, procedural wear and photo overlays. Bindery still serves the old (inverted water/blood) overlays until it is reopened.
  - Every cut (burn, wear, water) shows one shared below-stack: three leaves, each with its own wear, cuts and burn, darker by 0.14 per step, stepped out by 0.006 x page width per leaf, with the top page's soft shadow, then the charred board.
  - Stock textures are drawn cover-fit at their own aspect (never stretched), the crop sliding per page. Base colours: vellum [254,244,246], pulp [233,219,193], austerity [225,217,200].
  - Polymer hexagons default to `hexCellPx = 2.8` (move it into `navic-reader-paper-effects.js`).
  - Illustrations are printed into the paper, one layer for every media type (static plates, living loops, #19 figures): `printed = paper x (1 - ink x (1 - media))`, with per-stock `ink` (vellum 0.9, rag 0.9, pulp 0.84, modern 0.95, polymer 0.97, austerity 0.82), then the page's effects on top. Implementation: a white veil at alpha `1 - ink` over the media, then the paper and effects layer with MULTIPLY.
    - Readability (owner QA, lab `printPlate`): first level the media's ground to the page: divide each channel by the mean of its brightest 2% of pixels, skipping media whose ground luminance is below 0.75 (dark plates). Then, under the media's detail, replace the paper's grain with its local tone (the page blurred 3 px), masked by a smoothstep of levelled luminance from 0.97 (bare paper) to 0.6 (fully covered). Stains, toning and burn stay; fibres and speckle go. For living loops, compute the ground once per clip (poster or first frame), never per frame.
  - Owner requirement: drop every reader theme. The reader had six (light, sepia, aged-paper, dusk, dark, black). The owner (2026-12-01): "All that logic is replaced by the new paper/effect combination. If we need a night switch... it should likely touch only the screen brigtness". The stock is the only look and there is no night mode. The stored theme is ignored and dropped; typography is unchanged.
- **Task 7, owner approval and execution (2026-12-01):** the owner approved the lab ("I think this lab is ready to be implemented"). Bindery moves to paper-plan v5 (eBook Backend):
  - Top level: `version: 5`, `material` (paper|pulp|sized|polymer), and `paperStock` (a string, "modern" included), `paperEffects` (an array, [] when none) and `stock` ({name, files} or null); live at Bindery 51d4280. A 404 means modern with no effects. The reader renders v5 only.
  - Liquids: `liquid {file, cut?, flipY?}` per episode, drawn full page with multiply at page.opacity. The material strength is baked into the file alpha. Re-prints draw the mark `file` at x/y/width plus dx/dy/rotation.
  - Wear: `wear {variants:[{file,cut}], leaves:[{variant,flipY?}]}`. Burn: material-filtered variants with rim and cut, plus `board`. Leaf n = floor(p / 2) with the recto even.
  - Every verso mirrors horizontally; flipY only when the plan sets it; no hash picks on the device.
  - Resolution: Navic per-book override, then the plan's paperStock/paperEffects, then modern.
  - Stages, each committed and verified:
    - 7a: the stock is the look (`paperStock` in the settings payload; the JS palette, the reverse-face colour and the Compose chrome from the stock; themes, their UI and the sepia image treatment removed; cache keys use the stock);
    - 7b: stock paper per page (cover-fit texture, crop sliding per page, grain, foxing, edge toning, polymer hexagons at 2.8 px) in the live layers and prepared rasters;
    - 7c: printed media (`printPlate` for plates and #19 figures in JS; living loops natively, with the ground computed once per clip);
    - 7d: plan v5 fetch and effect layers (liquids under the text, then wear, burn and rim over it, cuts masking the page, the below-stack under it), live and raster;
    - 7e: show-through and the Match-paper highlight;
    - owned-emulator checks per stage.
- **Task 7d, as implemented (2026-12-02):**
  - The plan is cached by `BinderyRepository.withOptionalCachedJson` (6 h TTL, offline last-good copy) instead of `planId` ETag/304; a 404 caches `{}` (modern). Only the chosen stock's `paper` files and the chosen effects' files download, each sha-verified once. The reader receives the plan with every sha replaced by its stored file URL (null when missing) and no `files` lists.
  - A menu stock or effect the plan lacks has no plan data: that choice keeps the stock colour (7b) and the bundled overlays. Bundled stain or edge overlays step aside wherever the plan draws its own stains or wear/burn.
  - Page numbering: Navic's page 0 is the left-hand page (the cover is the right-hand page before it), so Bindery's even recto is Navic page p + 1 and leaf = floor((p + 1) / 2). Live pages are placed only from the pagination profile (book-wide; spreads count two pages); rasters use the visual ordinal over the new `bookPageCount` capture-target field.
  - Two DOM layers instead of three: `under` (multiply, under the text) holds the liquids, marks and the burn scorch (multiply commutes with the text); `over` (normal, above the text) holds the wear with the scorch multiplied into it, the rim, all kept to the surviving sheet, and the below-stack in the cut pixels.
  - Below-stack leaves are composited at half size with their own stock paper (`plan|p` key), offset outwards (fore-edge and tail) by 0.006 x page width per step; the top sheet is not set back. Where every leaf is cut too, the gap shows the lab stage colour #15171a (the charred board when the page burns).
  - Plan canvases are CSS-pixel sized like the stock canvas; templates are decoded once per page size under a 128 MB budget. Raster capture waits for plan paints (up to 6 s) and refuses while a stock or plan canvas is pending. The plan digest is in the issued and preview decoration fingerprints; render revision 14.
- **Task 7e, as implemented (2026-12-02):**
  - Show-through is rebuilt from the same section's laid-out text (real words, positions, fonts and ink colour from the iframe), not from prepared raster images: rasters are captured in order, so a page and its reverse would each wait on the other, and the live and baked pages must match for validation.
  - The reverse is the other page of the same leaf: odd p backs onto p + 1, even p onto p - 1 (the lab's p + 1 is only right for odd pages); page 0 backs onto the cover. Thin stocks (vellum 0.07, rag 0.04, pulp 0.04) draw it mirrored about the page box with a 1.1 px blur; polymer ghosts p - 1 unmirrored at 0.05 with a 0.6 px blur. When the source page lies in another section, before page 0 or past the book, nothing is drawn (never faked). Paginated horizontal flows only; scrolled and vertical flows draw nothing.
  - Page geometry: the pagination profile's `chapterPageIndex` is foliate's text page within the section, so section column c = page - section start (two per spread); columns have pitch `renderer.size / columnCount` (right to left in RTL) inside the centred container.
  - One fixed multiply layer (z 2147483631, `data-navic-paper-show-through-layer`) per slot, painted only when its signature (page, stock, layout, box) changes; gated on the paper texture switch. Paper-split treats it as ink, so shared paper captures stay clean. Passive capture paints it only after a validated commit (the section is not laid out before), and capture waits for it (up to 6 s). Render revision 15.
  - Match paper: `whispersyncHighlightMatchPaper` travels in the settings payload. While it is on, the stock's `paperHighlightStyle` (colour, multiply blend, shape) replaces the marker/selection style in the JS overlay. The native curl overlay and the inline raster shield also use it: they draw underline as a strip, backlight blurred and wash/bar/glow as rects, with MULTIPLY on API 29+. With Match paper off, nothing changes.
  - Emulator-verified (2026-12-02):
    - I Am Legend (pulp):
      - ready show-through canvases in the live reader (p56–61) and the passive bake (p33), alpha ≤ 8/255;
      - the mirrored text is the leaf's other page on both sides (p59 shows p60's text, the next spread's left page; p58 shows p57);
      - no canvas on p0;
      - no RasterMismatch.
    - A Secret Vice (vellum): stronger ghosts (≤ 14/255) are faintly visible in paragraph gaps.
    - The overlayer's `mix-blend-mode: multiply` reaches the page: a red wash keeps paper grain and dark text, so it is not isolated.
  - Not yet covered:
    - the "highlight never hides a seeped word" rule;
    - Bindery highlight overrides;
    - native highlight shapes on a real WordSync session.

### Task 1: Shared paper-effects module (pure JS)

**Files:**
- Create: `composeApp/src/androidMain/assets/reader/navic-reader-paper-effects.js`
- Test: `scripts/reader-js-tests/paper-effects.test.mjs`

**Interfaces:**
- Produces:
  - `paperHash(text: string) -> uint32`: FNV-1a.
  - `paperEventForPage({bookKey, pageIndex, effect, params}) -> null | {effect, variant, anchor: 'tl'|'tr'|'bl'|'br'|'top'|'bottom'|'outer', rotationDeg, mirror: boolean, scale, strength, tint: 'dried'|'fresh'}`
  - `paperMarksForPage({bookKey, pageIndex, effects: string[], effectParams: {[effect]: params}, stockParams, pageBox: {w, h}, textBox: {x, y, w, h}}) -> Array<{effect, sourcePage, k, strength, blurPx, mirror, rect: {x, y, w, h}, variant, rotationDeg}>`
  - `paperHighlightStyle(stockParams, themeKey) -> {color, blend, shape: 'wash'|'underline'|'bar'|'glow'|'backlight'}`
  - `PaperStocks`, `PaperEffects`, `normalizePaperStock(value) -> string`, `normalizePaperEffects(values) -> string[]`
  - `PaperDefaultParams`: placeholder defaults per stock and effect, replaced by lab-agreed values.
- Tint rule: `tint` is `'fresh'` only when `hash % 100 < params.freshPercent`. The blood default for `freshPercent` is 8.

- [ ] **Step 1: Write the failing tests** in `scripts/reader-js-tests/paper-effects.test.mjs`, using `node:test` and `node:assert/strict`:
  - `samePageSameDecorationAcrossCalls`: two calls with identical inputs give deep-equal output.
  - `eventRateRoughlyOneInSeven`: blood with `eventRate: 1/7` over pages 0..6999 gives between 850 and 1150 events.
  - `seepDecaysMirrorsAndStops`: for an event on page 10 with `seepDecay 0.5`, `porosity 0.8` and `seepPages 3`:
    - page 11 has a mark with `k=1`, strength `0.4×s`, `mirror` the opposite of the source;
    - page 12 has `k=2`, strength `0.16×s`, same mirror as the source, and a larger `blurPx`;
    - page 14 has no mark from source 10.
  - `polymerAndSootNeverSeep`: `porosity 0` gives no marks with `k>0`, and so does effect `soot` with any porosity.
  - `marksNeverIntersectTextBlock`: across 2000 pages, pageBox 1000×1600 and textBox {x:120, y:140, w:760, h:1320}, no `rect` intersects textBox. When margins are under 40px, the result is `[]`.
  - `unknownValuesNormalize`: `normalizePaperStock('papyrus')` is `'modern'`, and `normalizePaperEffects(['blood', 'glitter'])` is `['blood']`.
  - `existingCustomHighlightColourIsPreserved` is Task 6's test, not this one.
- [ ] **Step 2:** Run `"$LOCALAPPDATA/Tools/llm-coordinator/bin/coordinator-client.exe" gate exec --tool pipeline --memory-limit-mib 512 -- node --test scripts/reader-js-tests/` and expect FAIL (the module is missing).
- [ ] **Step 3: Implement the module.**
  - Seepage looks backwards: for page p, check pages p-1..p-seepPages for events.
  - Mark rects are placed in the largest margin region that fits `scale × 0.18 × min(w, h)`. A mark that doesn't fit is shrunk down to 0.5×, then dropped.
- [ ] **Step 4:** Run the same command and expect PASS (6 tests).
- [ ] **Step 5:** Commit: `feat(reader): pure paper-effects module (events, seepage, highlight style)`.

### Task 2: HTML tuning lab (owner gate)

**Files:**
- Create:
  - `docs/superpowers/prototypes/reader-paper-styles/index.html`
  - `docs/superpowers/prototypes/reader-paper-styles/polymer.js`
  - `docs/superpowers/prototypes/reader-paper-styles/README.md`
- Modify: `composeApp/src/androidHostTest/kotlin/paige/navic/reader/ReaderRuntimePaperSurfaceTest.kt`, adding a tracked-lab test.

**Interfaces:**
- Consumes: Task 1's module, imported by relative path from the assets folder.
- Produces:
  - `generatePolymerTile({size, cellPx, contrast, scratchDensity, seed}) -> HTMLCanvasElement`, a procedural hexagon tile.
  - An "Export params.json" button that writes `{stocks:{..}, effects:{..}}` in the Task 3 `params.json` shape.

- [ ] **Step 1: Write the failing test** `readerPaperStylesLabIsTrackedAndUsesProductionModule`. It asserts that `index.html` exists and contains:
  - `navic-reader-paper-effects.js`
  - `data-stock="polymer"`
  - `id="page-strip"`
  - `id="export-params"`
  - `data-theme="sepia"`, `data-theme="light"`, `data-theme="dark"`
  - `id="highlight-preview"`
- [ ] **Step 2:** Gate build with test pattern `paige.navic.reader.ReaderRuntimePaperSurfaceTest`. Expect FAIL.
- [ ] **Step 3: Build the lab.**
  - Real sample text in all three themes.
  - A stock picker: `modern` uses the built-in `paper-texture-05.jpg`; donor stocks load from `D:/Projects/Navic-paper-donors/out/` when served locally, otherwise a flat swatch.
  - Effect toggles, and a slider for every param in Task 1's `PaperDefaultParams`.
  - An 8-page strip (`#page-strip`) driven by `paperMarksForPage`.
  - Polymer variants side by side.
  - A highlighted playing word per stock (`#highlight-preview`).
  - Placeholder marks drawn procedurally: blobs and rings. Donor art never enters the repo.
  - The README says how to serve it (`python -m http.server` from the repo root plus a donor-out mount) and lists the review checklist.
- [ ] **Step 4:** Gate build. Expect PASS. Open the lab in Claude in Chrome and screenshot each stock and the strip.
- [ ] **Step 5:** Commit: `feat(reader): paper styles tuning lab`. Send the owner the lab and the screenshots.
- [ ] **Owner gate:** values are agreed in the lab and exported to `params.json`. Tasks 7–8 are blocked until then; Tasks 3–6 can proceed.

### Task 3: Donor texture pipeline

**Files (public scripts, private output):**
- Create:
  - `tools/paper-styles/process_donors.py`
  - `tools/paper-styles/test_process_donors.py`
  - `tools/paper-styles/donors.json`: a manifest mapping each donor file to `{folder, role, op}`. It names files only and contains no image data.

**Interfaces:**
- Consumes: `D:/Projects/Navic-paper-donors/<folder>/*.jpg` and `CREDITS.md`, plus the exported `params.json` from Task 2.
- Produces: `D:/Projects/Navic-paper-donors/out/{stocks,effects}/<name>/<role>-NN.webp`, plus `params.json` and `CREDITS.md`. That is the exact Bindery layout.
- Ops:
  - `tile`: crop the central 85%, offset-and-mirror blend to make it seamless, resize to 1024, WebP q82.
  - `isolate`: white-key to alpha. Luminance above 0.92 is transparent and there is a soft ramp to 0.80.
  - `recolor <hex>`: multiply-tint the isolated mark, for example `#5a1a12` for dried blood.
  - `edge`: radial-darkening edge mask from the source.

- [ ] **Step 1: Write the failing unittest cases** against synthetic Pillow images:
  - `tile_is_seamless`: after `tile`, the mean absolute difference between the left and right edge columns is under 3 out of 255, and the same for top and bottom.
  - `isolate_white_is_transparent`: a white pixel gets alpha 0, a dark red pixel alpha 255.
  - `recolor_keeps_alpha`.
  - `output_layout_matches_contract`: writes `out/stocks/vellum/paper-01.webp` and `params.json`.
  - `credits_copied`.
- [ ] **Step 2:** Run `gate exec --tool pipeline --memory-limit-mib 2048 -- C:/Users/darka/AppData/Local/Programs/Python/Python311/python.exe -I -m unittest tools/paper-styles/test_process_donors.py`. Expect FAIL.
- [ ] **Step 3: Implement** `process(manifest_path, donors_root, out_root, params_path) -> list[Path]`, streaming one image at a time. Donors can be 25 MB JPEGs, so use `Image.draft` and downscale on open.
- [ ] **Step 4:** Run the tests and expect PASS. Then run on the downloaded donors and contact-sheet the output for a visual check.
- [ ] **Step 5:** Commit the scripts only. Hand the `out/` folders to Bindery (eBook Backend thread) for `<config>/paper-styles/`, and verify `GET /opds/paper-styles` lists them.

### Task 4: Bindery paper properties in Navic

**Files:**
- Modify: `composeApp/src/commonMain/kotlin/paige/navic/data/remote/bindery/BinderyDtoMapping.kt`. `toStringProperties` drops arrays today, so add array extraction for `paperEffects`.
- Create: `composeApp/src/commonMain/kotlin/paige/navic/reader/ReaderPaperStyle.kt`
- Test: `composeApp/src/commonTest/kotlin/paige/navic/reader/ReaderPaperStyleTest.kt`

**Interfaces:**
- Produces:
  - `data class ReaderPaperChoice(val stock: String, val effects: List<String>)`
  - `fun binderyPaperChoice(properties: Map<String, JsonElement>?): ReaderPaperChoice?`, which returns null when both fields are absent.
  - `fun resolveReaderPaperChoice(navicStock: String?, navicEffects: List<String>?, bindery: ReaderPaperChoice?): ReaderPaperChoice`
  - The publication model gains `paperChoice: ReaderPaperChoice?`.
- Resolution: `null` means Automatic. Navic stock and Navic effects override independently.

- [ ] **Step 1: Write the failing tests:**
  - `pulpBloodWearParses`: `{paperStock:"pulp", paperEffects:["blood","wear"]}`.
  - `absentMeansNull`.
  - `unknownStockBecomesModern`.
  - `navicStockOverridesOnlyStock`: Navic stock `rag` with Bindery pulp+blood gives rag+blood.
  - `navicEffectsEmptyListMeansNoEffects`: `[]` is not the same as null.
- [ ] **Step 2:** Gate build with pattern `paige.navic.reader.ReaderPaperStyleTest`. Expect FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Gate build. Expect PASS.
- [ ] **Step 5:** Commit: `feat(bindery): parse paperStock/paperEffects`.

### Task 5: Paper-styles index, download and storage

**Files:**
- Modify:
  - `composeApp/src/commonMain/kotlin/paige/navic/data/remote/bindery/BinderyApiClient.kt`: add `fetchPaperStylesIndexJson()` and `fetchPaperStyleFileBytes(sha256)`.
  - `BinderyUrlPolicy.kt`: URL builders.
- Create:
  - `composeApp/src/commonMain/kotlin/paige/navic/reader/ReaderPaperStyleRepository.kt`
  - `composeApp/src/androidMain/kotlin/paige/navic/reader/ReaderPaperStyleStorage.android.kt`: `<managed root>/reader-paper-styles/<sha256>.<ext>`, served through the existing `/reader-cache/` handler. It mirrors `AndroidReaderIllustrationStorage`, including atomic writes, and is never wiped.
- Test: `composeApp/src/commonTest/kotlin/paige/navic/reader/ReaderPaperStyleRepositoryTest.kt`

**Interfaces:**
- Consumes: `ReaderPaperChoice` from Task 4.
- Produces:
  - `data class ReaderPaperProfile(val stock: String, val effects: List<String>, val stockFiles: Map<String, List<String>>, val effectFiles: Map<String, Map<String, List<String>>>, val stockParams: JsonObject, val effectParams: Map<String, JsonObject>)`. File maps are role to URLs.
  - `suspend fun ReaderPaperStyleRepository.profileFor(choice: ReaderPaperChoice): ReaderPaperProfile`. It caches the index (with the last good copy persisted), downloads missing shas, and keeps the requested stock only when its `paper` role is fully present; otherwise it falls back to `modern`.

- [ ] **Step 1: Write the failing tests** with a fake client and storage:
  - `emptyIndexResolvesToModernWithoutRetryStorm`: two `profileFor` calls make one index fetch within the 6 h TTL.
  - `downloadsOnlyMissingShas`.
  - `offlineIndexFailureKeepsCachedProfile`.
  - `missingPaperRoleFallsBackToModern`.
  - `unknownEffectSkipped`.
- [ ] **Steps 2–5:** Run and expect FAIL, implement, run and expect PASS, then commit `feat(reader): paper-styles index, download and cache`.

### Task 6: Per-book Paper menu and "Match paper" highlight

**Files:**
- Modify:
  - `composeApp/src/commonMain/kotlin/paige/navic/reader/ReaderBridgeProtocol.kt` (`ReaderSettings`): add `paperStockOverride: String? = null` and `paperEffectsOverride: List<String>? = null`.
  - `ReaderPreferenceSettings.kt`: encode and decode them.
  - `PreferenceManager.kt`: `readerWhispersyncHighlightMatchPaper by preference(true)`.
  - `composeApp/src/commonMain/kotlin/paige/navic/ui/screens/reader/ReaderSettingsModePages.kt`: add a Paper section to the "For this book" page.
  - The highlight colour picker: add a "Match paper" chip. Picking a colour sets it false.
- Test: `composeApp/src/commonTest/kotlin/paige/navic/reader/ReaderPaperSettingsTest.kt`

**Interfaces:**
- Produces:
  - Per-book `ReaderSettings.paperStockOverride` and `paperEffectsOverride`, which feed `resolveReaderPaperChoice`.
  - `fun effectiveHighlightMatchesPaper(matchPaper: Boolean, colorArgb: Int): Boolean`.
- Migration: `matchPaper` defaults to true only when the stored colour equals `DefaultReaderWhispersyncHighlightColorArgb` (`0x66F6C343`).
- UI:
  - A stock chip row: Automatic (showing the resolved name), Vellum, Rag, Pulp, Modern, Polymer, Austerity.
  - Effect toggles: Automatic, Blood, Water, Soot, Wear.
  - The section lives only on the settings page, never on the reading page.

- [ ] **Step 1: Write the failing tests:**
  - `bookOverridesRoundTrip`.
  - `automaticIsNull`.
  - `existingCustomHighlightColourIsPreserved`: a stored `0x6638BDF8` means matchPaper is false after migration.
  - `defaultColourMigratesToMatchPaper`.
- [ ] **Steps 2–5:** Run and expect FAIL, implement, run and expect PASS, then commit `feat(reader): per-book Paper menu and Match paper highlight`.

### Task 7: Runtime rendering (blocked on the lab values)

**Files:**
- Modify:
  - `ReaderBridgeProtocol.kt`: add `paperProfile` to the settings payload, as JSON, with URLs.
  - `composeApp/src/androidMain/assets/reader/navic-reader-helpers.js` (around `readerSurfaceTextureVariantForPage` at ~471, and the theme opacities at ~640–720): use the profile's stock role lists when present, otherwise the built-in lists.
  - `navic-reader-paper-surface.js` and `passive-raster-prototype/production-raster-foliate-session.js` (~195–240): draw `paperMarksForPage` marks in the stain layer for both live pages and prepared rasters.
  - `navic-reader-overlay-paint.js`: when matchPaper is on, apply `paperHighlightStyle`.
  - Resting-page show-through, in the paper surface: the next prepared raster, mirrored and blurred, at `stockParams.showThrough`. Polymer uses the previous page unmirrored. It is absent when no raster exists.
- Test:
  - `ReaderRuntimePaperSurfaceTest.kt`: source-marker tests that the helpers import `navic-reader-paper-effects.js` and that the raster session calls `paperMarksForPage`.
  - Node tests extended for profile-driven asset selection: `readerStockAssetsFromProfile(profile, role) -> string[]`, which falls back to the built-ins.

- [ ] **Steps 1–5:** Write failing tests (node plus Kotlin source markers), run and expect FAIL, implement, run and expect PASS, then commit `feat(reader): paper stock, effect marks, show-through and paper-matched highlight`.
- [ ] **Step 6: Owned-emulator check.** A disposable D: AVD, a debug build, *I Am Legend*, 10 page turns. Confirm:
  - marks appear on about 1 in 7 pages;
  - seep shows on the next pages;
  - marks are identical after paging back;
  - the PDF is unchanged.

  Take a screenshot per step, then end the lease.

### Task 8: Curl reverse face (blocked on the lab values)

**Owner requirement (2026-11-30, relayed by eBook Backend):** "the curl animation in navic should be able to know when the background belongs to the current page or the next one so that the animation only moves the right layer". This binds Tasks 7 and 8:
- Each paper element belongs to the page that owns it: the stock variant, marks and seeps, edge overlays, wear (trim, chips, tears, dog-ear flap), foxing and show-through. All of it renders into that page's own layer and moves with the same transform as its text, during curl, drag and snap alike.
- The turning leaf carries its own front paper. Its curled-over back is the reverse of the same leaf: its stock mirrored, plus the mirrored seep of its own marks.
- The revealed page stays still and shows only its own stock and its own marks (seep k=1 included). Nothing from the turning page stays on it.
- The stack under a page (`drawLeavesUnder`, which shows through cuts and the dog-ear's missing corner) is a static layer beneath the turning leaf, never baked into the turning page's bitmap.
- Acceptance check: curl slowly a page with a fresh blood mark and a dog-ear. The mark and the flap ride the leaf and show mirrored on its back. The page beneath shows only its own paper and its k=1 seep.

**Files:**
- Modify:
  - `composeApp/src/androidMain/kotlin/paige/navic/ui/screens/reader/ReaderPageTurnBitmapSource.android.kt:1052`
  - `ReaderPageTurnBundleSource.android.kt:4376`: replace the flat `reverseFaceColorArgb` with a composed reverse bitmap.
- Create: `composeApp/src/commonMain/kotlin/paige/navic/reader/ReaderReverseFacePlan.kt`
- Test: `composeApp/src/commonTest/kotlin/paige/navic/reader/ReaderReverseFacePlanTest.kt`

**Interfaces:**
- Produces: `fun readerReverseFacePlan(profile: ReaderPaperProfile, pageMarks: List<ReaderPaperMark>, hasPageRaster: Boolean): ReverseFacePlan(stockTileUrl: String?, markLayers: List<ReaderPaperMark>, textAlpha: Float, fallbackColorArgb: Int)`.
- `ReaderPaperMark` is the Kotlin mirror of Task 1's mark shape. It arrives through the existing raster bundle metadata.

- [ ] **Step 1: Write the failing tests:**
  - `polymerHasNoSoakThrough`: markLayers empty, textAlpha is the polymer ghost value.
  - `marksMirroredAndScaledByPorosity`.
  - `noRasterMeansNoText`: textAlpha 0.
  - `modernWithoutFilesUsesFlatColour`.
- [ ] **Steps 2–5:** Run and expect FAIL, implement (plan in common, bitmap composition in androidMain, built once per prepared page and cached alongside the raster), run and expect PASS, then commit.
- [ ] **Step 6:** Owned-emulator curl check. Mid-curl, the back shows the mirrored text and stains. Then check the frame time against today's curl with the existing render-profile log.

**Task 8, as implemented (2026-12-02 revision of the steps above).** The plan predates v5 (7d bakes each page's own paper, marks and seep into its own raster), so `ReaderReverseFacePlan` and a composed reverse bitmap per bundle were dropped:
- Landscape spreads already meet the contract by construction: the rising leaf shows its own raster, its back shows the real next-left raster and the page below stays flat with its own raster.
- Portrait: the moving page used to fade to a flat `uReversePaperColor`. It now fades to the leaf's own back: its #58 split paper (every paper layer, no text) sampled mirrored, mixed with a 0.06 ghost of its own text (`REVERSE_TEXT_GHOST`). The paper is cropped like the leaf, kept at half resolution beside the leaf bitmap (`ReaderPlayLikeCurlReversePapers`) and handed to the renderer by logical page id at turn admission (`putPageReverses`, texture unit 3), like the living plates. Pages without a split paper (media pages, PNG fallbacks) keep the flat colour.
- The leaf finds its paper through the raster's paper reference, which must survive every way a page raster arrives: a decoded split raster attaches `header.reference`; a disk-hydrated copy carries it; the page shown at launch (a live snapshot whose durable split raster sits under an alias key, #62) adopts the alias entry's reference (`adoptAliasPaperReference`). A reference that arrives after the leaf was copied still builds the reverse (a pending map keyed by source bitmap). Emulator-verified 2026-12-02: forward pages and the launch page log `curl reverse papers recorded pages=2` and the leaf shows its own paper.
- Cut regions: the 2026-12-01 owner decision bakes filled cuts (leaves below) into the cached page, so in a curl they ride the leaf. Making them a static layer needs transparent cuts through the opaque curl pipeline; this conflicts with that later decision and is raised with the owner rather than built.

### Task 9: Release and tablet acceptance

- [ ] Bump the versionCode and version name, commit, tag and push. Verify the CI run, the sha256 and the signing cert.
- [ ] Tablet R52W60CFTRL over USB, step by step with screenshots, when the owner lifts the live-testing pause. Check:
  - *I Am Legend*: pulp + blood + wear;
  - *LotR*: vellum;
  - an SF title (Skyward): polymer;
  - *1984*: austerity;
  - the Paper menu override;
  - "Match paper" versus a custom highlight colour.

  Force-stop the app afterwards.
