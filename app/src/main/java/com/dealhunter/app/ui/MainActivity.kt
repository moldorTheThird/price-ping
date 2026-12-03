package com.dealhunter.app.ui

import android.graphics.Color as AColor
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.navigation.NavType
import androidx.navigation.NavBackStackEntry
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDealIntent(intent)
    }

    private fun handleDealIntent(i: Intent?) {
        i?.getStringExtra("lab")?.let { q -> if (com.dealhunter.app.net.Dev.enabled) vm.runLab(q.replace("_", " ")); i.removeExtra("lab") }
        val id = i?.getLongExtra("dealId", -1L) ?: -1L
        if (id > 0) { vm.showDeal(id); i?.removeExtra("dealId") }
        val pid = i?.getLongExtra("purchaseId", -1L) ?: -1L
        if (pid > 0) { vm.showPurchase(pid); i?.removeExtra("purchaseId") }
        val did = i?.getLongExtra("discoverId", -1L) ?: -1L
        if (did > 0) { vm.showDiscover(did); i?.removeExtra("discoverId") }
        // Share -> Price Ping from a store app or browser: check that product's reviews
        if (i?.action == Intent.ACTION_SEND) {
            val t = i.getStringExtra(Intent.EXTRA_TEXT)
            if (!t.isNullOrBlank()) vm.incomingShare(t)
            i.action = null
        }
    }

    /** Leaving the app: trim the web cache that deal pages and review checks filled while browsing (checks trim it too). */
    override fun onStop() {
        super.onStop()
        val app = application as com.dealhunter.app.DealHunterApp
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { runCatching { com.dealhunter.app.engine.DataManager.trimCache(app) } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleDealIntent(intent)
        setContent {
            val s by vm.settings.collectAsState()
            val settings = s
            if (settings == null) {
                Surface(Modifier.fillMaxSize()) {}
                return@setContent
            }
            // motion and touch feedback follow Settings > Interface (and Android's "remove animations")
            val sysAnim = remember { android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f }
            Motion.on = settings.animations && sysAnim
            Haptics.on = settings.haptics
            val dark = isDark(settings)
            DisposableEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(AColor.TRANSPARENT, AColor.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(AColor.TRANSPARENT, AColor.TRANSPARENT) { dark },
                )
                onDispose {}
            }
            DealTheme(settings) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    if (!settings.onboarded) OnboardingScreen(vm, settings) else AppRoot(vm, settings)
                }
            }
        }
    }
}

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab("discover", "Discover", Icons.Rounded.AutoAwesome),
    Tab("alerts", "Alerts", Icons.Rounded.NotificationsActive),
    Tab("deals", "Deals", Icons.Rounded.Sell),
    Tab("reviews", "Reviews", Icons.Rounded.RateReview),
)

private val tabRoutes = tabs.map { it.route }.toSet()
private fun isTab(e: NavBackStackEntry) = e.destination.route in tabRoutes

@Composable
fun AppRoot(vm: AppViewModel, s: com.dealhunter.app.data.AppSettings) {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val dest = backStack?.destination
    val showBar = tabs.any { t -> dest?.hierarchy?.any { it.route == t.route } == true }
    val snack = remember { SnackbarHostState() }
    val h = rememberHaptics()
    LaunchedEffect(Unit) { vm.message.collect { snack.showSnackbar(it) } }
    LaunchedEffect(Unit) {
        vm.undoable.collect { (msg, undo) ->
            if (snack.showSnackbar(msg, actionLabel = "Undo", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) { h.tap(); undo() }
        }
    }
    val detail by vm.detail.collectAsState()
    val pick by vm.discoverDetail.collectAsState()
    val report by vm.reviewOpen.collectAsState()
    val alertsNow by vm.alerts.collectAsState()
    fun go(route: String) = nav.navigate(route) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true; restoreState = true
    }
    // a deal opened from a notification: show the Deals tab under it (Discover keeps its own place)
    LaunchedEffect(detail?.id) { if (detail != null && dest?.route != "deals" && dest?.route != "discover") go("deals") }
    // overlays and shared links ask for a tab
    LaunchedEffect(Unit) {
        // a link shared while the app was closed arrives before this screen exists: pick it up now
        if (vm.reviewIncoming.value != null) go("reviews")
        // "amazon/signin" is a page on top of the current tab, not a tab
        vm.goTab.collect { if (it == "amazon/signin") nav.navigate(it) else go(it) }
    }

    val blockedStores by vm.blocked.collectAsState()
    val shell = Shell(openSettings = { nav.navigate("settings") { launchSingleTop = true } }, openStores = { nav.navigate("stores") { launchSingleTop = true } },
        storesNeedingCheck = blockedStores.count { it !in s.disabledRetailers })
    LaunchedEffect(dest?.route) { vm.refreshBlocked() }

    CompositionLocalProvider(LocalShell provides shell) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            AnimatedVisibility(
                showBar,
                enter = slideInVertically(tween(Motion.ms(250))) { it } + fadeIn(tween(Motion.ms(250))),
                exit = slideOutVertically(tween(Motion.ms(200))) { it } + fadeOut(tween(Motion.ms(200))),
            ) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                    tabs.forEach { t ->
                        val selected = dest?.hierarchy?.any { it.route == t.route } == true
                        NavigationBarItem(
                            selected = selected,
                            onClick = { h.tick(); if (!selected) go(t.route) else vm.tabReselect.tryEmit(t.route) },
                            icon = { Icon(t.icon, t.label) }, label = { Text(t.label, maxLines = 1) },
                        )
                    }
                }
            }
        },
    ) { pad ->
        NavHost(
            nav, startDestination = "discover", modifier = Modifier.padding(bottom = pad.calculateBottomPadding()),
            // tabs cross-fade with a slight zoom (Material "fade through"); pushed screens slide in from the side
            enterTransition = {
                when {
                    !Motion.on -> EnterTransition.None
                    isTab(initialState) && isTab(targetState) -> fadeIn(tween(220, delayMillis = 70)) + scaleIn(tween(300, delayMillis = 70), initialScale = 0.96f)
                    else -> slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Start, tween(320)) + fadeIn(tween(240))
                }
            },
            exitTransition = {
                when {
                    !Motion.on -> ExitTransition.None
                    isTab(initialState) && isTab(targetState) -> fadeOut(tween(90))
                    else -> slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Start, tween(320)) { it / 4 } + fadeOut(tween(240))
                }
            },
            popEnterTransition = {
                if (!Motion.on) EnterTransition.None
                else slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.End, tween(320)) { it / 4 } + fadeIn(tween(240))
            },
            popExitTransition = {
                if (!Motion.on) ExitTransition.None
                else slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.End, tween(320)) + fadeOut(tween(240))
            },
        ) {
            composable("discover") { DiscoverScreen(vm, s, onSetup = { nav.navigate("discover/setup") }, onOpenDeal = { vm.openDetail(it) }) }
            composable("alerts") { AlertsScreen(vm, s, onEdit = { nav.navigate("alert/$it") }) }
            composable("deals") { DealsScreen(vm) }
            composable("reviews") { ReviewsScreen(vm, s) }
            composable("stores") { StoresScreen(vm, s, onBack = { nav.popBackStack() }, onSite = { nav.navigate("site/$it") }, onVerify = { u, id -> nav.navigate("verify/${android.net.Uri.encode(u)}/${android.net.Uri.encode(id)}") }) }
            composable("settings") { SettingsScreen(vm, s, onBack = { nav.popBackStack() }, onPage = { nav.navigate("settings/${it.id}") }, onStores = { nav.navigate("stores") }) }
            SettingsPage.entries.forEach { p ->
                composable("settings/${p.id}") {
                    SettingsSubScreen(vm, s, p, onBack = { nav.popBackStack() }, onPage = { nav.navigate("settings/${it.id}") },
                        onDiscoverSetup = { nav.navigate("discover/setup") }, onStorage = { nav.navigate("storage") }, onAmazonSignIn = { nav.navigate("amazon/signin") })
                }
            }
            composable("amazon/signin") {
                VerifyScreen(com.dealhunter.app.net.AmazonAccount.SIGN_IN_URL, onDone = { nav.popBackStack() }, vm = vm,
                    title = "Sign in to Amazon",
                    body = "Sign in on Amazon's own page, then press Done. Your password goes only to Amazon. Price Ping uses the session only to read review pages when you check an Amazon product.",
                    onFinish = { vm.amazonSignedIn() })
            }
            composable("discover/setup") { DiscoverSetupScreen(vm, s, onDone = { nav.popBackStack() }) }
            composable("storage") { StorageScreen(vm, s, onBack = { nav.popBackStack() }) }
            composable("alert/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) {
                AlertWizardScreen(vm, s, it.arguments?.getLong("id") ?: -1L, onDone = { nav.popBackStack() })
            }
            composable("site/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) {
                SiteWizardScreen(vm, it.arguments?.getLong("id") ?: -1L, onDone = { nav.popBackStack() })
            }
            composable("verify/{url}/{sid}") {
                VerifyScreen(it.arguments?.getString("url").orEmpty(), onDone = { nav.popBackStack() }, vm = vm, sourceId = it.arguments?.getString("sid"))
            }
        }
    }
    // lists scroll under the status bar: a near-solid strip keeps them from running into the clock
    // (the wrapper matters: the surface behind hands its own minimum size to direct children, which would stretch the strip)
    Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.TopCenter) {
        Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).background(MaterialTheme.colorScheme.background.copy(alpha = 0.94f)))
    }
    // A tapped deal or Discover pick opens full-screen on top of everything (Back closes it); it rises in and sinks away.
    Overlay(pick, key = { it.id }) { d -> DiscoverDetail(vm, d, onClose = { vm.closeDiscover() }) }
    Overlay(detail, key = { it.id }) { d -> DealDetail(vm, d, alertsNow.takeIf { it.size > 1 }?.firstOrNull { it.id == d.alertId }?.name, onClose = { vm.closeDetail() }) }
    Overlay(report, key = { it.id.toString() + it.checkedAt }) { r -> ReviewReportView(vm, r, onClose = { vm.closeReview() }) }
    val bought by vm.purchaseOpen.collectAsState()
    bought?.let { p -> PurchaseSheet(vm, p, onClose = { vm.purchaseOpen.value = null }) }
    // messages sit on top of everything, so "Watching...", "Dismissed - Undo" etc. are seen on the full-screen pages too
    Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.BottomCenter) {
        SnackbarHost(snack, Modifier.navigationBarsPadding().padding(bottom = 88.dp))
    }
    }
}

@Composable
private fun <T : Any> Overlay(item: T?, key: (T) -> Any, content: @Composable (T) -> Unit) {
    AnimatedContent(
        item, contentKey = { it?.let(key) }, label = "overlay",
        transitionSpec = {
            val enter = slideInVertically(tween(Motion.ms(300), easing = FastOutSlowInEasing)) { it / 8 } + fadeIn(tween(Motion.ms(220)))
            val exit = slideOutVertically(tween(Motion.ms(240), easing = FastOutSlowInEasing)) { it / 8 } + fadeOut(tween(Motion.ms(200)))
            (if (targetState != null) enter else EnterTransition.None) togetherWith (if (initialState != null) exit else ExitTransition.None)
        },
    ) { t -> if (t != null) content(t) }
}
