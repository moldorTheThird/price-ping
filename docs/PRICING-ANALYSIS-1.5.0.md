# Price Ping 1.5.0 - more deals, a real deal page, and price history that exposes pricing tricks

Date: 2026-11-29. Test phone: Android 17 (API 37).
Real data: the live alert `2.5" SSD 1TB` (new only, up to $125) checked against 14 stores.

## 1. Why only a handful of deals were showing, and what changed
There was no hard cap of 7. Three things kept the list short; all three are fixed and measured on the same captured pages:

| Cause | Fix | Effect on the live alert |
|---|---|---|
| Each store contributed at most 20 results | stores are asked for up to 40; a new setting **Deals kept per alert** (10-100, default 50) keeps the best N | the limit is no longer the bottleneck (self-test 43: 90 candidates -> exactly 50 kept) |
| The relevance filter rejected real matches: "Solid State Drive" was not accepted for "SSD", "1 TB" / "1000GB" not for "1TB", and any title containing "compatible with" or "replacement" was thrown away, even when it described the product itself ("1TB SSD, compatible with laptops") | synonyms (SSD/solid state, HDD/hard drive, TB/GB equivalents...), "compatible with / replacement" only count as an accessory signal when they come **before** the product name; decimal sizes are one number (`2.5"` no longer matched by "M.2 ... Gen 5") | relevant listings 58 -> 71 on the capture, and one NVMe false match removed |
| The price limit removed over-budget listings **before** the market price was worked out, so the "typical price" was computed from the cheapest listings only and nothing looked like a deal | listings above your maximum still count as market evidence but are never shown or notified; below-minimum listings stay excluded (that guard is for scams) | best deal went from score 54 "Not a deal" to 73 "Good deal" (a $96.65 1TB SSD vs a $159.99 market) |

Result on the phone: 11-12 deals -> **18-24 deals** for the same alert, all within the $125 limit, all relevant. (With no price limit the same search keeps the full 50.)

## 2. The deal page (tap any deal)
* **Photos**: the photo from the search page and the store page's own gallery (swipe). Readers were fixed so cards show real photos instead of lazy-loading placeholders: Amazon (grey pixel), Newegg (photos named in page data), B&H (photos in page data), Lowe's (TIFF -> served as JPEG). Photo coverage on the captured pages: Amazon 14/14, Walmart 58/58, Newegg 14/14, Staples 40/40, B&H 25/25, Lowe's 28/28, Micro Center, Office Depot, Adorama, Home Depot, GameStop, Best Buy 100%.
* **Price straight from the store**: opening a deal reads its product page once (cached 10 min) and shows "Store page now: $X (was $Y) - in stock", or that it costs more now / is out of stock. Live probe on the phone, one or two products per store:

| Store | Product page reading | Notes |
|---|---|---|
| Amazon | matches listed price, plus "was" price | phone page splits the price into whole/fraction parts - handled |
| Walmart | matches | page data also holds sponsored products' prices; only the product's own price block is used |
| Best Buy | matches | read with the hidden browser (about 16 s) |
| Newegg, B&H, Micro Center, GameStop, Office Depot, Staples | match | structured data |
| Adorama | matches | page lists all sizes; the variant of this page is chosen |
| eBay, Home Depot, Lowe's | bot check on product pages | the deal page says so and offers the store page in your browser; never worked around |

  A price read from the store page is also added to the listing's price history.
* **Price history chart**: this listing (solid steps), the market's typical price for your search (dashed) and the store's "was" price (dotted); 30 days / 90 days / all; lowest, usual, highest and market price.
* **Verdict** from the history (`PriceInsight`):
  * *Pricing trick likely* - the price was **raised shortly before a "sale"** (peak in the last 30 days at least 12% above its earlier price, and the "sale" lands back near that earlier price), or the **"was" price was never charged** in 14+ days of watching.
  * *Real deal* - lowest price seen and below its usual price and/or the market. *Good price*, *Typical price*, *Above usual*.
  * *Not enough history yet* - still compared with the market today, and flags a "was" price far above what similar listings cost.
  * Also: a whole-market move ("the whole market is cheaper than a month ago") is called out so a store is not credited for it, plus the weekly trend.
* Score explanation is folded away under "How this was scored"; Share and Open-at-store buttons; Back closes it.

## 3. Other UI changes
Deal cards: photo, price with struck "was" price, store, trust and score ring with its label; first warning shown on the card. Sorting: best deal, lowest price, most trusted, newest. Tapping a deal notification now opens the full deal page. The Community deal feeds store now describes all its feeds.

## 4. Tests
| Layer | Result |
|---|---|
| Desktop lab | 58 tests, 0 failures (6 corpus tests skip without a phone capture), incl. new: RelevanceTest (real titles), BudgetTest, PhotoTest (6 stores), ProductPageTest (6), LiveProductPagesTest (9 stores, real pages the phone received), PriceInsightTest (8 incl. 3,000-case fuzz) |
| Corpus replays | captures from 0.9.4 (62 pages), 1.0 (132 pages) and 1.5 (16 pages): no failures |
| In-app self-tests (Android 17) | 46/46 (new 41-46: page reader, verdicts, 50-deal limit, history storage, live product page, photo loading) - run on each build |
| Live | real alert on 14 stores, Deals screen, deal page (photos, live price, chart, verdict), notification -> deal page, Coming up card; no crash or ANR in logcat |

## 5. Known limits
* History starts when Price Ping first sees a listing; verdicts like "raise then discount" need a few weeks of checks. Until then the market comparison is used.
* eBay, Home Depot and Lowe's product pages (and eBay search right now) show bot checks to apps; eBay search can be re-enabled with "Verify in browser".
* SSD prices are unusually high in late 2026, so a $125 limit genuinely leaves fewer matches than the full 50.
