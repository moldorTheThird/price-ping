# Price Ping 1.0.0 - retailer coverage, pricing accuracy and test report

Date of live captures: 2026-11-28 (Black Friday weekend).
Method: the app's developer mode saved the real pages the phone received from each store (132 pages, six searches, up to 17 stores each,
plain HTTP and browser-rendered). A desktop copy of the app's *production* extraction and scoring code (the `lab` module) replayed those pages
so every change could be measured in seconds, and each conclusion was then re-checked on the phone.

Searches: `1TB NVME SSD`, `2.5" SSD 1TB` (the live alert), `Sony WH-1000XM5`, `DeWalt` and `DeWalt 20V drill`, `Dyson`, `Nintendo Switch OLED`, `HP laser printer`.

## 1. New retailers (11 added, 17 real stores in total)

| Store | Categories it is asked about | How it is read | Result in live captures |
|---|---|---|---|
| **B&H Photo** | electronics, computers, audio, camera, gaming | dedicated reader (price, struck-through price, "Used from" ignored) | 20 clean listings per search |
| **Micro Center** | computers, electronics, gaming | dedicated reader (data attributes; wishlist-link text was being read as the title) | 20 per search; in-store pickup flagged |
| **Home Depot** | home, tools, appliances | generic reader (page data) | 10-20 per search |
| **Lowe's** | home, tools, appliances | dedicated reader (main results and "related" carousels use different markup) | 20 per search (generic reader had polluted titles like "... $ 449 .00 171 5K+ bought last week") |
| **Office Depot** | office, computers, electronics | dedicated reader; the old search URL returned "page no longer available", fixed to `/a/search/?q=` | 20 per search |
| **Staples** | office, computers, electronics | generic reader | 5-20 per search |
| **Adorama** | camera, audio, electronics, computers | generic reader | 1-20 per search |
| **GameStop** | gaming | dedicated reader (loaded tiles only; ignores unloaded placeholders and "Delivery Method") | 3-20 per search |
| **Dell** | computers | dedicated reader; Dell's struck-through "Estimated Value" is **never** treated as a discount | 12 per search |
| **Sam's Club** | everything | generic reader; sometimes shows a real "not a robot" check, which Price Ping pauses on (no bypass) | 0-8 |
| **Costco** | everything | its results never build for an app (the page stays on "Loading"), so it is read through the optional Google lookup only | 0 without Google lookup |

Existing stores were re-verified: eBay, Amazon, Walmart, Newegg unchanged and healthy; Best Buy still returns its top result only (lazy loading); Target still refuses automated readers.

## 2. Keeping 17 stores low-power

* **Category routing** (`QueryCategory`): a specialist store is only asked about products it sells. A drill is never searched at Micro Center or GameStop; an SSD is never searched at Lowe's or Home Depot. An unrecognised query asks every store. General stores (Amazon, eBay, Walmart, Target, Costco, Sam's Club, Newegg, Best Buy) are always asked.
* **Yield back-off** (`StoreYield`): a store that returns nothing relevant three checks in a row sits out 1, then 2, 4, up to 8 checks, and is re-tried automatically. One useful result resets it. Forced/manual checks ignore it.
* Measured on an Android phone (live SSD alert): the full check asked 13 of 17 stores, used 5 browser renders, and finished in **37 seconds**; the other 4 stores were skipped by routing.

## 3. Pricing-engine improvements

| Problem found while testing the new stores | Fix |
|---|---|
| Brand-wide searches ("DeWalt", "Dyson") treated batteries, saws, flashlights and air purifiers as *peers* of each other, so legitimate items showed "priced 50% below similar listings" scam warnings | **Model codes** (DCD771C2, 1000XM5, V15...) now keep different products apart; part-number spellings that differ between stores still match (`1000XM5` ~ `1000XM5SA`); without a shared code, titles must be clearly alike, not merely from the same brand |
| A pool of wildly different price levels (3x+) produced a confident "typical price" | Confidence drops to 0.35 when the spread is 3x or more; a coded listing with no same-model peer trusts its reference 40% less |
| Dell's "Estimated Value", Micro Center's $499.99 "original price" on a $179.99 SSD | **Inflated list prices** (more than 35% above what the product sells for, or a known marketing figure) earn no discount credit and are flagged |
| Warehouse clubs, in-store pickup, flash sales, clip coupons | Shown as neutral information lines (not red warnings): "Price needs a store membership", "May be in-store pickup only", "Limited-time offer", "Coupon available: about $X after clipping it" (the shown price stays the price), and the store's own "lowest price in 30 days" badge |

## 4. Test matrix (all passing on the 1.0.0 release build)

| Layer | What | Result |
|---|---|---|
| Desktop golden tests (`lab`) | real-page fixtures for B&H, Micro Center, Dell, GameStop, Lowe's, Office Depot, Home Depot, Adorama; model-code peers; inflated list price; membership; coupon; category routing | 13/13 |
| Desktop corpus tests | 6 invariant tests replayed over the 0.9.4 capture (62 pages) **and** the 1.0 capture (132 pages): sane prices, no junk titles, unique stable keys, marketplace bargains not notifiable | 6/6 on both corpora |
| Property / fuzz tests | 3,000 random markets (NaN and negative prices, ranges, auctions, scam words, out-of-stock): scores in 0-100, final <= deal, no duplicate keys, deterministic, out-of-stock/auction/range/low-trust never notify, bounds respected; 300 dismissal cases never come back at any price; 400 monotonicity cases (a cheaper price never lowers the score); 500 hostile-title cases | 4/4 |
| In-app self-tests (phone) | 36 scenarios incl. new: catalog + routing, store readers, inflated/membership/pickup, model codes, store back-off | 36/36, run twice |
| End-to-end on the phone | real alert checked against 13 live stores; top deals shown with trust; dismiss a deal -> full re-check -> it stays gone (`dismissed=1`); restore; Stores and Deals screens inspected | passed |
| Upgrade | 0.9.4 -> 1.0.0 installed over the top: alert, settings and history kept (database schema unchanged, v5) | passed |
| Stability | no FATAL EXCEPTION or ANR in logcat across the whole session | clean |

## 5. Known limits (honest list)

* **Target** still refuses automated readers (unchanged from 0.9.4). **Costco** needs the Google lookup. **Sam's Club** intermittently shows a human check.
* **Best Buy** returns only its top result per search without its (free) API key.
* **Lowe's** and the other JavaScript-built sites are read from a hidden browser; if a store redesigns its page, its reader may need an update.
* **Brand-only searches** (e.g. "DeWalt") span many product types; the market comparison is deliberately lower-confidence there. Specific searches (model names, "1TB NVMe SSD") are where the scoring is sharpest.
* Prices are what each store showed at that moment; Black Friday prices change quickly.
