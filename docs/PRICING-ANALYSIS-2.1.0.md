# Price Ping 2.1.0 - what changed and why

Feedback addressed: review grades still too generous, chart dots should show deal-score colours, a live review of how prices are read
from the major retailers, and a search that still isn't accurate enough.

## 1. Review analysis, retrained on current fake-review practice
**The problem, measured.** The 2.0.0 wording model was fitted on GPT-2-era text. Run against reviews written by today's models it flagged
0.4-0.5% of DeepSeek-v4-pro / GLM-5.2 reviews and 6.8% of GPT-4 / WizardLM reviews, and its AUC was 0.26-0.34: it rated modern fakes as
*more* genuine than real reviews. On top of that every product started at 88/100 and only lost points for what was detected, so
"nothing detected" meant an A.

**Data (kept outside the repo).** Salminen et al. 2022 (20k real Amazon + 20k GPT-2); Flowerly 2026 "modern-fake-reviews" and "-glm"
(CC-BY-4.0; fakes by DeepSeek-v4-pro and GLM-5.2, length- and rating-matched to real reviews); Netze et al. 2026 (GESIS, MIT;
smartphone reviews, 16 prompting strategies of GPT-4 and WizardLM, plus paid human fakes); Ott et al. 2011 (paid human hotel fakes).
Text is normalised (curly quotes, dashes) so the model cannot learn a corpus's typography.

**Model.** 27 structural cues (adds typo/polish cues: lowercase start, missing end punctuation, sentence capitals, contractions, word
variety, questions, ellipsis, brackets, em dash) plus a 1,100-entry word/phrase lexicon, fitted by class- and corpus-balanced logistic
regression (`lab reviewfit`, output `engine/TextModel.kt`). The lexicon is chosen only from corpora whose real and fake halves cover the
same products: a first fit learned "oppo" and "pixel" as fake-review words because the GPT-4 set is all smartphones.

| held-out share flagged | 2.0.0 | 2.1.0 |
|---|---|---|
| real Amazon reviews | 4.8% | 3.3-3.6% |
| DeepSeek-v4-pro fakes | 0.5% | 82% |
| GLM-5.2 fakes | 0.4% | 84% |
| GPT-4 / WizardLM fakes | 6.8% | 66% |
| GPT-2 fakes | 28% | 23% (AUC 0.79 -> 0.81) |
Generalisation (a generator left out of training): DeepSeek 68%, GLM 77-81%, GPT-4 class 44%. Paid human fakes stay hard (AUC about 0.65):
people cannot tell them apart either, so wording is only counted when many reviews trip it. Real phone/hotel reviews cross the line
more often (about 8-12%), so the product-level signal uses max(measured, 8%) as its baseline.

**Grades.** A product now starts at 76 (a plain B). Warnings subtract; evidence adds (verified buyers, first-hand detail, honest
complaints, steady dates, natural star spread, natural wording; up to +14). Few reviews cap the grade (low confidence 82, medium 92); a
rating with no review text never exceeds 79.
**New signals:** reviews mentioning a refund, gift card or payment for the review, or a seller asking for/changing it (the FTC's
2024 rule bans this); many reviews opening with the same words; unverified reviewers rating much higher than verified ones; a
near-perfect average with no complaint anywhere in the sample. Bot-like wording can now lower the trust score by up to 35 (was 25).

## 2. Chart dots coloured by deal score
Dots use the same four shades as the score rings (85+, 70+, 55+, below). Filled = same product, ring = similar, faded = out of stock;
the legend explains the colours.

## 3. Live review of prices at the major retailers (phone, 2026-12-02)
Cheapest cards of a search compared with their own product pages: Newegg 10/10 (SSD) and 10/10 (TV), Amazon 10/10, B&H 10/10, Micro
Center 10/10, Walmart 8/8, Best Buy 1/1 - no mismatches. Gaps found and fixed:
- **Best Buy search returned 18, 0 and 2 listings for the same query.** Its cards are placeholders until they load; the reader captured
  the page too early under load. It now waits (bounded) for placeholders to fill in.
- **Pages that list several prices.** The page reader used to take the cheapest offer in a page's data, which can be another seller's or a
  used copy while the shopper sees a different price (the $99 vs $149 pattern). It now prefers the new, in-stock offer, and when new
  offers differ or only a "from" price exists it says so: the deal page shows "lists several prices", and verification reports
  "not confirmed" instead of "correcting" a card to the cheapest seller. A page for a different condition cannot confirm a card either.
- **Conditional prices** ("$99.99 after $50 mail-in rebate", "with promo code") are no longer read as the price.
- eBay and Walmart product pages answered some requests with bot checks when many pages were read in a row; as before, these are
  reported, never bypassed.

## Tests
Lab: 138 passed, 0 failed (7 skipped: data not in repo) incl. `ProductPriceTest`, `ReviewModelTest` (with the research corpora when
`PP_REVIEW_ROOT` is set). On the phone: self-tests 72 (wording model and earned grades), 73 (several-seller pages, conditional prices),
74 (dot colours).
