package com.example.bustrack.settings

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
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
            .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
    ) {
        TextButton(onClick = onBack, contentPadding = BackButtonPadding, modifier = Modifier.padding(top = 8.dp)) {
            BackLabel("Indietro")
        }
        Text("Impostazioni", style = MaterialTheme.typography.headlineSmall)

        Section("Luoghi della navigazione")
        Text(
            "Compaiono come prime mete nella scheda Nav (non quello a meno di 1 km da dove ti trovi)",
            style = MaterialTheme.typography.bodyMedium,
        )
        val home by settings.homePlace.collectAsStateWithLifecycle()
        val work by settings.workPlace.collectAsStateWithLifecycle()
        var editing by remember { mutableStateOf<String?>(null) }
        FavoritePlaceRow("Casa", home, onEdit = { editing = "Casa" }, onClear = { settings.setHomePlace(null) })
        FavoritePlaceRow("Lavoro", work, onEdit = { editing = "Lavoro" }, onClear = { settings.setWorkPlace(null) })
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

        Section("Promemoria per uscire")
        RemindersSection(home, work)

        Section("Fermate vicine")
        Text("Raggio di ricerca", style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppSettings.RADIUS_OPTIONS.forEach { m ->
                FilterChip(
                    selected = radius == m,
                    onClick = { settings.setNearbyRadius(m) },
                    label = { Text(AppSettings.formatDistance(m)) },
                )
            }
        }

        Section("Avviso di arrivo")
        Text(
            "Minuti di preavviso proposti toccando la campanella di un passaggio",
            style = MaterialTheme.typography.bodyMedium,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppSettings.THRESHOLD_OPTIONS.forEach { m ->
                FilterChip(
                    selected = m in thresholds,
                    onClick = { settings.toggleThreshold(m) },
                    label = { Text("$m min") },
                )
            }
        }

        Section("Avvisi sulle tue linee")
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
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Notifica i nuovi avvisi", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Deviazioni, scioperi o fermate soppresse sulle linee e fermate preferite. " +
                        "Controllo ogni 15 minuti.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = favoriteAlerts,
                onCheckedChange = { on ->
                    settings.setFavoriteAlerts(on)
                    if (on) {
                        com.example.bustrack.watch.FavoriteAlertsWorker.schedule(context)
                        if (!hasPermission) permissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        com.example.bustrack.watch.FavoriteAlertsWorker.cancel(context)
                    }
                },
            )
        }
        if (favoriteAlerts && !hasPermission) {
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

        Section("Orari e fermate")
        Card(Modifier.fillMaxWidth(), shape = CardCorner) {
            Column(Modifier.padding(16.dp)) {
                val info = dbInfo
                Text(
                    if (info == null) "Leggo i dati in uso…"
                    else "Dati validi fino al ${formatYmd(info.feedEndDate)}",
                    style = MaterialTheme.typography.titleSmall,
                )
                info?.builtAt?.takeIf { it.length >= 10 }?.let {
                    Text(
                        "Preparati il ${it.substring(8, 10)}/${it.substring(5, 7)}/${it.substring(0, 4)} · " +
                            "l'app controlla ogni giorno se Roma Mobilità ne ha pubblicati di nuovi",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Card(Modifier.fillMaxWidth(), shape = CardCorner) {
            Column(Modifier.padding(16.dp)) {
                val info = trainsInfo
                Text(
                    if (info == null) "Treni FL: leggo i dati in uso…"
                    else "Treni FL validi fino al ${formatYmd(info.feedEndDate)}",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    "Orario ufficiale Trenitalia · l'app controlla ogni giorno se ne è uscito uno nuovo",
                    style = MaterialTheme.typography.bodySmall,
                )
                cotralInfo?.let { cotral ->
                    Text(
                        "Roma-Lido e Roma-Viterbo valide fino al ${formatYmd(cotral.feedEndDate)}",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Text(
                        "Orario Cotral · l'app lo riscarica ogni giorno",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                cotralBusInfo?.let { bus ->
                    Text(
                        "Bus Cotral da e per Roma validi fino al ${formatYmd(bus.feedEndDate)}",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Text(
                        "Orario Cotral · l'app controlla ogni giorno se ne è uscito uno nuovo (~34 MB)",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Scarica i nuovi orari solo in Wi‑Fi", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Circa 48 MB per bus e metro, 14 MB per i treni, 34 MB per i bus Cotral. Se i dati stanno per scadere si scaricano comunque.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = wifiOnly, onCheckedChange = settings::setGtfsWifiOnly)
        }
        Spacer(Modifier.height(8.dp))
        val running = lastCheck?.state == WorkInfo.State.RUNNING || lastCheck?.state == WorkInfo.State.ENQUEUED
        FilledTonalButton(onClick = { GtfsUpdateWorker.runNow(context, force = false) }, enabled = !running) {
            Text("Controlla aggiornamenti ora")
        }
        checkMessage(lastCheck)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
        }

        AppVersionSection(onShow)

        Section("Fonti dei dati")
        Text(
            "Orari, fermate, posizioni dei mezzi e avvisi: Roma Mobilità (dati aperti GTFS e GTFS-Realtime).\n" +
                "Treni FL: orario ufficiale Trenitalia in NeTEx dal Punto di Accesso Nazionale (NAP); " +
                "ritardi e binari da ViaggiaTreno; avvisi dall'infomobilità Trenitalia.\n" +
                "Ferrovie Roma-Lido e Roma-Viterbo: orario Cotral (GTFS ferroviario).\n" +
                "Bus Cotral da e per Roma: orario Cotral (GTFS dei bus, pagina Open Data di cotralspa.it); " +
                "ritardi e numero del bus dalla pagina \"Bus in tempo reale\" di cotralspa.it.\n" +
                "Mappa: © OpenStreetMap contributors, stile e servizio OpenFreeMap, visualizzazione MapLibre.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Riga di Casa o Lavoro: indirizzo impostato (o "Non impostato") e tasti per cambiarlo o rimuoverlo. */
@Composable
private fun FavoritePlaceRow(
    label: String,
    place: com.example.bustrack.ui.Place?,
    onEdit: () -> Unit,
    onClear: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(
                place?.let { listOfNotNull(it.name, it.detail).joinToString(" · ") } ?: "Non impostato",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
        }
        TextButton(onClick = onEdit) { Text(if (place == null) "Imposta" else "Cambia") }
        if (place != null) TextButton(onClick = onClear) { Text("Rimuovi") }
    }
}

/**
 * Scelta di un luogo per Casa o Lavoro: si cerca un indirizzo o una fermata (stessi suggerimenti
 * della scheda Nav) oppure si usa la posizione attuale.
 */
@Composable
private fun PlacePickerDialog(
    title: String,
    onPick: (com.example.bustrack.ui.Place) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val nav = remember { com.example.bustrack.ui.NavigationModel.get(context.applicationContext as android.app.Application) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<com.example.bustrack.ui.Place>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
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
                TextButton(onClick = {
                    scope.launch {
                        busy = true
                        val here = context.currentLocation(maxAgeMs = 60_000, timeoutMs = 10_000)
                        busy = false
                        if (here != null) onPick(nav.describePoint(here.latitude, here.longitude))
                    }
                }) { Text("Usa la posizione attuale") }
                if (busy) Text("Cerco…", style = MaterialTheme.typography.bodySmall)
                Column(Modifier.verticalScroll(rememberScrollState()).height(260.dp)) {
                    results.forEach { p ->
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

/** Versione installata e controllo manuale degli aggiornamenti su GitHub. */
@Composable
private fun AppVersionSection(onShow: (com.example.bustrack.ui.AppIntro.Show) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val installed = remember { com.example.bustrack.update.UpdateChecker.installedVersion(context) }
    var message by remember { mutableStateOf<String?>(null) }
    var url by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    Section("App")
    Text("Versione $installed", style = MaterialTheme.typography.bodyMedium)
    Row(verticalAlignment = Alignment.CenterVertically) {
        FilledTonalButton(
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
        ) { Text(if (checking) "Controllo…" else "Cerca aggiornamenti") }
        url?.let { u ->
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = {
                context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u)))
            }) { Text("Scarica") }
        }
    }
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
        TextButton(onClick = { onShow(com.example.bustrack.ui.AppIntro.Show.Changelog) }) { Text("Novità delle versioni") }
        TextButton(onClick = { onShow(com.example.bustrack.ui.AppIntro.Show.Tour(fromSettings = true)) }) { Text("Funzioni dell'app") }
    }
}

@Composable
private fun Section(title: String) {
    HorizontalDivider(Modifier.padding(top = 20.dp, bottom = 12.dp))
    Text(
        title,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(bottom = 4.dp),
    )
}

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
