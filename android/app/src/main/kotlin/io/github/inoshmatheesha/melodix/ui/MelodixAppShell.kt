package io.github.inoshmatheesha.melodix.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.inoshmatheesha.melodix.core.data.library.LikedSongs
import io.github.inoshmatheesha.melodix.core.data.sync.CloudSync
import io.github.inoshmatheesha.melodix.core.player.PlayerConnection
import io.github.inoshmatheesha.melodix.core.player.PlayerState
import io.github.inoshmatheesha.melodix.core.ui.component.MiniPlayer
import io.github.inoshmatheesha.melodix.feature.player.NowPlayingLayer
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import io.github.inoshmatheesha.melodix.R
import io.github.inoshmatheesha.melodix.core.ui.component.BottomBarItem
import io.github.inoshmatheesha.melodix.core.ui.component.MelodixBottomBar
import io.github.inoshmatheesha.melodix.core.ui.component.SearchPill
import io.github.inoshmatheesha.melodix.core.ui.component.tabCentreFromEdge
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalBottomChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalHazeState
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalTopChromePadding
import io.github.inoshmatheesha.melodix.core.ui.theme.LocalTopChromeCollapse
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixChrome
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import io.github.inoshmatheesha.melodix.feature.home.navigation.HomeRoute
import io.github.inoshmatheesha.melodix.feature.home.navigation.RadioRoute
import io.github.inoshmatheesha.melodix.feature.home.navigation.homeScreen
import io.github.inoshmatheesha.melodix.feature.home.navigation.radioScreen
import io.github.inoshmatheesha.melodix.feature.library.navigation.LikedRoute
import io.github.inoshmatheesha.melodix.feature.library.navigation.PlaylistRoute
import io.github.inoshmatheesha.melodix.feature.library.navigation.libraryPages
import io.github.inoshmatheesha.melodix.feature.library.TrackMenuSheet
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.ui.component.LocalSongWarmUp
import io.github.inoshmatheesha.melodix.core.ui.component.LocalTrackMenu
import io.github.inoshmatheesha.melodix.core.ui.component.SongWarmUp
import io.github.inoshmatheesha.melodix.core.ui.component.TrackMenuFrom
import io.github.inoshmatheesha.melodix.core.ui.component.TrackMenuOpener
import io.github.inoshmatheesha.melodix.feature.player.navigation.queueScreen
import io.github.inoshmatheesha.melodix.feature.search.navigation.SearchRoute
import io.github.inoshmatheesha.melodix.feature.search.navigation.searchScreen
import io.github.inoshmatheesha.melodix.feature.settings.account.AccountCircle
import io.github.inoshmatheesha.melodix.feature.settings.account.SignInSheet
import io.github.inoshmatheesha.melodix.feature.settings.navigation.AccountRoute
import io.github.inoshmatheesha.melodix.feature.settings.navigation.ImportRoute
import io.github.inoshmatheesha.melodix.feature.settings.navigation.UpdatesRoute
import io.github.inoshmatheesha.melodix.feature.settings.navigation.settingsScreen
import io.github.inoshmatheesha.melodix.feature.wrapped.navigation.wrappedScreen
import io.github.inoshmatheesha.melodix.navigation.MelodixPage
import io.github.inoshmatheesha.melodix.navigation.chosenTabs
import io.github.inoshmatheesha.melodix.navigation.morePages
import io.github.inoshmatheesha.melodix.core.data.update.AppRelease
import io.github.inoshmatheesha.melodix.update.UpdateIsland

/** How far up the mini player must be swiped to open Now Playing. */
private const val SwipeOpenPx = 60f

/** Gap between the status bar and the search pill. */
private val PillTopGap = 8.dp

/** Gap between the status bar and Home's shrunken search island. */
private val IslandTopGap = 4.dp

/**
 * The Melodix frame, laid out like the old app:
 * - a glass search pill fixed at the top,
 * - the pages in between (they scroll under the pill and the bar, which blur them),
 * - the floating glass tab bar at the bottom: Home, your chosen tabs, More.
 * - the mini player, just above the bar, once a song is loaded. Tapping it (or swiping
 *   it up) opens Now Playing, which covers everything.
 * - the update island at the very top, for a few seconds, when a new version is found.
 *
 * @param updateToShow a new version for the update island (null: none).
 * @param onUpdateShown the island has started showing it.
 * @param openUpdates goes up by one each time the Updates page should open (from the notification).
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun MelodixAppShell(
    versionName: String,
    player: PlayerConnection,
    liked: LikedSongs,
    cloud: CloudSync,
    updateToShow: AppRelease? = null,
    onUpdateShown: (AppRelease) -> Unit = {},
    openUpdates: Int = 0,
) {
    val navController = rememberNavController()
    // Tells a tapped tab from Back, for the page transitions.
    val tabSwitches = remember { TabSwitches() }
    DisposableEffect(navController) {
        navController.addOnDestinationChangedListener(tabSwitches)
        onDispose { navController.removeOnDestinationChangedListener(tabSwitches) }
    }
    val choosePage = { route: Any -> tabSwitches.choose { navController.navigateToPage(route) } }
    val playerState by player.state.collectAsStateWithLifecycle()
    val showMiniPlayer = playerState.track != null
    val hazeState = rememberHazeState()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val destination = backStackEntry?.destination

    // The tab choice becomes a setting in M7 (and is imported from the old app).
    val tabs = remember { listOf(MelodixPage.Home) + chosenTabs(null, MelodixPage.pool, MelodixPage.defaultTabs) }
    val inMore = remember(tabs) { morePages(tabs, MelodixPage.pool) }
    val moreIndex = tabs.size

    // A playlist's own page counts as the Playlists page (for the highlighted tab),
    // and the Updates and Import pages count as Settings.
    val currentPage = when {
        destination?.hasRoute(PlaylistRoute::class) == true -> MelodixPage.Playlists
        // Radio opens from Home, so Home stays lit in the tab bar.
        destination?.hasRoute(RadioRoute::class) == true -> MelodixPage.Home
        destination?.hasRoute(UpdatesRoute::class) == true || destination?.hasRoute(ImportRoute::class) == true ||
            destination?.hasRoute(AccountRoute::class) == true -> MelodixPage.Settings
        else -> MelodixPage.entries.firstOrNull { destination?.hasRoute(it.routeClass) == true }
    }
    val onSearch = destination?.hasRoute(SearchRoute::class) == true
    var moreOpen by rememberSaveable { mutableStateOf(false) }
    var nowPlayingOpen by rememberSaveable { mutableStateOf(false) }
    // The song menu (long press or ⋮ on any song): drawn here, over everything.
    var menuRequest by remember { mutableStateOf<Pair<Track, TrackMenuFrom>?>(null) }
    val menuOpener = remember { TrackMenuOpener { track, from -> menuRequest = track to from } }
    // Nothing loaded (any more): nothing to show in Now Playing.
    LaunchedEffect(showMiniPlayer) { if (!showMiniPlayer) nowPlayingOpen = false }

    // Highlighted tab: the page's own tab, or More for pages that live in the sheet.
    // On Search the highlight stays where it was.
    var lastSelected by rememberSaveable { mutableIntStateOf(0) }
    val selected = when {
        moreOpen -> moreIndex
        currentPage != null && currentPage in tabs -> tabs.indexOf(currentPage)
        currentPage != null -> moreIndex
        else -> lastSelected
    }
    SideEffect { if (!moreOpen) lastSelected = selected }

    BackHandler(enabled = moreOpen) { moreOpen = false }

    // The optional account: its page when signed in, otherwise the sheet that offers it.
    val account by cloud.who.collectAsStateWithLifecycle(remember(cloud) { cloud.status.value.who() })
    var signInOpen by rememberSaveable { mutableStateOf(false) }
    val showAccount = {
        if (account.account == null) signInOpen = true else navController.navigate(AccountRoute) { launchSingleTop = true }
    }

    // Settings > Updates, over whatever is open (Back returns to Settings).
    val showUpdates = {
        moreOpen = false
        nowPlayingOpen = false
        choosePage(MelodixPage.Settings.route)
        navController.navigate(UpdatesRoute) { launchSingleTop = true }
    }
    LaunchedEffect(openUpdates) { if (openUpdates > 0) showUpdates() }

    // Scrolling a page down tucks the pill away and shrinks the bar; scrolling up brings them back.
    val density = LocalDensity.current
    val pillTravel = with(density) { (WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + PillTopGap + MelodixChrome.SearchBarHeight).toPx() }
    val barSwitch = with(density) { 24.dp.toPx() }
    val collapse = remember(pillTravel, barSwitch) { ChromeCollapse(pillTravel, barSwitch) }
    collapse.enabled = !onSearch
    // A new page starts with everything shown.
    LaunchedEffect(destination?.id, onSearch) { collapse.reset() }
    // The More sheet sits on the full bar.
    LaunchedEffect(moreOpen) { if (moreOpen) collapse.expandBar() }

    // Held sideways (landscape) the pages stay clear of the camera cutout and a side
    // navigation bar (the same gap on both sides, so everything stays centred), and the
    // tab bar and mini player share one row (see BottomChrome).
    val sidePadding = WindowInsets.displayCutout.union(WindowInsets.navigationBars)
        .only(WindowInsetsSides.Horizontal).asPaddingValues()
    val sideGap = max(sidePadding.calculateLeftPadding(LayoutDirection.Ltr), sidePadding.calculateRightPadding(LayoutDirection.Ltr))
    val window = LocalWindowInfo.current.containerDpSize
    val sideways = window.width > window.height
    val innerWidth = window.width - sideGap * 2
    val sideInset = MelodixChrome.SideInset
    val sideBarWidth = if (sideways) min((innerWidth - sideInset * 2) * 0.52f, MelodixChrome.SideTabBarMaxWidth) else null

    // Room taken by the fixed top pill and the floating bar, for the pages' padding.
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val barBottomGap = max(navBarBottom, 12.dp)
    val topChrome = statusBarTop + PillTopGap + MelodixChrome.SearchBarHeight + MelodixTheme.spacing.s
    val barTop = barBottomGap + MelodixChrome.TabBarHeight + MelodixTheme.spacing.chromeGap
    val bottomChrome = barTop + if (showMiniPlayer && !sideways) MelodixChrome.MiniPlayerHeight + MelodixTheme.spacing.chromeGap else 0.dp
    // The More sheet lines up with the right side of the bar (sideways the bar ends mid-screen).
    val moreEnd = sideGap + when {
        sideBarWidth == null -> sideInset
        showMiniPlayer -> innerWidth - sideInset - sideBarWidth
        else -> (innerWidth - sideBarWidth) / 2
    }

    val barItems = tabs.map {
        BottomBarItem(stringResource(it.label), it.icon, it.selectedIcon, "tab_${it.id}")
    } + BottomBarItem(stringResource(R.string.tab_more), Icons.Rounded.MoreHoriz, Icons.Rounded.MoreHoriz, "tab_more")

    val motion = MelodixTheme.motion
    val scope = rememberCoroutineScope()
    val canGoBack = backStackEntry != null && navController.previousBackStackEntry != null
    // With gesture navigation the left edge is Android's own back gesture: leave it to that.
    val systemOwnsEdge = WindowInsets.systemGestures.getLeft(density, LayoutDirection.Ltr) > 0
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val background = MaterialTheme.colorScheme.background
    // Song rows that stay on screen get their links ready (the player keeps this within limits).
    val songWarmUp = remember(player) { SongWarmUp(player::prefetchSeen) }

    CompositionLocalProvider(
        LocalHazeState provides hazeState,
        LocalTopChromePadding provides topChrome,
        LocalBottomChromePadding provides bottomChrome,
        LocalTopChromeCollapse provides { collapse.fraction },
        LocalTrackMenu provides menuOpener,
        LocalSongWarmUp provides songWarmUp,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(background)
                // Lets UI Automator (Baseline Profile, benchmarks) find nodes by testTag.
                .semantics { testTagsAsResourceId = true },
        ) {
            NavHost(
                navController = navController,
                startDestination = HomeRoute,
                modifier = Modifier
                    .fillMaxSize()
                    // A finger from the left edge drags the page back (see BackSwipe.kt).
                    .edgeSwipeBack(
                        enabled = canGoBack && !systemOwnsEdge && !moreOpen && !nowPlayingOpen && menuRequest == null,
                        dispatcher = backDispatcher,
                    )
                    .padding(horizontal = sideGap)
                    // Everything drawn here is what the glass pill and bar blur. The page
                    // background must be part of it: then the blurred copy is solid and
                    // hides the sharp text under the glass, instead of letting it show through.
                    .hazeSource(hazeState)
                    .background(background)
                    .nestedScroll(collapse.connection),
                // iPhone-like: back slides the page away to the right, following a dragging finger
                // (see PageTransitions.kt).
                enterTransition = { pageEnter(motion, tabSwitches.latest) },
                exitTransition = { pageExit(motion, tabSwitches.latest) },
                popEnterTransition = { pagePopEnter(motion, tabSwitches.latest) },
                popExitTransition = { pagePopExit(motion, tabSwitches.latest) },
                predictivePopEnterTransition = { _ -> pagePredictivePopEnter(motion) },
                predictivePopExitTransition = { _ -> pagePredictivePopExit(motion) },
            ) {
                homeScreen(
                    onOpenLiked = { choosePage(LikedRoute) },
                    onOpenRadio = { navController.navigate(RadioRoute) { launchSingleTop = true } },
                )
                radioScreen(onBack = { navController.popBackStack() })
                searchScreen()
                libraryPages(
                    onOpenPlaylist = { navController.navigate(PlaylistRoute(it)) },
                    onBack = { navController.popBackStack() },
                )
                queueScreen()
                wrappedScreen(onSignIn = showAccount)
                settingsScreen(
                    versionName = versionName,
                    onOpenUpdates = { navController.navigate(UpdatesRoute) },
                    onOpenImport = { navController.navigate(ImportRoute) },
                    onOpenAccount = showAccount,
                    onBack = { navController.popBackStack() },
                )
            }

            // Fade under the status bar and the pill, so scrolled content never fights the clock.
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(topChrome)
                    .background(Brush.verticalGradient(listOf(background.copy(alpha = 0.95f), background.copy(alpha = 0f)))),
            )
            // And a gentle fade at the bottom, behind the floating bar.
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(bottomChrome + 24.dp)
                    .background(Brush.verticalGradient(listOf(background.copy(alpha = 0f), background.copy(alpha = 0.75f)))),
            )

            // The search pill. On Search the page draws its own field in the same place.
            AnimatedVisibility(
                visible = !onSearch,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(horizontal = sideGap),
                enter = fadeIn(motion.effects()),
                exit = fadeOut(motion.effects()),
            ) {
                if (currentPage == MelodixPage.Home) {
                    // On Home it never hides: scrolling down shrinks it into a small glass
                    // island under the status bar, and scrolling up grows it back.
                    SearchIsland(
                        fraction = { collapse.fraction },
                        fullTop = statusBarTop + PillTopGap,
                        islandTop = statusBarTop + IslandTopGap,
                        hint = stringResource(R.string.search_hint),
                        shortHint = stringResource(R.string.search_island_hint),
                        onClick = { choosePage(SearchRoute) },
                        modifier = Modifier.testTag("search_bar"),
                        account = if (account.available) {
                            { AccountCircle(status = account, onClick = showAccount, modifier = Modifier.fillMaxSize()) }
                        } else {
                            null
                        },
                    )
                } else {
                    SearchPill(
                        hint = stringResource(R.string.search_hint),
                        onClick = { choosePage(SearchRoute) },
                        modifier = Modifier
                            .padding(top = statusBarTop + PillTopGap)
                            // Slides up and fades as the page scrolls down (drawing only, no recomposition).
                            .graphicsLayer {
                                val f = collapse.fraction
                                translationY = -pillTravel * f
                                alpha = 1f - f
                            }
                            .testTag("search_bar"),
                    )
                }
            }

            MoreSheet(
                visible = moreOpen,
                pages = inMore,
                currentPage = currentPage,
                bottomOffset = bottomChrome,
                onPick = { page ->
                    // Build the page while the sheet still stands still, then close it: both in
                    // one frame made the closing stutter.
                    choosePage(page.route)
                    scope.launch {
                        repeat(2) { withFrameNanos { } }
                        moreOpen = false
                    }
                },
                onDismiss = { moreOpen = false },
                endOffset = moreEnd,
                anchorEnd = tabCentreFromEdge(sideBarWidth ?: (innerWidth - sideInset * 2), barItems.size),
                anchorBottom = barBottomGap + MelodixChrome.TabBarHeight / 2,
                twoColumns = sideways,
            )

            // The mini player above the tab bar; scrolling down folds them into one slim row.
            BottomChrome(
                collapsed = collapse.barCollapsed && !moreOpen,
                barBottomGap = barBottomGap,
                bar = { compact, pill ->
                    MelodixBottomBar(
                        items = barItems,
                        selectedIndex = selected,
                        onSelect = { index ->
                            if (index == moreIndex) {
                                moreOpen = !moreOpen
                            } else {
                                moreOpen = false
                                val page = tabs[index]
                                if (page != currentPage) choosePage(page.route)
                                // Home tapped in the slim row: open the bar again too.
                                collapse.expandBar()
                            }
                        },
                        compact = compact,
                        pill = pill,
                        width = sideBarWidth,
                    )
                },
                mini = if (showMiniPlayer) {
                    { compact ->
                        ShellMiniPlayer(
                            state = playerState,
                            player = player,
                            liked = liked,
                            compact = compact,
                            onOpen = {
                                moreOpen = false
                                nowPlayingOpen = true
                            },
                        )
                    }
                } else {
                    null
                },
                sideBarWidth = sideBarWidth,
                modifier = Modifier.padding(horizontal = sideGap),
            )

            // Now Playing slides up over everything, the tab bar too.
            NowPlayingLayer(
                open = nowPlayingOpen,
                onClose = { nowPlayingOpen = false },
                // "+" in the queue: close the player and go find songs.
                onAddSongs = {
                    nowPlayingOpen = false
                    choosePage(SearchRoute)
                },
            )

            // The song menu, above Now Playing too.
            TrackMenuSheet(request = menuRequest, onDismiss = { menuRequest = null })

            if (signInOpen) {
                SignInSheet(
                    onDismiss = {
                        signInOpen = false
                        cloud.seen()
                    },
                    onSignedIn = {
                        signInOpen = false
                        navController.navigate(AccountRoute) { launchSingleTop = true }
                    },
                )
            }

            // A new version: the island drops out of the top (where the camera is), above everything.
            UpdateIsland(
                release = updateToShow,
                cameraTop = max(statusBarTop / 2 - 15.dp, 6.dp),
                top = statusBarTop + 6.dp,
                onShown = onUpdateShown,
                onOpen = showUpdates,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }
}

/**
 * The mini player, fed by the playback state. Its progress ring is read while drawing,
 * so the 4-times-a-second ticks only redraw the ring, never recompose anything.
 */
@Composable
private fun ShellMiniPlayer(
    state: PlayerState,
    player: PlayerConnection,
    liked: LikedSongs,
    compact: () -> Float,
    onOpen: () -> Unit,
) {
    val track = state.track ?: return
    val likedIds by liked.ids.collectAsStateWithLifecycle()
    var progress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(state.isPlaying, track.id) {
        progress = player.progress()
        while (state.isPlaying) {
            delay(250)
            progress = player.progress()
        }
    }
    MiniPlayer(
        title = track.title,
        subtitle = track.artistLine,
        artwork = track.artworkUrl,
        // While the song loads, show the pause button: pressing it cancels the start.
        isPlaying = state.isPlaying || state.isLoading,
        isLiked = track.id in likedIds,
        progress = { progress },
        onLike = { liked.toggle(track) },
        onPrevious = player::previous,
        onPlayPause = player::togglePlay,
        onNext = player::next,
        onOpen = onOpen,
        compact = compact,
        modifier = Modifier
            .fillMaxSize()
            .testTag("mini_player")
            // Swipe up opens Now Playing, like the old app.
            .pointerInput(Unit) {
                var pulled = 0f
                detectVerticalDragGestures(
                    onDragStart = { pulled = 0f },
                    onVerticalDrag = { change, amount ->
                        pulled += amount
                        if (pulled < -SwipeOpenPx) {
                            change.consume()
                            pulled = 0f
                            onOpen()
                        }
                    },
                )
            },
    )
}

/**
 * Opens a page the usual way for top-level pages: Home stays at the bottom of the
 * back stack (so Back returns there), and each page keeps its scroll position.
 */
private fun NavController.navigateToPage(route: Any) {
    // The account can be opened from Home. It is not kept there, or the Home tab would lead back to it.
    if (currentDestination?.hasRoute(AccountRoute::class) == true) popBackStack()
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
