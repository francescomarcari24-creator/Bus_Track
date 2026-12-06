package com.example.bustrack.gtfs

import java.time.LocalDate
import java.time.ZoneId

/**
 * Avvisi Trenitalia per le linee FL, dall'infomobilità di ViaggiaTreno (frammenti HTML, vedi
 * [ViaggiaTreno.infomobility]). Kotlin puro: testabile senza Android.
 *
 * - "INFOLAVORI LAZIO" (pagina regionale): lavori e variazioni, uno per linea;
 * - "INFORMAZIONI SUL TRASPORTO REGIONALE", sezione "REGIONE LAZIO" (pagina generale), se c'è;
 * - le notizie di circolazione in tempo reale (pagina generale) che citano una linea del Lazio.
 *
 * Ogni avviso del Lazio è composto da un titolo ("Linea Roma - Pisa", spesso un link al PDF) e da un
 * paragrafo che comincia col periodo in grassetto seguito da ":" ("<b>Da lunedì 2 a sabato 12
 * dicembre</b>:<br>…"). Le linee FL si ricavano dai nomi delle località nel titolo.
 */
object TrenitaliaAlerts {

    /**
     * Avvisi del Lazio dalle due pagine (una delle due può mancare). [today] serve a ricavare l'anno
     * dei periodi, che di solito non lo scrivono.
     */
    fun parse(regionalHtml: String?, generalHtml: String?, today: LocalDate = LocalDate.now(ROME)): List<ServiceAlert> {
        val out = ArrayList<ServiceAlert>()
        regionalHtml?.let { html -> section(html, "INFOLAVORI LAZIO")?.let { out += notices(it, today) } }
        generalHtml?.let { html ->
            for ((title, body) in sections(html)) {
                when {
                    title.equals("INFORMAZIONI SUL TRASPORTO REGIONALE", ignoreCase = true) ->
                        regionBlock(body, "LAZIO")?.let { out += notices(it, today) }
                    title.startsWith("INFOTRENI", ignoreCase = true) -> Unit
                    else -> {
                        // Notizia di circolazione: solo se riguarda una linea FL.
                        val lines = linesOf(title)
                        if (lines.isNotEmpty()) {
                            val text = paragraphs(body).joinToString("\n") { plain(it) }.trim()
                            out += alert(title, text.ifEmpty { null }, lines, firstLink(body))
                        }
                    }
                }
            }
        }
        return out.distinctBy { it.header to it.description }
    }

    /**
     * Linee FL citate dal testo (es. "Linee Roma - Fiumicino Aeroporto e Roma - Velletri" → FL1, FL4).
     * [lazio] = testo di una sezione del Lazio: valgono anche i capolinea fuori regione ("Pisa").
     */
    fun linesOf(text: String, lazio: Boolean = false): List<String> =
        LINE_KEYWORDS.filter { (name, words) ->
            words.any { it.containsMatchIn(text) } || (lazio && LAZIO_EXTRA[name].orEmpty().any { it.containsMatchIn(text) })
        }.map { it.first }

    // ------------------------------------------------------------------ struttura della pagina

    /** Voci della pagina: titolo (testo del link dell'intestazione) e contenuto HTML. */
    private fun sections(html: String): List<Pair<String, String>> {
        val heads = HEADING.findAll(html).toList()
        return heads.mapIndexed { i, m ->
            val end = if (i + 1 < heads.size) heads[i + 1].range.first else html.length
            plain(m.groupValues[1]) to html.substring(m.range.last + 1, end)
        }
    }

    private fun section(html: String, title: String): String? =
        sections(html).firstOrNull { it.first.equals(title, ignoreCase = true) }?.second

    /** Parte di una voce tra "REGIONE <name>" e la regione successiva. */
    private fun regionBlock(body: String, name: String): String? {
        val paras = paragraphs(body)
        val start = paras.indexOfFirst { plain(it).equals("REGIONE $name", ignoreCase = true) }
        if (start < 0) return null
        val end = (start + 1 until paras.size).firstOrNull { plain(paras[it]).startsWith("REGIONE ", ignoreCase = true) } ?: paras.size
        return paras.subList(start + 1, end).joinToString("") { "<p>$it</p>" }
    }

    /** Avvisi di un blocco: ogni paragrafo "periodo:" con il titolo che lo precede. */
    private fun notices(block: String, today: LocalDate): List<ServiceAlert> {
        val paras = paragraphs(block)
        val out = ArrayList<ServiceAlert>()
        var title: String? = null
        var titleHtml: String? = null
        for (p in paras) {
            val text = plain(p)
            if (text.isEmpty()) continue
            if (PERIOD.containsMatchIn(p) && title != null) {
                val period = PERIOD.find(p)?.groupValues?.get(1)?.let { plain(it) }.orEmpty()
                out += alert(title, text, linesOf(title, lazio = true), titleHtml?.let { firstLink(it) } ?: firstLink(p), periods(period, today))
            } else {
                title = text
                titleHtml = p
            }
        }
        return out
    }

    private fun alert(
        title: String, text: String?, lines: List<String>, url: String?,
        periods: List<Pair<Long?, Long?>> = emptyList(),
    ) = ServiceAlert(
        id = "trenitalia-" + (title + "|" + text).hashCode().toUInt().toString(16),
        header = "Trenitalia · $title",
        description = text,
        routeLabels = lines,
        stopIds = emptyList(),
        activePeriods = periods,
        url = url,
    )

    // ------------------------------------------------------------------ periodo

    private val ROME: ZoneId = ZoneId.of("Europe/Rome")
    private val MONTHS = listOf(
        "gennaio", "febbraio", "marzo", "aprile", "maggio", "giugno",
        "luglio", "agosto", "settembre", "ottobre", "novembre", "dicembre",
    )
    private val TIME = Regex("""\b\d{1,2}[:.]\d{2}\b""")
    private val TOKEN = Regex("""\p{L}+|\d+""")

    /**
     * Giorni di validità dal periodo in grassetto (epoch secondi, dall'inizio del primo giorno alla
     * fine dell'ultimo). Il testo è libero ma regolare:
     * - "Da lunedì 2 novembre a sabato 12 dicembre", "Da venerdì 4 a lunedì 7 e da venerdì 11 a
     *   sabato 12 dicembre", "In alcune notti da … a …": intervalli (date a coppie);
     * - "Nella notte tra martedì 8 e mercoledì 9 dicembre": un intervallo;
     * - "Nei giorni 7 e 9 dicembre", "Sabato 5 e domenica 6 dicembre": giorni singoli.
     * L'anno, se manca, è quello che mette la data più vicina a [today]. Se non si riconosce nessuna
     * data l'elenco è vuoto (avviso sempre valido, come prima).
     */
    fun periods(period: String, today: LocalDate): List<Pair<Long?, Long?>> {
        // Giorni e mesi nell'ordine del testo; il mese vale per i giorni scritti prima di lui.
        val days = ArrayList<Int>()
        val dates = ArrayList<LocalDate>()
        var ranges = false
        val tokens = TOKEN.findAll(TIME.replace(period.lowercase(), " ")).map { it.value }.toList()
        var i = 0
        while (i < tokens.size) {
            val t = tokens[i]
            val month = MONTHS.indexOf(t) + 1
            when {
                t == "da" || t == "dal" || t == "dalle" || t == "dalla" || t == "tra" -> ranges = true
                t.all { it.isDigit() } && t.length <= 2 -> t.toInt().takeIf { it in 1..31 }?.let(days::add)
                month > 0 -> {
                    val year = tokens.getOrNull(i + 1)?.takeIf { it.length == 4 && it.all(Char::isDigit) }?.toInt()
                    for (d in days) {
                        val date = runCatching { LocalDate.of(year ?: today.year, month, d) }.getOrNull() ?: continue
                        dates += if (year != null) date else nearest(date, today)
                    }
                    days.clear()
                    if (year != null) i++
                }
            }
            i++
        }
        if (dates.isEmpty()) return emptyList()
        fun span(from: LocalDate, to: LocalDate): Pair<Long?, Long?> {
            val (a, b) = if (to < from) to to from else from to to
            return a.atStartOfDay(ROME).toEpochSecond() to b.plusDays(1).atStartOfDay(ROME).toEpochSecond() - 1
        }
        return if (ranges) {
            dates.chunked(2).map { span(it.first(), it.last()) }
        } else {
            dates.map { span(it, it) }
        }
    }

    /** [date] nell'anno prima o dopo, se così è più vicina a [today] (es. "5 gennaio" letto a dicembre). */
    private fun nearest(date: LocalDate, today: LocalDate): LocalDate =
        listOf(date.minusYears(1), date, date.plusYears(1))
            .minBy { kotlin.math.abs(java.time.temporal.ChronoUnit.DAYS.between(today, it)) }

    // ------------------------------------------------------------------ HTML

    private val HEADING = Regex("""<a\b[^>]*class="headingNewsAccordion[^"]*"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
    private val PARAGRAPH = Regex("""<p\b[^>]*>(.*?)</p>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    /** Paragrafo che comincia col periodo in grassetto seguito da ":" ("<b>Da … dicembre</b>:"). */
    private val PERIOD = Regex("""^\s*<b>([^<]*)</b>\s*:""", RegexOption.IGNORE_CASE)
    private val LINK = Regex("""href="([^"]+)"""", RegexOption.IGNORE_CASE)
    private val BR = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val TAG = Regex("""<[^>]+>""")
    private val SPACES = Regex("""[ \t ]+""")

    private fun paragraphs(html: String): List<String> = PARAGRAPH.findAll(html).map { it.groupValues[1] }.toList()

    private fun firstLink(html: String): String? =
        LINK.find(html)?.groupValues?.get(1)?.let { HtmlEntities.decode(it) }?.takeIf { it.startsWith("http") }
            ?.replaceFirst("http://", "https://")

    /** Testo leggibile: a capo per <br>, niente tag, entità decodificate, spazi compattati. */
    private fun plain(html: String): String =
        HtmlEntities.clean(TAG.replace(BR.replace(html, "\n"), ""))
            .lines().map { SPACES.replace(it, " ").trim() }.filter { it.isNotEmpty() }
            .joinToString("\n")

    // ------------------------------------------------------------------ linee

    private fun words(vararg w: String) = w.map { Regex("""\b${Regex.escape(it)}\b""", RegexOption.IGNORE_CASE) }

    /**
     * Località che identificano ogni linea FL (vedi TrainsDbBuilder.LINES). Solo nomi propri della
     * linea: Ciampino e Campoleone sono in comune e non bastano; "Avezzano - Cassino" (non FL) non
     * deve finire in FL6, per questo FL6 vuole Frosinone/Colleferro o "Roma - Cassino".
     */
    private val LINE_KEYWORDS = listOf(
        "FL1" to words("FL1", "Orte", "Fiumicino", "Fara Sabina", "Monterotondo", "Poggio Mirteto"),
        "FL2" to words("FL2", "Tivoli", "Guidonia", "Mandela", "Lunghezza", "Roma - Pescara", "Roma - Avezzano", "Roma - Sulmona"),
        "FL3" to words("FL3", "Viterbo", "Vigna Clara", "Cesano", "Bracciano", "La Storta", "Anguillara", "Roma - Capranica"),
        "FL4" to words("FL4", "Velletri", "Albano", "Frascati", "Castelli"),
        "FL5" to words("FL5", "Roma - Pisa", "Roma - Grosseto", "Civitavecchia", "Ladispoli", "Cerveteri", "Santa Marinella", "Montalto"),
        "FL6" to words("FL6", "Frosinone", "Colleferro", "Valmontone", "Anagni", "Roma - Cassino", "via Cassino"),
        "FL7" to words("FL7", "Formia", "Latina", "Minturno", "Priverno", "via Formia"),
        "FL8" to words("FL8", "Nettuno", "Anzio", "Aprilia"),
    )

    /** Nelle sezioni del Lazio "Roma - Ancona / Pisa / Pescara" indica le linee per Pisa e Pescara. */
    private val LAZIO_EXTRA = mapOf(
        "FL2" to words("Pescara"),
        "FL5" to words("Pisa", "Grosseto"),
    )
}
