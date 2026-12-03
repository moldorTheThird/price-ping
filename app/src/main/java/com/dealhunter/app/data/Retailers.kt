package com.dealhunter.app.data

enum class Kind { API, WEB, DEMO }

data class CredField(val key: String, val label: String, val secret: Boolean = true, val multiline: Boolean = false)

data class RetailerDef(
    val id: String,
    val name: String,
    val kind: Kind,
    val reliability: Double,        // 0..1 trust/ease-of-purchase prior used by the scorer
    val note: String,
    val fields: List<CredField> = emptyList(),
    val searchUrl: String? = null,  // for WEB kind; {query} is substituted
    val brandColor: Long = 0xFF64748B,
    val domain: String? = null,     // used for the Google price-lookup fallback
    val cats: Set<String> = emptySet(),   // product categories this store is worth asking about; empty = general store, always asked
    val membership: Boolean = false,      // prices need a paid membership (Costco, Sam's Club)
    val browser: Boolean = false,         // result pages are built by JavaScript: go straight to the on-device browser
)

object Catalog {
    val all: List<RetailerDef> = listOf(
        RetailerDef(
            "demo", "Demo Store", Kind.DEMO, 0.8,
            "Simulated prices so you can try the whole app without any API keys. Turn it off once real retailers are set up.",
            brandColor = 0xFF8B5CF6,
        ),
        RetailerDef(
            "feeds", "Community deal feeds", Kind.WEB, 0.6,
            "No setup: reads the public deal feeds of Slickdeals, DealNews (plus its category feeds for what you watch), Ben's Bargains and TechBargains. These reach stores that block apps (Target, Costco, Best Buy...). " +
                "Prices are posted by people or editors, so each is marked 'community-reported' and never used to judge other listings: confirm the price at the store.",
            brandColor = 0xFF16A34A,
        ),
        RetailerDef(
            "ebay", "eBay", Kind.API, 0.7,
            "Reads eBay search pages (Buy It Now). Optionally switch on the official Browse API: free keys at developer.ebay.com.",
            fields = listOf(CredField("app_id", "App ID (Client ID)", secret = false), CredField("cert_id", "Cert ID (Client Secret)")),
            searchUrl = "https://www.ebay.com/sch/i.html?_nkw={query}&LH_BIN=1",
            brandColor = 0xFFE53238,
            domain = "ebay.com",
        ),
        RetailerDef(
            "bestbuy", "Best Buy", Kind.API, 0.9,
            "Reads Best Buy search pages. Optionally switch on the official Products API: free key at developer.bestbuy.com.",
            fields = listOf(CredField("api_key", "API key")),
            searchUrl = "https://www.bestbuy.com/site/searchpage.jsp?st={query}",
            brandColor = 0xFF0046BE,
            domain = "bestbuy.com",
        ),
        RetailerDef(
            "walmart", "Walmart", Kind.API, 0.85,
            "Reads Walmart search pages. Optionally switch on the Affiliate API (Consumer ID, key version, RSA private key in PKCS#8 PEM).",
            fields = listOf(
                CredField("consumer_id", "Consumer ID", secret = false),
                CredField("key_version", "Key version", secret = false),
                CredField("private_key", "Private key (PEM)", multiline = true),
            ),
            searchUrl = "https://www.walmart.com/search?q={query}",
            brandColor = 0xFF0071CE,
            domain = "walmart.com",
        ),
        RetailerDef(
            "amazon", "Amazon", Kind.WEB, 0.9,
            "Reads public search pages (no key). Amazon often shows bot checks; Price Ping then pauses it and uses Google lookup if set up.",
            searchUrl = "https://www.amazon.com/s?k={query}",
            brandColor = 0xFFFF9900,
            domain = "amazon.com",
        ),
        RetailerDef(
            "newegg", "Newegg", Kind.WEB, 0.8,
            "Experimental: reads public search pages (no key).",
            searchUrl = "https://www.newegg.com/p/pl?d={query}",
            brandColor = 0xFFF7931E,
            domain = "newegg.com",
        ),
        RetailerDef(
            "target", "Target", Kind.WEB, 0.9,
            "Experimental: reads public search pages (no key). Target renders results with JavaScript, so this may return little.",
            searchUrl = "https://www.target.com/s?searchTerm={query}",
            brandColor = 0xFFCC0000,
            domain = "target.com",
        ),
        RetailerDef(
            "bhphoto", "B&H Photo", Kind.WEB, 0.9,
            "Experimental: reads public search pages (no key). Cameras, audio, computers and electronics.",
            searchUrl = "https://www.bhphotovideo.com/c/search?q={query}",
            brandColor = 0xFF4A4A4A, domain = "bhphotovideo.com", cats = setOf("electronics", "computers", "audio", "camera", "gaming"),
        ),
        RetailerDef(
            "microcenter", "Micro Center", Kind.WEB, 0.85,
            "Experimental: reads public search pages (no key). PC parts, computers and electronics. Many prices are in-store pickup.",
            searchUrl = "https://www.microcenter.com/search/search_results.aspx?Ntt={query}",
            brandColor = 0xFFE5172D, domain = "microcenter.com", cats = setOf("computers", "electronics", "gaming"),
        ),
        RetailerDef(
            "costco", "Costco", Kind.WEB, 0.9,
            "Costco's search page does not build its results for apps, so Price Ping reads Costco through the optional Google price lookup (set it up in the section below). Some prices are for members only.",
            brandColor = 0xFFE31837, domain = "costco.com", membership = true,
        ),
        RetailerDef(
            "samsclub", "Sam's Club", Kind.WEB, 0.85,
            "Experimental: reads public search pages (no key). Members-only pricing on many items.",
            searchUrl = "https://www.samsclub.com/s/{query}",
            brandColor = 0xFF0067A0, domain = "samsclub.com", membership = true,
        ),
        RetailerDef(
            "homedepot", "Home Depot", Kind.WEB, 0.9,
            "Experimental: reads public search pages (no key). Tools, appliances, home and garden.",
            searchUrl = "https://www.homedepot.com/s/{query}",
            brandColor = 0xFFF96302, domain = "homedepot.com", cats = setOf("home", "tools", "appliances"), browser = true,
        ),
        RetailerDef(
            "lowes", "Lowe's", Kind.WEB, 0.9,
            "Experimental: reads public search pages (no key). Tools, appliances, home and garden.",
            searchUrl = "https://www.lowes.com/search?searchTerm={query}",
            brandColor = 0xFF004990, domain = "lowes.com", cats = setOf("home", "tools", "appliances"), browser = true,
        ),
        RetailerDef(
            "officedepot", "Office Depot", Kind.WEB, 0.8,
            "Experimental: reads public search pages (no key). Office, computers and electronics.",
            searchUrl = "https://www.officedepot.com/a/search/?q={query}",
            brandColor = 0xFFCC0033, domain = "officedepot.com", cats = setOf("office", "computers", "electronics"),
        ),
        RetailerDef(
            "staples", "Staples", Kind.WEB, 0.8,
            "Experimental: reads public search pages (no key). Office, computers and electronics.",
            searchUrl = "https://www.staples.com/{query}/directory_{query}",
            brandColor = 0xFFCC0000, domain = "staples.com", cats = setOf("office", "computers", "electronics"), browser = true,
        ),
        RetailerDef(
            "adorama", "Adorama", Kind.WEB, 0.85,
            "Experimental: reads public search pages (no key). Cameras, audio and electronics.",
            searchUrl = "https://www.adorama.com/l/?searchinfo={query}",
            brandColor = 0xFF1B365D, domain = "adorama.com", cats = setOf("camera", "audio", "electronics", "computers"), browser = true,
        ),
        RetailerDef(
            "gamestop", "GameStop", Kind.WEB, 0.8,
            "Experimental: reads public search pages (no key). Games, consoles and accessories.",
            searchUrl = "https://www.gamestop.com/search/?q={query}",
            brandColor = 0xFFE4002B, domain = "gamestop.com", cats = setOf("gaming"),
        ),
        RetailerDef(
            "dell", "Dell", Kind.WEB, 0.85,
            "Experimental: reads public search pages (no key). Laptops, desktops and monitors sold by Dell.",
            searchUrl = "https://www.dell.com/en-us/search/{query}",
            brandColor = 0xFF007DB8, domain = "dell.com", cats = setOf("computers"), browser = true,
        ),
    )

    /** Not a store: free Google Programmable Search lookups used as a fallback price source. */
    val google = RetailerDef(
        "google", "Google price lookup", Kind.API, 0.7,
        "Free official API (100 lookups/day). Used automatically when a store can't be read directly. " +
            "1) At programmablesearchengine.google.com create a search engine set to 'Search the entire web' and copy its Search engine ID. " +
            "2) In console.cloud.google.com enable 'Custom Search API' and create an API key.",
        fields = listOf(CredField("api_key", "API key"), CredField("cx", "Search engine ID", secret = false)),
    )

    fun byId(id: String): RetailerDef? = all.firstOrNull { it.id == id }
}

/** Quiet-hours helper shared by UI and worker. */
fun inQuietHours(s: AppSettings, minuteOfDay: Int): Boolean {
    if (!s.quietEnabled) return false
    return if (s.quietStart <= s.quietEnd) minuteOfDay in s.quietStart until s.quietEnd
    else minuteOfDay >= s.quietStart || minuteOfDay < s.quietEnd
}
