# Price Ping 2.6.4

Missing pictures, and sold-out deals that did not say so.

## Pictures
- Ben's Bargains writes its picture links without "https:", so none of that feed's pictures could load. They do now.
- A picture that failed once (a moment offline, a busy server) was not tried again until the app restarted. It is retried now.

## Sold out
- A deal card in Deals and in search shows "SOLD OUT", with a greyed picture and a score of 25 or less. No need to open it.
- Search results often don't say that something is sold out; the product page does. The app reads the pages of the cards you are
  looking at, one at a time: each at most every 3 hours, at most 8 per store and 24 in all per 10 minutes. A store that showed a bot
  check is left alone.
- What a page said is remembered for a day, counts over the search card in the next checks, and a sold-out deal is not announced.
- Sold-out deals rank last under "Best deal" the next time the list is shown; cards don't jump while you are looking at them.
- Walmart's product pages are now read for stock too.

## Limits
- A card the app has not reached yet, or whose store won't show it the page, carries no label.
- "Sold out" is what the store's web page shows the app. Micro Center's page can speak for shipping only: a store near you may still
  have it on the shelf.
- Discover picks come from deal posts and are not stock-checked.
