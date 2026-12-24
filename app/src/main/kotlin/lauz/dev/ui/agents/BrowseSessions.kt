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

// ---------- browse sessions ----------

internal class SessionInfo {
    var id = ""
    var title = ""
    var cwd = ""
    var updatedAt = ""
}

internal fun AgentsController.sessionCap(name: String): Boolean {
    val capabilities = AgentsController.agentCapabilities ?: return false
    val caps = Json.obj(capabilities, "sessionCapabilities")
    return caps != null && caps[name] != null
}

internal fun AgentsController.showSessions() {
    val sheet = BottomSheet(activity, 0.92f)
    val box = LinearLayout(activity)
    box.orientation = LinearLayout.VERTICAL
    box.setPadding(dp(18), dp(6), dp(18), dp(12))
    sheet.content().addView(box, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT))

    val titleRow = LinearLayout(activity)
    titleRow.orientation = LinearLayout.HORIZONTAL
    titleRow.gravity = Gravity.CENTER_VERTICAL
    titleRow.addView(text("Browse sessions", 21,
            color(R.color.text_primary), "sansm"),
        LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    val close = text("✕", 16, color(R.color.text_muted), "sans")
    close.gravity = Gravity.CENTER
    close.setBackgroundResource(R.drawable.bg_icon_circle)
    close.setOnClickListener { sheet.dismiss() }
    titleRow.addView(close, LinearLayout.LayoutParams(dp(40), dp(40)))
    box.addView(titleRow)

    val activeAgent = AgentsController.activeAgent
    val subtitle = text(if (activeAgent == null) ""
            else activeAgent.name + " · all workspaces",
        13.5f, color(R.color.text_muted), "sans")
    subtitle.setPadding(0, dp(4), 0, 0)
    box.addView(subtitle)

    val newSession = primaryButton("＋  New session")
    newSession.setOnClickListener {
        sheet.dismiss()
        restartChat()
    }
    box.addView(newSession, buttonParams(dp(16)))

    val search = input("Search title or folder…")
    setSearchIcon(search)
    search.background = glass(AgentsController.GLASS_DEEP,
        AgentsController.GLASS_BORDER, 14f)
    val searchParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
    searchParams.topMargin = dp(8)
    box.addView(search, searchParams)

    val scroll = ScrollView(activity)
    scroll.isVerticalScrollBarEnabled = false
    val list = LinearLayout(activity)
    list.orientation = LinearLayout.VERTICAL
    list.setPadding(0, dp(6), 0, dp(8))
    scroll.addView(list)
    val scrollParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
    scrollParams.topMargin = dp(8)
    box.addView(scroll, scrollParams)
    sheet.registerScrollable(scroll)
    sheet.show()

    val sessions = ArrayList<SessionInfo>()
    val render = arrayOfNulls<Runnable>(1)
    render[0] = Runnable {
        renderSessionRows(sheet, list, sessions,
            search.text.toString().trim().lowercase(Locale.ROOT),
            render[0]!!)
    }
    search.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int,
                                       b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int,
                                   b: Int, c: Int) { render[0]?.run() }
        override fun afterTextChanged(s: Editable?) {}
    })

    val populate = Runnable {
        populateSessions(sheet, list, subtitle, sessions, render)
    }
    val client = AgentsController.client
    if (client == null || client.isClosed() || AgentsController.starting
            || AgentsController.agentCapabilities == null) {
        if (activeAgent == null) {
            sessionListMessage(list, "Pick an agent first.")
            return
        }
        sessionListMessage(list, "Setting up " + activeAgent.name + "…")
        AgentsController.browseAfterInit = true
        AgentsController.browseReadyCallback = populate
        if (!AgentsController.starting) {
            if (client != null && client.isClosed()) {
                stopAgentProcess()
            }
            val currentSessionId = AgentsController.sessionId
            if (!AgentsController.emptyNewSession
                    && currentSessionId != null
                    && currentSessionId.isNotEmpty()) {
                AgentsController.lastSessionId = currentSessionId
                AgentsController.lastSessionCwd = AgentsController.cwd
            }
            AgentsController.emptyNewSession = false
            AgentsController.sessionId = null
            startAgent(activeAgent)
        }
        return
    }
    populate.run()
}

internal fun AgentsController.populateSessions(sheet: BottomSheet,
        list: LinearLayout, subtitle: TextView,
        sessions: MutableList<SessionInfo>,
        render: Array<Runnable?>) {
    val activeAgent = AgentsController.activeAgent
    if (!sessionCap("list")) {
        sessionListMessage(list, (if (activeAgent == null) "This agent"
                else activeAgent.name) +
                " doesn't provide a session list over ACP, " +
                "so old sessions can't be continued from here. " +
                "You can still start a new session.")
        return
    }
    sessionListMessage(list, "Fetching session list…")
    fetchSessions(null, sessions, 0, false, Runnable {
        val agentNow = AgentsController.activeAgent
        subtitle.text = (if (agentNow == null) ""
                else agentNow.name + " · ") + sessions.size +
                " sessions · all workspaces"
        render[0]?.run()
    }, Consumer { message ->
        sessionListMessage(list,
            "Failed to fetch session list: " + message)
    })
}

internal fun AgentsController.sessionListMessage(list: LinearLayout,
        message: String) {
    list.removeAllViews()
    val view = text(message, 14, color(R.color.text_muted), "sans")
    view.setLineSpacing(0f, 1.4f)
    view.setPadding(dp(6), dp(18), dp(6), dp(18))
    list.addView(view)
}

/** Tanpa filter cwd dulu; agent menolak -> fallback cwd sekarang. */
internal fun AgentsController.fetchSessions(cursor: String?,
        sessions: MutableList<SessionInfo>, pages: Int,
        cwdFallback: Boolean, done: Runnable,
        failed: Consumer<String>) {
    val self = this
    val params = Json.map()
    if (cwdFallback) params["cwd"] = AgentsController.cwd
    if (cursor != null && cursor.isNotEmpty()) params["cursor"] = cursor
    AgentsController.client!!.request("session/list", params,
        object : AcpClient.Callback {
            override fun onResult(result: Map<String, Any?>) {
                self.ui.post {
                    val items = Json.arr(result, "sessions")
                    if (items != null) {
                        for (item in items) {
                            val session = Json.obj(item) ?: continue
                            val meta = Json.obj(session, "_meta")
                            if (meta != null && meta.containsKey(
                                    "opencode/child-session")) {
                                continue
                            }
                            val info = SessionInfo()
                            info.id = Json.str(session, "sessionId", "") ?: ""
                            if (info.id.isEmpty()) continue
                            var duplicate = false
                            for (existing in sessions) {
                                if (existing.id == info.id) {
                                    duplicate = true
                                    break
                                }
                            }
                            if (duplicate) continue
                            info.title = Json.str(session, "title", "") ?: ""
                            info.cwd = Json.str(session, "cwd", "") ?: ""
                            info.updatedAt =
                                Json.str(session, "updatedAt", "") ?: ""
                            sessions.add(info)
                        }
                    }
                    val next = Json.str(result, "nextCursor", "") ?: ""
                    if (next.isNotEmpty() && pages < 30
                            && sessions.size < 1000) {
                        self.fetchSessions(next, sessions, pages + 1,
                            cwdFallback, done, failed)
                    } else {
                        done.run()
                    }
                }
            }

            override fun onError(code: Int, message: String,
                                 data: Any?) {
                self.ui.post {
                    if (!cwdFallback && pages == 0) {
                        self.fetchSessions(null, sessions, 0, true,
                            done, failed)
                    } else if (sessions.isEmpty()) {
                        failed.accept(message)
                    } else {
                        done.run()
                    }
                }
            }
        })
}

internal fun AgentsController.renderSessionRows(sheet: BottomSheet,
        list: LinearLayout, sessions: MutableList<SessionInfo>,
        query: String, rerender: Runnable) {
    list.removeAllViews()
    var shown = 0
    for (info in sessions) {
        val haystack = (info.title + " " + info.cwd + " " + info.id)
            .lowercase(Locale.ROOT)
        if (query.isNotEmpty() && !haystack.contains(query)) continue
        if (shown > 0) list.addView(listDivider())
        shown++
        val active = info.id == AgentsController.sessionId
        val row = LinearLayout(activity)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(12), dp(7), dp(4), dp(7))
        row.minimumHeight = dp(48)
        row.background = glassRipple(active)
        val texts = LinearLayout(activity)
        texts.orientation = LinearLayout.VERTICAL
        val title = if (info.title.isEmpty())
            "Session " + shortSessionId(info.id) else info.title
        val titleView = text(title, 14.5f,
            color(R.color.text_primary), "sansm")
        titleView.maxLines = 1
        titleView.ellipsize = TextUtils.TruncateAt.END
        texts.addView(titleView)
        val meta = StringBuilder()
        if (info.cwd.isNotEmpty()) meta.append(info.cwd)
        val relative = relativeTime(info.updatedAt)
        if (relative.isNotEmpty()) {
            if (meta.isNotEmpty()) meta.append("  ·  ")
            meta.append(relative)
        }
        if (meta.isNotEmpty()) {
            val metaView = text(meta.toString(), 12,
                color(R.color.text_faint), "sans")
            metaView.maxLines = 1
            metaView.ellipsize = TextUtils.TruncateAt.MIDDLE
            metaView.setPadding(0, dp(1), 0, 0)
            texts.addView(metaView)
        }
        row.addView(texts, LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (active) {
            val badge = text("Active", 11.5f,
                color(R.color.accent_2), "sansm")
            badge.setBackgroundResource(R.drawable.bg_badge_created)
            badge.setPadding(dp(9), dp(3), dp(9), dp(3))
            val badgeParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT)
            badgeParams.leftMargin = dp(8)
            row.addView(badge, badgeParams)
        }
        val menu = text("⋮", 18, color(R.color.text_muted), "sans")
        menu.gravity = Gravity.CENTER
        menu.setOnClickListener {
            showSessionActions(sheet, info, sessions, rerender)
        }
        row.addView(menu, LinearLayout.LayoutParams(dp(40), dp(44)))
        row.setOnClickListener {
            if (active) {
                sheet.dismiss()
                return@setOnClickListener
            }
            if (AgentsController.busy) {
                activity.showSnackbar("The agent is working; " +
                        "cancel first before switching sessions")
                return@setOnClickListener
            }
            sheet.dismiss()
            loadSession(info.id,
                if (info.cwd.isEmpty()) AgentsController.cwd else info.cwd,
                false, info.title)
        }
        row.setOnLongClickListener {
            showSessionActions(sheet, info, sessions, rerender)
            true
        }
        val rowParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        rowParams.bottomMargin = dp(8)
        list.addView(row, rowParams)
    }
    if (shown == 0) {
        sessionListMessage(list, if (sessions.isEmpty())
            "No saved sessions for this agent yet."
            else "No sessions match your search.")
    }
}

internal fun AgentsController.shortSessionId(id: String): String {
    return if (id.length <= 12) id else id.substring(0, 12) + "…"
}

internal fun AgentsController.relativeTime(updatedAt: String?): String {
    if (updatedAt.isNullOrEmpty()) return ""
    var epochMs = -1L
    try {
        epochMs = Instant.parse(updatedAt).toEpochMilli()
    } catch (ignored: Exception) {
        try {
            epochMs = OffsetDateTime.parse(updatedAt)
                .toInstant().toEpochMilli()
        } catch (ignored2: Exception) {
            try {
                val value = updatedAt.trim().toLong()
                epochMs = if (value < 100000000000L) value * 1000 else value
            } catch (ignored3: Exception) {
            }
        }
    }
    if (epochMs <= 0) return updatedAt
    val diff = System.currentTimeMillis() - epochMs
    if (diff < 60000) return "just now"
    if (diff < 3600000) return (diff / 60000).toString() + "m ago"
    if (diff < 86400000) return (diff / 3600000).toString() + "h ago"
    if (diff < 7L * 86400000) return (diff / 86400000).toString() + "d ago"
    return SimpleDateFormat("d MMM yyyy", Locale("en", "US"))
        .format(Date(epochMs))
}
