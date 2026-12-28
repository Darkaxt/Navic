# Development notes

Rules and traps that the code alone does not make obvious. Status and open work live in GitHub issues (reader hub: #91); the release procedure is in [RELEASE.md](../RELEASE.md).

## How the reader must behave

- "Ready" means free browsing: page turns only use prepared pages. Preparation UI belongs at open or chapter entry, never on a page being read. A state that blocks browsing shows the full preparation panel, not a pill.
- Prepare only when something is missing. Jumps inside stored pages, the keyboard and the search dialog must not invalidate anything.
- Whispersync: the eBook leads. Narration stops after the last visible word and continues on the next page; the "Page boundary" setting chooses between pausing and turning the page automatically. Audio pauses during a curl and resumes once the new page has settled. Ordinary taps, drags and page turns are not "jump to this sentence" requests.
- Landscape spreads are the main layout. Portrait is an extra check, not a substitute.
- Books with a binding take block thickness from the reader's own page count. The library's 3D cover keeps the catalogue's page count.

## Page images and caches

- Bump `ReaderContentRenderRevision` whenever page pixels change. It is mirrored in `navic-reader-page-turn-preview.js` and pinned by `ReaderContentContrastLiftTest` and `ReaderIllustrationPlateSourceTest`. Kotlin-side render changes bump `ReaderPageRasterSchemaVersion`.
- Everything that changes the page count must be in `readerPaginationRenderState`. That function is a whitelist: a missing field makes two layouts share one cached profile, and preparation fails with a page-count mismatch. Do not bump the profile version for anything else, because every book is then measured again.
- Paper is drawn under the content. An opaque picture hides it, so printed images become ink on transparency. A `multiply` fill on a transparent canvas is just the fill colour: shading belongs in the layer below, not above the text.
- Live captures are software draws and cannot read a GPU-backed canvas. Create paper canvases with `willReadFrequently: true`.
- Large images inside styles must be `blob:` URLs. Multi-megabyte `data:` URLs doubled the cold-open time.
- PlayLikeCurl refuses page bitmaps whose `hasAlpha()` is true and logs only `reason=BITMAP`. Call `setHasAlpha(false)` on opaque renders; pages with cut regions keep their alpha.
- Snap spine, gutter and page edges to device pixels in both the page and the curl, or a thin seam appears at the fold.
- A log line `split=false paper=false` is normal for live captures and plates. Judge by pixels.
- The closed cover before page 1 is a real curl page drawn from the cover view's own pixels (`closed-book:<leaf>`). It is never a page number and never saved as a position. Show the cover before hiding the curl surface, or page 1 flashes.
- At startup the app deletes everything in `files/reader/reader-page-rasters/` that is not the current schema folder. For a cold-open test, move the cache out of that folder (for example to `files/reader/raster-backup-v1`), and check that the copy exists before removing the new one.

## Preparation and page turns

- Every deferred outcome needs a real event that resumes it, and every retry needs a limit. Otherwise the reader waits forever.
- For each stage (preparation, capture, repair, deck, handoff) name who owns it, how it can end, and what restarts a deferred result. Give each deferral its own name instead of a generic "not ready", so the log shows what it waits for. If nothing can restart it, make it a visible failure.
- For a reader bug, fix the cause and also find why the stage's rules let it through; cover that gap with a test of the event order. If bugs keep appearing at one boundary, review the whole boundary instead of patching callbacks one by one.
- Do not drop a swipe because the previous turn is still settling. Queue it, and replay it only when the deck is ready.
- Hiding the curl surface shows the live page, which may be one page behind. Hand a visible surface to the next gesture instead.
- A stored page or cover that survives an app update is by design: the render-asset digest decides, not the install time.

## Vendored code

- Any edit under `assets/reader/vendor` needs its hash updated in `vendor/manifest.json` (`scripts/update-reader-vendor-manifest.ps1`). See [reader-vendor-assets.md](architecture/reader-vendor-assets.md).
- Any edit under `third_party/playlikecurl/karackencurllib` must first be committed to `Darkaxt/PlayLikeCurl`. Then update `third_party/playlikecurl/candidate-source.json` (blobs, commit, `sourceManifestSha256`) and the `$expectedCandidate*` values in `scripts/verify-playlikecurl-snapshot.ps1`. The digest is the SHA-256 of the sorted `mode blob <sha>\t<path>` lines, joined with LF plus a final LF.
- Source tests pin some JavaScript strings, and `ReaderController.kt` must stay under 700 lines. Search `*Test.kt` before renaming.
- Compose string resources do not unescape `%%`. Pass the finished text, such as `13%`, as an argument.
- The repository uses LF line endings.

## App data

- ViewModels are scoped to the Activity and survive tab changes. A list that reloads on return comes from a screen effect or a cold query, not from a recreated ViewModel. List screens observe Room, and network sync writes to Room in the background.

## Music player and artwork

- By default, artwork comes from Aurral first and Navidrome's own cover last, decided per item: an album without Aurral art must still show its Navidrome cover. `CoverArt` only draws; the choice belongs in `resolveStaticArtwork`.
- For cut-off or skipped songs, start with the playback ledger (Settings > Developer > Copy playback ledger). It keeps one line per song: played time, source, stalls, and why it ended. Then read the `PlaybackDiagnostics` log events (`stream-*`, `seek-*`, `offline-*`, `media-item-transition`).
- Navidrome answers `HEAD` on `/rest/stream` with 405. Probe with a one-byte ranged `GET`.
- Cached byte counts stay at zero until a whole cache fragment closes. Use the live cache writer's progress to decide whether a song is ready.
- Room `REPLACE` on a parent row deletes its children through the cascade. Use `@Upsert` for playlists and other parents.
- `AndroidMediaPlayerViewModel` has a line limit enforced by a test. New player logic goes in the playback service or its own class.
- Pass list rows only the state they need. Progress ticks must not recompose rows, bars or whole screens; `PerformanceAntiRegressionGuardTest` and `CacheAntiRegressionGuardTest` pin the known cases.

## Debugging the reader

- Find the failing layer before changing code: app, WebView, emulator or host. Dumping the view hierarchy (`dumpsys activity top`) has settled "blurry page" and "stale page" reports faster than theories about the renderer.
- In debug builds, forward `localabstract:webview_devtools_remote_<pid>` with adb and use the DevTools protocol. There are two WebViews: the live reader and the offscreen page renderer. `NavicReaderBridge.dispatch({type: 'goToProgress', progress})` jumps to a page.
- Useful log tags and lines: `reader-preparation` (`durationMs` is the open time), `living-plates show`, `PlayLikeCurl ... relocation dispatched`. Rejected live pages are written to `cache/reader-diagnostics` in debug builds.
- To exercise renderer loss, kill the WebView's sandboxed process on a rooted emulator. The reader must rebuild in place.
- Remove tokens from logs before sharing them: music URLs carry `u`, `t` and `s` parameters.

## Emulator and tablet

- Host tests are guard rails. Reader work is accepted by opening a real book and turning pages forward and backward, jumping, minimising and restoring. The emulator comes first, the tablet decides.
- The emulator renders in software: preparation is several times slower, its H.264 decoder can paint green areas on living plates, and the guest can crash on heavy pages. Do not treat its timings or colours as acceptance, and discard anything captured after a crash.
- `accelerometer_rotation` returns to 1 after boot. Set it to 0 in the same command as `user_rotation`. Tablets on Android 16 ignore an app's rotation request, which the emulator does not show.
- Full-size screenshots of a reader page can exceed 4 MiB: write them to a file on the device and pull it.
- After a render revision bump the first chapter prepares slowly. That is expected.
