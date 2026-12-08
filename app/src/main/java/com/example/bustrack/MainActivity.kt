package com.example.bustrack

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.bustrack.gtfs.update.GtfsUpdateWorker
import com.example.bustrack.ui.BusTrackApp
import com.example.bustrack.ui.theme.BusTrackTheme
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

class MainActivity : ComponentActivity() {
    /** Permesso delle notifiche (nuove versioni, avvisi sui preferiti, navigazione): chiesto all'avvio. */
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        android.util.Log.i("BusTrack", "Permesso notifiche: ${if (granted) "concesso" else "negato"}")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Presentazione delle funzioni (primo avvio) o novità (dopo un aggiornamento), finché non si chiude.
        val intro = com.example.bustrack.ui.AppIntro.pending(this)
        // Permesso delle notifiche: se manca, si chiede all'apertura (non dopo una rotazione), oppure
        // alla chiusura della presentazione o delle novità; dopo due rifiuti Android non mostra più la
        // richiesta e resta il tasto "Consenti" nelle impostazioni.
        if (savedInstanceState == null && intro == null) askNotifications()
        // Aperta dal widget: mostra gli arrivi di quella fermata (vedi BusTrackApp).
        if (savedInstanceState == null) intent?.getStringExtra(EXTRA_OPEN_STOP_ID)?.let { PendingStopOpen.stopId.value = it }
        // Aperta da una notifica di avviso: scheda Avvisi.
        if (savedInstanceState == null && intent?.getBooleanExtra(EXTRA_OPEN_ALERTS, false) == true) PendingStopOpen.alerts.value = true
        // Aperta dalla notifica della navigazione: scheda Nav.
        if (savedInstanceState == null && intent?.getBooleanExtra(EXTRA_OPEN_NAV, false) == true) PendingStopOpen.nav.value = true
        // Aperta da una scorciatoia dell'icona ("Vai a casa", "Vai a lavoro"): percorsi verso lì.
        if (savedInstanceState == null) intent?.getStringExtra(EXTRA_NAV_TO)?.let {
            PendingStopOpen.navStart.value = intent.getBooleanExtra(EXTRA_NAV_START, false)
            PendingStopOpen.navFrom.value = intent.getStringExtra(EXTRA_NAV_FROM)
            PendingStopOpen.navTo.value = it
        }
        // Scorciatoie dell'icona allineate a Casa e Lavoro impostati.
        com.example.bustrack.settings.AppSettings.get(this).let { s ->
            com.example.bustrack.navigation.NavShortcuts.update(this, s.homePlace.value, s.workPlace.value)
        }
        // Notifiche dei nuovi avvisi sulle linee e fermate preferite (se attive nelle impostazioni).
        if (com.example.bustrack.settings.AppSettings.get(this).favoriteAlerts.value) {
            com.example.bustrack.watch.FavoriteAlertsWorker.schedule(this)
        }
        enableEdgeToEdge()
        // Nuova versione dell'app su GitHub (al massimo ogni 12 ore): proposta nella Home.
        lifecycleScope.launch { com.example.bustrack.update.UpdateChecker.check(this@MainActivity) }
        // Controllo giornaliero di nuovi orari e fermate di Roma Mobilità (se già pianificato non cambia nulla).
        GtfsUpdateWorker.schedule(this)
        // Controllo giornaliero di nuove versioni dell'app, anche senza aprirla (notifica una volta per versione).
        com.example.bustrack.update.AppUpdateWorker.schedule(this)
        // Sveglie dei promemoria per uscire (se l'app è stata aggiornata o il telefono riavviato).
        com.example.bustrack.navigation.DepartureReminders.reschedule(this)
        setContent {
            BusTrackTheme {
                var shown by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(intro) }
                androidx.compose.foundation.layout.Box {
                    BusTrackApp()
                    // Chiusa con dissolvenza; l'ultimo contenuto resta durante l'animazione.
                    val last = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(intro) }
                    shown?.let { last.value = it }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = shown != null,
                        enter = androidx.compose.animation.EnterTransition.None,
                        exit = androidx.compose.animation.fadeOut() +
                            androidx.compose.animation.slideOutVertically { it / 8 },
                    ) {
                        last.value?.let { show ->
                            com.example.bustrack.ui.AppIntroScreen(show) {
                                com.example.bustrack.ui.AppIntro.markSeen(this@MainActivity)
                                shown = null
                                askNotifications()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun askNotifications() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onStop() {
        super.onStop()
        // Uscendo dall'app (es. verso la schermata principale) i widget si aggiornano subito.
        com.example.bustrack.widget.StopWidgetWorker.runNowIfAny(this)
    }

    override fun onResume() {
        super.onResume()
        // Motore dei percorsi preparato all'apertura (e al ritorno nell'app, se intanto è cambiato
        // il giorno): la prima ricerca del giorno nel navigatore non aspetta i ~8 s della
        // costruzione degli orari. Dopo un attimo, per non rallentare l'apertura; se è già pronto
        // non fa nulla.
        lifecycleScope.launch {
            kotlinx.coroutines.delay(ENGINE_PREPARE_DELAY_MS)
            com.example.bustrack.ui.NavigationModel.get(application).prepareEngine()
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_OPEN_STOP_ID)?.let { PendingStopOpen.stopId.value = it }
        if (intent.getBooleanExtra(EXTRA_OPEN_ALERTS, false)) PendingStopOpen.alerts.value = true
        if (intent.getBooleanExtra(EXTRA_OPEN_NAV, false)) PendingStopOpen.nav.value = true
        intent.getStringExtra(EXTRA_NAV_TO)?.let {
            PendingStopOpen.navStart.value = intent.getBooleanExtra(EXTRA_NAV_START, false)
            PendingStopOpen.navFrom.value = intent.getStringExtra(EXTRA_NAV_FROM)
            PendingStopOpen.navTo.value = it
        }
    }

    companion object {
        /** Attesa dopo l'apertura prima di preparare il motore dei percorsi (lascia finire l'animazione). */
        private const val ENGINE_PREPARE_DELAY_MS = 1_500L
        /** Id della fermata da aprire all'avvio (dal widget). */
        const val EXTRA_OPEN_STOP_ID = "open_stop_id"
        /** Apre la scheda Avvisi (dalle notifiche degli avvisi sui preferiti). */
        const val EXTRA_OPEN_ALERTS = "open_alerts"
        /** Apre la scheda Nav (dalla notifica della navigazione). */
        const val EXTRA_OPEN_NAV = "open_nav"
        /** Naviga verso Casa ("home") o Lavoro ("work"), dalle scorciatoie dell'icona. */
        const val EXTRA_NAV_TO = "nav_to"
        /** Con [EXTRA_NAV_TO]: avvia subito la navigazione col percorso consigliato (dai promemoria). */
        const val EXTRA_NAV_START = "nav_start"
        /** Con [EXTRA_NAV_TO]: partenza da Casa ("home") o Lavoro ("work") invece che dalla posizione. */
        const val EXTRA_NAV_FROM = "nav_from"
    }
}

/** Pagine da aprire chieste da fuori (widget, notifiche); BusTrackApp le apre e le azzera. */
object PendingStopOpen {
    val stopId = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val alerts = kotlinx.coroutines.flow.MutableStateFlow(false)
    val nav = kotlinx.coroutines.flow.MutableStateFlow(false)
    val navTo = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** Con [navTo]: avviare la navigazione appena c'è il percorso. */
    val navStart = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** Con [navTo]: partenza da Casa o Lavoro ("home"/"work"); null = posizione attuale. */
    val navFrom = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
}
