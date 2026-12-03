# Price Ping 2.6.0

This release works through the ten open issues. Numbers are measurements; "limit" lines say what is still not solved.

## Best Buy half-loaded results (#1)
- The page's product boxes are counted against the listings read. Fewer than 60% (of 6 or more) is "partial results": said on the
  alert card and under search results, never cached, and the deals found by an earlier full read are kept for up to a day.
- The same keep-for-a-day rule now covers any store that errors or is paused. Before, one failing store had its deals cleared by
  a check in which other stores answered.
- Limit: Best Buy's throttling itself is unchanged. The official Products API (free key) is the way to get everything.

## eBay and Walmart bot checks (#2)
- At most 2 product pages per eBay / Walmart per check run (3 elsewhere), with extra spacing between them.
- A price the page agreed with in the last 6 hours is not read again.
- A deal whose price was not checked says so in its notification.
- Bot checks are still never worked around.

## Reviews (#3, #4)
- Word-for-word reuse of a review across different products is a new warning sign. Only one-way fingerprints are stored.
- Up to 25 flagged reviews are kept (5 shown, then "Show all"), each with its reasons.
- Phone reviews have their own threshold (0.71). Lab corpora, genuine smartphone reviews flagged: 8.7% -> 4.3%. The price:
  machine-written phone reviews caught 66% -> 57%, paid human fakes 14% -> 10%.
- Limit: paid human fakes remain hard to tell from real reviews by wording. No newer labelled data was added.

## Short price history (#5)
- A new alert uses readings other alerts already recorded for the same listing.
- Deals with under 3 readings are marked "Little price history yet"; the deal page says how confident the verdict is.
- Not done: seeding from third-party price-history sites, whose terms do not allow it.

## Tests on every push (#6)
- Added screen tests (Robolectric, no phone or emulator) to go with the engine tests.
- `docs/ci/tests.yml` runs both and a debug build on every push; no step contacts a store. **Not switched on yet**: it has to be
  copied to `.github/workflows/`, which needs an account permission the publishing login does not have.
- `gradle.properties` no longer holds paths from one PC, so a fresh clone builds.
- Limit: the 84-step self-test still needs a real phone.

## Store page changes (#7)
- One small hand-written page per store reader runs with the engine tests.
- A store that used to return listings and now returns none for several different searches is flagged under Stores.
- Limit: no scheduled live comparison against real store pages.

## Discover (#8)
- Added the TechBargains feed (robots.txt allows it; read at most every 2 hours, newest 250 posts).
- The same deal worded differently by two sites shows once and keeps either site's promo code; hiding it hides both.
- Codes written as "enter X at checkout" are read; "Code needed" is shown when a post does not spell the code out; a
  "Needs a code" view lists them.
- A feed that an ad blocker on the phone refuses is skipped quietly.

## Battery (#9)
- Alerts unchanged for 8 checks run half as often, for 24 checks a third as often, never more than 3 hours apart. Any change, ping,
  edit or relevant sale resets it. Switchable.
- The hidden browser is skipped for 24 hours at a site where it added nothing 4 times running.
- Settings shows a week of background checks, working time and browser page loads.

## Accessibility (#10)
- Score rings, grades and the chart have spoken descriptions. Chart dots differ by shape as well as colour, and can be listed.
- Discover picks have a menu (and screen-reader actions) for Save and Not interested, so no swipe is needed.
- Fixed at large font sizes: the discount broke one character per line; price, legend and header rows now wrap.
- Limit: not tried with TalkBack itself by hand.

## Other fixes found on the way
- Two quick settings changes could overwrite each other.
- The Deals tab could show an empty list after the alert it was filtered to was deleted.
- Editing an alert's search left deals from the old search listed.
