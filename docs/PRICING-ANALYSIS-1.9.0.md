# Price Ping 1.9.0 - Bought, buy-or-wait, other stores, duplicate alerts, Best Buy, Amazon

Date: 2026-11-30. Test phone: Android 17 (API 37). Database v8 (new `purchases` table, migration 7 -> 8).

## 1. Duplicate alerts (`engine/AlertDedupe.kt`, pure, lab-tested)
Alerts are grouped by their search words, normalised: case, word order, plurals ("headphones" = "headphone"), units glued to numbers
("1 TB" = "1TB"), inch marks (`2.5"` = "2.5 inch" = "2.5in"), and filler words dropped. Excluded words must match too.
- **SAME**: also the same price range, condition and stores (the 1.7.0 Watch-price bug made these: two "Cordless LED Desk Lamp").
- **SIMILAR**: same words, different settings; the card lists the differences ("price: any price vs up to $150").
Different words are never grouped ("Frosty Swirli" vs "Frosty Swirli Deluxe"). The Alerts tab shows a card with **Merge into one** / **Not now**
("Not now" is remembered per group until the alerts change). Merging (`AppDb.mergeAlerts`, one transaction) keeps the chosen alert's settings
(the oldest by default: it has the longest history), moves the others' deals (the kept alert's own row wins on a clash), price history
(readings taken in the same run are not doubled), dismissed deals and purchases, keeps the alert on if any was on, then deletes the others.

## 2. "I bought this" (`engine/PriceProtection.kt` pure + `engine/PurchaseWatch.kt`)
On any deal page (alert deal or search result): price paid (before tax and shipping), when (today, yesterday, 3 days, a week ago), days to
watch (pre-filled from the store's usual window), and optionally pause the alert. Store windows (late 2026, checked online; the app always
says "check the store's terms" and the days can be changed):

| Store | Kind | Days |
|---|---|---|
| Best Buy | price adjustment (longer for paid members, not in its holiday blackout) | 15 |
| Target | price adjustment (own price) | 14 |
| Costco | price adjustment | 30 |
| Staples | price adjustment | 14 |
| Newegg | price protection on items it sells (store credit) | 7 |
| Amazon, Walmart, eBay | no adjustment: return and buy again | 30 |
| Home Depot, Lowe's | return window | 90 |
| others | return window (assumed) | 30 |

A drop is worth a ping when it is at least max($3, 3%) for an adjustment, or max($10, 8%) for a return-and-rebuy; a new ping needs a further
max($2, 2%) step down. Each purchase is looked at no more than every 6 hours, riding along with the normal background check (and manual checks):
the price an alert found for the same product in the last 6 hours is used, otherwise the store's product page. A price outside 0.3x-2x of what was
paid is treated as a different item, not a drop. The notification ("$50.01 back? Newegg dropped the price") opens the purchase: price now,
days left, exactly how to claim at that store, **I claimed it**, **Check now**, **Stop watching**, change the days. Windows close by themselves;
finished purchases are listed for 45 days on the Alerts tab and removed by the cleaner after 180 days. Background checks stay scheduled while a
purchase is watched, even with no alerts (every 6 hours).

## 3. Buy now or wait? (`engine/BuyAdvice.kt`, pure, lab-tested)
One answer on every deal page, from: the price-history verdict, the sale calendar (a sale that covers this kind of product on now or within 30
days), the same product's price during **last year's** same sale (price history is now kept 400 days, weekly-thinned, so it is still there),
the 30-day trend, and - when there is no history yet (search results) - the deal score against other stores. Calls: **Buy now** (a genuine low;
a good price during a running sale), **Wait** (a pricing trick, above usual, falling about 2%+ a week, a relevant sale within 30 days, or it was
cheaper in last year's sale), **No rush** (usual price, fair but not a standout, not enough history). Sale depth is never invented: numbers only
come from the product's own recorded prices. For search results a **Watch the price and ping me** link is offered on a Wait.

## 4. Also at other stores (`engine/OtherStores.kt` + `Comparables.sameProduct`, pure, lab-tested)
The same product elsewhere, from what alerts (last 3 days) and the current search already found - no extra page loads. Same product means: same
variant words (EVO vs QVO, Ti, Pro, Max...), same capacity ("1 TB" = "1TB"), size/generation numbers that agree, the same brand, and either a
shared model code or nearly the same words (when only one title carries the model code, the code is left out of the comparison). Same condition
group, bundles never matched with the bare product, accessories and listings the app distrusts (trust < 35) left out, prices within 0.4x-2.5x.
One row per store (cheapest, in-stock first) with the difference, and a headline: "$8.97 less at Newegg (with shipping)" or "<store> has the
lowest price Price Ping found". Tapping a row opens that listing's page.

## 5. Best Buy (store reader + hidden browser)
Two problems, both found by capturing the page on the phone:
- **Best Buy changed its markup**: the SKU moved from `li[data-product-id]` to `li.product-list-item-sv[data-testid]` / inner
  `div[data-product-id]`, so every card was skipped (test 59 showed "Best Buy: empty/0"). The customer price is now read from
  `[data-testid=price-block-customer-price] .sr-only`.
- **The hidden browser never scrolled.** The scroll script was `window.scrollTo(0, Math.min(..., ${(step + 1) * 1400}))` in the page - the Kotlin
  `${'$'}` escape produced a literal `${...}`, a JavaScript syntax error - so since that line was written no store page was ever scrolled, and Best Buy
  (which builds each card's data only when it comes into view) only ever showed its first card. Now: the browser is laid out at a phone screen's
  size and scrolls a screen at a time until the bottom (at least 3 screens, bottom seen twice); Best Buy gets 18 slower steps.
Result: **18-19 Best Buy listings per search instead of 1**, in background checks too (about 22-25 s for Best Buy). Tried and removed: attaching the
hidden browser under the app's window (no difference once scrolling worked; extra risk).

## 6. Amazon
- Signed out, Amazon's product page (the mobile layout the app gets) says "Sign in to see customer reviews": no review text at all. The reader
  gets the rating (4.8), the count (45,754) and Amazon's "Customers say" themes (8); the report explains how to get full reviews (sign in, or paste).
  Locked in by a lab test on the captured page (`lab/fixtures/live_amazon_mobile.html.gz`).
- Amazon's "Sorry! Something went wrong!" page (it answers bursts of requests with it) is now reported as a temporary error and retried next check,
  instead of "no price" / a long pause.
- **Not yet verified: the signed-in review pages.** That needs the user's own Amazon sign-in (Settings > Reviews > Amazon account); self-test 64 then
  reads Amazon's newest-first review pages live and reports how many were read. Without a sign-in it reports SKIPPED.

## 7. Found and fixed during phone testing
- Buy-or-wait told a 77-score refurbished listing "not a sale price yet": search results have no history, so the deal score now stands in for the
  market comparison ("Its deal score is 77: well below what the other stores ask today").
- Other stores missed Newegg's "1 TB" listing (spaced capacity) and, from Newegg's page, Walmart's listing (model code on one side only).
- A "Bundle with ..." listing was matched to the bare drive.
- The "When" chips ran off the dialog; "pause this alert" was ticked by default (an alert can be broader than the item bought).
- Purchase check results were shown as a message hidden under the bottom sheet; now shown in the sheet.
- A background purchase check could overwrite a claim made while it ran (it wrote back its own copy); it now only updates price fields.
- Self-test: live single-page tests ran right after the 13-store search and were throttled (Walmart read 10 reviews instead of 30, Best Buy and
  Amazon answered 2 KB pages); they now run first, and the screen stays on during the self-test.
- Unexplained: one test purchase disappeared once during testing and could not be reproduced (restart, reinstall, clean-up, claim all keep
  purchases); every purchase removal is now logged ("Purchases" in logcat).

## 8. Tests
| Layer | Result |
|---|---|
| Desktop lab | **96 tests, 0 failures** (7 skipped without captures / data sets). New `ShoppingTest`: duplicate groups and normalisation, store policies and ping thresholds, buy-or-wait in a running sale / before a sale / last year's sale / tricks / falling / no history, same product on 133 real listings from 5 stores + hand-made traps (EVO vs QVO, 2TB, refurb, bundles, distrusted), Amazon signed-out page, Best Buy's late-2026 page |
| In-app self-tests (Android 17) | **64/64**. New: 60 merge on a scratch DB (deals, history without doubles, dismissals), 61 purchase watch (ping once per step, window closes), 62 Best Buy live (19 listings), 63 Amazon signed-out live (4.8 / 45,754 / 8 themes), 64 Amazon signed-in (skipped: no sign-in); 51 checks the v8 upgrade; 59 now shows Best Buy done/19 |
| On the phone | search -> deal page cards; Watch this search + wizard alert -> "Alerts watching the same thing" -> merge dialog -> merged with deals kept; I bought this (Amazon $340 3 days ago -> immediate "$41.04 cheaper" notification; Newegg $340 -> "$50.01 back? Newegg dropped the price"), notification -> purchase sheet, Check now, I claimed it, restart/reinstall keep purchases; other stores both ways; buy-or-wait during Cyber Monday |
