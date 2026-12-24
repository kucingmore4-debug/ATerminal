package lauz.dev.ui

import android.widget.TextView
import java.io.File
import lauz.dev.R
import lauz.dev.data.rootfs.RootfsDocumentsProvider
import lauz.dev.data.rootfs.RootfsInstaller

// ---------- Distro ----------

internal fun MainActivity.setupDistro() {
    distroChangeVersionButton.setOnClickListener { showVersionPicker(true) }
    // Path tampilan saja: susun langsung tanpa rootfsDir(), yang
    // memicu migrasi layout lama (stat + rename) di main thread
    // saat onCreate. Migrasi tetap jalan di background status load.
    findViewById<TextView>(R.id.distroDetailPath).text =
        File(
            File(File(filesDir, "rootfs"), "Ubuntu"), "filesystem"
        ).absolutePath

    distroReinstallButton.setOnClickListener {
        val current = if (statusCacheLoaded) {
            cachedInstalledVersion
        } else {
            RootfsInstaller.installedVersion(this)
        }
        if (current != null) confirmChangeVersion(current, true)
        else showVersionPicker(false)
    }
    distroDeleteButton.setOnClickListener { confirmDelete() }
}

internal fun MainActivity.confirmDelete() {
    if (rootfsBusyUi() || toolchainBusyUi()) {
        showSnackbar("Another install is running — wait for it to finish")
        return
    }
    showConfirmDialog(
        R.drawable.ic_trash, "Delete distro?",
        "The Ubuntu rootfs will be deleted from this device. " +
            "You can install it again anytime.",
        "Delete", true
    ) {
        // Guard ulang di aksi: dialog bisa terbuka saat operasi
        // lain mulai, dan double-tap tidak boleh antre dua delete.
        if (deletingDistro || installing || toolchainBusyUi()) {
            return@showConfirmDialog
        }
        deletingDistro = true
        stopSessionAndService()
        showOverlay(
            "Deleting distro", "Deleting Ubuntu rootfs…",
            -1, null, null
        )
        // Tombol Open/install/manage langsung terkunci selama
        // delete; sebelumnya user bisa Back -> Open Terminal dan
        // start proot di atas rootfs yang sedang dihapus.
        refreshStatus()
        val appContext = applicationContext
        executor.execute {
            val deleted = RootfsInstaller.reset(appContext)
            if (deleted) {
                cachedRootfsSize = 0
                RootfsDocumentsProvider.notifyDistroChanged(appContext)
            }
            postUiAlive {
                deletingDistro = false
                hideOverlay()
                refreshStatus(force = true)
                showSnackbar(
                    if (deleted) "Distro deleted"
                    else "An install is running — " +
                        "wait for it to finish"
                )
            }
        }
    }
}
