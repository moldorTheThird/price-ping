package com.dealhunter.app.engine

/**
 * How Price Ping behaves towards store sites so that they have less reason to show a bot check. Nothing here gets past or
 * answers a check: it is about asking less often, stopping when asked to, and being the same ordinary browser from one visit to
 * the next. Pure (no Android) so the desktop lab tests it.
 */
object Politeness {
    private val chromeMajor = Regex("""Chrome/(\d{2,4})\.""")

    /** Used when the phone's own browser version cannot be read. */
    const val FALLBACK_VERSION = 124

    /**
     * The browser name sent to stores: the version of the browser engine this phone really has, in Chrome's reduced form (no
     * device model or exact system version). A version years behind the engine that actually loads the page stands out.
     */
    fun userAgent(deviceDefault: String?): String {
        val v = deviceDefault?.let { chromeMajor.find(it) }?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it >= FALLBACK_VERSION } ?: FALLBACK_VERSION
        return "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$v.0.0.0 Mobile Safari/537.36"
    }

    private const val MINUTE = 60_000L
    const val MIN_WAIT = MINUTE
    const val MAX_WAIT = 6 * 60 * MINUTE
    /** When a store says "slow down" without saying for how long. */
    const val DEFAULT_WAIT = 30 * MINUTE

    /** How long a Retry-After header (seconds, or a date) asks us to wait, kept between a minute and six hours. */
    fun retryAfterMs(header: String?, now: Long): Long {
        val h = header?.trim().orEmpty()
        val ms = h.toLongOrNull()?.let { it.coerceIn(0, MAX_WAIT / 1000) * 1000 }
            ?: runCatching { java.time.ZonedDateTime.parse(h, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now }.getOrNull()
            ?: DEFAULT_WAIT
        return ms.coerceIn(MIN_WAIT, MAX_WAIT)
    }

    /** Background page reads stay away from a store after a bot check: 25 minutes, doubling each time it happens again, up to 6 hours. */
    fun pageRestMs(strikes: Int): Long = ((25 * MINUTE) shl (strikes.coerceIn(1, 6) - 1)).coerceAtMost(MAX_WAIT)

    /** Strikes older than this are forgotten. */
    const val STRIKE_MEMORY = 24 * 60 * MINUTE

    /** How long "plain request refused, browser worked" is remembered before the plain request is tried again. */
    const val BROWSER_FIRST_MS = 3 * 24 * 60 * MINUTE
}
