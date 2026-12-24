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
internal fun configure(context: Context, rootfs: File) {
    val tmp = RootfsInstaller.tmpDir(context)
    if (!tmp.exists()) tmp.mkdirs()
    chmod(tmp, 0x1C0) // 0700

    // resolv.conf di ubuntu-base adalah symlink ke stub systemd yang
    // tidak jalan di proot; ganti file biasa.
    val resolv = File(rootfs, "etc/resolv.conf")
    resolv.delete()
    writeFile(resolv, "nameserver 1.1.1.1\nnameserver 8.8.8.8\n")

    writeFile(File(rootfs, "etc/hostname"), "ubuntu\n")
    writeFile(
        File(rootfs, "etc/hosts"),
        "127.0.0.1 localhost ubuntu\n" +
            "::1 localhost ip6-localhost ip6-loopback\n"
    )

    // apt di proot fake-root gagal drop privilege ke user _apt.
    val aptConfDir = File(rootfs, "etc/apt/apt.conf.d")
    aptConfDir.mkdirs()
    writeFile(
        File(aptConfDir, "01-android-nosandbox"),
        "APT::Sandbox::User \"root\";\n"
    )

    // Direktori yang harus ada saat runtime.
    File(rootfs, "root").mkdirs()
    val guestTmp = File(rootfs, "tmp")
    guestTmp.mkdirs()
    chmod(guestTmp, 0x3FF) // 01777
    File(rootfs, "dev").mkdirs()
    File(rootfs, "proc").mkdirs()
    File(rootfs, "sys").mkdirs()
    File(rootfs, "run").mkdirs()

    ensureRuntimeConfigForRootfs(rootfs)
}

/**
 * Konfigurasi yang harus selalu ada di rootfs, termasuk rootfs lama
 * dari versi app sebelumnya. Dipanggil saat install dan setiap
 * session dimulai, idempoten.
 */
internal fun ensureRuntimeConfigForContext(context: Context) {
    try {
        ensureRuntimeConfigForRootfs(RootfsInstaller.rootfsDir(context))
    } catch (ignored: IOException) {
        // Session tetap boleh jalan walau patch kecil ini gagal.
    }
}

@Throws(IOException::class)
internal fun ensureRuntimeConfigForRootfs(rootfs: File) {
    if (!rootfs.isDirectory) return
    ensureAndroidGroups(File(rootfs, "etc/group"))
    ensureBashPrompt(File(rootfs, "root/.bashrc"))
}

/**
 * Proses di proot fake-root tetap membawa supplementary group Android
 * (3003=inet, 9997=everybody, gid cache/shared app, dst). Tanpa entri
 * di /etc/group, bash mencetak "groups: cannot find name for group ID"
 * setiap login. Daftarkan nama untuk gid-gid itu.
 */
@Throws(IOException::class)
internal fun ensureAndroidGroups(groupFile: File) {
    val uid = Process.myUid()
    var appId = uid % 100000
    if (appId >= 10000) appId -= 10000

    val wanted = linkedMapOf(
        "sdcard_rw" to 1015,
        "media_rw" to 1023,
        "inet" to 3003,
        "net_raw" to 3004,
        "net_admin" to 3005,
        "everybody" to 9997,
        "app" to uid,
        "app_cache" to 20000 + appId,
        "app_ext" to 30000 + appId,
        "app_ext_cache" to 40000 + appId,
        "app_shared" to 50000 + appId
    )

    val existing = if (groupFile.isFile) readFile(groupFile) else ""
    val existingGids = HashSet<Int>()
    val existingNames = HashSet<String>()
    for (line in existing.split("\n")) {
        val parts = line.split(":")
        if (parts.size >= 3) {
            existingNames.add(parts[0])
            try {
                existingGids.add(parts[2].trim().toInt())
            } catch (ignored: NumberFormatException) {
            }
        }
    }

    val append = StringBuilder()
    for ((key, gid) in wanted) {
        if (existingGids.contains(gid)) continue
        var name = key
        if (existingNames.contains(name)) name = name + "_android"
        append.append(name).append(":x:").append(gid).append(":\n")
    }
    if (append.isEmpty()) return

    val prefix = if (existing.isEmpty() || existing.endsWith("\n")) {
        ""
    } else {
        "\n"
    }
    FileOutputStream(groupFile, true).use { os ->
        os.write((prefix + append).toByteArray(StandardCharsets.UTF_8))
    }
}

/**
 * Hostname kernel Android adalah "localhost" dan tidak bisa diganti
 * tanpa root, jadi prompt bash diset eksplisit ke root@ubuntu.
 */
@Throws(IOException::class)
internal fun ensureBashPrompt(bashrc: File) {
    val marker = "# UbuntuTerminal prompt"
    val existing = if (bashrc.isFile) readFile(bashrc) else ""
    if (existing.contains(marker)) return
    bashrc.parentFile?.mkdirs()
    val block = "\n" + marker + "\n" +
        "export HOSTNAME=ubuntu\n" +
        "PS1='\\[\\e[01;32m\\]root@ubuntu\\[\\e[00m\\]" +
        ":\\[\\e[01;34m\\]\\w\\[\\e[00m\\]# '\n"
    FileOutputStream(bashrc, true).use { os ->
        os.write(block.toByteArray(StandardCharsets.UTF_8))
    }
}

@Throws(IOException::class)
internal fun readFile(file: File): String =
    file.readText(StandardCharsets.UTF_8)
