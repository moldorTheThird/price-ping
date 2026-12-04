# Price Ping 2.6.1

Reviews and deal data are kept; the names of the people behind them are not. Plus four fixes to the eBay API path.

## Names are not stored
- The "same reviewer, several reviews" warning no longer says which name. The check itself is unchanged.
- Quoted review text is cleaned before it is shown or saved: reviewer names the store gave, email addresses, phone numbers, links,
  @handles, usernames, and common ways of naming someone ("a rep named ...", "my name is ...", a signature at the end).
- A phrase quoted from several reviews is only quoted if it survives that cleaning.
- Reports saved by earlier versions are cleaned once, when the updated app first starts.
- Developer mode no longer captures review pages, product pages or any eBay page; old captures of those are deleted.
- Limit: free text can name someone in a way none of these rules catch, and quoted wording can still be searched for on the store.
- Limit: reports saved earlier did not keep reviewer names, so cleaning them relies on the other rules.

## eBay API
- New keys are tried as soon as they are saved, and the store card says whether eBay accepted them.
- No more "invalid currency filter" warning on searches without a price range.
- A sign-in token is only reused for the keys it was issued for.

## Small fixes
- Search no longer shows "Still waiting for" with no store name while it finishes.
- The sale heads-up self-test waits for Android to post the notification before counting.

## Known, not fixed
- A search with several hundred results can spend a long while "Finishing up".

## Tested
84/84 on-device self-tests, 195 engine tests (7 skipped) and 8 screen tests, 0 failed. eBay accepted and rejected keys, and a live
search through the official API, were checked on a phone.
