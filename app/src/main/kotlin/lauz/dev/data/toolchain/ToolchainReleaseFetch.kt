package lauz.dev.data.toolchain

import android.content.Context
import android.content.SharedPreferences
import lauz.dev.core.json.Json
import lauz.dev.data.rootfs.ProotLauncher
import lauz.dev.data.rootfs.RootfsInstaller
import lauz.dev.data.rootfs.TarExtractor
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Throws(IOException::class)
internal fun fetchFromApi(component: Toolchain.Component): MutableList<Toolchain.Release> {
    val conn = open(
        "https://api.github.com/repos/" + component.repo +
            "/releases?per_page=30"
    )
    conn.setRequestProperty("Accept", "application/vnd.github+json")
    val code = conn.responseCode
    if (code == 403 || code == 429) {
        val remaining = conn.getHeaderField("X-RateLimit-Remaining")
        conn.disconnect()
        throw IOException(
            "GitHub rate limit" +
                (if (remaining == "0") " reached" else "") +
                " while checking " + component.label + " releases" +
                ". Wait a few minutes, then check for updates again."
        )
    }
    if (code != HttpURLConnection.HTTP_OK) {
        conn.disconnect()
        throw IOException(
            "GitHub replied HTTP $code while checking " +
                component.label + " releases."
        )
    }
    val text = try {
        conn.inputStream.use { readAll(it) }
    } finally {
        conn.disconnect()
    }
    val parsed = Json.parse(text)
    val out = ArrayList<Toolchain.Release>()
    if (parsed !is List<*>) return out
    for (item in parsed) {
        if (item !is Map<*, *>) continue
        @Suppress("UNCHECKED_CAST")
        val release = item as Map<String, Any?>
        if (Json.bool(release, "draft", false)) continue
        if (Json.bool(release, "prerelease", false)) continue
        val tag = Json.str(release, "tag_name")
        if (tag.isNullOrEmpty()) continue
        val wanted = component.assetName(tag)
        val assets = Json.arr(release, "assets") ?: continue
        for (assetItem in assets) {
            if (assetItem !is Map<*, *>) continue
            @Suppress("UNCHECKED_CAST")
            val asset = assetItem as Map<String, Any?>
            if (wanted != Json.str(asset, "name")) continue
            val digest = Json.str(asset, "digest")
            val sha = if (digest != null &&
                digest.startsWith("sha256:")
            ) {
                digest.substring("sha256:".length)
            } else {
                null
            }
            out.add(
                Toolchain.Release(
                    component, tag, wanted,
                    Json.str(
                        asset, "browser_download_url",
                        component.downloadUrl(tag)
                    ) ?: component.downloadUrl(tag),
                    Json.num(asset, "size", -1), sha
                )
            )
        }
    }
    return out
}

/** Fallback tanpa API: judul entry feed atom adalah tag rilis. */
@Throws(IOException::class)
internal fun fetchFromAtom(component: Toolchain.Component): MutableList<Toolchain.Release> {
    val conn = open(
        "https://github.com/" + component.repo + "/releases.atom"
    )
    if (conn.responseCode != HttpURLConnection.HTTP_OK) {
        val code = conn.responseCode
        conn.disconnect()
        throw IOException("HTTP $code")
    }
    val text = try {
        conn.inputStream.use { readAll(it) }
    } finally {
        conn.disconnect()
    }
    val out = ArrayList<Toolchain.Release>()
    val matcher = Pattern
        .compile(
            "<entry>.*?<title>([^<]+)</title>", Pattern.DOTALL
        )
        .matcher(text)
    while (matcher.find() && out.size < 30) {
        val tag = matcher.group(1)!!.trim()
        if (tag.isEmpty() || tag.contains(" ")) continue
        out.add(
            Toolchain.Release(
                component, tag, component.assetName(tag),
                component.downloadUrl(tag), -1, null
            )
        )
    }
    return out
}

@Throws(IOException::class)
internal fun open(url: String): HttpURLConnection {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.connectTimeout = 30_000
    conn.readTimeout = 60_000
    conn.setRequestProperty("User-Agent", "ATerminal/9.16")
    return conn
}

@Throws(IOException::class)
internal fun readAll(input: InputStream): String =
    input.readBytes().toString(StandardCharsets.UTF_8)

// ---------- install ----------
