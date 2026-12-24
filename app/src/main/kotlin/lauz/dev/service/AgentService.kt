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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import lauz.dev.R
import lauz.dev.ui.MainActivity
import lauz.dev.ui.agents.stopAgentProcessFromService

/**
 * Foreground service yang menjaga proses ACP agent tetap hidup
 * saat app di-minimize / di-swipe dari recents. Tanpa ini Android
 * bebas membunuh proses app (dan anak proot-nya) di background,
 * jadi jawaban agent yang lagi streaming terputus.
 *
 * Hidup selama agent bekerja; setelah idle lama service berhenti
 * sendiri supaya tidak boros baterai (proses agent tetap ada,
 * hanya tidak lagi dilindungi). Stop dari notifikasi mematikan
 * proses agent sekaligus.
 */
class AgentService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private var agentName = "Agent"
    private var working = false

    private val idleStop = Runnable {
        Log.i("ATerminal", "AgentService idle timeout, stopping")
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int,
                                startId: Int): Int {
        if (intent != null && ACTION_STOP == intent.action) {
            handler.removeCallbacks(idleStop)
            stopAgentProcessFromService()
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        agentName = intent?.getStringExtra(EXTRA_NAME) ?: agentName
        working = intent?.getBooleanExtra(EXTRA_WORKING, working) ?: working

        createChannel()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, buildNotification())
            }
        } catch (e: Exception) {
            // FGS ditolak sistem (start dari background Android 12+,
            // batas FGS Android 14): agent tetap jalan tanpa
            // perlindungan, jangan crash-kan prosesnya.
            Log.w("ATerminal", "AgentService startForeground failed", e)
            stopSelf()
            return START_NOT_STICKY
        }

        handler.removeCallbacks(idleStop)
        if (working) {
            acquireWakeLock()
        } else {
            // Idle: lepas wakelock dan beri tenggat sebelum
            // service berhenti sendiri. Prompt baru menghidupkan
            // lagi lewat update().
            releaseWakeLock()
            handler.postDelayed(idleStop, IDLE_TIMEOUT_MS)
        }
        // Proses ACP tidak bisa hidup lagi setelah proses app mati,
        // jadi jangan restart sticky jadi notifikasi zombie.
        return START_NOT_STICKY
    }

    /** Swipe dari recents: tugasnya hilang, tapi agent harus tetap
     *  jalan. Default Android membiarkan FGS hidup; tegaskan di
     *  sini supaya tidak ada yang "membersihkan" service. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.i("ATerminal", "Task removed, agent service keeps running")
        super.onTaskRemoved(rootIntent)
    }

    private fun acquireWakeLock() {
        if (wakeLock != null) return
        val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return
        val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
            "ATerminal:agent")
        lock.setReferenceCounted(false)
        // Batas atas supaya wakelock tidak pernah bocor selamanya
        // bila update idle tidak pernah datang.
        lock.acquire(WAKELOCK_TIMEOUT_MS)
        wakeLock = lock
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        handler.removeCallbacks(idleStop)
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(NotificationChannel(
                CHANNEL_ID, "Agent session",
                NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        openIntent.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        openIntent.putExtra(MainActivity.EXTRA_OPEN_AGENT_CHAT, true)
        val openPending = PendingIntent.getActivity(
            this, 2, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val stopIntent = Intent(this, AgentService::class.java)
        stopIntent.action = ACTION_STOP
        val stopPending = PendingIntent.getService(
            this, 3, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle(agentName)
            .setContentText(if (working)
                    "$agentName is working in your Ubuntu"
                    else "$agentName session is running")
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(
                null, "Stop", stopPending).build())
            .build()
    }

    companion object {
        const val ACTION_STOP = "lauz.dev.AGENT_STOP"
        private const val EXTRA_NAME = "agentName"
        private const val EXTRA_WORKING = "working"
        private const val CHANNEL_ID = "agent"
        private const val NOTIFICATION_ID = 2
        private const val IDLE_TIMEOUT_MS = 10 * 60 * 1000L
        private const val WAKELOCK_TIMEOUT_MS = 60 * 60 * 1000L

        /** Hidupkan/perbarui service. Dipanggil dari foreground
         *  (kirim prompt / agent mulai) supaya start FGS sah di
         *  Android 12+; kegagalan ditelan, agent tetap jalan. */
        @JvmStatic
        fun update(context: Context, agentName: String, working: Boolean) {
            val intent = Intent(context, AgentService::class.java)
            intent.putExtra(EXTRA_NAME, agentName)
            intent.putExtra(EXTRA_WORKING, working)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.w("ATerminal", "AgentService.update failed", e)
            }
        }

        @JvmStatic
        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, AgentService::class.java))
            } catch (ignored: Exception) {
            }
        }
    }
}
