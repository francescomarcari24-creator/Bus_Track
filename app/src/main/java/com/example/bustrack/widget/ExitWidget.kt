package com.example.bustrack.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.example.bustrack.MainActivity
import com.example.bustrack.R
import com.example.bustrack.navigation.DepartureReminders
import com.example.bustrack.navigation.NavShortcuts
import com.example.bustrack.settings.SettingsActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Widget "Prossima uscita": il prossimo promemoria per uscire attivo, con l'ora a cui uscire e il
 * primo mezzo quando il percorso è già calcolato (dalle 2 ore prima dell'arrivo), altrimenti l'ora
 * in cui partirà il calcolo. Non calcola nulla da sé: lo aggiornano i promemoria (a ogni calcolo e
 * modifica) e il giro dei widget ogni 15 minuti. Toccandolo si apre il navigatore verso la meta
 * (o le impostazioni, se non ci sono promemoria).
 */
class ExitWidget : GlanceAppWidget() {

    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent { GlanceTheme { Content(currentState()) } }
    }

    @Composable
    private fun Content(prefs: Preferences) {
        val context = androidx.glance.LocalContext.current
        val to = prefs[KEY_TO]
        val open = actionStartActivity(
            if (to == null) Intent(context, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            else Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_NAV_TO, to)
                .putExtra(MainActivity.EXTRA_NAV_FROM, prefs[KEY_FROM])
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        Column(
            GlanceModifier
                .fillMaxSize()
                .appWidgetBackground()
                .cornerRadius(24.dp)
                .background(GlanceTheme.colors.widgetBackground)
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .clickable(open),
        ) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (to == null) {
                    // Nessun promemoria: orologio, non l'icona di Casa o Lavoro.
                    Image(
                        ImageProvider(R.drawable.ic_schedule),
                        contentDescription = null,
                        colorFilter = androidx.glance.ColorFilter.tint(GlanceTheme.colors.primary),
                        modifier = GlanceModifier.size(24.dp),
                    )
                } else if (to != NavShortcuts.HOME && to != NavShortcuts.WORK) {
                    // Luogo scelto nel promemoria (né Casa né Lavoro).
                    Image(
                        ImageProvider(R.drawable.ic_map),
                        contentDescription = null,
                        colorFilter = androidx.glance.ColorFilter.tint(GlanceTheme.colors.primary),
                        modifier = GlanceModifier.size(24.dp),
                    )
                } else {
                    Image(
                        ImageProvider(if (to == NavShortcuts.HOME) R.drawable.ic_shortcut_home else R.drawable.ic_shortcut_work),
                        contentDescription = null,
                        modifier = GlanceModifier.size(24.dp),
                    )
                }
                Spacer(GlanceModifier.width(8.dp))
                Text(
                    prefs[KEY_TITLE] ?: "Prossima uscita",
                    maxLines = 1,
                    style = TextStyle(fontWeight = FontWeight.Bold, fontSize = 15.sp, color = GlanceTheme.colors.onSurface),
                )
            }
            Spacer(GlanceModifier.height(6.dp))
            val dep = prefs[KEY_DEPARTURE]
            if (dep != null) {
                Text(
                    "Esci alle ${HHMM.format(Instant.ofEpochSecond(dep))}",
                    style = TextStyle(fontWeight = FontWeight.Bold, fontSize = 18.sp, color = GlanceTheme.colors.primary),
                )
            }
            prefs[KEY_TEXT]?.let {
                Text(it, maxLines = 2, style = TextStyle(fontSize = 13.sp, color = GlanceTheme.colors.onSurface))
            }
            prefs[KEY_ALERT]?.let {
                Spacer(GlanceModifier.height(2.dp))
                Text("⚠ $it", maxLines = 2, style = TextStyle(fontSize = 12.sp, color = GlanceTheme.colors.error))
            }
        }
    }

    companion object {
        private val KEY_TO = stringPreferencesKey("to")
        private val KEY_FROM = stringPreferencesKey("from")
        private val KEY_TITLE = stringPreferencesKey("title")
        private val KEY_DEPARTURE = longPreferencesKey("departure")
        private val KEY_TEXT = stringPreferencesKey("text")
        private val KEY_ALERT = stringPreferencesKey("alert")
        private val ROME: ZoneId = ZoneId.of("Europe/Rome")
        private val HHMM = DateTimeFormatter.ofPattern("HH:mm").withZone(ROME)
        private val DAY = DateTimeFormatter.ofPattern("EEE d", Locale.ITALY).withZone(ROME)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /** "oggi", "domani" o "lun 8". */
        internal fun dayLabel(epoch: Long, now: Long): String {
            val d = Instant.ofEpochSecond(epoch).atZone(ROME).toLocalDate()
            val today = Instant.ofEpochSecond(now).atZone(ROME).toLocalDate()
            return when (d) {
                today -> "oggi"
                today.plusDays(1) -> "domani"
                else -> DAY.format(Instant.ofEpochSecond(epoch))
            }
        }

        /** Aggiorna i widget senza aspettare (dai promemoria). */
        fun refreshAsync(context: Context) {
            val app = context.applicationContext
            scope.launch { runCatching { refresh(app) } }
        }

        suspend fun refresh(context: Context) {
            val ids = GlanceAppWidgetManager(context).getGlanceIds(ExitWidget::class.java)
            if (ids.isEmpty()) return
            val now = System.currentTimeMillis() / 1000
            val next = DepartureReminders.next(context, now)
            val plan = next?.let { (r, target) -> DepartureReminders.plan(context, r.id, target) }
                ?.takeIf { it.departure >= now - 10 * 60 }
            for (id in ids) {
                updateAppWidgetState(context, PreferencesGlanceStateDefinition, id) { p ->
                    p.toMutablePreferences().apply {
                        remove(KEY_DEPARTURE); remove(KEY_ALERT); remove(KEY_FROM)
                        if (next == null) {
                            remove(KEY_TO)
                            this[KEY_TITLE] = "Prossima uscita"
                            this[KEY_TEXT] = "Nessun promemoria attivo: aggiungine uno in Impostazioni → Promemoria per uscire"
                        } else {
                            val (r, target) = next
                            this[KEY_TO] = DepartureReminders.navTarget(r)
                            r.from.takeIf { it != com.example.bustrack.navigation.DepartureReminder.FROM_HERE }?.let { this[KEY_FROM] = it }
                            this[KEY_TITLE] = "${DepartureReminders.destName(r)} entro le ${HHMM.format(Instant.ofEpochSecond(target))} · ${dayLabel(target, now)}"
                            if (plan != null) {
                                this[KEY_DEPARTURE] = plan.departure
                                this[KEY_TEXT] = plan.text
                                plan.alert?.let { this[KEY_ALERT] = it }
                            } else {
                                val start = target - DepartureReminders.WINDOW_SEC
                                this[KEY_TEXT] = if (start > now) "Il percorso si calcola alle ${HHMM.format(Instant.ofEpochSecond(start))}, con i ritardi del momento"
                                else "Calcolo il percorso…"
                            }
                        }
                    }
                }
                ExitWidget().update(context, id)
            }
        }
    }
}

class ExitWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ExitWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        StopWidgetWorker.schedule(context)
        ExitWidget.refreshAsync(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        if (!StopWidgetWorker.anyWidget(context)) StopWidgetWorker.cancel(context)
    }
}
