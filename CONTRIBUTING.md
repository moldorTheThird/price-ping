# Contributing to Price Ping

Thanks for helping. Bug reports, store-reader fixes and accessibility work are especially welcome; the open issues are a good start.

## Ground rules

- **Never bypass bot protection.** No captcha solving, no tricks to get around a bot check or a block. When a store says no, the app
  backs off and tells the user. Pull requests that change this will be closed.
- **Be gentle with the stores.** Keep the request spacing (`HostPacer`), the result cache and the back-offs. Don't hammer a site while
  testing: Best Buy and others throttle after a burst of reads, which also makes your test results wrong.
- **Never commit private data**: signing keys, `keystore.properties`, `local.properties`, API keys, or saved web pages. A page captured
  from a real browser contains your location, IP address and session ids, even when you were not signed in.
- By contributing you agree that your work is released under the [PolyForm Noncommercial License 1.0.0](LICENSE).

## Set up

Requirements: JDK 17 and the Android SDK (platform 34, build-tools 34.0.0).

1. Create `local.properties` with `sdk.dir=/path/to/Android/sdk` (optionally `dh.buildDir=...` to put build output elsewhere,
   for example outside a synced folder).
2. Point `JAVA_HOME` at your JDK 17.
3. `./gradlew assembleDebug` (`gradlew.bat` on Windows). Without `keystore.properties`, release builds are signed with the debug key.

## Where things are

| Path | Contents |
|---|---|
| `app/src/main/java/com/dealhunter/app/net` | Fetching, per-store readers, price text, product and review pages |
| `app/src/main/java/com/dealhunter/app/engine` | Scoring, matching, alerts, reviews; the in-app self-test (`SelfTest.kt`) |
| `app/src/main/java/com/dealhunter/app/ui` | Jetpack Compose screens |
| `lab/` | Plain-JVM module that compiles the Android-free engine files for fast tests and model training |
| `docs/` | Design notes and measurements per release |

An engine file the lab should test must have no Android imports and be listed in `engineFiles` in `lab/build.gradle.kts`.

## Test

**Desktop tests**: `./gradlew :lab:test`

Some tests use saved store pages in `lab/fixtures/`, which is not in the repository, and are reported as skipped without it. To run
them against your own captures, save pages under the file names the tests ask for (shown in the skip message), or set
`PP_SNAPSHOTS=<folder of saved .html>` for the snapshot replays. Keep those files local. If a change fixes a store reader, add a test with
a **small hand-written snippet** of the markup (see `lab/src/test/kotlin/Release215Test.kt`) instead of a captured page.

**Screen tests**: `./gradlew :app:testDebugUnitTest` draws the shared screen pieces on the desktop (Robolectric, no phone or
emulator) and checks what they say to a screen reader, what can be tapped, and how they cope with very large text.

A GitHub Actions workflow that runs both on every push and pull request is ready in `docs/ci/tests.yml`; it is not switched on until it
is copied to `.github/workflows/`.

**Skipped desktop tests**: seven or more tests report as skipped without local data. Their data is either captured store pages
(`lab/fixtures/*.html.gz`, `PP_SNAPSHOTS`) or the review data sets (`PP_REVIEW_DATA`); none of it is in the repository.

**On-device self-test**: install the app, then Settings > Data & setup > Run self-test. Several checks read live stores, so they need a network
connection and can fail when a store throttles or changes; say which failed and why in your pull request.

**Review model**: `lab reviewfit` retrains `TextModel.kt`. It reads data sets from the folder in `PP_REVIEW_ROOT` (see
`lab/src/main/kotlin/ReviewData2.kt`; licences in [NOTICE.md](NOTICE.md)). Report detection and false-positive rates, before and after.

## Pull requests

1. One topic per pull request, with a short description of the problem and how you checked the fix.
2. Run the desktop tests; run the self-test if you changed anything the app does.
3. For price or store-reader changes, include the store, the search used, and what the page showed versus what the app read, as text.
4. Match the surrounding code style. User-facing text should be plain and honest about what is not known.

## Reporting bugs

Open an issue with the app version, Android version, the store, what you searched and what you expected. Check screenshots for your
name, address or ZIP code before attaching them.

## Releases (maintainers)

Bump `versionCode` / `versionName`, pass both test sets, build the signed APK and source zip (without signing files or captured pages),
record their SHA-256 in the release notes, then publish a GitHub release tagged `vX.Y.Z`.
