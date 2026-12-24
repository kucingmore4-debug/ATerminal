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

@Throws(Exception::class)
internal fun installInternal(
    context: Context, releases: List<Toolchain.Release>, progress: Toolchain.Progress
) {
    if (RootfsInstaller.isBusy()) {
        throw IOException(
            "An Ubuntu install/delete is running. " +
                "Wait for it to finish, then try again."
        )
    }
    if (!RootfsInstaller.isInstalled(context)) {
        throw IOException(
            "Install Ubuntu first — the toolchain is installed " +
                "inside the Ubuntu rootfs."
        )
    }
    Toolchain.cancelRequested = false
    // Preflight ruang: Toolchain.NDK r30 archive 160 MB jadi 1,58 GB setelah
    // ekstrak, dan toolchain lama tetap disimpan sampai swap.
    // Tanpa cek ini install gagal di tengah ekstrak setelah
    // download ratusan MB.
    var needed = 0L
    for (r in releases) {
        val archive = if (r.sizeBytes > 0) {
            r.sizeBytes
        } else if (r.component.id == "ndk") {
            160_000_000L
        } else {
            9_000_000L
        }
        needed += archive * 11
    }
    val free = context.filesDir.usableSpace
    if (free > 0 && free < needed) {
        throw IOException(
            "Not enough storage for the toolchain: " +
                "needs about " +
                RootfsInstaller.formatStorage(needed) +
                " free (download + extracted toolchain; the old " +
                "toolchain is kept until the new one is ready), only " +
                RootfsInstaller.formatStorage(free) +
                " available. Free up space and try again."
        )
    }
    var totalBytes = 0L
    for (r in releases) {
        totalBytes += if (r.sizeBytes > 0) r.sizeBytes else 10_000_000L
    }
    var doneBytes = 0L
    ensureGuestTools(context, progress)
    for (release in releases) {
        Toolchain.checkCancelled()
        val weight = if (release.sizeBytes > 0) {
            release.sizeBytes
        } else {
            10_000_000L
        }
        installOne(
            context, release, progress, doneBytes, weight, totalBytes
        )
        doneBytes += weight
    }
    val done = Toolchain.Event("done", null)
    done.percent = 100
    done.detail = "Toolchain ready in /opt/toolchain"
    progress.onEvent(done)
}

internal fun overallPercent(
    doneBytes: Long, weight: Long, totalBytes: Long,
    fraction: Double
): Int {
    if (totalBytes <= 0) return -1
    val overall = (doneBytes + weight * fraction) / totalBytes
    return max(0, min(100, (overall * 100).roundToInt()))
}

@Throws(Exception::class)
internal fun installOne(
    context: Context, release: Toolchain.Release, progress: Toolchain.Progress,
    doneBytes: Long, weight: Long, totalBytes: Long
) {
    val component = release.component
    val tmp = RootfsInstaller.tmpDir(context)
    if (!tmp.exists()) tmp.mkdirs()
    val archive = File(tmp, "toolchain-" + component.id + ".tar.xz")
    val base = Toolchain.toolchainDir(context)
    val staging = File(base, ".staging-" + component.id)
    val old = File(base, ".old-" + component.id)
    val target = Toolchain.componentDir(context, component)
    var swapped = false
    try {
        download(
            release, archive, progress, doneBytes, weight, totalBytes
        )
        Toolchain.checkCancelled()

        val verify = Toolchain.Event("verify", component)
        verify.detail = "Verifying ${release.label()}…"
        verify.percent =
            overallPercent(doneBytes, weight, totalBytes, 0.56)
        progress.onEvent(verify)
        if (release.sizeBytes > 0 &&
            archive.length() != release.sizeBytes
        ) {
            throw IOException(
                "Download size for ${release.label()} " +
                    "mismatch: got ${archive.length()} " +
                    "bytes, expected ${release.sizeBytes} " +
                    "bytes. Try again."
            )
        }
        val expectedSha = release.sha256
        if (!expectedSha.isNullOrEmpty()) {
            val sha = Toolchain.sha256(archive)
            if (!expectedSha.equals(sha, ignoreCase = true)) {
                throw IOException(
                    "SHA256 for ${release.label()} " +
                        "does not match GitHub. File discarded — " +
                        "try again."
                )
            }
        }
        Toolchain.checkCancelled()

        TarExtractor.deleteRecursive(staging)
        staging.mkdirs()
        extractGuest(
            context, release, archive, staging, progress,
            doneBytes, weight, totalBytes
        )
        Toolchain.checkCancelled()

        for (required in component.requiredFiles()) {
            if (!File(staging, required).exists()) {
                throw IOException(
                    "Extracted ${release.label()} " +
                        "does not contain $required" +
                        ". Existing toolchain unchanged."
                )
            }
        }
        Toolchain.writeFile(
            File(staging, ".toolchain-version"), release.tag + "\n"
        )
        Toolchain.checkCancelled()

        val finish = Toolchain.Event("finish", component)
        finish.detail = "Installing ${release.label()} to " +
            component.guestDir() + "…"
        finish.percent =
            overallPercent(doneBytes, weight, totalBytes, 0.98)
        progress.onEvent(finish)
        base.mkdirs()
        TarExtractor.deleteRecursive(old)
        var movedOld = false
        if (target.exists()) {
            if (!target.renameTo(old)) {
                throw IOException(
                    "Could not move the old " + component.label +
                        "; existing toolchain unchanged."
                )
            }
            movedOld = true
        }
        if (!staging.renameTo(target)) {
            if (movedOld && !target.exists()) old.renameTo(target)
            throw IOException(
                "Could not install ${release.label()} to " +
                    component.guestDir() +
                    "; previous version restored."
            )
        }
        swapped = true
        TarExtractor.deleteRecursive(old)
    } finally {
        archive.delete()
        if (!swapped) TarExtractor.deleteRecursive(staging)
    }
}

@Throws(IOException::class)
internal fun download(
    release: Toolchain.Release, dest: File, progress: Toolchain.Progress,
    doneBytes: Long, weight: Long, totalBytes: Long
) {
    val conn = open(release.url)
    val code = conn.responseCode
    if (code == 403 || code == 429) {
        conn.disconnect()
        throw IOException(
            "GitHub rejected the ${release.label()} download" +
                " (HTTP $code, likely rate limited). " +
                "Wait a few minutes and try again."
        )
    }
    if (code != HttpURLConnection.HTTP_OK) {
        conn.disconnect()
        throw IOException(
            "Downloading ${release.label()} failed, HTTP $code."
        )
    }
    var total = conn.contentLengthLong
    if (total <= 0) total = release.sizeBytes
    var done = 0L
    var lastMs = System.currentTimeMillis()
    var lastDone = 0L
    var speed = 0.0
    try {
        conn.inputStream.use { input ->
            FileOutputStream(dest).use { os ->
                val buf = ByteArray(128 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    Toolchain.checkCancelled()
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
                        val e = Toolchain.Event("download", release.component)
                        e.done = done
                        e.total = total
                        val fraction = if (total > 0) {
                            0.55 * done / total
                        } else {
                            0.0
                        }
                        e.percent = overallPercent(
                            doneBytes, weight, totalBytes, fraction
                        )
                        e.speedPerSec = speed
                        e.etaSec = if (speed > 0 && total > done) {
                            ((total - done) / speed).toLong()
                        } else {
                            -1
                        }
                        e.detail = "Downloading ${release.label()} " +
                            "(aarch64-linux-gnu)"
                        progress.onEvent(e)
                    }
                }
            }
        }
    } finally {
        conn.disconnect()
    }
}

/** Pastikan guest punya tar + xz; pasang lewat apt bila belum. */
@Throws(Exception::class)
internal fun ensureGuestTools(context: Context, progress: Toolchain.Progress) {
    val e = Toolchain.Event("prepare", null)
    e.detail = "Preparing tar + xz in Ubuntu…"
    e.percent = 0
    progress.onEvent(e)
    val script =
        "if command -v tar >/dev/null && command -v xz >/dev/null; " +
            "then echo TOOLS-OK; " +
            "else export DEBIAN_FRONTEND=noninteractive; " +
            "apt-get update -qq && apt-get install -y -qq tar xz-utils " +
            "&& echo TOOLS-OK; fi"
    val output = StringBuilder()
    val errTail = StringBuilder()
    val exit = runGuest(context, script, { line ->
        synchronized(output) { output.append(line).append('\n') }
    }, errTail)
    Toolchain.checkCancelled()
    if (exit != 0 || !output.toString().contains("TOOLS-OK")) {
        // Error apt (lock dpkg, mirror, DNS) ada di stderr.
        var detail = Toolchain.tail(errTail.toString(), 600)
        if (detail.isEmpty()) detail = Toolchain.tail(output.toString(), 600)
        throw IOException(
            "Could not prepare tar + xz in Ubuntu " +
                "(exit $exit). Check your connection/apt and try again.\n" +
                detail
        )
    }
}

@Throws(Exception::class)
internal fun extractGuest(
    context: Context, release: Toolchain.Release, archive: File,
    staging: File, progress: Toolchain.Progress, doneBytes: Long,
    weight: Long, totalBytes: Long
) {
    val component = release.component
    val guestArchive = "/tmp/" + archive.name
    val guestStaging = "/opt/toolchain/.staging-" + component.id

    val counting = Toolchain.Event("extract", component)
    counting.detail = "Counting contents of ${release.label()}…"
    counting.percent =
        overallPercent(doneBytes, weight, totalBytes, 0.57)
    progress.onEvent(counting)
    val countOut = StringBuilder()
    val countExit = runGuest(
        context,
        "set -o pipefail; tar -tJf $guestArchive | wc -l"
    ) { line ->
        synchronized(countOut) { countOut.append(line) }
    }
    Toolchain.checkCancelled()
    var totalEntries = 0L
    try {
        totalEntries = countOut.toString().trim().toLong()
    } catch (ignored: NumberFormatException) {
    }
    if (countExit != 0 || totalEntries <= 0) {
        throw IOException(
            "Archive ${release.label()} " +
                "could not be read by tar/xz (exit $countExit" +
                "). Existing toolchain unchanged."
        )
    }

    val totalFinal = totalEntries
    val startMs = System.currentTimeMillis()
    var count = 0L
    var lastSent = 0L
    val script = "mkdir -p $guestStaging" +
        " && tar -xJvf $guestArchive" +
        " -C $guestStaging --strip-components=1"
    val errTail = StringBuilder()
    val exit = runGuest(context, script, { line ->
        count++
        val now = System.currentTimeMillis()
        if (now - lastSent >= 120 || count >= totalFinal) {
            lastSent = now
            val e = Toolchain.Event("extract", component)
            e.done = count
            e.total = totalFinal
            val fraction = 0.57 + 0.40 * min(
                1.0, count.toDouble() / totalFinal
            )
            e.percent = overallPercent(
                doneBytes, weight, totalBytes, fraction
            )
            val elapsed = max(0.001, (now - startMs) / 1000.0)
            e.speedPerSec = count / elapsed
            e.etaSec = if (e.speedPerSec > 0 && totalFinal > count) {
                ((totalFinal - count) / e.speedPerSec).toLong()
            } else {
                -1
            }
            val name = line.trim()
            val slash = name.indexOf('/')
            e.currentName =
                if (slash >= 0) name.substring(slash + 1) else name
            e.detail = "Extracting ${release.label()}…"
            progress.onEvent(e)
        }
    }, errTail)
    Toolchain.checkCancelled()
    if (exit != 0) {
        throw IOException(
            "Extracting ${release.label()} failed " +
                "(exit $exit). Existing toolchain unchanged.\n" +
                Toolchain.tail(errTail.toString(), 600)
        )
    }
}

@Throws(Exception::class)
internal fun runGuest(
    context: Context, script: String, sink: Toolchain.LineSink
): Int = runGuest(context, script, sink, StringBuilder())

/** Jalankan bash guest, stdout per baris ke sink, stderr ditampung. */
@Throws(Exception::class)
internal fun runGuest(
    context: Context, script: String, sink: Toolchain.LineSink,
    errTail: StringBuilder
): Int {
    val process = ProotLauncher.startProcess(
        context, "/root", listOf("/bin/bash", "-lc", script)
    )
    Toolchain.guestProcess = process
    val errThread = Thread({
        try {
            BufferedReader(
                InputStreamReader(
                    process.errorStream, StandardCharsets.UTF_8
                )
            ).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    synchronized(errTail) {
                        errTail.append(line).append('\n')
                        if (errTail.length > 8192) {
                            errTail.delete(0, errTail.length - 8192)
                        }
                    }
                }
            }
        } catch (ignored: IOException) {
        }
    }, "toolchain-stderr")
    errThread.start()
    BufferedReader(
        InputStreamReader(process.inputStream, StandardCharsets.UTF_8)
    ).use { reader ->
        while (true) {
            val line = reader.readLine() ?: break
            if (Toolchain.cancelRequested) {
                process.destroy()
                break
            }
            sink.onLine(line)
        }
    }
    val exit = process.waitFor()
    errThread.join(2000)
    if (Toolchain.guestProcess === process) Toolchain.guestProcess = null
    return exit
}
