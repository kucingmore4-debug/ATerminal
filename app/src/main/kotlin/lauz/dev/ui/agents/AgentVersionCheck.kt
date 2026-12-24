package lauz.dev.ui.agents

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.LinkedHashSet
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import kotlin.math.max
import kotlin.math.min
import lauz.dev.R
import lauz.dev.core.json.Json
import lauz.dev.data.acp.AgentCatalog
import lauz.dev.data.rootfs.ProotLauncher
import lauz.dev.ui.common.BottomSheet

// ---------- cek versi / update ----------

/** Ambil versi terinstall (guest) + terbaru (sumber resmi), ter-cache. */
internal fun AgentsController.fetchVersions(
    agent: AgentCatalog.Agent, onDone: Runnable?) {
    if (AgentsController.installedVersions.containsKey(agent.id)
        && AgentsController.latestVersions.containsKey(agent.id)) {
        onDone?.run()
        return
    }
    synchronized(AgentsController.versionCallbacks) {
        if (onDone != null) {
            AgentsController.versionCallbacks
                .getOrPut(agent.id) { ArrayList() }.add(onDone)
        }
        if (!AgentsController.versionChecking.add(agent.id)) return
    }
    Thread({
        if (!AgentsController.installedVersions.containsKey(agent.id)) {
            AgentsController.installedVersions[agent.id] =
                guestVersion(agent.versionCommand)
        }
        if (!AgentsController.latestVersions.containsKey(agent.id)) {
            AgentsController.latestVersions[agent.id] = latestVersion(agent)
        }
        AgentsController.versionChecking.remove(agent.id)
        val callbacks: MutableList<Runnable>?
        synchronized(AgentsController.versionCallbacks) {
            callbacks = AgentsController.versionCallbacks.remove(agent.id)
        }
        if (callbacks != null) {
            for (callback in callbacks) ui.post(callback)
        }
    }, "agent-version").start()
}

internal fun AgentsController.guestVersion(command: String): String {
    if (command.isEmpty()) return ""
    return try {
        val process = ProotLauncher.startProcess(activity, "/root",
            listOf("/bin/bash", "-lc",
                "timeout 15 " + command + " 2>/dev/null"))
        val out = StringBuilder()
        BufferedReader(InputStreamReader(process.inputStream,
            StandardCharsets.UTF_8)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null
                && out.length < 4096) {
                out.append(line).append('\n')
            }
        }
        if (!process.waitFor(20, TimeUnit.SECONDS)) {
            process.destroyForcibly()
        }
        AgentsController.parseVersion(out.toString())
    } catch (e: Exception) {
        ""
    }
}

/** Versi terbaru dari npm registry / GitHub releases; "" bila gagal. */
internal fun AgentsController.latestVersion(agent: AgentCatalog.Agent): String {
    if (agent.latestUrl.isEmpty()) return ""
    var conn: HttpURLConnection? = null
    try {
        conn = URL(agent.latestUrl).openConnection() as HttpURLConnection
        conn.connectTimeout = 6000
        conn.readTimeout = 6000
        conn.setRequestProperty("User-Agent", "ATerminal")
        conn.setRequestProperty("Accept", "application/json")
        if (conn.responseCode != 200) return ""
        val body = StringBuilder()
        BufferedReader(InputStreamReader(conn.inputStream,
            StandardCharsets.UTF_8)).use { reader ->
            val buf = CharArray(8192)
            var n: Int
            while (reader.read(buf).also { n = it } > 0
                && body.length < 262144) {
                body.append(buf, 0, n)
            }
        }
        val json = Json.obj(Json.parse(body.toString())) ?: return ""
        var version = Json.str(json, "version", "") ?: ""
        if (version.isEmpty()) version = Json.str(json, "tag_name", "") ?: ""
        return AgentsController.parseVersion(version)
    } catch (e: Exception) {
        return ""
    } finally {
        conn?.disconnect()
    }
}

internal fun AgentsController.Companion.parseVersion(text: String?): String {
    if (text == null) return ""
    val m = Pattern
        .compile("(\\d+)\\.(\\d+)\\.(\\d+)" +
            "([-+][0-9A-Za-z.-]+)?")
        .matcher(text)
    return if (m.find()) m.group() else ""
}

/** Banding semver numerik; prerelease < rilis. */
internal fun AgentsController.Companion.compareVersions(a: String, b: String): Int {
    val pa = a.split(Regex("[-+]"), limit = 2)
    val pb = b.split(Regex("[-+]"), limit = 2)
    val na = pa[0].split(Regex("\\."))
    val nb = pb[0].split(Regex("\\."))
    for (i in 0 until max(na.size, nb.size)) {
        val va = if (i < na.size) parseIntSafe(na[i]) else 0
        val vb = if (i < nb.size) parseIntSafe(nb[i]) else 0
        if (va != vb) return va.compareTo(vb)
    }
    val preA = pa.size > 1 && a.contains("-")
    val preB = pb.size > 1 && b.contains("-")
    if (preA == preB) return 0
    return if (preA) -1 else 1
}

private fun parseIntSafe(value: String): Int {
    return try {
        value.replace(Regex("[^0-9]"), "").toInt()
    } catch (e: Exception) {
        0
    }
}

/** Keadaan tampilan install bersih (tanpa spam log). */
internal class InstallUi(
    private val c: AgentsController,
    agent: AgentCatalog.Agent,
    val updating: Boolean) {
    val sheet: BottomSheet
    val title: TextView
    val percentText: TextView
    val progress: ProgressBar
    val statusLeft: TextView
    val statusRight: TextView
    val stepsBox: LinearLayout
    val detailsToggle: TextView
    val detailsScroll: ScrollView
    val detailsText: TextView
    val buttons: LinearLayout
    // Log terfilter: maks 200 baris / 32KB, duplikat digabung.
    val logLines = ArrayDeque<String>()
    var logChars = 0
    var lastLogLine = ""
    var dupCount = 0
    var lastUiAt = 0L
    var uiScheduled = false
    var detailsShown = false
    val stepNames: Array<String>
    var step = 0
    var stepPercent = -1
    var completedThrough = -1
    var finished = false
    var failed = false
    val agentName: String
    var aptTotal = 0
    var aptDone = 0

    init {
        agentName = agent.name
        stepNames = arrayOf("Base packages",
            "Download " + agent.name, "Install", "Verify")
        sheet = BottomSheet(c.activity, 0.66f)
        sheet.setCancelable(false)
        val box = sheet.scrollContent(16)

        val head = LinearLayout(c.activity)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        head.addView(c.agentIconView(agent, 44))
        val headTexts = LinearLayout(c.activity)
        headTexts.orientation = LinearLayout.VERTICAL
        val headParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        headParams.leftMargin = c.dp(10f)
        title = c.text((if (updating) "Updating " else "Installing ") +
            agent.name, 18f,
            c.color(R.color.text_primary), "sansm")
        headTexts.addView(title)
        headTexts.addView(c.text(if (updating)
                "Updating in your Ubuntu"
            else "Setting up in your Ubuntu environment",
            13f, c.color(R.color.text_faint), "sans"))
        head.addView(headTexts, headParams)
        percentText = c.text("0%", 16f, c.color(R.color.accent), "sansm")
        head.addView(percentText)
        box.addView(head)

        progress = ProgressBar(c.activity, null,
            android.R.attr.progressBarStyleHorizontal)
        progress.max = 100
        progress.progress = 2
        progress.progressDrawable = c.activity.getDrawable(
            R.drawable.bg_progress_track)
        val progressParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, c.dp(8f))
        progressParams.topMargin = c.dp(12f)
        box.addView(progress, progressParams)

        val statusRow = LinearLayout(c.activity)
        statusRow.orientation = LinearLayout.HORIZONTAL
        val statusParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        statusParams.topMargin = c.dp(8f)
        statusLeft = c.text("Setting up…", 13f,
            c.color(R.color.text_muted), "sans")
        statusRow.addView(statusLeft, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        statusRight = c.text("", 13f, c.color(R.color.text_faint), "sans")
        statusRow.addView(statusRight)
        box.addView(statusRow, statusParams)

        stepsBox = LinearLayout(c.activity)
        stepsBox.orientation = LinearLayout.VERTICAL
        val stepsParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        stepsParams.topMargin = c.dp(10f)
        box.addView(stepsBox, stepsParams)

        detailsToggle = c.text("</>  View details   ⌄", 14.5f,
            c.color(R.color.text_primary), "sans")
        detailsToggle.background = c.glassRipple(false)
        detailsToggle.setPadding(c.dp(12f), c.dp(11f), c.dp(12f), c.dp(11f))
        val toggleParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        toggleParams.topMargin = c.dp(10f)
        box.addView(detailsToggle, toggleParams)

        detailsText = c.text("", 11f, c.color(R.color.text_muted), "mono")
        detailsText.setTextIsSelectable(true)
        detailsText.setPadding(c.dp(12f), c.dp(10f), c.dp(12f), c.dp(10f))
        detailsScroll = ScrollView(c.activity)
        detailsScroll.background = c.glass(
            AgentsController.GLASS_DEEP, AgentsController.GLASS_BORDER, 14f)
        detailsScroll.addView(detailsText)
        detailsScroll.visibility = View.GONE
        val detailsParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, c.dp(180f))
        detailsParams.topMargin = c.dp(10f)
        box.addView(detailsScroll, detailsParams)
        detailsToggle.setOnClickListener {
            setDetailsVisible(detailsScroll.visibility != View.VISIBLE)
        }

        buttons = LinearLayout(c.activity)
        buttons.orientation = LinearLayout.VERTICAL
        box.addView(buttons)
        renderSteps()
        pulse()
    }

    /** Persen berdenyut naik perlahan di dalam tahap, tidak
     *  melewati batas tahap sebelum marker berikutnya. */
    private fun pulse() {
        c.ui.postDelayed(Runnable {
            if (finished) return@Runnable
            synchronized(logLines) {
                if (stepPercent < 0) stepPercent = 5
                else if (stepPercent < 85) stepPercent++
            }
            renderSteps()
            pulse()
        }, 700)
    }

    fun setDetailsVisible(visible: Boolean) {
        detailsShown = visible
        if (visible) flushLog()
        detailsScroll.visibility = if (visible) View.VISIBLE else View.GONE
        detailsToggle.text = if (visible)
            "</>  Hide details   ⌃" else "</>  View details   ⌄"
        if (visible) {
            detailsScroll.post {
                detailsScroll.scrollTo(0, detailsScroll.getChildAt(0)?.height ?: 0)
            }
            sheet.expandFull()
        }
    }

    fun overallPercent(): Int {
        if (finished) return progress.progress
        val from = intArrayOf(5, 35, 65, 90)
        val to = intArrayOf(35, 65, 90, 98)
        if (stepPercent >= 0) {
            return from[step] +
                stepPercent * (to[step] - from[step]) / 100
        }
        return from[step]
    }

    fun renderSteps() {
        val percent = overallPercent()
        progress.progress = max(2, percent)
        percentText.text = percent.toString() + "%"
        statusRight.text = percent.toString() + "%"
        statusLeft.text = if (finished) statusLeft.text
            else if (step == 0) "Installing base packages…"
            else if (step == 1) "Downloading " + agentName + "…"
            else if (step == 2) "Installing " + agentName + "…"
            else "Almost done — verifying…"
        stepsBox.removeAllViews()
        for (i in stepNames.indices) {
            val row = LinearLayout(c.activity)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(0, c.dp(7f), 0, c.dp(7f))
            val done = finished && progress.progress >= 100
                || i < step || i <= completedThrough
            val active = !finished && i == step && !done
            val stepFailed = finished && failed && i == step && !done
            if (active) {
                val spinner = ProgressBar(c.activity)
                spinner.isIndeterminate = true
                row.addView(spinner, LinearLayout.LayoutParams(
                    c.dp(26f), c.dp(26f)))
            } else {
                val mark = c.text(
                    if (done) "✓" else if (stepFailed) "✕" else "◎", 15f,
                    if (done || stepFailed) Color.WHITE
                        else c.color(R.color.text_faint),
                    "sansm")
                mark.gravity = Gravity.CENTER
                if (done || stepFailed) {
                    val circle = GradientDrawable()
                    circle.shape = GradientDrawable.OVAL
                    circle.setColor(
                        if (done) 0xFF12836F.toInt() else 0xFFB3261E.toInt())
                    mark.background = circle
                }
                row.addView(mark, LinearLayout.LayoutParams(
                    c.dp(26f), c.dp(26f)))
            }
            val texts = LinearLayout(c.activity)
            texts.orientation = LinearLayout.VERTICAL
            val textsParams = LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            textsParams.leftMargin = c.dp(14f)
            texts.addView(c.text(stepNames[i], 15f,
                if (done || active) c.color(R.color.text_primary)
                    else c.color(R.color.text_faint),
                if (done || active) "sansm" else "sans"))
            if (active && i == 1) {
                texts.addView(c.text("Downloading " + agentName + "…", 12.5f,
                    c.color(R.color.text_faint), "sans"))
            }
            row.addView(texts, textsParams)
            val right = if (done) "Done"
                else if (stepFailed) "Failed"
                else if (active && stepPercent >= 0)
                    stepPercent.toString() + "%"
                else if (active) "" else "Pending"
            row.addView(c.text(right, 14f,
                if (active) c.color(R.color.accent)
                    else c.color(R.color.text_faint), "sans"))
            stepsBox.addView(row)
        }
    }

    /**
     * Dipanggil dari thread pembaca. Baris progress murni dibuang dari
     * log (persennya saja dipakai untuk bar kita), UI di-update maks
     * 4x/detik, TextView log hanya disentuh bila details terbuka.
     */
    fun onLine(rawLine: String) {
        for (segment in rawLine.split(Regex("[\\r\\n]"))) {
            val line = AgentsController.stripAnsi(segment).trim()
            if (line.isEmpty()) continue
            val percent = progressPercent(line)
            if (percent != null) {
                synchronized(logLines) {
                    if (!finished && step == 1) {
                        stepPercent = max(stepPercent, percent)
                    }
                }
                scheduleUi()
                continue
            }
            if (isProgressSpam(line)) continue
            if (line.startsWith("==STAGE:")) {
                synchronized(logLines) {
                    if (!finished) updateStep(line)
                }
                scheduleUi()
                continue
            }
            synchronized(logLines) {
                if (!finished && step == 0) aptProgress(line)
                if (line == lastLogLine) {
                    dupCount++
                    val merged = line + "  (×" + (dupCount + 1) + ")"
                    val last = logLines.pollLast()
                    if (last != null) logChars -= last.length + 1
                    logLines.addLast(merged)
                    logChars += merged.length + 1
                } else {
                    lastLogLine = line
                    dupCount = 0
                    logLines.addLast(line)
                    logChars += line.length + 1
                }
                while (logLines.size > 200 || logChars > 32768) {
                    val removed = logLines.pollFirst() ?: break
                    logChars -= removed.length + 1
                }
                if (!finished) updateStep(line)
            }
            scheduleUi()
        }
    }

    /** Tahap HANYA bergerak oleh marker echo script kita sendiri.
     *  Kata acak output installer (unpacking, extracting, versi)
     *  tidak menandai apa pun: apt unpacking git itu masih Base. */
    private fun updateStep(line: String) {
        var next = -1
        if (line == "==STAGE:BASE==") next = 0
        else if (line == "==STAGE:BASE-DONE==") {
            completedThrough = max(completedThrough, 0)
            if (step == 0) stepPercent = 100
            return
        } else if (line == "==STAGE:DOWNLOAD==") next = 1
        else if (line == "==STAGE:INSTALL==") next = 2
        else if (line == "==STAGE:VERIFY==") next = 3
        if (next > step) {
            completedThrough = max(completedThrough, next - 1)
            step = next
            stepPercent = -1
        }
    }

    /** Persen Base dari paket apt: total dari ringkasan apt,
     *  selesai dari baris Setting up. */
    private fun aptProgress(line: String) {
        val m = Pattern
            .compile("(\\d+) newly installed").matcher(line)
        if (m.find()) aptTotal = m.group(1).toInt()
        if (line.startsWith("Setting up ")) aptDone++
        if (aptTotal > 0) {
            val pct = min(95, aptDone * 100 / aptTotal)
            stepPercent = max(stepPercent, pct)
        }
    }

    private fun scheduleUi() {
        synchronized(logLines) {
            if (uiScheduled) return
            uiScheduled = true
        }
        val wait = 250 - (System.currentTimeMillis() - lastUiAt)
        val task = Runnable {
            synchronized(logLines) {
                uiScheduled = false
            }
            lastUiAt = System.currentTimeMillis()
            if (detailsShown) flushLog()
            if (!finished) renderSteps()
        }
        if (wait <= 0) c.ui.post(task)
        else c.ui.postDelayed(task, wait)
    }

    /** Saran paket kurang bila log menyebut command not found. */
    fun missingCommandHint(): String {
        val tools = LinkedHashSet<String>()
        synchronized(logLines) {
            for (line in logLines) {
                val m = Pattern
                    .compile("([A-Za-z0-9._+-]+): command not found" +
                        "|command not found: ([A-Za-z0-9._+-]+)")
                    .matcher(line)
                while (m.find()) {
                    val tool = m.group(1) ?: m.group(2)
                    if (tool != null && tool != "environment") {
                        tools.add(tool)
                    }
                }
            }
        }
        if (tools.isEmpty()) return ""
        val pkgs = StringBuilder()
        for (tool in tools) {
            if (pkgs.isNotEmpty()) pkgs.append(' ')
            pkgs.append(packageForTool(tool))
        }
        return "Missing packages: " + pkgs +
            ". Install in the terminal: apt install -y " + pkgs +
            ", then try installing again."
    }

    private fun packageForTool(tool: String): String {
        return when (tool) {
            "rg" -> "ripgrep"
            "xz" -> "xz-utils"
            "ps" -> "procps"
            "python" -> "python3"
            "pip" -> "python3-pip"
            "cc", "gcc" -> "gcc"
            "g++" -> "g++"
            "make" -> "make"
            else -> tool
        }
    }

    fun flushLog() {
        val sb = StringBuilder()
        synchronized(logLines) {
            for (line in logLines) {
                sb.append(line).append('\n')
            }
        }
        detailsText.text = sb.toString()
        detailsScroll.post {
            detailsScroll.scrollTo(0, detailsScroll.getChildAt(0)?.height ?: 0)
        }
    }

    /** Persen dari baris progress murni, null bila bukan baris begitu. */
    private fun progressPercent(line: String): Int? {
        if (!isProgressSpam(line)) return null
        val m = Pattern
            .compile("(\\d{1,3})(?:\\.\\d+)?\\s*%")
            .matcher(line)
        if (!m.find()) return null
        val value = m.group(1).toInt()
        return if (value in 0..100) value else null
    }

    private fun isProgressSpam(line: String): Boolean {
        val t = line.trim()
        if (t.matches(Regex("[#=\\->\\s]+"))) return true
        if (t.matches(Regex("\\d+(\\.\\d+)?\\s*%"))) return true
        if (t.contains("%") && t.contains("##")) return true
        if (t.matches(Regex("(?i)progress:.*"))) return true
        if (t.matches(Regex("[|/\\\\\\-⠋⠙⠹⠸⠼⠴⠦⠧⠇⠏]+"))) return true
        val hashes = t.count { it == '#' }
        if (hashes >= 5 && hashes * 2 > t.length) return true
        return t.matches(Regex(".*\\d+(\\.\\d+)?\\s*%.*"))
            && t.matches(Regex(".*(\\d+(\\.\\d+)?\\s*[kMG]B?/s|ETA).*"))
    }
}
