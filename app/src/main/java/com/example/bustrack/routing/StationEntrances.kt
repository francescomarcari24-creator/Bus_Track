package com.example.bustrack.routing

import android.content.Context
import android.util.Log
import com.example.bustrack.gtfs.distanceMeters

/**
 * Accesso di una stazione (metro o FL): punto in strada e [innerMeters] = percorso dentro la
 * stazione (scale, mezzanini, sottopassaggi) da qui ai binari.
 */
class StationEntrance(val lat: Double, val lon: Double, val innerMeters: Double)

/**
 * Ingressi delle stazioni, da OpenStreetMap (tools/build_station_entrances.py → asset
 * station_entrances.tsv), più le correzioni di [MANUAL].
 *
 * - [replace]: fermate (metro) raggiungibili solo dai loro ingressi: le coordinate della fermata sono
 *   sotto terra e l'incrocio più vicino non è un accesso. Per le stazioni FL gli ingressi si aggiungono
 *   al punto della stazione (il fabbricato viaggiatori).
 */
class StationEntrances(val byStop: Map<String, List<StationEntrance>>, val replace: Set<String>, val version: String) {

    /**
     * Ingressi agganciati al grafo, negli indici di [stopIndex]: fermata → (incrocio, metri
     * dall'incrocio ai binari). Gli ingressi lontani dalle strade si scartano.
     */
    fun nodes(graph: WalkGraph, stopIndex: Map<String, Int>): Map<Int, List<Pair<Int, Double>>> =
        byStop.entries.mapNotNull { (id, list) ->
            val i = stopIndex[id] ?: return@mapNotNull null
            val snapped = list.mapNotNull { e ->
                graph.nearestNode(e.lat, e.lon, ENTRANCE_SNAP_M)?.let { n ->
                    n to e.innerMeters + distanceMeters(e.lat, e.lon, graph.nodeLat[n], graph.nodeLon[n])
                }
            }.distinctBy { it.first }
            if (snapped.isEmpty()) null else i to snapped
        }.toMap()

    /** Fermate da raggiungere solo dagli ingressi (quelle di [replace] con almeno un ingresso agganciato). */
    fun replaced(nodes: Map<Int, List<Pair<Int, Double>>>, stopIds: Array<String>): Set<Int> =
        nodes.keys.filterTo(HashSet()) { stopIds[it] in replace }

    companion object {
        private const val TAG = "BusTrack"
        private const val ASSET = "station_entrances.tsv"
        /** Distanza massima di un ingresso dalla strada più vicina del grafo pedonale. */
        private const val ENTRANCE_SNAP_M = 80.0

        /**
         * Correzioni a mano, in aggiunta agli ingressi di OpenStreetMap. Roma Ostiense: il
         * sottopassaggio con i tapis roulant porta dai binari alla metro Piramide (in OSM non è un
         * ingresso della stazione).
         */
        private val MANUAL: Map<String, List<StationEntrance>> = mapOf(
            "S08406" to listOf(StationEntrance(41.875651, 12.481967, 250.0)),
        )

        /**
         * Fermate che usano gli ingressi di altre (stesso fabbricato): a EUR Magliana e San Paolo la
         * Roma-Lido e la metro B hanno gli stessi accessi, ma in OpenStreetMap gli ingressi sono
         * legati solo alla metro. Per ogni ingresso si tiene il percorso interno più corto fra
         * quelli delle fermate indicate. Si aggiungono al punto della stazione (come per le FL).
         */
        private val SHARED: Map<String, List<String>> = mapOf(
            "RL_EURMAGLIANA" to listOf("BD19", "BP4"),
            "RL_SANPAOLO" to listOf("BD17", "BP6"),
        )

        @Volatile private var cached: StationEntrances? = null

        fun load(context: Context): StationEntrances = cached ?: synchronized(this) {
            cached ?: read(runCatching { context.assets.open(ASSET).bufferedReader(Charsets.UTF_8).readText() }
                .onFailure { Log.w(TAG, "Ingressi delle stazioni non disponibili: ${it.message}") }
                .getOrDefault("")).also { cached = it }
        }

        /**
         * Righe "stop_id lat lon inner_m replace" separate da tabulazioni; "#" = commento (la prima
         * riga "# version …" dà la versione, che entra nella chiave degli orari salvati).
         */
        fun read(tsv: String): StationEntrances {
            val byStop = HashMap<String, MutableList<StationEntrance>>()
            val replace = HashSet<String>()
            var version = "0"
            for (line in tsv.lineSequence()) {
                if (line.startsWith("# version ")) { version = line.removePrefix("# version ").trim(); continue }
                if (line.isBlank() || line.startsWith("#")) continue
                val f = line.split('\t')
                if (f.size < 5) continue
                val lat = f[1].toDoubleOrNull() ?: continue
                val lon = f[2].toDoubleOrNull() ?: continue
                val inner = f[3].toDoubleOrNull() ?: continue
                byStop.getOrPut(f[0]) { ArrayList(4) } += StationEntrance(lat, lon, inner)
                if (f[4] == "1") replace += f[0]
            }
            for ((id, list) in MANUAL) byStop.getOrPut(id) { ArrayList(4) } += list
            for ((id, sources) in SHARED) {
                val shared = sources.flatMap { byStop[it].orEmpty() }
                    .groupBy { it.lat to it.lon }
                    .map { (_, same) -> same.minBy { it.innerMeters } }
                if (shared.isNotEmpty()) byStop.getOrPut(id) { ArrayList(4) } += shared
            }
            return StationEntrances(byStop, replace, "$version+m${MANUAL.size}s${SHARED.size}")
        }
    }
}
