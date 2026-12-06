package com.dealhunter.app.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import com.dealhunter.app.data.CustomSiteEntity
import com.dealhunter.app.net.Http
import com.dealhunter.app.net.RawListing
import com.dealhunter.app.net.Cooldown
import kotlinx.coroutines.launch

/** Turns a pasted results-page URL into a template by swapping the word the user searched for with {query}. */
/** Adds a missing scheme and upgrades http to https (Android blocks plain-text traffic). */
fun normalizeUrl(raw: String): String {
    val u = raw.trim()
    return when {
        u.startsWith("http://", true) -> "https://" + u.substring(7)
        u.startsWith("https://", true) -> u
        u.isEmpty() || u.contains("://") || u.startsWith("javascript:", true) -> u
        else -> "https://$u"
    }
}

fun toTemplate(url: String, word: String): String? {
    val u = normalizeUrl(url)
    if (u.contains("{query}")) return u
    val w = word.trim()
    if (w.isEmpty()) return null
    val variants = listOf(w, Uri.encode(w), w.replace(" ", "+"), w.replace(" ", "%20"), w.replace(" ", "-")).distinct()
    for (v in variants) {
        val rx = Regex(Regex.escape(v), RegexOption.IGNORE_CASE)
        // never touch the host part
        val hostEnd = Regex("^https?://[^/]+").find(u)?.range?.last ?: -1
        val path = u.substring(hostEnd + 1)
        if (rx.containsMatchIn(path)) return u.substring(0, hostEnd + 1) + rx.replace(path, "{query}")
    }
    return null
}

private const val S_REVIEW = 4

@Composable
fun SiteWizardScreen(vm: AppViewModel, id: Long, onDone: () -> Unit) {
    val sites by vm.sites.collectAsState()
    val existing = remember(sites, id) { sites.firstOrNull { it.id == id } }
    val isNew = id == -1L
    val scope = rememberCoroutineScope()

    var step by rememberSaveable { mutableIntStateOf(0) }
    var loaded by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var pasted by rememberSaveable { mutableStateOf("") }
    var word by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf("AUTO") }
    var useBrowser by rememberSaveable { mutableStateOf(false) }
    var item by rememberSaveable { mutableStateOf("") }
    var title by rememberSaveable { mutableStateOf("") }
    var price by rememberSaveable { mutableStateOf("") }
    var link by rememberSaveable { mutableStateOf("") }
    var testWord by rememberSaveable { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<RawListing>?>(null) }
    var testErr by remember { mutableStateOf<String?>(null) }
    var enabled by rememberSaveable { mutableStateOf(true) }

    LaunchedEffect(existing, isNew) {
        if (!loaded && (isNew || existing != null)) {
            existing?.let {
                name = it.name; pasted = it.searchUrl; mode = it.mode; useBrowser = it.useBrowser
                item = it.itemSelector; title = it.titleSelector; price = it.priceSelector; link = it.linkSelector; enabled = it.enabled
                step = S_REVIEW
            }
            loaded = true
        }
    }

    val template = remember(pasted, word) { toTemplate(pasted, word) }
    val urlOk = template != null && template.startsWith("http") && template.contains("{query}")
    fun build() = CustomSiteEntity(
        id = if (isNew) 0 else id, name = name.trim(), searchUrl = template ?: pasted.trim(), mode = mode,
        itemSelector = item.trim(), titleSelector = title.trim(), priceSelector = price.trim(), linkSelector = link.trim(),
        enabled = enabled, useBrowser = useBrowser,
    )
    fun runTest() {
        testing = true; results = null; testErr = null
        scope.launch {
            val (r, e) = vm.testSite(build(), testWord.ifBlank { "test" })
            results = r; testErr = e; testing = false
        }
    }

    val canNext = when (step) { 0 -> name.isNotBlank(); 1 -> urlOk; 2 -> mode != "SELECTORS" || (item.isNotBlank() && price.isNotBlank()); else -> true }

    WizardScaffold(
        title = if (isNew) "Add a store" else "Edit store", step = step, steps = 5,
        onClose = onDone, onBack = { if (step > 0) step-- else onDone() },
        onNext = { if (step == S_REVIEW) { vm.saveSite(build()); onDone() } else step++ },
        nextLabel = if (step == S_REVIEW) "Save store" else "Next", nextEnabled = canNext,
        extraAction = if (!isNew && step != S_REVIEW) ({ TextButton(onClick = { step = S_REVIEW }) { Text("Review") } }) else null,
    ) {
        when (step) {
            0 -> {
                StepHeading("Add any online store", "Price Ping can watch stores that aren't built in, as long as they have a search page on their website.")
                OutlinedTextField(name, { name = it }, label = { Text("Store name") }, placeholder = { Text("e.g. Micro Center") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Explain("This is just a label so you can recognise the store in your alerts and deal list.")
            }
            1 -> {
                StepHeading("Show me its search page", "Price Ping needs to know what the store's search results address looks like. It takes 20 seconds:")
                Explain("1. Open the store's website in your browser.\n2. Search for any simple word (for example: laptop).\n3. Copy the address from the browser's address bar and paste it below.")
                OutlinedTextField(pasted, { pasted = it }, label = { Text("Search results address") }, placeholder = { Text("https://www.store.com/search?q=laptop") }, modifier = Modifier.fillMaxWidth())
                if (!pasted.contains("{query}")) OutlinedTextField(word, { word = it }, label = { Text("The word you searched for") }, placeholder = { Text("laptop") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                when {
                    pasted.isBlank() -> {}
                    urlOk -> Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                        Column(Modifier.padding(14.dp)) {
                            Text("Got it. Price Ping will use:", style = MaterialTheme.typography.labelMedium)
                            Text(template!!, style = MaterialTheme.typography.bodyMedium)
                            Text("{query} is where each product name will be filled in.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    word.isNotBlank() -> Text("I couldn't find \"$word\" in that address. Check the spelling, or that you pasted the results page.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
            2 -> {
                StepHeading("How should I read the prices?", "Pages are built differently. Start with automatic - you can change this after testing.")
                ChoiceCard(mode == "AUTO", "Automatic (recommended)", "Finds products using the information most stores already publish for search engines. Works on a lot of sites.") { mode = "AUTO" }
                ChoiceCard(mode == "SELECTORS", "Advanced: point at the page elements", "For tech-savvy users. You describe where the product, name and price are on the page (CSS selectors).") { mode = "SELECTORS" }
                if (mode == "SELECTORS") {
                    OutlinedTextField(item, { item = it }, label = { Text("Each product box") }, placeholder = { Text(".product-card") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(title, { title = it }, label = { Text("Product name (inside the box)") }, placeholder = { Text(".title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(price, { price = it }, label = { Text("Price (inside the box)") }, placeholder = { Text(".price") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(link, { link = it }, label = { Text("Link (optional)") }, placeholder = { Text("a.product-link") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Explain("Selectors use the same names a web developer sees by inspecting the page. \"Each product box\" is the repeating block for one product; the other fields are looked up inside it.")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Page needs a browser engine", style = MaterialTheme.typography.bodyLarge)
                        Text("Turn on if the store builds its results with JavaScript and the test finds nothing. Slower and uses more battery.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(useBrowser, { useBrowser = it })
                }
            }
            3 -> {
                StepHeading("Let's test it", "Search for something the store sells and check the results look right.")
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(testWord, { testWord = it }, label = { Text("Test search") }, placeholder = { Text("laptop") }, singleLine = true, modifier = Modifier.weight(1f))
                    FilledTonalButton(enabled = !testing && urlOk, onClick = { runTest() }) { Text(if (testing) "..." else "Test") }
                }
                if (testing) LinearProgressIndicator(Modifier.fillMaxWidth())
                results?.let { r ->
                    if (r.isNotEmpty()) {
                        Text("Found ${r.size} products. Do these look right?", style = MaterialTheme.typography.titleSmall)
                        r.take(5).forEach { Text("${it.title.take(70)} - ${money(it.price)}", style = MaterialTheme.typography.bodyMedium) }
                    } else if (testErr == null) {
                        Explain("Nothing found. Try: turning on \"Page needs a browser engine\" below, or going back and using advanced element selectors.")
                        if (!useBrowser) OutlinedButton(onClick = { useBrowser = true; runTest() }) { Text("Retry with browser engine") }
                    }
                }
                testErr?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                Explain("You can skip this and save anyway, but testing now avoids silent alerts later.")
            }
            else -> {
                StepHeading(if (isNew) "All set" else "Review", "Save the store, then pick it when creating alerts (or leave alerts on \"all stores\").")
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        SummaryRow("Name", name) { step = 0 }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SummaryRow("Search address", template ?: pasted) { step = 1 }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SummaryRow("Reading method", (if (mode == "AUTO") "Automatic" else "Advanced selectors") + if (useBrowser) " + browser engine" else "") { step = 2 }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Store is on", Modifier.weight(1f)); Switch(enabled, { enabled = it })
                }
            }
        }
    }
}

/** In-app browser so the user can complete a store's "are you human" check themselves; the session is then reused. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun VerifyScreen(
    url: String, onDone: () -> Unit, vm: AppViewModel? = null, sourceId: String? = null,
    title: String = "Verify in browser",
    body: String = "Complete the \"are you human\" check yourself, then press Done. Price Ping re-checks your alerts using this session.",
    onFinish: (() -> Unit)? = null,
) {
    BackHandler { onDone() }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(onClick = {
                CookieManager.getInstance().flush()
                com.dealhunter.app.net.LiveProduct.allow(url)
                if (onFinish != null) onFinish() else if (vm != null) vm.afterVerify(sourceId) else sourceId?.let { Cooldown.clear(it) }
                onDone()
            }) { Text("Done") }
        }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.userAgentString = Http.UA
                    CookieManager.getInstance().setAcceptCookie(true)
                    webViewClient = WebViewClient()
                    loadUrl(url)
                }
            },
            onRelease = { it.destroy() },
        )
    }
}
