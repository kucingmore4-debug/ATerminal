package lauz.dev.ui.agents

import android.view.View
import java.util.Locale
import java.util.concurrent.TimeUnit
import lauz.dev.R
import lauz.dev.core.json.Json
import lauz.dev.data.acp.AcpClient
import lauz.dev.data.acp.AgentCatalog
import lauz.dev.data.rootfs.ProotLauncher
import lauz.dev.service.AgentService
import lauz.dev.ui.common.BottomSheet
import lauz.dev.ui.currentActivity
import lauz.dev.ui.requestNotificationPermission

internal fun AgentsController.failStart(agent: AgentCatalog.Agent,
        message: String, auth: Boolean) {
    val prompt = AgentsController.pendingPrompt
    val hadPending = prompt != null
    if (auth && prompt != null) {
        stashLoginRetry(agent, prompt,
                AgentsController.pendingAttachmentName,
                AgentsController.pendingAttachmentMime,
                AgentsController.pendingAttachmentBase64,
                AgentsController.pendingAttachmentText)
    }
    AgentsController.browseAfterInit = false
    AgentsController.browseReadyCallback = null
    AgentsController.loadingSession = false
    val wasAutoStart = AgentsController.emptyNewSession
    AgentsController.emptyNewSession = false
    clearPendingPrompt()
    stopAgentProcess()
    AgentsController.sessionId = null
    AgentsController.starting = false
    if (!prompt.isNullOrEmpty()
            && composer!!.text.toString().trim().isEmpty()) {
        composer!!.setText(prompt)
        composer!!.setSelection(composer!!.text.length)
    }
    addSystemEntry(message)
    setStatus("")
    updateSendButton()
    renderChat()
    refreshSelectorButtons()
    if ((hadPending || wasAutoStart) && chatVisible
            && agentsScreenVisible) {
        showStartFailureSheet(agent, message, auth)
    }
}

internal fun AgentsController.showStartFailureSheet(agent: AgentCatalog.Agent,
        message: String, auth: Boolean) {
    val sheet = BottomSheet(activity, 0.6f)
    val box = sheet.scrollContent(16)
    box.addView(text(agent.name + " couldn't start yet", 18f,
            color(R.color.text_primary), "sansm"))
    val body = text(message, 14f, color(R.color.text_muted), "sans")
    body.setPadding(0, dp(8f), 0, dp(6f))
    box.addView(body)
    val note = text("Try again from New session, or log in first if needed.",
            13f, color(R.color.text_faint), "sans")
    note.setPadding(0, 0, 0, dp(10f))
    box.addView(note)
    val retry = primaryButton("Try again")
    retry.setOnClickListener {
        sheet.dismiss()
        AgentsController.emptyNewSession = true
        startAgent(agent)
    }
    box.addView(retry, buttonParams(dp(8f)))
    if (agent.loginCommand.isNotEmpty()) {
        val login = primaryButton(if (auth)
                "Log in in terminal" else "Try logging in in the terminal")
        login.setOnClickListener {
            login.isEnabled = false
            sheet.dismiss()
            openAgentLogin(agent)
        }
        box.addView(login, buttonParams(dp(8f)))
    }
    val detail = secondaryButton("Agent details")
    detail.setOnClickListener {
        sheet.dismiss()
        showAgentDetail(agent)
    }
    box.addView(detail, buttonParams(dp(8f)))
    val close = secondaryButton("Close")
    close.setOnClickListener { sheet.dismiss() }
    box.addView(close, buttonParams(dp(8f)))
    sheet.show()
}

internal fun AgentsController.dispatchPendingPrompt() {
    val prompt = AgentsController.pendingPrompt ?: return
    val currentClient = AgentsController.client
    if (currentClient == null || currentClient.isClosed()
            || AgentsController.sessionId == null) {
        return
    }
    val name = AgentsController.pendingAttachmentName
    val mime = AgentsController.pendingAttachmentMime
    val base64 = AgentsController.pendingAttachmentBase64
    val attachText = AgentsController.pendingAttachmentText
    clearPendingPrompt()
    if (composer!!.text.toString().trim() == prompt) {
        composer!!.setText("")
    }
    dispatchPrompt(prompt, name, mime, base64, attachText)
}

internal fun AgentsController.stopForDistroChange() {
    stopAgentProcess()
}

/**
 * Samakan foreground service agent dengan state sekarang: hidup
 * selama session agent aktif (working atau idle), mati bila tidak
 * ada proses / toggle Settings mati. Dipanggil dari foreground
 * (kirim prompt, agent mulai, prompt selesai) supaya start FGS
 * sah; izin notifikasi diminta sopan sekali saat mulai bekerja,
 * tanpa izin pun service tetap jalan.
 */
internal fun AgentsController.syncAgentService() {
    val enabled = activity.getSharedPreferences("terminal", 0)
            .getBoolean("foregroundService", true)
    val agent = AgentsController.activeAgent
    val alive = AgentsController.client != null
            || AgentsController.starting
    if (!enabled || agent == null || !alive) {
        AgentService.stop(activity)
        return
    }
    val working = AgentsController.busy || AgentsController.starting
    if (working) activity.requestNotificationPermission()
    AgentService.update(activity, agent.name, working)
}

/**
 * Stop dari notifikasi AgentService: activity bisa sudah mati
 * (swipe recents), jadi matikan proses dari state statis saja,
 * lalu segarkan UI bila activity masih hidup.
 */
internal fun stopAgentProcessFromService() {
    AgentsController.agentGeneration++
    AgentsController.client?.close()
    AgentsController.client = null
    val dying = AgentsController.agentProcess
    AgentsController.agentProcess = null
    if (dying != null) {
        dying.destroy()
        Thread({
            try {
                if (!dying.waitFor(3, TimeUnit.SECONDS)) {
                    dying.destroyForcibly()
                }
            } catch (ignored: Exception) {
            }
        }, "agent-kill").start()
    }
    AgentsController.agentCapabilities = null
    AgentsController.authMethods = null
    AgentsController.busy = false
    AgentsController.starting = false
    AgentsController.pendingPrompt = null
    cancelPermissionsStatic()
    cancelElicitationsStatic()
    for (terminal in AgentsController.guestTerminals.values) {
        terminal.process?.destroy()
    }
    AgentsController.guestTerminals.clear()
    val activity = currentActivity?.get()
    activity?.postUiAlive {
        activity.agentsController?.let { controller ->
            controller.setStatus("Agent stopped")
            controller.updateSendButton()
            controller.renderChat()
        }
    }
}

private fun cancelPermissionsStatic() {
    val all: List<AgentsController.Permission>
    synchronized(AgentsController.permissionQueue) {
        all = ArrayList(AgentsController.permissionQueue)
        for (permission in all) {
            if (!permission.resolved) {
                permission.resolved = true
                permission.cancelled = true
            }
        }
    }
    for (permission in all) permission.latch.countDown()
}

private fun cancelElicitationsStatic() {
    val all: List<AgentsController.Elicitation>
    synchronized(AgentsController.elicitationQueue) {
        all = ArrayList(AgentsController.elicitationQueue)
        for (elicitation in all) {
            if (!elicitation.resolved) {
                elicitation.resolved = true
                elicitation.result = Json.map("action", "cancel")
            }
        }
    }
    for (elicitation in all) elicitation.latch.countDown()
}

internal fun AgentsController.stopAgentProcess() {
    AgentsController.agentGeneration++
    AgentsController.client?.close()
    AgentsController.client = null
    val dying = AgentsController.agentProcess
    if (dying != null) {
        dying.destroy()
        Thread({
            try {
                if (!dying.waitFor(3, TimeUnit.SECONDS)) {
                    dying.destroyForcibly()
                }
            } catch (ignored: Exception) {
            }
        }, "agent-kill").start()
    }
    AgentsController.agentProcess = null
    AgentsController.agentCapabilities = null
    AgentsController.authMethods = null
    AgentsController.busy = false
    AgentsController.starting = false
    cancelAllPermissions()
    cancelAllElicitations()
    for (terminal in AgentsController.guestTerminals.values) {
        terminal.process?.destroy()
    }
    AgentsController.guestTerminals.clear()
    AgentService.stop(activity)
}
