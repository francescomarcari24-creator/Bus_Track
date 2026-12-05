package com.example.bustrack.gtfs.update

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.ConnectivityManager
import android.util.Log
import com.example.bustrack.gtfs.GtfsStaticDb
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Aggiornamento automatico degli orari dei bus Cotral che partono o arrivano a Roma: Cotral pubblica
 * il GTFS dei bus (~34 MB) con orari di poche settimane e lo rinnova spesso. A ogni controllo si chiede
 * solo l'intestazione del file (data e dimensione, richiesta leggera); se è cambiato lo si scarica (in
 * Wi-Fi, o anche su rete a consumo se gli orari in uso stanno per scadere), si costruisce il database
 * ([CotralBusDbBuilder]), lo si controlla e lo si installa ([GtfsStaticDb.installCotralBus]).
 */
class CotralBusUpdater(private val context: Context) {

    sealed interface Result {
        data object UpToDate : Result
        data object WaitingForWifi : Result
        data class Updated(val feedEndDate: String) : Result
    }

    fun run(force: Boolean = false): Result {
        val stamp = publishedStamp()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val current = GtfsStaticDb.currentCotralBusInfo(context)
        // Il server di Cotral ha due copie del file con date diverse di un secondo, e risponde a caso
        // con l'una o l'altra: si ricordano tutte le intestazioni viste per il contenuto in uso.
        val seen = if (prefs.getString(KEY_MD5, null) == current?.sourceId) prefs.getStringSet(KEY_STAMPS, null).orEmpty() else emptySet()
        Log.i(TAG, "Bus Cotral: pubblicato $stamp, già visti $seen (in uso valido fino al ${current?.feedEndDate})")
        if (!force && current != null && stamp in seen) return Result.UpToDate
        fun remember(md5: String) {
            val known = if (prefs.getString(KEY_MD5, null) == md5) prefs.getStringSet(KEY_STAMPS, null).orEmpty() else emptySet()
            prefs.edit().putStringSet(KEY_STAMPS, known + stamp).putString(KEY_MD5, md5).apply()
        }
        val wifiOnly = com.example.bustrack.settings.AppSettings.get(context).gtfsWifiOnly.value
        if (!force && wifiOnly && isMetered() && !GtfsUpdater.expiresSoon(current?.feedEndDate)) return Result.WaitingForWifi

        val dir = File(context.noBackupFilesDir, "cotralbus-update").apply { mkdirs() }
        val zip = File(dir, "GTFS_COTRAL.zip")
        val built = File(dir, "cotralbus-new.db")
        try {
            download(URL_GTFS, zip)
            val md5 = md5(zip)
            if (!force && current?.sourceId == md5) {
                // Stesso contenuto di quello in uso (es. quello incluso nell'app): basta ricordarselo.
                remember(md5)
                return Result.UpToDate
            }
            val cells = HashSet<Long>(32_768)
            GtfsStaticDb.forEachBaseStop(context) { lat, lon -> cells += CotralBusDbBuilder.cellOf(lat, lon) }
            check(cells.size > 1000) { "Fermate di Roma Mobilità non disponibili" }
            CotralBusDbBuilder(zip, md5, cells).apply { onProgress = { Log.i(TAG, "Bus Cotral: $it") } }.build(built)
            val info = validate(built)
            GtfsStaticDb.installCotralBus(context, built)
            remember(md5)
            Log.i(TAG, "Orari dei bus Cotral aggiornati: validi fino al ${info.feedEndDate}")
            return Result.Updated(info.feedEndDate)
        } finally {
            zip.delete()
            built.delete()
            File(built.path + "-journal").delete()
        }
    }

    private fun validate(file: File): GtfsStaticDb.Companion.DbInfo {
        val info = GtfsStaticDb.readInfo(file) ?: throw IOException("Database dei bus Cotral illeggibile")
        check(info.schemaVersion == GtfsDbBuilder.SCHEMA_VERSION) { "Schema ${info.schemaVersion} inatteso" }
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            fun count(sql: String) = db.rawQuery(sql, null).use { it.moveToFirst(); it.getLong(0) }
            check(count("SELECT COUNT(*) FROM routes") > 100) { "Troppe poche linee" }
            check(count("SELECT COUNT(*) FROM stops") > 1000) { "Troppe poche fermate" }
            check(count("SELECT COUNT(*) FROM trips") > 5000) { "Troppe poche corse" }
        }
        check(!GtfsUpdater.expired(info.feedEndDate)) { "L'orario pubblicato è già scaduto (${info.feedEndDate})" }
        return info
    }

    /** "Last-Modified|dimensione" del file pubblicato, da una richiesta HEAD. */
    private fun publishedStamp(): String {
        val conn = URL(URL_GTFS).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "HEAD"
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", "BusTrack")
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code da $URL_GTFS")
            return "${conn.getHeaderField("Last-Modified")}|${conn.contentLengthLong}"
        } finally {
            conn.disconnect()
        }
    }

    private fun download(url: String, out: File) {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.setRequestProperty("User-Agent", "BusTrack")
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code da $url")
            val tmp = File(out.path + ".part")
            conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
            val expected = conn.contentLengthLong
            if (expected > 0 && tmp.length() != expected) throw IOException("Download incompleto: ${tmp.length()} di $expected byte")
            if (!tmp.renameTo(out) && !(out.delete() && tmp.renameTo(out))) throw IOException("Impossibile salvare il GTFS dei bus Cotral")
        } finally {
            conn.disconnect()
        }
    }

    private fun md5(file: File): String {
        val digest = MessageDigest.getInstance("MD5")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun isMetered(): Boolean =
        context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: true

    companion object {
        private const val TAG = "BusTrack"
        private const val PREFS = "cotral_bus_update"
        /** Intestazioni ("Last-Modified|dimensione") già viste per il contenuto [KEY_MD5]. */
        private const val KEY_STAMPS = "published_stamps"
        private const val KEY_MD5 = "published_md5"
        /** GTFS dei bus Cotral (pagina Open Data di cotralspa.it): risponde solo in HTTP sulla porta 7777. */
        const val URL_GTFS = "http://travel.mob.cotralspa.it:7777/GTFS/GTFS_COTRAL.zip"
    }
}
