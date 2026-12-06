package com.dealhunter.app.engine

/** An alert's optional "tell me when it is at or under $X". The price compared includes shipping. */
object TargetPrice {
    fun met(landed: Double, target: Double?): Boolean = target != null && target > 0 && landed > 0 && landed <= target + 0.004

    fun money(v: Double): String = if (v == Math.floor(v)) "$%,.0f".format(java.util.Locale.US, v) else "$%,.2f".format(java.util.Locale.US, v)

    fun reason(target: Double): String = "at or under your ${money(target)} target"
}
