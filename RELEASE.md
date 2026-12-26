# Releasing the Darkaxt/Navic fork

The fork is Android only and releases from `master`. GitHub Actions builds and signs; a locally built or debug-signed APK is never a release.

## Version

- Plain semver, `vX.Y.Z`: patch for fixes, minor for feature batches. v2.0.0 is kept for the eBook reader being fully functional.
- `versionCode` goes up by 1 each time. Both values are in `androidApp/build.gradle.kts`, and the tag must equal `versionName` (CI checks it).
- Upstream also uses `v1.x` tags: check that the tag is free. Published tags and assets are never replaced; fix forward with the next version.

## Before tagging

Local Gradle does not run everything CI runs. Run these first; a stale record fails the release build:

```powershell
pwsh -NoProfile -File scripts/test-reader-vendor-assets-verifier.ps1
pwsh -NoProfile -File scripts/verify-reader-vendor-assets.ps1
pwsh -NoProfile -File scripts/test-playlikecurl-snapshot-verifier.ps1
pwsh -NoProfile -File scripts/verify-playlikecurl-snapshot.ps1
node --test scripts/reader-js-tests/*.test.mjs
```

- `./gradlew :composeApp:testAndroidHostTest -Pnavic.musicTests=true` is the filter CI uses. A plain `--tests` run can miss its source tests.
- Reader changes: run the reader host tests, plus `:third_party:playlikecurl:karackencurllib:testDebugUnitTest` when the curl library changed. `docs/development-notes.md` lists the other records a reader change must update.

## Release

1. Bump the version in a `Release vX.Y.Z` commit, push `master`, then push the tag.
2. The `Build Navic` workflow tests, signs, verifies and publishes. If Robolectric fails to download its jars (`MavenArtifactFetcher`), run `gh run rerun <id> --failed`.
3. Download the published APK. Check its checksum, `versionName` and `versionCode`, and that the signer's SHA-256 is `ebbe97087182d720ffcb5125b1050e8adccc5db25b23b5b73c9495b9eaa1dae7`.
4. Put the result and any remaining device check on the issue it belongs to. Reader checks go to the hub, #91.

The iOS build and the AltStore publish run only in the upstream repository.
