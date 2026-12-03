package com.dealhunter.app.net

/**
 * Reads the amounts in a block of product-card text and works out what each one *is*.
 *
 * A search-result card can contain the real price, a struck-through list price, a coupon price, a delivery fee,
 * "save $X" banners, monthly-payment teasers and "more options from $X" links. Taking the first (or the cheapest)
 * dollar figure gets it wrong; this classifies every amount from its surrounding words instead.
 */
object PriceText {
    enum class Role { CURRENT, LIST, COUPON, SHIPPING, MONTHLY, SAVINGS, OPTIONS, OTHER }

    data class Money(val value: Double, val start: Int, val end: Int, var role: Role = Role.CURRENT)

    data class Reading(
        val price: Double?,
        val priceMax: Double?,       // set when the price is a range ("$20 to $50")
        val listPrice: Double?,
        val couponPrice: Double?,
        val shipping: Double?,       // 0.0 when free, null when unknown
        val freeShipping: Boolean,
        val monthlyOnly: Boolean,    // only a "$x/mo" figure was found
    )

    // "$1,299.99", "$ 145 .99" (digits split across tags), "US $12"
    private val moneyRx = Regex("""(?:US\s?)?\$\s*(\d{1,3}(?:,\d{3})+|\d+)(?:\s*\.\s*(\d{2}))?""")
    private val rangeJoin = Regex("""^\s*(to|-|–|—)\s*$""", RegexOption.IGNORE_CASE)

    private val shipAfter = Regex("""^\s*(?:est\.?\s*)?(?:delivery|shipping|ship\b|postage|s&h|handling|for shipping)""", RegexOption.IGNORE_CASE)
    private val shipBefore = Regex("""(?:delivery|shipping|postage|handling)\s*[:\-]?\s*$""", RegexOption.IGNORE_CASE)
    private val couponAfter = Regex("""^\s*(?:with|w/|using|after|when you|apply)?\s*(?:a\s*)?(?:coupon|promo|code|clip)""", RegexOption.IGNORE_CASE)
    /** "$99.99 after $50 mail-in rebate", "$89 with instant savings", "$120 w/ promo code": a price that holds only after something else happens. */
    private val conditionalAfter = Regex("""^\s*(?:after|with|w/|net of|less)\s+(?:an?\s+|the\s+|your\s+)?(?:\$\s*[\d.,]+\s*(?:off\s*)?)?(?:mail[- ]in\s+|instant\s+|online\s+|combo\s+|bundle\s+|cart\s+|store\s+|manufacturer\s+)?(?:rebate|savings|discount|coupon|promo|code|clip|credit|trade|membership|member)""", RegexOption.IGNORE_CASE)
    private val couponBefore = Regex("""(?:coupon|promo code|with code|use code|code)\s*:?\s*$""", RegexOption.IGNORE_CASE)
    private val savingsBefore = Regex("""(?:save|saving|savings|extra|rebate|cash ?back|you save|instant savings|take|up to|after|less)\s*:?\s*(?:an additional\s*)?$|\+\s*$""", RegexOption.IGNORE_CASE)
    private val savingsAfter = Regex("""^\s*(?:\(\s*\d+\s*%|off\b|%\s*off|savings|rebate|mail[- ]in|cash ?back|back in|in rewards|reward)""", RegexOption.IGNORE_CASE)
    private val monthlyAfter = Regex("""^\s*(?:/\s*mo|per month|a month|monthly|/\s*month|x\s*\d+|for\s*\d+\s*(?:mo|months))""", RegexOption.IGNORE_CASE)
    private val monthlyBefore = Regex("""(?:as low as|from|only)\s*$""", RegexOption.IGNORE_CASE)
    private val listBefore = Regex("""(?:was|list(?:\s*price)?|msrp|orig(?:inal)?(?:\s*price)?|reg(?:ular)?(?:\s*price)?|comp\.?\s*value|comparable value|typical(?:\s*price)?|compare at|retail|rrp|sugg(?:ested)?(?:\s*retail)?|usually)\s*[:\-]?\s*$""", RegexOption.IGNORE_CASE)
    private val listAfter = Regex("""^\s*(?:list\b|msrp\b|was\b|original\b)""", RegexOption.IGNORE_CASE)
    private val optionsBefore = Regex("""(?:more options|other options|options from|buying choices|new from|used from|open[- ]box|renewed from|starting at|from|as low as|new & used|\d+\s+new|\d+\s+used)\s*:?\s*$""", RegexOption.IGNORE_CASE)
    private val otherBefore = Regex("""(?:trade[- ]?in|gift ?card|bid|deposit|financ|rewards|tax|fee)\s*:?\s*$""", RegexOption.IGNORE_CASE)
    private val freeRx = Regex("""\bfree\s+(?:\w+\s+)?(?:delivery|shipping|postage)\b|\bships?\s+free\b|\bfree\s+ship""", RegexOption.IGNORE_CASE)

    fun normalize(text: String): String = text.replace(' ', ' ').replace(Regex("\\s+"), " ").trim()

    fun amounts(raw: String): List<Money> {
        val text = normalize(raw)
        val out = ArrayList<Money>()
        for (m in moneyRx.findAll(text)) {
            val whole = m.groupValues[1].replace(",", "")
            val value = ((if (m.groupValues[2].isNotEmpty()) "$whole.${m.groupValues[2]}" else whole)).toDoubleOrNull() ?: continue
            if (value <= 0) continue
            val money = Money(value, m.range.first, m.range.last + 1)
            val before = text.substring(maxOf(0, money.start - 30), money.start)
            val after = text.substring(money.end, minOf(text.length, money.end + 34))
            money.role = when {
                shipAfter.containsMatchIn(after) || shipBefore.containsMatchIn(before) -> Role.SHIPPING
                couponAfter.containsMatchIn(after) || conditionalAfter.containsMatchIn(after) || couponBefore.containsMatchIn(before) -> Role.COUPON
                monthlyAfter.containsMatchIn(after) -> Role.MONTHLY
                savingsBefore.containsMatchIn(before) || savingsAfter.containsMatchIn(after) -> Role.SAVINGS
                listBefore.containsMatchIn(before) || listAfter.containsMatchIn(after) -> Role.LIST
                optionsBefore.containsMatchIn(before) -> Role.OPTIONS
                otherBefore.containsMatchIn(before) -> Role.OTHER
                monthlyBefore.containsMatchIn(before) && after.contains("mo", ignoreCase = true) -> Role.MONTHLY
                else -> Role.CURRENT
            }
            out += money
        }
        return out
    }

    fun read(raw: String?): Reading {
        val text = normalize(raw.orEmpty())
        val all = amounts(text)
        val unlabeled = all.filter { it.role == Role.CURRENT }.toMutableList()

        var price: Double? = null
        var priceMax: Double? = null
        if (unlabeled.size >= 2) {
            val a = unlabeled[0]; val b = unlabeled[1]
            if (rangeJoin.matches(text.substring(a.end, b.start))) {
                price = minOf(a.value, b.value); priceMax = maxOf(a.value, b.value)
                unlabeled.removeAt(1); unlabeled.removeAt(0)
            }
        }
        if (price == null && unlabeled.isNotEmpty()) { price = unlabeled.removeAt(0).value }

        val list = all.filter { it.role == Role.LIST && price != null && it.value > price }.maxOfOrNull { it.value }
            ?: unlabeled.firstOrNull { price != null && it.value > price && it.value <= price * 4 }?.value
        val coupon = all.firstOrNull { it.role == Role.COUPON }?.value
        val ship = all.firstOrNull { it.role == Role.SHIPPING }?.value
        val free = freeRx.containsMatchIn(text)
        val monthlyOnly = price == null && all.any { it.role == Role.MONTHLY }
        return Reading(price, priceMax, list, coupon, if (free && ship == null) 0.0 else ship, free, monthlyOnly)
    }
}
