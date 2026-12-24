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
import lauz.dev.ui.showSnackbar

internal fun AgentsController.runInstall(agent: AgentCatalog.Agent) {
    runInstall(agent, false)
}

internal fun AgentsController.runInstall(
    agent: AgentCatalog.Agent, updating: Boolean) {
    val uiState = InstallUi(this, agent, updating)
    val cancel = secondaryButton("Cancel")
    uiState.buttons.addView(cancel, buttonParams(dp(16f)))
    uiState.sheet.show()

    Thread({
        var exit = -1
        try {
            val process = ProotLauncher.startProcess(activity, "/root",
                listOf("/bin/bash", "-lc",
                    AgentCatalog.QUIET + agent.installScript))
            installProcess = process
            val errThread = Thread({
                readLines(process.errorStream, uiState::onLine)
            })
            errThread.isDaemon = true
            errThread.start()
            readLines(process.inputStream, uiState::onLine)
            exit = process.waitFor()
        } catch (e: Exception) {
            uiState.onLine(e.message.toString())
        }
        val result = exit
        ui.post {
            installProcess = null
            uiState.finished = true
            uiState.failed = result != 0
            if (uiState.detailsShown) uiState.flushLog()
            uiState.buttons.removeAllViews()
            if (result == 0) {
                uiState.step = 3
                uiState.progress.progress = 100
                uiState.percentText.text = "100%"
                uiState.statusRight.text = "100%"
                uiState.statusLeft.text = "Done"
                uiState.title.text = agent.name +
                    (if (updating) " updated" else " installed")
                uiState.renderSteps()
                val start = primaryButton("Start chat")
                start.setOnClickListener {
                    uiState.sheet.dismiss()
                    openChat(agent)
                }
                uiState.buttons.addView(start, buttonParams(dp(16f)))
                val done = secondaryButton("Done")
                done.setOnClickListener { uiState.sheet.dismiss() }
                uiState.buttons.addView(done, buttonParams(dp(10f)))
                activity.showSnackbar(agent.name +
                    (if (updating) " updated" else " installed"))
                /* Install terbukti exit 0: tandai terpasang
                   sekarang juga, jangan tawarkan Install lagi
                   selagi deteksi ulang berjalan. Path persisnya
                   diisi deteksi berikutnya. */
                knownAgentIds.add(agent.id)
                if (!installedPaths.containsKey(agent.id)) {
                    installedPaths[agent.id] = ""
                }
                AgentsController.installedVersions.remove(agent.id)
                AgentsController.latestVersions.remove(agent.id)
                fetchVersions(agent, null)
                refreshDetection()
            } else {
                uiState.title.text = "Install " + agent.name + " failed"
                val hint = uiState.missingCommandHint()
                uiState.statusLeft.text = if (hint.isEmpty())
                    "Exit " + result + " — details below"
                else hint
                uiState.renderSteps()
                if (hint.isNotEmpty()) uiState.onLine(hint)
                uiState.onLine("\nInstall failed (exit " + result + "). " +
                    "The output above is exactly as the installer printed it.")
                uiState.setDetailsVisible(true)
                val close = secondaryButton("Close")
                close.setOnClickListener { uiState.sheet.dismiss() }
                uiState.buttons.addView(close, buttonParams(dp(16f)))
            }
            uiState.sheet.setCancelable(true)
        }
    }, "agent-install").start()
    cancel.setOnClickListener {
        installProcess?.destroy()
        uiState.sheet.setCancelable(true)
        uiState.sheet.dismiss()
    }
}

internal fun interface LineConsumer {
    fun accept(line: String)
}

/** Baca stream, pecah di \n dan \r (progress meter), segmen dibatasi. */
internal fun AgentsController.readLines(
    input: InputStream, consumer: LineConsumer) {
    try {
        BufferedReader(InputStreamReader(input,
            StandardCharsets.UTF_8)).use { reader ->
            val segment = StringBuilder()
            var ch: Int
            while (reader.read().also { ch = it } != -1) {
                if (ch == '\n'.code || ch == '\r'.code) {
                    if (segment.isNotEmpty()) {
                        consumer.accept(segment.toString())
                        segment.setLength(0)
                    }
                } else if (segment.length < 4096) {
                    segment.append(ch.toChar())
                }
            }
            if (segment.isNotEmpty()) consumer.accept(segment.toString())
        }
    } catch (ignored: Exception) {
    }
}

internal fun AgentsController.Companion.stripAnsi(line: String): String {
    return line.replace(Regex("\u001B\\[[0-9;?]*[A-Za-z]"), "")
        .replace("\r", "")
}

internal fun AgentsController.showCustomAgentDialog() {
    val sheet = BottomSheet(activity, 0.66f)
    val box = sheet.scrollContent(16)
    box.addView(text("Custom agent", 18f,
        color(R.color.text_primary), "sansm"))
    val hint = text("Any agent that speaks ACP over stdio can be " +
        "added here.", 13f, color(R.color.text_muted), "sans")
    hint.setPadding(0, dp(4f), 0, dp(14f))
    box.addView(hint)
    val name = input("Agent name")
    val acp = input("ACP command, e.g. my-agent acp")
    val install = input("Install command (optional)")
    val login = input("Login command (optional)")
    box.addView(name)
    box.addView(acp, buttonParams(dp(10f)))
    box.addView(install, buttonParams(dp(10f)))
    box.addView(login, buttonParams(dp(10f)))
    val save = primaryButton("Add")
    save.setOnClickListener {
        val agentName = name.text.toString().trim()
        val acpCommand = acp.text.toString().trim()
        if (agentName.isEmpty() || acpCommand.isEmpty()) {
            activity.showSnackbar(
                "Agent name and ACP command are required")
            return@setOnClickListener
        }
        AgentCatalog.addCustom(activity, agentName, acpCommand,
            install.text.toString().trim(),
            login.text.toString().trim())
        sheet.dismiss()
        refreshDetection()
    }
    box.addView(save, buttonParams(dp(16f)))
    sheet.show()
}
