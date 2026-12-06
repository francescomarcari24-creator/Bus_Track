package com.example.bustrack.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.dp
import com.example.bustrack.ui.theme.CardCorner

/** Rientro del testo delle righe (icona 24 dp + spazio): allinea divisori e contenuti sotto il titolo. */
internal val RowTextStart = 56.dp

/**
 * Gruppo delle impostazioni: titolo sopra, righe dentro una scheda arrotondata e, se c'è, una nota
 * sotto la scheda.
 */
@Composable
internal fun SettingsGroup(title: String, note: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp),
    )
    Card(Modifier.fillMaxWidth(), shape = CardCorner) {
        Column(Modifier.padding(vertical = 4.dp), content = content)
    }
    note?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp),
        )
    }
}

/**
 * Riga di un gruppo: icona, titolo, sottotitolo facoltativo, elemento a destra (interruttore, tasto…)
 * e contenuto facoltativo sotto il testo (per esempio le scelte a pastiglia). Toccabile con [onClick].
 */
@Composable
internal fun SettingsRow(
    title: String,
    icon: Painter? = null,
    subtitle: String? = null,
    subtitleColor: androidx.compose.ui.graphics.Color? = null,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    titleColor: androidx.compose.ui.graphics.Color? = null,
    trailing: (@Composable () -> Unit)? = null,
    below: (@Composable ColumnScope.() -> Unit)? = null,
    /** Contenuto sotto il testo largo quanto la scheda (dal margine dell'icona), per le barre a segmenti. */
    belowWide: Boolean = false,
) {
    val alpha = if (enabled) 1f else 0.38f
    Column(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(RowTextStart - 16.dp)) {
                icon?.let {
                    Icon(
                        it, contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = alpha),
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = (titleColor ?: MaterialTheme.colorScheme.onSurface).copy(alpha = alpha),
                )
                subtitle?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = (subtitleColor ?: MaterialTheme.colorScheme.onSurfaceVariant).copy(alpha = alpha),
                    )
                }
            }
            trailing?.let {
                Spacer(Modifier.width(12.dp))
                it()
            }
        }
        below?.let {
            Column(Modifier.padding(start = if (belowWide) 0.dp else RowTextStart - 16.dp, top = 12.dp), content = it)
        }
    }
}

/** Separatore fra le righe di un gruppo, allineato al testo. */
@Composable
internal fun RowDivider() {
    HorizontalDivider(
        Modifier.padding(start = RowTextStart, end = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    )
}
