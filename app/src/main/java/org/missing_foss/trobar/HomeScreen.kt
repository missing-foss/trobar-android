// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.items as gridItems
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ShoppingBasket
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel

/** The Home tab: the account's widgets in its order, hidden ones skipped,
 * each fetched only while visible; pull down to refetch what is shown.
 * An id the account ordered but this build cannot render is a small
 * card saying so, kept in its place. All widgets off is a message and a
 * way to the preferences, as in the browser. */
private fun widgetLinks(nav: HomeNavigation, shared: AppState, stagePlaylist: (Long, Rect) -> Unit) = WidgetLinks(
    onOpenDevice = nav.onOpenDevice,
    onOpenPlaylists = nav.onOpenPlaylists,
    onOpenPlaylist = { id ->
        shared.openPlaylist(id, fromHome = true)
        nav.onOpenPlaylists()
    },
    onStagePlaylist = stagePlaylist,
    onOpenAlbum = { artist, album ->
        shared.openInLibrary(LibraryTarget(artist, album, details = true, fromHome = true))
        nav.onOpenLibrary()
    },
)

/** A failed load's message, and a load once back from Android's permission
 * dialog or its settings page, if the permission is there now. */
@Composable
private fun HomeLoadEffects(state: HomeUiState, vm: HomeViewModel, snackbar: SnackbarHostState, answeredProbe: Int?) {
    // Each probe that settles with the server answering, once.
    LaunchedEffect(answeredProbe) {
        if (answeredProbe != null) vm.serverAnswersAgain()
    }
    LifecycleResumeEffect(state.waitingForLocalNetwork) {
        if (state.waitingForLocalNetwork) vm.load(fresh = true)
        onPauseOrDispose {}
    }
    state.error?.let { message ->
        LaunchedEffect(message) {
            snackbar.showSnackbar(message)
            vm.consumeError()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    pairing: Prefs.Pairing,
    nav: HomeNavigation,
    basketCount: Int? = null,
    widgets: Map<String, Widget> = WidgetRegistry.all,
    shared: AppState,
    /** The shell's last probe, when it found the server answering; null
     * while it doesn't or one is on its way. */
    answeredProbe: Int? = null,
    vm: HomeViewModel = viewModel(
        factory = HomeViewModel.factory(LocalContext.current, pairing, shared, widgets, LocalLocalNetworkAccess.current),
    ),
) {
    val state by vm.state.collectAsState()
    val sharedState by shared.state.collectAsState()
    val thanksCardShown by Prefs.thanksCardShown(LocalContext.current).collectAsState(initial = false)
    // The server's notifications, first on Home while Settings has them on (#737).
    val serverNotes = rememberServerNotifications(pairing)
    val notes: (@Composable () -> Unit)? =
        if (serverNotes.notes.all.isNotEmpty()) { { ServerNotificationsCard(serverNotes) } } else null
    val snackbar = remember { SnackbarHostState() }
    HomeLoadEffects(state, vm, snackbar, answeredProbe)
    val context = LocalContext.current
    val urls = remember(pairing) { AppApiClient(context, pairing.serverUrl, pairing.token) }
    val flight = rememberBasketFlight()
    val answer = rememberStageAnswer(flight, snackbar)
    val actions = WidgetActions(
        settings = state.prefs.settings,
        host = WidgetHost(
            visible = state.orderedVisibleIds.toSet(),
            loaded = state.loaded,
            staging = state.staging,
            leavesOutThisPhone = state.appApiLevel >= APP_API_HOME_LEAVES_OUT_THIS_PHONE,
            thisDeviceName = sharedState.devices.firstOrNull { it.id == sharedState.thisDeviceId }?.name,
            covers = Covers(
                pairing,
                url = { artist, album -> urls.coverUrl(artist, album) },
                artistImage = { urls.artistImageUrl(it, small = true) },
            ),
        ),
        onOpenLibrary = nav.onOpenLibrary,
        links = widgetLinks(nav, shared) { id, from -> answer(vm.stage("playlist", id.toString()), null, from) },
        onStage = { target, coverUrl, from -> answer(vm.stage("album", target), coverUrl, from) },
        onSetMonths = vm::setMonths,
    )

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            topBar = {
                TopAppBar(
                    colors = trobarTopAppBarColors(),
                    modifier = Modifier.testTag("home_top_bar"),
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TrobarWordmarkTitle()
                            DeviceSelector(sharedState, shared::chooseDevice)
                        }
                    },
                    actions = {
                        IconButton(onClick = nav.onOpenPrefs) {
                            Icon(Icons.Filled.Tune, contentDescription = stringResource(R.string.widget_prefs_title))
                        }
                        IconButton(onClick = nav.onOpenBasket, modifier = Modifier.basketFlightTarget(flight)) {
                            BadgedBox(badge = { if (basketCount != null && basketCount > 0) Badge { Text(basketCount.toString()) } }) {
                                Icon(Icons.Filled.ShoppingBasket, contentDescription = stringResource(R.string.basket_title))
                            }
                        }
                    },
                )
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { innerPadding ->
            Box(Modifier.fillMaxSize().padding(innerPadding)) {
                when {
                    state.loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    // The shell's banner explains; nothing to show until then.
                    state.waitingForLocalNetwork -> Box(Modifier.fillMaxSize().testTag("home_waiting_for_local_network"))
                    // Not read, and no copy: never "every widget is turned off".
                    !state.catalogRead -> HomeUnread(vm::load)
                    state.orderedVisibleIds.isEmpty() -> EmptyDashboard(state.offlineSince, vm::load, nav.onOpenPrefs)
                    else -> Dashboard(state, vm, widgets, actions, thanksCardShown, notes)
                }
            }
        }
        BasketFlightOverlay(flight, pairing)
    }
}

/** The widgets, under the offline line when some of them are the phone's copy. */
@Composable
private fun Dashboard(
    state: HomeUiState, vm: HomeViewModel, widgets: Map<String, Widget>, actions: WidgetActions,
    thanksCardShown: Boolean, notes: (@Composable () -> Unit)?,
) {
    Column(Modifier.fillMaxSize()) {
        state.offlineSince?.let { readAt -> OfflineLine(readAt, vm::load, "home_offline") }
        PullToRefreshBox(
            isRefreshing = state.refreshing, onRefresh = vm::refresh,
            modifier = Modifier.fillMaxSize().alpha(if (state.offlineSince != null) OFFLINE_ALPHA else 1f),
        ) {
            val ids = state.orderedVisibleIds.filter { shownOnHome(widgets[it], state.data[it]) }
            val card: @Composable (String) -> Unit = { id -> WidgetCard(id, widgets[id], state.data[id], actions) }
            if (isCompactWidth()) {
                HomeList(ids, thanksCardShown, card, notes)
            } else {
                HomeColumns(ids, thanksCardShown, card, notes)
            }
        }
    }
}

/** A widget built from a listening history is shown only once its feed is
 * in and says a history is set up: not while it loads, so it never appears
 * and then goes, and not when there is none, rather than a card saying so.
 * A failed load still shows, with its error. Display only: this device's
 * order and hidden list are never written, so the widget comes back by
 * itself, in its place, once an account is added. */
private fun shownOnHome(widget: Widget?, data: WidgetData?): Boolean {
    if (widget?.needsListeningHistory != true) return true
    return when (data) {
        is WidgetData.Loaded -> (data.data as? Feed)?.configured != false
        is WidgetData.Failed -> true
        else -> false
    }
}

/** Home couldn't be read and the phone has no copy of it yet. */
@Composable
private fun HomeUnread(onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp).testTag("home_unread"),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.home_unread), style = MaterialTheme.typography.bodyLarge)
        OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.library_retry)) }
    }
}

/** Every widget is turned off. When the list of widgets came from the
 * phone's copy, the offline line says so, as on the Dashboard. */
@Composable
private fun EmptyDashboard(offlineSince: Long?, onRetry: () -> Unit, onOpenPrefs: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        offlineSince?.let { readAt -> OfflineLine(readAt, onRetry, "home_offline") }
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp).testTag("home_empty"),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.dashboard_empty), style = MaterialTheme.typography.bodyLarge)
            OutlinedButton(onClick = onOpenPrefs) { Text(stringResource(R.string.dashboard_choose_widgets)) }
        }
    }
}

/** One card per id: the widget's content when this build has one and its
 * data is in; a spinner while it loads; the failure's text when it did
 * not; and the unavailable card for an id with no renderer here. */
@Composable
private fun WidgetCard(id: String, widget: Widget?, data: WidgetData?, actions: WidgetActions) {
    Card(modifier = Modifier.fillMaxWidth().testTag("widget-$id")) {
        Column(Modifier.padding(16.dp)) {
            val label = WidgetIds.label(id)
            val title = if (label != null) stringResource(label) else id
            val info = widget?.info?.let { stringResource(it) }
            val controls = widget?.titleControls(actions)
            val titleText = @Composable { modifier: Modifier ->
                if (info == null) {
                    Text(title, style = MaterialTheme.typography.titleMedium, modifier = modifier)
                } else {
                    LabelWithInfo(title, info, modifier, style = MaterialTheme.typography.titleMedium)
                }
            }
            if (controls == null) {
                titleText(Modifier.fillMaxWidth())
            } else {
                // Beside the title while each of its words still fits, under
                // it as one piece once one would not.
                LabelBesideControls(
                    label = { titleText(Modifier) },
                    controls = controls,
                    modifier = Modifier.fillMaxWidth().testTag("widget-title-$id"),
                )
            }
            when {
                widget == null -> Text(
                    stringResource(R.string.widget_unavailable),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                )
                data is WidgetData.Loaded -> widget.Content(data.data, actions)
                data is WidgetData.Failed -> Text(
                    data.message ?: stringResource(R.string.widget_failed),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                )
                else -> CircularProgressIndicator(Modifier.padding(top = 8.dp))
            }
        }
    }
}

/** A phone's Home: one column of cards. */
@Composable
private fun HomeList(
    ids: List<String>, thanksCardShown: Boolean, card: @Composable (String) -> Unit, notes: (@Composable () -> Unit)? = null,
) {
    val listState = rememberLazyListState()
    StayAtTopWhenReordered(homeKeys(ids, thanksCardShown, notes != null), {
        listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
    }) { listState.requestScrollToItem(0) }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag("dashboard"),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Only when due: an empty item would still take a gap.
        if (notes != null) item(key = SERVER_NOTIFICATIONS_KEY) { notes() }
        if (thanksCardShown) item(key = "thanks_card") { ThanksCardIfDue() }
        items(ids, key = { it }) { id -> card(id) }
    }
}

/** A wide window's Home: as many columns as the width holds, so a card never
 * stretches across a large tablet. */
@Composable
private fun HomeColumns(
    ids: List<String>, thanksCardShown: Boolean, card: @Composable (String) -> Unit, notes: (@Composable () -> Unit)? = null,
) {
    val gridState = rememberLazyStaggeredGridState()
    StayAtTopWhenReordered(homeKeys(ids, thanksCardShown, notes != null), {
        gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset == 0
    }) { gridState.requestScrollToItem(0) }
    LazyVerticalStaggeredGrid(
        state = gridState,
        columns = StaggeredGridCells.Adaptive(HOME_CARD_MIN_WIDTH),
        modifier = Modifier.fillMaxSize().testTag("dashboard"),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalItemSpacing = 12.dp,
    ) {
        if (notes != null) {
            item(key = SERVER_NOTIFICATIONS_KEY, span = StaggeredGridItemSpan.FullLine) { notes() }
        }
        if (thanksCardShown) {
            item(key = "thanks_card", span = StaggeredGridItemSpan.FullLine) { ThanksCardIfDue() }
        }
        gridItems(ids, key = { it }) { id -> card(id) }
    }
}

/** Home's item keys, in the order they are laid out. */
private fun homeKeys(ids: List<String>, thanksCardShown: Boolean, notesShown: Boolean = false): List<String> =
    listOfNotNull(SERVER_NOTIFICATIONS_KEY.takeIf { notesShown }, "thanks_card".takeIf { thanksCardShown }) + ids

private const val SERVER_NOTIFICATIONS_KEY = "server_notifications"

/** A lazy list keeps its place on the first visible item's key. So when the
 * cards change order under a Home that is at its top, the old first card
 * would stay where it was and the new first card would sit above it, out of
 * sight. A Home at its top stays at its top; one scrolled down keeps its
 * place. The request is made in composition, before the measure that sees
 * the new order. */
@Composable
private fun StayAtTopWhenReordered(keys: List<String>, atTop: () -> Boolean, toTop: () -> Unit) {
    val laidOut = remember { arrayOf(keys) }
    if (keys != laidOut[0]) {
        if (atTop()) toTop()
        laidOut[0] = keys
    }
}

// Wide enough that an 840 dp window keeps one column and its covers their size.
private val HOME_CARD_MIN_WIDTH = 560.dp
