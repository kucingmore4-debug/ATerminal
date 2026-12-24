package lauz.dev.ui.agents

import android.graphics.drawable.LayerDrawable
import android.view.View
import java.util.Locale
import lauz.dev.R
import lauz.dev.core.json.Json
import lauz.dev.data.acp.AcpClient

// ---------- ACP listener ----------

/** Batch chunk streaming dari thread reader: chunk beruntun
 *  yang tiba sebelum runnable UI jalan digabung jadi satu
 *  appendChunk, bukan satu pesan Handler per token. Batch
 *  disegel oleh update non-chunk supaya urutan terhadap
 *  tool/plan tidak tertukar. */
private class ChunkBatch(
    val kind: String,
    val updateSession: String,
    val replaying: Boolean
) {
    val text = StringBuilder()
}

private val chunkLock = Any()
private var pendingChunk: ChunkBatch? = null

internal fun AgentsController.AcpListener(): AcpClient.Listener {
    val controller = this
    return object : AcpClient.Listener {
        override fun onNotification(
            method: String, params: Map<String, Any?>
        ) {
            if (method != "session/update") return
            val update = Json.obj(params, "update") ?: return
            val updateSession = Json.str(params, "sessionId", "") ?: ""
            if (updateSession.isNotEmpty()
                    && AgentsController.sessionId != null
                    && updateSession != AgentsController.sessionId
                    && updateSession != AgentsController.replaySessionId) {
                return
            }
            val kind = Json.str(update, "sessionUpdate", "") ?: ""
            val chunkKind = when (kind) {
                "agent_message_chunk" -> "agent"
                "agent_thought_chunk" -> "thought"
                "user_message_chunk" -> "user"
                else -> null
            }
            val chunkText = if (chunkKind != null &&
                Json.obj(update, "_meta") == null) {
                controller.contentText(Json.obj(update, "content"))
            } else {
                ""
            }
            if (chunkKind != null && chunkText.isNotEmpty()) {
                var batchToPost: ChunkBatch? = null
                synchronized(chunkLock) {
                    var batch = pendingChunk
                    if (batch == null || batch.kind != chunkKind) {
                        batch = ChunkBatch(chunkKind, updateSession,
                            AgentsController.replayingSession)
                        pendingChunk = batch
                        batchToPost = batch
                    }
                    batch.text.append(chunkText)
                }
                val batch = batchToPost
                if (batch != null) {
                    controller.ui.post {
                        synchronized(chunkLock) {
                            if (pendingChunk === batch) {
                                pendingChunk = null
                            }
                        }
                        // Sesi berganti sebelum batch jalan:
                        // jangan tempel teks ke sesi lain. Chunk
                        // user hanya untuk replay session/load.
                        val sessionMatches =
                            batch.updateSession.isEmpty() ||
                                batch.updateSession ==
                                    AgentsController.sessionId ||
                                batch.updateSession ==
                                    AgentsController.replaySessionId
                        if (sessionMatches &&
                            (batch.kind != "user" || batch.replaying)) {
                            controller.appendChunk(batch.kind,
                                batch.text.toString())
                        }
                    }
                }
                return
            }
            synchronized(chunkLock) { pendingChunk = null }
            controller.ui.post { controller.handleUpdate(update) }
        }

        override fun onRequest(
            method: String, params: Map<String, Any?>
        ): Any? {
            return when (method) {
                "session/request_permission" ->
                    controller.handlePermission(params)
                "elicitation/create" ->
                    controller.handleElicitation(params)
                "fs/read_text_file" -> controller.readGuestFile(params)
                "fs/write_text_file" -> {
                    controller.writeGuestFile(params)
                    Json.map()
                }
                "terminal/create" ->
                    controller.createGuestTerminal(params)
                "terminal/output" ->
                    controller.guestTerminalOutput(params)
                "terminal/wait_for_exit" ->
                    controller.waitGuestTerminal(params)
                "terminal/kill" -> {
                    controller.killGuestTerminal(params)
                    Json.map()
                }
                "terminal/release" -> {
                    controller.releaseGuestTerminal(params)
                    Json.map()
                }
                else -> throw AcpClient.AcpError(-32601,
                    "Method not supported by this client: " + method)
            }
        }

        override fun onClosed(reason: String) {
            synchronized(chunkLock) { pendingChunk = null }
            controller.ui.post {
                if (AgentsController.busy || AgentsController.starting) {
                    controller.addSystemEntry(
                        reason + controller.stderrSuffix())
                }
                AgentsController.busy = false
                AgentsController.starting = false
                controller.updateSendButton()
                controller.setStatus("")
                controller.renderChat()
            }
        }
    }
}

internal fun AgentsController.handleUpdate(update: Map<String, Any?>) {
    val kind = Json.str(update, "sessionUpdate", "") ?: ""
    val meta = Json.obj(update, "_meta")
    if (meta != null) {
        val retry = meta["opencode/retry"]
        if (retry is Map<*, *>) {
            val retryMap = Json.obj(retry)
            val error = Json.obj(retryMap, "error")
            setStatus("Retry " + Json.num(retryMap, "attempt", 1L) +
                    if (error == null) ""
                    else " · " + (Json.str(error, "message", "") ?: ""))
        } else if (meta.containsKey("opencode/retry")
                && AgentsController.busy) {
            val active = AgentsController.activeAgent
            setStatus(if (active == null) ""
                    else active.name + " is working…")
        }
        val compaction = Json.obj(meta, "opencode/compaction")
        if (compaction != null) {
            showCompaction(Json.str(compaction, "status", "") ?: "",
                Json.str(compaction, "error", "") ?: "")
        }
    }
    when (kind) {
        "agent_message_chunk" ->
            appendChunk("agent", contentText(Json.obj(update, "content")))
        "agent_thought_chunk" ->
            appendChunk("thought", contentText(Json.obj(update, "content")))
        "user_message_chunk" -> {
            // Replay session/load membawa prompt user lama; saat
            // prompt live bubble user sudah ditambah lokal.
            if (AgentsController.replayingSession) {
                appendChunk("user",
                    contentText(Json.obj(update, "content")))
            }
        }
        "tool_call", "tool_call_update" -> upsertTool(update)
        "plan" -> {
            var existing: AgentsController.Entry? = null
            for (i in AgentsController.entries.indices.reversed()) {
                if (AgentsController.entries[i].kind == "plan") {
                    existing = AgentsController.entries[i]
                    break
                }
            }
            val plan: AgentsController.Entry
            if (existing == null) {
                finishOpenThought()
                flushLastEntryStream()
                plan = AgentsController.Entry("plan")
                AgentsController.entries.add(plan)
            } else {
                plan = existing
            }
            val sb = StringBuilder()
            val planEntries = Json.arr(update, "entries")
            if (planEntries != null) {
                for (item in planEntries) {
                    val planEntry = Json.obj(item) ?: continue
                    val status = Json.str(planEntry, "status", "") ?: ""
                    sb.append(when (status) {
                                "completed" -> "✓ "
                                "in_progress" -> "◐ "
                                else -> "○ "
                            })
                            .append(Json.str(planEntry, "content", "") ?: "")
                            .append('\n')
                }
            }
            val planText = sb.toString().trim()
            if (planText != plan.text) {
                plan.text = planText
                scheduleRenderChat()
            }
        }
        "available_commands_update" -> {
            AgentsController.availableCommands =
                Json.arr(update, "availableCommands")
            updateSlashSuggestions()
        }
        "current_mode_update" -> {
            @Suppress("UNCHECKED_CAST")
            val modes = AgentsController.modes
                    as? MutableMap<String, Any?>
            val modeId = Json.str(update, "currentModeId")
            if (modes != null && modes["currentModeId"] != modeId) {
                modes["currentModeId"] = modeId
                refreshSelectorButtons()
            }
        }
        "config_option_update" -> {
            val options = Json.arr(update, "configOptions")
            if (options != null) AgentsController.configOptions = options
            refreshSelectorButtons()
        }
        "session_info_update" -> {
            val title = Json.str(update, "title", "") ?: ""
            if (title.isNotEmpty() &&
                title != AgentsController.sessionTitle) {
                AgentsController.sessionTitle = title
                updateChatHeader()
                saveLastSession()
            }
        }
        "compaction_update" -> {
            showCompaction(Json.str(update, "status", "started") ?: "started",
                Json.str(update, "error", "") ?: "")
        }
        "compaction_summary_chunk" -> {
            // Chunk bisa tiba tanpa compaction_update started,
            // atau untuk compaction baru setelah yang lama
            // selesai: jangan tempel ke summary lama.
            var entry = compactionEntry()
            if (entry.title == "Compacted" ||
                    entry.title == "Compaction failed") {
                flushLastEntryStream()
                entry = AgentsController.Entry("compaction")
                AgentsController.entries.add(entry)
            }
            if (!AgentsController.compactionActive) {
                beginCompaction(entry)
            }
            var stream = entry.stream
            if (stream == null) {
                stream = StringBuilder(entry.detail)
                entry.stream = stream
            }
            stream.append(contentText(Json.obj(update, "content")))
            // Summary bisa ribuan token: jangan render markdown /
            // rebuild chat per chunk. Cukup baris status yang
            // di-update ter-throttle; markdown dirender saat expand
            // setelah compaction selesai.
            if (lastEntryOutsideWindow() &&
                AgentsController.entries.lastOrNull() === entry) {
                scrollDownPill?.visibility = View.VISIBLE
            } else {
                scheduleRenderChat()
            }
        }
        "usage_update" -> {
            val used = Json.num(update, "used", -1L)
            val size = Json.num(update, "size", -1L)
            if (used >= 0) {
                val before = AgentsController.contextBeforeCompaction
                when {
                    // Selama compaction usage yang datang masih
                    // angka sebelum compact; jangan tampilkan
                    // seolah context belum turun.
                    AgentsController.compactionActive &&
                        before > 0 && used >= before -> Unit
                    // Usage basi pra-compaction yang tiba setelah
                    // selesai, selagi turn yang sama masih jalan:
                    // pertahankan estimasi sampai angka asli
                    // yang sudah turun datang.
                    AgentsController.contextEstimated &&
                        AgentsController.busy && before > 0 &&
                        used >= before -> Unit
                    else -> {
                        AgentsController.contextUsed = used
                        AgentsController.contextEstimated = false
                        AgentsController.contextBeforeCompaction = -1L
                    }
                }
            }
            if (size > 0) AgentsController.contextSize = size
            val cost = Json.obj(update, "cost")
            val amount = cost?.get("amount")
            if (cost != null && amount is Number) {
                val currency = Json.str(cost, "currency", "") ?: ""
                AgentsController.contextCost =
                    (if (currency.isEmpty() || currency == "USD") "$"
                    else currency + " ") + String.format(Locale.US,
                        "%.4f", amount.toDouble())
            }
            renderContextBar()
        }
        else -> {
        }
    }
}

internal fun AgentsController.formatTokens(value: Long): String {
    if (value < 1000) return value.toString()
    if (value < 1000000) {
        val k = value / 1000.0
        return if (k >= 100) String.format(Locale.US, "%.0fk", k)
                else String.format(Locale.US, "%.1fk", k)
    }
    return String.format(Locale.US, "%.2fM", value / 1000000.0)
}

private var lastContextBar: View? = null
private var lastContextUsed = -1L
private var lastContextSize = -1L
private var lastContextCost: String? = null
private var lastContextAgentId: String? = null
private var lastContextPhase = -1

internal fun AgentsController.renderContextBar() {
    val bar = contextBar ?: return
    if (AgentsController.contextUsed < 0
            || AgentsController.contextSize <= 0) {
        if (bar.visibility != View.GONE) bar.visibility = View.GONE
        contextProgress?.isIndeterminate = false
        lastContextUsed = -1L
        lastContextPhase = -1
        return
    }
    val phase = when {
        AgentsController.compactionActive -> 1
        AgentsController.contextEstimated -> 2
        else -> 0
    }
    // usage_update + renderChat memanggil ini sangat sering;
    // jangan bangun label/format/setText yang sama berulang.
    if (lastContextBar === bar &&
        lastContextUsed == AgentsController.contextUsed &&
        lastContextSize == AgentsController.contextSize &&
        lastContextCost == AgentsController.contextCost &&
        lastContextAgentId == AgentsController.activeAgent?.id &&
        lastContextPhase == phase &&
        bar.visibility == View.VISIBLE) {
        return
    }
    lastContextBar = bar
    lastContextUsed = AgentsController.contextUsed
    lastContextSize = AgentsController.contextSize
    lastContextCost = AgentsController.contextCost
    lastContextAgentId = AgentsController.activeAgent?.id
    lastContextPhase = phase
    val percent = AgentsController.contextUsed * 100 /
            AgentsController.contextSize
    val active = AgentsController.activeAgent
    val compactAt: Long = if (active != null && active.id == "codex") {
        // Codex melaporkan usable = 95% window asli
        // (272k -> 258k) dan auto-compact di 90% window asli,
        // jadi ~245k, bukan 220k dari usable.
        AgentsController.contextSize * 90 / 95
    } else {
        val buffer = Math.max(
            AgentsController.contextSize * 15 / 100, 16000L)
        Math.max(AgentsController.contextSize - buffer, 0L)
    }
    var label = "Context " +
            (if (phase == 2) "~" else "") +
            formatTokens(AgentsController.contextUsed) +
            " / " + formatTokens(AgentsController.contextSize) +
            " · compact ~" + formatTokens(compactAt)
    if (phase == 1) {
        label += " · compacting…"
    } else if (phase == 2) {
        label += " · estimate"
    }
    if (AgentsController.contextCost.isNotEmpty()) {
        label += " · " + AgentsController.contextCost
    }
    val progress = Math.min(1000L,
        AgentsController.contextUsed * 1000 /
                AgentsController.contextSize).toInt()
    contextLabel?.text = label
    contextPercent?.text =
        if (phase == 1) "…" else percent.toString() + "%"
    // Indeterminate hanya selama compaction: animasi bawaan
    // ProgressBar, murah, berhenti sendiri saat selesai.
    val progressBar = contextProgress
    if (progressBar != null) {
        if (phase == 1) {
            if (!progressBar.isIndeterminate) {
                progressBar.isIndeterminate = true
            }
        } else {
            if (progressBar.isIndeterminate) {
                progressBar.isIndeterminate = false
            }
            progressBar.progress = progress
        }
    }
    val tint = when {
        percent >= 85 -> 0xFFF87171.toInt()
        percent >= 65 -> 0xFFFBBF24.toInt()
        else -> 0xFF7C6CFF.toInt()
    }
    contextPercent?.setTextColor(tint)
    val drawable = contextProgress?.progressDrawable
    if (drawable is LayerDrawable) {
        val fill = drawable.findDrawableByLayerId(android.R.id.progress)
        fill?.setTint(tint)
    }
    bar.visibility = View.VISIBLE
}

internal fun AgentsController.compactionEntry(): AgentsController.Entry {
    for (i in AgentsController.entries.indices.reversed()) {
        if (AgentsController.entries[i].kind == "compaction") {
            return AgentsController.entries[i]
        }
    }
    flushLastEntryStream()
    val entry = AgentsController.Entry("compaction")
    AgentsController.entries.add(entry)
    return entry
}

/** Compaction mulai: catat context sebelum, status + bar
 *  indeterminate langsung terlihat walau baris Compacted di
 *  chat sedang di luar layar / Thought masih jalan. */
internal fun AgentsController.beginCompaction(
    entry: AgentsController.Entry
) {
    if (!AgentsController.compactionActive) {
        AgentsController.compactionActive = true
        AgentsController.contextEstimated = false
        AgentsController.contextBeforeCompaction =
            AgentsController.contextUsed
    }
    if (entry.title.isEmpty()) entry.title = "Compacting…"
    setStatus("Compacting context…")
    renderContextBar()
}

internal fun AgentsController.showCompaction(
    status: String, error: String?
) {
    var entry = compactionEntry()
    val starting = status != "completed" && status != "failed"
    if (starting && (entry.title == "Compacted"
            || entry.title == "Compaction failed")) {
        flushLastEntryStream()
        entry = AgentsController.Entry("compaction")
        AgentsController.entries.add(entry)
    }
    val newTitle = when (status) {
        "completed" -> "Compacted"
        "failed" -> "Compaction failed"
        else -> "Compacting…"
    }
    if (starting) {
        val already = AgentsController.compactionActive &&
            entry.title == newTitle
        entry.title = newTitle
        beginCompaction(entry)
        // Status berulang: summary yang mengalir tidak
        // diganggu render ulang penuh.
        if (!already) renderChat()
        return
    }
    flushEntryStream(entry, finish = true)
    entry.title = newTitle
    AgentsController.compactionActive = false
    if (!error.isNullOrEmpty()) {
        entry.stream = null
        entry.detail = error
    }
    if (status == "completed") {
        // Agent sering tidak mengirim usage_update baru
        // setelah compaction, jadi angka lama (mis. 158k)
        // tidak boleh tetap tampil seolah akurat. Estimasi
        // jujur: summary (~4 char/token) + keep tokens
        // terakhir (~15k pola OpenCode), dibatasi angka
        // sebelum compaction; diganti usage asli berikutnya.
        val before = AgentsController.contextBeforeCompaction
        if (AgentsController.contextSize > 0 && before > 0) {
            val summaryTokens =
                (entry.detail.length + 3L) / 4L
            val estimate = Math.min(before,
                summaryTokens + 15000L)
            AgentsController.contextUsed = estimate
            AgentsController.contextEstimated = true
        }
        setStatus(if (AgentsController.busy) {
            val active = AgentsController.activeAgent
            if (active == null) "Context compacted"
            else active.name + " is working…"
        } else {
            "Context compacted"
        })
    } else {
        AgentsController.contextEstimated = false
        AgentsController.contextBeforeCompaction = -1L
        setStatus(if (AgentsController.busy) {
            val active = AgentsController.activeAgent
            if (active == null) "" else active.name + " is working…"
        } else {
            ""
        })
    }
    renderContextBar()
    renderChat()
}

internal fun AgentsController.childSessionTitle(
    holder: Map<String, Any?>?
): String {
    if (holder == null) return ""
    val meta = Json.obj(holder, "_meta")
    val child = if (meta == null) null
            else Json.obj(meta, "opencode/child-session")
    return if (child == null) ""
            else Json.str(child, "title", "") ?: ""
}

internal fun AgentsController.contentText(
    content: Map<String, Any?>?
): String {
    if (content == null) return ""
    if (Json.str(content, "type") == "text") {
        return Json.str(content, "text", "") ?: ""
    }
    return ""
}

/** Materialisasi buffer streaming entry non-thought ke
 *  text/detail. Chunk ditampung StringBuilder supaya tidak
 *  menyalin seluruh teks per token (text += chunk). */
internal fun AgentsController.flushEntryStream(
    entry: AgentsController.Entry, finish: Boolean = false
) {
    val stream = entry.stream ?: return
    if (entry.kind == "thought") return
    // finish=false (render): builder dipertahankan supaya chunk
    // berikutnya tidak menyalin ulang seluruh teks sebagai seed.
    if (finish) entry.stream = null
    if (entry.kind == "compaction") {
        if (finish || stream.length != entry.detail.length) {
            entry.detail = stream.toString()
        }
    } else if (finish || stream.length != entry.text.length) {
        entry.text = stream.toString()
    }
}

internal fun AgentsController.flushLastEntryStream() {
    val last = AgentsController.entries.lastOrNull() ?: return
    flushEntryStream(last, finish = true)
}

/** Entry terakhir di luar jendela render yang dipin user:
 *  render ulang tidak akan menampilkan apa-apa, cukup pill. */
internal fun AgentsController.lastEntryOutsideWindow(): Boolean {
    if (!windowPinned) return false
    return AgentsController.entries.size - 1 >= windowStart + 200
}

internal fun AgentsController.appendChunk(kind: String, chunk: String) {
    if (chunk.isEmpty()) return
    val existing = AgentsController.entries.lastOrNull()
    val reusable = existing != null && existing.kind == kind &&
        !(kind == "thought" && existing.streamEndedAt != 0L)
    val entry: AgentsController.Entry
    if (!reusable) {
        if (existing != null && existing.kind == "thought") {
            finishThought(existing)
        } else if (existing != null) {
            flushEntryStream(existing, finish = true)
        }
        entry = AgentsController.Entry(kind)
        AgentsController.entries.add(entry)
        if (kind == "thought") {
            entry.streamStartedAt = System.currentTimeMillis()
        }
    } else {
        entry = existing!!
    }
    var stream = entry.stream
    if (stream == null) {
        stream = StringBuilder(entry.text)
        entry.stream = stream
        if (kind == "thought" && entry.streamStartedAt == 0L) {
            entry.streamStartedAt = System.currentTimeMillis()
        }
    }
    stream.append(chunk)
    if (kind == "thought") {
        // Thought mengalir: jangan renderChat/rebuild view per
        // chunk. Baris ringkas saja yang labelnya diperbarui
        // maks 2x/detik; view tidak diganti di bawah jari user.
        if (lastEntryOutsideWindow()) {
            scrollDownPill?.visibility = View.VISIBLE
            return
        }
        val cached = entryViewCache[entry]
        if (cached?.view?.parent == null) {
            scheduleRenderChat()
        } else {
            scheduleThoughtUpdate(entry)
        }
        return
    }
    if (lastEntryOutsideWindow()) {
        scrollDownPill?.visibility = View.VISIBLE
        return
    }
    scheduleRenderChat()
}

internal fun AgentsController.thoughtLength(
    entry: AgentsController.Entry
): Int {
    val stream = entry.stream
    return if (stream != null) stream.length else entry.text.length
}

internal fun AgentsController.thoughtText(
    entry: AgentsController.Entry
): String {
    val stream = entry.stream
    if (stream != null && entry.streamEndedAt == 0L) {
        entry.text = stream.toString()
    }
    return entry.text
}

internal fun AgentsController.thoughtStreaming(
    entry: AgentsController.Entry
): Boolean {
    return entry.stream != null && entry.streamEndedAt == 0L
}

internal fun AgentsController.thoughtLabel(
    entry: AgentsController.Entry
): String {
    val len = thoughtLength(entry)
    val size = if (len < 1000) len.toString() + " chars"
            else formatTokens(len.toLong()) + " chars"
    if (thoughtStreaming(entry) && !AgentsController.replayingSession) {
        val secs = Math.max(0L, (System.currentTimeMillis()
                - entry.streamStartedAt) / 1000)
        return "Thought · thinking… " + secs + "d · " + size
    }
    if (entry.streamStartedAt > 0 && entry.streamEndedAt > 0) {
        val secs = Math.max(0L, (entry.streamEndedAt
                - entry.streamStartedAt) / 1000)
        if (secs > 0) return "Thought · " + secs + "d · " + size
    }
    return if (len > 0) "Thought · " + size else "Thought"
}

/** Update label thought maks 2x/detik, hanya teks label (dan
 *  ekor teks polos bila sedang dibuka), tanpa rebuild view. */
internal fun AgentsController.scheduleThoughtUpdate(
    entry: AgentsController.Entry
) {
    if (AgentsController.replayingSession || thoughtUpdateScheduled) return
    thoughtUpdateScheduled = true
    ui.postDelayed({
        thoughtUpdateScheduled = false
        val cached = entryViewCache[entry]
        val thought = cached?.thought
        if (thought != null && chatVisible) {
            val label = thoughtLabel(entry)
            if (thought.label?.text?.toString() != label) {
                thought.label?.text = label
            }
            if (entry.expanded && thoughtStreaming(entry)) {
                updateThoughtPlain(entry, thought)
                if (stickToBottom) scrollChatToBottom(false)
            }
        }
        if (thoughtStreaming(entry)) {
            scheduleThoughtUpdate(entry)
        }
    }, 500L)
}

/** Isi thought saat streaming+dibuka: teks polos ekor terakhir
 *  saja (paling ringan, tanpa parse markdown per chunk).
 *  Markdown dirender sekali setelah thought selesai. */
internal fun AgentsController.updateThoughtPlain(
    entry: AgentsController.Entry,
    holder: AgentsController.ThoughtHolder
) {
    val len = thoughtLength(entry)
    val plain = holder.plain
    if (plain == null || holder.plainRenderedLen == len) return
    holder.plainRenderedLen = len
    val stream = entry.stream ?: return
    val from = Math.max(0, len - 4000)
    val tail = stream.substring(from)
    plain.text = if (from > 0) "…(start hidden while thinking)\n" + tail
            else tail
}

internal fun AgentsController.finishThought(
    entry: AgentsController.Entry?
) {
    if (entry == null || !thoughtStreaming(entry)) return
    entry.streamEndedAt = System.currentTimeMillis()
    entry.text = entry.stream!!.toString()
    // Lepas StringBuilder: isinya sudah jadi entry.text,
    // menahannya menggandakan memori tiap thought selesai.
    entry.stream = null
    val cached = entryViewCache[entry]
    val thought = cached?.thought
    if (thought != null) {
        thought.label?.text = thoughtLabel(entry)
        if (entry.expanded && !thought.markdownRendered) {
            renderThoughtBody(entry, thought)
        }
    }
}

internal fun AgentsController.finishOpenThought() {
    if (AgentsController.entries.isNotEmpty()) {
        val last = AgentsController.entries[
            AgentsController.entries.size - 1]
        if (last.kind == "thought") finishThought(last)
    }
}

/** Render isi thought sekali saat dibuka/selesai. Sangat panjang:
 *  awalnya bagian terakhir saja + tombol tampilkan semua. */
internal fun AgentsController.renderThoughtBody(
    entry: AgentsController.Entry,
    holder: AgentsController.ThoughtHolder
) {
    holder.body?.removeAllViews()
    holder.plain = null
    holder.plainRenderedLen = -1
    if (thoughtStreaming(entry) && !AgentsController.replayingSession) {
        holder.markdownRendered = false
        val plain = text("", 13.5f, color(R.color.text_muted), "sans")
        plain.setLineSpacing(0f, 1.4f)
        plain.selectableNoFocus()
        holder.plain = plain
        holder.body?.addView(plain)
        updateThoughtPlain(entry, holder)
        return
    }
    holder.markdownRendered = true
    val full = thoughtText(entry)
    val cap = 24000
    if (full.length > cap && !entry.showAllThought) {
        val note = text("Very long thought (" +
                formatTokens(full.length.toLong()) +
                " chars), showing the last part.",
                12.5f, color(R.color.text_faint), "sans")
        note.setPadding(0, dp(4), 0, dp(6))
        holder.body?.addView(note)
        holder.body?.addView(markdownView(
                full.substring(full.length - cap), 13.5f,
                color(R.color.text_muted), cacheable = false))
        val all = text("Show all", 13.5f, color(R.color.accent), "sansm")
        all.setPadding(dp(8), dp(12), dp(8), dp(12))
        all.setBackgroundResource(R.drawable.bg_row_ripple)
        all.setOnClickListener {
            entry.showAllThought = true
            renderThoughtBody(entry, holder)
        }
        holder.body?.addView(all)
    } else {
        holder.body?.addView(markdownView(full, 13.5f,
                color(R.color.text_muted)))
    }
}

