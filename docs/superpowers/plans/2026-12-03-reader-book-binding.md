# Reader Book Binding Implementation Plan

**Goal:** draw the owner-agreed binding lab (docs/superpowers/prototypes/reader-book-binding) in the reader: the open case around the pages, its kit art tinted by the cover, case wear from the paper effects, page-block leaf edges that follow book length and progress, gutter and headband; the page curl shows the same case.

**Spec:** the lab file is the spec (values agreed 2026-12-02/03: 24 px frame; CASE_WEAR_SCALE wear 1 / liquid 2 / burn 2; page-block screen scale 10% for every preset; board presets as in the lab; leather orange spots only in the wear art; paperback burnt art with burn). Paper plan v5 (Bindery docs/paper-plan.md) carries the kit.

## Global constraints
- Kit art never enters the public Navic repo: it comes from Bindery's paper plan (`binding.files`, roles `kit-<piece>[-mask|-worn|-burnt]`) through the sha-addressed paper-style storage.
- A book without a kit (no plan, menu stock the plan lacks, incomplete download) keeps today's board strip.
- A book without paper effects has a clean case. Burn = soot only (dark, local zones).
- Values stay the lab's; no new tuning without the owner.

## Stages
1. **Kit delivery** — Bindery (eBook Backend thread) adds optional `binding` {kit, frame, hinge, cap, spineWidth, height, band{t,r,b,l}, burnt, files[]} to /opds/books/{id}/paper-plan. Navic: `decodeReaderPaperPlan` collects `binding.files`; `readerPlan` stores them and emits `binding` with `images` role→URL only when left/spine/right are all stored and the plan's stock is drawn (ReaderPaperStyleRepository.kt, tests in ReaderPaperStyleRepositoryTest). DONE in code (Navic side), Bindery pending.
2. **Book pages to the reader** — Bindery sends `binding.pages` (OPDS numberOfPages) inside the kit block, so the count reaches JS with the plan; JS port of `bookThicknessFraction` (6%/100 pp, 6–60%, fallback 300).
3. **Settled binding layer (JS)** — new navic-reader-binding.js ported from the lab `render()`: frame (24 tablet px scaled to the screen), kit pieces via border-image + mask + `color` tint, worn/burnt pieces by `caseWearLevel`, soot zones, leaf-edge blocks (min block, bottom, leaf lines, progress split), headband, gutter signature flattening. Pages shrink inside the frame + blocks (`readerSurfacePageDecorationGeometry` gains the binding insets). Replaces `readerSurfaceBackCoverBackground` when a kit is present. Host tests pin geometry numbers from the lab (Way of Kings 1010 pp half-read ≈ 45 px per side at 2960 px).
4. **Curl consistency** — the native curl's uncovered background becomes a board bitmap (rasterised binding layer for the current geometry/tint/progress) in place of `glClearColor` (PageMaterial + PageRenderer.clearUncoveredBackground); `pageBackingRectInHost` matches the narrower page boxes.
5. **Emulator acceptance** — Hobbit / Way of Kings / a pulp and a burnt book: settled view and slow curl show the same case; measure frame, block and soot numbers against the lab; then signed release and the tablet check.

## Review focus
- Landscape spread and portrait single page (portrait: one board edge on the fore-edge side).
- Fixed-layout PDFs and cover pages (no binding over the shell cover).
- Book with no Bindery page count (fallback 300) and very short books (min block).
- Menu stock override and offline first open (kit missing → plain board, no blank frame).
- Curl over the first and last spread (block widths at progress 0 and 1).
