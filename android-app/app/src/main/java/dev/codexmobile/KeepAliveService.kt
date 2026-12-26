package dev.codexmobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager

/** Foreground service that keeps Android from killing the model, a request or a download. */
class KeepAliveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("work", "Local AI", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        startForeground(
            1, Notification.Builder(this, "work").setSmallIcon(R.drawable.ic_note)
                .setContentTitle("Codex Mobile").setContentText("May tumatakbong gawain ng AI")
                .setContentIntent(open).setOngoing(true).build()
        )
        // Checked only after startForeground(), which Android requires after every start.
        synchronized(reasons) {
            if (reasons.isEmpty()) stopSelf()
        }
        return START_NOT_STICKY
    }

    companion object {
        private val reasons = mutableMapOf<String, Int>()
        private var wakeLock: PowerManager.WakeLock? = null

        fun hold(reason: String) = synchronized(reasons) {
            reasons[reason] = (reasons[reason] ?: 0) + 1
            update()
        }

        fun release(reason: String) = synchronized(reasons) {
            val left = (reasons[reason] ?: 1) - 1
            if (left <= 0) reasons.remove(reason) else reasons[reason] = left
            update()
        }

        private fun update() {
            val context = App.app
            // The CPU must stay awake while answering or downloading, not while a model sits idle.
            val busy = reasons.keys.any { it != "engine" }
            if (busy && wakeLock == null) {
                wakeLock = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "codexmobile:work").apply { acquire(2 * 60 * 60 * 1000L) }
            } else if (!busy) {
                wakeLock?.let { if (it.isHeld) it.release() }
                wakeLock = null
            }
            try {
                context.startForegroundService(Intent(context, KeepAliveService::class.java))
            } catch (_: IllegalStateException) {
                // Started from the background on newer Android versions: carry on without it.
            }
        }
    }
}
