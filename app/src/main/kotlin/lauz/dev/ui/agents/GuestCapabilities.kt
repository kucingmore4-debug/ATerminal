package lauz.dev.ui.agents

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import lauz.dev.core.json.Json
import lauz.dev.data.acp.AcpClient
import lauz.dev.data.rootfs.ProotLauncher
import lauz.dev.data.rootfs.RootfsInstaller

// ---------- fs + terminal capability ----------

@Throws(Exception::class)
internal fun AgentsController.guestFile(guestPath: String?): File {
    if (guestPath == null || !guestPath.startsWith("/")) {
        throw AcpClient.AcpError(-32602,
            "Path must be absolute: " + guestPath)
    }
    val rootfs = RootfsInstaller.rootfsDir(activity)
    val rootPath = rootfs.canonicalPath
    var path: String = guestPath
    for (i in 0 until 40) {
        val file = File(rootfs, path.substring(1))
        val filePath = file.canonicalPath
        if (filePath == rootPath ||
            filePath.startsWith(rootPath + File.separator)) {
            return file
        }
        // Symlink guest absolut: target canonical adalah path guest,
        // petakan ulang ke dalam rootfs, bukan ikuti ke host.
        path = filePath
    }
    throw AcpClient.AcpError(-32602,
        "Path is outside the rootfs: " + guestPath)
}

@Throws(Exception::class)
internal fun AgentsController.readGuestFile(
    params: Map<String, Any?>
): Any? {
    val file = guestFile(Json.str(params, "path"))
    if (!file.isFile) {
        throw AcpClient.AcpError(-32002, "File not found: " +
            Json.str(params, "path"))
    }
    var content: String
    FileInputStream(file).use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var read = input.read(buffer)
        while (read > 0) {
            if (out.size() + read > 8 * 1024 * 1024) {
                throw AcpClient.AcpError(-32002,
                    "File is too large for the agent to read")
            }
            out.write(buffer, 0, read)
            read = input.read(buffer)
        }
        content = out.toString(StandardCharsets.UTF_8.name())
    }
    val line = Json.num(params, "line", -1)
    val limit = Json.num(params, "limit", -1)
    if (line > 0 || limit > 0) {
        val lines = content.split("\n")
        val from = maxOf(0L, line - 1).toInt()
        val to = if (limit > 0)
            minOf(lines.size, from + limit.toInt()) else lines.size
        val sb = StringBuilder()
        for (i in from until to) {
            if (i > from) sb.append('\n')
            sb.append(lines[i])
        }
        content = sb.toString()
    }
    return Json.map("content", content)
}

@Throws(Exception::class)
internal fun AgentsController.writeGuestFile(
    params: Map<String, Any?>
) {
    if (params["content"] !is String) {
        throw AcpClient.AcpError(-32602,
            "fs/write_text_file without content")
    }
    val file = guestFile(Json.str(params, "path"))
    val parent = file.parentFile
    parent?.mkdirs()
    FileOutputStream(file).use { out ->
        out.write((Json.str(params, "content", "") ?: "")
            .toByteArray(StandardCharsets.UTF_8))
    }
}

@Throws(Exception::class)
internal fun AgentsController.createGuestTerminal(
    params: Map<String, Any?>
): Any? {
    val command = Json.str(params, "command", "") ?: ""
    val argv = ArrayList<String>()
    argv.add(command)
    val args = Json.arr(params, "args")
    if (args != null) {
        for (arg in args) argv.add(arg.toString())
    }
    val terminalCwd = Json.str(params, "cwd", AgentsController.cwd)
        ?: AgentsController.cwd
    val terminal = AgentsController.GuestTerminal()
    val limit = Json.num(params, "outputByteLimit", -1)
    if (limit > 0) {
        terminal.limit = minOf(limit, 4L * 1024 * 1024).toInt()
    }
    terminal.process = ProotLauncher.startProcess(activity,
        terminalCwd, argv)
    val id = "term-" + AgentsController.terminalCounter.incrementAndGet()
    AgentsController.guestTerminals[id] = terminal
    val reader = Thread({
        try {
            val input = terminal.process!!.inputStream
            val buffer = ByteArray(4096)
            var read = input.read(buffer)
            while (read > 0) {
                synchronized(terminal.output) {
                    terminal.output.append(String(buffer, 0, read,
                        StandardCharsets.UTF_8))
                    if (terminal.output.length > terminal.limit) {
                        terminal.output.delete(0,
                            terminal.output.length - terminal.limit)
                        terminal.truncated = true
                    }
                }
                read = input.read(buffer)
            }
        } catch (ignored: Exception) {
        }
        try {
            terminal.exitCode = terminal.process!!.waitFor()
        } catch (ignored: Exception) {
        }
    }, "agent-terminal")
    reader.isDaemon = true
    reader.start()
    val errReader = Thread {
        readLines(terminal.process!!.errorStream) { line ->
            synchronized(terminal.output) {
                terminal.output.append(
                    AgentsController.stripAnsi(line)).append('\n')
                if (terminal.output.length > terminal.limit) {
                    terminal.output.delete(0,
                        terminal.output.length - terminal.limit)
                    terminal.truncated = true
                }
            }
        }
    }
    errReader.isDaemon = true
    errReader.start()
    return Json.map("terminalId", id)
}

@Throws(AcpClient.AcpError::class)
internal fun AgentsController.requireTerminal(
    params: Map<String, Any?>
): AgentsController.GuestTerminal {
    val terminal = Json.str(params, "terminalId")?.let {
        AgentsController.guestTerminals[it]
    }
    if (terminal == null) {
        throw AcpClient.AcpError(-32602, "Unknown terminal")
    }
    return terminal
}

@Throws(AcpClient.AcpError::class)
internal fun AgentsController.guestTerminalOutput(
    params: Map<String, Any?>
): Any? {
    val terminal = requireTerminal(params)
    val snapshot: String
    val truncated: Boolean
    synchronized(terminal.output) {
        snapshot = terminal.output.toString()
        truncated = terminal.truncated
    }
    val result = Json.map("output", snapshot, "truncated", truncated)
    if (terminal.exitCode != null) {
        result["exitStatus"] = Json.map(
            "exitCode", terminal.exitCode!!.toLong(), "signal", null)
    }
    return result
}

@Throws(Exception::class)
internal fun AgentsController.waitGuestTerminal(
    params: Map<String, Any?>
): Any? {
    val terminal = requireTerminal(params)
    val exit = terminal.process!!.waitFor()
    terminal.exitCode = exit
    return Json.map("exitCode", exit.toLong(), "signal", null)
}

@Throws(AcpClient.AcpError::class)
internal fun AgentsController.killGuestTerminal(
    params: Map<String, Any?>
) {
    requireTerminal(params).process!!.destroy()
}

internal fun AgentsController.releaseGuestTerminal(
    params: Map<String, Any?>
) {
    val terminal = Json.str(params, "terminalId")?.let {
        AgentsController.guestTerminals.remove(it)
    }
    if (terminal != null && terminal.process != null) {
        terminal.process!!.destroy()
    }
}
