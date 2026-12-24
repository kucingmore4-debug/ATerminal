package lauz.dev.ui

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import lauz.dev.R

// ---------- Home ----------

internal fun MainActivity.setupHome() {
    findViewById<TextView>(R.id.homeDevice).text =
        Build.MANUFACTURER + " " + Build.MODEL
    val soc = if (Build.VERSION.SDK_INT >= 31 && Build.SOC_MODEL != null)
        Build.SOC_MODEL else Build.HARDWARE
    findViewById<TextView>(R.id.homeSoc).text =
        soc + " · " + (Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown")
    val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val mem = ActivityManager.MemoryInfo()
    am?.getMemoryInfo(mem)
    findViewById<TextView>(R.id.homeRam).text = formatBytes(mem.totalMem)
    findViewById<TextView>(R.id.homeAndroid).text =
        Build.VERSION.RELEASE + " · API " + Build.VERSION.SDK_INT
    homeOpenButton.setOnClickListener { openTerminal() }
}

/**
 * Ticker uptime hanya hidup selama activity resumed (start di
 * onResume, stop di onPause/onDestroy). Sebelumnya Runnable ini
 * repost dirinya selamanya: tetap ticking + format string tiap
 * detik saat app di background / layar lain, dan menahan activity
 * yang sudah mati lewat antrean handler.
 */
internal fun MainActivity.startUptimeTicker() {
    stopUptimeTicker()
    val runnable = object : Runnable {
        override fun run() {
            if (currentScreen == SCREEN_HOME &&
                screenHome.visibility == View.VISIBLE
            ) {
                val sec = SystemClock.elapsedRealtime() / 1000
                val text = buildString(8) {
                    appendPadded(sec / 3600)
                    append(':')
                    appendPadded((sec % 3600) / 60)
                    append(':')
                    appendPadded(sec % 60)
                }
                if (homeUptime.text.toString() != text) {
                    homeUptime.text = text
                }
            }
            // Bangun tepat setelah detik berganti, bukan drift
            // 1000ms dari tick sebelumnya.
            val delay = 1000 - (SystemClock.elapsedRealtime() % 1000)
            uiHandler.postDelayed(this, if (delay <= 0) 1000 else delay)
        }
    }
    uptimeRunnable = runnable
    uiHandler.post(runnable)
}

internal fun MainActivity.stopUptimeTicker() {
    uptimeRunnable?.let { uiHandler.removeCallbacks(it) }
    uptimeRunnable = null
}

private fun StringBuilder.appendPadded(value: Long) {
    if (value < 10) append('0')
    append(value)
}
