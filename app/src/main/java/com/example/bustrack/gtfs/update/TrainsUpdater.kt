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

/**
 * Aggiornamento automatico degli orari dei treni FL: Trenitalia pubblica sul Punto di Accesso
 * Nazionale (NAP) il suo orario ufficiale in NeTEx, circa una volta al mese. Si legge la pagina del
 * dataset per sapere qual è il file validato più recente (il suo identificativo cambia a ogni
 * pubblicazione); se è diverso da quello in uso lo si scarica (~14 MB), si costruisce il database dei
 * treni ([TrainsDbBuilder]), lo si controlla e lo si installa ([GtfsStaticDb.installTrains]).
 */
class TrainsUpdater(private val context: Context) {

    sealed interface Result {
        data object UpToDate : Result
        data object WaitingForWifi : Result
        data class Updated(val feedEndDate: String) : Result
    }

    /** File NeTEx pubblicato: risorsa del NAP e identificativo del file validato. */
    data class Published(val assetId: String, val blobId: String)

    fun run(force: Boolean = false): Result {
        val published = parseDatasetPage(fetchText(DATASET_URL))
            ?: throw IOException("Pagina del NAP senza il file NeTEx di Trenitalia")
        val current = GtfsStaticDb.currentTrainsInfo(context)
        Log.i(TAG, "Treni: pubblicato ${published.blobId}, in uso ${current?.sourceId} (valido fino al ${current?.feedEndDate})")
        if (!force && current?.sourceId == published.blobId) return Result.UpToDate
        val wifiOnly = com.example.bustrack.settings.AppSettings.get(context).gtfsWifiOnly.value
        if (!force && wifiOnly && isMetered() && !GtfsUpdater.expiresSoon(current?.feedEndDate)) return Result.WaitingForWifi

        val dir = File(context.noBackupFilesDir, "trains-update").apply { mkdirs() }
        val gz = File(dir, "trenitalia-netex.xml.gz")
        val built = File(dir, "trains-new.db")
        try {
            download(downloadUrl(published.assetId), gz)
            TrainsDbBuilder(gz, published.blobId).apply { onProgress = { Log.i(TAG, "Treni: $it") } }.build(built)
            val info = validate(built)
            GtfsStaticDb.installTrains(context, built)
            Log.i(TAG, "Orari dei treni aggiornati: validi fino al ${info.feedEndDate}")
            return Result.Updated(info.feedEndDate)
        } finally {
            gz.delete()
            built.delete()
        }
    }

    private fun validate(file: File): GtfsStaticDb.Companion.DbInfo {
        val info = GtfsStaticDb.readInfo(file) ?: throw IOException("Database dei treni illeggibile")
        check(info.schemaVersion == GtfsDbBuilder.SCHEMA_VERSION) { "Schema ${info.schemaVersion} inatteso" }
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            fun count(sql: String) = db.rawQuery(sql, null).use { it.moveToFirst(); it.getLong(0) }
            check(count("SELECT COUNT(*) FROM stops") > 50) { "Troppe poche stazioni" }
            check(count("SELECT COUNT(*) FROM trips") > 500) { "Troppe poche corse" }
            // Tutte le 8 linee devono avere corse: altrimenti i capolinea del NeTEx sono cambiati.
            check(count("SELECT COUNT(DISTINCT route_id) FROM trips") == 8L) { "Mancano linee FL" }
        }
        check(!GtfsUpdater.expired(info.feedEndDate)) { "L'orario pubblicato è già scaduto (${info.feedEndDate})" }
        return info
    }

    private fun isMetered(): Boolean =
        context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: true

    private fun fetchText(url: String): String {
        val conn = connect(url)
        try {
            return conn.inputStream.bufferedReader().readText()
        } finally {
            conn.disconnect()
        }
    }

    private fun download(url: String, out: File) {
        val conn = connect(url)
        try {
            val tmp = File(out.path + ".part")
            conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
            val expected = conn.contentLengthLong
            if (expected > 0 && tmp.length() != expected) throw IOException("Download incompleto: ${tmp.length()} di $expected byte")
            if (!tmp.renameTo(out)) throw IOException("Impossibile salvare il file NeTEx")
        } finally {
            conn.disconnect()
        }
    }

    private fun connect(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 60_000
        conn.setRequestProperty("User-Agent", "BusTrack")
        val code = conn.responseCode
        if (code != HttpURLConnection.HTTP_OK) {
            conn.disconnect()
            throw IOException("HTTP $code da $url")
        }
        return conn
    }

    companion object {
        private const val TAG = "BusTrack"
        private const val DATASET_ID = "1077621"
        const val DATASET_URL = "https://www.cciss.it/nap/mmtis/public/en/catalog/Dataset/$DATASET_ID"

        /** File NeTEx "validato" della risorsa: copre anche i giorni subito prima della pubblicazione. */
        fun downloadUrl(assetId: String) =
            "https://www.cciss.it/nap/mmtis/public/api/v1/download/blob/Asset/$assetId/checkedResource"

        /**
         * Dalla pagina del dataset (Next.js, dati in JSON nella pagina): la risorsa figlia del dataset e
         * l'identificativo del suo file validato ("checkedResource").
         */
        fun parseDatasetPage(html: String): Published? {
            val asset = Regex(""""objectId":(\d+),"parentId":$DATASET_ID,"type":"Asset"""").find(html)
                ?: return null
            val rest = html.substring(asset.range.first)
            val blob = Regex(""""name":"checkedResource".{0,400}?"blobId":"([0-9a-fA-F-]+)"""").find(rest)
                ?: return null
            return Published(asset.groupValues[1], blob.groupValues[1])
        }
    }
}
