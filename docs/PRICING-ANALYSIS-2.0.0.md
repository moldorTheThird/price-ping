# Price Ping 2.0.0 - what changed and why

Feedback addressed: the same deals alerting again and again, mediocre deals alerting at the default settings, a listing whose card said $99
and whose store page said $149 (Newegg), growing trouble with bot checks, a search that "isn't up to par", a price-history chart that should
show other retailers' prices, and eBay's best deals (a TeamGroup 2TB NVMe at $180) never showing up.

## 1. eBay's best deals were never read (`EbayRecall`, `EbayWebProvider`, `EbayProvider`)
Measured on the phone: eBay's default "Best Match" page for "2tb nvme ssd" returned 32 listings whose cheapest new one was $169.99 and
no TeamGroup at all. Best Match puts promoted and popular listings first; the cheapest listings are on later pages.
Fix: ask eBay for the cheapest listings above a price floor (`_sop=15` price + shipping ascending, `_ipg=120`, `_udlo=<floor>`, and the
alert's condition). The floor is 55% of the typical price, rounded to $5: listings under about half the going price are scams, accessories or wrong items (at 40% they filled the whole first page: the phone's own self-test showed 40 junk listings between $25 and $117), and real bargains sit at 60-90%.
- An alert that has run before knows its usual price (`SearchQuery.marketHint`, the median of its stored `__market__` history): one page.
- A first run reads Best Match, derives the floor from it, and reads the cheapest-first page once (3 s later); both lists are merged.
- The Browse API reader (when the user has keys) does the same with `sort=price` and a `price:[floor..]` filter.
- eBay shows about 60 listings per page whatever is asked for, so background checks read up to 3 cheapest-first pages, stopping once the
  prices reach 80% of the typical price (the deal band). A Discover search (interactive) reads one, so it stays quick (`SearchQuery.quick`).
- The cheapest-first sample is biased towards low prices. Its extras are flagged (`cheap-sample`): they count as a listing's same-product
  peers, but never as part of the generic "what this kind of thing costs" pool, and an alert's stored usual price (confidence 0.4) can inform
  a score but is never evidence on its own. Otherwise every cheap no-name drive would look like a deal.
- Measured on the phone: "teamgroup 2tb nvme ssd" went from a Best Match page to 50 listings including 18 extra cheapest-first ones;
  "2tb nvme ssd" now reads 92 listings reaching up to $360 (median $178) instead of 32 clustered around Best Match.
- Listings that name several drive sizes ("2TB 4TB", "1TB/2TB LOT") are priced for the smallest one: they are flagged ambiguous (shown, never
  pushed). Laptops ("32GB RAM 1TB SSD": sizes 8x+ apart) are not affected.
Honest note: eBay's robots.txt disallows automated reading of its search pages (`Disallow: /sch/`). The app has always read them as a
browser would; the official Browse API (free keys, Settings > Stores > eBay) is the sanctioned route, and the app now says so when eBay
pauses it.

## 2. Wrong prices: check the page before alerting (`PriceVerify`, `DealChecker`, `PriceTruth`)
Searched Newegg on the phone (10 cheapest cards vs their own product pages: 10 of 10 matched today), so the $99 vs $149 case is a card that
disagrees with its page only sometimes (lowest seller / variant, an ended promo, a price that moved after the check). It cannot be
reproduced on demand, so the app now defends against the class of problem:
- Before a deal is announced, its store page is read (`LiveProduct`, at most 3 pages per pass, two passes). Page price within 2% (min $0.50)
  of the card = confirmed; otherwise the page's price replaces the card's and the deal is scored again on the real price. A page price
  under 30% or over 3x the card is treated as unreadable (a $4 accessory, an instalment), never as evidence.
- A mismatch is remembered for 3 days while the card shows the same number (`PriceTruth`), so the same wrong card cannot fire again.
  The deal page records mismatches too and saves the page's price on the listing.
- A store whose cards disagree with its pages in 20%+ of 5+ checks (`PriceStats`, decays) is only announced once confirmed.
- Notifications say why the deal pinged and that its price was checked on the store's page.

## 3. Repeats and mediocre deals (`AlertGate`)
The score says how good a deal looks; `AlertGate` decides whether it is one:
- Evidence is required: 20% / 14% / 8% below the typical price (Strict / Balanced / Eager) with 3+ comparable listings and confidence 0.5+,
  or a real new low for the listing, a drop of 10%+ since the last check, a large first-party list-price discount the app does not judge
  inflated, or the store's own "lowest in 30 days".
- The same listing speaks again only after a further 10% (and $3) drop and at least 24 h (was 6 h and $2).
- A product announced in the last 3 days by any alert, at the same price or better, is not announced again at another store or alert.
- At most 3 pings per alert per check; trust must be 55+ (was 45).
Replay of real eBay pages (78 listings): a $180 TeamGroup among $230-$350 listings scores 73 and pings; no other listing pings.

## 4. Search accuracy (`SpecMatch`, `Relevance`, `Comparables`)
- Specs read from titles: capacity (1 TB = 1000GB = 1024GB), NVMe vs SATA, M.2 vs 2.5", internal vs external, PCIe generation. A title is
  rejected only when it states something that contradicts what the search states (SATA drive for an NVMe search, 12TB for 2TB, external for
  internal, Gen3 for Gen4). Different classes are not each other's peers when the market price is computed.
- Recall: many drive titles never say "NVMe" or "SSD" ("T-Force Z44A5 2TB M.2 SSD", "MP34 2TB Internal M.2"): M.2 now counts for either word
  (unless the title says SATA); "teamgroup" also matches "T-Force"; "wd" matches "Western Digital"; plurals, ordinals ("pro 2" ~ "2nd
  generation"), ps5, usb-c and 4k spellings.
- Measured on the captured eBay pages: "2tb nvme ssd" now drops only the 500GB drive and the external drive (it dropped 4 real drives before).

## 5. Fewer bot checks (`HostPacer`, `SearchCache`)
Bot protection reacts to bursts. Every plain request and browser render to one site is now spaced 2.5-4.5 s, whoever asks (alerts, price
checks, review checks, deal pages). Two alerts asking one store the same thing share one request (10 min; 3 min on a manual check).
eBay costs one request per check once the alert knows its usual price. Stores that never yield results for an alert are already skipped,
blocked stores already back off (30 min doubling to 12 h), and Amazon's "something went wrong" page rests the store (1.9.5).
Alternatives considered for reading prices, and why:
- Official, keyed APIs where they are free (eBay Browse, Best Buy, Walmart): already supported, now better (eBay sorting) and recommended.
- The store's own product page structured data (JSON-LD / microdata): the basis of price verification.
- Deal feeds (Slickdeals, DealNews, Ben's Bargains) for prices the stores won't show: already a source; their store links give the product page.
- Google Custom Search lookup: optional, already supported.
- Not used: solving or bypassing captchas, store apps' private endpoints, scraping price-tracker sites whose terms forbid it.

## 6. Price-history chart (`ChartDots`, `PriceChart`)
Dots at the right edge show what the same product (filled) and similar ones (hollow: same kind and size, other model or brand) cost at other
retailers right now, from listings already found (alert deals, the latest search): one dot per retailer and kind, the cheapest, same condition,
trust 35+, price 0.4-2.5x of this listing. This listing's price is carried across the dot lane so every dot reads cheaper or dearer.
Tapping the chart opens it full screen with range chips; tapping a dot (nearest within 28 dp) selects it and shows a card: retailer, same or
similar product, title, price and difference to this listing, stock, trust, deal score ring, "See the deal" and "Open store page".

## Tests
Desktop lab: 123 passed, 0 failed (7 skipped: research data sets not in the repo). New: SearchQualityTest (recall, wrong kinds, specs, eBay
floor), GateTest (price verification, gate, repeats, chart dots), EbayScenarioTest (real eBay captures), SearchFormsTest.
On the phone: self-tests 69-71 (price memory, pacing and cache, live eBay cheapest-first), the verify lab (`--es lab verify:newegg_1tb_ssd`).
