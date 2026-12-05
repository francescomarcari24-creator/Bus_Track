package com.example.bustrack.gtfs.update

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.example.bustrack.gtfs.GtfsStaticDb
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Aggiornamento automatico degli orari delle ferrovie Roma-Lido e Roma-Viterbo: Cotral pubblica il GTFS ferroviario
 * (~150 KB) con orari di poche settimane e lo rinnova spesso. Lo si scarica a ogni controllo (anche
 * su rete a consumo: è piccolo); se il contenuto (MD5) è diverso da quello in uso si costruisce il
 * database ([CotralDbBuilder]), lo si controlla e lo si installa ([GtfsStaticDb.installCotral]).
 */
class CotralUpdater(private val context: Context) {

    sealed interface Result {
        data object UpToDate : Result
        data class Updated(val feedEndDate: String) : Result
    }

    fun run(force: Boolean = false): Result {
        val dir = File(context.noBackupFilesDir, "cotral-update").apply { mkdirs() }
        val zip = File(dir, "GTFS_FERRO.zip")
        val built = File(dir, "cotral-new.db")
        try {
            download(URL_GTFS, zip)
            val md5 = MessageDigest.getInstance("MD5").digest(zip.readBytes()).joinToString("") { "%02x".format(it) }
            val current = GtfsStaticDb.currentCotralInfo(context)
            Log.i(TAG, "Ferrovie Cotral: pubblicato $md5, in uso ${current?.sourceId} (valido fino al ${current?.feedEndDate})")
            if (!force && current?.sourceId == md5) return Result.UpToDate
            CotralDbBuilder(zip, md5).build(built)
            val info = validate(built)
            GtfsStaticDb.installCotral(context, built)
            Log.i(TAG, "Orari delle ferrovie Cotral aggiornati: validi fino al ${info.feedEndDate}")
            return Result.Updated(info.feedEndDate)
        } finally {
            zip.delete()
            built.delete()
        }
    }

    private fun validate(file: File): GtfsStaticDb.Companion.DbInfo {
        val info = GtfsStaticDb.readInfo(file) ?: throw IOException("Database delle ferrovie Cotral illeggibile")
        check(info.schemaVersion == GtfsDbBuilder.SCHEMA_VERSION) { "Schema ${info.schemaVersion} inatteso" }
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            fun count(sql: String) = db.rawQuery(sql, null).use { it.moveToFirst(); it.getLong(0) }
            check(count("SELECT COUNT(*) FROM stops") >= 10) { "Troppe poche stazioni" }
            check(count("SELECT COUNT(*) FROM trips") > 100) { "Troppe poche corse" }
        }
        check(!GtfsUpdater.expired(info.feedEndDate)) { "L'orario pubblicato è già scaduto (${info.feedEndDate})" }
        return info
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
            if (!tmp.renameTo(out) && !(out.delete() && tmp.renameTo(out))) throw IOException("Impossibile salvare il GTFS di Cotral")
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val TAG = "BusTrack"
        /** GTFS ferroviario di Cotral (Roma-Lido e Roma-Viterbo): risponde solo in HTTP. */
        const val URL_GTFS = "http://travel.mob.cotralspa.it:7777/GTFS/GTFS_FERRO.zip"
    }
}
