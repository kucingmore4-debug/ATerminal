package lauz.dev.ui

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import lauz.dev.R
import lauz.dev.data.rootfs.*
import lauz.dev.data.toolchain.Toolchain
import lauz.dev.ui.common.BottomSheet

internal fun MainActivity.setupToolchain() {
    toolchainInstallButton.setOnClickListener { installToolchainLatest() }
    toolchainCheckButton.setOnClickListener { checkToolchainUpdates() }
    toolchainVersionsButton.setOnClickListener { showToolchainVersions() }
    toolchainDeleteButton.setOnClickListener { confirmDeleteToolchain() }
    refreshToolchain()
}

/**
 * Status toolchain diterapkan dari cache background load
 * (InstallFlow.scheduleStatusLoad). Sebelumnya refresh ini membaca
 * marker + parse JSON cache rilis di main thread setiap
 * showScreen()/onResume()/refreshStatus().
 */
internal fun MainActivity.refreshToolchain() {
    applyToolchainFromCache()
    scheduleStatusLoad(false)
}

internal fun MainActivity.applyToolchainFromCache() {
    if (!toolchainButtonReady()) return
    val busy = toolchainBusyUi()
    val checking = toolchainChecking
    if (!toolchainCacheLoaded) {
        // Belum ada data: kunci tombol sesuai busy/checking saja,
        // teks status menunggu load pertama selesai.
        toolchainInstallButton.isEnabled = !busy && !checking
        toolchainInstallButton.alpha =
            if (toolchainInstallButton.isEnabled) 1f else 0.55f
        if (busy) {
            toolchainInstallButton.setTextIfChanged(
                "Installing toolchain…"
            )
        }
        toolchainCheckButton.isEnabled = !busy && !checking
        toolchainCheckButton.setTextIfChanged(
            if (checking) "Checking…" else "Check for updates"
        )
        toolchainVersionsButton.isEnabled = !busy && !checking
        toolchainDeleteButton.visibility = View.GONE
        toolchainDeleteButton.isEnabled = false
        return
    }
    val ubuntu = cachedInstalled == true
    for (i in Toolchain.COMPONENTS.indices) {
        val component = Toolchain.COMPONENTS[i]
        val installed = cachedToolchainInstalled.getOrNull(i)
        val latest = cachedToolchainLatest.getOrNull(i)
        val status = if (component == Toolchain.NDK) {
            toolchainNdkStatus
        } else {
            toolchainCmakeStatus
        }
        val dot = if (component == Toolchain.NDK) {
            toolchainNdkDot
        } else {
            toolchainCmakeDot
        }
        val text: String
        val dotRes: Int
        if (!ubuntu) {
            text = "Install Ubuntu first"
            dotRes = R.drawable.dot_gray
        } else if (installed == null) {
            text = if (latest != null) {
                "Not installed · latest $latest"
            } else {
                "Not installed"
            }
            dotRes = R.drawable.dot_gray
        } else if (latest == null) {
            text = "Installed $installed · updates not checked"
            dotRes = R.drawable.dot_green
        } else if (cachedToolchainHasUpdate.getOrNull(i) == true) {
            text = "Installed $installed · $latest available"
            dotRes = R.drawable.dot_amber
        } else {
            text = "Installed $installed · up to date"
            dotRes = R.drawable.dot_green
        }
        status.setTextIfChanged(text)
        dot.setBackgroundResource(dotRes)
    }
    toolchainNote.setTextIfChanged(
        if (ubuntu) {
            "Source: HomuHomu833/android-ndk-custom + cmake-custom" +
                " (aarch64-linux-gnu), kept in /opt/toolchain"
        } else {
            "The toolchain is installed inside the Ubuntu rootfs" +
                " (/opt/toolchain), so install Ubuntu first."
        }
    )
    toolchainDeleteButton.visibility =
        if (ubuntu && cachedToolchainAnyInstalled) View.VISIBLE
        else View.GONE
    // Delete ikut terkunci selama install/check: sebelumnya tombol
    // ini tetap aktif di tengah install, dan completion delete yang
    // ditolak (busy global) ikut mengosongkan toolchainBusy padahal
    // install masih jalan.
    toolchainDeleteButton.isEnabled = !busy && !checking
    toolchainDeleteButton.alpha =
        if (toolchainDeleteButton.isEnabled) 1f else 0.55f
    val enabled = !busy && !checking && !cachedToolchainAllLatest
    toolchainInstallButton.isEnabled = enabled
    toolchainInstallButton.alpha = if (enabled) 1f else 0.55f
    toolchainInstallButton.setTextIfChanged(
        when {
            busy -> "Installing toolchain…"
            !ubuntu -> "Install Ubuntu first"
            cachedToolchainAllLatest -> "Already up to date"
            cachedToolchainAnyUpdate ->
                "Update to $cachedToolchainUpdateLabel"
            else -> "Install toolchain"
        }
    )
    toolchainCheckButton.isEnabled = !busy && !checking
    toolchainCheckButton.setTextIfChanged(
        if (checking) "Checking…" else "Check for updates"
    )
    toolchainVersionsButton.isEnabled = !busy && !checking
}

internal fun MainActivity.checkToolchainUpdates() {
    if (toolchainBusyUi() || toolchainChecking) return
    // Flag checking mengunci install/versions/delete selama fetch:
    // sebelumnya hanya tombol Check yang disabled, jadi install
    // bisa mulai di tengah check dan berebut cache rilis.
    toolchainChecking = true
    refreshToolchain()
    val appContext = applicationContext
    Thread({
        var error: String? = null
        for (component in Toolchain.COMPONENTS) {
            try {
                Toolchain.fetchReleases(appContext, component)
            } catch (e: Exception) {
                if (error == null) error = e.message
            }
        }
        // Parse cache rilis di background sekalian untuk snackbar.
        val ndkTag = try {
            Toolchain.cachedLatest(appContext, Toolchain.NDK)?.tag
        } catch (ignored: Exception) {
            null
        }
        val cmakeTag = try {
            Toolchain.cachedLatest(appContext, Toolchain.CMAKE)?.tag
        } catch (ignored: Exception) {
            null
        }
        val finalError = error
        postUiAlive {
            toolchainChecking = false
            refreshStatus(force = true)
            if (finalError != null) {
                showConfirmDialog(
                    R.drawable.ic_chip,
                    "Update check failed", finalError,
                    "Try again", false
                ) { checkToolchainUpdates() }
            } else {
                showSnackbar(
                    "Latest: NDK ${ndkTag ?: "?"} · CMake ${cmakeTag ?: "?"}"
                )
            }
        }
    }, "toolchain-check").start()
}

internal fun MainActivity.installToolchainLatest() {
    if (toolchainBusyUi() || toolchainChecking) return
    if (rootfsBusyUi()) {
        showSnackbar("Please wait — Ubuntu is busy")
        return
    }
    if (!installedForUiDecision()) {
        showSnackbar("Install Ubuntu first — the toolchain lives in its rootfs")
        showVersionPicker(false)
        return
    }
    toolchainBusy = true
    refreshToolchain()
    val appContext = applicationContext
    Thread({
        try {
            val needed = ArrayList<Toolchain.Release>()
            for (component in Toolchain.COMPONENTS) {
                val releases = Toolchain.fetchReleases(appContext, component)
                if (releases.isEmpty()) continue
                val latest = releases[0]
                val installed =
                    Toolchain.installedVersion(appContext, component)
                if (installed == null || Toolchain.compareVersions(
                        component, installed, latest.tag
                    ) < 0
                ) {
                    needed.add(latest)
                }
            }
            postUiAlive {
                toolchainBusy = false
                refreshToolchain()
                if (needed.isEmpty()) {
                    showSnackbar("Toolchain is already up to date")
                } else {
                    startToolchainInstall(needed)
                }
            }
        } catch (e: Exception) {
            postUiAlive {
                toolchainBusy = false
                refreshToolchain()
                showConfirmDialog(
                    R.drawable.ic_chip,
                    "Could not fetch toolchain releases",
                    e.message.toString(),
                    "Try again", false
                ) { installToolchainLatest() }
            }
        }
    }, "toolchain-fetch").start()
}

/** Versi toolchain terpasang dari cache bila siap, else baca marker. */
internal fun MainActivity.cachedToolchainInstalledVersion(
    component: Toolchain.Component
): String? {
    if (toolchainCacheLoaded) {
        val index = Toolchain.COMPONENTS.indexOf(component)
        if (index >= 0) return cachedToolchainInstalled.getOrNull(index)
    }
    return Toolchain.installedVersion(this, component)
}

/** Sheet pilih versi per komponen, radio ringkas + divider. */
internal fun MainActivity.showToolchainVersions() {
    if (toolchainBusyUi() || toolchainChecking ||
        toolchainVersionsLoading
    ) {
        return
    }
    if (rootfsBusyUi()) {
        showSnackbar("Please wait — Ubuntu is busy")
        return
    }
    if (!installedForUiDecision()) {
        showSnackbar("Install Ubuntu first — the toolchain lives in its rootfs")
        return
    }
    toolchainVersionsLoading = true
    val sheet = BottomSheet(this, 0.92f)
    val box = LinearLayout(this)
    box.orientation = LinearLayout.VERTICAL
    box.setPadding(dp(16f), dp(4f), dp(16f), dp(18f))
    box.addView(
        sheetText("Choose toolchain version", 19f, R.color.text_primary, true)
    )
    val sub = sheetText(
        "aarch64-linux-gnu builds only. The selected version replaces " +
            "the current one; the old one is removed only " +
            "once its replacement is ready.",
        13f, R.color.text_muted, false
    )
    sub.setPadding(0, dp(6f), 0, dp(10f))
    box.addView(sub)
    val loading = sheetText(
        "Fetching GitHub releases…", 13.5f, R.color.text_muted, false
    )
    box.addView(loading)
    sheet.content().addView(box)
    sheet.show()
    val appContext = applicationContext
    Thread({
        val all =
            LinkedHashMap<Toolchain.Component, MutableList<Toolchain.Release>>()
        var error: String? = null
        for (component in Toolchain.COMPONENTS) {
            try {
                all[component] =
                    Toolchain.fetchReleases(appContext, component)
            } catch (e: Exception) {
                if (error == null) error = e.message
                all[component] =
                    Toolchain.cachedReleases(appContext, component)
            }
        }
        val finalError = error
        postUiAlive {
            toolchainVersionsLoading = false
            if (!sheet.isShowing()) return@postUiAlive
            box.removeView(loading)
            if (finalError != null) {
                val err = sheetText(finalError, 13f, R.color.status_red, false)
                err.setPadding(0, 0, 0, dp(10f))
                box.addView(err)
            }
            val selected =
                LinkedHashMap<Toolchain.Component, Toolchain.Release>()
            val scroll = ScrollView(this)
            scroll.isVerticalScrollBarEnabled = false
            sheet.registerScrollable(scroll)
            val list = LinearLayout(this)
            list.orientation = LinearLayout.VERTICAL
            scroll.addView(list)
            box.addView(
                scroll, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(380f)
                )
            )
            val go = Button(this)
            go.isAllCaps = false
            go.typeface = font("sansm")
            go.setTextColor(Color.WHITE)
            go.setBackgroundResource(R.drawable.bg_button_primary)
            val goParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48f)
            )
            goParams.topMargin = dp(16f)
            go.layoutParams = goParams
            val refreshGo = {
                var differs = false
                for (release in selected.values) {
                    val installed = cachedToolchainInstalledVersion(
                        release.component
                    )
                    if (installed == null || installed != release.tag) {
                        differs = true
                    }
                }
                go.text = if (differs) "Install selected"
                else "Reinstall selected"
            }
            for (component in Toolchain.COMPONENTS) {
                val releases = all[component]
                val head = sheetText(
                    component.label, 15f, R.color.text_primary, true
                )
                head.setPadding(dp(4f), dp(14f), 0, dp(6f))
                list.addView(head)
                if (releases.isNullOrEmpty()) {
                    list.addView(
                        sheetText(
                            "Release list unavailable.",
                            13f, R.color.text_muted, false
                        )
                    )
                    continue
                }
                selected[component] = releases[0]
                val installed = cachedToolchainInstalledVersion(component)
                val rows = ArrayList<View>()
                for (i in releases.indices) {
                    val release = releases[i]
                    if (i > 0) list.addView(sheet.divider())
                    val row = LinearLayout(this)
                    row.orientation = LinearLayout.HORIZONTAL
                    row.gravity = Gravity.CENTER_VERTICAL
                    row.setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
                    row.minimumHeight = dp(44f)
                    row.setBackgroundResource(
                        if (i == 0) R.drawable.bg_choice_selected
                        else R.drawable.bg_choice_ripple
                    )
                    val title = sheetText(
                        release.tag, 15f, R.color.text_primary, true
                    )
                    title.layoutParams = LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                    )
                    row.addView(title)
                    var badge = when {
                        release.tag == installed -> "Installed"
                        i == 0 -> "Latest"
                        else -> ""
                    }
                    if (release.sizeBytes > 0) {
                        badge = (if (badge.isEmpty()) "" else "$badge · ") +
                            formatBytes(release.sizeBytes)
                    }
                    row.addView(
                        sheetText(badge, 12f, R.color.text_faint, false)
                    )
                    row.setOnClickListener {
                        selected[component] = release
                        for (other in rows) {
                            other.setBackgroundResource(
                                R.drawable.bg_choice_ripple
                            )
                        }
                        row.setBackgroundResource(
                            R.drawable.bg_choice_selected
                        )
                        refreshGo()
                    }
                    // Masuk berurutan halus, duration scale sistem
                    // dihormati ViewPropertyAnimator.
                    row.alpha = 0f
                    row.translationY = dp(8f).toFloat()
                    row.animate().alpha(1f).translationY(0f)
                        .setDuration(180)
                        .setStartDelay(minOf(i * 25L, 250L))
                        .start()
                    rows.add(row)
                    list.addView(row)
                }
            }
            refreshGo()
            go.setOnClickListener {
                sheet.dismiss()
                val toInstall = ArrayList<Toolchain.Release>()
                for (release in selected.values) {
                    val installed = cachedToolchainInstalledVersion(
                        release.component
                    )
                    if (installed == null || installed != release.tag) {
                        toInstall.add(release)
                    }
                }
                if (toInstall.isEmpty()) {
                    toInstall.addAll(selected.values)
                }
                if (toInstall.isNotEmpty()) startToolchainInstall(toInstall)
            }
            box.addView(go)
            val cancel = Button(this)
            cancel.text = "Cancel"
            cancel.isAllCaps = false
            cancel.typeface = font("sansm")
            cancel.setTextColor(getColor(R.color.text_primary))
            cancel.setBackgroundResource(R.drawable.bg_button_secondary)
            val cancelParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46f)
            )
            cancelParams.topMargin = dp(10f)
            cancel.layoutParams = cancelParams
            cancel.setOnClickListener { sheet.dismiss() }
            box.addView(cancel)
        }
    }, "toolchain-versions").start()
}

internal fun MainActivity.confirmDeleteToolchain() {
    if (toolchainBusyUi() || toolchainChecking || rootfsBusyUi()) {
        showSnackbar("Another install is running — wait for it to finish")
        return
    }
    showConfirmDialog(
        R.drawable.ic_trash, "Delete toolchain?",
        "/opt/toolchain (NDK + CMake/Ninja) will be deleted from the " +
            "rootfs. Running terminal/agent sessions stay " +
            "alive, but new sessions will no longer have " +
            "ndk-build/cmake until it is installed again.",
        "Delete", true
    ) {
        if (toolchainBusy || toolchainChecking || rootfsBusyUi()) {
            return@showConfirmDialog
        }
        toolchainBusy = true
        refreshToolchain()
        val appContext = applicationContext
        Thread({
            val deleted = Toolchain.deleteAll(appContext)
            if (deleted) {
                RootfsDocumentsProvider.notifyDistroChanged(appContext)
            }
            postUiAlive {
                toolchainBusy = false
                refreshStatus(force = true)
                showSnackbar(
                    if (deleted) "Toolchain deleted"
                    else "Toolchain install is running — " +
                        "wait for it to finish"
                )
            }
        }, "toolchain-delete").start()
    }
}
