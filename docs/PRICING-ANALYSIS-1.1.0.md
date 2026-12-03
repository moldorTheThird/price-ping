# Price Ping 1.1.0 - getting prices from stores that block apps, without keys or bot checks

Date of research and captures: 2026-11-28.

## Question
Target, Costco, Best Buy (and sometimes Amazon, Sam's Club) refuse automated readers, and their official APIs need enterprise accounts or keys.
Can the app get prices from them with **no outside setup**?

## Ruled out
* **Getting past a bot check / captcha** (solvers, stealth browsers, fingerprint tricks): not built. It is unreliable (breaks when the site changes), can get the app blocked, and conflicts with the sites' rules.
* **Slickdeals search feed** (`newsearch.php?...rss=1`): its robots.txt disallows `/newsearch.php?*rss=*` for automated clients.
* **Reddit feeds** (r/buildapcsales, r/deals): HTTP 429 / redirect to automated clients.
* **Retailer private APIs and paid data sets** (Apify, Bright Data): need keys, accounts or payment.

## Chosen route: the public deal feeds sites publish for readers
| Feed | URL | Why it is allowed |
|---|---|---|
| Slickdeals front page | `https://slickdeals.net/rss/frontpage` | advertised RSS feed; not covered by any robots.txt Disallow |
| DealNews | `https://www.dealnews.com/?rss=1` | advertised in the site's `<head>`; robots.txt allows it (crawl-delay 2 s is respected: one request per 10 minutes) |

Measured on the phone: 71 posts per check (25 + 46), no key, no bot check, about 90 KB, answered in under a second.

## How the posts are used (accuracy rules)
* Price, store, condition ("Refurb"), free shipping, Prime/membership/coupon needs are read from the post title and DealNews' `retailer` field.
* Skipped: no price, expired (DealNews `expires`, or "EXPIRED"), and prices like "$1500 or less / from $10 / up to" (kept as a range, so they never notify).
* Every post is tagged `community` and shown as **"Community-reported at <store> - confirm the price at the store"** (grey information line), plus lines for Prime / membership / coupon code when the post says so.
* **Never a measuring stick:** community posts are excluded from the market reference, so a wrong post cannot make real listings look average or expensive. Property: adding a community lead leaves every other listing's score and the market median unchanged (tested).
* Trust: source reliability 0.6, marketplace unknown.

## Low power
One fetch per check for all alerts, 10-minute shared cache, `If-None-Match` conditional requests, stale copy used on error. The existing store back-off applies, so an alert the feeds never match stops asking.

## Known limits
* The front-page feeds are small (about 70 posts) and curated, so they only help for popular products; a niche search will usually find no post. They complement the store readers, they do not replace them.
* Posts can be stale or wrong; hence the "confirm" flag and the exclusion from market comparison.

## Tests (all passing)
| Layer | Result |
|---|---|
| Desktop `DealFeedTest` (6): real captured feeds parse to sane priced listings, titles clean, ranges / expired / garbage handled, community leads never move the market, real feeds through the pipeline | 6/6 |
| All desktop tests (golden, corpus, property/fuzz, feeds) | 29 run, 0 failures (6 corpus tests skip without a phone capture) |
| In-app self-tests incl. 37 (feed parsing + invariants) and 38 (live feeds) | 38/38 |
| Live end-to-end on the phone: real alert vs 13 stores + feeds | feeds=71, 26 kept, no crash / ANR |
