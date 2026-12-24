package lauz.dev.ui.agents

import lauz.dev.core.json.Json

private val RENDER_TOKEN = Any()
private val RAW_INPUT_PATH_KEYS = arrayOf(
    "path", "file_path", "filePath", "filename", "file")

/** Gabungkan render streaming jadi satu render ter-throttle.
 *  Interval adaptif: teks kecil ~64ms (terasa hidup), entry
 *  raksasa lebih jarang supaya parse/measure ekor tidak
 *  memakan frame. Saat chat tidak terlihat render ditunda
 *  sampai onShowChat render sekali dengan isi terbaru. */
internal fun AgentsController.scheduleRenderChat() {
    if (AgentsController.replayingSession || renderScheduled ||
        !chatVisible) return
    renderScheduled = true
    val last = AgentsController.entries.lastOrNull()
    val lastLength = if (last == null) 0 else {
        maxOf(last.text.length, last.stream?.length ?: 0) +
            if (last.kind == "tool") last.detail.length else 0
    }
    val interval = when {
        lastLength > 30000 -> 250L
        lastLength > 12000 -> 160L
        else -> 64L
    }
    val wait = Math.max(0L, interval - (System.currentTimeMillis()
            - lastRenderAt))
    ui.postDelayed({
        renderScheduled = false
        renderChat()
    }, RENDER_TOKEN, wait)
}

/** Render langsung membatalkan render terjadwal supaya tidak
 *  ada render ganda sesaat sesudahnya. */
internal fun AgentsController.cancelScheduledRenderChat() {
    if (!renderScheduled) return
    renderScheduled = false
    ui.removeCallbacksAndMessages(RENDER_TOKEN)
}

internal fun AgentsController.upsertTool(update: Map<String, Any?>) {
    val toolId = Json.str(update, "toolCallId", "") ?: ""
    val existing = AgentsController.toolEntries[toolId]
    val entry: AgentsController.Entry
    if (existing == null) {
        finishOpenThought()
        flushLastEntryStream()
        entry = AgentsController.Entry("tool")
        entry.toolId = toolId
        AgentsController.toolEntries[toolId] = entry
        AgentsController.entries.add(entry)
    } else {
        entry = existing
    }
    val title = Json.str(update, "title")
    if (title != null && title.isNotEmpty()) entry.title = title
    val status = Json.str(update, "status")
    if (status != null) entry.status = status
    val kind = Json.str(update, "kind", "") ?: ""
    val detail = StringBuilder()
    val contents = Json.arr(update, "content")
    if (contents != null) {
        for (item in contents) {
            val block = Json.obj(item) ?: continue
            val type = Json.str(block, "type", "") ?: ""
            when (type) {
                "content" -> detail.append(
                    contentText(Json.obj(block, "content")))
                "diff" -> {
                    val path = Json.str(block, "path", "") ?: ""
                    val oldText = Json.str(block, "oldText")
                    val newText = Json.str(block, "newText", "") ?: ""
                    if (path.isNotEmpty()) {
                        entry.filePath = path
                        entry.fileOldText = oldText
                        entry.fileNewText = newText
                        entry.fileCreated = oldText.isNullOrEmpty()
                        entry.hasDiff = true
                        // Kartu file tidak menampilkan detail;
                        // jangan bangun & simpan salinan diff
                        // utuh kedua di entry.detail.
                    } else {
                        detail.append("--- ").append(path).append('\n')
                        if (oldText != null) {
                            for (line in oldText.split("\n")) {
                                detail.append("- ").append(line)
                                    .append('\n')
                            }
                        }
                        for (line in newText.split("\n")) {
                            detail.append("+ ").append(line).append('\n')
                        }
                    }
                }
                "terminal" -> detail.append("[terminal ")
                        .append(Json.str(block, "terminalId", "") ?: "")
                        .append("]\n")
            }
        }
    }
    // Tanpa blok diff pun, tool edit/write dengan lokasi file tetap
    // jadi kartu file; isi sekarang dibaca dari rootfs saat preview.
    if (entry.filePath.isEmpty()
            && (kind == "edit" || kind == "write"
            || kind == "delete" || kind == "move")) {
        val locations = Json.arr(update, "locations")
        if (locations != null) {
            for (item in locations) {
                val location = Json.obj(item)
                val path = if (location == null) ""
                        else Json.str(location, "path", "") ?: ""
                if (path.isNotEmpty()) {
                    entry.filePath = path
                    break
                }
            }
        }
        if (entry.filePath.isEmpty()) {
            val rawInput = Json.obj(update, "rawInput")
            if (rawInput != null) {
                for (key in RAW_INPUT_PATH_KEYS) {
                    val path = Json.str(rawInput, key, "") ?: ""
                    if (path.startsWith("/")) {
                        entry.filePath = path
                        break
                    }
                }
                var content = Json.str(rawInput, "content")
                if (content == null) content = Json.str(rawInput, "newText")
                if (content != null && entry.filePath.isNotEmpty()) {
                    entry.fileNewText = content
                }
            }
        }
    }
    val rawOutput = update["rawOutput"]
    if (detail.length == 0 && rawOutput != null &&
        entry.filePath.isEmpty()) {
        detail.append(if (rawOutput is String) rawOutput
                else Json.stringify(rawOutput))
    }
    if (detail.length > 0) {
        // trim tanpa menyalin dua kali (toString + trim).
        var from = 0
        var until = detail.length
        while (from < until && detail[from] <= ' ') from++
        while (until > from && detail[until - 1] <= ' ') until--
        if (until > from) {
            val trimmed = detail.substring(from, until)
            if (trimmed != entry.detail) entry.detail = trimmed
        }
    }
    if (entry.title.isEmpty()) {
        entry.title = if (kind.isEmpty()) "Tool" else kind
    }
    // tool_call_update bisa datang sangat rapat (output
    // terminal); jangan renderChat langsung per update.
    scheduleRenderChat()
}
