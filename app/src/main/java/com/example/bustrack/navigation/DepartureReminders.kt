package com.example.bustrack.navigation

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.bustrack.MainActivity
import com.example.bustrack.R
import com.example.bustrack.settings.AppSettings
import com.example.bustrack.ui.LegView
import com.example.bustrack.ui.NavigationModel
import com.example.bustrack.ui.Place
import com.example.bustrack.ui.PlaceKind
import com.example.bustrack.ui.currentLocation
import com.example.bustrack.ui.lastSavedLocation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Promemoria per uscire: "arrivare a [to] entro [arriveMinute] nei giorni [days], partendo da [from]".
 * [to] è Casa o Lavoro ([NavShortcuts.HOME]/[NavShortcuts.WORK]) oppure [TO_PLACE] (il luogo
 * [toPlace]); [from] Casa, Lavoro o [FROM_HERE] (la posizione al momento del calcolo).
 */
data class DepartureReminder(
    val id: Int,
    val to: String,
    val from: String,
    /** Minuti dalla mezzanotte dell'ora entro cui arrivare. */
    val arriveMinute: Int,
    val days: Set<DayOfWeek>,
    val enabled: Boolean = true,
    /** Minuti di anticipo voluti sull'ora di arrivo (il percorso deve arrivare entro arrivo − margine). */
    val marginMin: Int = 0,
    /** Niente promemoria nei giorni festivi ([Holidays]). */
    val skipHolidays: Boolean = true,
    /** Con [to] = [TO_PLACE]: il luogo da raggiungere. */
    val toPlace: Place? = null,
) {
    companion object {
        const val FROM_HERE = "here"
        const val TO_PLACE = "place"
    }
}

/**
 * Promemoria per uscire: elenco salvato, sveglie di sistema e regole del calcolo.
 *
 * Per ogni promemoria attivo c'è una sveglia (AlarmManager): due ore prima dell'arrivo voluto si
 * calcola il percorso "arriva entro" ([NavigationModel.journeyArrivingBy], coi dati live vicino
 * all'ora), poi si ricalcola 20 minuti prima e un minuto prima della partenza consigliata, così i
 * ritardi spostano l'avviso. All'ora di uscire: notifica "Esci adesso" che apre il navigatore verso
 * la meta. Una notifica per ogni volta (giorno) del promemoria.
 */
object DepartureReminders {
    private const val TAG = "BusTrack"
    private const val PREFS = "departure_reminders"
    private const val KEY_LIST = "list"
    private const val KEY_DONE = "done_"
    private const val KEY_PLAN = "plan_"
    const val CHANNEL = "departure_reminders"
    private val ROME: ZoneId = ZoneId.of("Europe/Rome")

    /** Il calcolo parte questi secondi prima dell'arrivo voluto. */
    const val WINDOW_SEC = 2 * 3600L

    @Volatile private var flow: MutableStateFlow<List<DepartureReminder>>? = null

    private fun flow(context: Context): MutableStateFlow<List<DepartureReminder>> =
        flow ?: synchronized(this) { flow ?: MutableStateFlow(load(context)).also { flow = it } }

    /** Promemoria salvati (si aggiorna a ogni modifica). */
    fun list(context: Context): StateFlow<List<DepartureReminder>> = flow(context).asStateFlow()

    fun save(context: Context, r: DepartureReminder) {
        val all = list(context).value.filter { it.id != r.id } + r
        store(context, all.sortedBy { it.id })
    }

    fun remove(context: Context, id: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_DONE + id).remove(KEY_PLAN + id).apply()
        store(context, list(context).value.filter { it.id != id })
        cancel(context, id)
    }

    fun nextId(context: Context): Int = (list(context).value.maxOfOrNull { it.id } ?: 0) + 1

    private fun store(context: Context, all: List<DepartureReminder>) {
        val arr = JSONArray()
        all.forEach { r ->
            arr.put(
                JSONObject()
                    .put("id", r.id).put("to", r.to).put("from", r.from).put("arrive", r.arriveMinute)
                    .put("days", JSONArray(r.days.map { it.value })).put("enabled", r.enabled)
                    .put("margin", r.marginMin).put("holidays", r.skipHolidays)
                    .apply { r.toPlace?.let { put("place", placeJson(it)) } }
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LIST, arr.toString()).apply()
        flow(context).value = all
        reschedule(context)
    }

    /**
     * Luogo del promemoria che manca nelle impostazioni (Casa o Lavoro rimossi): "Casa", "Lavoro" o
     * null se ci sono tutti. Un promemoria così resta in pausa finché il luogo non torna.
     */
    fun missingPlace(context: Context, r: DepartureReminder): String? {
        val settings = AppSettings.get(context)
        fun has(id: String) = when (id) {
            NavShortcuts.HOME -> settings.homePlace.value != null
            NavShortcuts.WORK -> settings.workPlace.value != null
            DepartureReminder.TO_PLACE -> r.toPlace != null
            else -> true
        }
        return listOf(r.to, r.from).firstOrNull { !has(it) }?.let(::placeName)
    }

    private fun load(context: Context): List<DepartureReminder> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LIST, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val d = o.getJSONArray("days")
                DepartureReminder(
                    id = o.getInt("id"),
                    to = o.getString("to"),
                    from = o.getString("from"),
                    arriveMinute = o.getInt("arrive"),
                    days = (0 until d.length()).map { DayOfWeek.of(d.getInt(it)) }.toSet(),
                    enabled = o.optBoolean("enabled", true),
                    marginMin = o.optInt("margin", 0),
                    skipHolidays = o.optBoolean("holidays", true),
                    toPlace = o.optJSONObject("place")?.let(::placeFromJson),
                )
            }
        }.getOrDefault(emptyList())
    }

    // ---- Regole (pure, testate) ----

    /**
     * Prossima volta del promemoria (epoch secondi dell'arrivo voluto) dopo [now], esclusa [done]
     * (quella già notificata) e, se chiesto, saltando i festivi; null se non ha giorni.
     */
    fun nextOccurrence(r: DepartureReminder, now: Long, done: Long?): Long? {
        if (r.days.isEmpty()) return null
        val today = Instant.ofEpochSecond(now).atZone(ROME).toLocalDate()
        val time = LocalTime.of(r.arriveMinute / 60, r.arriveMinute % 60)
        // Tre settimane bastano anche con le feste di fine anno e un solo giorno scelto.
        return (0..21L).asSequence()
            .map { today.plusDays(it) }
            .filter { it.dayOfWeek in r.days && !(r.skipHolidays && Holidays.isHoliday(it)) }
            .map { it.atTime(time).atZone(ROME).toEpochSecond() }
            .firstOrNull { it > now && it != done }
    }

    /** Cosa fare dopo un calcolo: partenza consigliata [departure] (null: nessun percorso). */
    sealed interface Step {
        /** Ricalcolare alle [at] (epoch secondi). */
        data class Recheck(val at: Long) : Step
        /** Notificare adesso "Esci adesso". */
        data object Notify : Step
        /** Nessun percorso fino a un'ora dall'arrivo: avvisare che non si trova come arrivare. */
        data object NoRoute : Step
        /** Uscita già passata: avvisare del ritardo, con il primo percorso da adesso. */
        data object Late : Step
    }

    /**
     * [target]: ora entro cui il percorso deve arrivare (arrivo voluto meno il margine). Senza percorso
     * si riprova ogni 15 minuti; a un'ora dall'arrivo si avvisa che non c'è (i percorsi lunghi si
     * trovano già prima, il calcolo parte 2 ore prima).
     */
    fun step(departure: Long?, now: Long, target: Long): Step = when {
        departure == null -> if (target - now > 60 * 60) Step.Recheck(now + 15 * 60) else Step.NoRoute
        // Uscita già passata da più di 10 minuti (lontano dal solito, promemoria creato all'ultimo):
        // si avvisa del ritardo col primo percorso da adesso.
        departure < now - 10 * 60 -> Step.Late
        departure - now <= 2 * 60 -> Step.Notify
        departure - now > 25 * 60 -> Step.Recheck(departure - COUNTDOWN_SEC)
        // Durante il conto alla rovescia si ricalcola ogni 5 minuti (i ritardi spostano l'uscita).
        else -> Step.Recheck(maxOf(now + 30, minOf(departure - 60, now + 5 * 60)))
    }

    /** Notifica silenziosa "Esci alle…" col conto alla rovescia: da [COUNTDOWN_SEC] prima della partenza. */
    fun showCountdown(departure: Long, now: Long): Boolean = departure - now in (2 * 60 + 1)..(25 * 60)

    /**
     * Avviso di servizio accorciato per la notifica: "FL3: Lavori tra Roma e Viterbo…". Negli avvisi
     * Trenitalia il titolo elenca solo le linee: si usa il testo.
     */
    fun alertText(label: String, header: String, description: String?, max: Int = 80): String {
        var text = header.removePrefix("Trenitalia · ").trim()
        if ((text.startsWith("Linea ", ignoreCase = true) || text.startsWith("Linee ", ignoreCase = true)) && !description.isNullOrBlank()) {
            text = description.trim()
        }
        text = text.replace(Regex("""\s+"""), " ")
        if (text.length > max) text = text.take(max).substringBeforeLast(' ').trimEnd(',', ';', ':', '-', '·', ' ') + "…"
        return "$label: $text"
    }

    // ---- Sveglie ----

    /** Sveglie di tutti i promemoria attivi (all'avvio dell'app, dopo un riavvio, a ogni modifica). */
    fun reschedule(context: Context) {
        val now = System.currentTimeMillis() / 1000
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        for (r in list(context).value) {
            if (!r.enabled || missingPlace(context, r) != null) { cancel(context, r.id); continue }
            val done = prefs.getLong(KEY_DONE + r.id, 0L).takeIf { it > 0 }
            val target = nextOccurrence(r, now, done)
            if (target == null) { cancel(context, r.id); continue }
            setAlarm(context, r.id, target, maxOf(now + 5, target - WINDOW_SEC))
        }
        com.example.bustrack.widget.ExitWidget.refreshAsync(context)
    }

    /** Prossimo promemoria attivo (col suo arrivo voluto), per il widget "Prossima uscita". */
    fun next(context: Context, now: Long = System.currentTimeMillis() / 1000): Pair<DepartureReminder, Long>? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return list(context).value
            .filter { it.enabled && missingPlace(context, it) == null }
            .mapNotNull { r -> nextOccurrence(r, now, prefs.getLong(KEY_DONE + r.id, 0L).takeIf { it > 0 })?.let { r to it } }
            .minByOrNull { it.second }
    }

    /** Ultimo calcolo di un promemoria, per il widget: valido solo per la volta [target]. */
    data class Plan(val target: Long, val departure: Long, val arrival: Long, val text: String, val alert: String?)

    internal fun savePlan(context: Context, id: Int, plan: Plan?) {
        val e = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (plan == null) e.remove(KEY_PLAN + id)
        else e.putString(
            KEY_PLAN + id,
            JSONObject().put("target", plan.target).put("dep", plan.departure).put("arr", plan.arrival)
                .put("text", plan.text).put("alert", plan.alert ?: "").toString(),
        )
        e.apply()
        com.example.bustrack.widget.ExitWidget.refreshAsync(context)
    }

    fun plan(context: Context, id: Int, target: Long): Plan? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PLAN + id, null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            Plan(o.getLong("target"), o.getLong("dep"), o.getLong("arr"), o.getString("text"), o.optString("alert").ifEmpty { null })
        }.getOrNull()?.takeIf { it.target == target }
    }

    private fun alarmIntent(context: Context, id: Int, target: Long): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_BASE + id,
            Intent(context, DepartureReminderReceiver::class.java)
                .putExtra(EXTRA_ID, id).putExtra(EXTRA_TARGET, target),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    internal fun setAlarm(context: Context, id: Int, target: Long, at: Long) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = alarmIntent(context, id, target)
        // Sveglia esatta anche col telefono a riposo (permesso USE_EXACT_ALARM); senza, quella
        // normale, che Android può ritardare di qualche minuto.
        if (am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at * 1000, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at * 1000, pi)
        Log.d(TAG, "Promemoria $id: arrivo ${fmt(target)}, sveglia alle ${fmt(at)}")
    }

    private fun cancel(context: Context, id: Int) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_BASE + id)
        val am = context.getSystemService(AlarmManager::class.java)
        am.cancel(alarmIntent(context, id, 0))
        am.cancel(snoozeIntent(context, id, 0))
    }

    private fun snoozeIntent(context: Context, id: Int, target: Long): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            SNOOZE_BASE + id,
            Intent(context, DepartureReminderReceiver::class.java)
                .putExtra(EXTRA_ID, id).putExtra(EXTRA_TARGET, target).putExtra(EXTRA_SNOOZED, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    /** "Ricordamelo tra 5 minuti": nuova notifica (ricalcolata) fra [SNOOZE_SEC] secondi. */
    internal fun snooze(context: Context, id: Int, target: Long) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_BASE + id)
        val at = System.currentTimeMillis() / 1000 + SNOOZE_SEC
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = snoozeIntent(context, id, target)
        if (am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at * 1000, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at * 1000, pi)
        Log.d(TAG, "Promemoria $id: rimandato alle ${fmt(at)}")
    }

    internal fun markDone(context: Context, id: Int, target: Long) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_DONE + id, target).apply()
    }

    private val HHMM = DateTimeFormatter.ofPattern("HH:mm").withZone(ROME)
    private val DAY_TIME = DateTimeFormatter.ofPattern("EEE d HH:mm", java.util.Locale.ITALY).withZone(ROME)
    fun hhmm(epoch: Long): String = HHMM.format(Instant.ofEpochSecond(epoch))
    private fun fmt(epoch: Long): String = DAY_TIME.format(Instant.ofEpochSecond(epoch))

    /**
     * Testo della notifica e del widget: "nMA alle 02:14 da ALBERONE · arrivo alle 02:59", oppure, se
     * si comincia con un tratto a piedi, "A piedi 11 min fino a Furio Camillo, poi MEA alle 17:19 ·
     * arrivo alle 18:02".
     */
    fun journeyText(j: com.example.bustrack.ui.JourneyView): String {
        val i = j.legs.indexOfFirst { it is LegView.Ride }
        val ride = j.legs.getOrNull(i) as LegView.Ride?
        val walk = j.legs.take(maxOf(i, 0)).filterIsInstance<LegView.Walk>()
        val walkMin = ((walk.sumOf { it.arrival - it.departure } + 59) / 60).toInt()
        return buildString {
            when {
                ride == null -> append("A piedi")
                walk.sumOf { it.meters } >= 40 && walkMin > 0 ->
                    append("A piedi $walkMin min fino a ${ride.from.name}, poi ${ride.label} alle ${hhmm(ride.departure)}")
                else -> append("${ride.label} alle ${hhmm(ride.departure)} da ${ride.from.name}")
            }
            append(" · arrivo alle ${hhmm(j.arrival)}")
        }
    }

    /** "Casa"/"Lavoro" per [NavShortcuts.HOME]/[NavShortcuts.WORK]. */
    fun placeName(id: String) = when (id) {
        NavShortcuts.HOME -> "Casa"
        NavShortcuts.WORK -> "Lavoro"
        DepartureReminder.TO_PLACE -> "il luogo scelto"
        else -> "la tua posizione"
    }

    /** Nome della meta di [r]: "Casa", "Lavoro" o il nome del luogo scelto. */
    fun destName(r: DepartureReminder): String =
        if (r.to == DepartureReminder.TO_PLACE) r.toPlace?.name ?: "Luogo" else placeName(r.to)

    /**
     * Meta da passare all'app ([MainActivity.EXTRA_NAV_TO]): "home", "work" o "place:{…}" col luogo
     * (vedi [placeFromTarget]).
     */
    fun navTarget(r: DepartureReminder): String =
        if (r.to == DepartureReminder.TO_PLACE && r.toPlace != null) PLACE_PREFIX + placeJson(r.toPlace) else r.to

    /** Il luogo di una meta "place:{…}" ([navTarget]); null per le altre. */
    fun placeFromTarget(target: String?): Place? =
        target?.takeIf { it.startsWith(PLACE_PREFIX) }?.let { runCatching { placeFromJson(JSONObject(it.removePrefix(PLACE_PREFIX))) }.getOrNull() }

    private fun placeJson(p: Place) = JSONObject().put("name", p.name).put("detail", p.detail ?: "")
        .put("lat", p.lat).put("lon", p.lon).put("kind", p.kind.name)

    private fun placeFromJson(o: JSONObject) = Place(
        o.getString("name"), o.optString("detail").ifEmpty { null }, o.getDouble("lat"), o.getDouble("lon"),
        runCatching { PlaceKind.valueOf(o.optString("kind")) }.getOrDefault(PlaceKind.ADDRESS),
    )

    private const val PLACE_PREFIX = "place:"
    /** Il conto alla rovescia parte (e il calcolo si ripete) da questi secondi prima della partenza. */
    const val COUNTDOWN_SEC = 20 * 60L
    const val CHANNEL_SOON = "departure_soon"

    internal const val EXTRA_ID = "reminder_id"
    internal const val EXTRA_TARGET = "reminder_target"
    internal const val EXTRA_SNOOZED = "reminder_snoozed"
    internal const val ACTION_SNOOZE = "com.example.bustrack.REMINDER_SNOOZE"
    const val SNOOZE_SEC = 5 * 60L
    private const val SNOOZE_BASE = 7500
    private const val REQUEST_BASE = 7300
    internal const val NOTIFICATION_BASE = 7400
}

/** Sveglia di un promemoria: il calcolo (che può durare qualche secondo) gira come lavoro urgente. */
class DepartureReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED -> {
                DepartureReminders.reschedule(context)
                return
            }
        }
        val id = intent.getIntExtra(DepartureReminders.EXTRA_ID, -1)
        val target = intent.getLongExtra(DepartureReminders.EXTRA_TARGET, 0)
        if (id < 0 || target <= 0) return
        // Tasto "Tra 5 minuti" della notifica.
        if (intent.action == DepartureReminders.ACTION_SNOOZE) {
            DepartureReminders.snooze(context, id, target)
            return
        }
        val snoozed = intent.getBooleanExtra(DepartureReminders.EXTRA_SNOOZED, false)
        val request = OneTimeWorkRequestBuilder<DepartureReminderWorker>()
            .setInputData(workDataOf(
                DepartureReminders.EXTRA_ID to id, DepartureReminders.EXTRA_TARGET to target,
                DepartureReminders.EXTRA_SNOOZED to snoozed,
            ))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("departure-reminder-$id", ExistingWorkPolicy.REPLACE, request)
    }
}

/** Calcolo del percorso per un promemoria e, se è ora, notifica "Esci adesso". */
class DepartureReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val id = inputData.getInt(DepartureReminders.EXTRA_ID, -1)
        val target = inputData.getLong(DepartureReminders.EXTRA_TARGET, 0)
        // Notifica rimandata di 5 minuti: si ricalcola e si avvisa comunque.
        val snoozed = inputData.getBoolean(DepartureReminders.EXTRA_SNOOZED, false)
        val r = DepartureReminders.list(ctx).value.firstOrNull { it.id == id && it.enabled } ?: return Result.success()
        val now = System.currentTimeMillis() / 1000
        if (target <= now) {
            DepartureReminders.markDone(ctx, id, target)
            DepartureReminders.reschedule(ctx)
            return Result.success()
        }
        val settings = AppSettings.get(ctx)
        fun saved(which: String): Place? = when (which) {
            NavShortcuts.HOME -> settings.homePlace.value
            NavShortcuts.WORK -> settings.workPlace.value
            else -> null
        }
        val destName = DepartureReminders.destName(r)
        val dest = if (r.to == DepartureReminder.TO_PLACE) r.toPlace
            else saved(r.to)?.copy(name = destName, kind = if (r.to == NavShortcuts.HOME) PlaceKind.HOME else PlaceKind.WORK)
        // "Dove mi trovo": posizione attuale se Android la concede ad app chiusa ("Consenti sempre"),
        // altrimenti l'ultima trovata dall'app, di cui si dice l'ora se è vecchia.
        var positionAt: Long? = null
        val origin = if (r.from == DepartureReminder.FROM_HERE) {
            val fresh = runCatching { ctx.currentLocation(maxAgeMs = 10 * 60_000, timeoutMs = 8_000) }.getOrNull()
            val saved = if (fresh == null) ctx.lastSavedLocation() else null
            positionAt = if (fresh != null) now else saved?.timeMs?.div(1000)
            val (lat, lon) = fresh?.let { it.latitude to it.longitude }
                ?: saved?.let { it.lat to it.lon }
                ?: (null to null)
            if (lat != null && lon != null) Place("La tua posizione", null, lat, lon, PlaceKind.MY_LOCATION) else null
        } else {
            saved(r.from)?.copy(name = DepartureReminders.placeName(r.from))
        }
        if (dest == null || origin == null) {
            // Casa o Lavoro rimossi (il promemoria resta in pausa) o posizione mai trovata.
            Log.w(TAG, "Promemoria $id: manca ${if (dest == null) "la meta" else "la partenza"}")
            DepartureReminders.markDone(ctx, id, target)
            DepartureReminders.reschedule(ctx)
            return Result.success()
        }
        val nav = NavigationModel.get(ctx as Application)
        // Il percorso deve arrivare entro l'ora voluta meno il margine scelto.
        val deadline = target - r.marginMin * 60L
        var journey = runCatching { nav.journeyArrivingBy(origin, dest, deadline) }.getOrNull()
        // Avvisi di servizio (scioperi, deviazioni) sulle linee o paline del percorso: si esce 10
        // minuti prima, con un percorso ricalcolato per arrivare 10 minuti prima, e lo si dice.
        var alert = journey?.let { alertFor(it) }
        var stepTarget = deadline
        if (alert != null) {
            val earlier = runCatching { nav.journeyArrivingBy(origin, dest, deadline - ALERT_EXTRA_SEC) }.getOrNull()
            // Solo se si fa ancora in tempo a uscire prima; altrimenti resta il percorso normale (con l'avviso).
            if (earlier != null && earlier.departure >= now) {
                journey = earlier
                alert = alertFor(earlier) ?: alert
                stepTarget = deadline - ALERT_EXTRA_SEC
            }
        }
        val step = if (snoozed) {
            if (journey != null && journey.departure >= now - 10 * 60) DepartureReminders.Step.Notify else DepartureReminders.Step.Late
        } else DepartureReminders.step(journey?.departure, now, stepTarget)
        val oldPosition = positionAt?.takeIf { now - it > 10 * 60 }?.let { "Calcolato dalla tua posizione delle ${DepartureReminders.hhmm(it)}" }
        Log.i(TAG, "Promemoria $id verso ${r.to} entro ${DepartureReminders.hhmm(target)} (margine ${r.marginMin} min): " +
            "partenza ${journey?.departure?.let(DepartureReminders::hhmm)}${alert?.let { ", avviso: $it" }.orEmpty()} → $step")
        val entro = "entro le ${DepartureReminders.hhmm(target)}"
        when (step) {
            is DepartureReminders.Step.Recheck -> {
                DepartureReminders.savePlan(ctx, id, journey?.let { DepartureReminders.Plan(target, it.departure, it.arrival, rideText(it), alert) })
                // Ultimi 20 minuti: notifica silenziosa col conto alla rovescia fino all'uscita.
                if (journey != null && DepartureReminders.showCountdown(journey.departure, now)) {
                    notify(r, target, "Esci alle ${DepartureReminders.hhmm(journey.departure)} per $destName ($entro)",
                        listOfNotNull(rideText(journey), alert?.let { "⚠ $it" }, oldPosition).joinToString("\n"),
                        countdownTo = journey.departure)
                }
                DepartureReminders.setAlarm(ctx, id, target, step.at)
            }
            DepartureReminders.Step.Notify -> {
                DepartureReminders.savePlan(ctx, id, DepartureReminders.Plan(target, journey!!.departure, journey.arrival, rideText(journey), alert))
                notify(r, target, "Esci adesso per $destName ($entro)",
                    listOfNotNull(rideText(journey), alert?.let { "⚠ $it" }, oldPosition).joinToString("\n"), actions = true)
                DepartureReminders.markDone(ctx, id, target)
                DepartureReminders.reschedule(ctx)
            }
            DepartureReminders.Step.NoRoute, DepartureReminders.Step.Late -> {
                // Non si arriva più in tempo (o non c'è un percorso "entro"): il primo percorso da adesso.
                val best = runCatching { nav.bestJourney(origin, dest) }.getOrNull()
                val bestAlert = best?.let { alertFor(it) }
                DepartureReminders.savePlan(ctx, id, best?.let { DepartureReminders.Plan(target, now, it.arrival, rideText(it), bestAlert) })
                when {
                    best == null -> notify(r, target, "Nessun percorso per $destName $entro",
                        "Non trovo mezzi per arrivare in tempo (servizio notturno, sciopero o linee sospese?). Tocca per cercare un'alternativa.")
                    best.arrival <= deadline -> notify(r, target, "Esci adesso per $destName ($entro)",
                        listOfNotNull(rideText(best), bestAlert?.let { "⚠ $it" }, oldPosition).joinToString("\n"), actions = true)
                    else -> notify(r, target, "Sei in ritardo per $destName ($entro)",
                        listOfNotNull(
                            "Esci adesso: arrivi alle ${DepartureReminders.hhmm(best.arrival)}, " +
                                "${(best.arrival - deadline + 59) / 60} min dopo.",
                            rideText(best), bestAlert?.let { "⚠ $it" }, oldPosition,
                        ).joinToString("\n"),
                        actions = true)
                }
                DepartureReminders.markDone(ctx, id, target)
                DepartureReminders.reschedule(ctx)
            }
        }
        return Result.success()
    }

    /** Primo avviso di servizio attivo che riguarda una linea o una palina del percorso ("451: titolo"). */
    private suspend fun alertFor(j: com.example.bustrack.ui.JourneyView): String? {
        val alerts = withTimeoutOrNull(10_000) {
            runCatching { com.example.bustrack.gtfs.TransitRepository(applicationContext).serviceAlerts().items }.getOrNull()
        } ?: return null
        for (ride in j.legs.filterIsInstance<LegView.Ride>()) {
            val a = alerts.firstOrNull { it.isActiveAt(ride.departure) && it.concerns(listOf(ride.label), listOf(ride.from.id, ride.to.id)) }
            if (a != null) return DepartureReminders.alertText(ride.label, a.header, a.description)
        }
        return null
    }

    private fun rideText(j: com.example.bustrack.ui.JourneyView): String = DepartureReminders.journeyText(j)

    /**
     * Notifica del promemoria. Con [countdownTo] è quella silenziosa del conto alla rovescia (fino a
     * quell'ora), altrimenti quella che suona; [actions]: tasti "Avvia navigazione" e "Tra 5 minuti".
     */
    private fun notify(r: DepartureReminder, target: Long, title: String, text: String, actions: Boolean = false, countdownTo: Long? = null) {
        val ctx = applicationContext
        if (ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(DepartureReminders.CHANNEL, "Promemoria per uscire", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Quando è ora di uscire per arrivare in tempo"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(DepartureReminders.CHANNEL_SOON, "Uscita fra poco", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Conto alla rovescia silenzioso negli ultimi minuti prima di uscire"
            }
        )
        val navTo = DepartureReminders.navTarget(r)
        val navFrom = r.from.takeIf { it != DepartureReminder.FROM_HERE }
        fun openApp(requestCode: Int, start: Boolean) = PendingIntent.getActivity(
            ctx,
            requestCode,
            Intent(ctx, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_NAV_TO, navTo)
                .putExtra(MainActivity.EXTRA_NAV_FROM, navFrom)
                .apply { if (start) putExtra(MainActivity.EXTRA_NAV_START, true) }
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val now = System.currentTimeMillis()
        val n = Notification.Builder(ctx, if (countdownTo != null) DepartureReminders.CHANNEL_SOON else DepartureReminders.CHANNEL)
            .setSmallIcon(R.drawable.ic_bus_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(openApp(DepartureReminders.NOTIFICATION_BASE + r.id, start = false))
            .apply {
                if (countdownTo != null) {
                    // Il sistema aggiorna da solo i minuti che mancano all'uscita.
                    setUsesChronometer(true)
                    setChronometerCountDown(true)
                    setWhen(countdownTo * 1000)
                    setShowWhen(true)
                    setOnlyAlertOnce(true)
                    setTimeoutAfter(maxOf(60_000L, countdownTo * 1000 - now + 5 * 60_000L))
                    addAction(Notification.Action.Builder(null, "Avvia navigazione",
                        openApp(DepartureReminders.NOTIFICATION_BASE + 50 + r.id, start = true)).build())
                } else {
                    setTimeoutAfter(30 * 60_000L)
                }
                if (actions) {
                    // "Avvia navigazione": apre l'app e parte subito col percorso consigliato.
                    val later = PendingIntent.getBroadcast(
                        ctx,
                        DepartureReminders.NOTIFICATION_BASE + 80 + r.id,
                        Intent(ctx, DepartureReminderReceiver::class.java)
                            .setAction(DepartureReminders.ACTION_SNOOZE)
                            .putExtra(DepartureReminders.EXTRA_ID, r.id)
                            .putExtra(DepartureReminders.EXTRA_TARGET, target),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                    addAction(Notification.Action.Builder(null, "Avvia navigazione",
                        openApp(DepartureReminders.NOTIFICATION_BASE + 50 + r.id, start = true)).build())
                    addAction(Notification.Action.Builder(null, "Tra 5 minuti", later).build())
                }
            }
            .setAutoCancel(true)
            .build()
        nm.notify(DepartureReminders.NOTIFICATION_BASE + r.id, n)
    }

    private companion object {
        const val TAG = "BusTrack"
        /** Anticipo in più quando un avviso di servizio riguarda il percorso. */
        const val ALERT_EXTRA_SEC = 10 * 60L
    }
}
