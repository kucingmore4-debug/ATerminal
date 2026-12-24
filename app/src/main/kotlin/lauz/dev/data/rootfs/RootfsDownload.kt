package lauz.dev.data.rootfs

import android.content.Context
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import lauz.dev.data.toolchain.Toolchain
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

@Throws(IOException::class)
internal fun download(version: RootfsInstaller.Version, dest: File, progress: RootfsInstaller.Progress) {
    val conn = URL(version.url()).openConnection() as HttpURLConnection
    conn.connectTimeout = 30_000
    conn.readTimeout = 60_000
    conn.setRequestProperty("User-Agent", "ATerminal/9.16")
    val code = conn.responseCode
    if (code != HttpURLConnection.HTTP_OK) {
        throw IOException(
            "Download failed, HTTP $code from ${version.url()}"
        )
    }
    var total = conn.contentLengthLong
    if (total <= 0) total = version.sizeBytes
    var done = 0L
    val startMs = System.currentTimeMillis()
    var lastMs = startMs
    var lastDone = 0L
    var speed = 0.0
    try {
        conn.inputStream.use { input ->
            FileOutputStream(dest).use { os ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    if (RootfsInstaller.cancelRequested) throw IOException("Cancelled")
                    os.write(buf, 0, read)
                    done += read
                    val now = System.currentTimeMillis()
                    if (now - lastMs >= 150 || done == total) {
                        val inst = (done - lastDone) * 1000.0 /
                            max(1L, now - lastMs)
                        speed = if (speed == 0.0) inst
                        else speed * 0.7 + inst * 0.3
                        lastMs = now
                        lastDone = done
                        val e = RootfsInstaller.Event("download")
                        e.done = done
                        e.total = total
                        e.percent = if (total > 0) {
                            (done * 100 / total).toInt()
                        } else {
                            -1
                        }
                        e.speedPerSec = speed
                        e.etaSec = if (speed > 0 && total > done) {
                            ((total - done) / speed).toLong()
                        } else {
                            -1
                        }
                        e.detail =
                            "Downloading ${version.label()} (arm64)"
                        progress.onEvent(e)
                    }
                }
            }
        }
    } finally {
        conn.disconnect()
    }
}

@Throws(Exception::class)
internal fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    FileInputStream(file).use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            digest.update(buf, 0, read)
        }
    }
    val sb = StringBuilder()
    for (b in digest.digest()) sb.append(String.format("%02x", b))
    return sb.toString()
}

@Throws(IOException::class)
internal fun writeFile(file: File, content: String) {
    file.parentFile?.mkdirs()
    FileOutputStream(file).use { os ->
        os.write(content.toByteArray(StandardCharsets.UTF_8))
    }
}

internal fun chmod(file: File, mode: Int) {
    try {
        Os.chmod(file.absolutePath, mode)
    } catch (ignored: ErrnoException) {
    }
}
