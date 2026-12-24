package lauz.dev.ui

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import lauz.dev.R
import lauz.dev.data.rootfs.*
import lauz.dev.data.toolchain.Toolchain
import lauz.dev.ui.agents.AgentsController
import lauz.dev.ui.common.BottomSheet
import kotlin.math.roundToInt

internal fun MainActivity.startToolchainInstall(
    releases: List<Toolchain.Release>
) {
    if (toolchainBusyUi() || toolchainChecking) return
    if (rootfsBusyUi()) {
        showSnackbar("Please wait — Ubuntu is busy")
        return
    }
    toolchainBusy = true
    refreshToolchain()
    val sheet = BottomSheet(this, 0.92f)
    sheet.setCancelable(false)
    // Dilacak supaya onDestroy bisa menutup sheet ini; install-nya
    // tetap jalan dan activity baru membaca busy global.
    activeToolchainSheet = sheet
    sheet.setOnDismiss {
        if (activeToolchainSheet === sheet) activeToolchainSheet = null
    }
    val box = LinearLayout(this)
    box.orientation = LinearLayout.VERTICAL
    box.setPadding(dp(16f), dp(4f), dp(16f), dp(18f))
    val title = sheetText(
        "Installing toolchain", 19f, R.color.text_primary, true
    )
    box.addView(title)
    val detail = sheetText("Preparing…", 13f, R.color.text_muted, false)
    detail.setPadding(0, dp(6f), 0, 0)
    box.addView(detail)
    val percentRow = LinearLayout(this)
    percentRow.orientation = LinearLayout.HORIZONTAL
    percentRow.gravity = Gravity.CENTER_VERTICAL
    val percentParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )
    percentParams.topMargin = dp(14f)
    percentRow.layoutParams = percentParams
    val percent = sheetText("0%", 26f, R.color.text_primary, true)
    percent.layoutParams = LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
    )
    percentRow.addView(percent)
    val speed = sheetText("", 12.5f, R.color.text_faint, false)
    percentRow.addView(speed)
    box.addView(percentRow)
    val progress = ProgressBar(
        this, null, android.R.attr.progressBarStyleHorizontal
    )
    progress.max = 1000
    progress.progress = 0
    progress.progressDrawable = getDrawable(R.drawable.progress_horizontal)
    val progressParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(8f)
    )
    progressParams.topMargin = dp(8f)
    progress.layoutParams = progressParams
    box.addView(progress)
    val size = sheetText("", 12.5f, R.color.text_muted, false)
    size.setPadding(0, dp(10f), 0, 0)
    box.addView(size)
    val current = sheetText("", 11.5f, R.color.text_faint, false)
    current.typeface = font("mono")
    current.isSingleLine = true
    current.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
    current.visibility = View.GONE
    box.addView(current)
    // Checklist per komponen: Download, Verifikasi, Ekstrak.
    val stepViews = LinkedHashMap<String, TextView>()
    val stepKeys = ArrayList<String>()
    for (release in releases) {
        val steps = arrayOf(
            arrayOf("download", "Downloading ${release.label()}"),
            arrayOf("verify", "Verifying size/SHA256 ${release.label()}"),
            arrayOf(
                "extract", "Extracting ${release.label()} " +
                    "to ${release.component.guestDir()}"
            )
        )
        for (step in steps) {
            val key = "${release.component.id}:${step[0]}"
            stepKeys.add(key)
            val row = sheetText(
                "○  ${step[1]}", 13.5f, R.color.text_faint, false
            )
            row.setPadding(dp(2f), dp(7f), 0, dp(7f))
            row.tag = step[1]
            stepViews[key] = row
            box.addView(row)
        }
    }
    val action = Button(this)
    action.text = "Cancel install"
    action.isAllCaps = false
    action.typeface = font("sansm")
    action.setTextColor(getColor(R.color.text_primary))
    action.setBackgroundResource(R.drawable.bg_button_secondary)
    val actionParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(46f)
    )
    actionParams.topMargin = dp(18f)
    action.layoutParams = actionParams
    action.setOnClickListener {
        Toolchain.requestCancel()
        action.isEnabled = false
        action.text = "Cancelling…"
    }
    box.addView(action)
    sheet.content().addView(box)
    sheet.show()
    val appContext = applicationContext
    // Checklist hanya ditulis ulang saat langkah aktif berubah,
    // bukan tiap event progress (~7x/detik).
    var lastStepIndex = -2
    var lastStepFinish = false
    Thread({
        try {
            Toolchain.install(appContext, releases) { event ->
                postUiAlive {
                    if (!sheet.isShowing()) return@postUiAlive
                    detail.setTextIfChanged(event.detail)
                    if (event.percent >= 0) {
                        percent.setTextIfChanged("${event.percent}%")
                        if (progress.isIndeterminate) {
                            progress.isIndeterminate = false
                        }
                        progress.setProgress(event.percent * 10, true)
                    }
                    var speedText = ""
                    if (event.stage == "download") {
                        size.setTextIfChanged(
                            "${formatBytes(event.done)} / " +
                                formatBytes(event.total)
                        )
                        speedText = formatSpeed(event.speedPerSec)
                    } else if (event.stage == "extract") {
                        size.setTextIfChanged(
                            "${event.done} / ${event.total} file"
                        )
                        speedText = if (event.speedPerSec > 0) {
                            "${event.speedPerSec.roundToInt()} file/s"
                        } else {
                            ""
                        }
                    }
                    val eta = formatEta(event.etaSec)
                    speed.setTextIfChanged(
                        speedText + if (eta.isEmpty()) "" else " · $eta"
                    )
                    if (event.currentName.isNotEmpty()) {
                        if (current.visibility != View.VISIBLE) {
                            current.visibility = View.VISIBLE
                        }
                        current.setTextIfChanged(event.currentName)
                    } else if (event.stage != "extract" &&
                        current.visibility != View.GONE
                    ) {
                        current.visibility = View.GONE
                    }
                    val component = event.component
                    if (component != null) {
                        val activeKey = "${component.id}:" +
                            if (event.stage == "finish") "extract"
                            else event.stage
                        val activeIndex = stepKeys.indexOf(activeKey)
                        val finish = event.stage == "finish"
                        if (activeIndex != lastStepIndex ||
                            finish != lastStepFinish
                        ) {
                            lastStepIndex = activeIndex
                            lastStepFinish = finish
                            for (i in stepKeys.indices) {
                                val row = stepViews[stepKeys[i]] ?: continue
                                val label = row.tag as String
                                val doneStep = i < activeIndex ||
                                    finish && i == activeIndex
                                row.setTextIfChanged(
                                    (when {
                                        doneStep -> "✓"
                                        i == activeIndex -> "◐"
                                        else -> "○"
                                    }) + "  " + label
                                )
                                row.setTextColor(
                                    getColor(
                                        when {
                                            doneStep ->
                                                R.color.status_green
                                            i == activeIndex ->
                                                R.color.text_primary
                                            else -> R.color.text_faint
                                        }
                                    )
                                )
                            }
                        }
                    }
                }
            }
            RootfsDocumentsProvider.notifyDistroChanged(appContext)
            postUiAlive {
                toolchainBusy = false
                cachedRootfsSize = -1L
                refreshStatus(force = true)
                title.text = "Toolchain ready"
                detail.text = "NDK + CMake/Ninja is installed in " +
                    "/opt/toolchain. Open a new terminal/agent " +
                    "session and ndk-build, cmake, ninja, and clang " +
                    "will be ready to use."
                percent.text = "100%"
                progress.setProgress(1000, true)
                speed.text = ""
                size.text = ""
                current.visibility = View.GONE
                for (row in stepViews.values) {
                    row.text = "✓  ${row.tag}"
                    row.setTextColor(getColor(R.color.status_green))
                }
                action.isEnabled = true
                action.text = "Done"
                action.setTextColor(Color.WHITE)
                action.setBackgroundResource(R.drawable.bg_button_primary)
                action.setOnClickListener { sheet.dismiss() }
                showSnackbar("Toolchain installed in /opt/toolchain")
            }
        } catch (e: Exception) {
            val cancelled = Toolchain.cancelRequested ||
                e.message == "Cancelled"
            // Cek toolchain lama di background, bukan main thread.
            val anyInstalled = try {
                Toolchain.anyInstalled(appContext)
            } catch (ignored: Exception) {
                false
            }
            postUiAlive {
                toolchainBusy = false
                refreshStatus(force = true)
                if (cancelled) {
                    sheet.dismiss()
                    showSnackbar(
                        if (anyInstalled) {
                            "Install cancelled — existing toolchain kept"
                        } else {
                            "Toolchain install cancelled"
                        }
                    )
                    return@postUiAlive
                }
                title.text = "Toolchain install failed"
                detail.text = e.message.toString() +
                    if (anyInstalled) {
                        "\n\nYour existing toolchain was kept."
                    } else {
                        ""
                    }
                detail.setTextColor(getColor(R.color.status_red))
                speed.text = ""
                action.isEnabled = true
                action.text = "Try again"
                action.setTextColor(Color.WHITE)
                action.setBackgroundResource(R.drawable.bg_button_primary)
                action.setOnClickListener {
                    sheet.dismiss()
                    // Komponen yang sudah terpasang di percobaan
                    // ini tidak di-download ulang (NDK 167 MB).
                    val remaining = ArrayList<Toolchain.Release>()
                    for (release in releases) {
                        if (release.tag != Toolchain.installedVersion(
                                this, release.component
                            )
                        ) {
                            remaining.add(release)
                        }
                    }
                    startToolchainInstall(
                        if (remaining.isEmpty()) releases else remaining
                    )
                }
            }
        }
    }, "toolchain-install").start()
}

internal fun MainActivity.applyKeepScreenOn() {
    if (prefs.getBoolean("keepScreenOn", false)) {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    } else {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}
