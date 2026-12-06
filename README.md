# Price Ping (v2.7.0)

Android deal-hunting app: watches stores for the products you choose, scores every listing 0-100
(market price, price history, ease of purchase, recent drop) and sends a push when a deal beats your threshold.
Built for low background power use (one WorkManager job, no wake-locks).

## Install the app
Copy `PricePing-2.7.0.apk` to an Android 8.0+ phone and open it (allow "Install unknown apps" if asked).
If an older Price Ping signed with a different key is installed, uninstall it first.

## Build from source
Requirements: JDK 17, Android SDK (platform 34, build-tools 34.0.0).

1. Create `local.properties` containing `sdk.dir=/path/to/Android/sdk`
2. `./gradlew assembleDebug` (or `gradlew.bat assembleDebug` on Windows) -> `app/build/outputs/apk/debug/`
3. Signed release: create your own keystore and a `keystore.properties` next to this file:

        storeFile=../signing/your.jks
        storePassword=...
        keyAlias=...
        keyPassword=...

   then `./gradlew assembleRelease`. Without `keystore.properties` the release build uses the debug key.

## Notes
- Stores (17, plus public deal feeds from Slickdeals, DealNews, Ben's Bargains and TechBargains): eBay, Best Buy, Walmart, Amazon, Newegg, Target, B&H Photo, Micro Center, Costco, Sam's Club, Home Depot, Lowe's,
  Office Depot, Staples, Adorama, GameStop and Dell are read through their public search pages; specialist stores are only asked about products they sell;
  official APIs for eBay, Best Buy and Walmart can be switched on per store (needs your own free keys).
  A free Google Programmable Search key (100 lookups/day) is an optional fallback.
- When a store shows a captcha the app pauses it with back-off; it never tries to bypass bot protection.
  Use "Verify in browser" under Settings > Stores to complete a check yourself.
- Every listing also gets a Trust score (scam / wrong-item checks); final score = deal score x trust. Dismissed deals stay dismissed.
- Four tabs: Discover, Alerts, Deals and Reviews. Settings (with Stores inside) is behind the gear at the top of each.
- The app opens on Discover: public deal-feed posts ranked for the user's interests (`engine/Discover.kt`, pure).
- Personalized Discover (off until you turn it on, Settings > Discover): also ranks by what you search, watch, buy, open, save
  and hide (`engine/Taste.kt`, pure). The profile is worked out on the phone and is never sent anywhere; the activity file is kept
  out of Android's backup, you can see and remove what was learned, and turning it off deletes it. See `docs/RELEASE-2.5.5.md`.
- Alerts that stop changing are checked less often (switchable); Settings > Checking & battery shows a week of background work.
- `engine/DataManager.kt` + `engine/StoragePolicy.kt` keep storage under a user-set limit.
- Settings > Data & setup > Run self-test runs 84 checks (stores, captchas, bad data, dismissals, scam listings, store readers, feeds, verdicts, Discover, storage rules, review analysis, the storage cleaner, Discover search, merging alerts, purchases, Best Buy and Amazon live, DB upgrade).
- `lab/` is a plain-JVM module that compiles the app's pure extraction + scoring code so it can be replayed against saved
  store pages: `PP_SNAPSHOTS=<dir of saved .html> gradlew :lab:test`. The golden tests that need saved store pages (`lab/fixtures`, kept out of the repository) are skipped without them. `docs/RELEASE-2.7.0.md` (fewer bot checks, target prices, export and import), `docs/RELEASE-2.6.6.md` (each thing is announced once), `docs/RELEASE-2.6.5.md` (can't-buy deals don't score or notify), `docs/RELEASE-2.6.4.md` (missing pictures, sold-out deals), `docs/RELEASE-2.6.3.md` (a deal must be cheaper than usual), `docs/RELEASE-2.6.2.md` (pull to refresh brings unseen deals), `docs/RELEASE-2.6.1.md` (no names stored, eBay API fixes), `docs/RELEASE-2.6.0.md` (the 2.6.0 work and its limits), `docs/PRICING-ANALYSIS-2.1.5.md` (Newegg seller offers, bot-check pauses, Best Buy diagnosis, review model retune), `docs/PRICING-ANALYSIS-2.1.0.md` (eBay cheapest-first reading, price verification, the alert gate, spec-aware search, request pacing, chart dots), `docs/PRICING-ANALYSIS-1.9.5.md` (Discover views and scrolling, deal descriptions and codes, swipe, typo fixes, Amazon rate limits, review grades, haptics), `docs/PRICING-ANALYSIS-1.9.0.md` (purchases, buy-or-wait, other stores, duplicate alerts, Best Buy, Amazon), `docs/PRICING-ANALYSIS-1.8.0.md` (Discover search: sort, filters, typed filters), `docs/PRICING-ANALYSIS-1.7.0.md` (review analysis and its measured accuracy; section 9: 1.7.1 cleaner, Watch price fix, Amazon sign-in), `docs/PRICING-ANALYSIS-1.6.0.md` (Discover, haptics/motion, storage watcher), `docs/PRICING-ANALYSIS-1.5.0.md` (deal page, history, limits), `docs/PRICING-ANALYSIS-1.2.0.md` (feeds, upcoming sales), `docs/PRICING-ANALYSIS-1.1.0.md` (deal feeds) and `docs/PRICING-ANALYSIS-1.0.0.md` explains the 1.0 work (and `-0.9.4.md` the earlier pricing work).

## License and contributing
Price Ping is free to use, change and share for any **noncommercial** purpose under the
[PolyForm Noncommercial License 1.0.0](LICENSE). Selling it, or using it commercially, is not permitted.
(The source is available to everyone; because of the noncommercial condition it is not "open source" in the OSI sense.) Third-party items and the review model's data sources are listed in
[NOTICE.md](NOTICE.md). To build, test or send a change, see [CONTRIBUTING.md](CONTRIBUTING.md).
