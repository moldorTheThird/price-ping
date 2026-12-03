package com.dealhunter.app.engine

/**
 * Guesses what kind of product a search is about so specialist stores (Home Depot for a drill, Micro Center for an SSD)
 * are only asked when relevant. Fewer stores per check = fewer page loads = less battery and data.
 * An unknown query is never filtered: every store is asked.
 */
object QueryCategory {
    private val words = mapOf(
        "computers" to "ssd nvme hdd ram ddr4 ddr5 gpu rtx gtx radeon geforce cpu ryzen intel core processor motherboard laptop notebook desktop monitor keyboard mouse router nas usb sata pcie m.2 chromebook macbook thinkpad webcam",
        "gaming" to "playstation ps5 ps4 xbox nintendo controller console gaming steam deck game headset",
        "audio" to "headphones earbuds airpods speaker soundbar bose wh-1000xm5 xm4 xm5 dac amplifier turntable microphone",
        "camera" to "camera lens gopro dslr mirrorless tripod drone dji canon nikon fujifilm",
        "electronics" to "tv oled qled ipad tablet iphone galaxy pixel phone smartwatch watch kindle echo alexa ring roku projector charger battery",
        "home" to "vacuum dyson roomba mop fan heater thermostat faucet lighting paint ladder grill mower patio furniture mattress blender airfryer instant pot kitchen cookware",
        "tools" to "drill driver saw sander wrench dewalt milwaukee makita ryobi toolbox impact grinder router bit compressor generator",
        "appliances" to "refrigerator fridge washer dryer dishwasher microwave oven range freezer dehumidifier air conditioner",
        "office" to "printer toner ink paper shredder desk chair monitor stand labeler stapler",
    ).mapValues { (_, v) -> v.split(' ').toSet() }

    fun classify(query: String): Set<String> {
        val toks = Relevance.fold(query).split(Regex("[^a-z0-9.]+")).filter { it.isNotEmpty() }.toSet()
        val joined = Relevance.fold(query)
        return words.filter { (_, ws) -> ws.any { it in toks || (' ' in it && it in joined) } }.keys
    }

    /** Is a store worth asking about this query? General stores (no categories) always; unknown queries ask everyone. */
    fun worthAsking(storeCats: Set<String>, query: String): Boolean {
        if (storeCats.isEmpty()) return true
        val q = classify(query)
        if (q.isEmpty()) return true
        // overlapping specialities: a drill is "tools"; an SSD is "computers" and also fine at an electronics store
        // "electronics" is the umbrella for the consumer-tech specialities; tools and appliances are "home" neighbours.
        val tech = setOf("computers", "gaming", "audio", "camera", "office")
        val related = q + (if (q.any { it in tech }) setOf("electronics") else emptySet()) + (if ("appliances" in q || "tools" in q) setOf("home") else emptySet())
        return storeCats.any { it in related }
    }
}
