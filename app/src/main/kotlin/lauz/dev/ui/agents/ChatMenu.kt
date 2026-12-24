package lauz.dev.ui.agents

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import lauz.dev.R
import lauz.dev.core.json.Json
import lauz.dev.data.acp.*
import lauz.dev.ui.common.BottomSheet
import kotlin.math.max

// ---------- menu chat ----------

internal fun AgentsController.showChatMenu() {
    val activeAgent = AgentsController.activeAgent ?: return
    val dialog = BottomSheet(activity, 0.62f)
    val box = dialog.scrollContent(16)
    val head = LinearLayout(activity)
    head.orientation = LinearLayout.HORIZONTAL
    head.gravity = Gravity.CENTER_VERTICAL
    head.addView(agentIconView(activeAgent, 44))
    val headTexts = LinearLayout(activity)
    headTexts.orientation = LinearLayout.VERTICAL
    val headParams = LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
    )
    headParams.leftMargin = dp(12f)
    headTexts.addView(
        text(activeAgent.name, 18f, color(R.color.text_primary), "sansm")
    )
    headTexts.addView(
        text(
            "This phone · " + AgentsController.cwd, 12.5f,
            color(R.color.text_faint), "sans"
        )
    )
    head.addView(headTexts, headParams)
    val headRowParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )
    headRowParams.bottomMargin = dp(10f)
    box.addView(head, headRowParams)
    addMenuRow(box, "New session") {
        dialog.dismiss()
        restartChat()
    }
    addMenuRow(box, "Browse sessions") {
        dialog.dismiss()
        showSessions()
    }
    val effort = configOption(
        "thought_level", "effort", "thought_level", "reasoning_effort"
    )
    if (effort != null) {
        addMenuRow(
            box, R.drawable.ic_lightbulb,
            "Think · " + configCurrentName(effort)
        ) {
            dialog.dismiss()
            showConfigPicker(effort, "Think")
        }
    }
    val configOptions = AgentsController.configOptions
    if (configOptions != null) {
        for (item in configOptions) {
            @Suppress("UNCHECKED_CAST")
            val option = Json.obj(item) as? MutableMap<String, Any?>
            if (option == null || option === effort) continue
            val category = Json.str(option, "category", "") ?: ""
            if ("mode" == category || "model" == category) continue
            addMenuRow(
                box,
                (Json.str(option, "name", "Option") ?: "Option") + " · " +
                    configCurrentName(option)
            ) {
                dialog.dismiss()
                showConfigPicker(option)
            }
        }
    }
    addMenuRow(box, "Workspace · " + AgentsController.cwd) {
        dialog.dismiss()
        showWorkspacePicker()
    }
    if (activeAgent.loginCommand.isNotEmpty()) {
        addMenuRow(box, "Log in in terminal") {
            dialog.dismiss()
            openAgentLogin(activeAgent)
        }
    }
    if ("opencode" == activeAgent.id) {
        addMenuRow(box, "Custom provider") {
            dialog.dismiss()
            showCustomProviders()
        }
    }
    addMenuRow(box, "Agent details") {
        dialog.dismiss()
        showAgentDetail(activeAgent)
    }
    addMenuRow(box, "Stop agent") {
        dialog.dismiss()
        val wasEmpty = AgentsController.emptyNewSession
        val sessionId = AgentsController.sessionId
        if (!wasEmpty && !sessionId.isNullOrEmpty()) {
            AgentsController.lastSessionId = sessionId
            AgentsController.lastSessionCwd = AgentsController.cwd
        }
        clearPendingPrompt()
        val deleteSent = discardEmptyNewSession()
        val stop = Runnable {
            stopAgentProcess()
            AgentsController.sessionId = null
            setStatus("Agent stopped")
            updateSendButton()
            refreshSelectorButtons()
            renderChat()
        }
        if (deleteSent) ui.postDelayed(stop, 600) else stop.run()
    }
    dialog.show()
}

internal fun AgentsController.listDivider(): View {
    val line = View(activity)
    line.setBackgroundColor(AgentsController.GLASS_BORDER)
    val params = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, max(1, dp(1f))
    )
    params.leftMargin = dp(14f)
    params.rightMargin = dp(14f)
    line.layoutParams = params
    return line
}

internal fun AgentsController.addMenuRow(
    box: LinearLayout,
    iconRes: Int,
    label: String,
    action: () -> Unit
) {
    addMenuRow(box, label, action)
    val row = box.getChildAt(box.childCount - 1) as TextView
    val icon = activity.getDrawable(iconRes)
    if (icon != null) {
        icon.setTint(color(R.color.accent))
        val size = dp(19f)
        icon.setBounds(0, 0, size, size)
        row.setCompoundDrawables(icon, null, null, null)
        row.compoundDrawablePadding = dp(10f)
    }
}

internal fun AgentsController.addMenuRow(
    box: LinearLayout,
    label: String,
    action: () -> Unit
) {
    if (box.childCount > 0 &&
        "menuRow" == box.getChildAt(box.childCount - 1).tag
    ) {
        box.addView(listDivider())
    }
    val row = text(label, 14.5f, color(R.color.text_primary), "sans")
    row.tag = "menuRow"
    row.setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
    row.minHeight = dp(48f)
    row.setBackgroundResource(R.drawable.bg_row_ripple)
    row.setOnClickListener { action() }
    box.addView(row)
}

internal fun AgentsController.restartChat() {
    val agent = AgentsController.activeAgent
    val client = AgentsController.client
    val reuse = agent != null && client != null && !client.isClosed() &&
        AgentsController.agentCapabilities != null &&
        !AgentsController.starting
    discardEmptyNewSession()
    if (!reuse) stopAgentProcess()
    AgentsController.entries.clear()
    AgentsController.toolEntries.clear()
    AgentsController.entriesSessionId = null
    AgentsController.loadingSession = false
    AgentsController.sessionId = null
    AgentsController.lastSessionId = null
    AgentsController.browseAfterInit = false
    AgentsController.sessionTitle = ""
    AgentsController.contextUsed = -1
    AgentsController.contextSize = -1
    AgentsController.contextCost = ""
    AgentsController.compactionActive = false
    AgentsController.contextEstimated = false
    AgentsController.contextBeforeCompaction = -1L
    clearPendingPrompt()
    clearAttachment()
    AgentsController.modes = null
    AgentsController.models = null
    AgentsController.configOptions = null
    AgentsController.availableCommands = null
    AgentsController.emptyNewSession = agent != null
    renderChat()
    updateSubtitle()
    updateSendButton()
    refreshSelectorButtons()
    if (agent != null) {
        // Auto-start: session langsung dibuat supaya model/mode/Think
        // bisa dipilih tanpa kirim chat dulu.
        AgentsController.starting = true
        setStatus("Setting up " + agent.name + "…")
        updateSendButton()
        refreshSelectorButtons()
        if (reuse) {
            newSession(agent)
        } else {
            AgentsController.starting = false
            startAgent(agent)
        }
    }
}

/**
 * Buang session baru yang masih kosong (belum ada prompt) supaya
 * tidak spam di daftar session. Mengembalikan true bila
 * session/delete terkirim dan pemanggil sebaiknya menunda
 * mematikan proses. Session kosong tidak pernah jadi lastSession.
 */
internal fun AgentsController.discardEmptyNewSession(): Boolean {
    if (!AgentsController.emptyNewSession) return false
    AgentsController.emptyNewSession = false
    val id = AgentsController.sessionId
    if (id.isNullOrEmpty()) return false
    val activeAgent = AgentsController.activeAgent
    if (activeAgent != null) {
        val stored = agentPrefs().getString(
            "lastSessionId:" + activeAgent.id, ""
        )
        if (id == stored) clearStoredSession(activeAgent.id)
    }
    if (id == AgentsController.lastSessionId) {
        AgentsController.lastSessionId = null
    }
    val client = AgentsController.client
    if (client == null || client.isClosed() || !sessionCap("delete")) {
        return false
    }
    client.request(
        "session/delete",
        Json.map("sessionId", id),
        object : AcpClient.Callback {
            override fun onResult(result: Map<String, Any?>) {
            }

            override fun onError(code: Int, message: String, data: Any?) {
            }
        }
    )
    return true
}
