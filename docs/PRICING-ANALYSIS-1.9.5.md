# Price Ping 1.9.5 - what changed and why

Feedback addressed: Discover views did nothing, the feed stopped scrolling, swipes fired while scrolling, a "1TB SSD" alert found
nothing, Amazon's rate-limit page, too many "?" review grades, no deal descriptions or promo codes on cards, and unreliable haptics.

## 1. Discover views
`TRENDING` used to mean "picks with no interest", which equals the whole feed when no interests are set, so it showed the same list as
For you. Views are now sort orders over the same picks (`DiscoverScreen.visible`):
- **For you**: score, with "keep scrolling" picks after the refresh's picks so the list only grows at the end.
- **Trending**: `hotness = votes / (ageHours + 2)^0.7 + discount% / 25`; posts without votes (DealNews, Ben's Bargains) count as 15.
- **Newest**: posted time. **Biggest discount**: discount % (picks without one after, by score).
The Top picks carousel only shows in For you and interest views.

## 2. Keep scrolling (`DiscoverEngine.loadMore`, `DealFeeds.more`)
DealNews ignores `page=` in its RSS (pages 1-3 were verified identical, 50 items each), so deeper "pages" are other feeds: Slickdeals'
Hot Deals forum RSS and 12 DealNews category feeds (all allowed by robots.txt; DealNews read 2.5 s apart). Each call reads at most 2 feeds
and stops after 6 new picks. On the phone: +23, then +29 picks. Pages restart at the next refresh; old extra picks age out with the
normal clean-up.

## 3. Swipe (`SwipePick`)
Replaced `SwipeToDismissBox` (velocity-triggered, no axis lock) with a custom gesture: the drag must move sideways more than 1.5x touch
slop and 2.5x more than it moves vertically, vertical movement past slop hands the gesture to the list, and only distance (40% of the
card) acts, never a flick. On the phone: two diagonal scrolls did nothing, a 27% swipe did nothing, full swipes saved and unsaved.

## 4. Mistyped searches (`Relevance.glueUnits`, `suggest`, `hint`)
- Query tokens glue a number to the unit after it ("1 TB" -> "1tb").
- When at most one listing matches and 4+ were dropped as not relevant, `suggest` swaps each search word that no title has for a word
  the titles use (2+ times) that is one edit away (two for 7+ letters), keeping the digits ("1TD" -> "1TB", never "2TB"). It is offered only
  when the fixed search matches 2+ titles and more than before. The alert card shows it with **Use it** (`vm.fixAlertQuery`).
- On a live "1TD SSD" alert: 382 listings dropped as not relevant -> "No listing mentions '1td' - did you mean '1TB SSD'?".

## 5. Amazon "Sorry! Something went wrong"
`WebFetcher.resetSession`: clears the WebView cache and the site's web storage, and Amazon's cookies only when the user is not signed in;
at most once per 10 minutes per site; then the page is read once more after 4 s. Never used for bot checks. On the phone the reset ran,
but plain HTTP without cookies got the same page, so the limit is on the connection, not the session. Hence `Cooldown.rest`: after the
retry fails, the store rests 45 minutes (then 90) instead of being asked again every check.

## 6. Review grades
Most "?" grades were pages with a rating and count but no review texts (Amazon signed out) or 1-2 texts. New ratings-only assessment
(confidence 1, base 80, capped at 84 = B): near-perfect (4.8+) from under 300 ratings -8, a believable 3.9-4.75 average from 500+ +3,
under 3.5 -4, under 50 ratings -4, mixed "Customers say" themes +2, only-praise themes -2. The reward-review penalty in fewer than 5
reviews is capped at 4 per review (2 of 2 is not "100% of reviews"). Real store pages graded: 7 of 7 (was 4 of 7). Deal pages offer
**Sign in to Amazon** when a grade was judged without texts; community deals use the product link in the post (`productUrl`).

## 7. Descriptions and codes (`DealFeeds.summary`, `coupons`, `clipCoupon`, `productUrl`)
Summary: the description without vote counts, links, bulletin-board tags, "Features"/"Note" tails and Slickdeals' repeated copy,
1-2 sentences, at most 240 characters. Codes: "code"/"promo code"/"coupon code" followed by 4-24 characters that contain a digit or are
written in capitals; ordinary words are never codes. DB v9 adds `discover.summary/coupons/clipCoupon/productUrl`, `listings.productUrl`,
`alerts.hint` (migration keeps all data; verified on the phone: 87 picks and the saved pick survived). On the phone: 131 of 132 picks
described.

## 8. Haptics (`Feel.kt`)
Every Button, OutlinedButton, TextButton, FilledTonalButton, IconButton, FilledTonalIconButton, ExtendedFloatingActionButton,
DropdownMenuItem, Checkbox, RadioButton, AssistChip and SuggestionChip gets touch feedback through same-package wrappers. Effects are
debounced (one per 90 ms; the action runs first so a screen's own confirm/reject wins). When the view is detached (a dialog closed by the
same tap - the usual reason a press felt dead) the same effect plays on the vibrator, unless the phone's touch feedback is off. The tick
is CLOCK_TICK (SEGMENT_TICK was too faint).

## Tests
Desktop: 103 passed, 0 failed, 7 skipped (research data sets not in the repo). New: FeedDetailsTest (real Slickdeals / DealNews feeds),
TypoTest, ReviewCoverageTest. On the phone: self-tests 66-68 added; 67/68 passed (63 failed: Amazon showed a bot check, never worked around).
