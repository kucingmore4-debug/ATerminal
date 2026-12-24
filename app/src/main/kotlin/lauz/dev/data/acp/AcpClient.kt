package lauz.dev.data.acp

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import lauz.dev.core.json.Json

/**
 * Client Agent Client Protocol (ACP) v1: JSON-RPC 2.0
 * newline-delimited lewat stdin/stdout proses agent.
 * Tidak tahu apa-apa soal Android/proot, jadi bisa diuji di JVM.
 */
class AcpClient(input: InputStream, output: OutputStream,
                private val listener: Listener) {

    interface Listener {
        /** Notifikasi dari agent, mis. session/update. */
        fun onNotification(method: String, params: Map<String, Any?>)

        /**
         * Request dari agent ke client (permission, fs, terminal).
         * Kembalikan result, atau lempar AcpError untuk error response.
         * Dipanggil dari thread reader; jangan blokir lama di UI thread.
         */
        @Throws(Exception::class)
        fun onRequest(method: String, params: Map<String, Any?>): Any?

        /** Proses agent mati / stream tertutup. */
        fun onClosed(reason: String)
    }

    interface Callback {
        fun onResult(result: Map<String, Any?>)

        fun onError(code: Int, message: String, data: Any?)
    }

    class AcpError(@JvmField val code: Int, message: String?,
                   @JvmField val data: Any?) : Exception(message) {

        constructor(code: Int, message: String?) : this(code, message, null)
    }

    private val reader = BufferedReader(
        InputStreamReader(input, StandardCharsets.UTF_8))
    private val writer = BufferedWriter(
        OutputStreamWriter(output, StandardCharsets.UTF_8))
    private val nextId = AtomicLong(1)
    private val pending = ConcurrentHashMap<Long, Callback>()

    @Volatile
    private var closed = false

    @Volatile
    private var lastStderr = ""

    init {
        val thread = Thread({ readLoop() }, "acp-reader")
        thread.isDaemon = true
        thread.start()
    }

    /** Catat baris stderr terakhir agent untuk pesan error. */
    fun noteStderr(line: String?) {
        if (line != null && line.trim().isNotEmpty()) lastStderr = line.trim()
    }

    fun isClosed(): Boolean = closed

    fun request(method: String, params: Map<String, Any?>?,
                callback: Callback) {
        if (closed) {
            callback.onError(-32000, closedMessage(), null)
            return
        }
        val id = nextId.getAndIncrement()
        pending[id] = callback
        try {
            send(Json.map("jsonrpc", "2.0", "id", id, "method", method,
                "params", params ?: Json.map()))
        } catch (e: IOException) {
            pending.remove(id)
            callback.onError(-32000, e.message.toString(), null)
        }
    }

    fun notify(method: String, params: Map<String, Any?>?) {
        if (closed) return
        try {
            send(Json.map("jsonrpc", "2.0", "method", method,
                "params", params ?: Json.map()))
        } catch (ignored: IOException) {
            // Reader loop akan melaporkan penutupan.
        }
    }

    fun close() {
        if (closed) return
        closed = true
        try {
            writer.close()
        } catch (ignored: IOException) {
        }
        try {
            reader.close()
        } catch (ignored: IOException) {
        }
        failPending("Agent connection closed")
    }

    private fun closedMessage(): String =
        if (lastStderr.isEmpty()) {
            "Agent process stopped"
        } else {
            "Agent process stopped: " + lastStderr
        }

    @Synchronized
    @Throws(IOException::class)
    private fun send(message: Map<String, Any?>) {
        writer.write(Json.stringify(message))
        writer.write("\n")
        writer.flush()
    }

    private fun readLoop() {
        var reason = "Agent process stopped"
        try {
            while (true) {
                val line = reader.readLine() ?: break
                if (line.trim().isEmpty()) continue
                val message = try {
                    Json.parseObject(line)
                } catch (e: Exception) {
                    // Baris bukan JSON (log agent bocor ke stdout), abaikan.
                    continue
                }
                try {
                    dispatch(message)
                } catch (ignored: Exception) {
                    // Satu update/callback rusak tidak boleh membunuh
                    // koneksi dan menggantungkan prompt selamanya.
                }
            }
        } catch (e: IOException) {
            reason = "Agent connection lost: " + e.message
        }
        val wasClosed = closed
        closed = true
        failPending(closedMessage())
        if (!wasClosed) listener.onClosed(reason)
    }

    private fun dispatch(message: Map<String, Any?>) {
        val method = Json.str(message, "method")
        val idValue = message["id"]
        if (method == null) {
            // Response untuk request kita.
            if (idValue !is Number) return
            val callback = pending.remove(idValue.toLong()) ?: return
            val error = Json.obj(message, "error")
            if (error != null) {
                callback.onError(
                    Json.num(error, "code", -32000).toInt(),
                    Json.str(error, "message", "Agent error") ?: "Agent error",
                    error["data"])
            } else {
                val result = Json.obj(message, "result")
                callback.onResult(result ?: Json.map())
            }
            return
        }
        val params = Json.obj(message, "params") ?: Json.map()
        if (idValue == null) {
            listener.onNotification(method, params)
            return
        }
        // Request dari agent; jawab di thread terpisah supaya
        // reader tetap mengalir (permission menunggu user).
        val thread = Thread({
            try {
                val result = listener.onRequest(method, params)
                send(Json.map("jsonrpc", "2.0", "id", idValue,
                    "result", result ?: Json.map()))
            } catch (e: AcpError) {
                sendError(idValue, e.code, e.message, e.data)
            } catch (e: Exception) {
                sendError(idValue, -32603, e.message.toString(), null)
            }
        }, "acp-request")
        thread.isDaemon = true
        thread.start()
    }

    private fun sendError(id: Any?, code: Int, message: String?, data: Any?) {
        try {
            val error = Json.map("code", code, "message", message)
            if (data != null) error["data"] = data
            send(Json.map("jsonrpc", "2.0", "id", id, "error", error))
        } catch (ignored: IOException) {
        }
    }

    private fun failPending(message: String) {
        for (entry in pending.entries) {
            if (pending.remove(entry.key) != null) {
                entry.value.onError(-32000, message, null)
            }
        }
    }
}
