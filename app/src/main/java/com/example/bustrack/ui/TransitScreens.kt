package com.example.bustrack.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.AlertDialog
import com.example.bustrack.watch.ArrivalWatch
import com.example.bustrack.watch.ArrivalWatchService
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.example.bustrack.favorites.Favorite
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import com.example.bustrack.ui.theme.CardCorner
import com.example.bustrack.ui.theme.LiveTheme
import androidx.compose.ui.res.painterResource
import com.example.bustrack.R
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.repeatOnLifecycle
import com.example.bustrack.gtfs.Arrival
import com.example.bustrack.gtfs.ServiceAlert
import com.example.bustrack.gtfs.Stop
import com.example.bustrack.gtfs.VehiclePosition
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val ROME = ZoneId.of("Europe/Rome")
internal val HHMM = DateTimeFormatter.ofPattern("HH:mm").withZone(ROME)

/** Mostra una linea (per numero) sulla scheda Mappa, con il suo tracciato (usato dalla schermata della linea). */
internal val LocalShowLineOnMap = staticCompositionLocalOf<(label: String, directionId: Int, headsign: String?, stopIds: List<String>?) -> Unit> { { _, _, _, _ -> } }

/** Torna alla scheda precedente (come il gesto indietro tra le schede). */
internal val LocalTabBack = staticCompositionLocalOf<() -> Unit> { {} }

/** Apre la pagina di una fermata nella scheda Home (usato dalla mappa delle fermate). */
internal val LocalOpenStop = staticCompositionLocalOf<(Stop) -> Unit> { {} }

/** Apre la scheda Mappa per scegliere la meta tenendo premuto un punto. */
internal val LocalPickOnMap = staticCompositionLocalOf<() -> Unit> { {} }

/** Naviga fino a un luogo: apre la scheda Nav con l'arrivo impostato e i percorsi calcolati. */
internal val LocalNavigateTo = staticCompositionLocalOf<(Place) -> Unit> { {} }

/** Icona Material "directions" (non inclusa in material-icons-core). */
internal val DirectionsIcon: androidx.compose.ui.graphics.vector.ImageVector by lazy {
    androidx.compose.ui.graphics.vector.ImageVector.Builder("Directions", 24.dp, 24.dp, 24f, 24f).addPath(
        androidx.compose.ui.graphics.vector.addPathNodes(
            "M21.71,11.29l-9,-9c-0.39,-0.39 -1.02,-0.39 -1.41,0l-9,9c-0.39,0.39 -0.39,1.02 0,1.41l9,9c0.39,0.39 " +
                "1.02,0.39 1.41,0l9,-9c0.39,-0.38 0.39,-1.01 0,-1.41zM14,14.5V12h-4v3H8v-4c0,-0.55 0.45,-1 1,-1h5V7.5" +
                "l3.5,3.5 -3.5,3.5z"
        ),
        fill = androidx.compose.ui.graphics.SolidColor(Color.Black),
    ).build()
}

/** Apre l'elenco fermate di una linea nella scheda Home, dalla mappa (numero, route_id e direzione se noti). */
internal val LocalOpenLineFromMap = staticCompositionLocalOf<(label: String, routeId: String?, directionId: Int?) -> Unit> { { _, _, _ -> } }

/**
 * Posizione standard dei pulsanti "indietro": senza margine interno a sinistra, così la freccia
 * parte dallo stesso punto della prima lettera del titolo sotto (nome della fermata, linea, ...).
 */
internal val BackButtonPadding = PaddingValues(start = 0.dp, top = 8.dp, end = 12.dp, bottom = 8.dp)

/** Contenuto di un pulsante "indietro": freccia Material (si specchia con la lingua RTL) e destinazione. */
@Composable
internal fun BackLabel(text: String) {
    Icon(
        Icons.AutoMirrored.Rounded.ArrowBack,
        contentDescription = "Indietro",
        // Il disegno della freccia ha un margine interno: si sposta a sinistra perché la punta
        // combaci con il bordo della prima lettera del titolo.
        modifier = Modifier.size(20.dp).offset(x = (-4).dp),
    )
    Spacer(Modifier.width(4.dp))
    Text(text)
}

@Composable
fun BusTrackApp(vm: TransitViewModel = viewModel()) {
    // Cronologia delle schede visitate: la back gesture torna a quella precedente.
    // Ogni scheda compare una sola volta (riaprirla la sposta in cima), quindi al massimo
    // tre passi indietro prima di uscire dall'app.
    var history by rememberSaveable { mutableStateOf(listOf(0)) }
    // L'ultima scelta "Preferiti / Vicine" della Home resta anche chiudendo e riaprendo l'app.
    val uiPrefs = LocalContext.current.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE)
    val scrollMemory = remember {
        ScrollMemory().apply { homeShowNearby = uiPrefs.getBoolean(PREF_HOME_SHOW_NEARBY, false) }
    }
    LaunchedEffect(scrollMemory) {
        snapshotFlow { scrollMemory.homeShowNearby }.collect {
            uiPrefs.edit().putBoolean(PREF_HOME_SHOW_NEARBY, it).apply()
        }
    }
    val tab = history.last()
    val tabPosition = rememberTabPosition(tab)
    fun openTab(i: Int) {
        if (i != history.last()) history = history.filter { it != i } + i
    }
    // Dalla mappa: apre la pagina di una fermata nella scheda Home. Premendo indietro si torna
    // alla Home e poi alla mappa (la cronologia delle schede la ricorda).
    val openStop = remember(vm) {
        { stop: Stop ->
            // La fermata si apre nella scheda Home ma indietro riporta alla mappa (vedi pageStack).
            vm.openStopFromMap(stop)
            openTab(Tabs.HOME)
        }
    }
    // Dalla mappa: apre l'elenco fermate della linea nella scheda Home; indietro torna alla mappa.
    val openLineFromMap = remember(vm) {
        { label: String, routeId: String?, directionId: Int? -> vm.openLineFromMap(label, routeId, directionId) }
    }
    // Si passa alla Home solo a linea aperta: l'eventuale popup della direzione compare sopra la
    // mappa e, se annullato, si resta lì. Ogni nuova apertura della linea ha un openId diverso.
    val stopsState by vm.stops.collectAsStateWithLifecycle()
    val lineFromMapId = stopsState.line?.openId?.takeIf { stopsState.lineFromMap }
    LaunchedEffect(lineFromMapId) { if (lineFromMapId != null) openTab(Tabs.HOME) }
    // In tutta l'app: chiudendo la tastiera (gesto indietro o suo tasto) il campo perde il focus,
    // quindi il cursore sparisce; ricompare solo toccando di nuovo un campo. Non quando la tastiera
    // si chiude perché si apre la finestra della direzione (il pannello delle recenti si chiude dopo).
    val appFocusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val appImeVisible = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    var appImeWasVisible by remember { mutableStateOf(false) }
    LaunchedEffect(appImeVisible) {
        if (appImeVisible) {
            appImeWasVisible = true
        } else if (appImeWasVisible) {
            appImeWasVisible = false
            if (vm.stops.value.directionChoice == null) appFocusManager.clearFocus()
        }
    }
    // Fermata chiesta da fuori (tocco sul widget): si apre nella scheda Home.
    val pendingStop by com.example.bustrack.PendingStopOpen.stopId.collectAsStateWithLifecycle()
    LaunchedEffect(pendingStop) {
        val id = pendingStop ?: return@LaunchedEffect
        com.example.bustrack.PendingStopOpen.stopId.value = null
        vm.openStopById(id)
        openTab(Tabs.HOME)
    }
    // Notifica di un avviso sui preferiti: scheda Avvisi, elenco completo.
    val pendingAlerts by com.example.bustrack.PendingStopOpen.alerts.collectAsStateWithLifecycle()
    LaunchedEffect(pendingAlerts) {
        if (!pendingAlerts) return@LaunchedEffect
        com.example.bustrack.PendingStopOpen.alerts.value = false
        scrollMemory.alertsQuery = ""
        openTab(Tabs.ALERTS)
    }
    // Popup della direzione: sta qui, fuori dalle schede, perché deve comparire sopra qualunque
    // scheda (dentro la Home verrebbe soppresso quando la Home non è visibile, es. dalla mappa).
    stopsState.directionChoice?.let { choice ->
        DirectionDialog(
            choice = choice,
            onPick = { vm.openLine(choice.route, choice.allPatterns, it, choice.fromStop) },
            onDismiss = vm::dismissDirectionChoice,
        )
    }
    // Dalla linea: apre la scheda Mappa (livello bus) filtrata su quella linea, con inquadratura sul tracciato.
    val showLineOnMap = remember(vm) {
        { label: String, directionId: Int, headsign: String?, stopIds: List<String>? ->
            scrollMemory.mapLineChoice = MapLineChoice(label, directionId, headsign, stopIds)
            scrollMemory.vehiclesFilter = label
            scrollMemory.vehiclesShowMap = true
            scrollMemory.mapShowStops = false
            scrollMemory.mapShowCotral = false
            scrollMemory.fittedLineKey = null
            openTab(Tabs.MAP)
        }
    }
    // Navigazione fino a un luogo (es. dalla pagina di una fermata): scheda Nav con l'arrivo impostato.
    val navigateTo = remember(vm) {
        { place: Place ->
            scrollMemory.routeTo = place.name
            vm.navigation.navigateTo(place)
            openTab(Tabs.ROUTE)
        }
    }
    // Scelta della meta sulla mappa: mappa generale con l'indicazione "tieni premuto".
    val pickOnMap = remember(vm) {
        {
            scrollMemory.resetMap()
            // Per scegliere la meta servono le fermate, non i bus: la mappa si apre sul livello Fermate.
            scrollMemory.mapShowStops = true
            scrollMemory.mapPickHint = true
            openTab(Tabs.MAP)
        }
    }
    // Navigazione in corso (avviata ora o ripresa dopo una chiusura dell'app): il servizio della
    // navigazione segue la posizione anche ad app chiusa e tiene la notifica col prossimo passo.
    val navActive = vm.navigation.state.collectAsStateWithLifecycle().value.active != null
    val appContext = LocalContext.current
    LaunchedEffect(navActive) {
        if (navActive) com.example.bustrack.navigation.NavigationService.start(appContext)
    }
    // Scorciatoia dell'icona "Vai a casa" / "Vai a lavoro": percorsi verso quel luogo (se ancora impostato).
    val pendingNavTo by com.example.bustrack.PendingStopOpen.navTo.collectAsStateWithLifecycle()
    LaunchedEffect(pendingNavTo) {
        val which = pendingNavTo ?: return@LaunchedEffect
        com.example.bustrack.PendingStopOpen.navTo.value = null
        val settings = com.example.bustrack.settings.AppSettings.get(appContext)
        fun saved(id: String?): Place? {
            // Luogo scelto in un promemoria ("place:{…}").
            com.example.bustrack.navigation.DepartureReminders.placeFromTarget(id)?.let { return it }
            val home = id == com.example.bustrack.navigation.NavShortcuts.HOME
            if (!home && id != com.example.bustrack.navigation.NavShortcuts.WORK) return null
            return (if (home) settings.homePlace.value else settings.workPlace.value)
                ?.let { it.copy(name = if (home) "Casa" else "Lavoro", detail = it.name, kind = if (home) PlaceKind.HOME else PlaceKind.WORK) }
        }
        val place = saved(which)
        // Partenza indicata (dai promemoria: Casa o Lavoro), altrimenti la posizione attuale.
        val origin = saved(com.example.bustrack.PendingStopOpen.navFrom.value)
        com.example.bustrack.PendingStopOpen.navFrom.value = null
        if (which == com.example.bustrack.navigation.NavShortcuts.HOME || which == com.example.bustrack.navigation.NavShortcuts.WORK) {
            com.example.bustrack.navigation.NavShortcuts.reportUsed(appContext, which)
        }
        val start = com.example.bustrack.PendingStopOpen.navStart.value
        com.example.bustrack.PendingStopOpen.navStart.value = false
        if (place == null) { openTab(Tabs.ROUTE); return@LaunchedEffect }
        // Con "Avvia navigazione" (notifica di un promemoria) la navigazione parte col primo percorso trovato.
        if (origin != null) {
            scrollMemory.routeTo = place.name
            scrollMemory.routeFrom = origin.name
            scrollMemory.routeFromOpen = true
            vm.navigation.route(origin, place, start)
            openTab(Tabs.ROUTE)
        } else {
            scrollMemory.routeTo = place.name
            vm.navigation.navigateTo(place, start)
            openTab(Tabs.ROUTE)
        }
    }
    // Tocco sulla notifica della navigazione: scheda Nav.
    val pendingNav by com.example.bustrack.PendingStopOpen.nav.collectAsStateWithLifecycle()
    LaunchedEffect(pendingNav) {
        if (!pendingNav) return@LaunchedEffect
        com.example.bustrack.PendingStopOpen.nav.value = false
        openTab(Tabs.ROUTE)
    }
    // Indietro di una scheda (usato dal gesto e dal pulsante "← Mappa" di una fermata aperta dalla mappa).
    val tabBack = remember(vm) {
        {
            history = history.dropLast(1)
        }
    }
    // Una fermata aperta dalla mappa si chiude solo a scheda cambiata del tutto, non durante lo scorrimento:
    // altrimenti, mentre la scheda esce, si vedrebbe già la Home al posto dei dettagli.
    LaunchedEffect(tab) {
        if (tab != Tabs.HOME) {
            snapshotFlow { tabPosition.value }.first { kotlin.math.abs(it - tab) < 0.001f }
            vm.closeStopIfFromMap()
        }
    }
    // Back predittivo tra le schede: a fine animazione la nuova scheda è già al suo posto (niente secondo scorrimento).
    val gestureScope = rememberCoroutineScope()
    val tabGesture = rememberBackGesture(enabled = history.size > 1) {
        tabBack()
        gestureScope.launch { tabPosition.anim.snapTo(history.last().toFloat()) }
    }
    val barInset = bottomBarInset()
    CompositionLocalProvider(
        LocalScrollMemory provides scrollMemory,
        LocalBottomBarInset provides barInset,
        LocalOpenStop provides openStop,
        LocalOpenLineFromMap provides openLineFromMap,
        LocalShowLineOnMap provides showLineOnMap,
        LocalTabBack provides tabBack,
        LocalNavigateTo provides navigateTo,
        LocalPickOnMap provides pickOnMap,
    ) {
        // Solo la barra di stato in alto: in basso il contenuto arriva fino al bordo
        // e la barra flottante gli sta sopra.
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets.statusBars,
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                // Indietro tra le schede: la scheda precedente si scopre sotto (vedi TabPager).
                // I gestori interni (es. pagine dentro Home) sono composti dopo e hanno la precedenza.
                TabPager(
                    position = tabPosition,
                    count = Tabs.LABELS.size,
                    current = tab,
                    gesture = tabGesture,
                    previewTab = history.getOrNull(history.size - 2),
                ) { t -> TabContent(t, vm) }
                // Senza rete: pillola sopra la barra finché la connessione non torna (poi i dati live
                // si ricaricano da soli, vedi TransitViewModel.onReconnected).
                val online by com.example.bustrack.settings.Connectivity.online.collectAsStateWithLifecycle()
                OfflinePill(visible = !online, modifier = Modifier.align(Alignment.BottomCenter))
                FloatingTabBar(
                    labels = Tabs.LABELS,
                    selected = tab,
                    onSelect = { i ->
                        // "Home" riporta sempre alla schermata iniziale (preferiti + ricerca),
                        // "Mappa" alla mappa generale con tutti i bus (es. dopo aver aperto una fermata),
                        // "Avvisi" all'elenco completo (senza la ricerca per linea).
                        if (i == Tabs.HOME) vm.goToStopsHome()
                        if (i == Tabs.MAP) scrollMemory.resetMap()
                        if (i != Tabs.MAP) scrollMemory.mapPickHint = false
                        if (i == Tabs.ALERTS) scrollMemory.alertsQuery = ""
                        // "Nav" dopo una ricerca riporta alla pagina iniziale della scheda (campi vuoti,
                        // niente percorsi); una navigazione in corso resta.
                        if (i == Tabs.ROUTE && vm.navigation.state.value.active == null) {
                            scrollMemory.routeTo = ""
                            scrollMemory.routeFrom = ""
                            scrollMemory.routeFromOpen = false
                            vm.navigation.resetSearch()
                        }
                        openTab(i)
                    },
                    position = tabPosition,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
    }
}

@Composable
private fun TabContent(tab: Int, vm: TransitViewModel) {
    when (tab) {
        // Tutte le schede arrivano fino al bordo dello schermo: la barra flottante sta sopra.
        // Le liste hanno uno spazio finale (LocalBottomBarInset) per portare l'ultima voce sopra la barra.
        Tabs.HOME -> StopsScreen(vm)
        Tabs.MAP -> VehiclesScreen(vm)
        Tabs.ROUTE -> RoutePlannerScreen(vm)
        else -> AlertsScreen(vm)
    }
}

/** Pagine della scheda Fermate, dalla più esterna alla più interna. */
private enum class StopsPage { Home, Line, Timetable, Stop }

/** Pila delle pagine aperte, ricavata dallo stato: l'ultima è quella visibile. */
private fun StopsState.pageStack(): List<StopsPage> = if (openedFromMap && selected != null) {
    // Aperta dalla mappa: nessuna pagina "sotto"; indietro è il ritorno alla scheda precedente (la mappa).
    listOf(StopsPage.Stop)
} else buildList {
    // Linea aperta dalla mappa: la Home non sta sotto, indietro dalla linea torna alla mappa.
    if (!lineFromMap) add(StopsPage.Home)
    if (line != null) add(StopsPage.Line)
    if (timetable != null) add(StopsPage.Timetable)
    if (selected != null) add(StopsPage.Stop)
}.ifEmpty { listOf(StopsPage.Home) }

@Composable
private fun StopsScreen(vm: TransitViewModel) {
    val state by vm.stops.collectAsStateWithLifecycle()
    val favorites by vm.favorites.collectAsStateWithLifecycle()
    val stack = state.pageStack()
    PageStack(pages = stack, onBack = vm::stopsBack) { page ->
        StopsPageContent(page, state, favorites, vm)
    }
}

@Composable
private fun StopsPageContent(page: StopsPage, state: StopsState, favorites: FavoritesState, vm: TransitViewModel) {
    val selected = state.selected
    if (page == StopsPage.Stop && selected != null) {
        // Avviso "il mio bus sta arrivando": passaggio seguito, scelta della soglia e permesso notifiche.
        val context = LocalContext.current
        val watch by ArrivalWatchService.current.collectAsStateWithLifecycle()
        var watchCandidate by remember { mutableStateOf<Arrival?>(null) }
        var pendingWatch by remember { mutableStateOf<ArrivalWatch?>(null) }
        val notificationPermission = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            val w = pendingWatch
            pendingWatch = null
            if (granted && w != null) {
                ArrivalWatchService.start(context, w)
            } else if (w != null) {
                android.widget.Toast.makeText(
                    context, "Senza il permesso delle notifiche non posso avvisarti", android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
        watchCandidate?.let { a ->
            WatchDialog(
                arrival = a,
                onPick = { minutes ->
                    watchCandidate = null
                    val w = ArrivalWatch(selected.id, selected.name, a.tripId, a.routeLabel, a.headsign, minutes)
                    if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                    ) {
                        ArrivalWatchService.start(context, w)
                    } else {
                        pendingWatch = w
                        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                },
                onDismiss = { watchCandidate = null },
            )
        }
        Column(Modifier.fillMaxSize().padding(start = 16.dp, top = 16.dp, end = 16.dp)) {
            val refreshing by vm.refreshing.collectAsStateWithLifecycle()
            Row(verticalAlignment = Alignment.CenterVertically) {
                val tabBack = LocalTabBack.current
                val animatedBack = LocalAnimatedBack.current
                TextButton(
                    onClick = { if (state.openedFromMap) tabBack() else animatedBack?.invoke() ?: vm.selectStop(null) },
                    contentPadding = BackButtonPadding,
                ) {
                    BackLabel(
                        when {
                            state.openedFromMap -> "Mappa"
                            state.line != null -> "Linea ${state.line.route.label}"
                            else -> "Tutte le fermate"
                        }
                    )
                }
                Spacer(Modifier.weight(1f))
                // Navigazione fino a questa fermata (scheda Nav, percorsi già calcolati).
                val navigateTo = LocalNavigateTo.current
                RoundButton(onClick = {
                    navigateTo(Place(selected.name, selected.kindLabel, selected.lat, selected.lon, PlaceKind.STOP))
                }) {
                    Icon(DirectionsIcon, contentDescription = "Naviga fino a questa fermata", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(RoundButtonGap))
                val favorites by vm.favoriteItems.collectAsStateWithLifecycle()
                FavoriteButton(Favorite.StopFav(selected.id) in favorites) { vm.toggleFavoriteStop(selected) }
                Spacer(Modifier.width(RoundButtonGap))
                RefreshButton(TransitViewModel.REFRESH_ARRIVALS in refreshing, onClick = vm::refreshArrivals)
            }
            // Aria tra i tasti tondi e il titolo.
            Spacer(Modifier.height(12.dp))
            Text(selected.name, style = MaterialTheme.typography.headlineSmall)
            Text(selected.kindLabel, style = MaterialTheme.typography.bodyMedium)
            if (state.routes.isNotEmpty()) {
                // Ai capolinea Cotral passano anche 150 linee: 3 righe, tutte con un tocco.
                var linesOpen by remember(selected.id) { mutableStateOf(false) }
                Text(
                    "Linee: " + state.routes.joinToString(" · ") { it.label },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = if (linesOpen) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp).clickable { linesOpen = !linesOpen },
                )
            }
            // Avvisi che citano questa fermata o le linee che ci passano.
            LaunchedEffect(selected.id) { vm.ensureAlerts() }
            val allAlerts = (vm.alerts.collectAsStateWithLifecycle().value as? Load.Ready)?.value.orEmpty()
            val stopAlerts = allAlerts.filter { it.concerns(state.routes.map { r -> r.label }, listOf(selected.id)) }
            var alertsOpen by rememberAlertsOpen(stopAlerts)
            // Un solo elenco fino in fondo allo schermo: avvisi (se ci sono), poi gli arrivi.
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBottomBarInset.current)) {
                alertsBanner(stopAlerts, "questa fermata", alertsOpen) { alertsOpen = !alertsOpen }
                item(key = "divider") { HorizontalDivider(Modifier.padding(vertical = 12.dp)) }
                when (val load = state.arrivals) {
                    Load.Idle, Load.Loading -> item(key = "loading") { Loading() }
                    is Load.Failed -> item(key = "error") { ErrorText(load.message) }
                    is Load.Ready -> {
                        val result = load.value
                        if (!result.realtimeAvailable) {
                            item(key = "no-live") {
                                Text(
                                    "Dati live non disponibili: mostro gli orari programmati",
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(bottom = 8.dp),
                                )
                            }
                        }
                        if (selected.isTrainStation) {
                            // Stazione FL: tabellone delle partenze (orario, treno, binario, ritardo).
                            item(key = "board-title") { SectionTitle("Partenze") }
                        }
                        if (result.arrivals.isEmpty()) {
                            item(key = "empty") {
                                Text(if (selected.isTrainStation) "Nessun treno in partenza nelle prossime 3 ore" else "Nessun passaggio nelle prossime 2 ore")
                            }
                        } else {
                            items(result.arrivals, key = { it.tripId + it.time }) { a ->
                                ArrivalRow(
                                    a,
                                    watched = watch?.tripId == a.tripId && watch?.stopId == selected.id,
                                    onWatch = {
                                        if (watch?.tripId == a.tripId && watch?.stopId == selected.id) {
                                            ArrivalWatchService.stop(context)
                                        } else {
                                            watchCandidate = a
                                        }
                                    },
                                    onClick = { vm.onStopRouteClick(a.routeId) },
                                )
                            }
                        }
                    }
                }
            }
        }
    } else if (page == StopsPage.Timetable && state.timetable != null) {
        TimetableScreen(state.timetable, vm)
    } else if (page == StopsPage.Line && state.line != null) {
        LineScreen(state.line, vm)
    } else {
        Column(Modifier.fillMaxSize().padding(start = 16.dp, top = 12.dp, end = 16.dp)) {
            val memory = LocalScrollMemory.current
            var showNearby by memory::homeShowNearby
            val context = LocalContext.current
            val nearby by vm.nearby.collectAsStateWithLifecycle()
            val refreshing by vm.refreshing.collectAsStateWithLifecycle()
            val permissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { vm.refreshNearby(manual = true) }
            val askPermission = {
                permissionLauncher.launch(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                )
            }
            // Mostrando le fermate vicine si cerca la posizione (non più di una volta ogni 2 minuti,
            // vedi refreshNearby); il permesso si chiede solo su azione dell'utente.
            val inPreview = LocalInBackPreview.current
            LaunchedEffect(showNearby, inPreview) { if (showNearby && !inPreview) vm.refreshNearby() }
            // Casa e Lavoro (pillole sopra le linee preferite): si ricontrolla dove si è a ogni ritorno sulla Home.
            val homeOnScreen = LocalTabOnScreen.current
            LaunchedEffect(homeOnScreen, inPreview) { if (homeOnScreen && !inPreview) vm.navigation.refreshShortcuts() }
            val navShortcuts by vm.navigation.shortcuts.collectAsStateWithLifecycle()
            val appUpdate by com.example.bustrack.update.UpdateChecker.available.collectAsStateWithLifecycle()
            // Riordino dei preferiti trascinandoli (nell'elenco "home").
            val favoritesReorder = remember { ReorderState(memory.list("home")) }
            val navigateTo = LocalNavigateTo.current
            // Pillola "Preferiti / Vicine": stesso aspetto e comportamento della barra in basso
            // (si tocca o si trascina l'indicatore, e l'elenco sotto scorre insieme a lui).
            val selectHome = { i: Int ->
                showNearby = i == 1
                if (i == 1 && !context.hasLocationPermission()) askPermission()
            }
            val homePosition = rememberTabPosition(if (showNearby) 1 else 0)
            // Pillola e tasto impostazioni affiancati, con spazi uguali: bordo, pillola, tasto, bordo
            // (16 dp ciascuno, il margine della colonna).
            Row(verticalAlignment = Alignment.CenterVertically) {
                PillSwitch(
                    labels = listOf("Preferiti", "Vicine"),
                    selected = if (showNearby) 1 else 0,
                    onSelect = selectHome,
                    position = homePosition,
                    modifier = Modifier.weight(1f),
                    screenPadding = 32.dp,
                )
                Spacer(Modifier.width(16.dp))
                PillButton(
                    Icons.Filled.Settings,
                    contentDescription = "Impostazioni",
                    onClick = { context.startActivity(Intent(context, com.example.bustrack.settings.SettingsActivity::class.java)) },
                )
            }
            // Ricerche recenti: pannello che scende dalla barra quando la si tocca (campo vuoto).
            val recentStore = remember { com.example.bustrack.favorites.RecentSearches.get(context) }
            val recents by recentStore.items.collectAsStateWithLifecycle()
            var searchFocused by remember { mutableStateOf(false) }
            // Pannello tenuto aperto senza tastiera: dopo aver chiuso la finestra della direzione nata da lì.
            var recentsPinned by remember { mutableStateOf(false) }
            val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
            val showRecents = (searchFocused || recentsPinned) && state.query.isBlank() && recents.isNotEmpty() && !inPreview
            val closeRecents = { recentsPinned = false; focusManager.clearFocus() }
            // Tastiera chiusa (gesto indietro o suo tasto) col campo ancora selezionato: si chiude anche
            // il pannello. Non se si sta aprendo la finestra della direzione (lì il pannello si chiude
            // a finestra aperta, vedi DialogOrigin).
            val imeVisible = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
            var imeWasVisible by remember { mutableStateOf(false) }
            LaunchedEffect(imeVisible) {
                if (imeVisible) {
                    imeWasVisible = true
                } else if (imeWasVisible) {
                    imeWasVisible = false
                    if (searchFocused && !recentsPinned && vm.stops.value.directionChoice == null) closeRecents()
                }
            }
            // Indietro con la tastiera/pannello aperti: si chiudono, senza lasciare la pagina.
            androidx.activity.compose.BackHandler(enabled = (searchFocused || recentsPinned) && !inPreview) { closeRecents() }
            OutlinedTextField(
                value = state.query,
                onValueChange = vm::onQueryChange,
                label = { Text("Cerca linea, fermata, stazione o palina") },
                singleLine = true,
                shape = CardCorner,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .onFocusChanged { searchFocused = it.isFocused },
            )
            Box(Modifier.weight(1f)) {
            if (state.query.isBlank()) {
                SlidingPanes(
                    homePosition,
                    count = 2,
                    gap = 16.dp,
                    // Stessa distanza (12 dp) dalla barra di ricerca sopra e dal fondo dello schermo sotto.
                    modifier = Modifier.fillMaxSize().padding(top = 12.dp, bottom = HomePanelGap),
                ) { pane ->
                    // Riquadro leggero per ciascun elenco: scorrendo si distinguono le due sezioni.
                    // Arriva fino al bordo in basso (la lista scorre sotto la barra), quindi angoli
                    // arrotondati solo in alto.
                    Box(
                        // Fondo e bordo disegnati con la forma, senza ritagliare il contenuto: ritagliare con
                        // angoli arrotondati due riquadri grandi quanto lo schermo, a ogni fotogramma dello
                        // scorrimento Preferiti/Vicine, pesava sulla GPU. L'elenco si ritaglia già al suo
                        // rettangolo e i margini interni tengono il contenuto lontano dagli angoli.
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surfaceContainerLow, CardCorner)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), CardCorner)
                    ) {
                        // Le righe prendono lo sfondo del riquadro (niente riquadro per ogni riga).
                        CompositionLocalProvider(LocalTransparentListItems provides true) {
                            // Ogni elenco ha il suo scorrimento.
                            LazyColumn(
                                state = memory.list(if (pane == 1) "home-nearby" else "home"),
                                contentPadding = PaddingValues(
                                    start = 8.dp,
                                    end = 8.dp,
                                    top = 4.dp,
                                    // L'ultima voce si ferma sopra la barra flottante (il riquadro finisce già 12 dp più su).
                                    bottom = (LocalBottomBarInset.current - HomePanelGap).coerceAtLeast(0.dp),
                                ),
                                modifier = Modifier.fillMaxSize(),
                                // Durante il riordino dei preferiti l'elenco non scorre.
                                userScrollEnabled = !(pane == 0 && favoritesReorder.scrollLocked),
                            ) {
                                if (pane == 1) {
                                    nearbySection(
                                        nearby,
                                        refreshing = TransitViewModel.REFRESH_NEARBY in refreshing,
                                        onRefresh = { vm.refreshNearby(manual = true) },
                                        onAskPermission = askPermission,
                                        onOpenSettings = { action ->
                                            context.startActivity(
                                                Intent(action).apply {
                                                    if (action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS) {
                                                        data = Uri.fromParts("package", context.packageName, null)
                                                    }
                                                }
                                            )
                                        },
                                        onOpenStop = vm::selectStop,
                                    )
                                } else {
                                    // Nuova versione dell'app su GitHub: riquadro in cima ai preferiti.
                                    appUpdate?.let { u ->
                                        item(key = "app-update") {
                                            UpdateBanner(
                                                version = u.version,
                                                onDownload = {
                                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u.url)))
                                                },
                                                onLater = { com.example.bustrack.update.UpdateChecker.dismiss(context) },
                                            )
                                        }
                                    }
                                    if (navShortcuts.isNotEmpty()) {
                                        item(key = "nav-shortcuts") {
                                            NavShortcutPills(
                                                navShortcuts,
                                                onPick = navigateTo,
                                                modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 10.dp, bottom = 6.dp),
                                            )
                                        }
                                    }
                                    favoritesSection(favorites, vm, favoritesReorder)
                                }
                            }
                        }
                    }
                }
            } else LazyColumn(
                state = memory.list("home-search"),
                contentPadding = PaddingValues(bottom = LocalBottomBarInset.current),
            ) {
                if (state.routeResults.isNotEmpty()) {
                    item { SectionTitle("Linee", alignToListItems = true) }
                    items(state.routeResults, key = { "route-" + it.id }) { route ->
                        AppListItem(
                            leadingContent = { RouteBadge(route.label) },
                            supportingContent = {
                                Text(listOfNotNull(route.longName, route.agencyName).joinToString(" · "))
                            },
                            // La finestra della direzione nasce da questa riga (senza effetto al tocco).
                            modifier = Modifier.clickableAsDialogOrigin(ripple = false) {
                                recentStore.add(
                                    com.example.bustrack.favorites.RecentItem.Line(
                                        route.id, route.label,
                                        listOfNotNull(route.longName, route.agencyName).joinToString(" · ").ifEmpty { null },
                                    )
                                )
                                vm.onRouteClick(route)
                            },
                        ) { Text("Linea ${route.label}") }
                    }
                    if (state.results.isNotEmpty()) item { SectionTitle("Fermate", alignToListItems = true) }
                }
                items(state.results, key = { it.id }) { stop ->
                    AppListItem(
                        supportingContent = { Text(stop.kindLabel) },
                        modifier = Modifier.clickable(
                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            indication = null,
                        ) {
                            recentStore.add(com.example.bustrack.favorites.RecentItem.Stop(stop.id, stop.name, stop.code))
                            vm.selectStop(stop)
                        },
                    ) { Text(stop.name) }
                }
            }
            // Pannello aperto: un tocco fuori lo chiude (e chiude la tastiera).
            if (showRecents) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            indication = null,
                        ) { closeRecents() }
                )
            }
            RecentSearchesPanel(
                visible = showRecents,
                items = recents,
                onPick = { item ->
                    closeRecents()
                    when (item) {
                        is com.example.bustrack.favorites.RecentItem.Line -> vm.openRouteById(item.id)
                        is com.example.bustrack.favorites.RecentItem.Stop -> vm.openStopById(item.id)
                    }
                    recentStore.add(item) // torna in cima
                },
                onPickLine = { item ->
                    recentStore.add(item)
                    vm.openRouteById(item.id)
                },
                // A finestra aperta il pannello si chiude, anche se era tenuto aperto senza tastiera
                // (dopo aver chiuso una finestra precedente): prima restava aperto la seconda volta.
                onClose = { closeRecents() },
                onReturn = {
                    // Chiudendo la finestra della direzione: il pannello riscende (senza tastiera, così
                    // la riga torna dov'era) e, a discesa finita, la finestra rientra nella riga.
                    recentsPinned = true
                    kotlinx.coroutines.delay(RECENTS_PANEL_ANIMATION_MS)
                },
                onClear = { recentStore.clear(); closeRecents() },
                modifier = Modifier.padding(top = 4.dp),
            )
            }
        }
    }
}

/** Durata circa della discesa del pannello dei recenti (molla a rigidità medio-bassa). */
private const val RECENTS_PANEL_ANIMATION_MS = 380L

/**
 * Pannello "Ricerche recenti": scende da sotto la barra di ricerca, largo come lei e con gli
 * stessi angoli; si apre e si richiude verso l'alto con una molla, come le altre animazioni
 * dell'app. Gli angoli restano arrotondati anche durante il movimento (il ritaglio della
 * superficie segue l'altezza animata).
 */
@Composable
private fun RecentSearchesPanel(
    visible: Boolean,
    items: List<com.example.bustrack.favorites.RecentItem>,
    onPick: (com.example.bustrack.favorites.RecentItem) -> Unit,
    /** Linea scelta: il pannello resta aperto finché la finestra della direzione non è aperta. */
    onPickLine: (com.example.bustrack.favorites.RecentItem.Line) -> Unit,
    onClose: () -> Unit,
    /** Finestra della direzione in chiusura: riapre il pannello e aspetta che sia sceso. */
    onReturn: suspend () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spec = androidx.compose.animation.core.spring<androidx.compose.ui.unit.IntSize>(
        stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
    )
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CardCorner,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        // Niente ombra: come la barra di ricerca da cui scende, e un'ombra grande che cambia
        // altezza a ogni fotogramma era costosa (scatti mentre il pannello si apre/chiude).
        shadowElevation = 0.dp,
        tonalElevation = 3.dp,
    ) {
        androidx.compose.animation.AnimatedVisibility(
            visible = visible,
            enter = androidx.compose.animation.expandVertically(spec, expandFrom = Alignment.Top) +
                androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.shrinkVertically(spec, shrinkTowards = Alignment.Top) +
                androidx.compose.animation.fadeOut(),
        ) {
            Column(
                Modifier
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = ListItemInset)) {
                    Text(
                        "Ricerche recenti",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onClear) { Text("Cancella") }
                }
                CompositionLocalProvider(LocalTransparentListItems provides true) {
                    items.forEach { item ->
                        when (item) {
                            is com.example.bustrack.favorites.RecentItem.Line -> AppListItem(
                                leadingContent = { RouteBadge(item.label) },
                                supportingContent = item.subtitle?.let { sub -> { Text(sub, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                                // La finestra della direzione nasce da questa riga; il pannello si chiude
                                // solo quando lei è aperta del tutto.
                                modifier = Modifier.clickableAsDialogOrigin(onShown = onClose, onReturn = onReturn, ripple = false) {
                                    onPickLine(item)
                                },
                            ) { Text("Linea ${item.label}") }
                            is com.example.bustrack.favorites.RecentItem.Stop -> AppListItem(
                                supportingContent = { Text(com.example.bustrack.gtfs.stopKindLabel(item.id, item.code)) },
                                // Niente effetto al tocco, come per le linee del pannello.
                                modifier = Modifier.clickable(
                                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                    indication = null,
                                ) { onPick(item) },
                            ) { Text(item.name) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArrivalRow(a: Arrival, watched: Boolean, onWatch: () -> Unit, onClick: () -> Unit) {
    if (a.trainNumber != null) {
        TrainDepartureRow(a, onClick)
        return
    }
    val now = System.currentTimeMillis() / 1000
    val minutes = ((a.time - now) / 60).coerceAtLeast(0)
    AppListItem(
        modifier = Modifier.clickable(onClick = onClick),
        leadingContent = { RouteBadge(a.routeLabel, live = a.isRealtime) },
        supportingContent = {
            val status = if (!a.isRealtime) {
                " · programmato"
            } else {
                a.delaySeconds?.let { d ->
                    when {
                        d >= 60 -> " · live, ritardo ${d / 60} min"
                        d <= -60 -> " · live, anticipo ${-d / 60} min"
                        else -> " · live, in orario"
                    }
                } ?: " · live"
            }
            // Bus Cotral: numero del bus, dal sito di Cotral.
            val bus = a.vehicleId?.takeIf {
                a.routeId?.let { com.example.bustrack.gtfs.isCotralBusRouteId(it) } == true ||
                    a.tripId.startsWith(com.example.bustrack.gtfs.COTRAL_EXTRA_PREFIX)
            }
                ?.let { " · bus $it" }.orEmpty()
            Text(
                HHMM.format(Instant.ofEpochSecond(a.time)) + status + bus,
                color = if (a.isRealtime) LiveTheme.colors.live else Color.Unspecified,
            )
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Live in grassetto e verde; programmato in grigio.
                Text(
                    if (minutes == 0L) "ora" else "$minutes'",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (a.isRealtime) FontWeight.Bold else FontWeight.Normal,
                    color = if (a.isRealtime) LiveTheme.colors.live else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Campanella: avvisami quando questo passaggio è vicino (piena se lo stai seguendo).
                IconButton(onClick = onWatch) {
                    Icon(
                        if (watched) Icons.Filled.Notifications else Icons.Outlined.Notifications,
                        contentDescription = if (watched) "Smetti di seguire" else "Avvisami quando arriva",
                        tint = if (watched) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                    )
                }
            }
        },
    ) { Text(a.headsign ?: "—", maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

@Composable
private fun VehiclesScreen(vm: TransitViewModel) {
    val state by vm.vehicles.collectAsStateWithLifecycle()
    // In memoria fuori dalla scheda: tornando su Mezzi si ritrova la stessa vista e lo stesso filtro.
    val memory = LocalScrollMemory.current
    var filter by memory::vehiclesFilter
    var showMap by memory::vehiclesShowMap
    // Livello della mappa: bus (live), fermate di Roma Mobilità e stazioni, oppure fermate Cotral.
    var showStopsChoice by memory::mapShowStops
    var showCotralChoice by memory::mapShowCotral
    // Navigazione in corso: la mappa mostra il suo percorso e i mezzi delle linee coinvolte.
    val navState by vm.navigation.state.collectAsStateWithLifecycle()
    val navJourney = navState.active
    // Corse della navigazione seguite dal vivo: mezzo nel feed delle posizioni o previsioni live.
    val liveTrips = run {
        val ids = (state as? Load.Ready)?.value.orEmpty().mapNotNullTo(HashSet()) { it.tripId }
        navState.live.keys.mapTo(ids) { it.substringBefore('|') }
        navJourney?.legs?.filterIsInstance<LegView.Ride>()?.mapNotNullTo(HashSet()) { r -> r.tripId.takeIf { it in ids } }.orEmpty()
    }
    val liveArgb = LiveTheme.colors.live.toArgb()
    val navMap = remember(navJourney, liveTrips, liveArgb) { navJourney?.toMapData(liveTrips, liveArgb) }
    val navRoutes = remember(navJourney) {
        navJourney?.legs?.filterIsInstance<LegView.Ride>()?.mapTo(HashSet()) { it.routeId }.orEmpty()
    }
    val showStops = showStopsChoice && navJourney == null
    val showCotral = showStops && showCotralChoice
    val layer = if (!showStops) 0 else if (showCotral) 2 else 1
    val allMapStops by vm.mapStops.collectAsStateWithLifecycle()
    val stopIds by vm.mapStopIds.collectAsStateWithLifecycle()
    // Fermate del livello: Cotral oppure tutte le altre; con una linea filtrata quelle della linea, di qualunque livello.
    val mapStops = remember(allMapStops, showCotral, stopIds) {
        if (stopIds != null) allMapStops
        else allMapStops.filter { com.example.bustrack.gtfs.isCotralBusStopId(it.id) == showCotral }
    }
    val openStop = LocalOpenStop.current
    LaunchedEffect(showStops) { if (showStops) vm.ensureMapStops() }
    // Fermate vicine evidenziate nel livello fermate: si cerca la posizione se c'è il permesso.
    val nearby by vm.nearby.collectAsStateWithLifecycle()
    val mapContext = LocalContext.current
    LaunchedEffect(showStops) { if (showStops && mapContext.hasLocationPermission()) vm.refreshNearby() }
    val nearStopIds = (nearby as? NearbyState.Ready)?.stops?.mapTo(HashSet()) { it.stop.id }.orEmpty()
    // Il filtro per linea vale per il livello attivo: mezzi della linea, oppure fermate della linea.
    // Con una linea valida si vede anche il suo tracciato, in entrambi i livelli.
    val lineShapes by vm.mapLineShapes.collectAsStateWithLifecycle()
    LaunchedEffect(filter) { vm.setMapLineFilter(filter) }
    // Direzione scelta dalla schermata della linea: vale finché il filtro resta su quella linea.
    val lineChoice = memory.mapLineChoice?.takeIf { it.label.equals(filter.trim(), ignoreCase = true) }
    // Aggiornamento automatico finché la scheda è visibile (mappa e lista), agganciato alla
    // centrale: si riscarica appena esce il nuovo feed (~ogni 30 s, vedi FeedTiming). Tornando
    // sulla scheda non si ricarica se il feed scaricato è ancora l'ultimo pubblicato.
    val inPreview = LocalInBackPreview.current
    LaunchedEffect(showStops, inPreview) {
        // Il livello fermate è statico: niente download dei mezzi finché è attivo.
        if (inPreview || showStops) return@LaunchedEffect
        while (true) {
            val current = vm.vehicles.value
            val wait = if (current is Load.Ready) TransitViewModel.liveDelayMs(current.feedTimestamp) else 0
            if (wait > 0) kotlinx.coroutines.delay(wait)
            vm.refreshVehicles().join()
            // In navigazione anche le previsioni live delle sue corse (colore dei tracciati).
            if (vm.navigation.state.value.active != null) vm.navigation.refreshLive()
            // Mai scaricato con successo: niente tentativi a raffica.
            if (vm.vehicles.value !is Load.Ready) kotlinx.coroutines.delay(10_000)
        }
    }
    val linePatterns by vm.mapLinePatterns.collectAsStateWithLifecycle()
    val barInset = LocalBottomBarInset.current
    val vehicles = (state as? Load.Ready)?.value.orEmpty()
    val shown = if (navJourney != null) vehicles.filter { it.routeId in navRoutes }
    else if (filter.isBlank()) vehicles
    else vehicles.filter {
        it.routeLabel.equals(filter.trim(), ignoreCase = true) &&
            // Con una direzione scelta i mezzi dell'altra non si vedono (senza direzione nel feed restano).
            (lineChoice == null || it.directionId == null || it.directionId == lineChoice.directionId)
    }
    // Fermate: con una direzione scelta solo quelle del suo percorso.
    val choicePattern = lineChoice?.let { c -> linePatterns.firstOrNull { it.directionId == c.directionId } }
    // Fermate del percorso scelto: la variante aperta nella pagina della linea, o il percorso tipico.
    val choiceStops = lineChoice?.stopIds ?: choicePattern?.stopIds
    val shownStopIds = choiceStops?.toSet() ?: stopIds
    // Con una direzione scelta le fermate si numerano nell'ordine del percorso (1 = capolinea di partenza).
    val stopOrder = remember(choiceStops) {
        choiceStops?.let { ids ->
            buildMap { ids.forEachIndexed { i, id -> putIfAbsent(id, i + 1) } }
        }
    }
    // Le fermate si vedono sempre sulla mappa; l'elenco esiste solo per i bus.
    val mapVisible = showStops || showMap || navJourney != null
    Column(Modifier.fillMaxSize()) {
        if (navJourney != null) {
            val navScope = rememberCoroutineScope()
            var navRefreshing by remember { mutableStateOf(false) }
            NavMapHeader(
                navJourney,
                refreshing = navRefreshing,
                onRefresh = {
                    navScope.launch {
                        navRefreshing = true
                        try {
                            vm.refreshVehicles(manual = true).join()
                            vm.navigation.refreshLive()
                        } finally {
                            navRefreshing = false
                        }
                    }
                },
                onStop = vm.navigation::stopNavigation,
            )
        } else {
        // Pillola a due posizioni, bus (live) / fermate (statiche): stesso aspetto e comportamento
        // della barra in basso e di "Preferiti / Vicine" (tocco o trascinamento dell'indicatore).
        // La mappa sotto è una sola: cambia solo il livello mostrato, niente scorrimento laterale.
        PillSwitch(
            labels = listOf("Bus", "Fermate", "Cotral"),
            selected = layer,
            onSelect = { showStopsChoice = it >= 1; showCotralChoice = it == 2 },
            position = rememberTabPosition(layer),
            modifier = Modifier.padding(top = 12.dp),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
        ) {
            OutlinedTextField(
                value = filter,
                onValueChange = { filter = it },
                label = { Text("Filtra per linea") },
                singleLine = true,
                shape = CardCorner,
                modifier = Modifier.weight(1f),
            )
            if (!showStops) {
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = { showMap = !showMap }) { Text(if (showMap) "Lista" else "Mappa") }
                val refreshing by vm.refreshing.collectAsStateWithLifecycle()
                RefreshButton(TransitViewModel.REFRESH_VEHICLES in refreshing) { vm.refreshVehicles(manual = true) }
            }
        }
        }
        if (mapVisible) {
            val openLine = LocalOpenLineFromMap.current
            if (navJourney == null) {
            // Riga di stato sopra la mappa. La mappa è sempre presente (anche a feed vuoto) e resta
            // la stessa quando si passa da bus a fermate: cambia solo il livello mostrato.
            val updatedAt = (state as? Load.Ready)?.fetchedAt?.let { HHMM.format(Instant.ofEpochMilli(it)) }
            val total = shownStopIds?.size ?: mapStops.size
            val direction = lineChoice?.headsign?.let { "Direzione → $it · " }.orEmpty() +
                if (lineChoice?.stopIds != null) "variante · " else ""
            val status = direction + when {
                showStops && mapStops.isEmpty() -> "Carico le fermate…"
                showStops -> "$total fermate" + (if (filter.isBlank()) (if (showCotral) " Cotral" else "") else " della linea ${filter.trim()}") +
                    // Le fermate numerate di un percorso non si raggruppano mai.
                    if (stopOrder != null && navJourney == null) " in ordine di percorso" else " · tocca un gruppo per ingrandire"
                state is Load.Failed -> "Posizioni dei mezzi non disponibili"
                state !is Load.Ready -> "Carico i mezzi…"
                vehicles.isEmpty() -> "Nessun mezzo in servizio" + (updatedAt?.let { " · aggiornato alle $it" } ?: "")
                else -> "${shown.size} mezzi" + (updatedAt?.let { " · aggiornato alle $it" } ?: "")
            }
            // Linea valida nel filtro: si può aprire l'elenco delle sue fermate.
            val lineLabel = filter.trim().takeIf { it.isNotEmpty() && (lineShapes.isNotEmpty() || !stopIds.isNullOrEmpty()) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    status,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (!showStops && state is Load.Failed) MaterialTheme.colorScheme.error else Color.Unspecified,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).weight(1f),
                )
                if (lineLabel != null) {
                    TextButton(
                        // Sempre prima la scelta della direzione (popup sopra la mappa), anche se sulla
                        // mappa ne è evidenziata una; si apre diretta solo una linea con una direzione sola.
                        onClick = { openLine(lineLabel, null, null) },
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        modifier = Modifier.height(32.dp),
                    ) { Text("Fermate →", style = MaterialTheme.typography.labelLarge) }
                }
            }
            // Scelta della direzione direttamente sulla mappa (linea filtrata con più direzioni).
            if (lineLabel != null && linePatterns.size > 1) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                ) {
                    FilterChip(
                        selected = lineChoice == null,
                        onClick = { memory.mapLineChoice = null },
                        label = { Text("Entrambe") },
                    )
                    linePatterns.forEach { p ->
                        FilterChip(
                            selected = lineChoice?.directionId == p.directionId,
                            onClick = { memory.mapLineChoice = MapLineChoice(lineLabel, p.directionId, p.headsign) },
                            label = { Text("→ " + (p.headsign ?: "Direzione ${p.directionId}"), maxLines = 1) },
                        )
                    }
                }
            }
            }
            // La mappa si ferma sopra la barra flottante (angoli arrotondati anche in basso): dentro,
            // logo, schede e inquadrature non devono più lasciare spazio alla barra.
            CompositionLocalProvider(LocalBottomBarInset provides 0.dp) {
            Box(Modifier.fillMaxSize()) {
            VehicleMap(
                vehicles = if (showStops) emptyList() else shown,
                showStops = showStops,
                stops = mapStops,
                visibleStopIds = shownStopIds,
                stopOrder = if (navJourney != null) null else stopOrder,
                lineShapes = if (navJourney != null) emptyList() else lineShapes,
                highlightDirection = lineChoice?.directionId,
                navigation = navMap,
                describePoint = vm.navigation::describePoint,
                onOpenStop = openStop,
                loadRoutes = vm::routesForStop,
                onOpenLine = { v -> openLine(v.routeLabel, v.routeId, v.directionId) },
                termini = vm.termini.collectAsStateWithLifecycle().value,
                nearStopIds = nearStopIds,
                // Stessi margini laterali dei riquadri della Home; in basso si ferma sopra la barra.
                modifier = Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, bottom = barInset + 8.dp),
            )
            // In navigazione il riepilogo del percorso è un fumetto sottile sopra la mappa, appena
            // sotto il titolo (a destra resta spazio per il tasto della posizione).
            if (navJourney != null) {
                NavMapBubble(
                    navJourney, navState.live, shown.size,
                    modifier = Modifier.align(Alignment.TopStart).padding(start = 34.dp, top = 12.dp, end = 84.dp),
                )
            }
            }
            }
        } else {
            LoadContent(state, empty = "Nessun mezzo in servizio") {
                val updatedAt = (state as? Load.Ready)?.fetchedAt?.let { HHMM.format(Instant.ofEpochMilli(it)) }
                Text(
                    "${shown.size} mezzi" + (updatedAt?.let { " · aggiornato alle $it" } ?: ""),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                LazyColumn(
                    Modifier.padding(horizontal = 16.dp),
                    state = memory.list("vehicles"),
                    contentPadding = PaddingValues(bottom = LocalBottomBarInset.current),
                ) {
                    items(shown, key = { it.vehicleId }) { VehicleRow(it) }
                }
            }
        }
    }
}

/** Sopra la mappa durante una navigazione: riepilogo del percorso e tasto per terminarla. */
@Composable
private fun NavMapHeader(j: JourneyView, refreshing: Boolean, onRefresh: () -> Unit, onStop: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
    ) {
        Text(
            "Verso ${j.destination.name}",
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        // Mezzi e orari live della navigazione subito, senza aspettare il prossimo aggiornamento.
        if (j.rides > 0) {
            RefreshButton(refreshing, onClick = onRefresh)
            Spacer(Modifier.width(8.dp))
        }
        StopNavigationPill(onClick = onStop, label = "Termina")
    }
}

/**
 * Fumetto sottile sopra la mappa durante una navigazione, appena sotto il titolo: arrivo previsto
 * (con il ritardo live dell'ultimo mezzo, se noto), linee del percorso e quanti loro mezzi si vedono
 * dal vivo, su una riga. La punta in alto lo lega al titolo; niente ombra.
 */
@Composable
private fun NavMapBubble(j: JourneyView, live: Map<String, Long>, vehicleCount: Int, modifier: Modifier = Modifier) {
    val lastRide = j.legs.lastOrNull { it is LegView.Ride } as LegView.Ride?
    val arrival = j.arrival + (lastRide?.let { r -> live["${r.tripId}|${r.to.id}"]?.minus(r.arrival) } ?: 0L)
    val lines = j.legs.filterIsInstance<LegView.Ride>().joinToString(" › ") { it.label }
    val bubbleColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val liveText = "$vehicleCount mezzi live".takeIf { lines.isNotEmpty() && vehicleCount > 0 }
    Column(modifier) {
        // Punta del fumetto, verso il titolo.
        androidx.compose.foundation.Canvas(Modifier.padding(start = 16.dp).size(width = 12.dp, height = 6.dp)) {
            val path = androidx.compose.ui.graphics.Path().apply {
                moveTo(0f, size.height)
                lineTo(size.width * 0.3f, 0f)
                lineTo(size.width, size.height)
                close()
            }
            drawPath(path, bubbleColor)
        }
        Surface(shape = RoundedCornerShape(12.dp), color = bubbleColor) {
            Text(
                androidx.compose.ui.text.buildAnnotatedString {
                    withStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)) {
                        append("Arrivo ${HHMM.format(Instant.ofEpochSecond(arrival))}")
                    }
                    append(" · ${lines.ifEmpty { "A piedi" }}")
                    // Solo se ce ne sono (la metro non ne ha).
                    if (liveText != null) {
                        withStyle(androidx.compose.ui.text.SpanStyle(color = LiveTheme.colors.live)) { append(" · $liveText") }
                    }
                },
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

/** Grigio dei tratti su linee senza tracciamento live. */
private const val UNTRACKED_ARGB = 0xFF8A8F98.toInt()

/**
 * Percorso della navigazione per la mappa: tratti e paline con il loro ruolo. Colore dei tratti in
 * mezzo: metro con il colore della sua linea (A arancione, B blu, C verde scuro), altrimenti verde se
 * la corsa è seguita dal vivo e grigio se no. Discesa e salita successiva alla stessa palina (o a
 * pochi passi) diventano un solo punto "Cambia", così le scritte non si sovrappongono.
 */
private fun JourneyView.toMapData(liveTrips: Set<String>, liveArgb: Int): NavMapData {
    fun colorOf(r: LegView.Ride) = metroColor(r.label) ?: if (r.tripId in liveTrips) liveArgb else UNTRACKED_ARGB
    val lines = legs.map { leg ->
        when (leg) {
            is LegView.Walk -> NavLine(leg.lat, leg.lon, walk = true)
            is LegView.Ride -> NavLine(leg.lat, leg.lon, walk = false, color = colorOf(leg))
        }
    }
    val rides = legs.filterIsInstance<LegView.Ride>()
    val points = buildList {
        add(NavPoint(origin.lat, origin.lon, "Partenza", NavPointKind.START))
        rides.forEachIndexed { i, r ->
            val prev = rides.getOrNull(i - 1)
            val merged = prev != null &&
                com.example.bustrack.gtfs.distanceMeters(prev.to.lat, prev.to.lon, r.from.lat, r.from.lon) < 60
            if (merged) removeAt(lastIndex) // la discesa precedente diventa il cambio
            val label = when {
                i == 0 -> "Sali: ${r.label}\n${r.from.name}"
                merged -> "Cambia: ${prev!!.label} › ${r.label}\n${r.from.name}"
                else -> "Cambia: ${r.label}\n${r.from.name}"
            }
            add(NavPoint(r.from.lat, r.from.lon, label, if (i == 0) NavPointKind.BOARD else NavPointKind.TRANSFER, colorOf(r)))
            add(NavPoint(r.to.lat, r.to.lon, "Scendi: ${r.label}\n${r.to.name}", NavPointKind.ALIGHT, colorOf(r)))
        }
        add(NavPoint(destination.lat, destination.lon, "Arrivo", NavPointKind.END))
    }
    return NavMapData(key, lines, points)
}

@Composable
private fun VehicleRow(v: VehiclePosition) {
    AppListItem(
        leadingContent = { RouteBadge(v.routeLabel, live = true) },
        supportingContent = {
            Text(
                listOfNotNull(
                    v.currentStopName?.let { "presso $it" },
                    "%.5f, %.5f".format(v.lat, v.lon),
                    v.timestamp?.let { "agg. " + HHMM.format(Instant.ofEpochSecond(it)) },
                ).joinToString(" · "),
                maxLines = 2,
            )
        },
    ) { Text(v.headsign?.let { "→ $it" } ?: "Mezzo ${v.label ?: v.vehicleId}", maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

@Composable
private fun AlertsScreen(vm: TransitViewModel) {
    val state by vm.alerts.collectAsStateWithLifecycle()
    // Finché la scheda è visibile si riscarica appena la centrale pubblica i nuovi avvisi
    // (ogni 5 minuti esatti, vedi FeedTiming).
    val inPreview = LocalInBackPreview.current
    LaunchedEffect(inPreview) {
        if (inPreview) return@LaunchedEffect
        while (true) {
            val current = vm.alerts.value
            val wait = if (current !is Load.Ready) 0 else current.feedTimestamp?.let {
                com.example.bustrack.gtfs.nextFeedDelayMs(
                    it, System.currentTimeMillis(),
                    periodS = com.example.bustrack.gtfs.FeedTiming.ALERTS_PERIOD_S,
                    lagMs = com.example.bustrack.gtfs.FeedTiming.ALERTS_LAG_MS,
                )
            } ?: 60_000
            if (wait > 0) kotlinx.coroutines.delay(wait)
            vm.refreshAlerts().join()
            if (vm.alerts.value !is Load.Ready) kotlinx.coroutines.delay(30_000)
        }
    }
    Column(Modifier.fillMaxSize().padding(start = 16.dp, top = 16.dp, end = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Avvisi attivi", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            val refreshing by vm.refreshing.collectAsStateWithLifecycle()
            RefreshButton(TransitViewModel.REFRESH_ALERTS in refreshing) { vm.refreshAlerts(manual = true) }
        }
        val favorites by vm.favorites.collectAsStateWithLifecycle()
        // Ricerca per linea: si vedono solo gli avvisi di quella linea (o, da 3 caratteri, col testo cercato).
        val memory = LocalScrollMemory.current
        var query by memory::alertsQuery
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Cerca una linea") },
            singleLine = true,
            shape = CardCorner,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp),
        )
        LoadContent(state, empty = "Nessun avviso attivo") { alerts ->
            val q = query.trim()
            val found = if (q.isEmpty()) alerts else alerts.filter { it.matchesSearch(q) }
            // In cima gli avvisi che riguardano linee o fermate preferite (solo senza ricerca).
            val favLabels = favorites.lines.mapTo(HashSet()) { it.route.label }
            val favStops = favorites.stops.mapTo(HashSet()) { it.id }
            val (mine, others) = if (q.isEmpty()) found.partition { it.concerns(favLabels, favStops) } else emptyList<ServiceAlert>() to found
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                // Ogni ricerca riparte dall'alto.
                state = memory.list(if (q.isEmpty()) "alerts" else "alerts-search"),
                contentPadding = PaddingValues(bottom = LocalBottomBarInset.current),
            ) {
                if (q.isNotEmpty()) {
                    item(key = "search-result") {
                        val isLine = found.any { a -> a.routeLabels.any { it.equals(q, ignoreCase = true) } } ||
                            q.length < 3
                        Text(
                            when {
                                found.isEmpty() && isLine -> "Nessun avviso attivo per la linea $q"
                                found.isEmpty() -> "Nessun avviso attivo per \"$q\""
                                isLine -> (if (found.size == 1) "1 avviso" else "${found.size} avvisi") + " per la linea $q"
                                else -> (if (found.size == 1) "1 avviso" else "${found.size} avvisi") + " con \"$q\""
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (mine.isNotEmpty()) {
                    item(key = "title-mine") { SectionTitle("Per i tuoi preferiti") }
                    items(mine, key = { "mine-" + it.id }) { AlertCard(it) }
                    if (others.isNotEmpty()) item(key = "title-others") { SectionTitle("Tutti gli altri") }
                }
                items(others, key = { it.id }) { AlertCard(it) }
            }
        }
    }
}

/**
 * Riquadro "⚠ N avvisi" nelle pagine di linea e fermata, come voci in cima all'elenco della pagina:
 * chiuso mostra il conteggio e il primo titolo; aperto, gli avvisi seguono come voci dello stesso
 * elenco, che scorre fino in fondo allo schermo insieme ad arrivi o fermate. Niente se non ci sono avvisi.
 */
internal fun LazyListScope.alertsBanner(alerts: List<ServiceAlert>, what: String, open: Boolean, onToggle: () -> Unit) {
    if (alerts.isEmpty()) return
    item(key = "alerts-banner") {
        Card(
            Modifier.fillMaxWidth().padding(top = 8.dp).clickable(onClick = onToggle),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            ),
        ) {
            Column(Modifier.padding(12.dp)) {
                Text(
                    "⚠ " + (if (alerts.size == 1) "1 avviso" else "${alerts.size} avvisi") + " per $what" +
                        if (open) " · tocca per chiudere" else " · tocca per leggere",
                    style = MaterialTheme.typography.labelLarge,
                )
                if (!open) {
                    Text(
                        alerts.first().header,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
    if (open) {
        items(alerts, key = { "alert-" + it.id }) { Box(Modifier.padding(top = 8.dp)) { AlertCard(it) } }
    }
}

/** Stato aperto/chiuso del riquadro avvisi, ricordato finché gli avvisi restano gli stessi. */
@Composable
internal fun rememberAlertsOpen(alerts: List<ServiceAlert>) = rememberSaveable(alerts.map { it.id }) { mutableStateOf(false) }

@Composable
internal fun AlertCard(a: ServiceAlert) {
    var expanded by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().clickable { expanded = !expanded }) {
        Column(Modifier.padding(12.dp)) {
            if (a.routeLabels.isNotEmpty()) {
                // Tutte le linee su una riga (niente più numeri spezzati a capo): se non ci stanno la
                // riga scorre da sola, e col dito si scorre (e si lancia) liberamente.
                AutoScrollRow {
                    a.routeLabels.forEach { AssistChip(onClick = {}, label = { Text(it, maxLines = 1, softWrap = false) }) }
                }
            }
            Text(a.header, style = MaterialTheme.typography.titleSmall)
            // Giorni di validità (es. avvisi Trenitalia su una notte o un periodo di lavori).
            val validity = remember(a) { a.validityLabel(System.currentTimeMillis() / 1000) }
            validity?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            a.description?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            // Avvisi Trenitalia: il dettaglio (di solito un PDF) si apre nel browser.
            if (expanded && a.url != null) {
                val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
                TextButton(
                    onClick = { runCatching { uriHandler.openUri(a.url) } },
                    contentPadding = PaddingValues(0.dp),
                ) { Text("Dettagli su trenitalia.com") }
            }
        }
    }
}

/** Velocità dello scorrimento automatico di [AutoScrollRow] (dp al secondo) e pausa alle estremità. */
private const val AUTO_SCROLL_DP_PER_S = 40f
private const val AUTO_SCROLL_PAUSE_MS = 1_500L

/**
 * Riga che scorre da sola avanti e indietro quando il contenuto è più largo dello spazio (lenta,
 * con una pausa a ogni estremità). Toccandola lo scorrimento automatico si ferma e la si scorre col
 * dito, anche con un lancio; riparte da dove la si lascia dopo una pausa.
 */
@Composable
private fun AutoScrollRow(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val state = rememberScrollState()
    val density = androidx.compose.ui.platform.LocalDensity.current
    // Scorrimento in corso per mano dell'utente (trascinamento o lancio), non del ciclo automatico.
    var auto by remember { mutableStateOf(false) }
    val userScrolling = state.isScrollInProgress && !auto
    LaunchedEffect(state.maxValue, userScrolling) {
        if (state.maxValue <= 0 || userScrolling) return@LaunchedEffect
        val pxPerMs = with(density) { AUTO_SCROLL_DP_PER_S.dp.toPx() } / 1000f
        suspend fun glide(to: Int) {
            val distance = kotlin.math.abs(to - state.value)
            if (distance == 0) return
            auto = true
            try {
                state.animateScrollTo(
                    to,
                    androidx.compose.animation.core.tween(
                        durationMillis = (distance / pxPerMs).toInt(),
                        easing = androidx.compose.animation.core.LinearEasing,
                    ),
                )
            } finally {
                auto = false
            }
        }
        kotlinx.coroutines.delay(AUTO_SCROLL_PAUSE_MS)
        // Prima verso il lato più lontano, poi avanti e indietro.
        var toEnd = state.value < state.maxValue / 2
        while (true) {
            glide(if (toEnd) state.maxValue else 0)
            kotlinx.coroutines.delay(AUTO_SCROLL_PAUSE_MS)
            toEnd = !toEnd
        }
    }
    // Sfumatura ai bordi, solo dal lato dove la riga continua (le etichette non finiscono tagliate di netto).
    val fadePx = with(density) { AUTO_SCROLL_FADE.toPx() }
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val left = if (state.value > 0) fadePx else 0f
                val right = if (state.value < state.maxValue) fadePx else 0f
                if (left == 0f && right == 0f) return@drawWithContent
                val w = size.width
                drawRect(
                    brush = androidx.compose.ui.graphics.Brush.horizontalGradient(
                        0f to Color.Transparent.takeIf { left > 0f }.let { it ?: Color.Black },
                        (left / w) to Color.Black,
                        (1f - right / w) to Color.Black,
                        1f to Color.Transparent.takeIf { right > 0f }.let { it ?: Color.Black },
                    ),
                    blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
                )
            }
            .horizontalScroll(state),
        content = content,
    )
}

/** Larghezza della sfumatura ai bordi di [AutoScrollRow]. */
private val AUTO_SCROLL_FADE = 24.dp

/** Preferiti nella schermata iniziale (mostrati quando la ricerca è vuota). */
private fun LazyListScope.favoritesSection(favorites: FavoritesState, vm: TransitViewModel, reorder: ReorderState) {
    if (!favorites.loaded) return
    if (favorites.lines.isEmpty() && favorites.stops.isEmpty()) {
        item {
            Text(
                "Nessun preferito. Apri una linea o una fermata e tocca ☆ in alto per ritrovarla qui.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = ListItemInset, end = ListItemInset, top = 24.dp),
            )
        }
        return
    }
    if (favorites.lines.isNotEmpty()) {
        item { SectionTitle("Linee preferite", alignToListItems = true) }
        // Tenendo premuto e trascinando si cambia l'ordine (linee tra loro, fermate tra loro).
        val lineKeys = favorites.lines.map { "fav-line-${it.route.id}-${it.pattern.directionId}" }
        items(favorites.lines, key = { "fav-line-${it.route.id}-${it.pattern.directionId}" }) { fav ->
            val key = "fav-line-${fav.route.id}-${fav.pattern.directionId}"
            AppListItem(
                leadingContent = { RouteBadge(fav.route.label) },
                supportingContent = fav.pattern.fromStopName?.let { from -> { Text("da $from") } },
                modifier = Modifier
                    .then(if (reorder.draggingKey == key) Modifier else Modifier.animateItem())
                    .reorderable(reorder, key, lineKeys, vm::moveFavoriteLine)
                    .clickable { vm.openFavoriteLine(fav) },
            ) { Text("→ ${fav.pattern.headsign ?: "Direzione ${fav.pattern.directionId}"}") }
        }
    }
    if (favorites.stops.isNotEmpty()) {
        item { SectionTitle("Fermate preferite", alignToListItems = true) }
        val stopKeys = favorites.stops.map { "fav-stop-" + it.id }
        items(favorites.stops, key = { "fav-stop-" + it.id }) { stop ->
            val key = "fav-stop-" + stop.id
            AppListItem(
                supportingContent = { Text(stop.kindLabel) },
                modifier = Modifier
                    .then(if (reorder.draggingKey == key) Modifier else Modifier.animateItem())
                    .reorderable(reorder, key, stopKeys, vm::moveFavoriteStop)
                    .clickable { vm.selectStop(stop) },
            ) { Text(stop.name) }
        }
    }
}

/** Riquadro "È disponibile una nuova versione" in cima alla Home, con "Scarica" e "Più tardi". */
@Composable
private fun UpdateBanner(version: String, onDownload: () -> Unit, onLater: () -> Unit) {
    Surface(
        shape = CardCorner,
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 10.dp, bottom = 4.dp),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
            Text(
                "È disponibile Bus Track $version",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                "Scaricala da GitHub: si installa sopra questa, preferiti e impostazioni restano.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onLater) { Text("Più tardi") }
                TextButton(onClick = onDownload) { Text("Scarica") }
            }
        }
    }
}

/** Chiave (preferenze "ui") dell'ultima vista scelta nella Home: true = fermate vicine. */
private const val PREF_HOME_SHOW_NEARBY = "home_show_nearby"

/** Scelta di quando essere avvisati per un passaggio: solo le soglie non ancora raggiunte. */
@Composable
private fun WatchDialog(arrival: Arrival, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    val minutes = ((arrival.time - System.currentTimeMillis() / 1000) / 60).coerceAtLeast(0)
    // Soglie scelte nelle impostazioni, solo quelle non ancora raggiunte.
    val thresholds by com.example.bustrack.settings.AppSettings.get(LocalContext.current).watchThresholds.collectAsStateWithLifecycle()
    val options = thresholds.filter { it < minutes }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Avvisami per il ${arrival.routeLabel}" + (arrival.headsign?.let { " → $it" } ?: "")) },
        text = {
            Column {
                if (options.isEmpty()) {
                    Text("Arriva tra $minutes min: è già vicino.")
                } else {
                    Text(
                        "Ti avviso con una notifica quando manca il tempo scelto, anche ad app chiusa. " +
                            if (arrival.isRealtime) "Il bus è tracciato live." else "Per ora c'è solo l'orario programmato: " +
                                "appena il bus sarà tracciato live userò i suoi dati.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                    options.forEach { m ->
                        TextButton(onClick = { onPick(m) }) {
                            Text(if (m == 1) "Quando manca 1 minuto" else "Quando mancano $m minuti")
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annulla") } },
    )
}

/**
 * Riquadri che arrivano fino in fondo allo schermo (sotto la barra flottante): "Preferiti" e
 * "Vicine" nella Home e la mappa. Angoli della CardCorner (28 dp) solo in alto.
 */
internal val PanelShape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

/** Distanza dei riquadri Preferiti/Vicine dalla barra di ricerca e dal fondo dello schermo. */
private val HomePanelGap = 12.dp

/** Fermate vicine nella schermata iniziale (mostrate quando la ricerca è vuota). */
private fun LazyListScope.nearbySection(
    state: NearbyState,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onAskPermission: () -> Unit,
    /** Apre una pagina delle impostazioni di sistema (azione di [Settings]). */
    onOpenSettings: (String) -> Unit,
    onOpenStop: (Stop) -> Unit,
) {
    val status = when (state) {
        NearbyState.Idle, NearbyState.Locating -> "Cerco la tua posizione…"
        NearbyState.NoPermission -> "Per vedere le fermate vicine serve l'accesso alla posizione."
        NearbyState.LocationOff -> "La localizzazione del telefono è spenta."
        NearbyState.NoFix -> "Posizione non disponibile: riprova tra poco."
        is NearbyState.Ready -> com.example.bustrack.settings.AppSettings.formatDistance(state.radiusM).let { r ->
            when (state.stops.size) {
                0 -> "Nessuna fermata entro $r"
                1 -> "1 fermata entro $r"
                else -> "${state.stops.size} fermate entro $r"
            }
        } + " · posizione delle " + HHMM.format(Instant.ofEpochMilli(state.fetchedAt)) +
            (state.accuracy?.let { " (±$it m)" } ?: "")
    }
    item(key = "nearby-status") {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = ListItemInset, top = 8.dp)) {
            Text(
                status,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (state !is NearbyState.NoPermission && state !is NearbyState.LocationOff) {
                RefreshButton(refreshing, round = false, onClick = onRefresh)
            }
        }
    }
    when (state) {
        NearbyState.Idle, NearbyState.Locating -> item(key = "nearby-loading") { Loading() }
        NearbyState.NoPermission -> item(key = "nearby-permission") {
            Row {
                Button(onClick = onAskPermission) { Text("Consenti") }
                Spacer(Modifier.width(8.dp))
                // Dopo due rifiuti Android non mostra più la richiesta: resta solo l'impostazione dell'app.
                TextButton(onClick = { onOpenSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }) {
                    Text("Impostazioni app")
                }
            }
        }
        NearbyState.LocationOff -> item(key = "nearby-off") {
            Button(onClick = { onOpenSettings(Settings.ACTION_LOCATION_SOURCE_SETTINGS) }) { Text("Attiva la localizzazione") }
        }
        NearbyState.NoFix -> Unit
        is NearbyState.Ready -> items(state.stops, key = { "nearby-" + it.stop.id }) { near ->
            AppListItem(
                supportingContent = {
                    Text(
                        near.stop.kindLabel +
                            near.routes.takeIf { it.isNotEmpty() }?.let { r -> " · Linee: " + r.joinToString(" · ") { it.label } }.orEmpty(),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                trailingContent = { Text("${near.meters} m", style = MaterialTheme.typography.labelLarge) },
                modifier = Modifier.clickable { onOpenStop(near.stop) },
            ) { Text(near.stop.name) }
        }
    }
}

/** Stella per aggiungere/togliere dai preferiti: piena e dorata se già preferito. */
@Composable
internal fun FavoriteButton(isFavorite: Boolean, onClick: () -> Unit) {
    val gold = if (androidx.compose.foundation.isSystemInDarkTheme()) Color(0xFFFFC94D) else Color(0xFFB67D00)
    RoundButton(onClick = onClick) {
        Icon(
            painterResource(if (isFavorite) R.drawable.ic_star else R.drawable.ic_star_border),
            contentDescription = if (isFavorite) "Rimuovi dai preferiti" else "Aggiungi ai preferiti",
            tint = if (isFavorite) gold else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Tasto tondo con un'icona da risorsa (mappa della linea, orari...). */
@Composable
internal fun RoundIconButton(icon: Int, contentDescription: String, onClick: () -> Unit) {
    RoundButton(onClick = onClick) {
        Icon(painterResource(icon), contentDescription, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Tasto "aggiorna" in alto a destra: durante l'aggiornamento mostra una rotellina. */
@Composable
internal fun RefreshButton(refreshing: Boolean, round: Boolean = true, onClick: () -> Unit) {
    val content = @Composable {
        if (refreshing) {
            Spinner(Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            Icon(painterResource(R.drawable.ic_refresh), contentDescription = "Aggiorna", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    // Tondo come gli altri tasti; semplice dentro gli elenchi (es. fermate vicine).
    if (round) RoundButton(onClick = onClick, enabled = !refreshing) { content() }
    else IconButton(onClick = onClick, enabled = !refreshing) { content() }
}

@Composable
internal fun SectionTitle(text: String, alignToListItems: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        // Sopra un elenco di righe: allineato al loro contenuto (badge della linea o inizio del nome),
        // che parte dopo i 16 dp di margine interno delle righe.
        modifier = Modifier.padding(start = if (alignToListItems) ListItemInset else 0.dp, top = 16.dp, bottom = 4.dp),
    )
}

/**
 * Riga del tabellone di una stazione FL: linea, destinazione, orario di partenza (programmato, e
 * previsto se in ritardo), numero del treno e binario. Verde = ritardo da ViaggiaTreno.
 */
@Composable
private fun TrainDepartureRow(a: Arrival, onClick: () -> Unit) {
    val now = System.currentTimeMillis() / 1000
    val minutes = ((a.time - now) / 60).coerceAtLeast(0)
    val scheduled = a.time - (a.delaySeconds ?: 0)
    AppListItem(
        modifier = Modifier.clickable(onClick = onClick),
        leadingContent = { RouteBadge(a.routeLabel, live = a.isRealtime) },
        supportingContent = {
            // Orario programmato e numero del treno; lo stato solo se c'è il dato live (il grigio
            // indica già l'orario programmato), così la riga sta su una linea.
            val delay = a.delaySeconds
            val status = when {
                a.cancelled -> " · soppresso"
                !a.isRealtime -> ""
                delay == null || delay < 60 -> " · in orario"
                else -> " · +${delay / 60} min"
            }
            Text(
                HHMM.format(Instant.ofEpochSecond(scheduled)) + " · Treno ${a.trainNumber}" + status,
                color = when {
                    a.cancelled -> MaterialTheme.colorScheme.error
                    a.isRealtime -> LiveTheme.colors.live
                    else -> Color.Unspecified
                },
            )
        },
        trailingContent = {
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    if (minutes == 0L) "ora" else "$minutes'",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (a.isRealtime) FontWeight.Bold else FontWeight.Normal,
                    color = if (a.isRealtime) LiveTheme.colors.live else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                a.platform?.let {
                    Text("Bin. $it", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
    ) {
        Text(
            a.headsign ?: "—",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textDecoration = if (a.cancelled) androidx.compose.ui.text.style.TextDecoration.LineThrough else null,
        )
    }
}

/** Margine interno a sinistra delle righe (AppListItem): i titoli sopra le righe si allineano qui. */
internal val ListItemInset = 16.dp

@Composable
internal fun RouteBadge(label: String, live: Boolean = false) {
    // Verde = mezzo o previsione dal tracciamento live; colore del tema = dato statico.
    val background = if (live) LiveTheme.colors.live else MaterialTheme.colorScheme.primary
    val foreground = if (live) LiveTheme.colors.onLive else MaterialTheme.colorScheme.onPrimary
    Surface(color = background, shape = MaterialTheme.shapes.small) {
        Text(
            label,
            color = foreground,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun <T> LoadContent(state: Load<List<T>>, empty: String, content: @Composable (List<T>) -> Unit) {
    when (state) {
        Load.Idle, Load.Loading -> Loading()
        is Load.Failed -> ErrorText(state.message)
        is Load.Ready -> if (state.value.isEmpty()) Text(empty, Modifier.padding(16.dp)) else content(state.value)
    }
}

@Composable
private fun Loading() {
    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
        Spinner()
    }
}

/**
 * Rotellina di caricamento che gira solo quando è sullo schermo. Le schede e i pannelli nascosti
 * restano composti (trasparenti): una rotellina infinita lì obbligava l'app a disegnare ogni
 * fotogramma (~120 al secondo) anche da ferma. Fuori schermo resta un arco fermo.
 */
@Composable
internal fun Spinner(modifier: Modifier = Modifier, strokeWidth: androidx.compose.ui.unit.Dp? = null) {
    val width = strokeWidth ?: androidx.compose.material3.ProgressIndicatorDefaults.CircularStrokeWidth
    if (LocalTabOnScreen.current) {
        CircularProgressIndicator(modifier, strokeWidth = width)
    } else {
        CircularProgressIndicator(progress = { 0.25f }, modifier = modifier, strokeWidth = width)
    }
}

@Composable
private fun ErrorText(message: String) {
    Text(
        "Errore nel caricare i dati in tempo reale: $message",
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(16.dp),
    )
}
