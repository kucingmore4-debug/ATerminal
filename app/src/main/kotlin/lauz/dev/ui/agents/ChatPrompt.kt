package lauz.dev.ui.agents

import android.view.View
import java.util.Locale
import lauz.dev.core.json.Json
import lauz.dev.data.acp.AcpClient

// ---------- chat: kirim prompt ----------

internal fun AgentsController.sendPrompt() {
    val agent = AgentsController.activeAgent ?: return
    val prompt = composer!!.text.toString().trim()
    if (prompt.isEmpty() && attachmentBase64 == null) return
    forceScrollBottom = true
    stickToBottom = true
    if (handleLocalCommand(prompt)) {
        composer!!.setText("")
        return
    }
    val currentClient = AgentsController.client
    val currentSessionId = AgentsController.sessionId
    if (currentClient == null || currentClient.isClosed()
            || currentSessionId == null) {
        if (AgentsController.pendingPrompt != null) {
            setStatus("Setting up " + agent.name + "…")
            updateSendButton()
            return
        }
        if (!AgentsController.emptyNewSession && currentSessionId != null
                && currentSessionId.isNotEmpty()) {
            AgentsController.lastSessionId = currentSessionId
            AgentsController.lastSessionCwd = AgentsController.cwd
        }
        AgentsController.pendingPrompt = prompt
        AgentsController.pendingAttachmentName = attachmentName
        AgentsController.pendingAttachmentMime = attachmentMime
        AgentsController.pendingAttachmentBase64 = attachmentBase64
        AgentsController.pendingAttachmentText = attachmentText
        setStatus("Setting up " + agent.name + "…")
        updateSendButton()
        if (!AgentsController.starting && currentClient != null
                && !currentClient.isClosed()
                && AgentsController.agentCapabilities != null) {
            newSession(agent)
            return
        }
        if (!AgentsController.starting) {
            if (currentClient != null && currentClient.isClosed()) {
                stopAgentProcess()
            }
            AgentsController.sessionId = null
            startAgent(agent)
        }
        return
    }
    composer!!.setText("")
    dispatchPrompt(prompt, attachmentName, attachmentMime,
            attachmentBase64, attachmentText)
}

internal fun AgentsController.dispatchPrompt(prompt: String,
        attachName: String?, attachMime: String?,
        attachBase64: String?, attachText: String?) {
    if (AgentsController.emptyNewSession) {
        AgentsController.emptyNewSession = false
        saveLastSession()
    }
    val active = AgentsController.activeAgent
    if (active != null) clearLoginRetryFor(active.id)
    val user = AgentsController.Entry("user")
    user.text = prompt + (if (attachName == null)
            "" else "\nAttachment: " + attachName)
    AgentsController.entries.add(user)
    forceScrollBottom = true
    stickToBottom = true
    renderChat()

    val content = ArrayList<Any?>()
    if (prompt.isNotEmpty()) {
        content.add(Json.map("type", "text", "text", prompt))
    }
    if (attachBase64 != null) {
        if (attachMime != null && attachMime.startsWith("image/")) {
            content.add(Json.map("type", "image",
                    "data", attachBase64, "mimeType", attachMime))
        } else if (attachText != null) {
            content.add(Json.map("type", "resource", "resource", Json.map(
                    "uri", "file:///root/" + attachName,
                    "mimeType", attachMime ?: "text/plain",
                    "text", attachText)))
        } else {
            content.add(Json.map("type", "resource", "resource", Json.map(
                    "uri", "file:///root/" + attachName,
                    "mimeType", attachMime ?: "application/octet-stream",
                    "blob", attachBase64)))
        }
    }
    if (attachName != null && attachName == attachmentName) {
        clearAttachment()
    }
    AgentsController.busy = true
    syncAgentService()
    updateSendButton()
    val promptAgent = AgentsController.activeAgent
    setStatus(promptAgent!!.name + " is working…")
    val expected = AgentsController.client
    expected!!.request("session/prompt",
            Json.map("sessionId", AgentsController.sessionId,
                    "prompt", content),
            object : AcpClient.Callback {
                override fun onResult(result: Map<String, Any?>) {
                    ui.post {
                        if (AgentsController.client !== expected) return@post
                        AgentsController.busy = false
                        syncAgentService()
                        finishOpenThought()
                        updateSendButton()
                        val stop = Json.str(result, "stopReason", "")
                        setStatus(if (stop == "cancelled")
                                "Cancelled" else "")
                        renderChat()
                    }
                }

                override fun onError(code: Int, message: String,
                        data: Any?) {
                    ui.post {
                        if (AgentsController.client !== expected) return@post
                        AgentsController.busy = false
                        syncAgentService()
                        finishOpenThought()
                        updateSendButton()
                        setStatus("")
                        if (isAuthError(code, message, data)) {
                            val agent = promptAgent!!
                            stashLoginRetry(agent, prompt,
                                    attachName, attachMime, attachBase64,
                                    attachText)
                            val loginMessage = agent.name +
                                    " needs you to log in first. " +
                                    "Finish logging in, then send " +
                                    "your message again."
                            addSystemEntry(loginMessage)
                            // Hanya sheet yang tampil; terminal
                            // login dibuka user lewat tombolnya.
                            showLoginSheet(agent, loginMessage)
                        } else {
                            addSystemEntry(friendlyPromptError(message, data) +
                                    stderrSuffix())
                        }
                        renderChat()
                    }
                }
            })
}

internal fun AgentsController.friendlyPromptError(message: String?,
        data: Any?): String {
    val map = Json.obj(data) ?: return "Error: " + message
    val name = Json.str(map, "errorName", "") ?: ""
    val status = Json.num(map, "status", -1)
    val retryAfter = Json.num(map, "retryAfterMs", -1)
    val out = StringBuilder()
    if (status == 429L || name.lowercase(Locale.getDefault()).contains("rate")) {
        out.append("Rate-limited by the provider")
    } else if (status >= 500) {
        out.append("The provider's server is having trouble")
    } else if (name.isNotEmpty()) {
        out.append(name)
    } else {
        out.append("Error")
    }
    if (status > 0) out.append(" (HTTP ").append(status).append(')')
    if (!message.isNullOrEmpty()) {
        out.append(": ").append(message)
    }
    if (retryAfter > 0) {
        out.append("\nTry again in about ")
                .append(maxOf(1L, retryAfter / 1000)).append(" seconds.")
    }
    return out.toString()
}

internal fun AgentsController.cancelPrompt() {
    val currentClient = AgentsController.client
    val currentSessionId = AgentsController.sessionId
    if (currentClient != null && currentSessionId != null) {
        currentClient.notify("session/cancel",
                Json.map("sessionId", currentSessionId))
    }
    cancelAllPermissions()
    cancelAllElicitations()
    setStatus("Cancelling…")
}

internal fun AgentsController.updateSendButton() {
    refreshComposerSend()
    refreshAttachmentChip()
}

internal fun AgentsController.setStatus(status: String?) {
    if (chatStatus == null) return
    val statusView = chatStatus!!
    val wasVisible = statusView.visibility == View.VISIBLE
    if (status.isNullOrEmpty()) {
        statusView.visibility = View.GONE
    } else {
        statusView.text = status
        statusView.visibility = View.VISIBLE
    }
    // Status working mengambil ruang di bawah chat (in-flow,
    // bukan overlay): viewport menyusut dan bubble terakhir
    // bisa terpotong setengah. Kejar akhir bila menempel bawah.
    if (!wasVisible && statusView.visibility == View.VISIBLE
            && chatVisible && stickToBottom) {
        scrollChatToBottom(false)
    }
}

internal fun AgentsController.addSystemEntry(message: String) {
    if (AgentsController.entries.isNotEmpty()) {
        val last = AgentsController.entries[AgentsController.entries.size - 1]
        if (last.kind == "system" && message == last.text) {
            return
        }
    }
    val entry = AgentsController.Entry("system")
    entry.text = message
    AgentsController.entries.add(entry)
}
