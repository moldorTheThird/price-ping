package com.dealhunter.app.engine

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * What a title or a search says about a product's *specifications* (capacity, interface, form factor, PCIe generation), so a search for
 * "2TB NVMe SSD" doesn't return a SATA drive, an external USB drive or a 1TB model, and prices are only compared between like drives.
 * Pure (no Android) so the desktop lab tests it against real store titles.
 */
object SpecMatch {
    data class Specs(
        /** Capacities in GB, normalised ("1 TB", "1000GB", "1024GB" are all 1000). */
        val capacityGb: Set<Int> = emptySet(),
        /** "nvme", "sata" */
        val iface: Set<String> = emptySet(),
        /** "m2", "2.5", "external" */
        val form: Set<String> = emptySet(),
        /** PCIe generation 3, 4, 5 */
        val gen: Set<Int> = emptySet(),
    ) {
        val isEmpty get() = capacityGb.isEmpty() && iface.isEmpty() && form.isEmpty() && gen.isEmpty()
    }

    private val capRx = Regex("""(?i)(?<![\d.])(\d+(?:\.\d+)?)\s*(tb|gb)\b""")
    private val genRx = listOf(
        Regex("""(?i)\bgen(?:eration)?\s*[-.]?\s*([345])\b"""),
        Regex("""(?i)\bpci(?:e|\s?express)?\s*(?:gen\s*)?([345])(?:\.0)?\b"""),
        Regex("""(?i)\bpcie([345])\b"""),
    )
    private val externalRx = Regex("""(?i)\bexternal\b|\bportable\b|\busb[- ]?[ac3]\b|\bthunderbolt\b|\bpassport\b|\benclosure\b|\bpocket\b""")
    private val internalWords = Regex("""(?i)\binternal\b|\bnvme\b|\bm\.?2\b|\bsata\b|\b2\.5\b|\bpcie?\b""")

    private fun normGb(v: Double, unit: String): Int {
        val gb = if (unit.equals("tb", true)) v * 1000.0 else v
        // marketing sizes: 960 / 1000 / 1024 are "1TB"; 1920 / 2000 / 2048 are "2TB"
        if (gb >= 900) { val tb = gb / 1000.0; val r = tb.roundToInt(); if (r >= 1 && abs(tb - r) <= 0.1 * r + 0.03) return r * 1000 }
        return gb.roundToInt()
    }

    fun of(text: String): Specs {
        val t = text.replace(' ', ' ')
        val caps = capRx.findAll(t).mapNotNull { m -> m.groupValues[1].toDoubleOrNull()?.let { normGb(it, m.groupValues[2]) } }
            .filter { it >= 16 }.toSet()
        val lower = t.lowercase()
        val iface = buildSet {
            if (Regex("""\bnvme\b|\bnvm\s?e\b""").containsMatchIn(lower)) add("nvme")
            if (Regex("""\bsata\b""").containsMatchIn(lower)) add("sata")
        }
        val form = buildSet {
            if (Regex("""\bm\.?2\b|\bm 2\b""").containsMatchIn(lower)) add("m2")
            if (Regex("""(?<![\d.])2\.5\s?(?:"|”|in\b|inch\b|-inch\b)?(?=\W|$)""").containsMatchIn(lower) && !Regex("""\b2\.5\s?(?:gbps|gb/s|ghz|g\b)""").containsMatchIn(lower)) add("2.5")
            if (externalRx.containsMatchIn(t)) add("external")
        }
        val gens = buildSet { genRx.forEach { rx -> rx.findAll(t).forEach { add(it.groupValues[1].toInt()) } } }
        return Specs(caps, iface, form, gens)
    }

    /** Words in a *search* that ask for an internal drive: then external / portable ones are not what was wanted. */
    private fun wantsInternal(q: String) = internalWords.containsMatchIn(q)

    /**
     * Why [title] is the wrong kind of product for [query] (null = no conflict). Only attributes that BOTH the search and the title state
     * can conflict, so a title that says nothing is never rejected here.
     */
    fun conflict(query: String, title: String): String? {
        val q = of(query)
        if (q.isEmpty && !wantsInternal(query)) return null
        val t = of(title)
        // capacity: the searched size must be one of the sizes the title offers
        if (q.capacityGb.isNotEmpty() && t.capacityGb.isNotEmpty() && q.capacityGb.intersect(t.capacityGb).isEmpty())
            return "capacity ${fmtGb(t.capacityGb.min())} is not ${fmtGb(q.capacityGb.min())}"
        // interface: NVMe vs SATA
        if ("nvme" in q.iface && "sata" !in q.iface && "nvme" !in t.iface && "sata" in t.iface) return "SATA drive, not NVMe"
        if ("sata" in q.iface && "nvme" !in q.iface && "sata" !in t.iface && "nvme" in t.iface) return "NVMe drive, not SATA"
        // form factor: M.2 / 2.5"
        val qWantsM2 = "m2" in q.form || "nvme" in q.iface
        if (qWantsM2 && "2.5" !in q.form && "2.5" in t.form && "m2" !in t.form && "nvme" !in t.iface) return "2.5-inch drive, not M.2"
        if ("2.5" in q.form && "m2" !in q.form && "m2" in t.form && "2.5" !in t.form) return "M.2 drive, not 2.5-inch"
        // internal vs external
        if ("external" !in q.form && wantsInternal(query) && "external" in t.form && "m2" !in t.form) return "external drive, not internal"
        if ("external" in q.form && "external" !in t.form && ("m2" in t.form || "internal" in title.lowercase())) return "internal drive, not external"
        // PCIe generation
        if (q.gen.isNotEmpty() && t.gen.isNotEmpty() && q.gen.intersect(t.gen).isEmpty()) return "PCIe Gen${t.gen.min()}, not Gen${q.gen.min()}"
        return null
    }

    private fun fmtGb(gb: Int) = if (gb >= 1000 && gb % 1000 == 0) "${gb / 1000}TB" else "${gb}GB"

    /**
     * Two titles that describe different *classes* of the same kind of product (an NVMe vs a SATA drive, Gen3 vs Gen5, internal vs
     * external). Their prices are not comparable, so they are not each other's peers.
     */
    fun differentClass(a: String, b: String): Boolean {
        val x = of(a); val y = of(b)
        if (x.isEmpty || y.isEmpty) return false
        if (x.iface.isNotEmpty() && y.iface.isNotEmpty() && x.iface.intersect(y.iface).isEmpty()) return true
        if (x.gen.isNotEmpty() && y.gen.isNotEmpty() && x.gen.intersect(y.gen).isEmpty()) return true
        if (("external" in x.form) != ("external" in y.form)) return true
        return false
    }
}
