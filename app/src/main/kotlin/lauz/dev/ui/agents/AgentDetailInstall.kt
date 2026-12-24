package lauz.dev.ui.agents

import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import lauz.dev.R
import lauz.dev.data.acp.AgentCatalog
import lauz.dev.data.rootfs.RootfsInstaller
import lauz.dev.ui.openTerminal
import lauz.dev.ui.common.BottomSheet

// ---------- detail + install ----------

/**
 * Sheet penunggu deteksi: status agent belum diketahui, jadi
 * jangan tampilkan "Not installed"/tombol Install tebakan.
 * Begitu deteksi selesai, resolveDetectionWaiters() mengganti
 * sheet ini dengan tujuan sebenarnya (chat/session/detail).
 */
internal fun AgentsController.showDetectionSheet(
    agent: AgentCatalog.Agent, asTap: Boolean) {
    if (!RootfsInstaller.isInstalled(activity)) {
        activity.openTerminal()
        return
    }
    val sheet = BottomSheet(activity, 0.62f)
    pendingDetectionAgent = agent
    pendingDetectionAsTap = asTap
    pendingDetectionSheet = sheet
    sheet.onDismiss = Runnable {
        if (pendingDetectionSheet === sheet) {
            pendingDetectionAgent = null
            pendingDetectionSheet = null
        }
    }
    val box = sheet.scrollContent(16)
    val head = LinearLayout(activity)
    head.orientation = LinearLayout.HORIZONTAL
    head.gravity = Gravity.CENTER_VERTICAL
    head.addView(agentIconView(agent, 44))
    val headTexts = LinearLayout(activity)
    headTexts.orientation = LinearLayout.VERTICAL
    val headParams = LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    headParams.leftMargin = dp(10f)
    headTexts.addView(text(agent.name, 19f,
        color(R.color.text_primary), "sansm"))
    headTexts.addView(text(agent.subtitle, 13f,
        color(R.color.text_faint), "sans"))
    head.addView(headTexts, headParams)
    val failed = detectionFailed && !detecting
    val pill = text(if (failed) "Check failed" else "Checking…",
        12f, color(R.color.text_muted), "sansm")
    pill.background = glassPill(false)
    pill.setPadding(dp(9f), dp(4f), dp(9f), dp(4f))
    head.addView(pill)
    box.addView(head)
    if (failed) {
        val note = text("Couldn't check what's installed in " +
            "your Ubuntu, so this agent's status is unknown. " +
            "Nothing was guessed or installed.", 14f,
            color(R.color.text_muted), "sans")
        note.setLineSpacing(0f, 1.35f)
        note.setPadding(0, dp(12f), 0, 0)
        box.addView(note)
        val retry = primaryButton("Check again")
        retry.setOnClickListener {
            detectionFailed = false
            sheet.dismiss()
            showDetectionSheet(agent, asTap)
            refreshDetection()
        }
        box.addView(retry, buttonParams(dp(20f)))
        val close = secondaryButton("Close")
        close.setOnClickListener { sheet.dismiss() }
        box.addView(close, buttonParams(dp(10f)))
    } else {
        val progress = ProgressBar(activity)
        progress.isIndeterminate = true
        val progressParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        progressParams.gravity = Gravity.CENTER_HORIZONTAL
        progressParams.topMargin = dp(22f)
        box.addView(progress, progressParams)
        val note = text("Checking what's installed in your Ubuntu…",
            14f, color(R.color.text_muted), "sans")
        note.gravity = Gravity.CENTER
        note.setPadding(0, dp(12f), 0, dp(6f))
        box.addView(note)
    }
    sheet.show()
}

internal fun AgentsController.showAgentDetail(agent: AgentCatalog.Agent) {
    if (!RootfsInstaller.isInstalled(activity)) {
        activity.openTerminal()
        return
    }
    if (!knownAgentIds.contains(agent.id)) {
        showDetectionSheet(agent, false)
        refreshDetection()
        return
    }
    val installed = installedPaths.containsKey(agent.id)
    val sheet = BottomSheet(activity, 0.62f)
    detailAgent = agent
    detailSheet = sheet
    detailInstalled = installed
    sheet.onDismiss = Runnable {
        if (detailSheet === sheet) {
            detailAgent = null
            detailSheet = null
        }
    }
    val box = sheet.scrollContent(16)

    val head = LinearLayout(activity)
    head.orientation = LinearLayout.HORIZONTAL
    head.gravity = Gravity.CENTER_VERTICAL
    head.addView(agentIconView(agent, 44))
    val headTexts = LinearLayout(activity)
    headTexts.orientation = LinearLayout.VERTICAL
    val headParams = LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    headParams.leftMargin = dp(10f)
    headTexts.addView(text(agent.name, 19f,
        color(R.color.text_primary), "sansm"))
    headTexts.addView(text(agent.subtitle, 13f,
        color(R.color.text_faint), "sans"))
    head.addView(headTexts, headParams)
    val pill = text(if (installed) "● Installed" else "Not installed",
        12f, if (installed) color(R.color.accent)
            else color(R.color.text_muted), "sansm")
    pill.background = glassPill(installed)
    pill.setPadding(dp(9f), dp(4f), dp(9f), dp(4f))
    head.addView(pill)
    box.addView(head)

    val desc = text(agent.description, 14f,
        color(R.color.text_muted), "sans")
    desc.setLineSpacing(0f, 1.35f)
    desc.setPadding(0, dp(10f), 0, 0)
    box.addView(desc)

    val stepsTitle = text("On this phone", 15f,
        color(R.color.text_primary), "sansm")
    stepsTitle.setPadding(0, dp(12f), 0, dp(4f))
    box.addView(stepsTitle)
    val steps = text("Install runs these steps in your Ubuntu:\n" +
        agent.installSteps, 13.5f, color(R.color.text_muted), "sans")
    steps.setLineSpacing(0f, 1.4f)
    box.addView(steps)

    if (agent.warning.isNotEmpty()) {
        val warn = LinearLayout(activity)
        warn.orientation = LinearLayout.VERTICAL
        warn.background = glass(0xCC1A1408.toInt(), 0x55FBBF24, 14f)
        warn.setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        val warnParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        warnParams.topMargin = dp(10f)
        val warnText = text(agent.warning, 13f,
            color(R.color.text_muted), "sans")
        warnText.setLineSpacing(0f, 1.35f)
        warn.addView(warnText)
        box.addView(warn, warnParams)
    }

    if (!installed && agent.installScript.isNotEmpty()) {
        val install = primaryButton("Install")
        install.setOnClickListener {
            sheet.dismiss()
            runInstall(agent)
        }
        box.addView(install, buttonParams(dp(20f)))
    }
    if (installed) {
        val start = primaryButton("Start chat")
        start.setOnClickListener {
            sheet.dismiss()
            openChat(agent)
        }
        box.addView(start, buttonParams(dp(20f)))
        if (agent.loginCommand.isNotEmpty()) {
            val login = secondaryButton("Log in in terminal")
            login.setOnClickListener {
                sheet.dismiss()
                openAgentLogin(agent)
            }
            box.addView(login, buttonParams(dp(10f)))
        }
        if (agent.id == "opencode") {
            val provider = secondaryButton("Custom provider")
            provider.setOnClickListener {
                sheet.dismiss()
                showCustomProviders()
            }
            box.addView(provider, buttonParams(dp(10f)))
        }
        if (agent.installScript.isNotEmpty()) {
            val versionText = text("", 13f,
                color(R.color.text_faint), "sans")
            versionText.setPadding(0, dp(10f), 0, 0)
            box.addView(versionText)
            val update = secondaryButton("Checking version…")
            box.addView(update, buttonParams(dp(8f)))
            val reinstall = text("Reinstall", 13f,
                color(R.color.text_faint), "sans")
            reinstall.gravity = Gravity.CENTER
            reinstall.setPadding(0, dp(8f), 0, dp(2f))
            reinstall.setOnClickListener {
                sheet.dismiss()
                runInstall(agent, false)
            }
            box.addView(reinstall)
            lateinit var refresh: Runnable
            refresh = Runnable {
                val installedVer = AgentsController.installedVersions[agent.id]
                val latestVer = AgentsController.latestVersions[agent.id]
                val checking = AgentsController.versionChecking.contains(agent.id)
                    || installedVer == null || latestVer == null
                versionText.text = "Installed version: " +
                    (if (installedVer == null) "checking…"
                        else if (installedVer.isEmpty()) "unknown"
                        else "v" + installedVer) +
                    " · Latest: " +
                    (if (latestVer == null) "checking…"
                        else if (latestVer.isEmpty()) "unknown"
                        else "v" + latestVer)
                if (checking) {
                    update.text = "Checking version…"
                    update.isEnabled = false
                    update.alpha = 0.55f
                    update.setOnClickListener(null)
                } else if (!installedVer.isNullOrEmpty()
                    && !latestVer.isNullOrEmpty()
                    && AgentsController.compareVersions(
                        latestVer, installedVer) > 0) {
                    update.text = "Update to v" + latestVer
                    update.isEnabled = true
                    update.alpha = 1f
                    update.setOnClickListener {
                        sheet.dismiss()
                        runInstall(agent, true)
                    }
                } else if (!installedVer.isNullOrEmpty()
                    && !latestVer.isNullOrEmpty()) {
                    update.text = "Already on the latest version (v" +
                        installedVer + ")"
                    update.isEnabled = false
                    update.alpha = 0.55f
                    update.setOnClickListener(null)
                } else {
                    update.text = "Check for updates"
                    update.isEnabled = true
                    update.alpha = 1f
                    update.setOnClickListener {
                        AgentsController.installedVersions.remove(agent.id)
                        AgentsController.latestVersions.remove(agent.id)
                        fetchVersions(agent, refresh)
                        refresh.run()
                    }
                }
            }
            refresh.run()
            fetchVersions(agent, refresh)
        }
    }
    sheet.show()
}
