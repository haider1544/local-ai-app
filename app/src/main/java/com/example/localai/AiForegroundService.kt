package com.example.localai

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat

class AiForegroundService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val statusText = intent?.getStringExtra(EXTRA_STATUS) ?: "النموذج نشط في الخلفية"
        if (intent?.getBooleanExtra(EXTRA_WAKE, false) == true) acquireWakeLock() else releaseWakeLock()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "تشغيل الذكاء الاصطناعي في الخلفية", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Local AI")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
        startForeground(NOTIFICATION_ID, notif)
        return START_STICKY
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LocalAI::WakeLock").apply {
            setReferenceCounted(false)
            acquire(30 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    override fun onDestroy() { releaseWakeLock(); super.onDestroy() }

    companion object {
        private const val CHANNEL_ID = "local_ai_bg_channel"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_STOP = "com.example.localai.ACTION_STOP"
        private const val EXTRA_STATUS = "extra_status"
        private const val EXTRA_WAKE = "extra_wake"

        fun update(context: Context, statusText: String, keepAwake: Boolean) {
            val intent = Intent(context, AiForegroundService::class.java).apply {
                putExtra(EXTRA_STATUS, statusText)
                putExtra(EXTRA_WAKE, keepAwake)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                else context.startService(intent)
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, AiForegroundService::class.java).apply { action = ACTION_STOP }) }
        }
    }
}
