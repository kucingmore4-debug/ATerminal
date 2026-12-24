package lauz.dev.ui.agents

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import lauz.dev.core.json.Json

// ---------- fetch daftar model provider ----------

internal class ModelsHttpException(
    internal val code: Int, url: String
) : Exception("HTTP " + code + " from " + url)

/**
 * Normalisasi Base URL tempelan user: buang trailing slash dan
 * suffix /models atau /chat/completions supaya tinggal base-nya.
 */
internal fun AgentsController.normalizeProviderBaseUrl(
    baseUrl: String?
): String {
    var url = baseUrl?.trim() ?: ""
    var changed = true
    while (changed) {
        changed = false
        while (url.endsWith("/")) {
            url = url.substring(0, url.length - 1)
            changed = true
        }
        val lower = url.lowercase(Locale.ROOT)
        if (lower.endsWith("/chat/completions")) {
            url = url.substring(0,
                url.length - "/chat/completions".length)
            changed = true
        } else if (lower.endsWith("/models")) {
            url = url.substring(0, url.length - "/models".length)
            changed = true
        }
    }
    return url
}

/** True bila segmen path terakhir base sudah versi, mis. /v1. */
internal fun AgentsController.hasVersionSegment(base: String): Boolean {
    val scheme = base.indexOf("://")
    val path = if (scheme >= 0) base.indexOf('/', scheme + 3) else -1
    if (path < 0) return false
    val last = base.substring(base.lastIndexOf('/') + 1)
        .lowercase(Locale.ROOT)
    return last.matches(Regex("v[0-9]+.*"))
}

internal fun AgentsController.contextValue(value: Any?): String {
    if (value is Number) {
        val number = value.toLong()
        return if (number > 0) number.toString() else ""
    }
    if (value is String) {
        return try {
            val number = value.trim().toLong()
            if (number > 0) number.toString() else ""
        } catch (ignored: NumberFormatException) {
            ""
        }
    }
    return ""
}

/** Context model dari berbagai nama field server OpenAI-compatible. */
internal fun AgentsController.modelContext(
    model: Map<String, Any?>
): String {
    var ctx = contextValue(model["context_length"])
    if (ctx.isNotEmpty()) return ctx
    val topProvider = Json.obj(model, "top_provider")
    if (topProvider != null) {
        ctx = contextValue(topProvider["context_length"])
        if (ctx.isNotEmpty()) return ctx
    }
    for (key in arrayOf("context_window",
        "max_context_length", "max_model_len")) {
        ctx = contextValue(model[key])
        if (ctx.isNotEmpty()) return ctx
    }
    return ""
}

internal fun AgentsController.fetchModelsBody(
    url: String, key: String
): String {
    val conn = URL(url).openConnection() as HttpURLConnection
    try {
        conn.connectTimeout = 10000
        conn.readTimeout = 15000
        if (key.isNotEmpty() && !key.startsWith("{env:")) {
            conn.setRequestProperty("Authorization", "Bearer " + key)
        }
        val code = conn.responseCode
        val stream = if (code in 200 until 300)
            conn.inputStream else conn.errorStream
        val body = String(readAll(stream), StandardCharsets.UTF_8)
        if (code < 200 || code >= 300) {
            throw ModelsHttpException(code, url)
        }
        return body
    } finally {
        conn.disconnect()
    }
}

/** GET <baseURL>/models; hasil [id, context]. */
internal fun AgentsController.fetchProviderModels(
    baseUrl: String, key: String
): List<Array<String>> {
    val base = normalizeProviderBaseUrl(baseUrl)
    val candidates = ArrayList<String>()
    candidates.add(base + "/models")
    var body: String? = null
    var i = 0
    while (i < candidates.size) {
        try {
            body = fetchModelsBody(candidates[i], key)
            break
        } catch (e: ModelsHttpException) {
            // Base tanpa /v1 yang 404: coba sekali <base>/v1/models.
            if (e.code == 404 && i == 0 && !hasVersionSegment(base)) {
                candidates.add(base + "/v1/models")
                i++
                continue
            }
            throw e
        }
    }
    val parsed = Json.parseObject(checkNotNull(body))
    val data = Json.arr(parsed, "data")
    val byId = LinkedHashMap<String, Array<String>>()
    if (data != null) {
        for (item in data) {
            val model = Json.obj(item) ?: continue
            val id = Json.str(model, "id", "") ?: ""
            if (id.isEmpty()) continue
            val ctx = modelContext(model)
            val previous = byId[id]
            if (previous == null) {
                byId[id] = arrayOf(id, ctx)
            } else if (previous[1].isEmpty() && ctx.isNotEmpty()) {
                previous[1] = ctx
            }
        }
    }
    return ArrayList(byId.values)
}

internal fun AgentsController.readAll(stream: InputStream?): ByteArray {
    if (stream == null) return ByteArray(0)
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val read = stream.read(buffer)
        if (read == -1) break
        out.write(buffer, 0, read)
        if (out.size() > 4 * 1024 * 1024) break
    }
    return out.toByteArray()
}
