package com.dealhunter.app.ui

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import com.dealhunter.app.data.DiscoverEntity
import com.dealhunter.app.data.ListingEntity
import com.dealhunter.app.engine.PriceInsight
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The shared pieces of the screens, drawn on the desktop: what they say, what can be tapped, and how they cope with large text. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text measurement: the layout checks depend on it
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h780dp-xhdpi")
class ScreenTest {
    @get:Rule val ui = createComposeRule()

    private fun show(fontScale: Float = 1f, content: @Composable () -> Unit) {
        Motion.on = false
        ui.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { MaterialTheme { content() } }
        }
    }

    private val pick = DiscoverEntity(id = 1, itemKey = "k", title = "Acme Insulated Travel Mug with Leakproof Lid", price = 51.0, wasPrice = 140.0, store = "Acme",
        url = "https://t.example/1", imageUrl = null, interest = null, score = 76, reasons = "", source = "DealNews", thumbs = null,
        postedAt = 0, firstSeen = 0, lastSeen = 0, flags = "needs-coupon")

    @Test fun aScoreRingIsReadOutInWords() {
        show { ScoreRing(82) }
        ui.onNodeWithContentDescription("Score 82 out of 100").assertExists()
    }

    @Test fun aReviewGradeIsReadOutInWords() {
        show { GradeBadge("B", 76) }
        ui.onNodeWithContentDescription("Review grade B, trust 76 out of 100").assertExists()
    }

    @Test fun savingAndHidingDoNotNeedASwipe() {
        var saved = 0; var hidden = 0
        show { PickCard(pick, onSave = { saved++ }, onHide = { hidden++ }) {} }
        ui.onNodeWithContentDescription("Save or hide this pick").assertHasClickAction().performClick()
        ui.onNodeWithText("Save").performClick()
        ui.onNodeWithContentDescription("Save or hide this pick").performClick()
        ui.onNodeWithText("Not interested").performClick()
        assertEquals(1, saved); assertEquals(1, hidden)
        // and the same two actions are offered to screen readers on the card itself
        val actions = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNodes()
            .flatMap { it.config[SemanticsActions.CustomActions] }.map { it.label }
        assertEquals(listOf("Save", "Not interested"), actions)
    }

    @Test fun anUnnamedCodeIsSaidSo() {
        show { PickCard(pick) {} }
        ui.onNodeWithText("Code needed", useUnmergedTree = true).assertExists()
    }

    @Test fun theDiscountStaysOnOneLineWithVeryLargeText() {
        show(fontScale = 2f) { PickCard(pick, onSave = {}, onHide = {}) {} }
        val box = ui.onNodeWithText("-64%", useUnmergedTree = true).fetchSemanticsNode().size
        assertTrue("squeezed into a column: ${box.width}x${box.height}", box.width > box.height)
    }

    @Test fun aDealWithNoHistoryIsMarked() {
        val breakdown = """{"parts":[],"flags":["i:Short price history (first time seen): the score leans on other listings"]}"""
        val d = ListingEntity(alertId = 1, itemKey = "k", retailerId = "x", retailerName = "Acme", title = "Acme Rocket SSD", price = 50.0, shipping = 0.0,
            listPrice = null, inStock = true, condition = "NEW", url = "https://t.example/1", imageUrl = null, score = 70, breakdown = breakdown, firstSeen = 0, lastSeen = 0)
        show { DealCard(d, alertName = null, highlight = false) {} }
        ui.onNodeWithText("Little price history yet", useUnmergedTree = true).assertExists()
    }

    @Test fun theChartHasAWordedSummary() {
        val s = chartSummary(listOf(PriceInsight.Pt(1, 60.0), PriceInsight.Pt(2, 50.0)), listOf(PriceInsight.Pt(2, 70.0)), 90.0, 2)
        listOf("Now $50.00", "lowest $50.00", "highest $60.00", "Typical market price $70.00", "2 listings").forEach { assertTrue(s, it in s) }
        assertTrue("no readings" in chartSummary(emptyList(), emptyList(), null, 0))
    }

    @Test fun aSubPageHeaderGoesBack() {
        var back = 0
        show { ScreenHeader("Checking & battery", onBack = { back++ }) }
        ui.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, back)
    }
}
