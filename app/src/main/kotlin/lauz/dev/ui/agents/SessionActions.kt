package lauz.dev.ui.agents

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Date
import java.util.Locale
import java.util.function.Consumer
import lauz.dev.R
import lauz.dev.core.json.Json
import lauz.dev.data.acp.AcpClient
import lauz.dev.data.rootfs.RootfsInstaller
import lauz.dev.ui.MainActivity
import lauz.dev.ui.common.BottomSheet
import lauz.dev.ui.showSnackbar

internal fun AgentsController.showSessionActions(browseSheet: BottomSheet,
        info: SessionInfo, sessions: MutableList<SessionInfo>,
        rerender: Runnable) {
    val sheet = BottomSheet(activity, 0.55f)
    val box = sheet.scrollContent(16)
    val title = text(if (info.title.isEmpty())
            "Session " + shortSessionId(info.id) else info.title,
        18, color(R.color.text_primary), "sansm")
    title.maxLines = 2
    title.ellipsize = TextUtils.TruncateAt.END
    box.addView(title)
    if (info.cwd.isNotEmpty()) {
        val meta = text(info.cwd, 12.5f, color(R.color.text_faint), "sans")
        meta.setPadding(0, dp(4), 0, dp(8))
        box.addView(meta)
    }
    addMenuRow(box, "Continue this session") {
        sheet.dismiss()
        if (info.id == AgentsController.sessionId) {
            browseSheet.dismiss()
            return@addMenuRow
        }
        if (AgentsController.busy) {
            activity.showSnackbar("The agent is working; " +
                    "cancel first before switching sessions")
            return@addMenuRow
        }
        browseSheet.dismiss()
        loadSession(info.id,
            if (info.cwd.isEmpty()) AgentsController.cwd else info.cwd,
            false, info.title)
    }
    if (sessionCap("fork")) {
        addMenuRow(box, "Fork from here") {
            sheet.dismiss()
            if (AgentsController.busy) {
                activity.showSnackbar("The agent is working; " +
                        "cancel first before forking")
                return@addMenuRow
            }
            browseSheet.dismiss()
            forkSession(info, false)
        }
    }
    if (sessionCap("delete")) {
        addMenuRow(box, "Delete session") {
            sheet.dismiss()
            showConfirm("Delete session?",
                "Session \"" + (if (info.title.isEmpty())
                        shortSessionId(info.id) else info.title) +
                        "\" will be permanently deleted from the agent. " +
                        "Workspace files won't be deleted.",
                Runnable { deleteSession(info, sessions, rerender) })
        }
    }
    addMenuRow(box, "Copy ID") {
        val clipboard = activity
            .getSystemService(Context.CLIPBOARD_SERVICE)
                as ClipboardManager?
        clipboard?.setPrimaryClip(
            ClipData.newPlainText("sessionId", info.id))
        activity.showSnackbar("Session ID copied")
        sheet.dismiss()
    }
    sheet.show()
}

internal fun AgentsController.forkSession(info: SessionInfo,
        retried: Boolean) {
    val self = this
    val forkCwd = if (info.cwd.isEmpty()) AgentsController.cwd else info.cwd
    setStatus("Forking session…")
    AgentsController.client!!.request("session/fork",
        Json.map("sessionId", info.id, "cwd", forkCwd,
            "mcpServers", Json.list()),
        object : AcpClient.Callback {
            override fun onResult(result: Map<String, Any?>) {
                self.ui.post {
                    val newId = Json.str(result, "sessionId", "") ?: ""
                    self.setStatus("")
                    if (newId.isEmpty()) {
                        self.activity.showSnackbar(
                            "Fork failed: the agent didn't " +
                                    "return a new session")
                        return@post
                    }
                    self.activity.showSnackbar("Session forked")
                    self.loadSession(newId, forkCwd, false,
                        if (info.title.isEmpty()) ""
                        else info.title + " (fork)")
                }
            }

            override fun onError(code: Int, message: String,
                                 data: Any?) {
                self.ui.post {
                    val dataMap = Json.obj(data)
                    val directory = if (dataMap == null) ""
                        else Json.str(dataMap, "directory", "") ?: ""
                    if (!retried && directory.isNotEmpty()
                            && directory != forkCwd) {
                        val retry = SessionInfo()
                        retry.id = info.id
                        retry.title = info.title
                        retry.cwd = directory
                        self.forkSession(retry, true)
                        return@post
                    }
                    self.setStatus("")
                    self.addSystemEntry("Fork failed: " + message)
                    self.renderChat()
                }
            }
        })
}

internal fun AgentsController.deleteSession(info: SessionInfo,
        sessions: MutableList<SessionInfo>, rerender: Runnable) {
    val self = this
    AgentsController.client!!.request("session/delete",
        Json.map("sessionId", info.id),
        object : AcpClient.Callback {
            override fun onResult(result: Map<String, Any?>) {
                self.ui.post {
                    sessions.remove(info)
                    rerender.run()
                    self.activity.showSnackbar("Session deleted")
                    val activeAgent = AgentsController.activeAgent
                    if (activeAgent != null && info.id ==
                            self.agentPrefs().getString(
                                "lastSessionId:" + activeAgent.id, "")) {
                        self.clearStoredSession(activeAgent.id)
                    }
                    if (info.id == AgentsController.sessionId) {
                        AgentsController.sessionId = null
                        AgentsController.lastSessionId = null
                        AgentsController.sessionTitle = ""
                        AgentsController.entries.clear()
                        AgentsController.toolEntries.clear()
                        AgentsController.contextUsed = -1
                        AgentsController.contextSize = -1
                        AgentsController.contextCost = ""
                        AgentsController.compactionActive = false
                        AgentsController.contextEstimated = false
                        AgentsController.contextBeforeCompaction = -1L
                        self.addSystemEntry(
                            "The active session was deleted. " +
                                    "Start a new session or pick " +
                                    "another session from Browse " +
                                    "sessions.")
                        self.renderChat()
                    }
                }
            }

            override fun onError(code: Int, message: String,
                                 data: Any?) {
                self.ui.post {
                    self.activity.showSnackbar(
                        "Failed to delete session: " + message)
                }
            }
        })
}

internal fun AgentsController.loadSession(id: String?, loadCwd: String,
        retried: Boolean) {
    loadSession(id, loadCwd, retried, "")
}

internal fun AgentsController.loadSession(id: String?, loadCwd: String,
        retried: Boolean, knownTitle: String?) {
    val client = AgentsController.client
    if (client == null || id.isNullOrEmpty()) return
    if (!retried) discardEmptyNewSession()
    val self = this
    val expected = client
    AgentsController.replaySessionId = id
    AgentsController.loadingSession = true
    forceScrollBottom = true
    stickToBottom = true
    if (retried) {
        AgentsController.entries.clear()
        AgentsController.toolEntries.clear()
    }
    if (!retried) {
        AgentsController.entries.clear()
        AgentsController.toolEntries.clear()
        AgentsController.entriesSessionId = null
        AgentsController.sessionTitle = knownTitle ?: ""
        AgentsController.contextUsed = -1
        AgentsController.contextSize = -1
        AgentsController.contextCost = ""
        AgentsController.compactionActive = false
        AgentsController.contextEstimated = false
        AgentsController.contextBeforeCompaction = -1L
        renderChat()
    }
    AgentsController.replayingSession = true
    setStatus("Loading session…")
    expected.request("session/load",
        Json.map("sessionId", id, "cwd", loadCwd,
            "mcpServers", Json.list()),
        object : AcpClient.Callback {
            override fun onResult(result: Map<String, Any?>) {
                self.ui.post {
                    if (AgentsController.client !== expected) return@post
                    AgentsController.replayingSession = false
                    AgentsController.replaySessionId = null
                    AgentsController.sessionId = id
                    AgentsController.cwd = loadCwd
                    val activeAgent = AgentsController.activeAgent
                    if (activeAgent != null) {
                        self.activity.getSharedPreferences("agents", 0)
                            .edit()
                            .putString("cwd:" + activeAgent.id, loadCwd)
                            .apply()
                    }
                    self.applySessionResult(result)
                    self.setStatus("")
                    self.updateSubtitle()
                    self.forceScrollBottom = true
                    self.renderChat()
                    self.dispatchPendingPrompt()
                }
            }

            override fun onError(code: Int, message: String,
                                 data: Any?) {
                self.ui.post {
                    if (AgentsController.client !== expected) return@post
                    val dataMap = Json.obj(data)
                    val directory = if (dataMap == null) ""
                        else Json.str(dataMap, "directory", "") ?: ""
                    if (!retried && directory.isNotEmpty()
                            && directory != loadCwd) {
                        self.loadSession(id, directory, true, knownTitle)
                        return@post
                    }
                    AgentsController.replayingSession = false
                    AgentsController.replaySessionId = null
                    AgentsController.loadingSession = false
                    self.setStatus("")
                    self.addSystemEntry("Failed to load session: " + message)
                    self.renderChat()
                }
            }
        })
}

internal fun AgentsController.showWorkspacePicker() {
    val dialog = BottomSheet(activity, 0.78f)
    val box = dialog.scrollContent(16)
    box.addView(text("Workspace", 18, color(R.color.text_primary), "sansm"))
    val hint = text("The folder inside Ubuntu where the agent works.",
        13, color(R.color.text_muted), "sans")
    hint.setPadding(0, dp(4), 0, dp(12))
    box.addView(hint)
    val field = input("/root/project")
    field.setText(AgentsController.cwd)
    box.addView(field)
    val scroll = ScrollView(activity)
    val list = LinearLayout(activity)
    list.orientation = LinearLayout.VERTICAL
    scroll.addView(list)
    val scrollParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(220))
    scrollParams.topMargin = dp(10)
    box.addView(scroll, scrollParams)
    dialog.registerScrollable(scroll)
    fillWorkspaceDirs(list, field, "/root")
    val save = primaryButton("Use this folder")
    save.setOnClickListener {
        val path = field.text.toString().trim()
        if (!path.startsWith("/")) {
            activity.showSnackbar("Path must start with /")
            return@setOnClickListener
        }
        dialog.dismiss()
        AgentsController.cwd = path
        val activeAgent = AgentsController.activeAgent
        if (activeAgent != null) {
            activity.getSharedPreferences("agents", 0).edit()
                .putString("cwd:" + activeAgent.id, AgentsController.cwd)
                .apply()
        }
        updateSubtitle()
        restartChat()
    }
    box.addView(save, buttonParams(dp(14)))
    dialog.show()
}

internal fun AgentsController.fillWorkspaceDirs(list: LinearLayout,
        input: EditText, guestDir: String) {
    list.removeAllViews()
    val current = text(guestDir, 12.5f, color(R.color.accent_2), "mono")
    current.setPadding(dp(10), dp(8), dp(10), dp(8))
    list.addView(current)
    val rootfs = RootfsInstaller.rootfsDir(activity)
    val dir = File(rootfs, guestDir.substring(1))
    val children = dir.listFiles()
    val names = ArrayList<String>()
    if (children != null) {
        for (child in children) {
            if (child.isDirectory && !child.name.startsWith(".")) {
                names.add(child.name)
            }
        }
    }
    names.sortWith(String.CASE_INSENSITIVE_ORDER)
    if (guestDir != "/") {
        addMenuRow(list, "↑ ..") {
            val parent = guestDir.substring(0, guestDir.lastIndexOf('/'))
            fillWorkspaceDirs(list, input,
                if (parent.isEmpty()) "/" else parent)
        }
    }
    for (name in names) {
        val childPath = (if (guestDir == "/") "" else guestDir) + "/" + name
        addMenuRow(list, R.drawable.ic_folder, name) {
            input.setText(childPath)
            fillWorkspaceDirs(list, input, childPath)
        }
    }
}
