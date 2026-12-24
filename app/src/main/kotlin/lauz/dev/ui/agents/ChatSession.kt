package lauz.dev.ui.agents

import android.view.View
import java.util.Locale
import java.util.concurrent.TimeUnit
import lauz.dev.R
import lauz.dev.core.json.Json
import lauz.dev.data.acp.AcpClient
import lauz.dev.data.acp.AgentCatalog
import lauz.dev.data.rootfs.ProotLauncher
import lauz.dev.ui.common.BottomSheet
import lauz.dev.ui.openTerminalWithCommand

// ---------- chat: mulai agent ----------

internal fun AgentsController.hasLocalHistory(id: String?): Boolean {
    if (id.isNullOrEmpty() || id != AgentsController.entriesSessionId) {
        return false
    }
    for (entry in AgentsController.entries) {
        if (entry.kind == "user" || entry.kind == "agent"
                || entry.kind == "tool"
                || entry.kind == "thought") {
            return true
        }
    }
    return false
}

internal fun AgentsController.openChat(agent: AgentCatalog.Agent) {
    openChat(agent, 3)
}

internal fun AgentsController.openChat(agent: AgentCatalog.Agent, mode: Int) {
    agentsScreenVisible = true
    chatVisible = true
    forceScrollBottom = true
    stickToBottom = true
    activity.showAgentsScreen(true)
    AgentsController.cwd = activity.getSharedPreferences("agents", 0)
            .getString("cwd:" + agent.id, "/root") ?: "/root"
    chatTitle!!.text = agent.name
    val iconRes = agentIconRes(agent)
    if (iconRes != 0) {
        chatIcon!!.setImageResource(iconRes)
        chatIcon!!.visibility = View.VISIBLE
    } else {
        chatIcon!!.visibility = View.GONE
    }
    val modelRes = agentIconRes(agent)
    if (modelRes != 0) modelIcon!!.setImageResource(modelRes)
    updateSubtitle()
    composer!!.hint = "Message " + agent.name
    val active = AgentsController.activeAgent
    if (active != null && active.id == agent.id
            && AgentsController.client != null
            && AgentsController.client?.isClosed() == false
            && AgentsController.sessionId != null) {
        renderChat()
        return
    }
    val storedId = if (mode == 1) agentPrefs().getString(
            "lastSessionId:" + agent.id, null) else null
    val keepHistory = mode == 1 && hasLocalHistory(storedId)
    val deleteSent = discardEmptyNewSession()
    if (deleteSent) {
        // Beri agent waktu memproses session/delete sebelum proses
        // lama dimatikan; referensi lama dilepas, yang baru jalan.
        val oldProcess = AgentsController.agentProcess
        val oldClient = AgentsController.client
        AgentsController.agentProcess = null
        AgentsController.client = null
        AgentsController.agentCapabilities = null
        AgentsController.authMethods = null
        AgentsController.agentGeneration++
        AgentsController.starting = false
        AgentsController.busy = false
        ui.postDelayed({
            oldClient?.close()
            oldProcess?.destroy()
        }, 600)
    } else {
        stopAgentProcess()
    }
    if (!keepHistory) {
        AgentsController.entries.clear()
        AgentsController.toolEntries.clear()
        AgentsController.entriesSessionId = null
    }
    AgentsController.sessionId = null
    AgentsController.lastSessionId = null
    AgentsController.loadingSession = mode == 1 && !keepHistory
    AgentsController.browseAfterInit = mode == 2
    if (mode == 1) {
        AgentsController.lastSessionId = agentPrefs().getString(
                "lastSessionId:" + agent.id, null)
        AgentsController.lastSessionCwd = agentPrefs().getString(
                "lastSessionCwd:" + agent.id, AgentsController.cwd)
                ?: AgentsController.cwd
        AgentsController.sessionTitle = agentPrefs().getString(
                "lastSessionTitle:" + agent.id, "") ?: ""
    }
    clearPendingPrompt()
    if (mode != 1) AgentsController.sessionTitle = ""
    AgentsController.modes = null
    AgentsController.models = null
    AgentsController.configOptions = null
    AgentsController.availableCommands = null
    AgentsController.contextUsed = -1
    AgentsController.contextSize = -1
    AgentsController.contextCost = ""
    AgentsController.compactionActive = false
    AgentsController.contextEstimated = false
    AgentsController.contextBeforeCompaction = -1L
    AgentsController.activeAgent = agent
    AgentsController.emptyNewSession = mode == 3
    renderChat()
    updateSubtitle()
    refreshSelectorButtons()
    // Session baru langsung auto-start: selector mode/model/Think
    // terisi dan bisa dipilih sebelum prompt pertama.
    startAgent(agent)
}

internal fun AgentsController.updateSubtitle() {
    val active = AgentsController.activeAgent
    if (active != null) {
        chatSubtitle!!.text = ((if (AgentsController.sessionTitle.isNullOrEmpty())
                "This phone · " + AgentsController.cwd
                else active.name + " · " + AgentsController.cwd) + "  ⌄")
    }
}

internal fun AgentsController.startAgent(agent: AgentCatalog.Agent) {
    if (AgentsController.starting) return
    AgentsController.starting = true
    syncAgentService()
    val generation = ++AgentsController.agentGeneration
    AgentsController.stderrTail = ""
    updateSendButton()
    setStatus("Setting up " + agent.name + "…")
    Thread({
        try {
            val process = ProotLauncher.startProcess(activity,
                    AgentsController.cwd,
                    listOf("/bin/bash", "-lc", agent.acpCommand))
            if (generation != AgentsController.agentGeneration) {
                process.destroyForcibly()
                return@Thread
            }
            AgentsController.agentProcess = process
            val newClient = AcpClient(
                    process.inputStream,
                    process.outputStream,
                    this.AcpListener())
            AgentsController.client = newClient
            val errThread = Thread({
                readLines(process.errorStream) { line ->
                    val clean = AgentsController.stripAnsi(line)
                    newClient.noteStderr(clean)
                    synchronized(AgentsController::class.java) {
                        AgentsController.stderrTail =
                                AgentsController.stderrTail + "\n" + clean
                        if (AgentsController.stderrTail.length > 4000) {
                            AgentsController.stderrTail =
                                    AgentsController.stderrTail.substring(
                                            AgentsController.stderrTail.length - 4000)
                        }
                    }
                }
            })
            errThread.isDaemon = true
            errThread.start()
            ui.post {
                if (generation == AgentsController.agentGeneration
                        && AgentsController.client != null) {
                    initializeAgent(agent)
                }
            }
        } catch (e: Exception) {
            ui.post {
                if (generation != AgentsController.agentGeneration) {
                    return@post
                }
                failStart(agent,
                        "Failed to run " + agent.name + ": " +
                                e.message, false)
            }
        }
    }, "agent-start").start()
}

internal fun AgentsController.initializeAgent(agent: AgentCatalog.Agent) {
    val expected = AgentsController.client ?: return
    val params = Json.map(
            "protocolVersion", 1L,
            "clientCapabilities", Json.map(
                    "fs", Json.map("readTextFile", true, "writeTextFile", true),
                    "terminal", true,
                    "elicitation", Json.map(
                            "form", Json.map(), "url", Json.map()),
                    "auth", Json.map("terminal", true),
                    "session", Json.map("compaction", Json.map()),
                    "_meta", Json.map("terminal-auth", true)),
            "clientInfo", Json.map("name", "ATerminal", "version", "9.16"))
    expected.request("initialize", params, object : AcpClient.Callback {
        override fun onResult(result: Map<String, Any?>) {
            ui.post {
                if (AgentsController.client !== expected) return@post
                AgentsController.agentCapabilities =
                        Json.obj(result, "agentCapabilities")
                AgentsController.authMethods = Json.arr(result, "authMethods")
                if (AgentsController.browseAfterInit) {
                    AgentsController.browseAfterInit = false
                    AgentsController.starting = false
                    syncAgentService()
                    setStatus("")
                    updateSendButton()
                    val ready = AgentsController.browseReadyCallback
                    AgentsController.browseReadyCallback = null
                    if (ready != null) ready.run()
                    else showSessions()
                } else if (!AgentsController.lastSessionId.isNullOrEmpty()) {
                    resumeLastSession(agent, false)
                } else {
                    newSession(agent)
                }
            }
        }

        override fun onError(code: Int, message: String, data: Any?) {
            ui.post {
                if (AgentsController.client !== expected) return@post
                failStart(agent, agent.name +
                        " failed to initialize: " + message +
                        stderrSuffix(),
                        isAuthError(code, message, data))
            }
        }
    })
}

internal fun AgentsController.newSession(agent: AgentCatalog.Agent) {
    val expected = AgentsController.client ?: return
    setStatus("Creating session…")
    expected.request("session/new",
            Json.map("cwd", AgentsController.cwd, "mcpServers", Json.list()),
            object : AcpClient.Callback {
                override fun onResult(result: Map<String, Any?>) {
                    ui.post {
                        if (AgentsController.client !== expected) return@post
                        AgentsController.starting = false
                        syncAgentService()
                        applySessionResult(result)
                        setStatus(if (AgentsController.emptyNewSession)
                                "Ready · pick a model/mode, then send a message"
                                else "")
                        updateSendButton()
                        refreshSelectorButtons()
                        renderChat()
                        dispatchPendingPrompt()
                    }
                }

                override fun onError(code: Int, message: String, data: Any?) {
                    ui.post {
                        if (AgentsController.client !== expected) return@post
                        val auth = isAuthError(code, message, data)
                        failStart(agent, if (auth)
                                agent.name + " needs you to log in first. " +
                                        "Finish logging in, then send " +
                                        "your message again."
                                else "Failed to create session: " + message +
                                        stderrSuffix(), auth)
                        // Sheet login dari failStart saja yang
                        // tampil; terminal login TIDAK dibuka
                        // otomatis. User yang tap tombolnya.
                    }
                }
            })
}

internal fun AgentsController.isAuthError(code: Int, message: String?): Boolean {
    val lower = message?.lowercase(Locale.getDefault()) ?: ""
    return code == -32000 && (lower.contains("auth")
            || lower.contains("login") || lower.contains("sign in"))
            || lower.contains("auth_required")
            || lower.contains("authentication required")
}

internal fun AgentsController.isAuthError(code: Int, message: String?,
        data: Any?): Boolean {
    if (isAuthError(code, message)) return true
    val map = Json.obj(data) ?: return false
    val name = Json.str(map, "errorName", "") ?: ""
    return name.contains("auth") || name.contains("Auth")
}

/** Perintah login terminal dari authMethods (_meta terminal-auth /
 *  method type terminal), fallback katalog. Client tidak mengirim
 *  authenticate untuk method terminal. */
internal fun AgentsController.terminalLoginCommand(
        agent: AgentCatalog.Agent): String {
    // authMethods milik proses activeAgent yang terakhir
    // initialize; login agent lain dari daftar/detail tidak
    // boleh memakai perintah login agent itu.
    val methods = AgentsController.authMethods
    val active = AgentsController.activeAgent
    if (methods != null && active != null
            && active.id == agent.id) {
        for (item in methods) {
            val method = Json.obj(item) ?: continue
            val meta = Json.obj(method, "_meta")
            val terminalAuth = if (meta == null) null
                    else Json.obj(meta, "terminal-auth")
            if (terminalAuth != null) {
                val command = Json.str(terminalAuth, "command", "")
                if (!command.isNullOrEmpty()) {
                    return command + joinArgs(Json.arr(terminalAuth, "args"))
                }
            }
            if (Json.str(method, "type", "") == "terminal") {
                return agent.acpCommand + joinArgs(Json.arr(method, "args"))
            }
        }
    }
    return agent.loginCommand
}

internal fun AgentsController.joinArgs(args: List<Any?>?): String {
    if (args == null) return ""
    val out = StringBuilder()
    for (arg in args) {
        val value = arg.toString()
        out.append(' ')
        if (value.matches(Regex("[A-Za-z0-9_./:=@-]+"))) {
            out.append(value)
        } else {
            out.append('\'').append(value.replace("'", "'\\''"))
                    .append('\'')
        }
    }
    return out.toString()
}

/** Satu-satunya jalur membuka terminal login, dan hanya dari
 *  tap user. Guard anti dobel: tap beruntun / sheet lama yang
 *  masih tampil tidak membuka session terminal kedua. */
internal fun AgentsController.openAgentLogin(agent: AgentCatalog.Agent) {
    val now = System.currentTimeMillis()
    if (now - lastLoginOpenAt < 3000) return
    val command = terminalLoginCommand(agent)
    if (command.isEmpty()) return
    // Flag kepulangan + guard hanya dipasang bila terminal
    // benar-benar terbuka; gagal buka (rootfs belum ada /
    // proot gagal start) tidak boleh memunculkan sheet
    // "Back from login" padahal user tidak pernah pergi.
    if (!activity.openTerminalWithCommand(
            agent.name + " login", command)) {
        return
    }
    lastLoginOpenAt = now
    AgentsController.pendingLoginAgentId = agent.id
    val pending = AgentsController.pendingPrompt
    val active = AgentsController.activeAgent
    if (pending != null && active != null
            && active.id == agent.id) {
        stashLoginRetry(agent, pending,
                AgentsController.pendingAttachmentName,
                AgentsController.pendingAttachmentMime,
                AgentsController.pendingAttachmentBase64,
                AgentsController.pendingAttachmentText)
    }
}

internal fun AgentsController.showLoginSheet(agent: AgentCatalog.Agent,
        message: String) {
    // chatVisible tetap true saat user di tab Terminal login;
    // sheet auth async tidak boleh nongol di atas terminal.
    if (!chatVisible || !agentsScreenVisible) return
    val sheet = BottomSheet(activity, 0.6f)
    val box = sheet.scrollContent(16)
    box.addView(text(agent.name + " needs you to log in", 18f,
            color(R.color.text_primary), "sansm"))
    val body = text(message, 14f, color(R.color.text_muted), "sans")
    body.setPadding(0, dp(8f), 0, dp(10f))
    box.addView(body)
    val login = primaryButton("Log in in terminal")
    login.setOnClickListener {
        login.isEnabled = false
        sheet.dismiss()
        openAgentLogin(agent)
    }
    box.addView(login, buttonParams(dp(8f)))
    val close = secondaryButton("Close")
    close.setOnClickListener { sheet.dismiss() }
    box.addView(close, buttonParams(dp(8f)))
    sheet.show()
}

internal fun AgentsController.stderrSuffix(): String {
    val tail: String
    synchronized(AgentsController::class.java) {
        tail = AgentsController.stderrTail.trim()
    }
    return if (tail.isEmpty()) "" else "\n\n" + tail
}

internal fun AgentsController.applySessionResult(result: Map<String, Any?>) {
    AgentsController.sessionId =
            Json.str(result, "sessionId", AgentsController.sessionId)
    val id = AgentsController.sessionId
    if (!id.isNullOrEmpty()) {
        AgentsController.entriesSessionId = id
        AgentsController.loadingSession = false
        AgentsController.lastSessionId = id
        AgentsController.lastSessionCwd = AgentsController.cwd
        if (!AgentsController.emptyNewSession) saveLastSession()
    }
    val newModes = Json.obj(result, "modes")
    if (newModes != null) AgentsController.modes = newModes
    val newModels = Json.obj(result, "models")
    if (newModels != null) AgentsController.models = newModels
    val options = Json.arr(result, "configOptions")
    if (options != null) AgentsController.configOptions = options
    refreshSelectorButtons()
}

internal fun AgentsController.canResumeSession(): Boolean {
    return sessionCap("resume")
}

internal fun AgentsController.canLoadSession(): Boolean {
    val capabilities = AgentsController.agentCapabilities ?: return false
    val load = capabilities["loadSession"]
    return load == true || sessionCap("load")
}

internal fun AgentsController.resumeLastSession(agent: AgentCatalog.Agent,
        retried: Boolean) {
    val id = AgentsController.lastSessionId
    val storedCwd = AgentsController.lastSessionCwd
    val resumeCwd = if (storedCwd.isNullOrEmpty())
            AgentsController.cwd else storedCwd
    var resume = canResumeSession() && hasLocalHistory(id)
    if (!resume && !canLoadSession()) {
        if (canResumeSession()) resume = true
        else {
            AgentsController.lastSessionId = null
            AgentsController.loadingSession = false
            newSession(agent)
            return
        }
    }
    setStatus(if (resume) "Resuming session…"
            else "Loading session history…")
    if (!resume && !retried) {
        AgentsController.entries.clear()
        AgentsController.toolEntries.clear()
        AgentsController.entriesSessionId = null
        AgentsController.loadingSession = true
        AgentsController.replaySessionId = id
        renderChat()
        AgentsController.replayingSession = true
    }
    AgentsController.client!!.request(
            if (resume) "session/resume" else "session/load",
            Json.map("sessionId", id, "cwd", resumeCwd,
                    "mcpServers", Json.list()),
            object : AcpClient.Callback {
                override fun onResult(result: Map<String, Any?>) {
                    ui.post {
                        AgentsController.replayingSession = false
                        AgentsController.replaySessionId = null
                        AgentsController.starting = false
                        syncAgentService()
                        AgentsController.sessionId = id
                        AgentsController.cwd = resumeCwd
                        applySessionResult(result)
                        setStatus("")
                        updateSendButton()
                        updateSubtitle()
                        renderChat()
                        dispatchPendingPrompt()
                    }
                }

                override fun onError(code: Int, message: String,
                        data: Any?) {
                    ui.post {
                        AgentsController.replayingSession = false
                        AgentsController.replaySessionId = null
                        val dataMap = Json.obj(data)
                        val directory = if (dataMap == null) ""
                                else Json.str(dataMap, "directory", "") ?: ""
                        if (!retried && directory.isNotEmpty()
                                && directory != resumeCwd) {
                            AgentsController.lastSessionCwd = directory
                            resumeLastSession(agent, true)
                            return@post
                        }
                        if (isAuthError(code, message, data)) {
                            failStart(agent, agent.name +
                                    " needs you to log in first. Finish " +
                                    "logging in, then send your message again.",
                                    true)
                            return@post
                        }
                        AgentsController.lastSessionId = null
                        AgentsController.sessionId = null
                        newSession(agent)
                    }
                }
            })
}

internal fun AgentsController.clearPendingPrompt() {
    AgentsController.pendingPrompt = null
    AgentsController.pendingAttachmentName = null
    AgentsController.pendingAttachmentMime = null
    AgentsController.pendingAttachmentBase64 = null
    AgentsController.pendingAttachmentText = null
}
