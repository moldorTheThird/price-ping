# Price Ping 0.9.4 - pricing accuracy analysis

Date of live captures: 2026-11-28 (Black Friday weekend, so many retailer prices were temporarily lowered).
Method: the app's dev mode saved the real store pages the phone received (62 pages, ~75 MB, 8 searches x 6 stores, plain and
browser-rendered). A desktop copy of the app's *production* extraction + scoring code (`lab` module) replayed those pages so each
change could be measured in seconds, and every conclusion was then re-checked on the phone.

Searches: `1TB NVME SSD`, `2.5" SSD 1TB` (your real alert), `Samsung 990 Pro 1TB`, `Sony WH-1000XM5`, `Dyson V15`, `RTX 4070`,
`AirPods Pro 2`, `LG C3 OLED 55`, `Logitech MX Master 3S`, `Nintendo Switch OLED`, `iPhone 15 128GB`, `PlayStation 5 console`.

## 1. What was wrong (root causes)

| Symptom you reported | Root cause found in the captured pages | Fix in 0.9.4 |
|---|---|---|
| eBay showed **$9.99** for a 1TB NVMe SSD | eBay changed its result layout (`li.s-card`). The old reader did not recognise it, so a generic fallback took the *cheapest dollar amount in the card*, which was the "+$9.99 delivery" line. The same cards also carry "$218.49 with coupon". | A reader for eBay's current layout, plus a price-role classifier: every `$` amount is labelled *price / list price / coupon / delivery / monthly / "more options from"* from the words around it. Only the real price becomes the price; delivery is added separately; coupons never replace it. |
| "Multiple options on a site" gives the wrong price | Ranges ("$89 to $149"), "More options from $X", struck-through list prices and variant bars (1000GB 2000GB 500GB 4000GB) were read as prices. Walmart prices were read in cents ($18,900) and sponsored links carried tracking URLs. Best Buy lists lazy-load, so most cards were empty skeletons. | Range = shown price with a *range flag* (never notified, excluded from market comparison). Variant/size lists are not prices. Walmart read from its page data. Skeleton cards are skipped. |
| Dismissed alerts come back | Identity of a listing was its full URL including tracking parameters, which change on every search, so "dismissed" and "already notified" never matched. | Stable identity per store (eBay item number, Amazon ASIN, Walmart item id, ...). Dismissals are a **permanent table** keyed by both id and normalised title, so they survive re-checks, price changes and re-listing. Settings has *Restore dismissed deals*. |
| Same 3 alerts repeating | Same cause, plus any 5% price wiggle re-notified. | Re-notify only if the price fell at least 10% **and** $2 **and** 6 hours passed. |
| Scam listings | No concept of trust. | **Trust score (0-100)** shown on every deal (see section 3). Final score = deal score x trust factor, with caps. |
| Target bot check keeps coming back | Not a captcha. Target's pages contain a PerimeterX script that mentions "captcha" (every PerimeterX store does), which the old check read as a bot check. The real page says *"We're sorry! This page is currently unavailable"* and has an empty hidden `px-captcha-modal` frame: nothing a person can solve, so *Verify in browser* could never work and the app looped. | Bot checks are now detected only from what a person would **see** (visible text or a real challenge widget). "Page unavailable" is a separate *unreadable* state: no Verify button, a 6-hour quiet pause, an honest message, and the Google lookup covers the store if set up. |
| (found during testing) Amazon returned 2-3 results instead of 14 | Amazon's newer layout puts only the brand ("Sony") in the heading; the old reader treated that as a junk title. | Reads the product name from the title block (falls back to the URL slug). |
| (found during testing) Accessories ranked as the best deal | For "AirPods Pro 2", Newegg's top results were ear hooks and cases, and an $18 "ear hook" scored 80/100 and set the market price. | Accessory detection ("... for AirPods", "case only", ear hooks, heatsink for, ...), which never fires if you search for accessories on purpose. |
| (found during testing) eBay "New Sealed" XM5 at $122 looked like a bargain | The market reference was built mostly from other eBay listings. | The reference is anchored on first-party retailers (Amazon/Newegg/Walmart/Best Buy sold by the store) when there are enough; a marketplace listing under half of that cannot be notified. |

## 2. How accuracy was measured

* **Grounded goldens** (automated, `lab` tests): from the real eBay page the reader must return Samsung 990 Pro = $329.99 + $9.99 delivery,
  980 PRO = $237.49 (coupon $218.49 kept separate), Fanxiang PS5 = $169.99 (coupon $135.99 kept separate), and **no** listing priced at a delivery fee.
* **Invariants over every captured page**: price in $0.99..$200,000, no junk titles, sane delivery, unique stable keys with no tracking text.
* **Phone visual check**: the Deals card for the top eBay result shows $79.99 and the page's own price; the original defect ($9.99) cannot reappear.
* **Market-sense checks** per search (below): store medians, the reference price each listing is judged against, and the listings that score
  high or low and why.
* **31 in-app self-tests** (Settings -> Run self-test) run on the phone, including: dismissal stays gone after a cheaper re-listing under a
  different id, scam-looking listing is flagged and never notified, price-role parsing, Target-style page detection, identity stability, accessories.

## 3. Trust (credibility) score

Five signals, each 0-1, weighted into 0-100:

| Signal | Weight | What it looks at |
|---|---|---|
| Price plausibility | 35% | Price relative to what comparable listings cost. 75%+ of market is normal; 60% starts to lose points; under 45% is a strong scam / wrong-item signal. Evidence-weighted: few peers -> little penalty. |
| Seller & feedback | 30% | Seller feedback %, product star rating *and how many ratings*, units sold, first-party vs third-party. |
| Source | 15% | Store trust and whether the store itself sells the item. |
| Listing wording | 15% | "replica", "read description", "for display", "box only", "no returns", "ships from China/Hong Kong", gray market, and titles listing several sizes. |
| Listing clarity | 5% | Real price (not a range), condition known, not an auction. |

Peer groups: two listings are compared as the same kind of product only if they share the model-suffix class (Ti/Super/Pro/Max/Plus...), are both parts or both whole computers, and have the same capacity (1TB vs 2TB); brand names are deliberately ignored.

Hard caps: wording like *replica / counterfeit / 1:1 / AAA+* caps trust at 24; a third-party seller under 50% of the going price caps at 44
(not notifiable); under 35% caps at 39. Trust is shown on cards, in the popup and in the notification. Final = deal score x (0.35 + 0.65 x trust/100).

## 4. Live results after the fixes (captures of 2026-11-28)

Reading the numbers: *kept* = listings that passed relevance/accessory checks; *reference* = the price a listing is judged against.

| Search | Parsed per store (eBay / Walmart / Amazon / Newegg / Best Buy / Target) | Observations |
|---|---|---|
| 1TB NVME SSD | 20 / 20 / 14-19 / 20 / 1 / 0 | Reference ~ $160 (retailers). Top picks are retailer/known-brand drives at $125-140 with trust 76-94. eBay multi-size "4TB 2TB 1TB" lots are no longer notifiable. |
| Sony WH-1000XM5 | 20 / 20 / 13 / 20 / - / 0 | Retailer reference ~ $284. eBay "New Sealed" at $122 now trust 44 and blocked from notifications; Amazon $243 flagged "international version". |
| Dyson V15 | 20 / 20 / 14 / 20 / - / 0 | Refurbished/used listings compared on a condition-adjusted basis; third-party sellers near 40% below reference are flagged for review. |
| RTX 4070 | 20 / 20 / 9 / 20 / - / 0 | The results mix plain 4070 cards ($850-$1,050), **Ti** / **Ti Super** cards ($1,200-$2,200) and whole gaming PCs ($1,400-$1,850). Before the peer-class fix everything was judged against one ~$1,200 median. Now plain 4070 cards are judged against ~$1,036, Ti against ~$1,261, Super against ~$1,206, and PCs are kept out of card comparisons. |
| AirPods Pro 2 | 20 / 20 / 13 / 20 / - / 0 | 8 accessories removed. Real items: Walmart open-box $127, eBay refurbished $100-110. Amazon only showed Pro **3** (correctly excluded). |
| LG C3 OLED 55 | 20 / 20 / 13 / 20 / - / 0 | Strict model matching leaves 1-2 real C3 55" listings per store ($997-$1,259). |
| Logitech MX Master 3S | 20 / 20 / 14 / 20 / - / 0 | Cleanest market: retailers $72-$100, consistent peers (7), top deals trust 89-93. |
| Nintendo Switch OLED | 20 / 20 / 13 / 20 / - / 0 | Controllers and other accessories removed (5 + 3 price outliers). eBay used consoles $139-$200 vs retail reference ~$376; the cheapest are flagged "priced 40%+ below" and trust-capped. |

## 5. Known limits (honest list)

* **Target** is unreadable to automated readers at the moment (its site returns "page unavailable"). Price Ping now says so and does not nag.
  Target prices can only come from the Google lookup (if you set it up). A probe of Target's private search API was *not* done: that would
  mean using a key scraped from the site, which is not something to build on.
* **Best Buy** builds its result list as you scroll. Offscreen (the way a background app must load pages) only the first card is built, so
  Best Buy contributes its top result per search. The Best Buy API key (free) gives full lists.
* **Walmart** pages do not publish delivery fees, so landed price = shelf price.
* eBay pages do not show seller feedback % in search results, so eBay trust uses ratings, sales counts, condition, location, wording and price plausibility.
* Prices are what the store showed at that moment; flash sales can end before you open the link.
* Refurbished/used items are compared after a condition discount (refurb -18%, used -32%); that is an estimate.
