package com.example.bustrack.update

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.bustrack.MainActivity
import com.example.bustrack.R
import java.util.concurrent.TimeUnit

/**
 * Controllo giornaliero delle nuove versioni dell'app su GitHub ([UpdateChecker]), anche se l'app non
 * viene aperta: se ne è uscita una, notifica una volta sola per quella versione (toccandola si apre
 * l'app, che la propone nella Home). Senza il permesso per le notifiche resta la proposta nella Home.
 */
class AppUpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val latest = UpdateChecker.check(applicationContext, force = true) ?: return Result.retry()
        val installed = UpdateChecker.installedVersion(applicationContext)
        Log.i(TAG, "Controllo versione: pubblicata ${latest.version}, installata $installed")
        if (!UpdateChecker.isNewer(latest.version, installed)) return Result.success()
        val prefs = applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_NOTIFIED, null) == latest.version) return Result.success()
        if (notify(latest)) prefs.edit().putString(KEY_NOTIFIED, latest.version).apply()
        return Result.success()
    }

    private fun notify(update: AvailableUpdate): Boolean {
        if (applicationContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Nuove versioni dell'app", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Avviso quando su GitHub esce una nuova versione di Bus Track"
            }
        )
        val open = PendingIntent.getActivity(
            applicationContext,
            0,
            Intent(applicationContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_bus_notification)
            .setContentTitle("Bus Track ${update.version} disponibile")
            .setContentText("Tocca per aggiornare l'app")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFICATION_ID, n)
        return true
    }

    companion object {
        private const val TAG = "BusTrack"
        private const val CHANNEL = "app_update"
        private const val NOTIFICATION_ID = 1201
        private const val PERIODIC = "app-update-daily"
        private const val PREFS = "updates"
        private const val KEY_NOTIFIED = "notified_version"

        /** Da chiamare all'avvio dell'app (se già pianificato non cambia nulla). */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<AppUpdateWorker>(1, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
