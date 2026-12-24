package lauz.dev.ui

import android.graphics.Color
import android.os.StatFs
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import lauz.dev.R
import lauz.dev.data.rootfs.*
import lauz.dev.data.toolchain.Toolchain
import lauz.dev.ui.agents.stopForDistroChange
import lauz.dev.ui.common.BottomSheet

// ---------- status ----------

/** Rootfs sedang dipasang/dihapus, termasuk dari activity sebelumnya. */
internal fun MainActivity.rootfsBusyUi(): Boolean =
    installing || deletingDistro || RootfsInstaller.isBusy()

/** Toolchain sedang dipasang/dihapus, termasuk dari activity sebelumnya. */
internal fun MainActivity.toolchainBusyUi(): Boolean =
    toolchainBusy || Toolchain.isBusy()

internal fun TextView.setTextIfChanged(value: String) {
    if (text.toString() != value) text = value
}

/**
 * Segarkan status Home/Distro/Toolchain.
 *
 * Bagian UI diterapkan sinkron dari cache (jumlah session, flag
 * busy), sedangkan baca disk-nya (penanda .installed/os-release,
 * StatFs, marker toolchain, parse JSON cache rilis GitHub, bahkan
 * pemulihan backup rootfs yang bisa menghapus folder besar) jalan
 * di background. Sebelumnya semua itu di main thread setiap
 * showScreen()/onResume(), jadi pindah tab dan resume ikut jank.
 *
 * Load di-coalesce (satu in-flight) dan di-throttle 1,5 detik;
 * [force] untuk setelah install/delete/check selesai.
 */
internal fun MainActivity.refreshStatus(force: Boolean = false) {
    applyStatusFromCache()
    scheduleStatusLoad(force)
    maybeScheduleSizeCalc()
}

internal fun MainActivity.scheduleStatusLoad(force: Boolean) {
    if (statusLoadInFlight) {
        if (force) statusLoadPendingForce = true
        return
    }
    val now = System.currentTimeMillis()
    if (!force && statusCacheLoaded && now - lastStatusLoadMs < 1500) return
    statusLoadInFlight = true
    val appContext = applicationContext
    try {
        statusExecutor.execute {
            var installed = false
            var version: RootfsInstaller.Version? = null
            var storageFree = -1L
            val tcInstalled = arrayOfNulls<String>(Toolchain.COMPONENTS.size)
            val tcLatest = arrayOfNulls<String>(Toolchain.COMPONENTS.size)
            var tcAnyInstalled = false
            val tcHasUpdate = BooleanArray(Toolchain.COMPONENTS.size)
            var tcAllLatest = false
            var tcAnyUpdate = false
            var tcUpdateLabel = ""
            try {
                installed = RootfsInstaller.isInstalled(appContext)
                if (installed) {
                    version = RootfsInstaller.installedVersion(appContext)
                }
                storageFree = try {
                    StatFs(appContext.filesDir.absolutePath).availableBytes
                } catch (ignored: Exception) {
                    -1L
                }
                var allLatest = installed
                val label = StringBuilder()
                for (i in Toolchain.COMPONENTS.indices) {
                    val component = Toolchain.COMPONENTS[i]
                    val inst = if (installed) {
                        Toolchain.installedVersion(appContext, component)
                    } else {
                        null
                    }
                    val latest = Toolchain.cachedLatest(appContext, component)
                    tcInstalled[i] = inst
                    tcLatest[i] = latest?.tag
                    if (inst != null) tcAnyInstalled = true
                    when {
                        !installed -> allLatest = false
                        inst == null -> allLatest = false
                        latest == null -> allLatest = false
                        Toolchain.compareVersions(
                            component, inst, latest.tag
                        ) < 0 -> {
                            allLatest = false
                            tcAnyUpdate = true
                            tcHasUpdate[i] = true
                            if (label.isNotEmpty()) label.append(" + ")
                            label.append(
                                if (component == Toolchain.NDK) {
                                    "NDK ${latest.tag}"
                                } else {
                                    "CMake ${latest.tag}"
                                }
                            )
                        }
                    }
                }
                tcAllLatest = allLatest
                tcUpdateLabel = label.toString()
            } catch (ignored: Exception) {
                // Cache lama tetap dipakai; load berikutnya mencoba lagi.
            }
            postUiAlive {
                statusLoadInFlight = false
                lastStatusLoadMs = System.currentTimeMillis()
                statusCacheLoaded = true
                toolchainCacheLoaded = true
                cachedInstalled = installed
                cachedInstalledVersion = version
                cachedStorageFree = storageFree
                for (i in tcInstalled.indices) {
                    if (i < cachedToolchainInstalled.size) {
                        cachedToolchainInstalled[i] = tcInstalled[i]
                        cachedToolchainLatest[i] = tcLatest[i]
                    }
                }
                for (i in tcHasUpdate.indices) {
                    if (i < cachedToolchainHasUpdate.size) {
                        cachedToolchainHasUpdate[i] = tcHasUpdate[i]
                    }
                }
                cachedToolchainAnyInstalled = tcAnyInstalled
                cachedToolchainAllLatest = tcAllLatest
                cachedToolchainAnyUpdate = tcAnyUpdate
                cachedToolchainUpdateLabel = tcUpdateLabel
                applyStatusFromCache()
                if (statusLoadPendingForce) {
                    statusLoadPendingForce = false
                    scheduleStatusLoad(true)
                } else {
                    maybeScheduleSizeCalc()
                }
            }
        }
    } catch (ignored: Exception) {
        // Executor sudah shutdown (activity destroy).
        statusLoadInFlight = false
    }
}

/**
 * Install/delete dari activity sebelumnya (recreate di tengah
 * operasi) tidak punya callback ke activity ini. Selama busy
 * global masih jalan tapi flag lokal tidak, cek ulang berkala
 * supaya UI tidak terkunci "Installing…" selamanya. Polling ini
 * hanya hidup selama operasi yatim itu berjalan.
 */
internal fun MainActivity.scheduleBusyRecheckIfNeeded() {
    val orphanBusy = (RootfsInstaller.isBusy() && !installing &&
        !deletingDistro) ||
        (Toolchain.isBusy() && !toolchainBusy)
    if (!orphanBusy || busyRecheckScheduled) return
    busyRecheckScheduled = true
    uiHandler.postDelayed({
        busyRecheckScheduled = false
        refreshStatus(force = true)
        agentsController?.onAgentListStateMaybeChanged()
    }, "busyRecheck", 2000)
}

internal fun MainActivity.applyStatusFromCache() {
    val installed = cachedInstalled
    val runningSessions = runningCount()
    val running = runningSessions > 0
    val busy = rootfsBusyUi()
    if (statusCacheLoaded || running || busy) {
        val statusText: String
        val dotRes: Int
        when {
            deletingDistro -> {
                statusText = "Deleting…"
                dotRes = R.drawable.dot_amber
            }
            busy -> {
                statusText = "Installing…"
                dotRes = R.drawable.dot_amber
            }
            running -> {
                statusText = "Running"
                dotRes = R.drawable.dot_green
            }
            installed == true -> {
                statusText = "Installed"
                dotRes = R.drawable.dot_green
            }
            else -> {
                statusText = "Not installed"
                dotRes = R.drawable.dot_gray
            }
        }
        homeStatusDot.setBackgroundResource(dotRes)
        homeStatusText.setTextIfChanged(statusText)
        distroStatusDot.setBackgroundResource(dotRes)
        distroStatusText.setTextIfChanged(statusText)
        homeSessionSub.setTextIfChanged(
            when {
                running ->
                    "$runningSessions active session(s) · root@ubuntu"
                installed == true -> "arm64 · ready on this device"
                else -> "Ubuntu is not installed yet"
            }
        )
    }
    homeSessionStatus.setTextIfChanged(runningSessions.toString())
    if (statusCacheLoaded && installed != null) {
        distroShaText.setTextIfChanged(
            if (installed) "SHA256 verified"
            else "SHA256 not verified yet"
        )
        val installedVersion = cachedInstalledVersion
        homeUbuntuTitle.setTextIfChanged(
            installedVersion?.label() ?: "Ubuntu"
        )
        if (!distroVersionReady()) {
            distroVersionText = findViewById(R.id.distroVersion)
        }
        distroVersionText.setTextIfChanged(
            if (installedVersion != null) {
                "${installedVersion.point} · " +
                    "${installedVersion.codename} · arm64"
            } else {
                "Not installed · arm64"
            }
        )
        distroChangeVersionButton.visibility =
            if (busy) View.GONE else View.VISIBLE
        distroChangeVersionButton.setTextIfChanged(
            if (installed) {
                "⇄  Switch Ubuntu version"
            } else {
                "⇄  Choose Ubuntu version"
            }
        )
        homeOpenButton.setTextIfChanged(
            if (installed) ">_  Open Terminal" else ">_  Install Ubuntu"
        )
        // Bukan cuma disabled: tombolnya hilang sama sekali kalau
        // distro belum terpasang / sedang dipasang/dihapus.
        val manageVisibility = if (installed && !busy) {
            View.VISIBLE
        } else {
            View.GONE
        }
        distroReinstallButton.visibility = manageVisibility
        distroDeleteButton.visibility = manageVisibility
        distroDangerZone.visibility = manageVisibility
        homeStorageFree.setTextIfChanged(
            if (cachedStorageFree >= 0) {
                formatBytes(cachedStorageFree)
            } else {
                "—"
            }
        )
        if (!installed) {
            homeRootfsSize.setTextIfChanged("—")
            distroDetailSize.setTextIfChanged("—")
            cachedRootfsSize = 0
        } else if (cachedRootfsSize >= 0) {
            val sizeText = formatBytes(cachedRootfsSize)
            homeRootfsSize.setTextIfChanged(sizeText)
            distroDetailSize.setTextIfChanged(sizeText)
        }
    }
    homeOpenButton.isEnabled = !busy
    applyToolchainFromCache()
    agentsController?.onAgentListStateMaybeChanged()
    scheduleBusyRecheckIfNeeded()
}

internal fun MainActivity.maybeScheduleSizeCalc() {
    if (cachedInstalled != true) return
    val now = System.currentTimeMillis()
    if (cachedRootfsSize >= 0 && now - lastSizeCalcMs <= 20_000) return
    lastSizeCalcMs = now
    val appContext = applicationContext
    try {
        statusExecutor.execute {
            val size = try {
                RootfsInstaller.rootfsSizeBytes(appContext)
            } catch (ignored: Exception) {
                -1L
            }
            if (size < 0) return@execute
            postUiAlive {
                if (cachedInstalled == true) {
                    cachedRootfsSize = size
                    val sizeText = formatBytes(size)
                    homeRootfsSize.setTextIfChanged(sizeText)
                    distroDetailSize.setTextIfChanged(sizeText)
                }
            }
        }
    } catch (ignored: Exception) {
    }
}

internal fun MainActivity.formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    var value = bytes.toDouble()
    val units = arrayOf("KB", "MB", "GB", "TB")
    var unit = -1
    while (value >= 1024 && unit < units.size - 1) {
        value /= 1024
        unit++
    }
    return String.format(
        Locale.US, if (value >= 100) "%.0f %s" else "%.1f %s",
        value, units[unit]
    )
}

/**
 * Cek terpasang yang murah untuk keputusan tap (Open Terminal):
 * dua stat saja, tanpa baca marker dan tanpa pemulihan backup.
 * Layout lama / cache belum siap jatuh ke cek penuh sekali.
 */
internal fun MainActivity.installedForUiDecision(): Boolean {
    val filesystem = File(
        File(File(filesDir, "rootfs"), "Ubuntu"), "filesystem"
    )
    if (File(filesystem, ".installed").isFile &&
        File(filesystem, "usr/bin/bash").exists()
    ) {
        return true
    }
    if (!statusCacheLoaded || cachedInstalled == true) {
        return RootfsInstaller.isInstalled(this)
    }
    return false
}

// ---------- install & session ----------

internal fun MainActivity.openTerminal() {
    closeDrawer()
    val active = activeSession()
    if (active != null) {
        showScreen(SCREEN_TERMINAL)
        terminalView.attachSession(active)
        terminalView.requestFocus()
        return
    }
    if (rootfsBusyUi()) {
        // Jangan start proot di atas rootfs yang sedang
        // dipasang/dihapus, dan jangan buka picker versi.
        showSnackbar("Please wait — Ubuntu is busy")
        return
    }
    showScreen(SCREEN_TERMINAL)
    if (installedForUiDecision()) {
        startSession()
    } else {
        showVersionPicker(false)
    }
}

/** Session baru dari Welcome, tombol +, atau drawer. */
internal fun MainActivity.addSession() {
    closeDrawer()
    if (rootfsBusyUi()) {
        showSnackbar("Please wait — Ubuntu is busy")
        return
    }
    showScreen(SCREEN_TERMINAL)
    if (!installedForUiDecision()) {
        showVersionPicker(false)
        return
    }
    startSession()
}

internal fun MainActivity.sheetText(
    text: String, size: Float, colorRes: Int, medium: Boolean
): TextView {
    val tv = TextView(this)
    tv.text = text
    tv.textSize = size
    tv.setTextColor(getColor(colorRes))
    tv.typeface = font(if (medium) "sansm" else "sans")
    return tv
}

internal fun MainActivity.dp(value: Float): Int =
    (value * resources.displayMetrics.density).roundToInt()

/** Dialog pilihan versi Ubuntu, untuk install baru / ganti versi. */
internal fun MainActivity.showVersionPicker(changing: Boolean) {
    if (rootfsBusyUi()) return
    val current = if (statusCacheLoaded) {
        cachedInstalledVersion
    } else if (RootfsInstaller.isInstalled(this)) {
        RootfsInstaller.installedVersion(this)
    } else {
        null
    }
    val sheet = BottomSheet(this, 0.85f)
    val box = LinearLayout(this)
    box.orientation = LinearLayout.VERTICAL
    box.setPadding(dp(16f), dp(4f), dp(16f), dp(18f))
    box.addView(
        sheetText(
            if (changing && current != null) {
                "Switch Ubuntu version"
            } else {
                "Choose Ubuntu version"
            },
            19f, R.color.text_primary, true
        )
    )
    val sub = sheetText(
        if (current != null) {
            "Currently installed: ${current.label()} (${current.codename}). " +
                "Switching deletes the old rootfs entirely."
        } else {
            "Official arm64 builds from cdimage.ubuntu.com; " +
                "SHA256 is verified before installing."
        },
        13f, R.color.text_muted, false
    )
    sub.setPadding(0, dp(6f), 0, dp(14f))
    box.addView(sub)
    val scroll = ScrollView(this)
    scroll.isVerticalScrollBarEnabled = false
    sheet.registerScrollable(scroll)
    val list = LinearLayout(this)
    list.orientation = LinearLayout.VERTICAL
    var firstVersion = true
    var rowIndex = 0
    for (version in RootfsInstaller.VERSIONS) {
        if (!firstVersion) list.addView(sheet.divider())
        firstVersion = false
        val isCurrent = current != null && current.id == version.id
        val row = LinearLayout(this)
        row.orientation = LinearLayout.VERTICAL
        row.setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        row.setBackgroundResource(
            if (isCurrent) {
                R.drawable.bg_choice_selected
            } else {
                R.drawable.bg_choice_ripple
            }
        )
        val rowParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        rowParams.bottomMargin = dp(4f)
        rowParams.topMargin = dp(4f)
        row.layoutParams = rowParams
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val title = sheetText(
            version.label(), 16.5f, R.color.text_primary, true
        )
        title.layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        )
        head.addView(title)
        val badge = when {
            isCurrent -> "Installed"
            version.recommended -> "Recommended"
            else -> version.kind
        }
        val badgeView = sheetText(
            badge, 11.5f,
            if (isCurrent || version.recommended) {
                R.color.accent
            } else {
                R.color.text_faint
            },
            true
        )
        head.addView(badgeView)
        row.addView(head)
        val detail = sheetText(
            "${version.codename} · ${version.kind} · ${version.support}\n" +
                "${version.desc} · download ${formatBytes(version.sizeBytes)}",
            12.5f, R.color.text_muted, false
        )
        detail.setPadding(0, dp(5f), 0, 0)
        detail.setLineSpacing(0f, 1.35f)
        row.addView(detail)
        if (!isCurrent) {
            row.setOnClickListener {
                sheet.dismiss()
                if (current != null) {
                    confirmChangeVersion(version, false)
                } else {
                    installRootfs(version)
                }
            }
        }
        // Masuk berurutan halus; duration scale sistem dihormati
        // ViewPropertyAnimator (0 = langsung tampil).
        val targetAlpha = if (isCurrent) 0.75f else 1f
        row.alpha = 0f
        row.translationY = dp(10f).toFloat()
        row.animate().alpha(targetAlpha).translationY(0f)
            .setDuration(200)
            .setStartDelay(minOf(rowIndex * 35L, 280L))
            .start()
        rowIndex++
        list.addView(row)
    }
    scroll.addView(list)
    box.addView(
        scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(380f)
        )
    )
    sheet.content().addView(box)
    sheet.show()
}

/** Konfirmasi keras sebelum rootfs lama dihapus total. */
internal fun MainActivity.confirmChangeVersion(
    version: RootfsInstaller.Version, reinstallSame: Boolean
) {
    val sheet = BottomSheet(this, 0.6f)
    val box = LinearLayout(this)
    box.orientation = LinearLayout.VERTICAL
    box.setPadding(dp(16f), dp(4f), dp(16f), dp(18f))
    box.addView(
        sheetText(
            if (reinstallSame) {
                "Reinstall ${version.label()}?"
            } else {
                "Switch to ${version.label()}?"
            },
            19f, R.color.text_primary, true
        )
    )
    val warn = sheetText(
        "WARNING: the old Ubuntu rootfs will be DELETED ENTIRELY. All " +
            "installed agents (OpenCode, Kiro, etc.), files in /root, " +
            "everything else in Ubuntu, and terminal sessions will be " +
            "lost and cannot be recovered.\n\n" +
            "${version.label()} (${version.codename}) will be downloaded " +
            "(${formatBytes(version.sizeBytes)}) and installed fresh. " +
            "The old rootfs is deleted only after the new version " +
            "installs successfully; if the download/install is " +
            "cancelled or fails, your current Ubuntu stays intact.",
        13.5f, R.color.text_muted, false
    )
    warn.setPadding(0, dp(10f), 0, dp(16f))
    warn.setLineSpacing(0f, 1.45f)
    box.addView(warn)
    val check = CheckBox(this)
    check.text = "I understand — delete the old rootfs entirely"
    check.setTextColor(getColor(R.color.text_primary))
    check.textSize = 14f
    check.typeface = font("sans")
    box.addView(check)
    val go = Button(this)
    go.text = if (reinstallSame) {
        "Delete & reinstall"
    } else {
        "Delete all & switch version"
    }
    go.isAllCaps = false
    go.typeface = font("sansm")
    go.setTextColor(Color.WHITE)
    go.setBackgroundResource(R.drawable.bg_button_primary)
    go.isEnabled = false
    go.alpha = 0.45f
    val goParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(48f)
    )
    goParams.topMargin = dp(18f)
    go.layoutParams = goParams
    check.setOnCheckedChangeListener { _, checked ->
        go.isEnabled = checked
        go.animate().alpha(if (checked) 1f else 0.45f)
            .setDuration(150).start()
    }
    go.setOnClickListener {
        // Cek busy SEBELUM session/agent dimatikan: install yang
        // pasti ditolak (toolchain/rootfs lain jalan) tidak boleh
        // ikut membunuh session yang sedang hidup.
        if (rootfsBusyUi() || toolchainBusyUi()) {
            showSnackbar(
                "Another install is running — wait for it to finish"
            )
            return@setOnClickListener
        }
        sheet.dismiss()
        stopSessionAndService()
        agentsController?.stopForDistroChange()
        showScreen(SCREEN_TERMINAL)
        installRootfs(version)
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
    sheet.content().addView(box)
    sheet.show()
}
