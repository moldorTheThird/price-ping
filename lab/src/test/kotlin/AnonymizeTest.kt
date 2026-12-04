import com.dealhunter.app.engine.Anonymize
import com.dealhunter.app.engine.Review
import com.dealhunter.app.engine.ReviewAnalysis
import com.dealhunter.app.engine.ReviewData
import com.dealhunter.app.engine.ReviewReport
import com.dealhunter.app.engine.Signal
import org.junit.Assert.*
import org.junit.Test

/** 2.6.1: reviews are kept, the people who wrote them (or are named in them) are not. Every name here is made up. */
class AnonymizeTest {
    private fun clean(s: String, vararg authors: String) = Anonymize.scrub(s, authors.toList())

    @Test fun reviewerNamesTheStoreShowedAreRemovedWherever() {
        assertEquals("[name] here again, love it", clean("Zelda here again, love it", "Zelda"))
        assertEquals("As [name] said, [name] was right", clean("As Zelda Quimby said, Quimby was right", "Zelda Quimby"))
        assertEquals("bought on [name]'s advice", clean("bought on gadgetfan_77's advice", "gadgetfan_77"))
        assertEquals("[name] agrees", clean("TECHWIZ99 agrees", "techwiz99"))
    }

    @Test fun ordinaryWordsAndProductNamesSurvive() {
        assertEquals("It will work and the rose gold finish is nice", clean("It will work and the rose gold finish is nice", "Will", "Rose"))
        for (s in listOf("The RTX4090 runs at 2.5GHz over USB 3.2 Gen2", "Model WH-1000XM5, $149.99, 4.5 out of 5", "Works with Windows 11. Great value!",
            "The seller sent it fast - Highly recommended", "I ordered 2 on 11/27/2026, arrived in 3-4 days", "Item 227363796767 was as described", "the M.2 slot fits"))
            assertEquals(s, clean(s))
        assertEquals("a customer's view", clean("a customer's view", "A Customer", "Walmart Customer"))
    }

    @Test fun thingsThatPointAtAPersonAreRemoved() {
        assertEquals("write me at [email] today", clean("write me at pat.doe+x@example.com today"))
        assertEquals("see [link] for photos", clean("see https://www.example.com/usr/someone?x=1 for photos"))
        assertEquals("call [number] now", clean("call (555) 201-4477 now"))
        assertEquals("ask [name] about it", clean("ask @dealguy about it"))
        assertEquals("from seller [name] last week", clean("from seller bargainbin22 last week"))
        assertEquals("thanks cheap_parts_depot", "thanks [name]", clean("thanks cheap_parts_depot"))
        assertEquals("A rep named [name] helped", clean("A rep named Dana Smith helped"))
        assertEquals("My name is [name] and I tested it", clean("My name is Terrence and I tested it"))
        assertEquals("[name] at the shop was kind", clean("Mrs. Gable at the shop was kind"))
        assertEquals("Solid drive. - [name]", clean("Solid drive. - Marisol"))
        assertEquals("Solid drive. Thanks, [name]", clean("Solid drive. Thanks, Marisol K."))
    }

    private fun data(vararg r: Review) = ReviewData("https://shop.example/p/1", "Shop", "Acme Insulated Travel Mug", 4.6, 40, null, r.toList(), "the reviews on the page")

    @Test fun noReportEverCarriesAReviewersName() {
        val authors = listOf("mugmaster_9", "Zelda Quimby", "Orville")
        val reviews = (0 until 14).map { i ->
            val who = authors[i % authors.size]
            Review("$who says: amazing mug amazing quality best purchase ever, received a free product for my honest review, Zelda told me so number $i", 5, "Great", who, 1_790_000_000_000L + i * 3_600_000L)
        }
        val report = ReviewAnalysis.analyze(data(*reviews.toTypedArray()), 1_795_000_000_000L)
        val saved = report.encode()
        assertTrue("something should have been flagged", report.flagged.isNotEmpty())
        assertTrue(report.signals.any { it.id == "same-author" })
        for (n in listOf("mugmaster", "Zelda", "Quimby", "Orville")) assertFalse("$n is in the saved report: $saved", saved.contains(n, ignoreCase = true))
        assertTrue("the review itself is kept", report.flagged.any { it.excerpt.contains("amazing mug") })
    }

    @Test fun reportsSavedBeforeAreCleaned() {
        val base = ReviewAnalysis.analyze(data(Review("Fine mug, keeps coffee warm for hours on end", 4)), 1_795_000_000_000L)
        val old = base.copy(
            signals = listOf(Signal("same-author", "Same reviewer, several reviews", "The name \"zelda q\" appears on more than one review of this one product.", -6, "a reviewer name repeats"),
                Signal("openers", "Reviews start the same way", "5 of 14 reviews open with \"hi zelda q here...\". Different people rarely do.", -8),
                Signal("template", "Scripted wording", "The same phrase \"zelda q told me to buy this\" appears in 3 different reviews.", -6),
                Signal("shared", "Shared wording", "x", -4, "", listOf("\"zelda q told me, write to me at z@example.com\""))),
        )
        val now = ReviewAnalysis.anonymized(ReviewReport.decode(old.encode())!!)
        val saved = now.encode()
        assertFalse(saved, saved.contains("zelda", ignoreCase = true))
        assertFalse(saved, saved.contains("z@example.com"))
        assertEquals(old.trust, now.trust)
        assertEquals("cleaning twice changes nothing", now, ReviewAnalysis.anonymized(now))
    }
}
