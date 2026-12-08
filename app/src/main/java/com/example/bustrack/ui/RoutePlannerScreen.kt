package com.example.bustrack.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.ui.unit.IntSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.bustrack.gtfs.VehiclePosition
import com.example.bustrack.routing.Turn
import com.example.bustrack.routing.WalkInstruction
import com.example.bustrack.ui.theme.LiveTheme
import kotlinx.coroutines.delay
import java.util.Locale
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import com.example.bustrack.ui.theme.CardCorner
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Indici delle schede della barra in basso. */
object Tabs {
    const val HOME = 0
    const val MAP = 1
    const val ROUTE = 2
    const val ALERTS = 3
    val LABELS = listOf("Home", "Mappa", "Nav", "Avvisi")
}

/**
 * Pillola "Termina navigazione": alta come gli slider, stile delle pillole dell'app con accenti
 * rossi (icona di stop e testo nel colore d'errore del tema).
 */
@Composable
internal fun StopNavigationPill(onClick: () -> Unit, label: String = "Termina navigazione") {
    androidx.compose.material3.Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 8.dp,
        tonalElevation = 3.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
        modifier = Modifier.height(48.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 18.dp)) {
            Box(Modifier.size(12.dp).background(MaterialTheme.colorScheme.error, RoundedCornerShape(3.dp)))
            Spacer(Modifier.width(10.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** Altezza dei campi (come OutlinedTextField) e del tasto della partenza. */
private val FieldHeight = 56.dp
private val ButtonSize = 56.dp
private val RowGap = 8.dp

/**
 * Scheda "Nav": navigazione da A a B. In basso, sopra la barra delle schede, il campo dell'arrivo e
 * accanto un tasto: toccandolo il campo della partenza sale dal tasto e poi si apre in larghezza;
 * richiudendolo rientra nel tasto e la partenza torna la posizione attuale.
 * Nel riquadro sopra: i suggerimenti mentre si scrive, poi i percorsi trovati; toccandone uno parte
 * la navigazione, con l'elenco dei passi (strade, paline, mezzi, attese) aggiornato con i dati live.
 */
@Composable
fun RoutePlannerScreen(vm: TransitViewModel) {
    val nav = vm.navigation
    val state by nav.state.collectAsStateWithLifecycle()
    val memory = LocalScrollMemory.current
    var from by memory::routeFrom
    var to by memory::routeTo
    var fromOpen by memory::routeFromOpen
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    // Con la tastiera aperta i campi salgono sopra di lei (altrimenti stanno sopra la barra).
    val imeBottom = with(density) { WindowInsets.ime.getBottom(this).toDp() }
    val bottom = maxOf(LocalBottomBarInset.current, imeBottom + 8.dp)
    val onScreen = LocalTabOnScreen.current
    val inPreview = LocalInBackPreview.current
    val active = state.active

    // Grafo e orari si caricano appena si apre la scheda: la prima ricerca è poi immediata.
    LaunchedEffect(onScreen) {
        if (onScreen) {
            nav.prepareEngine()
            // Avvisi di servizio per i percorsi e Casa/Lavoro secondo la posizione attuale.
            vm.ensureAlerts()
            nav.refreshShortcuts()
            // Percorsi dalla posizione attuale calcolati da un po': si rifanno da dove si è adesso.
            nav.refreshIfStale()
        }
    }
    // Anche tornando all'app con la scheda già aperta (es. dopo essersi spostati col telefono in tasca).
    androidx.lifecycle.compose.LifecycleResumeEffect(onScreen) {
        if (onScreen) nav.refreshIfStale()
        onPauseOrDispose { }
    }
    val alerts = (vm.alerts.collectAsStateWithLifecycle().value as? Load.Ready)?.value.orEmpty()
    val shortcuts by nav.shortcuts.collectAsStateWithLifecycle()
    // Navigazione in corso e scheda visibile: orari live e posizioni dei mezzi a ogni nuovo feed.
    LaunchedEffect(active, onScreen, inPreview) {
        if (active == null || !onScreen || inPreview) return@LaunchedEffect
        while (true) {
            vm.refreshVehicles()
            val ts = nav.refreshLive()
            delay(TransitViewModel.liveDelayMs(ts))
        }
    }
    val vehicles = (vm.vehicles.collectAsStateWithLifecycle().value as? Load.Ready)?.value.orEmpty()

    var focused by remember { mutableStateOf<PlaceField?>(null) }
    val pickOnMap = LocalPickOnMap.current
    // Notifica della navigazione: il permesso si chiede la prima volta che se ne avvia una.
    val context = androidx.compose.ui.platform.LocalContext.current
    val notificationPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { }
    val options by nav.options.collectAsStateWithLifecycle()
    var optionsOpen by remember { mutableStateOf(false) }
    // Aggiornamento a mano dei dati live durante la navigazione.
    var liveRefreshing by remember { mutableStateOf(false) }
    val liveScope = rememberCoroutineScope()
    val time by nav.time.collectAsStateWithLifecycle()
    var timeOpen by remember { mutableStateOf(false) }
    val pick: (PlaceField, Place?) -> Unit = { field, place ->
        when {
            field == PlaceField.TO -> to = place?.name.orEmpty()
            place == null -> { from = ""; fromOpen = false }
            else -> from = place.name
        }
        focusManager.clearFocus()
        nav.choose(field, place)
    }

    // Il riquadro si ferma sopra i campi (anche sopra quello della partenza, quando è aperto); in
    // navigazione i campi spariscono e il riquadro scende fin sopra la barra.
    val panelBottom by animateDpAsState(
        when {
            active != null -> bottom + 8.dp
            fromOpen -> 12.dp + FieldHeight + RowGap + FieldHeight + bottom
            else -> 12.dp + FieldHeight + bottom
        },
        label = "panelBottom",
    )
    // Stessi margini e titolo della scheda Avvisi (senza barra di ricerca).
    Box(Modifier.fillMaxSize().padding(start = 16.dp, top = 16.dp, end = 16.dp)) {
        Column(Modifier.fillMaxSize()) {
            // Riga alta quanto gli slider: titolo a sinistra, "Termina navigazione" (solo durante una
            // navigazione) e a destra, dove nella Home c'è il tasto delle impostazioni, le preferenze.
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(48.dp)) {
                // In navigazione il titolo si accorcia: lascia spazio a "Termina navigazione".
                Text(if (active != null) "Nav" else "Navigazione", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (active != null) {
                    StopNavigationPill(onClick = nav::stopNavigation)
                    Spacer(Modifier.width(12.dp))
                }
                // Orario di partenza o di arrivo: a sinistra delle preferenze (non durante una navigazione).
                if (active == null) {
                    HeaderRoundButton(
                        open = timeOpen,
                        active = !time.isNow,
                        icon = painterResource(com.example.bustrack.R.drawable.ic_schedule),
                        description = "Orario di partenza o di arrivo",
                        onClick = { focusManager.clearFocus(); optionsOpen = false; timeOpen = !timeOpen },
                    )
                    Spacer(Modifier.width(HeaderButtonGap))
                }
                HeaderRoundButton(
                    open = optionsOpen,
                    active = options != com.example.bustrack.routing.PlanOptions(),
                    icon = rememberVectorPainter(TuneIcon),
                    description = "Preferenze sul percorso",
                    onClick = { focusManager.clearFocus(); timeOpen = false; optionsOpen = !optionsOpen },
                )
            }
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(bottom = panelBottom)
                    .clip(CardCorner)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), CardCorner),
            ) {
                val query = when (focused) {
                    PlaceField.FROM -> from
                    PlaceField.TO -> to
                    null -> ""
                }
                when {
                    active != null -> CompositionLocalProvider(LocalRouteAlerts provides alerts) {
                        val rerouting by nav.reroutingNow.collectAsStateWithLifecycle()
                        NavigationSteps(
                            active, state.live, vehicles, state.progress, state.reroute,
                            planB = state.planB, onUsePlanB = nav::usePlanB, onDismissPlanB = nav::dismissPlanB,
                            liveAt = state.liveAt,
                            refreshing = liveRefreshing,
                            onRefresh = {
                                liveScope.launch {
                                    liveRefreshing = true
                                    try {
                                        vm.refreshVehicles(manual = true).join()
                                        nav.refreshLive()
                                    } finally {
                                        liveRefreshing = false
                                    }
                                }
                            },
                            rerouting = rerouting,
                            onReroute = nav::rerouteNow,
                        )
                    }
                    focused != null ->
                        Suggestions(
                            field = focused!!,
                            places = if (state.suggestField == focused && query.trim().length >= 2) state.suggestions else emptyList(),
                            searching = state.searchingPlaces && query.trim().length >= 2,
                            showMyLocation = focused == PlaceField.FROM,
                            queryBlank = query.trim().length < 2,
                            // A campo vuoto Casa, Lavoro e Mappa stanno nel pannello che sale dal campo.
                            shortcuts = if (focused == PlaceField.TO && query.trim().length >= 2) shortcuts else emptyList(),
                            onPick = { place -> pick(focused!!, place) },
                            onPickOnMap = if (focused == PlaceField.TO && query.trim().length >= 2) {
                                { focusManager.clearFocus(); pickOnMap() }
                            } else null,
                        )
                    else -> CompositionLocalProvider(LocalRouteAlerts provides alerts) { PlanResults(
                        status = state.plan,
                        time = time,
                        hasDestination = state.destination != null,
                        shortcuts = shortcuts,
                        onPickShortcut = { place -> pick(PlaceField.TO, place) },
                        onReplan = nav::plan,
                        onStart = { j ->
                            focusManager.clearFocus()
                            nav.startNavigation(j)
                            if (context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                                android.content.pm.PackageManager.PERMISSION_GRANTED
                            ) {
                                notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                    ) }
                }
            }
        }
        // Campi in basso (nascosti durante la navigazione).
        AnimatedVisibility(
            visible = active == null,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = bottom),
        ) {
            DestinationAndOrigin(
                to = to,
                onToChange = { to = it; nav.query(PlaceField.TO, it) },
                from = from,
                onFromChange = { from = it; nav.query(PlaceField.FROM, it) },
                fromOpen = fromOpen,
                onToggleFrom = {
                    if (fromOpen) {
                        // Richiusa: partenza = posizione attuale.
                        pick(PlaceField.FROM, null)
                    } else {
                        fromOpen = true
                    }
                },
                onFromFocus = { f -> if (f) focused = PlaceField.FROM else if (focused == PlaceField.FROM) focused = null },
                onToFocus = { f -> if (f) focused = PlaceField.TO else if (focused == PlaceField.TO) focused = null },
            )
        }
        // Ricerche recenti: pannello che sale dal campo selezionato (vuoto), come quello che scende
        // dalla barra di ricerca della Home; toccando una voce la si sceglie.
        val recents by nav.recents.items.collectAsStateWithLifecycle()
        val trips by nav.frequent.top.collectAsStateWithLifecycle()
        val fieldText = when (focused) {
            PlaceField.FROM -> from
            PlaceField.TO -> to
            null -> ""
        }
        // Per la meta il pannello ha in cima anche i tasti Casa · Lavoro · Mappa (come nella Home),
        // quindi compare anche senza ricerche recenti.
        val panelField = focused
        NavRecentsPanel(
            visible = active == null && panelField != null && fieldText.isBlank() &&
                (recents.isNotEmpty() || panelField == PlaceField.TO) && !inPreview,
            items = recents,
            trips = if (panelField == PlaceField.TO) trips else emptyList(),
            onPickTrip = { trip ->
                to = trip.to.name
                if (trip.from != null) { from = trip.from.name; fromOpen = true } else { from = ""; fromOpen = false }
                focusManager.clearFocus()
                nav.useTrip(trip)
            },
            onRemoveTrip = nav.frequent::remove,
            shortcuts = if (panelField == PlaceField.TO) shortcuts else emptyList(),
            onPickOnMap = if (panelField == PlaceField.TO) {
                { focusManager.clearFocus(); pickOnMap() }
            } else null,
            onPick = { place -> pick(focused ?: PlaceField.TO, place) },
            onClear = nav.recents::clear,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = panelBottom - 4.dp),
        )
        // Preferenze e orario: nascono dal loro tasto in alto a destra (sopra a tutto il resto).
        RouteOptionsPanel(
            open = optionsOpen,
            options = options,
            onChange = nav::setOptions,
            onClose = { optionsOpen = false },
        )
        RouteTimePanel(
            open = timeOpen,
            time = time,
            onApply = { nav.setTime(it); timeOpen = false },
            onClose = { timeOpen = false },
        )
    }
}

/**
 * Tasto tondo in alto a destra della scheda (come quello delle impostazioni della Home): preferenze
 * sul percorso o orario. Aperto diventa una X; con una scelta attiva l'icona prende il colore del tema
 * (come prima per le sole preferenze).
 */
@Composable
private fun HeaderRoundButton(
    open: Boolean,
    active: Boolean,
    icon: androidx.compose.ui.graphics.painter.Painter,
    description: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.size(OptionsButtonSize),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 8.dp,
        tonalElevation = 3.dp,
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (open) {
                Icon(Icons.Rounded.Close, contentDescription = "Chiudi", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Icon(
                    icon,
                    contentDescription = description,
                    tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}

private val OptionsButtonSize = 48.dp
/** Spazio tra i tasti tondi in alto a destra. */
private val HeaderButtonGap = 12.dp

/**
 * Riquadro che nasce da un tasto tondo in alto a destra ([fromRight] = 0 il tasto più a destra, 1
 * quello alla sua sinistra), con la stessa animazione del campo della partenza: la forma prima
 * scende sotto il tasto e poi si apre in larghezza e in altezza fino a diventare il riquadro; chiudendo
 * fa il contrario. Tocco fuori o gesto indietro: [onClose].
 */
@Composable
private fun HeaderPanel(
    open: Boolean,
    fromRight: Int,
    onClose: () -> Unit,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val drop = remember { Animatable(0f) }
    val grow = remember { Animatable(0f) }
    val spec = spring<Float>(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)
    LaunchedEffect(open) {
        if (open) {
            drop.animateTo(1f, spec)
            grow.animateTo(1f, spec)
        } else {
            grow.animateTo(0f, spec)
            drop.animateTo(0f, spec)
        }
    }
    androidx.activity.compose.BackHandler(enabled = open, onBack = onClose)
    if (drop.value <= 0f && grow.value <= 0f) return
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val fullW = constraints.maxWidth.toFloat()
        val buttonPx = with(density) { OptionsButtonSize.toPx() }
        val buttonGapPx = with(density) { HeaderButtonGap.toPx() }
        val gapPx = with(density) { RowGap.toPx() }
        var contentH by remember { mutableStateOf(with(density) { 320.dp.toPx() }) }
        // Tocco fuori dal riquadro: si chiude.
        if (open) {
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures { onClose() } }
            )
        }
        val d = drop.value
        val g = grow.value
        val w = lerp(buttonPx, fullW, g)
        val h = lerp(buttonPx, contentH, g)
        val x = lerp(fullW - buttonPx - fromRight * (buttonPx + buttonGapPx), 0f, g)
        val y = lerp(0f, buttonPx + gapPx, d)
        val radius = with(density) { minOf(h / 2, 28.dp.toPx()).toDp() }
        val shape = RoundedCornerShape(radius)
        // Il contenuto compare a forma quasi aperta (deformato sarebbe illeggibile).
        val contentAlpha = ((g - 0.6f) / 0.4f).coerceIn(0f, 1f)
        Box(
            Modifier
                .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                .size(with(density) { w.toDp() }, with(density) { h.toDp() })
                .shadow(8.dp, shape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, shape)
                .clip(shape)
                // I tocchi sul riquadro non arrivano allo strato che lo chiude.
                .pointerInput(Unit) { detectTapGestures { } },
        ) {
            Column(
                Modifier
                    .wrapContentSize(Alignment.TopStart, unbounded = true)
                    .width(with(density) { fullW.toDp() })
                    .onSizeChanged { contentH = it.height.toFloat() }
                    .graphicsLayer { alpha = contentAlpha }
                    .padding(vertical = 8.dp),
                content = content,
            )
        }
    }
}

/** Preferenze sul percorso (dal tasto più a destra). */
@Composable
private fun RouteOptionsPanel(
    open: Boolean,
    options: com.example.bustrack.routing.PlanOptions,
    onChange: (com.example.bustrack.routing.PlanOptions) -> Unit,
    onClose: () -> Unit,
) {
    HeaderPanel(open = open, fromRight = 0, onClose = onClose) {
        Text(
            "Preferenze sul percorso",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
        )
        OptionRow("Meno tratti a piedi", "Fermate più vicine e cambi a piedi brevi", options.lessWalking) {
            onChange(options.copy(lessWalking = it))
        }
        OptionRow("Meno cambi", "Preferisce i percorsi con meno mezzi", options.lessTransfers) {
            onChange(options.copy(lessTransfers = it))
        }
        OptionRow("Evita la metro", "Esclude le linee della metropolitana", options.noMetro) {
            onChange(options.copy(noMetro = it))
        }
        OptionRow("Evita il tram", "Esclude le linee del tram", options.noTram) {
            onChange(options.copy(noTram = it))
        }
        OptionRow("Evita i treni regionali", "Esclude i treni FL1–FL8, la Roma-Lido e la Roma-Viterbo", options.noTrains) {
            onChange(options.copy(noTrains = it))
        }
        OptionRow("Evita i bus Cotral", "Esclude i bus extraurbani da e per Roma", options.noCotral) {
            onChange(options.copy(noCotral = it))
        }
        OptionRow("Evita le scale", "Tratti a piedi senza scalinate, quando possibile", options.avoidStairs) {
            onChange(options.copy(avoidStairs = it))
        }
    }
}

/**
 * Orario del viaggio (dal tasto a sinistra delle preferenze): adesso, in partenza a un'ora o in
 * arrivo entro un'ora, con il giorno (oggi, domani o un altro dal calendario) e l'ora (selettore a
 * quadrante). Le scelte
 * valgono toccando "Cerca"; chiudendo in altro modo restano quelle di prima.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun RouteTimePanel(
    open: Boolean,
    time: TimeChoice,
    onApply: (TimeChoice) -> Unit,
    onClose: () -> Unit,
) {
    val zone = remember { java.time.ZoneId.of("Europe/Rome") }
    // Bozza: si riparte dalla scelta in uso a ogni apertura (adesso → ora attuale arrotondata).
    var mode by remember { mutableStateOf(time.mode) }
    var date by remember { mutableStateOf(java.time.LocalDate.now(zone)) }
    val timeState = androidx.compose.material3.rememberTimePickerState(is24Hour = true)
    var pickDate by remember { mutableStateOf(false) }
    LaunchedEffect(open) {
        if (!open) return@LaunchedEffect
        mode = time.mode
        val start = if (time.isNow) {
            java.time.ZonedDateTime.now(zone).plusMinutes(15).let { it.withMinute(it.minute / 5 * 5) }
        } else {
            java.time.Instant.ofEpochSecond(time.epoch).atZone(zone)
        }
        date = start.toLocalDate()
        timeState.hour = start.hour
        timeState.minute = start.minute
    }
    HeaderPanel(open = open, fromRight = 1, onClose = onClose) {
        // Titolo con "Annulla" e "Cerca" sulla stessa riga: sotto il quadrante dell'ora non c'è spazio.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
        ) {
            Text("Quando vuoi viaggiare?", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose) { Text("Annulla") }
            Spacer(Modifier.width(4.dp))
            androidx.compose.material3.Button(onClick = {
                val choice = if (mode == TimeChoice.Mode.NOW) TimeChoice() else TimeChoice(
                    mode,
                    date.atTime(timeState.hour, timeState.minute).atZone(zone).toEpochSecond(),
                )
                onApply(choice)
            }) { Text("Cerca") }
        }
        val modes = TimeChoice.Mode.entries
        PillSwitch(
            labels = listOf("Adesso", "Parti alle", "Arriva entro"),
            selected = modes.indexOf(mode),
            onSelect = { mode = modes[it] },
            position = rememberTabPosition(modes.indexOf(mode)),
            screenPadding = 16.dp,
        )
        // Giorno e ora per "Parti alle" / "Arriva entro": scendono dall'alto già aperti (quadrante
        // compreso) e il riquadro si allunga con loro; tornando su "Adesso" risalgono.
        AnimatedVisibility(
            visible = mode != TimeChoice.Mode.NOW,
            enter = expandVertically(TimeSectionSpec, expandFrom = Alignment.Top) +
                slideInVertically(TimeSectionOffsetSpec) { -it / 3 } + fadeIn(TimeSectionFadeSpec),
            exit = shrinkVertically(TimeSectionSpec, shrinkTowards = Alignment.Top) +
                slideOutVertically(TimeSectionOffsetSpec) { -it / 3 } + fadeOut(TimeSectionFadeSpec),
        ) {
          Column(Modifier.fillMaxWidth()) {
            Spacer(Modifier.height(16.dp))
            // Giorno: oggi, domani o un altro scelto dal calendario.
            val today = java.time.LocalDate.now(zone)
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 16.dp),
            ) {
                androidx.compose.material3.FilterChip(
                    selected = date == today, onClick = { date = today }, label = { Text("Oggi") },
                )
                androidx.compose.material3.FilterChip(
                    selected = date == today.plusDays(1), onClick = { date = today.plusDays(1) }, label = { Text("Domani") },
                )
                val other = date != today && date != today.plusDays(1)
                androidx.compose.material3.FilterChip(
                    selected = other,
                    onClick = { pickDate = true },
                    label = { Text(if (other) dayLabel(date, today) else "Altro giorno") },
                )
            }
            Spacer(Modifier.height(16.dp))
            // Selettore a quadrante (si tocca o si trascina la lancetta), senza tastiera.
            androidx.compose.material3.TimePicker(
                state = timeState,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
          }
        }
    }
    if (pickDate) {
        val today = java.time.LocalDate.now(zone)
        val dateState = androidx.compose.material3.rememberDatePickerState(
            initialSelectedDateMillis = date.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = object : androidx.compose.material3.SelectableDates {
                // Da oggi in poi (gli orari dei giorni passati non servono).
                override fun isSelectableDate(utcTimeMillis: Long) =
                    !java.time.Instant.ofEpochMilli(utcTimeMillis).atZone(java.time.ZoneOffset.UTC).toLocalDate().isBefore(today)
            },
        )
        androidx.compose.material3.DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton(onClick = {
                    dateState.selectedDateMillis?.let {
                        date = java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                    }
                    pickDate = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickDate = false }) { Text("Annulla") } },
        ) { androidx.compose.material3.DatePicker(state = dateState) }
    }
}

/** Comparsa della parte con giorno e ora: stessa molla dei riquadri in alto, senza rimbalzo. */
private val TimeSectionSpec = spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntSize.VisibilityThreshold)
private val TimeSectionOffsetSpec = spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset.VisibilityThreshold)
private val TimeSectionFadeSpec = spring<Float>(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow)

/** "oggi", "domani" o "sab 12/12". */
private fun dayLabel(date: java.time.LocalDate, today: java.time.LocalDate): String = when (date) {
    today -> "oggi"
    today.plusDays(1) -> "domani"
    else -> java.time.format.DateTimeFormatter.ofPattern("EEE d/M", java.util.Locale.ITALIAN).format(date)
}

/** Descrizione dell'orario scelto, es. "Arrivo entro le 08:30 di domani"; null se adesso. */
private fun timeLabel(time: TimeChoice): String? {
    if (time.isNow) return null
    val zone = java.time.ZoneId.of("Europe/Rome")
    val at = java.time.Instant.ofEpochSecond(time.epoch).atZone(zone)
    val day = dayLabel(at.toLocalDate(), java.time.LocalDate.now(zone))
    val whenText = "${hhmm(time.epoch)}" + if (day == "oggi") "" else " · $day"
    return when (time.mode) {
        TimeChoice.Mode.ARRIVE -> "Arrivo entro le $whenText"
        else -> "Partenza dalle $whenText"
    }
}

@Composable
private fun OptionRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        androidx.compose.material3.Switch(checked = checked, onCheckedChange = onChange)
    }
}

private val TuneIcon: ImageVector by lazy {
    materialIcon(
        "Tune",
        "M3,17v2h6v-2L3,17zM3,5v2h10L13,5L3,5zM13,21v-2h8v-2h-8v-2h-2v6h2zM7,9v2L3,11v2h4v2h2L9,9L7,9zM21,13v-2L11,11v2h10zM15,9h2L17,7h4L21,5h-4L17,3h-2v6z",
    )
}

/** Suggerimenti per il campo in uso: (per la partenza) la posizione attuale, fermate, indirizzi e luoghi. */
@Composable
private fun Suggestions(
    field: PlaceField,
    places: List<Place>,
    searching: Boolean,
    showMyLocation: Boolean,
    queryBlank: Boolean,
    /** Casa e Lavoro (se impostati e lontani più di 1 km): prime voci per la meta. */
    shortcuts: List<Place>,
    onPick: (Place?) -> Unit,
    /** "Scegli sulla mappa" (solo per la meta). */
    onPickOnMap: (() -> Unit)?,
) {
    LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
        items(shortcuts, key = { "fav:${it.kind}" }) { p ->
            SuggestionRow(placeIcon(p), p.name, p.detail) { onPick(p) }
        }
        if (onPickOnMap != null) {
            item(key = "map") {
                SuggestionRow(Icons.Rounded.LocationOn, "Scegli sulla mappa", "Tieni premuto un punto della mappa", onPickOnMap)
            }
        }
        if (showMyLocation) {
            item(key = "me") {
                SuggestionRow(MyLocationGlyph, "La tua posizione", "Parti da dove ti trovi") { onPick(null) }
            }
        }
        items(places, key = { "${it.kind}:${it.lat}:${it.lon}:${it.name}" }) { p ->
            SuggestionRow(
                icon = placeIcon(p),
                title = p.name,
                detail = p.detail,
            ) { onPick(p) }
        }
        if (searching) {
            item(key = "searching") {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    Spinner(Modifier.size(24.dp), strokeWidth = 2.dp)
                }
            }
        } else if (places.isEmpty() && !showMyLocation && !queryBlank) {
            item(key = "none") {
                Text(
                    "Nessun luogo trovato.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        if (field == PlaceField.TO && places.isNotEmpty()) item(key = "hint") { Spacer(Modifier.height(4.dp)) }
    }
}

/** Viaggio frequente: tocco = sceglierlo, pressione lunga = menu con "Rimuovi dai frequenti". */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun FrequentTripRow(t: FrequentTrip, onPick: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .then(Modifier.combinedClickable(onClick = onPick, onLongClick = { menu = true }, onLongClickLabel = "Rimuovi"))
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Icon(placeIcon(t.to), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    t.from?.let { "${it.name} → ${t.to.name}" } ?: "Verso ${t.to.name}",
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Text(
                    (if (t.from == null) "Dalla tua posizione · " else "") + "${t.count} viaggi · tieni premuto per rimuovere",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        androidx.compose.material3.DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            androidx.compose.material3.DropdownMenuItem(
                text = { Text("Rimuovi dai frequenti") },
                onClick = { menu = false; onRemove() },
            )
        }
    }
}

@Composable
private fun SuggestionRow(icon: ImageVector, title: String, detail: String?, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            detail?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Stato del calcolo e percorsi trovati. */
@Composable
private fun PlanResults(
    status: PlanStatus,
    time: TimeChoice,
    hasDestination: Boolean,
    shortcuts: List<Place>,
    onPickShortcut: (Place) -> Unit,
    onReplan: () -> Unit,
    onStart: (JourneyView) -> Unit,
) {
    @Composable
    fun message(text: String, spinner: Boolean = false, retry: Boolean = false) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth().padding(24.dp),
        ) {
            if (spinner) {
                Spinner(Modifier.size(28.dp))
                Spacer(Modifier.height(12.dp))
            }
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (retry) TextButton(onClick = onReplan) { Text("Riprova") }
        }
    }
    when (status) {
        // Casa e Lavoro stanno nella Home (pillole) e tra i suggerimenti della meta.
        PlanStatus.Idle -> message(
            if (hasDestination) "Calcolo dei percorsi…"
            else "Scrivi in basso dove vuoi andare: una fermata, un indirizzo o un luogo."
        )
        PlanStatus.Locating -> message("Cerco la tua posizione…", spinner = true)
        PlanStatus.Preparing -> message(if (time.isNow) "Preparo gli orari di oggi…" else "Preparo gli orari del giorno scelto…", spinner = true)
        PlanStatus.Searching -> message("Cerco i percorsi…", spinner = true)
        is PlanStatus.Failed -> message(status.message, retry = hasDestination)
        is PlanStatus.Ready -> {
            val now = rememberNow()
            LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "head") {
                    val j = status.journeys.firstOrNull()
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp)) {
                        Column(Modifier.weight(1f)) {
                            // Orario scelto (se non "adesso"): con l'arrivo entro un'ora, a che ora uscire.
                            timeLabel(time)?.let { label ->
                                Text(
                                    label + if (time.mode == TimeChoice.Mode.ARRIVE && j != null) ": esci alle ${hhmm(j.departure)}" else "",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Text(
                                j?.let { "Da ${it.origin.name} a ${it.destination.name}" }.orEmpty(),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            // Con i dati live gli orari tengono conto dei ritardi (in verde, come gli altri dati live).
                            Text(
                                when {
                                    status.live -> "Orari con i ritardi in tempo reale"
                                    !time.isNow -> "Orari programmati"
                                    else -> "Solo orari programmati: dati live non disponibili"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (status.live) LiveTheme.colors.live else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = onReplan) { Text("Aggiorna") }
                    }
                }
                items(status.journeys, key = { it.key }) { j -> JourneyCard(j, now) { onStart(j) } }
            }
        }
    }
}

/** Ora attuale (epoch secondi), aggiornata ogni 15 secondi per i "tra N min". */
@Composable
private fun rememberNow(): Long {
    val now by androidx.compose.runtime.produceState(System.currentTimeMillis() / 1000) {
        while (true) {
            delay(15_000)
            value = System.currentTimeMillis() / 1000
        }
    }
    return now
}

@Composable
private fun JourneyCard(j: JourneyView, now: Long, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CardCorner,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${hhmm(j.departure)} – ${hhmm(j.arrival)}",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Text(duration(j.arrival - j.departure), style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                val shown = j.legs.filter { it !is LegView.Walk || it.meters >= 40 || j.rides == 0 }
                shown.forEachIndexed { i, leg ->
                    if (i > 0) {
                        Text(
                            "›",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 6.dp),
                        )
                    }
                    when (leg) {
                        is LegView.Walk -> Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(WalkIcon, contentDescription = "A piedi", modifier = Modifier.size(18.dp))
                            Text(minutes(leg.arrival - leg.departure), style = MaterialTheme.typography.labelLarge)
                        }
                        is LegView.Ride -> RouteBadge(leg.label)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            // Avvisi di servizio sulle linee o paline del percorso.
            val routeAlerts = j.legs.filterIsInstance<LegView.Ride>().flatMap { it.alerts(LocalRouteAlerts.current) }.distinctBy { it.id }
            routeAlerts.firstOrNull()?.let { a ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
                    Icon(
                        Icons.Rounded.Warning, contentDescription = null,
                        tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        a.header + if (routeAlerts.size > 1) " (+${routeAlerts.size - 1} avvisi)" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val parts = listOfNotNull(
                "Parti " + relative(j.departure, now),
                if (j.rides == 0) "solo a piedi" else when (j.rides) { 1 -> "1 mezzo"; else -> "${j.rides} mezzi" },
                "${distance(j.walkMeters)} a piedi".takeIf { j.rides > 0 },
            )
            Text(
                parts.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Elenco dei passi della navigazione: per ogni tratto a piedi le strade da percorrere, per ogni
 * mezzo la palina dove salire (con attesa e orario, live se disponibile, e dove si trova il mezzo)
 * e quella dove scendere.
 */
/**
 * Ricerche recenti della scheda Nav: pannello che sale dal campo (si apre verso l'alto, con la
 * stessa molla del pannello della Home che scende dalla barra di ricerca).
 */
@Composable
private fun NavRecentsPanel(
    visible: Boolean,
    items: List<Place>,
    /** Viaggi fatti spesso (solo per la meta), sotto Casa · Lavoro · Mappa. */
    trips: List<FrequentTrip>,
    onPickTrip: (FrequentTrip) -> Unit,
    onRemoveTrip: (FrequentTrip) -> Unit,
    /** Casa e Lavoro (solo per la meta): tasti in cima al pannello, come nella Home. */
    shortcuts: List<Place>,
    /** Tasto "Mappa" accanto a Casa e Lavoro (solo per la meta). */
    onPickOnMap: (() -> Unit)?,
    onPick: (Place) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spec = spring<androidx.compose.ui.unit.IntSize>(stiffness = Spring.StiffnessMediumLow)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CardCorner,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = androidx.compose.animation.expandVertically(spec, expandFrom = Alignment.Bottom) + fadeIn(),
            exit = androidx.compose.animation.shrinkVertically(spec, shrinkTowards = Alignment.Bottom) + fadeOut(),
        ) {
            Column(
                Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
            ) {
                if (shortcuts.isNotEmpty() || onPickOnMap != null) {
                    NavShortcutPills(
                        shortcuts,
                        onPick = onPick,
                        onPickOnMap = onPickOnMap,
                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    )
                }
                if (trips.isNotEmpty()) {
                    Text(
                        "Viaggi frequenti",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp),
                    )
                    trips.forEach { t -> FrequentTripRow(t, onPick = { onPickTrip(t) }, onRemove = { onRemoveTrip(t) }) }
                }
                if (items.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp)) {
                    Text(
                        "Ricerche recenti",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onClear) { Text("Cancella") }
                }
                items.forEach { p ->
                    SuggestionRow(
                        icon = placeIcon(p),
                        title = p.name,
                        detail = p.detail,
                    ) { onPick(p) }
                }
            }
        }
    }
}

/**
 * Elenco dei passi della navigazione: per ogni tratto a piedi le strade da percorrere, per ogni
 * mezzo la palina dove salire (con attesa e orario, live se disponibile, e dove si trova il mezzo)
 * e quella dove scendere. Con la posizione: il tratto in corso è evidenziato (e l'elenco ci scorre),
 * quelli già fatti sono attenuati; in cima l'eventuale ricalcolo del percorso.
 */
@Composable
private fun NavigationSteps(
    j: JourneyView,
    live: Map<String, Long>,
    vehicles: List<VehiclePosition>,
    progress: NavProgress?,
    reroute: RerouteNotice?,
    planB: PlanB? = null,
    onUsePlanB: () -> Unit = {},
    onDismissPlanB: () -> Unit = {},
    liveAt: Long? = null,
    refreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    rerouting: Boolean = false,
    onReroute: () -> Unit = {},
) {
    val now = rememberNow()
    val lastRide = j.legs.lastOrNull { it is LegView.Ride } as LegView.Ride?
    val shift = lastRide?.let { r -> live["${r.tripId}|${r.to.id}"]?.minus(r.arrival) } ?: 0L
    val arrival = j.arrival + shift
    val current = progress?.leg
    // Partenza (live se nota) di ogni mezzo e attesa prima di lui.
    fun waitBefore(i: Int): Long? {
        val leg = j.legs[i] as? LegView.Ride ?: return null
        val dep = live["${leg.tripId}|${leg.from.id}"] ?: leg.departure
        val before = j.legs.getOrNull(i - 1)?.arrival ?: return null
        return (dep - before).takeIf { it >= 60 }
    }
    // Tratto a piedi iniziale o finale nullo (si parte o si arriva proprio alla palina, es. una
    // fermata Cotral scelta come meta): non si mostra. Resta nel viaggio, la navigazione lo usa.
    fun hidden(i: Int): Boolean {
        val leg = j.legs[i] as? LegView.Walk ?: return false
        return j.rides > 0 && leg.meters < 15 && (i == 0 || i == j.legs.lastIndex)
    }
    // Indice della prima riga di ogni tratto, per scorrere fino a quello in corso.
    val legStart = IntArray(j.legs.size).also { starts ->
        var idx = 1 // riga di intestazione
        j.legs.forEachIndexed { i, leg ->
            starts[i] = idx
            idx += when (leg) {
                is LegView.Walk -> if (hidden(i)) 0 else 1 + leg.instructions.size
                is LegView.Ride -> 1 + (if (waitBefore(i) != null) 1 else 0)
            }
        }
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(j, current) {
        if (current != null && current > 0) listState.animateScrollToItem(legStart[current])
    }
    fun Modifier.done(i: Int) = graphicsLayer { alpha = if (current != null && i < current) 0.45f else 1f }
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 24.dp),
    ) {
        item(key = "head") {
            Column(Modifier.padding(bottom = 12.dp)) {
                Text("Arrivo previsto alle ${hhmm(arrival)}", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Da ${j.origin.name} a ${j.destination.name} · ${duration(arrival - j.departure)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Dati live: ora dell'ultimo aggiornamento, aggiornamento a mano e ricalcolo dalla posizione attuale.
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Text(
                        if (j.rides == 0) "A piedi" else liveAt?.let { "Dati live delle ${hhmm(it)}" } ?: "Dati live in arrivo…",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (liveAt != null) LiveTheme.colors.live else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (j.rides > 0) {
                        TextButton(onClick = onRefresh, enabled = !refreshing) {
                            if (refreshing) Spinner(Modifier.size(16.dp), strokeWidth = 2.dp) else Text("Aggiorna")
                        }
                    }
                    TextButton(onClick = onReroute, enabled = !rerouting) {
                        if (rerouting) Spinner(Modifier.size(16.dp), strokeWidth = 2.dp) else Text("Ricalcola")
                    }
                }
                planB?.let { PlanBCard(it, j.arrival + shift, onUsePlanB, onDismissPlanB) }
                reroute?.let {
                    Text(
                        "Percorso ricalcolato alle ${hhmm(it.at)}: ${it.reason}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
        j.legs.forEachIndexed { i, leg ->
            val isCurrent = current == i
            when (leg) {
                is LegView.Walk -> if (!hidden(i)) {
                    item(key = "walk$i") {
                        StepHeader(
                            icon = WalkIcon,
                            title = "A piedi · ${minutes(leg.arrival - leg.departure)} · ${distance(leg.meters)}",
                            subtitle = if (isCurrent && progress?.remainingMeters != null) {
                                "In corso · mancano ${distance(progress.remainingMeters)}"
                            } else {
                                "${hhmm(leg.departure)} → ${hhmm(leg.arrival)}"
                            },
                            current = isCurrent,
                            modifier = Modifier.done(i),
                        )
                    }
                    leg.instructions.forEachIndexed { k, ins ->
                        item(key = "walk$i-$k") { Box(Modifier.done(i)) { InstructionRow(ins) } }
                    }
                }
                is LegView.Ride -> {
                    val liveDep = live["${leg.tripId}|${leg.from.id}"]
                    val liveArr = live["${leg.tripId}|${leg.to.id}"]
                    waitBefore(i)?.let { wait ->
                        item(key = "wait$i") {
                            StepHeader(
                                icon = ClockIcon,
                                title = "Attesa alla palina: ${minutes(wait)}",
                                subtitle = null,
                                dim = true,
                                modifier = Modifier.done(i),
                            )
                        }
                    }
                    item(key = "ride$i") {
                        Box(Modifier.done(i)) {
                            RideStep(leg, liveDep, liveArr, vehicles.firstOrNull { it.tripId == leg.tripId }, now, isCurrent)
                        }
                    }
                }
            }
        }
        item(key = "end") {
            StepHeader(
                icon = Icons.Rounded.Place,
                title = "Arrivo: ${j.destination.name}",
                subtitle = "alle ${hhmm(arrival)}",
            )
        }
    }
}

@Composable
private fun StepHeader(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    dim: Boolean = false,
    current: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        StepIcon(icon, dim, current)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = if (dim) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
            subtitle?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Icona del passo: nel colore del tema pieno se è il tratto in corso. */
@Composable
private fun StepIcon(icon: ImageVector, dim: Boolean = false, current: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(36.dp)
            .background(
                when {
                    current -> scheme.primary
                    dim -> scheme.surfaceContainerHighest
                    else -> scheme.primaryContainer
                },
                CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = when {
                current -> scheme.onPrimary
                dim -> scheme.onSurfaceVariant
                else -> scheme.onPrimaryContainer
            },
            modifier = Modifier.size(20.dp),
        )
    }
}

/** Una manovra a piedi: freccia della svolta e testo, rientrati sotto l'intestazione del tratto. */
@Composable
private fun InstructionRow(ins: WalkInstruction) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Box(Modifier.width(36.dp), contentAlignment = Alignment.Center) {
            Text(
                turnGlyph(ins.turn),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            ins.text,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (ins.turn == Turn.ARRIVE) FontWeight.SemiBold else null,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun turnGlyph(t: Turn) = when (t) {
    Turn.START, Turn.STRAIGHT -> "↑"
    Turn.SLIGHT_LEFT -> "↖"
    Turn.LEFT -> "←"
    Turn.SHARP_LEFT -> "↙"
    Turn.SLIGHT_RIGHT -> "↗"
    Turn.RIGHT -> "→"
    Turn.SHARP_RIGHT -> "↘"
    Turn.ARRIVE -> "•"
}

/** Tratto in mezzo: linea e direzione, salita (con attesa e posizione del mezzo), fermate, discesa. */
@Composable
private fun RideStep(
    leg: LegView.Ride,
    liveDep: Long?,
    liveArr: Long?,
    vehicle: VehiclePosition?,
    now: Long,
    current: Boolean = false,
) {
    val liveColor = LiveTheme.colors.live
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        StepIcon(if (com.example.bustrack.gtfs.isTrainRouteId(leg.routeId)) TrainIcon else BusIcon, current = current)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RouteBadge(leg.label, live = liveDep != null || vehicle != null)
                Spacer(Modifier.width(8.dp))
                Text(
                    leg.headsign?.let { "→ $it" }.orEmpty(),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Sali a ${leg.from.name}" + (leg.from.code?.let { " (palina $it)" } ?: ""),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            TimeLine("Parte", leg.departure, liveDep, now, liveColor)
            vehicle?.currentStopName?.let {
                Text("Il mezzo è presso $it", style = MaterialTheme.typography.bodySmall, color = liveColor)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "${if (leg.stopCount == 1) "1 fermata" else "${leg.stopCount} fermate"} · " +
                    minutes((liveArr ?: leg.arrival) - (liveDep ?: leg.departure)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "Scendi a ${leg.to.name}" + (leg.to.code?.let { " (palina $it)" } ?: ""),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            TimeLine("Arriva", leg.arrival, liveArr, now, liveColor)
            // Avvisi di servizio sulla linea o sulle paline di salita e discesa.
            leg.alerts(LocalRouteAlerts.current).forEach { AlertRow(it) }
        }
    }
}

/** Avvisi di servizio attivi della navigazione (dalla scheda Avvisi). */
private val LocalRouteAlerts = androidx.compose.runtime.staticCompositionLocalOf<List<com.example.bustrack.gtfs.ServiceAlert>> { emptyList() }

/** Avvisi che riguardano il tratto: la sua linea o le paline di salita e discesa. */
private fun LegView.Ride.alerts(all: List<com.example.bustrack.gtfs.ServiceAlert>) =
    all.filter { it.concerns(listOf(label), listOf(from.id, to.id)) }

/** Avviso di servizio: titolo in rosso; toccandolo si apre il testo completo. */
@Composable
private fun AlertRow(a: com.example.bustrack.gtfs.ServiceAlert) {
    var open by remember(a.id) { mutableStateOf(false) }
    Column(
        Modifier
            .padding(top = 6.dp)
            .fillMaxWidth()
            .clip(CardCorner)
            .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f))
            .clickable { open = !open }
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Rounded.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(a.header, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
        }
        if (open) {
            a.description?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(top = 4.dp, start = 22.dp),
                )
            }
        }
    }
}

/**
 * Tasti a pillola Casa e Lavoro (Home, sopra le linee preferite): toccandone uno si apre la
 * navigazione verso quel luogo. Si vedono solo quelli da proporre (vedi NavigationModel.shortcuts).
 */
@Composable
internal fun NavShortcutPills(
    places: List<Place>,
    onPick: (Place) -> Unit,
    modifier: Modifier = Modifier,
    /** Se indicato, ultimo tasto "Mappa" per scegliere la meta sulla mappa (scheda Nav). */
    onPickOnMap: (() -> Unit)? = null,
) {
    @Composable
    fun androidx.compose.foundation.layout.RowScope.Pill(icon: ImageVector, label: String, onClick: () -> Unit) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 4.dp,
            tonalElevation = 3.dp,
            modifier = Modifier.weight(1f).height(48.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                // Margini stretti: con tre tasti (Casa, Lavoro, Mappa) le scritte devono starci intere.
                modifier = Modifier.padding(horizontal = 8.dp),
            ) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = modifier.fillMaxWidth()) {
        places.forEach { p -> Pill(placeIcon(p), p.name) { onPick(p) } }
        onPickOnMap?.let { Pill(Icons.Rounded.LocationOn, "Mappa", it) }
    }
}

/** Icona di un luogo: stazione FL, fermata, casa, lavoro o indirizzo. */
private fun placeIcon(p: Place): ImageVector = when (p.kind) {
    PlaceKind.STOP -> if (p.detail == com.example.bustrack.gtfs.TRAIN_STATION_LABEL) TrainIcon else BusIcon
    PlaceKind.HOME -> Icons.Rounded.Home
    PlaceKind.WORK -> WorkIcon
    else -> Icons.Rounded.Place
}

internal val WorkIcon: ImageVector by lazy {
    materialIcon(
        "Work",
        "M20,6h-4V4c0,-1.11 -0.89,-2 -2,-2h-4c-1.11,0 -2,0.89 -2,2v2H4c-1.11,0 -1.99,0.89 -1.99,2L2,19c0,1.11 " +
            "0.89,2 2,2h16c1.11,0 2,-0.89 2,-2V8c0,-1.11 -0.89,-2 -2,-2zM14,6h-4V4h4v2z",
    )
}

/** "Parte alle 15:59 · tra 4 min", con l'orario live in verde quando c'è. */
@Composable
private fun TimeLine(verb: String, scheduled: Long, live: Long?, now: Long, liveColor: androidx.compose.ui.graphics.Color) {
    val t = live ?: scheduled
    val text = buildString {
        append("$verb alle ${hhmm(t)}")
        if (live != null && kotlin.math.abs(live - scheduled) >= 60) append(" (orario ${hhmm(scheduled)})")
        append(" · ").append(relative(t, now))
    }
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (live != null) liveColor else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun hhmm(epoch: Long): String = HHMM.format(java.time.Instant.ofEpochSecond(epoch))

private fun relative(t: Long, now: Long): String {
    val d = t - now
    return when {
        d < -60 -> "già passato"
        d <= 30 -> "ora"
        d < 3600 -> "tra ${(d + 59) / 60} min"
        else -> {
            // Altro giorno: anche il giorno ("domani alle 07:42").
            val zone = java.time.ZoneId.of("Europe/Rome")
            val day = dayLabel(java.time.Instant.ofEpochSecond(t).atZone(zone).toLocalDate(), java.time.LocalDate.now(zone))
            (if (day == "oggi") "" else "$day ") + "alle ${hhmm(t)}"
        }
    }
}

private fun minutes(seconds: Long): String = "${((seconds + 59) / 60).coerceAtLeast(1)} min"

private fun duration(seconds: Long): String {
    val m = ((seconds + 59) / 60).coerceAtLeast(1)
    return if (m < 60) "$m min" else "${m / 60} h ${m % 60} min"
}

private fun distance(meters: Int): String =
    if (meters < 1000) "${(meters / 10) * 10} m" else "%.1f km".format(Locale.ITALY, meters / 1000.0)

/** Icone Material non incluse in material-icons-core. */
private fun materialIcon(name: String, path: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(addPathNodes(path), fill = SolidColor(androidx.compose.ui.graphics.Color.Black))
        .build()

internal val WalkIcon: ImageVector by lazy {
    materialIcon(
        "DirectionsWalk",
        "M13.5,5.5c1.1,0 2,-0.9 2,-2s-0.9,-2 -2,-2 -2,0.9 -2,2 0.9,2 2,2zM9.8,8.9L7,23h2.1l1.8,-8 2.1,2v6h2v-7.5l-2.1,-2 " +
            "0.6,-3C14.8,12 16.8,13 19,13v-2c-1.9,0 -3.5,-1 -4.3,-2.4l-1,-1.6c-0.4,-0.6 -1,-1 -1.7,-1 -0.3,0 -0.5,0.1 " +
            "-0.8,0.1L6,8.3V13h2V9.6l1.8,-0.7",
    )
}

internal val BusIcon: ImageVector by lazy {
    materialIcon(
        "DirectionsBus",
        "M4,16c0,0.88 0.39,1.67 1,2.22V20c0,0.55 0.45,1 1,1h1c0.55,0 1,-0.45 1,-1v-1h8v1c0,0.55 0.45,1 1,1h1c0.55,0 " +
            "1,-0.45 1,-1v-1.78c0.61,-0.55 1,-1.34 1,-2.22V6c0,-3.5 -3.58,-4 -8,-4s-8,0.5 -8,4v10zM7.5,17c-0.83,0 " +
            "-1.5,-0.67 -1.5,-1.5S6.67,14 7.5,14s1.5,0.67 1.5,1.5S8.33,17 7.5,17zM16.5,17c-0.83,0 -1.5,-0.67 -1.5,-1.5s0.67," +
            "-1.5 1.5,-1.5 1.5,0.67 1.5,1.5 -0.67,1.5 -1.5,1.5zM18,11H6V6h12v5z",
    )
}

/** Treno (Material "Train", come res/drawable/ic_train.xml): treni FL e stazioni. */
internal val TrainIcon: ImageVector by lazy {
    materialIcon(
        "Train",
        "M12,2c-4,0 -8,0.5 -8,4v9.5C4,17.43 5.57,19 7.5,19L6,20.5v0.5h2.23l2,-2L14,19l2,2h2v-0.5L16.5,19c1.93,0 " +
            "3.5,-1.57 3.5,-3.5L20,6c0,-3.5 -3.58,-4 -8,-4zM7.5,17c-0.83,0 -1.5,-0.67 -1.5,-1.5S6.67,14 7.5,14s1.5,0.67 " +
            "1.5,1.5S8.33,17 7.5,17zM11,10L6,10L6,6h5v4zM16.5,17c-0.83,0 -1.5,-0.67 -1.5,-1.5s0.67,-1.5 1.5,-1.5 1.5,0.67 " +
            "1.5,1.5 -0.67,1.5 -1.5,1.5zM18,10h-5L13,6h5v4z",
    )
}

private val ClockIcon: ImageVector by lazy {
    materialIcon(
        "Schedule",
        "M11.99,2C6.47,2 2,6.48 2,12s4.47,10 9.99,10C17.52,22 22,17.52 22,12S17.52,2 11.99,2zM12,20c-4.42,0 -8,-3.58 " +
            "-8,-8s3.58,-8 8,-8 8,3.58 8,8 -3.58,8 -8,8zM12.5,7H11v6l5.25,3.15 0.75,-1.23 -4.5,-2.67z",
    )
}

private val MyLocationGlyph: ImageVector by lazy {
    materialIcon(
        "MyLocation",
        "M12,8c-2.21,0 -4,1.79 -4,4s1.79,4 4,4 4,-1.79 4,-4 -1.79,-4 -4,-4zM20.94,11c-0.46,-4.17 -3.77,-7.48 " +
            "-7.94,-7.94L13,1h-2v2.06C6.83,3.52 3.52,6.83 3.06,11L1,11v2h2.06c0.46,4.17 3.77,7.48 7.94,7.94L11,23h2" +
            "v-2.06c4.17,-0.46 7.48,-3.77 7.94,-7.94L23,13v-2h-2.06zM12,19c-3.87,0 -7,-3.13 -7,-7s3.13,-7 7,-7 7,3.13 " +
            "7,7 -3.13,7 -7,7z",
    )
}
/**
 * Riga dell'arrivo con il tasto della partenza; il campo della partenza nasce dal tasto: prima
 * sale (da tondo, alla quota sopra la riga) e poi si apre in larghezza fino a diventare un campo.
 */
@Composable
private fun DestinationAndOrigin(
    to: String,
    onToChange: (String) -> Unit,
    from: String,
    onFromChange: (String) -> Unit,
    fromOpen: Boolean,
    onToggleFrom: () -> Unit,
    onFromFocus: (Boolean) -> Unit,
    onToFocus: (Boolean) -> Unit,
) {
    val rise = remember { Animatable(if (fromOpen) 1f else 0f) }
    val open = remember { Animatable(if (fromOpen) 1f else 0f) }
    val scope = rememberCoroutineScope()
    val spec = spring<Float>(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)
    LaunchedEffect(fromOpen) {
        if (fromOpen) {
            // Prima sale dal tasto, poi si apre.
            rise.animateTo(1f, spec)
            open.animateTo(1f, spec)
        } else {
            // Al contrario: si richiude e poi rientra nel tasto.
            open.animateTo(0f, spec)
            rise.animateTo(0f, spec)
        }
    }

    BoxWithConstraints(Modifier.fillMaxWidth().height(FieldHeight + RowGap + FieldHeight), contentAlignment = Alignment.BottomStart) {
        val density = LocalDensity.current
        val fullW = with(density) { maxWidth.toPx() }
        val buttonPx = with(density) { ButtonSize.toPx() }
        val fieldPx = with(density) { FieldHeight.toPx() }
        val gapPx = with(density) { RowGap.toPx() }

        // Campo della partenza in movimento: forma che va dal tasto (tondo, in basso a destra) alla
        // riga sopra, larga quanto tutto.
        val shownOrigin = rise.value > 0f || open.value > 0f
        if (shownOrigin) {
            val r = rise.value
            val o = open.value
            val w = lerp(buttonPx, fullW, o)
            val h = lerp(buttonPx, fieldPx, o)
            val x = lerp(fullW - buttonPx, 0f, o)
            val yBottom = lerp(0f, fieldPx + gapPx, r) // quanto sale rispetto alla riga dell'arrivo
            // Il campo vero compare a forma quasi aperta (deformato sarebbe illeggibile) e intanto la
            // forma animata sfuma: a fine animazione resta solo il campo, identico a quello dell'arrivo.
            val fieldAlpha = ((o - 0.6f) / 0.4f).coerceIn(0f, 1f)
            val shape = RoundedCornerShape(with(density) { minOf(h / 2, with(density) { 28.dp.toPx() }).toDp() })
            Box(
                Modifier
                    .offset { IntOffset(x.roundToInt(), -(yBottom.roundToInt())) }
                    .size(with(density) { w.toDp() }, with(density) { h.toDp() })
                    .background(MaterialTheme.colorScheme.surface, shape)
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 1f - fieldAlpha), shape),
            ) {
                Box(Modifier.graphicsLayer { alpha = fieldAlpha }) {
                    if (o > 0.6f) {
                        OutlinedTextField(
                            value = from,
                            onValueChange = onFromChange,
                            placeholder = { Text("Partenza: la mia posizione") },
                            leadingIcon = { Icon(Icons.Rounded.LocationOn, contentDescription = null) },
                            singleLine = true,
                            shape = CardCorner,
                            modifier = Modifier.fillMaxWidth().onFocusChanged { onFromFocus(it.isFocused) },
                        )
                    }
                }
            }
        }

        // Riga dell'arrivo con il tasto della partenza accanto.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = to,
                onValueChange = onToChange,
                placeholder = { Text("Dove vuoi andare?") },
                leadingIcon = { Icon(Icons.Rounded.Place, contentDescription = null) },
                trailingIcon = if (to.isEmpty()) null else {
                    { IconButton(onClick = { onToChange("") }) { Icon(Icons.Rounded.Close, contentDescription = "Cancella") } }
                },
                singleLine = true,
                shape = CardCorner,
                modifier = Modifier.weight(1f).height(FieldHeight).onFocusChanged { onToFocus(it.isFocused) },
            )
            Spacer(Modifier.width(RowGap))
            Box(
                Modifier
                    .size(ButtonSize)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                IconButton(onClick = { scope.launch { onToggleFrom() } }) {
                    Icon(
                        if (fromOpen) Icons.Rounded.Close else Icons.Rounded.LocationOn,
                        contentDescription = if (fromOpen) "Parti dalla tua posizione" else "Scegli il punto di partenza",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Coincidenza a rischio: motivo, arrivo col piano B (o nessuna alternativa) e tasti Usa / Ignora. */
@Composable
private fun PlanBCard(p: PlanB, currentArrival: Long, onUse: () -> Unit, onDismiss: () -> Unit) {
    Surface(
        shape = CardCorner,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
    ) {
        Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 8.dp)) {
            Text("Rischi di perdere il ${p.missedLabel}", style = MaterialTheme.typography.titleMedium)
            Text(p.reason + ".", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
            val alt = p.journey
            Text(
                if (alt == null) "Nessuna alternativa trovata: prova comunque, il mezzo potrebbe aspettare."
                else "Piano B: arrivo alle ${hhmm(alt.arrival)}" +
                    (if (alt.arrival > currentArrival) " invece delle ${hhmm(currentArrival)}" else "") +
                    " · " + alt.legs.filterIsInstance<LegView.Ride>().joinToString(" › ") { it.label },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 8.dp),
            )
            // Colori del riquadro (l'azzurro dei tasti normali si legge male sul rosso).
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onDismiss,
                    colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer),
                ) { Text("Ignora") }
                if (alt != null) androidx.compose.material3.Button(
                    onClick = onUse,
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) { Text("Usa il piano B") }
            }
        }
    }
}
