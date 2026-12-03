# Price Ping 2.1.5 - bug fixes (issues #1, #2, #3, #5)

## #3 Newegg: card $99, page $149 - reproduced and fixed

2.1.0 could not reproduce the mismatch (0 of ~60 pages differed in the queries tried). Searching deal-style queries ("ssd deal") did:
4 of 10 cards disagreed with their pages (card 75.90 / page 58.99, card 93.03 / page 69.99, card 136.85 / page 86.63 ...).

Cause (from the saved page, `goods-container` markup):

    $75.90   "Sold by Hot Deals 4 Less"   "More options from $58.99 - $82.84"
             <a href=".../p/N82E16820331415?Item=9SIA1K6JCC3030#moreBuyOptions">

A Newegg result card shows the price of ONE seller's offer. The title link goes to the product's default page, which opens on
a different offer (the store's own, or the lowest). The reader dropped the query string, so the app showed the marketplace
seller's price while the link, the deal page and the price check opened the default offer. Depending on which offer is cheaper
the page is lower or higher than the card, so the report "alert said $99, page said $149" is the same defect in the other direction.

Check: on the phone, the page `.../p/N82E16820331415` reads 58.99, and `.../p/N82E16820331415?Item=9SIA1K6JCC3030` reads 75.90 (= the card).

Fix: the Newegg reader keeps `?Item=<offer>` from the card's "more options" link when it names an offer other than the product's own,
so the deal opens, and the price check reads, the offer the price came from. Same query after the fix: 0 of 10 mismatches
(4 of 10 before). 5 further deal-style queries (SSD sale, NVMe, laptop, monitor): 0 mismatches.
Tests: `NeweggOfferTest` (marketplace card keeps its offer, store-own card unchanged, offer id equal to the product's own is dropped).

## #2 Bot checks while verifying prices

After a store's product page shows a bot check, background price checks (the verification before an alert) leave that store's
product pages alone for 25 minutes (`LiveProduct.resting`). Asking again straight away only prolonged the block. Pages you open
yourself are always read, and nothing is ever worked around.

## #1 Best Buy: uneven listing counts - cause found, no fix shipped

Best Buy fills its result cards in as they scroll into view, from a per-card data request. Logging every scroll step (new in 2.1.5,
tag `WebFetcher`) showed what happens after a burst of reads in a short time (my own test traffic, about 30 reads in 40 minutes):
the page shows 24 cards but only 3-5 are ever filled in (22-24 placeholders at every step, for the whole 55 s), and the next reads
come back as 2 KB pages. So the "3 to 19 listings" seen in 2.1.0 is Best Buy throttling the app's browser, not a parsing gap: the
cards that are filled are all read correctly, and card vs page prices match (0 mismatches on every Best Buy page read).

A first attempt, reading the page a second time when the first came back thin, was removed again: it would only double the load on a
store that is already pushing back, and in the runs I tried it also returned only a few cards (4+3, 3+1). Nothing here works around the throttling.
What does help is already in place: one search request per store per check, 2.5-4.5 s spacing, 10-minute result sharing, and a rest
after a block. Issue #1 stays open for a proper answer (the Best Buy Products API key, which the Stores tab already accepts).

## #5 / #4 Review wording model

Refit with more weight on real phone and hotel reviews, and the flag threshold set on a blend of real Amazon (60%), phone (25%) and hotel (15%)
reviews (5% flagged) instead of Amazon alone.

| held-out set | 2.1.0 | 2.1.5 |
|---|---|---|
| real Amazon-style reviews flagged | 3.3% | 4.6% |
| real phone reviews flagged | "up to about 12%" | 12.6% |
| real hotel reviews flagged | (not recorded) | 4.1% |
| DeepSeek-written fakes flagged | 82% | 82.9% |
| GLM-written fakes flagged | 84% | 85.1% |
| GPT-4 / WizardLM fakes flagged | 66% | 64.5% |
| paid human fakes (phones / hotels) | (not recorded) | 14.0% / 17.2% |

Honest result: the threshold is now set on a mix of real review types, so phone and hotel reviews no longer ride on Amazon-only tuning (phones are still flagged at about 12%, the weakest spot); detection of AI-written fakes is unchanged. Wording alone does
not separate paid human fakes (AUC 0.62-0.67); that stays an open limit (issue #4).
