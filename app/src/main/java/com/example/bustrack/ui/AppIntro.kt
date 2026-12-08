package com.example.bustrack.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.bustrack.ui.theme.CardCorner

/** Una funzione dell'app, nella presentazione del primo avvio. */
data class Feature(val icon: ImageVector, val title: String, val text: String)

/** Una voce delle novità di una versione: titolo (facoltativo) e spiegazione. */
data class ReleaseNote(val title: String?, val text: String)

/** Novità di una versione pubblicata. */
data class Release(val code: Int, val name: String, val date: String, val notes: List<ReleaseNote>) {
    /** Serie della versione ("1.6" per 1.6.1), per il selettore del registro. */
    val series: String get() = name.split('.').take(2).joinToString(".")
}

/**
 * Presentazione delle funzioni (primo avvio in assoluto), novità dopo un aggiornamento e registro
 * di tutte le versioni (dalle Impostazioni).
 *
 * A ogni nuova versione: aggiungere in cima a [RELEASES] le sue novità, con lo stesso versionCode
 * di app/build.gradle.kts. Se una versione non ha voci qui, dopo l'aggiornamento non compare nulla.
 */
object AppIntro {

    sealed interface Show {
        /** Tutte le funzioni: al primo avvio, o dalle Impostazioni ([fromSettings]: chiudi invece di "Inizia"). */
        data class Tour(val fromSettings: Boolean = false) : Show
        /** Novità delle versioni installate dall'ultima vista. */
        data class News(val releases: List<Release>) : Show
        /** Registro di tutte le versioni, per serie. */
        data object Changelog : Show
    }

    private const val PREFS = "intro"
    private const val KEY_SEEN = "seen_version_code"

    private fun installed(context: Context) =
        context.packageManager.getPackageInfo(context.packageName, 0)

    /** Versione installata, es. "1.6.1". */
    fun installedName(context: Context): String = installed(context).versionName.orEmpty()

    /** Cosa mostrare all'avvio (null: niente). */
    fun pending(context: Context): Show? {
        val info = installed(context)
        val current = info.longVersionCode.toInt()
        val seen = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_SEEN, -1)
        val show = decide(seen, current, freshInstall = info.firstInstallTime == info.lastUpdateTime)
        // Aggiornamento senza novità da mostrare: si segna come visto.
        if (show == null && seen < current) markSeen(context)
        return show
    }

    /**
     * Regola (pura, testata): [seen] = ultimo versionCode visto (-1 mai), [current] = installato,
     * [freshInstall] = installata e mai aggiornata.
     * - già visto: niente;
     * - mai vista e appena installata: tutte le funzioni;
     * - aggiornamento: le novità delle versioni dopo l'ultima vista; da una versione precedente a
     *   questa schermata (mai vista ma aggiornata) solo quelle della versione installata;
     * - nessuna novità per quelle versioni: niente.
     */
    fun decide(seen: Int, current: Int, freshInstall: Boolean, releases: List<Release> = RELEASES): Show? {
        if (seen >= current) return null
        if (seen == -1 && freshInstall) return Show.Tour()
        val news = releases.filter { it.code <= current && (if (seen == -1) it.code == current else it.code > seen) }
        return if (news.isEmpty()) null else Show.News(news)
    }

    /** Presentazione o novità viste: non si mostrano più fino al prossimo aggiornamento. */
    fun markSeen(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_SEEN, installed(context).longVersionCode.toInt()).apply()
    }

    val FEATURES: List<Feature> by lazy {
        listOf(
            Feature(BusIcon, "Arrivi in tempo reale",
                "Cerca una linea o una fermata dalla Home: vedi i prossimi passaggi, in verde quelli seguiti dal vivo. Dove il dato live manca restano gli orari programmati."),
            Feature(Icons.Rounded.Star, "Preferiti e fermate vicine",
                "Tocca la stella su linee e fermate per averle nella Home e tienile premute per riordinarle. Con «Vicine» vedi gli arrivi alle fermate intorno a te."),
            Feature(MapGlyph, "Mappa dal vivo",
                "Bus e tram in movimento con la direzione verso il capolinea, le fermate, le paline Cotral e il tracciato di ogni linea. Tieni premuto un punto per andarci."),
            Feature(DirectionsGlyph, "Navigatore",
                "Percorsi con bus, tram, metro, treni regionali FL, Roma-Lido, Roma-Viterbo e bus Cotral, calcolati con i ritardi del momento. Scegli quando partire o entro quando arrivare e le tue preferenze: meno cambi, meno strada a piedi, niente scale."),
            Feature(WalkIcon, "Navigazione passo passo",
                "Indicazioni a piedi sulle strade vere e una notifica che ti dice quando uscire e quando scendere. Se cambi strada il percorso si ricalcola da solo; se un ritardo ti fa perdere la coincidenza ti propone un piano B."),
            Feature(Icons.Rounded.Notifications, "Promemoria per uscire",
                "In Impostazioni scegli dove arrivare (Casa, Lavoro o un altro luogo), entro che ora e con quanto margine: nei giorni scelti, festivi esclusi se vuoi, una notifica ti dice quando uscire, calcolata con i ritardi e gli avvisi del momento, con i tasti per avviare il navigatore o farti riavvisare fra 5 minuti. C'è anche il widget «Prossima uscita»."),
            Feature(Icons.Rounded.Notifications, "Avviso di arrivo",
                "Tocca la campanella accanto a un passaggio: una notifica conta i minuti che mancano e suona quando il bus è vicino, anche ad app chiusa."),
            Feature(Icons.Rounded.Warning, "Avvisi di servizio",
                "Deviazioni, scioperi e lavori di Roma Mobilità e Trenitalia, con quelli delle tue linee in cima. Ti arriva una notifica quando ne esce uno nuovo sui tuoi preferiti."),
            Feature(Icons.Rounded.Home, "Casa, Lavoro e widget",
                "Imposta Casa e Lavoro per partire con un tocco, anche tenendo premuta l'icona dell'app; i viaggi che fai spesso compaiono nella scheda Nav. Sulla schermata del telefono puoi aggiungere i widget «Prossimi passaggi» e «Verso casa»."),
            Feature(Icons.Rounded.Refresh, "Sempre aggiornata",
                "Orari e fermate si aggiornano da soli ogni giorno dalle fonti ufficiali e funzionano anche senza rete. Quando esce una nuova versione l'app te lo dice."),
        )
    }

    /** Novità di ogni versione, dalla più recente. */
    val RELEASES: List<Release> = listOf(
        Release(26, "1.12.2", "8 dicembre 2026", listOf(
            ReleaseNote("Navigatore pronto subito", "Il motore dei percorsi si prepara appena apri l'app: la prima ricerca del giorno non aspetta più."),
            ReleaseNote("Varianti su mappa e orari", "Scelta una variante nella pagina della linea, «Mostra sulla mappa» numera le sue fermate e gli orari dal capolinea mostrano solo le sue corse."),
            ReleaseNote("Date degli avvisi", "Ogni avviso dice fino a quando vale o in che giorni, per esempio «In vigore fino al 12/12» o «Dal 10/12 all'11/12»."),
            ReleaseNote("Roma-Lido a EUR Magliana e San Paolo", "I tratti a piedi da e verso queste due stazioni partono dagli ingressi veri, gli stessi della metro B."),
        )),
        Release(25, "1.12.1", "8 dicembre 2026", listOf(
            ReleaseNote("Varianti del percorso", "Nella pagina di una linea, se in quella direzione ci sono corse limitate o deviate, puoi vederne le fermate: per ognuna da dove a dove va e quante corse la fanno."),
            ReleaseNote("Fermate numerate sulla mappa", "Scegliendo una linea e una direzione, le sue fermate sulla mappa hanno il numero d'ordine lungo il percorso."),
            ReleaseNote("Posizione di Casa e Lavoro", "Se «Usa la posizione attuale» non trova dove sei, ti dice perché (permesso, localizzazione spenta, GPS che non risponde) e come rimediare."),
            ReleaseNote("Evita le scale anche nei cambi", "Con «Evita le scale», anche i cambi a piedi da e verso metro e stazioni seguono la strada senza scale."),
        )),
        Release(24, "1.12.0", "8 dicembre 2026", listOf(
            ReleaseNote("Percorsi sempre aggiornati", "Tornando al navigatore dopo qualche minuto, i percorsi trovati si ricalcolano da soli con l'ora e la posizione di adesso."),
            ReleaseNote("Posizione fresca anche altrove", "Anche Fermate vicine e «Ricalcola» in navigazione rimisurano dove ti trovi invece di usare una posizione vecchia."),
            ReleaseNote("Palina vicina anche con «Arriva entro»", "Cercando un arrivo entro un'ora, se il bus passa a meno di 60 metri da te si sale lì e non a una palina più avanti."),
            ReleaseNote("Riga delle linee più leggibile", "Negli avvisi la riga delle linee sfuma ai bordi dove continua."),
        )),
        Release(23, "1.11.3", "8 dicembre 2026", listOf(
            ReleaseNote("Orario del viaggio animato", "Scegliendo «Parti alle» o «Arriva entro», giorno e quadrante dell'ora scendono dall'alto già aperti."),
            ReleaseNote("Linee degli avvisi su una riga", "Negli avvisi tutte le linee coinvolte stanno su una riga che scorre da sola; col dito la scorri più in fretta. Niente più numeri spezzati a capo."),
        )),
        Release(22, "1.11.2", "8 dicembre 2026", listOf(
            ReleaseNote("Più percorsi tra cui scegliere", "Il navigatore propone almeno tre percorsi, dal più veloce al più lento; con le preferenze attive almeno due, sempre nel rispetto delle preferenze."),
            ReleaseNote("Parti dalla palina giusta", "Se il bus passa dalla palina vicina a te non ti manda più a piedi fino a un'altra palina della stessa linea: entro 60 metri da una palina, le sue linee si prendono da lì."),
            ReleaseNote("Posizione sempre aggiornata", "A ogni ricerca il navigatore rimisura dove ti trovi; se il GPS non risponde in tempo usa l'ultima posizione nota e ne indica l'ora."),
            ReleaseNote("Più fluida", "Build ottimizzata e compilata per il telefono."),
        )),
        Release(21, "1.11.1", "7 dicembre 2026", listOf(
            ReleaseNote("Bus in partenza dal capolinea", "Se il bus parte dal capolinea con qualche minuto di ritardo, l'app lo mostra in partenza e non più come già passato, negli arrivi e in navigazione."),
            ReleaseNote("Riepilogo sulla mappa", "In navigazione l'arrivo previsto, le linee e i mezzi live sono in un fumetto sottile sulla mappa, sotto il titolo."),
        )),
        Release(20, "1.11.0", "7 dicembre 2026", listOf(
            ReleaseNote("«Scendi ora» al momento giusto", "A bordo l'app conta le fermate già raggiunte lungo il percorso del mezzo: non dice più «Scendi ora» quando manca ancora una fermata."),
            ReleaseNote("Aggiorna durante il viaggio", "In navigazione, nella scheda Nav e sulla mappa, un tasto aggiorna subito mezzi e orari live; la scheda Nav mostra l'ora degli ultimi dati."),
            ReleaseNote("Ricalcolo più furbo", "«Ricalcola» rifà il percorso da dove ti trovi. Il ricalcolo tiene conto di quanto cammini veloce, scarta i mezzi che non faresti in tempo a prendere, preferisce restare sulle linee del percorso scelto e scatta prima se non arrivi in tempo alla palina."),
        )),
        Release(19, "1.10.1", "6 dicembre 2026", listOf(
            ReleaseNote("Avvisi dei treni nei giorni giusti", "Gli avvisi Trenitalia (lavori, variazioni sulle linee FL) valgono solo nei giorni indicati: un lavoro previsto per una notte della prossima settimana non compare più oggi nei percorsi, nei promemoria e nella scheda Avvisi."),
        )),
        Release(18, "1.10.0", "6 dicembre 2026", listOf(
            ReleaseNote("Promemoria verso qualsiasi luogo", "Oltre a Casa e Lavoro, con «Altro luogo…» puoi scegliere una meta qualsiasi: un indirizzo, una fermata o un luogo cercato o recente."),
            ReleaseNote("Conto alla rovescia", "Negli ultimi 20 minuti prima di uscire una notifica silenziosa mostra il tempo che manca e l'ora a cui uscire."),
            ReleaseNote("Niente promemoria nei giorni festivi", "Il promemoria può saltare le feste nazionali, Pasqua, Pasquetta e il 29 giugno (San Pietro e Paolo, Roma)."),
            ReleaseNote("Se sei in ritardo", "Invece di non dire nulla, il promemoria ti avvisa che sei in ritardo e a che ora arrivi partendo subito."),
            ReleaseNote("Backup delle impostazioni", "In Impostazioni → Backup puoi salvare in un file preferiti, Casa e Lavoro, promemoria, viaggi frequenti e impostazioni, e ripristinarli su un altro telefono."),
            ReleaseNote(null, "Senza GPS la scheda Nav parte dall'ultima posizione trovata (delle ultime 6 ore). Avvisi più brevi nelle notifiche e testi delle impostazioni più corti. Corretta una chiusura improvvisa aprendo il navigatore dalla notifica."),
        )),
        Release(17, "1.9.1", "6 dicembre 2026", listOf(
            ReleaseNote("Tasti nella notifica «Esci adesso»", "«Avvia navigazione» apre il navigatore e parte subito col percorso proposto; «Tra 5 minuti» ripropone l'avviso fra 5 minuti, con il percorso ricalcolato."),
            ReleaseNote("Impostazioni più ordinate", "Le impostazioni sono raccolte in schede con icone: luoghi, promemoria, fermate e avvisi, orari, app. Raggio e minuti di preavviso si scelgono da una barra, le fonti dei dati si aprono a richiesta."),
            ReleaseNote("Promemoria «Dove mi trovo»", "Il promemoria spiega che per usare la posizione ad app chiusa serve il permesso «Consenti sempre» e ha un tasto per darlo. Se la posizione usata è vecchia, la notifica dice di che ora è."),
            ReleaseNote("Testo più chiaro", "La notifica e il widget partono dal tratto a piedi: «A piedi 11 min fino a Furio Camillo, poi MEA alle 17:55 · arrivo alle 18:23»."),
            ReleaseNote(null, "Tieni premuto un viaggio frequente per toglierlo dall'elenco. Il widget senza promemoria mostra l'orologio. Con un avviso sulla linea, la notifica mostra prima il percorso e poi l'avviso."),
        )),
        Release(16, "1.9.0", "6 dicembre 2026", listOf(
            ReleaseNote("Widget «Prossima uscita»", "Sulla schermata del telefono: il prossimo promemoria con l'ora a cui uscire, il primo mezzo e gli eventuali avvisi. Toccandolo parte il navigatore."),
            ReleaseNote("Viaggi frequenti", "Nella scheda Nav, toccando la meta, compaiono i viaggi che fai più spesso (es. «Casa → Lavoro»): un tocco e il percorso è calcolato."),
            ReleaseNote("Promemoria con margine", "Puoi chiedere di arrivare 5, 10 o 15 minuti prima dell'ora scelta."),
            ReleaseNote("Scioperi e deviazioni", "Se un avviso di servizio riguarda una linea o una fermata del percorso del promemoria, l'app ti fa uscire 10 minuti prima e te lo dice nella notifica."),
            ReleaseNote(null, "Se non c'è nessun percorso per arrivare in tempo, il promemoria te lo dice. Se rimuovi Casa o Lavoro, i promemoria che li usano vanno in pausa. Tasti del piano B più leggibili."),
        )),
        Release(15, "1.8.0", "6 dicembre 2026", listOf(
            ReleaseNote("Promemoria per uscire", "In Impostazioni → «Promemoria per uscire» scegli la meta (Casa o Lavoro), da dove parti, entro che ora arrivare e in quali giorni: l'app calcola il percorso con i ritardi del momento e ti manda «Esci adesso» quando è ora. Toccando la notifica parte il navigatore."),
            ReleaseNote("Piano B durante il viaggio", "Se un ritardo ti fa perdere la coincidenza successiva, il navigatore ti avvisa e propone subito un'alternativa dalla fermata del cambio: puoi usarla con un tocco o ignorarla."),
            ReleaseNote("Bus Cotral", "Alla palina compaiono anche le corse che il sito Cotral mostra ma che non sono nell'orario («corsa non in orario»). Se il sito non risponde come dovrebbe restano gli orari programmati."),
            ReleaseNote(null, "Durante la navigazione il tempo reale Cotral non viene più scaricato due volte."),
        )),
        Release(14, "1.7.0", "6 dicembre 2026", listOf(
            ReleaseNote("Presentazione delle funzioni", "Al primo avvio una pagina mostra tutto quello che l'app sa fare."),
            ReleaseNote("Novità a ogni aggiornamento", "Dopo un aggiornamento compaiono le novità della nuova versione, come in questa pagina."),
            ReleaseNote("Registro delle versioni", "In Impostazioni → App trovi le novità di tutte le versioni, scegliendo la serie (1.7, 1.6, 1.5…). Da lì puoi anche rivedere la presentazione delle funzioni."),
        )),
        Release(13, "1.6.1", "5 dicembre 2026", listOf(
            ReleaseNote("Tempo reale dei bus Cotral nel navigatore", "Il percorso tiene conto dei ritardi dei bus Cotral alle fermate dove si sale: se il bus è in ritardo cambiano gli orari proposti e, se serve, la coincidenza successiva."),
            ReleaseNote("Durante il viaggio", "Gli orari previsti di salita e discesa dei bus Cotral si aggiornano ogni minuto e il bus risulta seguito in tempo reale."),
        )),
        Release(12, "1.6.0", "5 dicembre 2026", listOf(
            ReleaseNote("Bus Cotral da e per Roma", "Tutte le corse Cotral che partono o arrivano a Roma (circa 900 linee e 5.500 paline), aggiornate ogni giorno dagli orari ufficiali di Cotral."),
            ReleaseNote("Tempo reale dei bus Cotral", "Alla palina compaiono i passaggi con lo stato (in orario, in ritardo) e il numero del bus, dalla pagina «Bus in tempo reale» del sito Cotral."),
            ReleaseNote("Navigatore anche fuori Roma", "Si può partire o arrivare nei comuni serviti da Cotral (Tivoli, Subiaco, Latina, Velletri…); dove mancano le strade pedonali il tratto a piedi è calcolato in linea d'aria. Nuova opzione «Evita i bus Cotral»."),
            ReleaseNote("Mappa", "Nuovo livello «Cotral» con le paline; pagine delle linee Cotral con percorso e orari."),
            ReleaseNote("Meno attese ai cambi", "A parità di arrivo il navigatore propone di partire il più tardi possibile, invece di farti aspettare a lungo un bus poco frequente."),
            ReleaseNote(null, "Le fermate con molte linee mostrano l'elenco su 3 righe (tocca per vederlo tutto); tolto il tratto a piedi «0 m» quando la meta è proprio una fermata."),
        )),
        Release(11, "1.5.1", "5 dicembre 2026", listOf(
            ReleaseNote("Permesso delle notifiche all'avvio", "Se non è già concesso, l'app lo chiede quando la apri, così ricevi gli avvisi sulle nuove versioni, sulle linee preferite e durante la navigazione."),
        )),
        Release(10, "1.5.0", "5 dicembre 2026", listOf(
            ReleaseNote("Ferrovie Roma-Lido e Roma-Viterbo", "Le linee Cotral RL, RV e RVX sono nella ricerca, sulla mappa e nel navigatore, con il tabellone delle partenze delle stazioni. Gli orari si aggiornano da soli ogni giorno."),
            ReleaseNote("Ingressi delle stazioni nel navigatore", "Per la metro e le stazioni ferroviarie si usano gli ingressi reali (da OpenStreetMap): percorsi a piedi e cambi più precisi."),
            ReleaseNote("Nuove versioni dell'app", "L'app controlla ogni giorno se è uscito un aggiornamento, anche senza aprirla, e lo segnala con una notifica."),
            ReleaseNote(null, "«Evita i treni regionali» esclude anche la Roma-Lido e la Roma-Viterbo."),
        )),
        Release(9, "1.4.1", "5 dicembre 2026", listOf(
            ReleaseNote("Ritardi dei treni nel navigatore", "I percorsi in treno tengono conto dei ritardi e dei treni soppressi; se il treno proposto è in ritardo il navigatore cerca un'alternativa. Durante il viaggio gli orari del treno si aggiornano."),
            ReleaseNote("Piramide e Roma Ostiense", "Il navigatore conosce il sottopassaggio tra la stazione Ostiense e la metro Piramide: tratto a piedi più corto e cambi più comodi."),
        )),
        Release(8, "1.4.0", "5 dicembre 2026", listOf(
            ReleaseNote("Avvisi dei treni FL", "Nella scheda Avvisi compaiono anche quelli di Trenitalia sulle linee FL1–FL8, con l'etichetta delle linee interessate."),
            ReleaseNote(null, "Gli avvisi dei treni si vedono anche nelle pagine di linee e stazioni FL e nel navigatore; per i preferiti arriva la notifica. Toccando un avviso si apre il testo completo con il link a trenitalia.com."),
        )),
        Release(7, "1.3.3", "5 dicembre 2026", listOf(
            ReleaseNote("Navigatore", "Il tasto Mappa apre la mappa già sul livello Fermate, così la meta si sceglie subito con una pressione lunga."),
        )),
        Release(6, "1.3.2", "5 dicembre 2026", listOf(
            ReleaseNote("Navigatore", "Toccando «Dove vuoi andare?» il pannello ha in cima Casa · Lavoro · Mappa e sotto le ricerche recenti, che prima li coprivano."),
        )),
        Release(5, "1.3.1", "5 dicembre 2026", listOf(
            ReleaseNote("Ora del viaggio col quadrante", "L'ora di partenza o di arrivo si sceglie toccando o trascinando la lancetta, senza tastiera."),
        )),
        Release(4, "1.3.0", "5 dicembre 2026", listOf(
            ReleaseNote("Quando vuoi viaggiare", "Nel navigatore puoi partire adesso, a un'ora scelta oppure arrivare entro un'ora, oggi o un altro giorno: l'app ti dice a che ora uscire."),
            ReleaseNote("Evita i treni regionali", "Nuova preferenza del percorso."),
            ReleaseNote("Icona del treno", "Treni e stazioni hanno un simbolo proprio sulla mappa, nei suggerimenti e nei passi della navigazione."),
        )),
        Release(3, "1.2.0", "5 dicembre 2026", listOf(
            ReleaseNote("Treni regionali FL1–FL8", "Orari ufficiali Trenitalia aggiornati da soli: linee con stazioni, orari e tracciato; stazioni con il tabellone delle partenze, binario e ritardi (da ViaggiaTreno)."),
            ReleaseNote(null, "Il navigatore usa anche i treni, insieme a bus, tram e metro."),
        )),
        Release(2, "1.0.1", "26 novembre 2026", listOf(
            ReleaseNote("Widget «Verso casa»", "Il prossimo percorso verso Casa (o verso il Lavoro se sei a casa), con l'ora a cui partire e arrivare."),
            ReleaseNote("Avviso di nuova versione", "L'app propone gli aggiornamenti nella Home; in Impostazioni → App c'è «Cerca aggiornamenti»."),
            ReleaseNote(null, "«Evita le scale» vale anche per i cambi a piedi tra una fermata e l'altra."),
        )),
        Release(1, "1.0.0", "26 novembre 2026", listOf(
            ReleaseNote("Prima versione pubblica", "Arrivi in tempo reale, linee con mezzi e orari, mappa dal vivo, navigazione da A a B con indicazioni passo passo, preferiti, fermate vicine, avvisi di servizio e widget. Orari e percorsi funzionano anche senza rete."),
        )),
    )
}

/** Presentazione, novità o registro delle versioni, a tutto schermo sopra l'app. */
@Composable
fun AppIntroScreen(show: AppIntro.Show, onDone: () -> Unit) {
    BackHandler(onBack = onDone)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        when (show) {
            is AppIntro.Show.Tour -> WithBottomButton(if (show.fromSettings) "Chiudi" else "Inizia", onDone) {
                item {
                    Header(
                        icon = BusIcon,
                        title = if (show.fromSettings) "Funzioni di Bus Track" else "Benvenuto in Bus Track",
                        subtitle = "Bus, tram, metro, treni e Cotral a Roma: arrivi in tempo reale e percorsi da A a B.",
                    )
                }
                items(AppIntro.FEATURES) { FeatureRow(it) }
            }
            is AppIntro.Show.News -> WithBottomButton("Continua", onDone) {
                item {
                    Header(
                        icon = SparkleGlyph,
                        title = "Novità",
                        subtitle = if (show.releases.size == 1) "Versione ${show.releases[0].name}"
                        else "Dalla versione ${show.releases.last().name} alla ${show.releases.first().name}",
                    )
                }
                items(show.releases) { ReleaseCard(it, showTitle = show.releases.size > 1) }
            }
            AppIntro.Show.Changelog -> Changelog(onDone)
        }
    }
}

@Composable
private fun WithBottomButton(label: String, onClick: () -> Unit, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 32.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            content = content,
        )
        Button(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).height(56.dp),
        ) { Text(label, style = MaterialTheme.typography.titleMedium) }
    }
}

@Composable
private fun Header(icon: ImageVector, title: String, subtitle: String) {
    Column(Modifier.padding(bottom = 8.dp)) {
        Box(
            Modifier.size(72.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer) }
        Spacer(Modifier.height(20.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun FeatureRow(f: Feature) {
    Row {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) { Icon(f.icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer) }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(f.title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(2.dp))
            Text(f.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Novità di una versione in un riquadro; [showTitle]: con numero e data in cima. */
@Composable
private fun ReleaseCard(r: Release, showTitle: Boolean = true) {
    Surface(shape = CardCorner, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (showTitle) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("Versione ${r.name}", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    Text(r.date, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            r.notes.forEach { n ->
                Row {
                    Box(
                        Modifier.padding(top = 8.dp).size(6.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        n.title?.let { Text(it, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold) }
                        Text(n.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** Registro delle versioni: selettore della serie (1.6, 1.5…) e tutte le sue versioni. */
@Composable
private fun Changelog(onBack: () -> Unit) {
    val context = LocalContext.current
    val installed = remember { AppIntro.installedName(context) }
    val releases = remember {
        val code = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
        AppIntro.RELEASES.filter { it.code <= code }
    }
    val series = remember { releases.map { it.series }.distinct() }
    var selected by rememberSaveable { mutableStateOf(installed.split('.').take(2).joinToString(".").takeIf { it in series } ?: series.first()) }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, top = 8.dp, end = 16.dp)) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Indietro") }
            Text("Novità delle versioni", style = MaterialTheme.typography.headlineSmall)
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(series) { s ->
                FilterChip(selected = s == selected, onClick = { selected = s }, label = { Text("Versione $s") })
            }
        }
        // Nuova serie: l'elenco riparte dalla versione più recente.
        androidx.compose.runtime.key(selected) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(releases.filter { it.series == selected }, key = { it.code }) { r ->
                Column {
                    ReleaseCard(r)
                    if (r.name == installed) {
                        Text(
                            "Versione installata",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 20.dp, top = 6.dp),
                        )
                    }
                }
            }
        }
        }
    }
}

/** Icone Material non incluse in material-icons-core. */
private fun glyph(name: String, path: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(addPathNodes(path), fill = SolidColor(androidx.compose.ui.graphics.Color.Black))
        .build()

private val MapGlyph: ImageVector by lazy {
    glyph(
        "Map",
        "M20.5,3l-0.16,0.03L15,5.1 9,3 3.36,4.9c-0.21,0.07 -0.36,0.25 -0.36,0.48V20.5c0,0.28 0.22,0.5 0.5,0.5l0.16,-0.03L9,18.9l6,2.1 " +
            "5.64,-1.9c0.21,-0.07 0.36,-0.25 0.36,-0.48V3.5c0,-0.28 -0.22,-0.5 -0.5,-0.5zM15,19l-6,-2.11V5l6,2.11V19z",
    )
}

private val DirectionsGlyph: ImageVector by lazy {
    glyph(
        "Directions",
        "M21.71,11.29l-9,-9c-0.39,-0.39 -1.02,-0.39 -1.41,0l-9,9c-0.39,0.39 -0.39,1.02 0,1.41l9,9c0.39,0.39 1.02,0.39 1.41,0l9,-9" +
            "c0.39,-0.38 0.39,-1.01 0,-1.41zM14,14.5V12h-4v3H8v-4c0,-0.55 0.45,-1 1,-1h5V7.5l3.5,3.5 -3.5,3.5z",
    )
}

private val SparkleGlyph: ImageVector by lazy {
    glyph(
        "AutoAwesome",
        "M19,9l1.25,-2.75L23,5l-2.75,-1.25L19,1l-1.25,2.75L15,5l2.75,1.25L19,9zM11.5,9.5L9,4 6.5,9.5 1,12l5.5,2.5L9,20l2.5,-5.5" +
            "L17,12l-5.5,-2.5zM19,15l-1.25,2.75L15,19l2.75,1.25L19,23l1.25,-2.75L23,19l-2.75,-1.25L19,15z",
    )
}
