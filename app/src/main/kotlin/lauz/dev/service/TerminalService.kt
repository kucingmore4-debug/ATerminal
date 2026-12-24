package lauz.dev.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import lauz.dev.ui.MainActivity
import lauz.dev.R

/**
 * Foreground service supaya session proot tidak dibunuh Android saat
 * aplikasi di-background, plus wakelock selama session hidup.
 */
class TerminalService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int,
                                startId: Int): Int {
        if (intent != null && ACTION_STOP == intent.action) {
            MainActivity.finishSession(true)
            // Lepas wakelock + notifikasi sekarang, jangan menunggu
            // onDestroy yang bisa tertunda.
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        createChannel()
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            // FGS ditolak sistem (mis. start dari background di
            // Android 12+): session tetap jalan tanpa service,
            // jangan crash-kan prosesnya.
            Log.w("ATerminal", "startForeground failed", e)
            stopSelf()
            return START_NOT_STICKY
        }

        val pm = getSystemService(POWER_SERVICE) as? PowerManager
        if (pm != null && wakeLock == null) {
            val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                "ATerminal:session")
            wakeLock = lock
            lock.setReferenceCounted(false)
            lock.acquire()
        }
        // Session proot tidak bisa hidup lagi setelah proses mati,
        // jadi jangan restart sticky jadi notifikasi zombie.
        return START_NOT_STICKY
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(NotificationChannel(
                CHANNEL_ID, "Terminal session",
                NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        openIntent.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        val openPending = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val stopIntent = Intent(this, TerminalService::class.java)
        stopIntent.action = ACTION_STOP
        val stopPending = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("ATerminal")
            .setContentText("Ubuntu session (proot) is running")
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(openPending)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(
                null, "Stop", stopPending).build())
            .build()
    }

    companion object {
        @JvmField
        val ACTION_STOP: String = "com.stop.ubuntuterminal.STOP"

        private const val CHANNEL_ID = "terminal"
        private const val NOTIFICATION_ID = 1

        @JvmStatic
        fun start(context: Context) {
            val intent = Intent(context, TerminalService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                // Mis. install selesai saat app di background lalu
                // startSession memanggil ini: Android 12+ menolak
                // FGS dari background dengan exception. Session
                // tetap jalan, service menyusul saat app dibuka.
                Log.w("ATerminal", "TerminalService.start failed", e)
            }
        }

        @JvmStatic
        fun stop(context: Context) {
            try {
                context.stopService(
                    Intent(context, TerminalService::class.java)
                )
            } catch (ignored: Exception) {
            }
        }
    }
}
