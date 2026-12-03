package com.dealhunter.app.engine

import android.content.Context
import java.io.File

/**
 * Which review wordings have been seen on which product, so that text reused across products can be noticed. Holds only one-way
 * fingerprints (never the review or the reviewer), in the app's no-backup folder; "Clear all" on the Reviews tab deletes it.
 */
object ReviewMemory {
    private const val MAX = 4000
    private fun file(ctx: Context) = File(ctx.noBackupFilesDir, "review_fingerprints.tsv")

    private fun read(ctx: Context): List<Pair<String, String>> = runCatching {
        file(ctx).takeIf { it.exists() }?.readLines()?.mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }
    }.getOrNull().orEmpty()

    /**
     * The first words of a product's name: two stores selling the same product (and so showing the same copied reviews) must not look
     * like two products.
     */
    fun productKey(title: String?): Set<String> = title?.let { DealMatch.tokens(it) }.orEmpty()
    private fun sameProduct(a: Set<String>, b: Set<String>): Boolean {
        val small = minOf(a.size, b.size)
        return small == 0 || a.count { it in b } >= minOf(3, (small + 1) / 2)
    }

    /** Fingerprints among [prints] that were earlier seen on a clearly different product. */
    @Synchronized
    fun seenElsewhere(ctx: Context, productTitle: String?, prints: Set<String>): Set<String> {
        val key = productKey(productTitle)
        if (key.isEmpty() || prints.isEmpty()) return emptySet()
        return read(ctx).filter { it.first in prints && !sameProduct(key, it.second.split(' ').toSet()) }.map { it.first }.toSet()
    }

    @Synchronized
    fun remember(ctx: Context, productTitle: String?, prints: Set<String>) {
        val key = productKey(productTitle).take(10).joinToString(" ")
        if (key.isEmpty() || prints.isEmpty()) return
        val old = read(ctx)
        val have = old.map { it.first + "\t" + it.second }.toHashSet()
        val all = old + prints.map { it to key }.filter { it.first + "\t" + it.second !in have }
        runCatching { file(ctx).writeText(all.takeLast(MAX).joinToString("") { it.first + "\t" + it.second + "\n" }) }
    }

    @Synchronized
    fun clear(ctx: Context) { file(ctx).delete() }

    /** Analyze [data] with what is remembered, then remember it. */
    fun analyze(ctx: Context, data: ReviewData, now: Long): ReviewReport {
        val prints = data.reviews.filter { !it.syndicated }.mapNotNull { ReviewAnalysis.fingerprint(it.text) }.toSet()
        // without a product name there is nothing to tell two products apart by
        val title = data.productTitle?.takeIf { productKey(it).size >= 3 && !it.endsWith(" product") }
        val report = ReviewAnalysis.analyze(data, now, seenElsewhere(ctx, title, prints))
        remember(ctx, title, prints)
        return report
    }
}
