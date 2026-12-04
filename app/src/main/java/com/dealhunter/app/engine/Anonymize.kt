package com.dealhunter.app.engine

/**
 * Takes names, and other things that point at a person, out of text before it is shown in a report or saved: reviews and the data about
 * them are kept, who wrote them is not. Reviewer names the store gave are removed wherever they appear; on top of that, email addresses,
 * phone numbers, links, @handles, usernames and the common ways of naming someone in a sentence. Free text can still hold a name none
 * of these catch.
 * Pure (no Android) for the desktop lab.
 */
object Anonymize {
    const val NAME = "[name]"

    /** What stores call a reviewer who gave no name: not a name, and ordinary words that must stay in the text. */
    private val labels = setOf("customer", "a customer", "anonymous", "amazon customer", "walmart customer", "a walmart customer", "walmartcustomer", "bestbuy customer",
        "best buy customer", "verified customer", "verified buyer", "verified purchaser", "shopper", "reviewer", "buyer", "user", "guest", "kindle customer", "ebay user", "ebay member")

    private val email = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")
    private val link = Regex("""\b(?:https?://|www\.)\S*[A-Za-z0-9/]""", RegexOption.IGNORE_CASE)
    private val phone = Regex("""(?<![\w$.])(?:\+?1[\-. ]?)?(?:\(\d{3}\)[\-. ]?|\d{3}[\-. ])\d{3}[\-. ]\d{4}(?!\w)""")
    private val atHandle = Regex("""(?<![\w\[])@[A-Za-z0-9_][A-Za-z0-9_.\-]{1,30}[A-Za-z0-9_]""")
    /** words_joined_like_this are usernames, not product names. */
    private val underscored = Regex("""(?<![\w])(?=[\w.\-]*[A-Za-z])[A-Za-z0-9]+(?:_[A-Za-z0-9.\-]*[A-Za-z0-9])+_?(?![\w])""")
    /** "seller techdeals99", "user mike.r": a word with digits or dots right after one of these is an account name. */
    private val account = Regex("""\b((?i:seller|user|username|member|account)\s+(?i:name[d]?\s+|is\s+)?["'“]?)(?=[A-Za-z0-9.\-]*[A-Za-z])(?=[A-Za-z0-9.\-]*(?:\d|\.[A-Za-z]))[A-Za-z0-9][A-Za-z0-9.\-]{2,30}[A-Za-z0-9]""")
    /** "a rep named Dana", "the seller, called Sam Lee". */
    private val named = Regex("""\b((?i:seller|rep|representative|agent|associate|employee|manager|cashier|driver|guy|lady|man|woman|person|tech|technician)\b,?\s+(?i:named|called|by the name of)\s+)\p{Lu}[\p{L}'\-]+(?:\s+\p{Lu}[\p{L}'\-]*\.?)?""")
    private val myName = Regex("""\b((?i:my name is|my name's)\s+)\p{Lu}[\p{L}'\-]+(?:\s+\p{Lu}[\p{L}'\-]*\.?)?""")
    private val titled = Regex("""\b(Mr|Mrs|Ms|Mx)\.?\s+\p{Lu}[\p{L}'\-]+""")
    /** A signature closing the review: "... Works great. - Dana R." or "Thanks, Dana". */
    private val signed = Regex("""([.!?)]\s*[\-–—~]{1,2}\s*|\b(?:Thanks|Regards|Cheers|Sincerely),\s+)\p{Lu}\p{Ll}+(?:\s+\p{Lu}\.?)?\s*$""")

    private fun isLabel(a: String) = a.lowercase().trim(' ', '.') in labels

    /** The ways one reviewer name can show up in text, as patterns. */
    private fun patterns(author: String): List<Regex> {
        val a = author.replace(Regex("""\s+"""), " ").trim().trim('.', ',', '-')
        if (a.length < 3 || isLabel(a)) return emptyList()
        fun bounded(body: String, ignoreCase: Boolean) =
            Regex("""(?<![\p{L}\p{N}_])$body(?![\p{L}\p{N}_])""", if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet())
        // a single ordinary-looking word ("Will", "Rose") only counts when written as a name, so the sentence survives
        fun asName(w: String): Regex {
            val cap = w.lowercase().replaceFirstChar { it.uppercase() }
            return bounded(setOf(w.takeIf { it.first().isUpperCase() } ?: cap, cap, w.uppercase()).joinToString("|", "(?:", ")") { Regex.escape(it) }, false)
        }
        val handle = a.any { it.isDigit() || it == '_' || it == '.' && !a.contains(' ') }
        val words = a.split(' ')
        return when {
            handle && words.size == 1 -> listOf(bounded(Regex.escape(a), true))
            words.size == 1 -> listOf(asName(a))
            else -> listOf(bounded(Regex.escape(a), true)) + words.map { it.trim('.', ',') }.filter { it.length >= 3 && it.all(Char::isLetter) && !isLabel(it) }.map { asName(it) }
        }
    }

    /** A scrubber for one product's reviews: [authors] are the names the store showed beside them. */
    class Scrubber(authors: Collection<String?>) {
        private val known = authors.filterNotNull().map { it.trim() }.distinct().sortedByDescending { it.length }.flatMap { patterns(it) }

        operator fun invoke(text: String): String {
            var t = email.replace(text, "[email]")
            t = link.replace(t, "[link]")
            t = phone.replace(t, "[number]")
            t = atHandle.replace(t, NAME)
            for (p in known) t = p.replace(t, NAME)
            t = underscored.replace(t, NAME)
            t = account.replace(t) { it.groupValues[1] + NAME }
            t = named.replace(t) { it.groupValues[1] + NAME }
            t = myName.replace(t) { it.groupValues[1] + NAME }
            t = titled.replace(t, NAME)
            t = signed.replace(t) { it.groupValues[1] + NAME }
            return t
        }
    }

    fun scrub(text: String, authors: Collection<String?> = emptyList()): String = Scrubber(authors)(text)
}
