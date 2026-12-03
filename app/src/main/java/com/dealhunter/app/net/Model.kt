package com.dealhunter.app.net

import java.net.URLEncoder

data class SearchQuery(
    val text: String,
    val minPrice: Double? = null,
    val maxPrice: Double? = null,
    val condition: String = "ANY",
    val limit: Int = 20,
    /** The alert's usual (new-equivalent) price from earlier checks, when known: lets eBay be asked for the cheapest listings above a floor. */
    val marketHint: Double? = null,
    /** An interactive search (Discover): the quickest useful answer - one cheapest-first page, no extra pauses. Background checks read deeper. */
    val quick: Boolean = false,
)

/** One product as read from a store page or API, before any scoring. Everything except the first five fields is optional. */
data class RawListing(
    /** The store's own id for the product when it has one (ASIN, eBay item number...). Falls back to the URL / title. */
    val itemId: String,
    val title: String,
    val price: Double,
    val shipping: Double? = null,       // null = unknown; 0.0 = free
    val listPrice: Double? = null,      // the store's "was / list" price
    val inStock: Boolean = true,
    val condition: String = "UNKNOWN",  // NEW | REFURB | USED | UNKNOWN
    val url: String,
    val imageUrl: String? = null,
    val sellerRating: Double? = null,   // seller feedback 0..1 (eBay-style), when the page shows it
    val freeShipping: Boolean? = null,
    val priceMax: Double? = null,       // upper end when the page shows a price range (variants); price is then the low end
    // ---- trust inputs ----
    val seller: String? = null,
    val sellerReviews: Int? = null,     // how many feedback ratings the seller has
    val itemRating: Double? = null,     // 0..5 stars for the product / listing
    val ratingCount: Int? = null,
    val soldCount: Int? = null,
    val location: String? = null,       // where it ships from, e.g. "United States", "China"
    val marketplace: Boolean? = null,   // true = third-party seller on a marketplace, false = sold by the store itself
    val couponPrice: Double? = null,    // price that needs a coupon (informational, never used as the price)
    val typicalPrice: Double? = null,   // the store's own "typical / comparable value" reference
    val badges: List<String> = emptyList(),   // lowercase tags: sponsored, refurbished, lowest-30d, ...
    val blurb: String = "",             // short raw card text, used for red-flag keywords
    val auction: Boolean = false,
    /** For a community deal post: the store's own product page the post links to (reviews and the live price are read there). */
    val productUrl: String? = null,
)

data class Selectors(val item: String, val title: String, val price: String, val link: String, val image: String)

fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

private val euPrice = Regex("""(\d{1,3}(?:\.\d{3})*|\d+),(\d{2})(?!\d)""")
private val usPrice = Regex("""\d{1,3}(?:,\d{3})+(?:\.\d+)?|\d*\.\d+|\d+""")

/** First price-looking number in free text. Handles "$1,299.99", "12,50 EUR" (decimal comma), "$.99" and ranges (takes the first). */
fun parsePrice(raw: String?): Double? {
    val s = raw?.trim().orEmpty()
    if (s.isEmpty()) return null
    val us = usPrice.find(s)
    val eu = euPrice.find(s)
    val v = if (eu != null && (us == null || eu.range.first <= us.range.first))
        (eu.groupValues[1].replace(".", "") + "." + eu.groupValues[2]).toDoubleOrNull()
    else us?.value?.replace(",", "")?.toDoubleOrNull()
    return v?.takeIf { it > 0 && it.isFinite() }
}
