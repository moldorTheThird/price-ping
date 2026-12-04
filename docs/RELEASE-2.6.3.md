# Price Ping 2.6.3

Deal scores now depend on the price being lower than usual. A listing at its normal price is no longer called a deal.

## What was wrong
- Discover: most of the score came from matching your interests and being new, so a post with no saving at all could score 79
  (a console bundle at its normal price did).
- Alerts and search: free shipping, stock and a good seller added up by themselves; a price that had never changed counted as "lowest ever".
- Feed reading: a free-shipping minimum or a "$200 off" was sometimes read as the item's price, and "up to 70% off" as its saving.

## Discover now
- The saving sets the highest score a pick can have. With none shown: 45, below "Good pick", and the pick says so.
- Only the seller's list price says it is cheaper: at most 69 ("Good pick"). "Great pick" needs a recent average or all-time low,
  community votes, or the deal site's editors.
- When a post says what the item usually sells for, that is compared instead of the list price.
- Picks already stored are rescored once after updating.

## Alerts and search now
- No saving against similar listings or price history: at most 50. A very small saving: at most 65, under the usual alert line of 70.
- Dearer than the same thing elsewhere: at most 55, even if it once cost more.
- A price that never moved is neutral, not "lowest".
- Search no longer shows a percentage worked out against unlike items ("86% off" on an accessory listed among consoles).

## Tested
84/84 on-device self-tests, 206 engine tests (7 skipped) and 8 screen tests, 0 failed. Checked on a phone with live feeds and a live store
search for the reported console.

## Limits
- The app only knows what the feed post and the stores it reads say. A padded list price with votes behind it can still pass, and a
  real deal that states no earlier price and has few votes will now score low.
