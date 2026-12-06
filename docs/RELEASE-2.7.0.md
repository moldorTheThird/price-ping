# Price Ping 2.7.0

## Fewer bot checks (research notes and what changed)

Price Ping never solves, bypasses or disguises itself from a bot check. The research asked a different question: what makes a polite, ordinary app look like a flood of strangers, and which stores offer an official route instead?

What the research and a read of the code found:

- **A stale browser version.** Store requests said "Chrome 124" while the phone's browser engine is much newer. Sites compare the claimed version with what the page's own scripts and the connection show. Now the version is taken from the phone's real browser (still in Chrome's reduced form: no device model).
- **Cookies were thrown away.** The app sent cookies the hidden browser had, but never kept the ones a store set in reply, so every plain request looked like a new visitor. Cookies are now kept in the same jar a browser uses (and a signed-in Amazon session is left alone). New in Settings > Data & setup: "Clear store cookies".
- **"Slow down" was treated as a bot check.** A 429 (or a 503 with Retry-After) means "too many requests", not "prove you are human". It used to retry through the browser straight away and show a Verify button. Now the app stops, waits as long as the store asked (1 minute to 6 hours) and shows "resting until...".
- **A refused request was followed by a second one.** When a store refuses the plain request but answers the on-device browser, the app now remembers that for 3 days and goes straight to the browser: one request per search instead of two.
- **Product pages after a block.** A bot check on a search now also pauses the app's background product-page reads at that store, and the pause grows (25 min, 50, 100... up to 6 h) if it keeps happening, and survives the app restarting.

Not changed: the pacing between requests (2.5-4.5 s per store), the daily limits, and the rule that a real check is left for you to complete yourself.

Official routes already in the app (Settings > Stores): eBay Browse API, Best Buy Products API, Walmart affiliate API, Google lookup. Kroger offers a free grocery API but covers one chain's per-store prices; Amazon's replacement for its old product API is for affiliates with sales; Target and Newegg have none for apps. Details: issue #1 and #2.

Measured: only that the code paths work (lab and phone self-test). Whether stores show fewer checks needs a few weeks of real use; the Stores page and the check log show it.

## Issues
- #11 "Clear deals & price history" now also clears quiet-alert streaks, store health, remembered price checks, stock notes and the work tally.
- #12 A store that never shows its results to apps no longer turns every alert card red (Stores still says it).
- #13 Backups: the in-app browser's sessions, recent searches and developer captures are left out; store API keys are stored encrypted with a key that stays on the phone.
- #14 Export alerts and settings / Import from a file (Data & setup). No keys or sign-ins in the file; importing adds only what is missing.
- #15 Target price: optional "tell me at or under $X" per alert (price with shipping), pings whatever the score. Wrong items, sold-out and unverified listings are still left out, and it is announced once, again only when cheaper.

Database version 10 (one new column); alerts are kept when updating.

Tests: lab 231, screen and migration 9, on-phone self-test 87.
