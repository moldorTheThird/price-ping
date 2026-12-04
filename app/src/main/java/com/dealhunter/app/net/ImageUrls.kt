package com.dealhunter.app.net

/** Picture links as feeds and stores write them, and how long a failed one is left alone. Pure (no Android) for the desktop lab. */
object ImageUrls {
    /**
     * A link the app can load: "//cdn.site/x.jpg" (Ben's Bargains writes them that way) and "http://" become https, a path is resolved
     * against [pageUrl]. null when it is not a web picture.
     */
    fun fix(url: String?, pageUrl: String? = null): String? {
        val u = url?.trim().orEmpty()
        return when {
            u.isEmpty() || u.startsWith("data:") -> null
            u.startsWith("https://") -> u
            u.startsWith("http://") -> "https://" + u.removePrefix("http://")
            u.startsWith("//") -> "https:$u"
            pageUrl != null -> runCatching { java.net.URI(pageUrl).resolve(u).toString() }.getOrNull()?.takeIf { it.startsWith("http") }?.let { fix(it) }
            else -> null
        }
    }

    /** [code]: the HTTP answer, or null when there was none (offline, timed out). A hiccup is retried soon; a missing picture much later. */
    fun retryAfterMs(code: Int?): Long = if (code == null || code == 408 || code == 429 || code >= 500) 45_000L else 30 * 60_000L
}
