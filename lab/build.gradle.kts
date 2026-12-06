plugins {
    kotlin("jvm")
    application
}

// A plain-JVM module that compiles the app's *pure* engine files (no Android classes) so the extraction and scoring
// logic can be run and tested on a PC in seconds against saved store pages. It uses the exact production source files.
val engineFiles = listOf(
    "net/Model.kt", "net/PriceText.kt", "net/ItemKey.kt", "net/StoreParsers.kt", "net/Extract.kt",
    "engine/DealScorer.kt", "engine/Credibility.kt", "engine/Comparables.kt", "engine/Pipeline.kt", "engine/QueryCategory.kt", "net/DealFeeds.kt", "engine/SaleCalendar.kt",
    "net/ProductPage.kt", "engine/PriceInsight.kt", "engine/Discover.kt", "engine/StoragePolicy.kt",
    "engine/ReviewAnalysis.kt", "engine/TextCues.kt", "engine/TextModel.kt", "net/ReviewPages.kt", "engine/DealSearch.kt",
    "engine/AlertDedupe.kt", "engine/PriceProtection.kt", "engine/BuyAdvice.kt", "engine/OtherStores.kt",
    "engine/SpecMatch.kt", "engine/EbayRecall.kt", "engine/PriceVerify.kt", "engine/AlertGate.kt", "engine/ChartDots.kt", "engine/Taste.kt", "engine/StoreHealth.kt", "engine/Pacing.kt", "engine/DealMatch.kt", "engine/Anonymize.kt", "engine/DiscoverFresh.kt", "engine/DealValue.kt", "engine/Stock.kt", "net/ImageUrls.kt", "engine/Announced.kt", "engine/Politeness.kt", "engine/TargetPrice.kt", "engine/Backup.kt",
)

sourceSets {
    main {
        kotlin {
            srcDir("src/main/kotlin")
            srcDir("../app/src/main/java")
            include("*.kt")
            engineFiles.forEach { include("com/dealhunter/app/$it") }
        }
    }
}

dependencies {
    implementation("org.jsoup:jsoup:1.17.2")
    implementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
}

application { mainClass.set("MainKt") }
tasks.test { useJUnit(); maxHeapSize = "1g"; inputs.property("ppSnapshots", System.getenv("PP_SNAPSHOTS") ?: ""); outputs.upToDateWhen { false } }
