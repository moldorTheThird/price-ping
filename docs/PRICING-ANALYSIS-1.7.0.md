# Price Ping 1.7.0 - Review analysis (fake, paid and bot-written reviews)

Date: 2026-11-29. Test phone: Android 17 (API 37). Database v6 -> v7 (adds the `reviews` table; nothing else changes).

## 1. What it does
Price Ping reads a product's customer reviews, looks for the patterns of deceptive, paid and machine-written reviews, and
gives the product a **review trust score** (0-100, graded A-F) with a plain-language explanation of every finding. It shows up:

- **On every deal page** (a card under the live price): checked automatically when the deal is opened (Settings > Reviews), using
  the same product-page download as the live price, so no extra page load for most stores. Tapping it opens the full report.
- **In a new Reviews tab**: paste a product link (or share it from any store app: Share > Price Ping), or **paste reviews** copied from any site
  (for stores that show reviews only to signed-in shoppers, like Amazon). Recent checks are listed with their grade.
- **In deal scores (optional)**: Settings > Reviews > "Reviews in deal scores" Off / **Light** (default) / Strong.
- **In the background (optional)**: the 2 best new deals per check get their reviews checked quietly (readable stores only, once a week per product).

## 2. Where the reviews come from (no sign-in, no bot-check bypass)
| Store | What the app reads |
|---|---|
| Walmart | Product page review data (rating, 1-5 star counts, ~10 reviews with dates, Verified Purchase and Incentivized Review badges, syndication) **plus up to 3 of Walmart's public newest-first review pages** -> 30 newest reviews |
| Best Buy | The reviews its page publishes for search engines (schema.org, ~5) and the overall rating. Best Buy answers only the in-app browser, so it is checked when a deal is opened, not in the background |
| B&H, Micro Center | schema.org reviews (2-4) and rating; B&H marks promotion-collected reviews ("[This review was collected as part of a promotion.]") |
| Newegg | Review titles, stars, authors and dates from the mobile page (titles only, so they count half towards confidence) |
| Amazon | Rating, rating count and Amazon's own "Customers say" themes. **Full reviews are shown only to signed-in shoppers**, so the app says so and offers paste instead (the app never signs in for you) |
| Any shop publishing schema.org / microdata reviews | Those reviews and the aggregate rating |
| Pasted text | Split into reviews by star lines ("5.0 out of 5 stars", "Rated 4 out of 5", "★★★★☆") or blank lines; reviewer, date, "Verified Purchase", "Vine Customer Review of Free Product" are read; buttons ("Helpful", "Report") and variant lines ("Size: 1TB") dropped |

A page that shows a bot check stops the check ("open the page, copy the reviews and paste them") - it is never worked around.

## 3. The analysis (`engine/ReviewAnalysis.kt`, pure, lab-tested)
Start at 88; warnings subtract, reassurances add (at most +10); 0-100. A 85+, B 70+, C 55+, D 40+, F below.

| Signal | Rule (simplified) | Impact |
|---|---|---|
| Written for a reward | store label or text ("received this product free", "in exchange for my honest review", Vine, promotion label) | -(6 + 40 x share), max -25 |
| Not verified | >=40% unverified among reviews the store marks (brand-syndicated reviews excluded: they can't be verified) | up to -15 |
| Copy-paste reviews | identical text or 3-word-shingle Jaccard >= 0.5 | -8 per group (+2 per extra copy), max -25 |
| Scripted wording | the same unusual 6-word phrase in 3+ different reviews (store labels are stripped first) | -6 / -12 |
| Bot-like wording | share of reviews the wording model flags (see 4) >= 15% and >= 3 reviews | -80 x (share - 8%), max -25 |
| Stars vs words | review text says the opposite of its stars, >= 2 and >= 12% | up to -10 |
| Review burst | >= 5 reviews and >= 35% of dated reviews within 3 days, 3x the normal rate, spread >= 14 days | -6 to -24 |
| Wall of 5 stars | >= 90% five-star with <= 6% in 2-4 stars (>= 30 ratings) | -8 |
| Love-it-or-hate-it | >= 55% 5-star, >= 12% 1-star, <= 20% in between | -6 |
| Recent drop | newest reviews average >= 0.7 stars below the overall rating | up to -15 |
| Same reviewer | a username repeated, or a name repeated within a week / with shared wording (store placeholders like "walmartcustomer" and common first names months apart don't count) | -6 each, max -12 |
| Different product | 30%+ of reviews describe another kind of product (merged listing / "review hijacking"), with product-word groups so "drive" = "SSD" | -15 |
| Brand-collected | >= 50% syndicated from the brand's site | -3 |
| One-liners | most reviews under 6 words | -3 |
| Reassurances | verified buyers >= 90% (+3), detailed first-hand reviews (+4), honest criticism present (+3) | max +10 |

**Confidence**: high with 20+ substantial reviews, medium 8+, low 3+ (or a 50+ rating breakdown); with fewer the report says
"Not enough reviews to judge" and gives no grade. **Adjusted rating**: the rating with suspect reviews counted less (reward 0.4,
bot-like 0.35, copies 0.25, scripted 0.6, burst 5-stars 0.7), shifted from the store's average.

## 4. The wording model (TextCues) and how accurate it is
18 language cues per review, chosen from deception research (Ott et al. 2011/2013) and machine-review research (Salminen et al. 2022):
length, one-liners, concrete specifics (numbers, units), time-of-use, generic praise, first-person and "sales" second-person voice,
exclamations, capitals, criticism, repetition, stars-vs-words, sentence length, comparisons, people/context, word length, commas,
and stock AI phrases ("game-changer", "Whether you're...", "I couldn't be happier"; weighted by hand, absent from the older data).
Weights were fitted with logistic regression in the desktop lab (`gradlew :lab:run --args="reviewtrain <csv> <ott dir>"`) on
70% of the Salminen data (20k GPT-2 + 20k real Amazon reviews) plus half of Ott's corpus (400 + 400 hotel reviews), and measured on the rest:

| Held-out data | AUC | At the shipped threshold (0.72) |
|---|---|---|
| Salminen: machine-written vs real Amazon reviews (12,130) | **0.80** | precision 88%, recall 30%, false alarms on genuine reviews 4.0% |
| Ott: human-written deceptive vs truthful hotel reviews (800) | **0.69** | precision 85%, recall 3%, false alarms 0.5% |

So a single flagged review means little; the product-level signal needs many. In sets of 20 reviews, genuine sets average 4% flagged,
sets that are all machine-written 30%. On whole review sets built from held-out data (25 reviews, no store labels, so wording only):

| Review set | Mean trust | Graded C or worse |
|---|---|---|
| all genuine | 91 | 0% |
| half machine-written | 84 | 3% |
| all machine-written | 71 | 43% |

The strongest evidence is what the store itself marks (reward/promotion labels, verification) and patterns across reviews (copies,
bursts, repeated reviewers); wording is supporting evidence. Modern AI-written reviews read fluently, which is why stock-phrase and
cross-review checks matter. **A grade is a guide, not proof** - the report says this.

## 5. Deal scores
`ReviewAnalysis.dealFactor`: trust 80+ never lowers a score; below that the score is lowered in proportion (Light up to 15%, Strong up to
35% at trust 20 or lower), scaled by confidence (low 0.5, medium 0.8, high 1.0). Grade A (88+) adds up to 3% (Strong 4.5%). With Strong,
a deal whose reviews look unreliable (trust < 35, medium+ confidence) is shown but never pushed. The score before reviews is kept in
the breakdown, so changing the setting re-scores every deal instantly; the deal page's "How this was scored" shows
"Reviews: grade C (62/100) x 0.94 = final 66".

## 6. Storage
`reviews` table (one row per product, report JSON a few KB). Caps (at 50 MB): 300 checks, 90 days (checks of deals still showing are
kept); stricter when the database nears its limit. Settings > Storage & data lists "Review checks". The web cache is now also trimmed when
the app goes to the background (deal pages and review checks fill it between checks: 58 MB -> 26 MB on the phone).

## 7. Tests
| Layer | Result |
|---|---|
| Desktop lab | 83 tests, 0 failures (6 snapshot tests skip without a capture, and the research-data test without the data set). New ReviewAnalysisTest 10: real store pages (Walmart, Best Buy, B&H, Micro Center, Newegg, Amazon) and Walmart's review page, reports and their round trip, organic vs campaign sets, different-product detection, common names and store placeholders, store labels and syndication not double-counted, pasted Amazon text, deal factor and link cleaning, and the research-data test (with `PP_REVIEW_DATA`) |
| In-app self-tests (Android 17) | 57/57. New 53-57: grades, pasted text, storage + scoring + caps on a scratch database, live Walmart check (30 newest reviews), live Best Buy check; 51 now checks the v7 upgrade, 52 measures storage after the cache trim |
| On the phone | share a Walmart link -> report (30 reviews, C); deal page card (Best Buy, A, deal score re-scored live); Office Depot (no reviews) -> "Paste reviews" hand-off; pasted Amazon-style text with planted copies, Vine reviews and AI phrasing -> F with every pattern found; background check of a top Frosty SWIRLi deal; delete / clear-all confirmation; no crash or ANR |

**Refined during testing** (found on real pages): store placeholder names ("walmartcustomer") and common first names were counted as one
reviewer; B&H's/Walmart's promotion label looked like a shared script; brand-syndicated reviews were counted twice (unverified + brand);
"drive" on an SSD listing looked like a different product; Newegg title-only reviews gave too much confidence; store names in titles;
the deal page showed the score from before the review check; Best Buy needs the in-app browser.

## 8. Known limits
- Amazon reviews need pasting (signed-in only). Best Buy, B&H and Micro Center publish only a handful of reviews in the page, so their
  grades are usually low-confidence.
- Text cues are tuned on English reviews.
- The analysis can't see reviewer histories, IP data or deleted reviews the way the stores themselves can.

## 9. 1.7.1 (same day): fixes from first use, the storage cleaner, Amazon sign-in

**Watch price (Discover).** The confirmation was posted but drawn *under* the full-screen pick page, so nothing seemed to happen, the button
never changed, and every tap created another identical alert. Now: all messages are drawn above every page (deal, pick and review pages
included); the button turns into **Watching** as soon as an alert with the same search words exists (with a line naming the alert and its
price cap; tapping it opens the Alerts tab); a second tap, a double tap, or a new alert identical to an existing one (same words,
exclusions, price range, condition and stores) is refused with a message. Existing duplicates are left for the user to delete.

**Checks asked for during a check.** "Check now" or a new alert while a check was running did nothing (a new alert stayed "Checked never"
until the next background run). Now the request runs as soon as the current check finishes, with a message saying so.

**Storage: a cleaner, not a squeezer.** 1.6.0/1.7.0 had *global* caps (2,000 deals, 60,000 price readings) and halved them when the database
neared 50 MB - with many alerts that would have deleted deals the alerts were showing and recent history. Now:

| | |
|---|---|
| Limit | **Auto** (default): 60 MB + 10 MB per alert, 60-500 MB; or 100 / 250 / 500 MB. Old 25/50 MB settings become Auto |
| What is removed | deals no store has shown for 30 days; deals of paused alerts not seen for 30 days; price history of listings that no longer exist (after 30 days, the alert's market line stays); history older than 365 days (older history thinned to daily, then weekly, low/high as before); everything of deleted alerts; Discover posts gone for 4 days, "not interested" after 60; review checks after 90 days or 7 days after their deal is gone (links and pasted reviews the user checked stay until 90 days) |
| Per alert, not global | up to max(300, 3 x deals shown) deals and 1,500 dismissals per alert - 3 alerts and 60 alerts are treated alike |
| Near the limit (90%) | old data goes sooner (7 days instead of 30, history beyond 180 days) - never what an enabled alert shows, the last 30 days of history, saved picks, alerts or settings |
| When | its own daily background job (**CleanupWorker**: while the phone is idle, battery not low, independent of alerts), plus a safety net after checks if it hasn't run for 2 days; the web cache is still trimmed after every check and when the app goes to the background, now never touching the browser engine's cache bookkeeping files (index, lock, log, database files) |

Self-test 58 builds 30 alerts x 100 shown deals plus stale data and applies the *stricter* near-limit rules: all 3,000 shown deals stay;
the paused alert's 40-day-old deal, the gone deal and the vanished listing's history are removed; live history and the market line stay.

**Amazon sign-in (optional).** Amazon shows full reviews only to signed-in shoppers, so signing in does fix it. Settings > Reviews >
**Amazon account** opens Amazon's own sign-in page in the app's browser; the password goes only to Amazon. Afterwards, when the user checks
an Amazon product (deal page or Reviews tab - never in the background), up to 3 of Amazon's newest-first review pages
(`/product-reviews/<ASIN>?sortBy=recent`) are loaded in the app's browser with that session and analysed like Walmart's. A session that has
ended or a check page stops the reading and says so; "Sign out" removes the Amazon cookies. Caveat shown in the setting: Amazon's terms
discourage automated reading, so this is opt-in, light (only on request, 3 pages) and at the user's discretion. The reader is tested on
markup modelled on Amazon's review cards; it has not been run against a live signed-in page (that needs the user's own account).

**Other fixes found in the review pass:** a link shared to Price Ping while the app was closed could miss the jump to the Reviews tab;
"Clear all" in the Reviews tab queued one Undo message per check; the deal check's own housekeeping cut price history at 180 days,
contradicting the 365-day policy (the cleaner now owns all deletion); self-test 25 failed when a real check was using the browser at the same
time (it now reports the wait instead of failing).

**Tests:** desktop lab 84 (new: Amazon review pages, the new storage policy), in-app self-tests 58/58 on Android 17 (new 58), and on the
phone: Watch price -> message on top of the page, button "Watching", tap -> Alerts tab, first check ran at once; Storage screen shows
"Auto (110 MB)" for 5 alerts and the cleaner's rules.
