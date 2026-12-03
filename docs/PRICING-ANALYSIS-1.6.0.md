# Price Ping 1.6.0 - Discover, touch feedback and smooth motion, and a storage watcher

Date: 2026-11-29. Test phone: Android 17 (API 37). Database v5 -> v6 (adds the `discover` table; nothing else changes).

## 1. Discover (the new home tab)
The app now opens on **Discover**: the best deals from the public deal feeds, picked for what the user is into.

**Setup** (first-run step 5, the Discover tab's "Pick interests" card, or Settings > Discover > Interests & preferences):
20 interests (computers, video games, phones, headphones/audio, TVs, smart home, kitchen, home, tools/DIY, outdoors,
fitness, clothing, toys/LEGO, cameras, office, car, pets, beauty, books/movies/music, groceries), free-text hobbies or
things being hunted ("espresso, woodworking, 4K monitor" - these count the most), deal styles (big discounts 30%+,
cheap finds under $25, crowd favourites, big-ticket $100+ off), a price limit, words never to show, refurbished on/off,
and whether to also show exceptional "Trending" deals outside the interests. "Just show top deals" works with no setup.

**Where picks come from** - no keys, accounts or bot checks: Slickdeals front page, DealNews, Ben's Bargains, plus the
DealNews category feed for each chosen interest (computers, electronics, home, gaming, office). Feeds are read one at a
time and cached 10-30 minutes (shared with the alerts' feed source). Posts now carry what Discover ranks on:

| Feed (captured) | Posts | Photo | "Was" price found | Popularity |
|---|---|---|---|---|
| Slickdeals front page | 25 | 25 | 4 | thumbs-up on all 25 |
| DealNews | 46 | 46 | 37 | categories on 42, editor picks |

The "was" price is read from the post ("was $129", "on sale from $124.97", "a savings of $68", "40% off") and must be
5%..10x above the deal price; coupon thresholds ("$10 off orders of $50") are ignored.

**Ranking** (`engine/Discover.kt`, pure, lab-tested): score = 45% match (own keywords 1.0, interest keywords 0.8+, DealNews
category agreement +0.1) + 40% deal quality (stated discount, thumbs-up, editor pick; an unknown discount counts less) +
15% freshness (posts older than 7 days dropped). Then: deal styles +8 each when met; membership-only and price-range posts
-5; and **learning** - opening a pick +1, saving +2, hiding -2 for its interest (kept within -10..10, each net point moves
the score 4%, at most 20%). The same deal on two feeds shows once. Trending picks are capped at a third of the user's own
matches (4-12) so they season the list rather than take it over; the Top picks carousel prefers the user's matches.

**Live on the phone** (interests computers + video games + headphones + tools, keyword "espresso"): 7 feeds, 201 posts ->
57 picks in under a second after the feeds were cached; top pick a MacBook Air at $999 (+356 thumbs-up, score 90), then
gaming headsets / turntables at 33-43% off. With no preferences: 88 picks from the 3 general feeds, 68 with photos.

**Screen**: header with refresh time and an interests button; pull down to refresh; chips per interest, "Saved (n)",
"Your keywords", "Trending"; **Top picks** carousel (big photo, % off badge, score); **More for you** list - swipe right to
save, left to hide (with Undo); **From your alerts** (the best-scoring deals from the user's alerts). Tapping a pick opens its
page: photo, price / was / saving, posted when and where, **Why it's picked for you**, coupon / Prime / membership notes,
**Watch price** (creates an alert from the title with a price cap 10% above today's price, checked straight away),
**Not interested**, Save, Share, **Open deal**.

**Pings**: a notification ("Picked for you: ...") when a *new* pick scores at least the standout score (default 85), at most
2 per refresh and the daily limit (default 3), never on the very first fill; own channel "Discover picks". Background
refresh every 1/3/6/12 hours or only when opened (default 3 h); it rides on the same WorkManager job as the alerts (with no
alerts, the job runs at the Discover interval; with neither, nothing is scheduled).

**Settings > Discover**: interests, refresh interval, standout pings (score, per day), and **Delete my preferences** -
erases interests, keywords, styles, price limit, avoided words, what was learned, and all Discover picks (saved and hidden
too). Alerts, deals and other settings stay. Tested on the phone: Discover returns to its setup card.

## 2. Touch feedback and motion
- **Haptics** (`ui/Feel.kt`) use Android's own effects, so they follow the phone's touch-feedback setting: a click on taps,
  cards, tabs and buttons; a detent tick per step on sliders and on chips; toggle-on/off on switches; confirm on save /
  clean-up / setup done; reject on dismiss / hide; a tick when a swipe passes the point of no return. App-wide switches,
  chips and sliders get this through same-named wrappers (verified in the compiled screens: none call the plain
  Material switch). Settings > Interface > Haptic feedback turns it off.
- **Motion**: tabs cross-fade with a slight zoom; pushed screens slide; deal and pick pages rise in and sink away; cards
  shrink slightly while pressed and spring back; score rings fill up; photos fade in; list items glide when one is removed;
  shimmering placeholders while the first picks load; first-run pages slide. Settings > Interface > Smooth animations
  (also off when Android's "remove animations" is on).
- Undo snackbars for hiding a pick and dismissing a deal.

## 3. Storage watcher (`engine/DataManager.kt` + pure `engine/StoragePolicy.kt`)
**What the phone showed before 1.6.0: 80.4 MB, of which 79.8 MB was the hidden browser's web cache** (store pages and
scripts it loads for JavaScript-built stores). The database itself was 574 KB.

| Rule (default limit 50 MB; 25/50/100/200 MB in Settings > Storage & data) | |
|---|---|
| Price readings | last 30 days kept whole; 30-90 days -> each day's low and high; older -> each week's low and high; nothing older than 180 days (365 at 100 MB+); max 400 per listing and 60,000 in total (oldest first); the newest reading of a listing is never removed |
| Deals | removed 30 days after no store shows them; max 300 per alert and 2,000 in total (active and best-scoring kept) |
| Dismissals | newest 3,000 kept |
| Discover | unsaved picks gone from the feeds for 4 days removed; max 400 unsaved + 200 saved; "not interested" remembered 60 days |
| Left-overs | rows of deleted alerts; per-store counters of deleted alerts |
| Files | app cache trimmed (oldest first, files used in the last 10 minutes spared) to 40% of the limit **after every check**; developer captures capped at 50 MB |
| Database file | `VACUUM` after a big clean-up or weekly when over half the limit, so freed space goes back to the phone |
| Memory | photo cache sized to the phone (1/8 of the app's memory, 8-32 MB), emptied when Android asks for memory |

Runs: a full clean-up once a day after a background or manual check, immediately (with stricter caps) when the database
passes 80% of the limit, and on demand (**Clean up now**). Sign-in cookies from "Verify in browser" are shown but never
trimmed, so verified stores stay verified. Alerts and settings are never removed.

On the phone: **Clean up now freed 60.3 MB (80.4 MB -> 20.1 MB)**; the database, alert and deals were untouched.

## 4. Tests
| Layer | Result |
|---|---|
| Desktop lab | 73 tests, 0 failures (6 corpus tests skip without a capture). New: DiscoverTest 9 (real feeds: photos / was price / thumbs-up; interests, keywords, filters, styles, affinity, freshness, de-duplication, 2,000-case fuzz), StoragePolicyTest 6 (thinning keeps lows/highs and the newest reading, per-listing cap, file trimming, cap scaling) |
| In-app self-tests (Android 17) | 52/52. New 47-52: Discover ranking, live Discover picks, picks storage and caps, storage rules on a scratch database (601 -> 260 readings with low/high kept, orphans removed, deals capped), the real database upgraded to v6 with the alert intact, storage within the limit |
| On the phone | upgrade from 1.5.0 kept the alert and deals; Discover setup, picks, pick page, save, swipe-to-hide with Undo, open deal, Storage screen, clean-up, Delete my preferences; no crash or ANR in logcat |

## 5. Known limits
- Feed prices are what the post says; the pick page links to the post, which links to the store. Discover's "was" price is the post's own claim.
- Only five DealNews category feeds exist for the interests; other interests are matched within the general feeds, so they get fewer picks.
- Haptics need the phone's own touch feedback on (it is on the test phone).
