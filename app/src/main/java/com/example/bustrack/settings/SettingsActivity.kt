package com.example.bustrack.settings

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.example.bustrack.gtfs.GtfsStaticDb
import com.example.bustrack.gtfs.update.GtfsUpdateWorker
import com.example.bustrack.ui.BackLabel
import com.example.bustrack.ui.BackButtonPadding
import com.example.bustrack.ui.theme.BusTrackTheme
import com.example.bustrack.ui.theme.CardCorner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import androidx.compose.foundation.clickable
import com.example.bustrack.ui.currentLocation
import com.example.bustrack.ui.hasLocationPermission
import com.example.bustrack.ui.isLocationEnabled
import com.example.bustrack.R
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.MultiChoiceSegmentedButtonRow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource

/**
 * Impostazioni: raggio delle fermate vicine, minuti proposti per l'avviso di arrivo,
 * aggiornamento degli orari (validità, solo Wi-Fi, controllo immediato) e fonti dei dati.
 */
class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            BusTrackTheme {
                Surface(Modifier.fillMaxSize()) {
                    // Presentazione delle funzioni o registro delle versioni, sopra le impostazioni.
                    var intro by remember { mutableStateOf<com.example.bustrack.ui.AppIntro.Show?>(null) }
                    SettingsScreen(onBack = ::finish, onShow = { intro = it })
                    androidx.compose.animation.AnimatedVisibility(
                        visible = intro != null,
                        enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.slideInVertically { it / 8 },
                        exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.slideOutVertically { it / 8 },
                    ) {
                        val last = remember { mutableStateOf<com.example.bustrack.ui.AppIntro.Show?>(null) }
                        intro?.let { last.value = it }
                        last.value?.let { com.example.bustrack.ui.AppIntroScreen(it) { intro = null } }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen(onBack: () -> Unit, onShow: (com.example.bustrack.ui.AppIntro.Show) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val settings = remember { AppSettings.get(context) }
    val radius by settings.nearbyRadiusM.collectAsStateWithLifecycle()
    val thresholds by settings.watchThresholds.collectAsStateWithLifecycle()
    val wifiOnly by settings.gtfsWifiOnly.collectAsStateWithLifecycle()
    val workInfos by WorkManager.getInstance(context)
        .getWorkInfosForUniqueWorkFlow(GtfsUpdateWorker.NOW_NAME)
        .collectAsStateWithLifecycle(emptyList())
    val lastCheck = workInfos.lastOrNull()
    // Info sui dati in uso: rilette dopo ogni controllo concluso (potrebbero essere cambiati).
    var dbInfo by remember { mutableStateOf<GtfsStaticDb.Companion.DbInfo?>(null) }
    var trainsInfo by remember { mutableStateOf<GtfsStaticDb.Companion.DbInfo?>(null) }
    var cotralBusInfo by remember { mutableStateOf<GtfsStaticDb.Companion.DbInfo?>(null) }
    var cotralInfo by remember { mutableStateOf<GtfsStaticDb.Companion.DbInfo?>(null) }
    LaunchedEffect(lastCheck?.state?.isFinished) {
        dbInfo = withContext(Dispatchers.IO) { runCatching { GtfsStaticDb.currentInfo(context) }.getOrNull() }
        trainsInfo = withContext(Dispatchers.IO) { runCatching { GtfsStaticDb.currentTrainsInfo(context) }.getOrNull() }
        cotralInfo = withContext(Dispatchers.IO) { runCatching { GtfsStaticDb.currentCotralInfo(context) }.getOrNull() }
        cotralBusInfo = withContext(Dispatchers.IO) { runCatching { GtfsStaticDb.currentCotralBusInfo(context) }.getOrNull() }
    }

    Column(
        Modifier
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = onBack, contentPadding = BackButtonPadding, modifier = Modifier.padding(top = 8.dp)) {
                BackLabel("Indietro")
            }
            Spacer(Modifier.weight(1f))
            // Build di prova (debug, molto più lenta, o release del telefono di prova): un fumetto in
            // alto a destra per non scambiarla per la versione pubblicata.
            when (com.example.bustrack.BuildConfig.BUILD_LABEL) {
                "DEBUG" -> BuildLabelBubble("DEBUG", "Versione di prova, più lenta", Modifier.padding(top = 8.dp))
                "PROVA" -> BuildLabelBubble("PROVA", "Release di prova, non pubblicata", Modifier.padding(top = 8.dp))
            }
        }
        Text("Impostazioni", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(start = 4.dp))

        val home by settings.homePlace.collectAsStateWithLifecycle()
        val work by settings.workPlace.collectAsStateWithLifecycle()
        var editing by remember { mutableStateOf<String?>(null) }
        SettingsGroup("Luoghi", note = "Compaiono come prime mete nella scheda Nav (non quello a meno di 1 km da dove ti trovi).") {
            FavoritePlaceRow("Casa", rememberVectorPainter(Icons.Filled.Home), home,
                onEdit = { editing = "Casa" }, onClear = { settings.setHomePlace(null) })
            RowDivider()
            FavoritePlaceRow("Lavoro", painterResource(R.drawable.ic_work), work,
                onEdit = { editing = "Lavoro" }, onClear = { settings.setWorkPlace(null) })
        }
        editing?.let { which ->
            PlacePickerDialog(
                title = "Imposta $which",
                onPick = { place ->
                    if (which == "Casa") settings.setHomePlace(place) else settings.setWorkPlace(place)
                    editing = null
                },
                onDismiss = { editing = null },
            )
        }

        RemindersSection(home, work)

        val favoriteAlerts by settings.favoriteAlerts.collectAsStateWithLifecycle()
        var hasPermission by remember {
            mutableStateOf(
                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
            )
        }
        val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
        ) { hasPermission = it }
        SettingsGroup("Fermate e avvisi") {
            SettingsRow(
                "Raggio delle fermate vicine",
                icon = rememberVectorPainter(Icons.Filled.LocationOn),
                below = {
                    val options = AppSettings.RADIUS_OPTIONS
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        options.forEachIndexed { i, m ->
                            SegmentedButton(
                                selected = radius == m,
                                onClick = { settings.setNearbyRadius(m) },
                                shape = SegmentedButtonDefaults.itemShape(i, options.size),
                                icon = {},
                                contentPadding = PaddingValues(horizontal = 4.dp),
                                label = { Text(AppSettings.formatDistance(m), maxLines = 1) },
                            )
                        }
                    }
                },
                belowWide = true,
            )
            RowDivider()
            SettingsRow(
                "Avviso di arrivo",
                icon = rememberVectorPainter(Icons.Filled.Notifications),
                subtitle = "Minuti proposti toccando la campanella",
                below = {
                    val options = AppSettings.THRESHOLD_OPTIONS
                    MultiChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        options.forEachIndexed { i, m ->
                            SegmentedButton(
                                checked = m in thresholds,
                                onCheckedChange = { settings.toggleThreshold(m) },
                                shape = SegmentedButtonDefaults.itemShape(i, options.size),
                                icon = {},
                                contentPadding = PaddingValues(horizontal = 4.dp),
                                label = { Text("$m", maxLines = 1) },
                            )
                        }
                    }
                },
                belowWide = true,
            )
            RowDivider()
            fun toggleAlerts(on: Boolean) {
                settings.setFavoriteAlerts(on)
                if (on) {
                    com.example.bustrack.watch.FavoriteAlertsWorker.schedule(context)
                    if (!hasPermission) permissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    com.example.bustrack.watch.FavoriteAlertsWorker.cancel(context)
                }
            }
            SettingsRow(
                "Avvisi sulle tue linee",
                icon = rememberVectorPainter(Icons.Filled.Warning),
                subtitle = "Scioperi e deviazioni sui tuoi preferiti",
                onClick = { toggleAlerts(!favoriteAlerts) },
                trailing = { Switch(checked = favoriteAlerts, onCheckedChange = ::toggleAlerts) },
                below = if (favoriteAlerts && !hasPermission) {
                    {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Le notifiche dell'app non sono consentite.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { permissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS) }) {
                                Text("Consenti")
                            }
                        }
                    }
                } else null,
            )
        }

        val running = lastCheck?.state == WorkInfo.State.RUNNING || lastCheck?.state == WorkInfo.State.ENQUEUED
        SettingsGroup(
            "Orari",
            note = "L'app controlla ogni giorno se ci sono orari nuovi. Circa 48 MB per bus e metro, 14 MB per i treni, 34 MB per i bus Cotral.",
        ) {
            val info = dbInfo
            SettingsRow(
                "Bus, tram e metro",
                icon = painterResource(R.drawable.ic_bus),
                subtitle = if (info == null) "Leggo i dati in uso…" else "Validi fino al ${formatYmd(info.feedEndDate)} · Roma Mobilità",
            )
            trainsInfo?.let { t ->
                RowDivider()
                SettingsRow("Treni FL", icon = painterResource(R.drawable.ic_train), subtitle = "Validi fino al ${formatYmd(t.feedEndDate)} · Trenitalia")
            }
            cotralInfo?.let { c ->
                RowDivider()
                SettingsRow("Roma-Lido e Roma-Viterbo", icon = painterResource(R.drawable.ic_train), subtitle = "Valide fino al ${formatYmd(c.feedEndDate)} · Cotral")
            }
            cotralBusInfo?.let { b ->
                RowDivider()
                SettingsRow("Bus Cotral da e per Roma", icon = painterResource(R.drawable.ic_bus), subtitle = "Validi fino al ${formatYmd(b.feedEndDate)} · Cotral")
            }
            RowDivider()
            SettingsRow(
                "Scarica solo in Wi‑Fi",
                icon = painterResource(R.drawable.ic_wifi),
                subtitle = "Tranne se stanno per scadere",
                onClick = { settings.setGtfsWifiOnly(!wifiOnly) },
                trailing = { Switch(checked = wifiOnly, onCheckedChange = settings::setGtfsWifiOnly) },
            )
            RowDivider()
            SettingsRow(
                "Controlla aggiornamenti ora",
                icon = painterResource(R.drawable.ic_refresh),
                subtitle = checkMessage(lastCheck),
                titleColor = MaterialTheme.colorScheme.primary,
                enabled = !running,
                onClick = { GtfsUpdateWorker.runNow(context, force = false) },
                trailing = if (running) {
                    { androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
                } else null,
            )
        }

        AppVersionSection(onShow)
        BackupSection()

        var sources by remember { mutableStateOf(false) }
        SettingsGroup("Informazioni") {
            SettingsRow(
                "Fonti dei dati",
                icon = rememberVectorPainter(Icons.AutoMirrored.Filled.List),
                subtitle = "Roma Mobilità, Trenitalia, Cotral, OpenStreetMap",
                onClick = { sources = !sources },
                trailing = {
                    Icon(
                        if (sources) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                        contentDescription = if (sources) "Chiudi" else "Apri",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                below = if (sources) {
                    {
                        Text(
                            "Orari, fermate, posizioni dei mezzi e avvisi: Roma Mobilità (dati aperti GTFS e GTFS-Realtime).\n\n" +
                                "Treni FL: orario ufficiale Trenitalia in NeTEx dal Punto di Accesso Nazionale (NAP); " +
                                "ritardi e binari da ViaggiaTreno; avvisi dall'infomobilità Trenitalia.\n\n" +
                                "Ferrovie Roma-Lido e Roma-Viterbo: orario Cotral (GTFS ferroviario).\n\n" +
                                "Bus Cotral da e per Roma: orario Cotral (GTFS dei bus, pagina Open Data di cotralspa.it); " +
                                "ritardi e numero del bus dalla pagina \"Bus in tempo reale\" di cotralspa.it.\n\n" +
                                "Mappa: © OpenStreetMap contributors, stile e servizio OpenFreeMap, visualizzazione MapLibre.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else null,
            )
        }
    }
}

/** Riga di Casa o Lavoro: indirizzo impostato (o "Non impostato"); toccandola si cambia, la X lo rimuove. */
@Composable
private fun FavoritePlaceRow(
    label: String,
    icon: androidx.compose.ui.graphics.painter.Painter,
    place: com.example.bustrack.ui.Place?,
    onEdit: () -> Unit,
    onClear: () -> Unit,
) {
    SettingsRow(
        label,
        icon = icon,
        subtitle = place?.let { listOfNotNull(it.name, it.detail).joinToString(" · ") } ?: "Non impostato: tocca per sceglierlo",
        onClick = onEdit,
        trailing = if (place != null) {
            {
                androidx.compose.material3.IconButton(onClick = onClear) {
                    Icon(Icons.Filled.Close, contentDescription = "Rimuovi $label", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else null,
    )
}

/** Perché «Usa la posizione attuale» non ha dato una posizione. */
internal enum class HereProblem(val message: String, val action: String) {
    NO_PERMISSION("L'app non ha il permesso di usare la posizione.", "Consenti"),
    DENIED("Permesso della posizione negato: si può concedere dalle impostazioni di Android.", "Apri impostazioni"),
    LOCATION_OFF("La localizzazione del telefono è spenta.", "Attiva"),
    NO_FIX("Il GPS non ha risposto in 10 secondi: riprova (meglio all'aperto) o cerca l'indirizzo.", "Riprova"),
}

@Composable
private fun HereProblemNote(problem: HereProblem, onAction: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(
            problem.message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onAction) { Text(problem.action) }
    }
}

/**
 * Scelta di un luogo (Casa, Lavoro, meta di un promemoria): si cerca un indirizzo o una fermata
 * (stessi suggerimenti della scheda Nav), si sceglie fra le mete recenti o, con [allowHere], si usa
 * la posizione attuale.
 */
@Composable
internal fun PlacePickerDialog(
    title: String,
    onPick: (com.example.bustrack.ui.Place) -> Unit,
    onDismiss: () -> Unit,
    allowHere: Boolean = true,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val nav = remember { com.example.bustrack.ui.NavigationModel.get(context.applicationContext as android.app.Application) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<com.example.bustrack.ui.Place>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // Perché «Usa la posizione attuale» non ha dato una posizione (null = nessun problema).
    var hereProblem by remember { mutableStateOf<HereProblem?>(null) }
    var locating by remember { mutableStateOf(false) }
    fun useHere() {
        hereProblem = when {
            !context.hasLocationPermission() -> HereProblem.NO_PERMISSION
            !context.isLocationEnabled() -> HereProblem.LOCATION_OFF
            else -> null
        }
        if (hereProblem != null) return
        scope.launch {
            locating = true
            val here = context.currentLocation(maxAgeMs = 60_000, timeoutMs = 10_000)
            locating = false
            if (here != null) onPick(nav.describePoint(here.latitude, here.longitude))
            else hereProblem = HereProblem.NO_FIX
        }
    }
    val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { granted -> if (granted.values.any { it }) useHere() else hereProblem = HereProblem.DENIED }
    LaunchedEffect(query) {
        if (query.trim().length < 2) { results = emptyList(); return@LaunchedEffect }
        kotlinx.coroutines.delay(300)
        busy = true
        results = runCatching { nav.searchPlaces(query) }.getOrDefault(emptyList())
        busy = false
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                androidx.compose.material3.OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Indirizzo, luogo o fermata") },
                    singleLine = true,
                    shape = CardCorner,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (allowHere) TextButton(onClick = ::useHere, enabled = !locating) {
                    Text(if (locating) "Cerco la posizione…" else "Usa la posizione attuale")
                }
                hereProblem?.let { problem ->
                    HereProblemNote(
                        problem,
                        onAction = {
                            when (problem) {
                                HereProblem.NO_PERMISSION -> permissionLauncher.launch(arrayOf(
                                    android.Manifest.permission.ACCESS_FINE_LOCATION,
                                    android.Manifest.permission.ACCESS_COARSE_LOCATION,
                                ))
                                HereProblem.DENIED -> context.startActivity(
                                    android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                        .setData(android.net.Uri.fromParts("package", context.packageName, null))
                                )
                                HereProblem.LOCATION_OFF -> context.startActivity(
                                    android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                                )
                                HereProblem.NO_FIX -> useHere()
                            }
                        },
                    )
                }
                if (busy) Text("Cerco…", style = MaterialTheme.typography.bodySmall)
                // Senza testo: mete dei viaggi frequenti e luoghi cercati di recente nella scheda Nav.
                val suggestions = if (query.trim().length >= 2) results else remember {
                    val frequent = com.example.bustrack.ui.NavFrequent.get(context).top.value.map { it.to }
                    val recent = com.example.bustrack.ui.NavRecents.get(context).items.value
                    (frequent + recent).filter { it.kind != com.example.bustrack.ui.PlaceKind.MY_LOCATION }
                        .distinctBy { it.name to it.detail }.take(8)
                }
                if (query.isBlank() && suggestions.isNotEmpty()) {
                    Text("Recenti", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                Column(Modifier.verticalScroll(rememberScrollState()).height(260.dp)) {
                    suggestions.forEach { p ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clickable { onPick(p) }
                                .padding(vertical = 8.dp),
                        ) {
                            Text(p.name, style = MaterialTheme.typography.bodyLarge)
                            p.detail?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annulla") } },
    )
}

/** Versione installata, controllo manuale degli aggiornamenti su GitHub, novità e funzioni. */
@Composable
private fun AppVersionSection(onShow: (com.example.bustrack.ui.AppIntro.Show) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val installed = remember { com.example.bustrack.update.UpdateChecker.installedVersion(context) }
    var message by remember { mutableStateOf<String?>(null) }
    var url by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    SettingsGroup("App") {
        SettingsRow(
            "Bus Track $installed",
            icon = rememberVectorPainter(Icons.Filled.Info),
            subtitle = if (checking) "Controllo…" else message ?: "Tocca per cercare aggiornamenti",
            enabled = !checking,
            onClick = {
                checking = true
                scope.launch {
                    val latest = com.example.bustrack.update.UpdateChecker.check(context, force = true)
                    checking = false
                    when {
                        latest == null -> { message = "GitHub non raggiungibile: riprova più tardi"; url = null }
                        com.example.bustrack.update.UpdateChecker.isNewer(latest.version, installed) -> {
                            message = "Disponibile la versione ${latest.version}"; url = latest.url
                        }
                        else -> { message = "Hai l'ultima versione"; url = null }
                    }
                }
            },
            trailing = url?.let { u ->
                {
                    FilledTonalButton(onClick = {
                        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u)))
                    }) { Text("Scarica") }
                }
            },
        )
        RowDivider()
        SettingsRow(
            "Novità delle versioni",
            icon = rememberVectorPainter(Icons.Filled.Star),
            onClick = { onShow(com.example.bustrack.ui.AppIntro.Show.Changelog) },
            trailing = { Chevron() },
        )
        RowDivider()
        SettingsRow(
            "Funzioni dell'app",
            icon = rememberVectorPainter(Icons.Filled.PlayArrow),
            onClick = { onShow(com.example.bustrack.ui.AppIntro.Show.Tour(fromSettings = true)) },
            trailing = { Chevron() },
        )
    }
}

/** Esporta e importa le impostazioni in un file ([Backup]). */
@Composable
private fun BackupSection() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var importUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val exportLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            message = runCatching { withContext(Dispatchers.IO) { Backup.export(context, uri) } }
                .fold({ "Salvate ${it.values} voci nel file" }, { "Non riesco a salvare il file: ${it.message}" })
        }
    }
    val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri -> importUri = uri }
    SettingsGroup("Backup", note = message ?: "Preferiti, Casa e Lavoro, promemoria, viaggi frequenti e impostazioni: per cambiare telefono o reinstallare.") {
        SettingsRow(
            "Esporta in un file",
            icon = rememberVectorPainter(Icons.Filled.Share),
            onClick = {
                val day = java.time.LocalDate.now().toString()
                exportLauncher.launch("bustrack-impostazioni-$day.json")
            },
        )
        RowDivider()
        SettingsRow(
            "Importa da un file",
            icon = rememberVectorPainter(Icons.Filled.Refresh),
            subtitle = "Sostituisce le impostazioni attuali",
            onClick = { importLauncher.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) },
        )
    }
    importUri?.let { uri ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { importUri = null },
            title = { Text("Importare le impostazioni?") },
            text = { Text("Preferiti, Casa e Lavoro, promemoria, viaggi frequenti e impostazioni di questo telefono saranno sostituiti da quelli del file. Poi l'app si riapre.") },
            confirmButton = {
                TextButton(onClick = {
                    importUri = null
                    scope.launch {
                        val result = runCatching { withContext(Dispatchers.IO) { Backup.import(context, uri) } }
                        result.onSuccess { Backup.restart(context) }
                            .onFailure { message = it.message ?: "Non riesco a leggere il file." }
                    }
                }) { Text("Importa") }
            },
            dismissButton = { TextButton(onClick = { importUri = null }) { Text("Annulla") } },
        )
    }
}

@Composable
private fun Chevron() = Icon(
    Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null,
    tint = MaterialTheme.colorScheme.onSurfaceVariant,
)

/** Esito dell'ultimo controllo chiesto a mano. */
private fun checkMessage(info: WorkInfo?): String? = when (info?.state) {
    null, WorkInfo.State.CANCELLED -> null
    WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> "Controllo in attesa della rete…"
    WorkInfo.State.RUNNING -> "Controllo in corso… se ci sono orari nuovi li scarico e li preparo (circa un minuto)."
    WorkInfo.State.SUCCEEDED -> when (info.outputData.getString(GtfsUpdateWorker.KEY_OUTCOME)) {
        GtfsUpdateWorker.OUTCOME_UPDATED -> "Orari aggiornati."
        GtfsUpdateWorker.OUTCOME_WAITING_WIFI -> "Ci sono orari nuovi: li scarico appena sei in Wi‑Fi."
        else -> "Gli orari sono già aggiornati."
    }
    WorkInfo.State.FAILED -> "Controllo non riuscito: riprova più tardi."
}

/** "20261231" → "31/12/2026". */
private fun formatYmd(yyyymmdd: String): String =
    if (yyyymmdd.length == 8) "${yyyymmdd.substring(6, 8)}/${yyyymmdd.substring(4, 6)}/${yyyymmdd.substring(0, 4)}"
    else "data sconosciuta"

/** Fumetto (con la punta in basso a sinistra) che segnala una build di prova: "DEBUG" o "PROVA". */
@Composable
private fun BuildLabelBubble(label: String, detail: String, modifier: Modifier = Modifier) {
    val tail = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.toPx() }
    val radius = with(androidx.compose.ui.platform.LocalDensity.current) { 14.dp.toPx() }
    val shape = androidx.compose.foundation.shape.GenericShape { size, _ ->
        // Corpo arrotondato sopra, punta che scende a sinistra.
        val body = size.height - tail
        addRoundRect(
            androidx.compose.ui.geometry.RoundRect(
                0f, 0f, size.width, body,
                androidx.compose.ui.geometry.CornerRadius(radius, radius),
            )
        )
        moveTo(radius, body - 1f)
        lineTo(radius * 0.6f, size.height)
        lineTo(radius + tail * 1.6f, body - 1f)
        close()
    }
    androidx.compose.material3.Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = modifier,
    ) {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 6.dp + with(androidx.compose.ui.platform.LocalDensity.current) { tail.toDp() })) {
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            Text(detail, style = MaterialTheme.typography.labelSmall)
        }
    }
}
