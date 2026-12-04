# Price Ping 2.6.5

A deal you can't buy no longer counts as a deal, and cards say so before you open them.

## What was wrong in 2.6.4
- Stock was only checked for the cards on screen, slowly, and a scroll could cut a check off. Most cards said nothing until opened.
- A card found sold out kept its old score underneath, so it could stay at the top.
- Micro Center items sold only on the shelf were labelled "Sold out" from their product page. They are not sold out; they can't be
  ordered.

## Now
- Micro Center's search says "Buy In Store" itself: those cards show "IN STORE" straight away, score 25 or less and never notify.
- Each check also reads a few store pages (up to 16, at most 6 per store, 2 at eBay and Walmart), never-read and best-scoring first,
  so the rest are mostly marked before you look. A sold-out deal's stored score drops to 25 or less.
- Nothing is announced before its page had a chance to say it is sold out; one that had to wait is announced at a later check.
- Sold-out deals move down when you come back from a deal or open the list again.
- An alert whose results can't be ordered says so, instead of "nothing matched".
- Settings shows the installed version (it still said 2.6.3 in 2.6.4).

## Limits
- A check can't read every page. A card not reached yet, or whose store won't show it the page, carries no label.
- In-store stock is not counted at all, even at a store near you.
- Checks take a little longer (about half a minute more in testing).
