# Price Ping 2.5.5

## A simpler layout
- Four tabs instead of six: Discover, Alerts, Deals, Reviews.
- Settings is a gear at the top of every tab: one short list that opens a page per topic. Stores is the first entry.
  A dot on the gear (and a card on Alerts) says when a store is waiting for a human check.
- Stores are one line each; tap one for its description, API switch and keys.
- Alert cards are shorter: filters on one line, the notify-at slider behind "Notify at N+".
- Deals has a single filter row (sort menu, then your alerts). Trust is only spelled out when it is below high.
- Content no longer runs under the status bar, and opening a deal no longer moves the list behind it.

## Personalized Discover (optional, off by default)
Turn it on from the card on Discover, during setup, or under Settings > Discover.

**What counts:** searches, alerts, purchases, saved picks, picks and deals opened, store links followed, shares,
"Watch price", review checks; hidden picks and dismissed deals count against. Recent actions weigh more (half after
30 days); alerts, saved picks and purchases count in full while they exist.

**What it changes:** matching deals rank higher and say why ("Because you're watching ..."); categories you follow bring
their own deal feed; repeats of one topic are spread out. Your avoided words and price limit still apply. With no
interests chosen, nothing is removed from the feed - the rest ranks below the matches.

**Privacy:** worked out on the phone, never sent anywhere. The activity file is in the app's no-backup folder.
Nothing is written while the setting is off, turning it off deletes the file, and "What Discover has learned" shows the
topics and lets you remove any of them.

**Limits:** it matches words and categories, not meaning, so expect some near misses. It can only rank what the public
deal feeds carry, and the feed re-ranks at the next refresh (pull down to do it now).

## Testing
Desktop lab 158 tests, 0 failed, 7 skipped (they need local data). On-device self-test 77/77.
