# Price Ping 1.2.0 - more keyless sources, and upcoming-sale heads-ups

Date of research and captures: 2026-11-28.

## 1. More ways to find prices (still no key, no account, no bot check)
| Source | Verdict |
|---|---|
| Slickdeals front page `/rss/frontpage` | **used** (1.1.0). Allowed by robots.txt. |
| DealNews main feed `/?rss=1` | **used** (1.1.0). robots.txt allows; crawl-delay 2 s. |
| **Ben's Bargains** `feeds.feedburner.com/bensbargains` | **new**: 20 posts, "$X at Store" titles, the feed the site publishes. |
| **DealNews category feeds** (`/c39/Computers/`, `/c142/Electronics/`, `/c196/Home-Garden/`, `/c186/Gaming-Toys/`, `/c182/Office-School-Supplies/` + `?rss=1`) | **new**: read only for the kind of product you search (at most two per check), 30-minute cache. A live background check read 115 posts instead of 71. |
| Slickdeals search feed (`newsearch.php?...rss=1`) | **not used**: robots.txt Disallow for automated readers. |
| Reddit deal subreddits | **not used**: HTTP 429 to automated clients. |
| Brad's Deals feed, Woot feed, TechBargains feed | **not used**: 404 / not published / blocked. |
| Paid data sets and enterprise retailer APIs | not usable without keys or payment. |
| Captcha / bot-check bypass | **not built**, by design. |

**Politeness (learned the hard way):** a burst of test requests made DealNews answer HTTP 429. The app now fetches feeds one at a time, reuses each copy for 10-30 minutes, sends conditional requests, and after a 429/503 leaves that feed alone for 30 minutes (using the last copy meanwhile).

## 2. Upcoming-sale discovery
Two sources, both with **no extra network use**:
1. **Yearly sale calendar** (`SaleCalendar`): Black Friday-Cyber Monday (week before to Cyber Monday), After-Christmas clearance, Super Bowl TV sales, Presidents' Day, Memorial Day, Father's Day, back-to-school, Labor Day, plus the usual windows of the spring sale, Prime Day and the fall deal days (these three are marked "usual dates" because the stores announce the real ones only weeks ahead). Each event lists the product kinds it is known for (Super Bowl: TVs/audio/gaming; Presidents' Day: appliances/home/tools/TVs; back-to-school: computers/office...). **Heads-up:** one notification per event per year, 3 days before it starts, only if it matches at least one alert, naming the alerts it covers. It never repeats.
2. **Announcements found in the deal feeds**: posts such as "(starts 11/19) Sony WH-1000XM5 $228" are no longer shown as live deals (that was a bug in 1.1.0: a not-yet-started sale looked buyable). They are kept as *upcoming*, and when one matches an alert (relevance, accessory filter, price limits) and starts within a week, you get "Coming Fri 12/3: ... Community-reported - confirm at the store."

The Alerts screen shows a **Coming up** card (events on now / within 30 days that match your alerts, and matching announcements). Settings has an **Upcoming-sale heads-ups** switch (on by default). Heads-ups obey quiet hours (no checks, so none sent) and the same notification channel and sound as deals.

## 3. Tests
| Layer | Result |
|---|---|
| Desktop `SaleCalendarTest` (7): holiday date rules 2024-2035, once-only heads-up, category relevance, year wrap, odd inputs over 800 days, future posts held back from live deals, year rollover of "starts 1/5", category feed choice | 7/7 |
| All desktop tests | 36 run, 0 failures (6 corpus tests skip without a phone capture) |
| In-app self-tests incl. 39 (calendar + announcements) and 40 (a heads-up notification is really posted once, not repeated, then removed; made-up 2099 date so real tracking is untouched) | 40/40 |
| Live: scheduled background job on the phone with the 1.2.0 build | feeds=115 posts, 23 kept, no crash/ANR |
| UI | "Coming up" card shows Black Friday-Cyber Monday (on now) and After-Christmas clearance |

## 4. Known limits
* Calendar events are typical patterns, not store promises; the spring, Prime Day and fall events are labelled "usual dates".
* Feed announcements are community/editor posts; the feeds are small and curated, so a niche product often has none.
* Target, Costco and Best Buy still cannot be read directly; the feeds are the keyless route to their deals.
