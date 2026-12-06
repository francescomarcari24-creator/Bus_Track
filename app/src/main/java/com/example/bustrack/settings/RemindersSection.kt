package com.example.bustrack.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.bustrack.navigation.DepartureReminder
import com.example.bustrack.navigation.DepartureReminders
import com.example.bustrack.navigation.NavShortcuts
import com.example.bustrack.R
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import java.time.DayOfWeek

/** Iniziali dei giorni, da lunedì. */
private val DAY_LETTERS = listOf("L", "M", "M", "G", "V", "S", "D")
private val WEEKDAYS = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)

/** "lun–ven", "tutti i giorni", "lun, mer, ven"... */
internal fun daysText(days: Set<DayOfWeek>): String {
    val short = listOf("lun", "mar", "mer", "gio", "ven", "sab", "dom")
    return when {
        days.size == 7 -> "tutti i giorni"
        days == WEEKDAYS -> "lun–ven"
        days == setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY) -> "sab e dom"
        else -> days.sorted().joinToString(", ") { short[it.value - 1] }
    }
}

private fun hhmm(minute: Int) = "%02d:%02d".format(minute / 60, minute % 60)

/**
 * Impostazioni → "Promemoria per uscire": elenco con interruttore, modifica e rimozione, tasto per
 * aggiungerne uno. Servono Casa o Lavoro impostati (sono le mete possibili).
 */
@Composable
internal fun RemindersSection(home: com.example.bustrack.ui.Place?, work: com.example.bustrack.ui.Place?) {
    val context = LocalContext.current
    val reminders by remember { DepartureReminders.list(context) }.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<DepartureReminder?>(null) }
    SettingsGroup(
        "Promemoria per uscire",
        note = "L'app calcola il percorso con i ritardi del momento e ti avvisa quando è ora di uscire per arrivare in tempo.",
    ) {
        reminders.forEach { r ->
            // Casa o Lavoro rimossi: il promemoria non suona finché il luogo non torna.
            val missing = DepartureReminders.missingPlace(context, r)
            SettingsRow(
                "${DepartureReminders.destName(r)} entro le ${hhmm(r.arriveMinute)}",
                icon = painterResource(R.drawable.ic_schedule),
                subtitle = missing?.let { "In pausa: imposta di nuovo $it" } ?: listOfNotNull(
                    daysText(r.days),
                    "da ${DepartureReminders.placeName(r.from)}",
                    r.marginMin.takeIf { it > 0 }?.let { "$it min prima" },
                ).joinToString(" · "),
                subtitleColor = if (missing != null) MaterialTheme.colorScheme.error else null,
                onClick = { editing = r },
                trailing = { Switch(checked = r.enabled, onCheckedChange = { DepartureReminders.save(context, r.copy(enabled = it)) }) },
            )
            RowDivider()
        }
        SettingsRow(
            "Aggiungi promemoria",
            icon = rememberVectorPainter(Icons.Filled.Add),
            titleColor = MaterialTheme.colorScheme.primary,
            onClick = {
                // Meta proposta: Lavoro, poi Casa; senza nessuno dei due, un luogo da scegliere.
                val to = when {
                    work != null -> NavShortcuts.WORK
                    home != null -> NavShortcuts.HOME
                    else -> DepartureReminder.TO_PLACE
                }
                editing = DepartureReminder(
                    id = DepartureReminders.nextId(context),
                    to = to,
                    from = if (to == NavShortcuts.WORK && home != null) NavShortcuts.HOME else DepartureReminder.FROM_HERE,
                    arriveMinute = if (to == NavShortcuts.WORK) 9 * 60 else 19 * 60,
                    days = WEEKDAYS,
                )
            },
        )
    }
    editing?.let { r ->
        ReminderDialog(
            initial = r,
            isNew = reminders.none { it.id == r.id },
            hasHome = home != null,
            hasWork = work != null,
            onSave = { DepartureReminders.save(context, it); editing = null },
            onDelete = { DepartureReminders.remove(context, r.id); editing = null },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun ReminderDialog(
    initial: DepartureReminder,
    isNew: Boolean,
    hasHome: Boolean,
    hasWork: Boolean,
    onSave: (DepartureReminder) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var to by remember { mutableStateOf(initial.to) }
    var from by remember { mutableStateOf(initial.from) }
    var days by remember { mutableStateOf(initial.days) }
    var minute by remember { mutableStateOf(initial.arriveMinute) }
    var margin by remember { mutableStateOf(initial.marginMin) }
    var holidays by remember { mutableStateOf(initial.skipHolidays) }
    var toPlace by remember { mutableStateOf(initial.toPlace) }
    var picking by remember { mutableStateOf(false) }
    var pickingPlace by remember { mutableStateOf(false) }
    fun available(id: String) = when (id) {
        NavShortcuts.HOME -> hasHome
        NavShortcuts.WORK -> hasWork
        DepartureReminder.TO_PLACE -> toPlace != null
        else -> true
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "Nuovo promemoria" else "Promemoria") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Arrivare a", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(NavShortcuts.HOME, NavShortcuts.WORK).forEach { id ->
                        FilterChip(
                            selected = to == id,
                            enabled = available(id),
                            onClick = {
                                to = id
                                if (from == id) from = DepartureReminder.FROM_HERE
                            },
                            label = { Text(DepartureReminders.placeName(id)) },
                        )
                    }
                    // Altra meta: un indirizzo, una fermata o un luogo recente.
                    FilterChip(
                        selected = to == DepartureReminder.TO_PLACE,
                        onClick = { pickingPlace = true },
                        label = {
                            Text(
                                if (to == DepartureReminder.TO_PLACE) toPlace?.name ?: "Altro luogo…" else "Altro luogo…",
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 200.dp),
                            )
                        },
                    )
                }
                Text("Partendo da", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(NavShortcuts.HOME, NavShortcuts.WORK, DepartureReminder.FROM_HERE).filter { it != to }.forEach { id ->
                        FilterChip(
                            selected = from == id,
                            enabled = available(id),
                            onClick = { from = id },
                            label = { Text(if (id == DepartureReminder.FROM_HERE) "Dove mi trovo" else DepartureReminders.placeName(id)) },
                        )
                    }
                }
                if (from == DepartureReminder.FROM_HERE) BackgroundLocationHint()
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 12.dp)) {
                    Text("Entro le", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                    FilledTonalButton(onClick = { picking = true }) {
                        Text(hhmm(minute), style = MaterialTheme.typography.titleLarge)
                    }
                }
                Text("Margine", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0, 5, 10, 15).forEach { m ->
                        FilterChip(
                            selected = margin == m,
                            onClick = { margin = m },
                            label = { Text(if (m == 0) "Nessuno" else "$m min") },
                        )
                    }
                }
                Text("Nei giorni", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    DayOfWeek.entries.forEachIndexed { i, d ->
                        FilterChip(
                            selected = d in days,
                            onClick = { days = if (d in days) days - d else days + d },
                            label = { Text(DAY_LETTERS[i]) },
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable { holidays = !holidays }.padding(top = 8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Non nei giorni festivi", style = MaterialTheme.typography.labelLarge)
                        Text(
                            "Feste nazionali, Pasqua e Pasquetta, 29 giugno (Roma)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = holidays, onCheckedChange = { holidays = it })
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = days.isNotEmpty() && available(to) && available(from),
                onClick = {
                    onSave(initial.copy(
                        to = to, from = from, arriveMinute = minute, days = days, marginMin = margin, skipHolidays = holidays,
                        toPlace = toPlace.takeIf { to == DepartureReminder.TO_PLACE },
                    ))
                },
            ) { Text("Salva") }
        },
        dismissButton = {
            Row {
                if (!isNew) TextButton(onClick = onDelete) { Text("Elimina") }
                TextButton(onClick = onDismiss) { Text("Annulla") }
            }
        },
    )
    if (pickingPlace) {
        PlacePickerDialog(
            title = "Arrivare a",
            onPick = { place ->
                toPlace = place
                to = DepartureReminder.TO_PLACE
                pickingPlace = false
            },
            onDismiss = { pickingPlace = false },
            allowHere = false,
        )
    }
    if (picking) {
        // Quadrante in una finestra sua: dentro il promemoria coprirebbe i giorni e ne ruberebbe lo scorrimento.
        val time = rememberTimePickerState(minute / 60, minute % 60, is24Hour = true)
        AlertDialog(
            onDismissRequest = { picking = false },
            title = { Text("Arrivare entro le") },
            text = { TimePicker(state = time) },
            confirmButton = {
                TextButton(onClick = { minute = time.hour * 60 + time.minute; picking = false }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Annulla") } },
        )
    }
}

/**
 * "Dove mi trovo": il calcolo parte ad app chiusa, quando Android dà la posizione solo con il
 * permesso "Consenti sempre"; senza, si usa l'ultima trovata dall'app (anche di ore prima). Spiega
 * la cosa e porta al permesso: la richiesta di sistema apre direttamente la pagina della posizione;
 * se manca anche la posizione normale, le impostazioni dell'app.
 */
@Composable
private fun BackgroundLocationHint() {
    val context = LocalContext.current
    fun granted(p: String) = context.checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED
    var always by remember { mutableStateOf(granted(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)) }
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { always = it }
    // Al ritorno dalle impostazioni di Android.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        always = granted(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        onPauseOrDispose { }
    }
    if (always) {
        Text(
            "Posizione consentita sempre: il percorso parte da dove sei al momento del calcolo.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
        return
    }
    Text(
        "Il calcolo parte ad app chiusa: Android dà la tua posizione solo se per Bus Track è su «Consenti sempre». " +
            "Altrimenti si usa l'ultima trovata quando hai aperto l'app, che può essere vecchia (la notifica ti dirà di che ora è).",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp),
    )
    TextButton(onClick = {
        if (granted(android.Manifest.permission.ACCESS_FINE_LOCATION) || granted(android.Manifest.permission.ACCESS_COARSE_LOCATION)) {
            launcher.launch(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else {
            context.startActivity(
                android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(android.net.Uri.fromParts("package", context.packageName, null))
            )
        }
    }) { Text("Consenti sempre la posizione") }
}
