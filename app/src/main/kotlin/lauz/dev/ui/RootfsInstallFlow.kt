package lauz.dev.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.view.View
import lauz.dev.R
import lauz.dev.data.rootfs.*
import lauz.dev.service.TerminalService

internal fun MainActivity.installRootfs(version: RootfsInstaller.Version) {
    // Guard re-entry: double-tap Try again / tombol konfirmasi
    // tidak boleh mengantre install kedua di executor.
    if (rootfsBusyUi() || toolchainBusyUi()) {
        showSnackbar("Another install is running — wait for it to finish")
        return
    }
    installing = true
    refreshStatus()
    showInstallOverlay(version, null)
    val appContext = applicationContext
    executor.execute {
        try {
            // Rootfs lama TIDAK dihapus di sini. install() menyiapkan
            // versi baru di staging dan baru menukar (lalu menghapus
            // yang lama) setelah download, verifikasi SHA256, ekstrak,
            // dan konfigurasi semuanya berhasil. Batal/gagal di tengah
            // = Ubuntu lama tetap utuh.
            RootfsInstaller.install(appContext, version) { event ->
                postUiAlive { showInstallOverlay(version, event) }
            }
            cachedRootfsSize = -1
            RootfsDocumentsProvider.notifyDistroChanged(appContext)
            postUiAlive {
                installing = false
                hideOverlay()
                refreshStatus(force = true)
                showScreen(SCREEN_TERMINAL)
                startSession()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Rootfs install failed", e)
            val cancelled = RootfsInstaller.cancelRequested
                || e.message == "Cancelled"
            // Cek rootfs lama di background, bukan main thread.
            val oldIntact = try {
                RootfsInstaller.isInstalled(appContext)
            } catch (ignored: Exception) {
                false
            }
            postUiAlive {
                installing = false
                // refreshStatus membaca penanda rootfs yang sekarang:
                // kalau install gagal/batal sebelum swap, yang tampil
                // tetap versi lama beserta ukurannya.
                refreshStatus(force = true)
                if (cancelled) {
                    hideOverlay()
                    showSnackbar(
                        if (oldIntact) {
                            "Install cancelled — existing Ubuntu kept"
                        } else {
                            "Install cancelled"
                        }
                    )
                    showScreen(SCREEN_HOME)
                } else {
                    showOverlay(
                        "Failed to install ${version.label()}",
                        e.message.toString() + if (oldIntact) {
                            "\n\nYour existing Ubuntu was kept."
                        } else {
                            ""
                        },
                        -1, "Try again",
                        View.OnClickListener { installRootfs(version) }
                    )
                    overlayButton2.text = "Choose another version"
                    overlayButton2.visibility = View.VISIBLE
                    overlayButton2.setOnClickListener {
                        hideOverlay()
                        showVersionPicker(false)
                    }
                }
            }
        }
    }
}

internal fun MainActivity.formatSpeed(bytesPerSec: Double): String {
    if (bytesPerSec <= 0) return ""
    return formatBytes(bytesPerSec.toLong()) + "/s"
}

internal fun MainActivity.formatEta(sec: Long): String {
    if (sec < 0) return ""
    if (sec < 60) return "${sec}s left"
    return "${sec / 60}m ${sec % 60}s left"
}

internal fun MainActivity.showInstallOverlay(
    version: RootfsInstaller.Version, event: RootfsInstaller.Event?
) {
    // Event progress datang ~7x/detik (sudah di-throttle sumbernya);
    // di sini jangan tulis ulang listener/teks/steps yang tidak
    // berubah, cukup angka yang memang bergerak.
    showOverlayAnimated()
    overlayTitle.setTextIfChanged("Preparing ${version.label()}")
    if (overlaySteps.visibility != View.VISIBLE) {
        overlaySteps.visibility = View.VISIBLE
    }
    if (overlayButton.visibility != View.VISIBLE) {
        overlayButton.visibility = View.VISIBLE
    }
    if (overlayButton2.visibility != View.GONE) {
        overlayButton2.visibility = View.GONE
    }
    if (event == null) {
        // Tombol Cancel hanya disiapkan sekali di awal. Sebelumnya
        // tiap event progress meng-enable lagi tombol dan mengembalikan
        // teksnya, jadi status "Cancelling…" langsung hilang.
        overlayButton.text = "Cancel install"
        overlayButton.isEnabled = true
        overlayButton.setOnClickListener {
            RootfsInstaller.cancelRequested = true
            TarExtractor.cancelRequested = true
            overlayButton.isEnabled = false
            overlayButton.text = "Cancelling…"
        }
        overlayText.text = "${version.codename} · arm64 · download " +
            formatBytes(version.sizeBytes)
        overlayPercent.visibility = View.VISIBLE
        overlayPercent.text = "0%"
        overlayProgress.visibility = View.VISIBLE
        overlayProgress.isIndeterminate = false
        overlayProgress.max = 1000
        overlayProgress.progress = 0
        overlaySize.text = ""
        overlaySpeed.text = ""
        overlayCurrent.visibility = View.GONE
        lastInstallStageIndex = -1
        updateInstallSteps(0)
        lastInstallStageIndex = 0
        return
    }
    overlayText.setTextIfChanged(event.detail)
    val stageIndex = when (event.stage) {
        "download" -> 0
        "verify" -> 1
        "extract" -> 2
        else -> 3
    }
    if (stageIndex != lastInstallStageIndex) {
        lastInstallStageIndex = stageIndex
        updateInstallSteps(stageIndex)
    }
    if (overlayPercent.visibility != View.VISIBLE) {
        overlayPercent.visibility = View.VISIBLE
    }
    if (overlayProgress.visibility != View.VISIBLE) {
        overlayProgress.visibility = View.VISIBLE
    }
    if (event.percent >= 0) {
        overlayPercent.setTextIfChanged("${event.percent}%")
        if (overlayProgress.isIndeterminate) {
            overlayProgress.isIndeterminate = false
        }
        if (overlayProgress.max != 1000) overlayProgress.max = 1000
        // Animasi bawaan ProgressBar menghaluskan lompatan antar
        // event tanpa animator manual.
        overlayProgress.setProgress(event.percent * 10, true)
    } else {
        overlayPercent.setTextIfChanged("…")
        if (!overlayProgress.isIndeterminate) {
            overlayProgress.isIndeterminate = true
        }
    }
    when (event.stage) {
        "download" -> {
            overlaySize.setTextIfChanged(
                "${formatBytes(event.done)} / ${formatBytes(event.total)}"
            )
            val speed = formatSpeed(event.speedPerSec)
            val eta = formatEta(event.etaSec)
            overlaySpeed.setTextIfChanged(
                speed + if (eta.isEmpty()) "" else " · $eta"
            )
            if (overlayCurrent.visibility != View.GONE) {
                overlayCurrent.visibility = View.GONE
            }
        }
        "extract" -> {
            overlaySize.setTextIfChanged(
                "${event.done} / ${event.total} file"
            )
            val speed = if (event.speedPerSec > 0) {
                "${Math.round(event.speedPerSec)} file/s"
            } else {
                ""
            }
            val eta = formatEta(event.etaSec)
            overlaySpeed.setTextIfChanged(
                speed + if (eta.isEmpty()) "" else " · $eta"
            )
            if (event.currentName.isNotEmpty()) {
                if (overlayCurrent.visibility != View.VISIBLE) {
                    overlayCurrent.visibility = View.VISIBLE
                }
                overlayCurrent.setTextIfChanged("/${event.currentName}")
            }
        }
        else -> {
            overlaySize.setTextIfChanged("")
            overlaySpeed.setTextIfChanged("")
            if (overlayCurrent.visibility != View.GONE) {
                overlayCurrent.visibility = View.GONE
            }
        }
    }
}

internal fun MainActivity.updateInstallSteps(active: Int) {
    val labels = arrayOf(
        "Download", "Verify SHA256", "Extract rootfs", "Done"
    )
    for (i in overlayStepViews.indices) {
        val mark = when {
            i < active -> "✓"
            i == active -> "◐"
            else -> "○"
        }
        overlayStepViews[i].setTextIfChanged(
            "$mark  ${labels[i]}" + when {
                i < active -> " · done"
                i == active -> " · in progress"
                else -> ""
            }
        )
        overlayStepViews[i].setTextColor(
            getColor(
                when {
                    i < active -> R.color.status_green
                    i == active -> R.color.text_primary
                    else -> R.color.text_faint
                }
            )
        )
    }
}

/**
 * Nomor session terkecil yang belum dipakai. Semua session
 * ditutup -> mulai lagi dari Session 1, bukan lanjut Session 3.
 * Ada Session 1 dan 3 -> session baru jadi Session 2.
 */
internal fun MainActivity.nextFreeSessionNumber(): Int {
    var number = 1
    while (true) {
        val name = "Session $number"
        if (sessions.none { it.name == name }) return number
        number++
    }
}

internal fun MainActivity.startSession(): Boolean {
    if (rootfsBusyUi()) {
        showSnackbar("Please wait — Ubuntu is busy")
        return false
    }
    val created = try {
        ProotLauncher.createSession(this, this)
    } catch (e: Exception) {
        showOverlay(
            "Could not start proot", e.message.toString(), -1,
            "Try again", View.OnClickListener { startSession() }
        )
        return false
    }
    val entry = Entry(created, "Session ${nextFreeSessionNumber()}")
    sessions.add(entry)
    activeIndex = sessions.size - 1
    hideOverlay()
    showScreen(SCREEN_TERMINAL)
    terminalView.attachSession(created)
    terminalView.requestFocus()
    if (prefs.getBoolean("foregroundService", true)) {
        requestNotificationPermission()
        TerminalService.start(this)
    }
    rebuildSessionList()
    return true
}

internal fun MainActivity.stopSessionAndService() {
    MainActivity.finishSession()
    TerminalService.stop(this)
    rebuildSessionList()
}

internal fun MainActivity.requestNotificationPermission() {
    if (Build.VERSION.SDK_INT >= 33
        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
        != PackageManager.PERMISSION_GRANTED
    ) {
        requestPermissions(
            arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1
        )
    }
}
