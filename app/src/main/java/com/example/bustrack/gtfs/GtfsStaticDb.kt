package com.example.bustrack.gtfs

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Interfaccia minima sui dati statici, così il parser RT è testabile senza Android. */
interface StaticLookup {
    fun route(routeId: String): Route?
    fun trip(tripId: String): Trip?
    fun stop(stopId: String): Stop?
}

/**
 * Accesso in sola lettura al GTFS statico di Roma, preconvertito in SQLite
 * (asset `gtfs.db`, generato da tools/build_gtfs_db.py).
 *
 * Al primo avvio, e dopo ogni aggiornamento dell'app, l'asset viene copiato
 * nella cartella privata perché SQLite non può aprire file direttamente dall'APK.
 */
class GtfsStaticDb private constructor(internal val db: SQLiteDatabase) : StaticLookup {

    private val routes: Map<String, Route> by lazy { loadRoutes() }

    private val hasProfileLengths: Boolean by lazy {
        db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'profile_lengths'", null).use { it.moveToFirst() }
    }
    private val tripCache = object : LinkedHashMap<String, Trip?>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Trip?>) = size > 4000
    }

    override fun route(routeId: String): Route? = routes[routeId]

    fun allRoutes(): Collection<Route> = routes.values

    override fun trip(tripId: String): Trip? = synchronized(tripCache) {
        if (tripCache.containsKey(tripId)) return tripCache[tripId]
        val trip = db.rawQuery(
            "SELECT trip_id, route_id, headsign, direction_id FROM trips WHERE trip_id = ?",
            arrayOf(tripId),
        ).use { c ->
            if (c.moveToFirst()) Trip(
                id = c.getString(0),
                routeId = c.getString(1),
                headsign = c.getStringOrNull(2),
                directionId = if (c.isNull(3)) null else c.getInt(3),
            ) else null
        }
        tripCache[tripId] = trip
        trip
    }

    override fun stop(stopId: String): Stop? =
        db.rawQuery(STOP_SELECT + " WHERE stop_id = ?", arrayOf(stopId)).use { c ->
            if (c.moveToFirst()) c.toStop() else null
        }

    /** Cerca fermate per nome o codice palina; le stazioni FL che corrispondono vengono prima. */
    fun searchStops(query: String, limit: Int = 50): List<Stop> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val like = "%" + q.replace("%", "").replace("_", "") + "%"
        return db.rawQuery(
            "$STOP_SELECT WHERE code = ? OR stop_id = ? OR name LIKE ? " +
                "ORDER BY (code IS ?) DESC, (stop_id GLOB 'S[0-9][0-9][0-9][0-9][0-9]') DESC, name LIMIT ?",
            arrayOf(q, q, like, q, limit.toString()),
        ).use { c -> buildList { while (c.moveToNext()) add(c.toStop()) } }
    }

    /** Tracciati (uno per direzione) delle linee con questo numero, es. "64". Vuoto se non esistono. */
    fun routeShapes(label: String): List<RouteShape> {
        val routeIds = routes.values.filter { it.label.equals(label.trim(), ignoreCase = true) }.map { it.id }
        if (routeIds.isEmpty()) return emptyList()
        val placeholders = routeIds.joinToString(",") { "?" }
        return db.rawQuery(
            "SELECT route_id, direction_id, polyline, is_main FROM route_shapes WHERE route_id IN ($placeholders) " +
                "ORDER BY route_id, direction_id, is_main DESC, trip_count DESC",
            routeIds.toTypedArray(),
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val (lat, lon) = Polyline.decode(c.getString(2))
                    add(RouteShape(c.getString(0), c.getInt(1), lat, lon, main = c.getInt(3) == 1))
                }
            }
        }
    }

    /** Tutte le fermate (per il livello "Fermate" della mappa). */
    fun allStops(): List<Stop> =
        db.rawQuery(STOP_SELECT, null).use { c -> buildList(c.count) { while (c.moveToNext()) add(c.toStop()) } }

    /** Id delle fermate servite dalle linee con questo numero (es. "64"); vuoto se la linea non esiste. */
    fun stopIdsForLine(label: String): Set<String> {
        val routeIds = routes.values.filter { it.label.equals(label.trim(), ignoreCase = true) }.map { it.id }
        if (routeIds.isEmpty()) return emptySet()
        val placeholders = routeIds.joinToString(",") { "?" }
        return db.rawQuery(
            "SELECT DISTINCT stop_id FROM stop_routes WHERE route_id IN ($placeholders)",
            routeIds.toTypedArray(),
        ).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
    }

    /** Linee che servono la fermata secondo l'orario programmato. */
    fun routesForStop(stopId: String): List<Route> =
        db.rawQuery("SELECT route_id FROM stop_routes WHERE stop_id = ?", arrayOf(stopId)).use { c ->
            buildList { while (c.moveToNext()) routes[c.getString(0)]?.let(::add) }
        }.sortedWith(compareBy({ it.label.length }, { it.label }))

    /**
     * Passaggi programmati alla fermata tra [fromEpoch] e [toEpoch] (epoch secondi).
     *
     * Gli orari GTFS sono relativi al "giorno di servizio" e possono superare le 24:00,
     * quindi si interrogano sia il giorno corrente sia quello precedente.
     */
    fun scheduledArrivals(
        stopId: String,
        fromEpoch: Long,
        toEpoch: Long,
        limit: Int = 30,
        /** Solo le corse che ripartono dalla fermata (non quelle che ci finiscono): tabellone dei treni. */
        departuresOnly: Boolean = false,
    ): List<Arrival> {
        // Tabella presente solo se ci sono i treni (profili lunghi quanto: vedi tools/build_trains_db.py).
        val onlyDepartures = departuresOnly && hasProfileLengths
        val departureJoin = if (onlyDepartures) {
            "JOIN profile_lengths pl ON pl.profile_id = ps.profile_id AND ps.idx < pl.stop_count - 1"
        } else ""
        val firstDay = Instant.ofEpochSecond(fromEpoch).atZone(ROME).toLocalDate().minusDays(1)
        val lastDay = Instant.ofEpochSecond(toEpoch).atZone(ROME).toLocalDate()
        val result = mutableListOf<Arrival>()
        var day = firstDay
        while (!day.isAfter(lastDay)) {
            // Riferimento GTFS: "mezzogiorno meno 12 ore", corretto anche nei giorni di cambio ora.
            val base = day.atTime(LocalTime.NOON).atZone(ROME).minusHours(12).toEpochSecond()
            val dateKey = day.year * 10000 + day.monthValue * 100 + day.dayOfMonth
            db.rawQuery(
                """
                SELECT t.trip_id, t.route_id, t.headsign, t.start_sec + ps.offset_sec AS sec, t.service_id
                FROM profile_stops ps
                $departureJoin
                JOIN trips t ON t.profile_id = ps.profile_id
                JOIN calendar_dates c ON c.service_id = t.service_id AND c.date = ?
                WHERE ps.stop_id = ? AND sec BETWEEN CAST(? AS INTEGER) AND CAST(? AS INTEGER)
                ORDER BY sec LIMIT ?
                """.trimIndent(),
                arrayOf(
                    dateKey.toString(), stopId,
                    (fromEpoch - base).toString(), (toEpoch - base).toString(), limit.toString(),
                ),
            ).use { c ->
                while (c.moveToNext()) {
                    val routeId = c.getString(1)
                    val tripId = c.getString(0)
                    result += Arrival(
                        tripId = tripId,
                        routeId = routeId,
                        routeLabel = routes[routeId]?.label ?: routeId,
                        headsign = c.getStringOrNull(2),
                        stopId = stopId,
                        time = base + c.getLong(3),
                        delaySeconds = null,
                        vehicleId = null,
                        isRealtime = false,
                        serviceId = c.getString(4),
                        trainNumber = trainNumberOf(tripId),
                    )
                }
            }
            day = day.plusDays(1)
        }
        // Il feed di Roma sovrappone due versioni dell'orario (prefissi "0#" e "1#") e a volte
        // servizi diversi con la stessa corsa: stessa linea, destinazione e orario = un solo passaggio.
        return result.sortedBy { it.time }
            .distinctBy { Triple(it.routeId, it.headsign, it.time) }
            .take(limit)
    }

    /**
     * Capolinea delle corse indicate, scelto tra [candidates] (fermate): corsa → fermata finale, per le
     * corse che terminano in una di esse. Ricerca per chiave (fermata, profilo, ultima posizione):
     * profile_stops non ha un indice per profilo, e scorrerla tutta richiederebbe decine di secondi.
     */
    fun endingAt(tripIds: Collection<String>, candidates: Collection<String>): Map<String, String> = buildMap {
        if (!hasProfileLengths || candidates.isEmpty()) return@buildMap
        val stops = candidates.distinct()
        tripIds.distinct().chunked(400).forEach { chunk ->
            db.rawQuery(
                """
                SELECT t.trip_id, ps.stop_id FROM trips t
                JOIN profile_lengths pl ON pl.profile_id = t.profile_id
                JOIN profile_stops ps ON ps.stop_id IN (${stops.joinToString(",") { "?" }})
                  AND ps.profile_id = t.profile_id AND ps.idx = pl.stop_count - 1
                WHERE t.trip_id IN (${chunk.joinToString(",") { "?" }})
                """.trimIndent(),
                (stops + chunk).toTypedArray(),
            ).use { c -> while (c.moveToNext()) put(c.getString(0), c.getString(1)) }
        }
    }

    /** service_id delle corse indicate (quelle sconosciute mancano dalla mappa). */
    fun serviceIds(tripIds: Collection<String>): Map<String, String> = buildMap {
        tripIds.distinct().chunked(500).forEach { chunk ->
            val placeholders = chunk.joinToString(",") { "?" }
            db.rawQuery(
                "SELECT trip_id, service_id FROM trips WHERE trip_id IN ($placeholders)",
                chunk.toTypedArray(),
            ).use { c -> while (c.moveToNext()) put(c.getString(0), c.getString(1)) }
        }
    }

    /** Linee il cui numero corrisponde alla ricerca: prima l'esatta, poi quelle che iniziano così. */
    fun searchRoutes(query: String, limit: Int = 8): List<Route> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return routes.values
            .filter { it.label.startsWith(q, ignoreCase = true) }
            .sortedWith(compareBy({ !it.label.equals(q, ignoreCase = true) }, { it.label.length }, { it.label }))
            .take(limit)
    }

    /** Percorso tipico per ciascuna direzione della linea (1 per le circolari). */
    fun routePatterns(routeId: String): List<RoutePattern> =
        db.rawQuery(
            "SELECT direction_id, headsign, stop_ids FROM route_patterns WHERE route_id = ? ORDER BY direction_id",
            arrayOf(routeId),
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val stopIds = c.getString(2).split(',')
                    add(
                        RoutePattern(
                            routeId = routeId,
                            directionId = c.getInt(0),
                            headsign = c.getStringOrNull(1),
                            stopIds = stopIds,
                            fromStopName = stop(stopIds.first())?.name,
                        )
                    )
                }
            }
        }

    /**
     * Varianti del percorso di [pattern]: le corse della linea in quella direzione raggruppate per
     * sequenza di fermate (più profili d'orario possono avere la stessa sequenza).
     */
    fun routeVariants(pattern: RoutePattern): List<RouteVariant> {
        // Corse per profilo (trips non ha indice per linea: ~175 mila righe, una lettura veloce).
        val tripsByProfile = HashMap<Long, Int>()
        db.rawQuery(
            "SELECT profile_id, COUNT(*) FROM trips WHERE route_id = ? AND COALESCE(direction_id, 0) = CAST(? AS INTEGER) AND profile_id IS NOT NULL GROUP BY profile_id",
            arrayOf(pattern.routeId, pattern.directionId.toString()),
        ).use { c -> while (c.moveToNext()) tripsByProfile[c.getLong(0)] = c.getInt(1) }
        if (tripsByProfile.size < 2) return emptyList()
        // Fermate dei profili: per fermata della linea (chiave primaria di profile_stops), non per
        // profilo, che non ha indice.
        val stopIds = db.rawQuery("SELECT stop_id FROM stop_routes WHERE route_id = ?", arrayOf(pattern.routeId)).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        val byProfile = HashMap<Long, java.util.TreeMap<Int, String>>()
        stopIds.chunked(400).forEach { chunk ->
            db.rawQuery(
                "SELECT stop_id, profile_id, idx FROM profile_stops WHERE stop_id IN (${chunk.joinToString(",") { "?" }})",
                chunk.toTypedArray(),
            ).use { c ->
                while (c.moveToNext()) {
                    val profile = c.getLong(1)
                    if (profile in tripsByProfile) byProfile.getOrPut(profile) { java.util.TreeMap() }[c.getInt(2)] = c.getString(0)
                }
            }
        }
        val trips = HashMap<List<String>, Int>()
        val profiles = HashMap<List<String>, MutableList<Long>>()
        byProfile.forEach { (profile, stops) ->
            val seq = stops.values.toList()
            trips[seq] = (trips[seq] ?: 0) + tripsByProfile.getValue(profile)
            profiles.getOrPut(seq) { ArrayList() } += profile
        }
        val names = HashMap<String, String?>()
        return routeVariants(pattern.stopIds, trips, stopName = { id -> names.getOrPut(id) { stop(id)?.name } })
            .map { it.copy(profileIds = profiles[it.stopIds].orEmpty()) }
    }

    /**
     * Partenze programmate di una variante del percorso ([RouteVariant.profileIds]) dalla sua prima
     * fermata nel giorno di servizio [date]: solo le corse che fanno proprio quel percorso.
     */
    fun departuresOfVariant(variant: RouteVariant, date: LocalDate): List<Departure> {
        val first = variant.stopIds.firstOrNull() ?: return emptyList()
        if (variant.profileIds.isEmpty()) return emptyList()
        val base = date.atTime(LocalTime.NOON).atZone(ROME).minusHours(12).toEpochSecond()
        val dateKey = date.year * 10000 + date.monthValue * 100 + date.dayOfMonth
        return variant.profileIds.chunked(400).flatMap { chunk ->
            db.rawQuery(
                """
                SELECT t.trip_id, t.headsign, t.start_sec + ps.offset_sec AS sec
                FROM trips t
                JOIN profile_stops ps ON ps.stop_id = ? AND ps.profile_id = t.profile_id AND ps.idx = 0
                JOIN calendar_dates c ON c.service_id = t.service_id AND c.date = CAST(? AS INTEGER)
                WHERE t.profile_id IN (${chunk.joinToString(",") { "?" }})
                """.trimIndent(),
                arrayOf(first, dateKey.toString()) + chunk.map { it.toString() },
            ).use { c ->
                buildList {
                    while (c.moveToNext()) add(Departure(c.getString(0), base + c.getLong(2), c.getStringOrNull(1)))
                }
            }
        }
            .sortedBy { it.time }
            // Versioni sovrapposte dell'orario: stessa ora e destinazione = una sola partenza.
            .distinctBy { it.time to it.headsign }
    }

    /** Fermate nell'ordine dato; gli id sconosciuti vengono saltati. */
    fun stopsInOrder(stopIds: List<String>): List<Stop> {
        if (stopIds.isEmpty()) return emptyList()
        val placeholders = stopIds.joinToString(",") { "?" }
        val byId = db.rawQuery("$STOP_SELECT WHERE stop_id IN ($placeholders)", stopIds.toTypedArray()).use { c ->
            buildMap { while (c.moveToNext()) c.toStop().let { put(it.id, it) } }
        }
        return stopIds.mapNotNull(byId::get)
    }

    /**
     * Partenze programmate della linea, nella direzione data, dalla fermata [firstStopId]
     * (il capolinea del percorso tipico) nel giorno di servizio [date].
     * Le corse di varianti che partono da un'altra fermata non sono incluse.
     */
    fun departuresFromFirstStop(routeId: String, directionId: Int, firstStopId: String, date: LocalDate): List<Departure> {
        val base = date.atTime(LocalTime.NOON).atZone(ROME).minusHours(12).toEpochSecond()
        val dateKey = date.year * 10000 + date.monthValue * 100 + date.dayOfMonth
        return db.rawQuery(
            """
            SELECT t.trip_id, t.headsign, t.start_sec + ps.offset_sec AS sec
            FROM profile_stops ps
            JOIN trips t ON t.profile_id = ps.profile_id
            JOIN calendar_dates c ON c.service_id = t.service_id AND c.date = CAST(? AS INTEGER)
            WHERE ps.stop_id = ? AND ps.idx = 0 AND t.route_id = ?
              AND COALESCE(t.direction_id, 0) = CAST(? AS INTEGER)
            ORDER BY sec
            """.trimIndent(),
            arrayOf(dateKey.toString(), firstStopId, routeId, directionId.toString()),
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(Departure(c.getString(0), base + c.getLong(2), c.getStringOrNull(1)))
            }
        }
            // Versioni sovrapposte dell'orario: stessa ora e destinazione = una sola partenza.
            .distinctBy { it.time to it.headsign }
    }

    fun meta(key: String): String? =
        db.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    private fun loadRoutes(): Map<String, Route> =
        db.rawQuery(
            "SELECT r.route_id, r.short_name, r.long_name, r.route_type, r.agency_name FROM routes r",
            null,
        ).use { c ->
            buildMap {
                while (c.moveToNext()) {
                    val route = Route(
                        id = c.getString(0),
                        shortName = c.getStringOrNull(1),
                        longName = c.getStringOrNull(2),
                        type = c.getInt(3),
                        agencyName = c.getStringOrNull(4),
                    )
                    put(route.id, route)
                }
            }
        }

    private fun android.database.Cursor.toStop() = Stop(
        id = getString(0),
        code = getStringOrNull(1),
        name = getString(2),
        lat = getDouble(3),
        lon = getDouble(4),
    )

    private fun android.database.Cursor.getStringOrNull(i: Int): String? = if (isNull(i)) null else getString(i)

    companion object {
        private const val ASSET_NAME = "gtfs.db"
        private val ROME: ZoneId = ZoneId.of("Europe/Rome")
        private const val STOP_SELECT = "SELECT stop_id, code, name, lat, lon FROM stops"

        /** Database costruito sul telefono dall'aggiornamento automatico (vedi GtfsUpdater). */
        private const val DOWNLOADED_NAME = "gtfs-downloaded.db"
        /** Treni regionali FL (tools/build_trains_db.py): incluso nell'app e scaricato (TrainsUpdater). */
        private const val TRAINS_ASSET_NAME = "trains.db"
        private const val TRAINS_DOWNLOADED_NAME = "trains-downloaded.db"
        /** Ferrovie Roma-Lido e Roma-Viterbo (tools/build_cotral_db.py): incluso nell'app e scaricato (CotralUpdater). */
        private const val COTRAL_ASSET_NAME = "cotral.db"
        private const val COTRAL_DOWNLOADED_NAME = "cotral-downloaded.db"
        /** Bus Cotral da e per Roma (tools/build_cotral_bus_db.py): incluso nell'app e scaricato (CotralBusUpdater). */
        private const val COTRAL_BUS_ASSET_NAME = "cotralbus.db"
        private const val COTRAL_BUS_DOWNLOADED_NAME = "cotralbus-downloaded.db"
        /** Database usato dall'app: quello di Roma Mobilità con dentro anche treni FL, ferrovie e bus Cotral. */
        private const val MERGED_NAME = "gtfs-merged.db"
        /** Versione dello schema che questa versione dell'app sa leggere. */
        const val SCHEMA_VERSION = 5

        /** Dati essenziali di un database (tabella meta). */
        data class DbInfo(
            val schemaVersion: Int,
            val feedEndDate: String,
            val sourceMd5: String?,
            val builtAt: String,
            /** Solo database dei treni (o unito): identificativo del file NeTEx sul NAP e date. */
            val sourceId: String? = null,
            val trainsSourceId: String? = null,
            val trainsBuiltAt: String? = null,
            val trainsFeedEndDate: String? = null,
            /** Database unito: da quale database di Roma Mobilità è stato fatto. */
            val mergedBase: String? = null,
            /** Tutta la tabella meta (nel database unito: "<prefisso>_source_id"… di ogni database aggiunto). */
            val meta: Map<String, String> = emptyMap(),
        )

        fun readInfo(file: File): DbInfo? {
            if (!file.exists()) return null
            return runCatching {
                SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    val meta = db.rawQuery("SELECT key, value FROM meta", null).use { c ->
                        buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) }
                    }
                    DbInfo(
                        schemaVersion = meta["schema_version"]?.toIntOrNull() ?: 0,
                        feedEndDate = meta["feed_end_date"].orEmpty(),
                        sourceMd5 = meta["source_md5"],
                        builtAt = meta["built_at"].orEmpty(),
                        sourceId = meta["source_id"],
                        trainsSourceId = meta["trains_source_id"],
                        trainsBuiltAt = meta["trains_built_at"],
                        trainsFeedEndDate = meta["trains_feed_end_date"],
                        mergedBase = meta["merged_base"],
                        meta = meta,
                    )
                }
            }.getOrNull()
        }

        @Volatile private var shared: GtfsStaticDb? = null
        private val lock = Any()

        /** Istanza condivisa da tutta l'app (schermate e servizio di avviso). Fuori dal main thread. */
        fun shared(context: Context): GtfsStaticDb =
            shared ?: synchronized(lock) { shared ?: open(context.applicationContext).also { shared = it } }

        /** Info del database di Roma Mobilità in uso (per l'aggiornamento automatico del GTFS). */
        fun currentInfo(context: Context): DbInfo? = readInfo(chooseBase(context.applicationContext))

        /** Info del database dei treni in uso (per l'aggiornamento automatico degli orari Trenitalia). */
        fun currentTrainsInfo(context: Context): DbInfo? = chooseTrains(context.applicationContext)?.let(::readInfo)

        /**
         * Installa un database di Roma Mobilità appena costruito e fa passare l'app al nuovo: la prossima
         * richiesta lo apre (unendoci i treni); il vecchio si chiude dopo un minuto, per non interrompere
         * letture in corso.
         */
        fun installDownloaded(context: Context, built: File) = install(context, built, DOWNLOADED_NAME)

        /** Come [installDownloaded], per il database dei treni FL. */
        fun installTrains(context: Context, built: File) = install(context, built, TRAINS_DOWNLOADED_NAME)

        /** Info del database delle ferrovie Cotral in uso (per il suo aggiornamento automatico). */
        fun currentCotralInfo(context: Context): DbInfo? = chooseCotral(context.applicationContext)?.let(::readInfo)

        /** Come [installDownloaded], per il database delle ferrovie Cotral. */
        fun installCotral(context: Context, built: File) = install(context, built, COTRAL_DOWNLOADED_NAME)

        /** Info del database dei bus Cotral in uso (per il suo aggiornamento automatico). */
        fun currentCotralBusInfo(context: Context): DbInfo? = chooseCotralBus(context.applicationContext)?.let(::readInfo)

        /** Come [installDownloaded], per il database dei bus Cotral. */
        fun installCotralBus(context: Context, built: File) = install(context, built, COTRAL_BUS_DOWNLOADED_NAME)

        /** Coordinate delle fermate del solo database di Roma Mobilità (cioè di "Roma", per i bus Cotral). */
        fun forEachBaseStop(context: Context, action: (lat: Double, lon: Double) -> Unit) {
            val base = chooseBase(context.applicationContext)
            SQLiteDatabase.openDatabase(base.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT lat, lon FROM stops", null).use { c -> while (c.moveToNext()) action(c.getDouble(0), c.getDouble(1)) }
            }
        }

        private fun install(context: Context, built: File, name: String) {
            val target = File(context.noBackupFilesDir, name)
            val tmp = File(target.path + ".tmp")
            built.copyTo(tmp, overwrite = true)
            check(tmp.renameTo(target) || (target.delete() && tmp.renameTo(target))) {
                "Impossibile installare $name"
            }
            synchronized(lock) {
                val old = shared
                shared = null
                old?.let { db ->
                    java.util.concurrent.Executors.newSingleThreadScheduledExecutor().schedule(
                        { runCatching { db.db.close() } }, 60, java.util.concurrent.TimeUnit.SECONDS,
                    )
                }
            }
        }

        /** Copia un asset nella cartella privata se manca o se l'app è stata aggiornata. */
        private fun copyAsset(context: Context, name: String): File {
            val asset = File(context.noBackupFilesDir, name)
            val appUpdatedAt = context.packageManager
                .getPackageInfo(context.packageName, 0).lastUpdateTime
            if (!asset.exists() || asset.lastModified() < appUpdatedAt) {
                val tmp = File(asset.parentFile, "$name.tmp")
                context.assets.open(name).use { input ->
                    tmp.outputStream().use { input.copyTo(it) }
                }
                check(tmp.renameTo(asset) || (asset.delete() && tmp.renameTo(asset))) {
                    "Impossibile installare $name"
                }
            }
            return asset
        }

        /** Il più recente tra il database incluso nell'app e quello scaricato. */
        private fun newest(asset: File, downloaded: File): File {
            // Lo scaricato vince se questa versione dell'app sa leggerlo ed è più recente
            // (validità più lunga, o stessa validità ma costruito dopo) di quello incluso.
            val d = readInfo(downloaded)?.takeIf { it.schemaVersion == SCHEMA_VERSION } ?: return asset
            val a = readInfo(asset) ?: return downloaded
            val newer = d.feedEndDate > a.feedEndDate || (d.feedEndDate == a.feedEndDate && d.builtAt > a.builtAt)
            return if (newer) downloaded else asset
        }

        /** Database di Roma Mobilità (bus, tram, metro) da usare. */
        private fun chooseBase(context: Context): File =
            newest(copyAsset(context, ASSET_NAME), File(context.noBackupFilesDir, DOWNLOADED_NAME))

        /** Database aggiuntivo da usare, tra quello incluso nell'app e quello scaricato (null se mancano). */
        private fun chooseExtra(context: Context, assetName: String, downloadedName: String): File? {
            val asset = runCatching { copyAsset(context, assetName) }.getOrNull()
            val downloaded = File(context.noBackupFilesDir, downloadedName)
            return when {
                asset == null -> downloaded.takeIf { readInfo(it)?.schemaVersion == SCHEMA_VERSION }
                else -> newest(asset, downloaded)
            }
        }

        /** Database dei treni FL da usare (null se manca, es. asset assente). */
        private fun chooseTrains(context: Context): File? = chooseExtra(context, TRAINS_ASSET_NAME, TRAINS_DOWNLOADED_NAME)

        /** Database delle ferrovie Cotral (Roma-Lido, Roma-Viterbo) da usare (null se manca). */
        private fun chooseCotral(context: Context): File? = chooseExtra(context, COTRAL_ASSET_NAME, COTRAL_DOWNLOADED_NAME)

        /** Database dei bus Cotral da e per Roma da usare (null se manca). */
        private fun chooseCotralBus(context: Context): File? = chooseExtra(context, COTRAL_BUS_ASSET_NAME, COTRAL_BUS_DOWNLOADED_NAME)

        /** Prefissi delle chiavi in meta dei database aggiuntivi, nell'ordine di unione. */
        private val EXTRA_PREFIXES = listOf("trains", "cotral", "cotralbus")

        /** Database da unire a quello di Roma Mobilità: file, info e prefisso delle sue chiavi in meta. */
        private class Extra(val file: File, val info: DbInfo, val metaPrefix: String)

        /**
         * Database usato dall'app: quello di Roma Mobilità con dentro i treni FL e le ferrovie Cotral (stesse
         * tabelle, id diversi; i profili orari di ognuno vengono spostati dopo i precedenti). Si
         * ricostruisce (~1 s: copia di ~23 MB e qualche migliaio di righe) solo se è cambiato uno dei
         * database; se l'unione non riesce si usa il solo database di Roma Mobilità.
         */
        private fun chooseFile(context: Context): File {
            val base = chooseBase(context)
            val baseInfo = readInfo(base) ?: return base
            val extras = listOfNotNull(
                chooseTrains(context)?.let { f -> readInfo(f)?.takeIf { it.schemaVersion == SCHEMA_VERSION }?.let { Extra(f, it, "trains") } },
                chooseCotral(context)?.let { f -> readInfo(f)?.takeIf { it.schemaVersion == SCHEMA_VERSION }?.let { Extra(f, it, "cotral") } },
                chooseCotralBus(context)?.let { f -> readInfo(f)?.takeIf { it.schemaVersion == SCHEMA_VERSION }?.let { Extra(f, it, "cotralbus") } },
            )
            if (extras.isEmpty()) return base
            val baseKey = "${base.name}|${baseInfo.sourceMd5}|${baseInfo.builtAt}"
            val merged = File(context.noBackupFilesDir, MERGED_NAME)
            readInfo(merged)?.let { m ->
                // Ancora valido se è fatto dallo stesso database di Roma Mobilità e contiene esattamente
                // gli stessi database aggiuntivi (stessa origine e stessa data di costruzione).
                val same = EXTRA_PREFIXES.all { p ->
                    val info = extras.firstOrNull { it.metaPrefix == p }?.info
                    m.meta["${p}_built_at"].orEmpty() == info?.builtAt.orEmpty() &&
                        m.meta["${p}_source_id"].orEmpty() == info?.sourceId.orEmpty()
                }
                if (m.mergedBase == baseKey && same) return merged
            }
            return runCatching { merge(base, extras, baseKey, merged) }
                .onFailure { android.util.Log.e("BusTrack", "Unione con treni FL e Cotral non riuscita", it) }
                .getOrDefault(base)
        }

        private fun merge(base: File, extras: List<Extra>, baseKey: String, out: File): File {
            val started = System.nanoTime()
            val tmp = File(out.path + ".tmp")
            File(tmp.path + "-journal").delete()
            base.copyTo(tmp, overwrite = true)
            SQLiteDatabase.openDatabase(tmp.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.rawQuery("PRAGMA journal_mode = OFF", null).close()
                db.execSQL("CREATE TABLE IF NOT EXISTS main.profile_lengths (profile_id INTEGER PRIMARY KEY, stop_count INTEGER NOT NULL)")
                for (extra in extras) {
                    db.execSQL("ATTACH DATABASE ? AS t", arrayOf(extra.file.path))
                    val offset = db.rawQuery("SELECT COALESCE(MAX(profile_id), -1) + 1 FROM main.profile_stops", null)
                        .use { it.moveToFirst(); it.getLong(0) }
                    db.beginTransaction()
                    try {
                        for (table in listOf("routes", "stops", "route_patterns", "route_shapes", "calendar_dates", "stop_routes")) {
                            db.execSQL("INSERT OR IGNORE INTO main.$table SELECT * FROM t.$table")
                        }
                        db.execSQL(
                            "INSERT OR IGNORE INTO main.trips SELECT trip_id, route_id, headsign, direction_id, service_id, " +
                                "profile_id + $offset, start_sec FROM t.trips"
                        )
                        db.execSQL(
                            "INSERT OR IGNORE INTO main.profile_stops SELECT stop_id, profile_id + $offset, idx, offset_sec FROM t.profile_stops"
                        )
                        db.execSQL("INSERT OR IGNORE INTO main.profile_lengths SELECT profile_id + $offset, stop_count FROM t.profile_lengths")
                        val meta = db.compileStatement("INSERT OR REPLACE INTO main.meta VALUES (?, ?)")
                        listOf(
                            "${extra.metaPrefix}_source_id" to extra.info.sourceId.orEmpty(),
                            "${extra.metaPrefix}_built_at" to extra.info.builtAt,
                            "${extra.metaPrefix}_feed_end_date" to extra.info.feedEndDate,
                        ).forEach { (k, v) -> meta.bindString(1, k); meta.bindString(2, v); meta.executeInsert() }
                        db.setTransactionSuccessful()
                    } finally {
                        db.endTransaction()
                    }
                    db.execSQL("DETACH DATABASE t")
                }
                db.compileStatement("INSERT OR REPLACE INTO main.meta VALUES (?, ?)").apply {
                    bindString(1, "merged_base"); bindString(2, baseKey); executeInsert()
                }
            }
            File(tmp.path + "-journal").delete()
            check(tmp.renameTo(out) || (out.delete() && tmp.renameTo(out))) { "Impossibile installare $MERGED_NAME" }
            android.util.Log.i("BusTrack", "Uniti al database: ${extras.joinToString { it.metaPrefix }} in ${(System.nanoTime() - started) / 1_000_000} ms")
            return out
        }

        /** Da chiamare fuori dal main thread: la prima volta copia ~23 MB. */
        fun open(context: Context): GtfsStaticDb {
            val file = chooseFile(context)
            val db = SQLiteDatabase.openDatabase(
                file.path,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            )
            return GtfsStaticDb(db)
        }
    }
}
