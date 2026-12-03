package com.dealhunter.app.net

import android.webkit.CookieManager

/**
 * The user's own Amazon sign-in, used only to read the review pages Amazon shows to signed-in shoppers.
 * The user signs in on Amazon's own page inside the app's browser (Price Ping never sees or stores the password); the session
 * lives in the app's browser cookies, shared with the hidden browser that loads review pages when the user checks a product.
 * Never used in the background. Signing out removes the Amazon cookies.
 */
object AmazonAccount {
    const val SIGN_IN_URL = "https://www.amazon.com/gp/sign-in.html"
    private const val HOME = "https://www.amazon.com"
    /** Session cookies Amazon sets only for a signed-in account. */
    private val sessionCookies = listOf("at-main", "sess-at-main", "x-main")

    fun signedIn(): Boolean = runCatching {
        val c = CookieManager.getInstance().getCookie(HOME).orEmpty()
        sessionCookies.any { n -> c.split(';').any { it.trim().startsWith("$n=") } }
    }.getOrDefault(false)

    fun signOut() {
        val cm = CookieManager.getInstance()
        val names = cm.getCookie(HOME).orEmpty().split(';').mapNotNull { it.substringBefore('=').trim().takeIf { n -> n.isNotBlank() } }.toSet()
        for (n in names) for (domain in listOf(".amazon.com", "www.amazon.com")) {
            cm.setCookie(HOME, "$n=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Domain=$domain; Path=/")
            cm.setCookie(HOME, "$n=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/")
        }
        cm.flush()
    }

    /** A page Amazon sent instead of reviews because the session ended. */
    fun isSignInPage(html: String): Boolean = html.contains("id=\"ap_email\"") || html.contains("name=\"signIn\"") || html.contains("ap_password")
}
