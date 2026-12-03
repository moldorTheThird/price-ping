# Price Ping 1.8.0 - Search on Discover

Date: 2026-11-29. Test phone: Android 17 (API 37). No database change (v7); search results are never stored.

## 1. What it is
A search bar under the Discover header. Tapping it turns the feed into search (the feed slides away under the search field and comes
back where it was; Back, or tapping the Discover tab again, returns to it). Before searching: **Recent** searches, **Ideas** built from
the user's Discover keywords and interests (minus what's already in Recent), and instant matches from the Discover feed as you type.
After searching: matching **Discover picks** in the feed's own carousel, then **store deals streaming in** as each store answers, in the
same deal cards as alerts. Tapping a result opens the usual deal page: live store price, price history (the same product's readings under
any alert), the review check, and **Watch price** instead of Dismiss.

## 2. How a search works (`engine/SearchEngine.kt`)
The same machinery as alerts, run once: the stores that sell that kind of product (`QueryCategory` routing), the same readers, bot-check
pauses (never worked around) and the optional Google lookup, 4 stores at a time; every arrival re-runs the scoring `Pipeline` (relevance,
accessory filtering, comparables, trust, deal score) and review checks already made for those products adjust scores per the user's setting.
Results live in memory (the last 6 searches for 15 minutes), so searching never grows storage.

## 3. Typing filters (`engine/DealSearch.kt`, pure, lab-tested)
"under / below / less than / max / up to $X", "over / above / at least $X", "$X-$Y", "between X and Y", "1k" -> price range;
"refurbished / renewed / open-box", "used / pre-owned", "brand new" -> condition. Product words are left alone ("2-pack", "12 in",
"1TB", "AirPods Pro 2"): a price needs a $ sign or a price word. The parsed filters appear as chips the user can change or clear.

## 4. Sort and filters
Sort: **Best deal** (score), **Price: low to high**, **Price: high to low** (with shipping), **Biggest discount** (vs the store's "was" price
or the market price for the same product), **Most trusted**. Filters (pinned above the results): price (sheet with min/max, presets from
the results' own range), condition, stores (only those that answered, with counts), in stock, free shipping, store listings only (hides
community deal posts), and Clear. A changed sort or filter starts from the top. **Watch this search** turns the words and filters into an
alert (one alert per search words - the same guard as Discover's Watch price; shows **Watching** when one exists).

## 5. Refined during testing (on the phone)
- **Accessories outranked the product**: "frosty swirli" put SWIRLi *pints* (2-pack, $19.98, score 93) above the machines. The same pints
  were scoring 88 in a live alert. The shared accessory rule (`Relevance.isAccessory`, used by alerts and search) now
  knows parts and refills (pints, lids, containers, filters, blades, bags, cartridges, replacement...) - only when the part word directly
  follows the product name, is not bundled ("Maker **with** 2 Pints", "includes Pints and Lids") and does not describe a searched word
  ("Brita Water **Filter** Pitcher"). After the fix the machines lead (Amazon SWIRLi XL Deluxe $179.99, score 90).
- "$200-$400" left a stray "$" in the search words (word boundary before "$").
- A green "63% below the usual price" note appeared on a listing the engine rates "Not a deal / suspiciously low": savings are now only
  highlighted on trusted listings (trust 50+).
- The store and price sheets didn't scroll: with 13 stores the Apply button was off-screen.
- The results caption said "best deals first" under every sort; the search bar said "search again" while it actually reopens the results;
  Ideas repeated a recent search; a review check opened from a result was labelled "from a deal" (now "from a search").
- Tapping the Discover tab while on it now scrolls to the top (or leaves search).

## 6. Tests
| Layer | Result |
|---|---|
| Desktop lab | 88 tests, 0 failures (7 skipped without captures / data set). New: DealSearchTest 3 (typed filters incl. product words that are not prices, feed matching, every sort and filter over 65 real results from 5 saved store pages through the real pipeline), RelevanceTest: parts and refills vs the product |
| In-app self-tests (Android 17) | **59/59**. New 59: a live search ("1TB NVMe SSD under $200"): 87 deals from 13 stores in 41 s, the typed $200 cap becomes the filter, price sort ascending |
| On the phone | frosty swirli under $200 (42 deals, 13 stores, Watching shown for an existing alert); refurbished ipad (139 deals, Refurbished chip from the words); sort menu; price sheet; store sheet (Walmart removed -> "7 stores"); result -> deal page (live price, review check grade D, history from the user's alert, Watch price); Back -> results -> feed; Discover tab reselect -> top |

## 7. Known limits
- A full search takes about 40-90 s because stores that need the in-app browser (JavaScript-built pages) are loaded one at a time;
  results from the fast stores show within seconds and the list keeps sorting itself as the rest arrive.
- Stores in a bot-check pause (eBay, B&H at times) or that refuse the app (Target) are listed under the results as not available.
