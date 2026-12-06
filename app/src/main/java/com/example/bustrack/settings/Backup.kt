package com.example.bustrack.settings

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/**
 * Copia delle impostazioni in un file JSON scelto dall'utente: preferiti, Casa e Lavoro, impostazioni,
 * promemoria per uscire, viaggi frequenti e ricerche recenti. Serve per cambiare telefono o reinstallare.
 * Non si copiano stati di lavoro (avvisi già visti, ultima posizione, calcoli dei promemoria…).
 */
object Backup {
    private const val FORMAT = "bustrack-backup"
    private const val VERSION = 1

    /** File di preferenze copiati e, per ognuno, le chiavi da escludere (prefissi). */
    private val FILES = mapOf(
        "settings" to emptyList(),
        "favorites" to emptyList(),
        // Solo l'elenco: "done_"/"plan_" sono lo stato delle sveglie di questo telefono.
        "departure_reminders" to listOf("done_", "plan_"),
        "nav_frequent" to emptyList(),
        "nav_recents" to emptyList(),
        "recent_searches" to emptyList(),
    )

    /** Quante voci ha il backup, per il messaggio finale. */
    data class Summary(val files: Int, val values: Int)

    fun export(context: Context, uri: Uri): Summary {
        val prefs = JSONObject()
        var values = 0
        for ((name, excluded) in FILES) {
            val entries = JSONObject()
            for ((key, value) in context.getSharedPreferences(name, Context.MODE_PRIVATE).all) {
                if (excluded.any { key.startsWith(it) } || value == null) continue
                entries.put(key, encode(value) ?: continue)
                values++
            }
            prefs.put(name, entries)
        }
        val root = JSONObject()
            .put("format", FORMAT).put("version", VERSION)
            .put("createdAt", System.currentTimeMillis())
            .put("prefs", prefs)
        context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(root.toString(2).toByteArray()) }
        return Summary(FILES.size, values)
    }

    /**
     * Sostituisce le impostazioni con quelle del file (solo i file presenti nel backup). Va riavviata
     * l'app: impostazioni e promemoria restano in memoria finché il processo è vivo.
     */
    fun import(context: Context, uri: Uri): Summary {
        val text = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
        val root = runCatching { JSONObject(text) }.getOrNull()
        require(root != null && root.optString("format") == FORMAT) { "Il file non è un backup di Bus Track." }
        require(root.optInt("version") <= VERSION) { "Backup di una versione più nuova dell'app: aggiorna Bus Track." }
        val prefs = root.getJSONObject("prefs")
        var files = 0
        var values = 0
        for (name in FILES.keys) {
            val entries = prefs.optJSONObject(name) ?: continue
            val sp = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            val e = sp.edit().clear()
            for (key in entries.keys()) {
                decode(e, key, entries.getJSONObject(key))
                values++
            }
            e.commit()
            files++
        }
        return Summary(files, values)
    }

    private fun encode(value: Any): JSONObject? = when (value) {
        is String -> JSONObject().put("t", "s").put("v", value)
        is Boolean -> JSONObject().put("t", "b").put("v", value)
        is Int -> JSONObject().put("t", "i").put("v", value)
        is Long -> JSONObject().put("t", "l").put("v", value)
        is Float -> JSONObject().put("t", "f").put("v", value.toDouble())
        is Set<*> -> JSONObject().put("t", "ss").put("v", JSONArray(value.map { it.toString() }))
        else -> null
    }

    private fun decode(e: android.content.SharedPreferences.Editor, key: String, o: JSONObject) {
        when (o.getString("t")) {
            "s" -> e.putString(key, o.getString("v"))
            "b" -> e.putBoolean(key, o.getBoolean("v"))
            "i" -> e.putInt(key, o.getInt("v"))
            "l" -> e.putLong(key, o.getLong("v"))
            "f" -> e.putFloat(key, o.getDouble("v").toFloat())
            "ss" -> {
                val arr = o.getJSONArray("v")
                e.putStringSet(key, (0 until arr.length()).map { arr.getString(it) }.toSet())
            }
        }
    }

    /** Riapre l'app da capo, così tutto viene riletto dalle impostazioni importate. */
    fun restart(context: Context) {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)!!
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(intent)
        Runtime.getRuntime().exit(0)
    }
}
