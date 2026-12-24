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

/**
 * Download + pasang rootfs Ubuntu Base arm64 ke
 * filesDir/rootfs/Ubuntu/filesystem. Folder rootfs/Ubuntu adalah wadah
 * distro yang diekspos DocumentsProvider, filesystem adalah root Ubuntu.
 * Versi dan SHA256 dipin supaya hasil install bisa diverifikasi.
 */
class RootfsInstaller private constructor() {

    /** Satu versi Ubuntu Base arm64 yang bisa dipilih user. */
    class Version(
        @JvmField val id: String,
        @JvmField val point: String,
        @JvmField val codename: String,
        @JvmField val kind: String,
        @JvmField val support: String,
        @JvmField val desc: String,
        @JvmField val sizeBytes: Long,
        @JvmField val fileName: String,
        @JvmField val dirUrl: String,
        @JvmField val sha256: String,
        @JvmField val recommended: Boolean
    ) {
        fun label(): String = "Ubuntu $point" + if (kind == "LTS") " LTS" else ""

        fun url(): String = dirUrl + fileName
    }

    /** Event progress install yang kaya untuk layout baru. */
    class Event(@JvmField var stage: String) {
        @JvmField var detail: String = ""
        @JvmField var percent: Int = -1
        @JvmField var done: Long = 0
        @JvmField var total: Long = 0
        @JvmField var speedPerSec: Double = 0.0
        @JvmField var etaSec: Long = -1
        @JvmField var currentName: String = ""
    }

    fun interface Progress {
        fun onEvent(event: Event)

    }

    companion object {
        internal const val BASE =
            "https://cdimage.ubuntu.com/ubuntu-base/releases/"

        @JvmField
        val VERSIONS: Array<Version> = arrayOf(
            Version(
                "22.04", "22.04.5", "Jammy Jellyfish", "LTS",
                "Security updates until 2027",
                "Older packages, good for legacy compatibility",
                27671306L, "ubuntu-base-22.04.5-base-arm64.tar.gz",
                BASE + "22.04/release/",
                "075d4abd2817a5023ab0a82f5cb314c5ec0aa64a9c0b40fd3154ca3bfdae979f",
                false
            ),
            Version(
                "24.04", "24.04.5", "Noble Numbat", "LTS",
                "Security updates until 2029",
                "Most stable for coding agents — recommended",
                29936675L, "ubuntu-base-24.04.5-base-arm64.tar.gz",
                BASE + "24.04/release/",
                "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2",
                true
            ),
            Version(
                "25.10", "25.10", "Questing Quokka", "Regular",
                "Short support, about 9 months",
                "Newer packages than 24.04, for a fresher system",
                35157817L, "ubuntu-base-25.10-base-arm64.tar.gz",
                BASE + "25.10/release/",
                "11534a7d4d94db63e7c65d6012b8696abdd6cf14b4efde01c6b1da196b77bc3b",
                false
            ),
            Version(
                "26.04", "26.04.1", "Resolute Raccoon", "LTS",
                "Security updates until 2031",
                "Newest LTS — freshest packages with long support",
                35092106L, "ubuntu-base-26.04.1-base-arm64.tar.gz",
                BASE + "26.04/release/",
                "5a1906794ced63a71a8119c3f211ef5f0bbe0a243001b4bbd41fdf80c5b219fd",
                false
            ),
            Version(
                "26.10", "26.10", "Stonking Stingray", "Regular",
                "Short support, about 9 months",
                "Latest regular release, very new packages",
                36245313L, "ubuntu-base-26.10-base-arm64.tar.gz",
                BASE + "26.10/release/",
                "8b7ea4ed71a92873f7f4e260a3defe0d9ed85cb69c0155b12414208f79fa0f2d",
                false
            ),
            Version(
                "27.04", "27.04 snapshot2", "Tenacious Tahr", "Development",
                "Unreleased — may change or break",
                "Development snapshot, for testing only",
                33234425L, "ubuntu-base-27.04-snapshot2-base-arm64.tar.gz",
                BASE + "27.04/release/snapshot-2/",
                "342bee8fe35cfff376ceeb61ff97f0a81e356cc94347da223617bea9e1939a02",
                false
            )
        )

        const val UBUNTU_VERSION: String = "24.04.5"

        @JvmField
        @Volatile
        var cancelRequested: Boolean = false

        /**
         * True selama install()/reset() jalan; pemulihan backup tidak boleh
         * ikut campur (termasuk menghidupkan lagi distro yang sedang dihapus).
         */
        @Volatile
        internal var rootfsBusy: Boolean = false

        @JvmStatic
        fun isBusy(): Boolean = rootfsBusy

        /** Mengunci keputusan hapus/pulih backup melawan install/reset. */
        internal val BACKUP_LOCK = Any()
        internal val backupCleanupRunning = AtomicBoolean()

        /** Versi terinstall dari penanda .installed, null bila belum ada. */
        @JvmStatic
        fun installedVersion(context: Context): Version? {
            try {
                val marker = File(rootfsDir(context), ".installed")
                if (marker.isFile) {
                    val text = readFile(marker)
                    for (v in VERSIONS) {
                        if (text.contains(v.point) ||
                            text.contains(" ${v.id} ") ||
                            text.contains(v.id)
                        ) return v
                    }
                }
                val osRelease = File(rootfsDir(context), "etc/os-release")
                if (osRelease.isFile) {
                    val text = readFile(osRelease)
                    for (v in VERSIONS) {
                        if (text.contains("VERSION_ID=\"${v.id}\"")) return v
                    }
                }
            } catch (ignored: Exception) {
            }
            return null
        }

        @JvmStatic
        fun formatStorage(bytes: Long): String {
            if (bytes >= 1_000_000_000L) {
                return String.format(
                    Locale.US, "%.1f GB", bytes / 1_000_000_000.0
                )
            }
            return "${max(1L, bytes / 1_000_000L)} MB"
        }

        /** Wadah paling luar yang diekspos ke aplikasi Files: filesDir/rootfs. */
        @JvmStatic
        fun rootfsBaseDir(context: Context): File =
            File(context.filesDir, "rootfs")

        /** Folder distro di dalam wadah: filesDir/rootfs/Ubuntu. */
        @JvmStatic
        fun distroDir(context: Context): File =
            File(rootfsBaseDir(context), "Ubuntu")

        /** Root filesystem Ubuntu: filesDir/rootfs/Ubuntu/filesystem. */
        @JvmStatic
        fun rootfsDir(context: Context): File {
            migrateLegacyLayout(context)
            return File(distroDir(context), "filesystem")
        }

        /**
         * Layout lama menaruh filesystem langsung di filesDir/rootfs. Pindahkan
         * sekali ke rootfs/Ubuntu/filesystem supaya DocumentsProvider bisa
         * menampilkan rootfs > Ubuntu > filesystem tanpa reinstall. Rename di
         * filesystem yang sama, jadi cepat dan isi rootfs tidak berubah.
         */
        @Synchronized
        internal fun migrateLegacyLayout(context: Context) {
            val filesDir = context.filesDir
            val base = File(filesDir, "rootfs")
            val filesystem = File(File(base, "Ubuntu"), "filesystem")
            if (filesystem.exists()) return
            val moved = File(filesDir, "rootfs.legacy-migrating")
            try {
                if (!moved.exists()) {
                    val legacy = File(base, ".installed").exists() ||
                        File(base, "usr/bin/bash").exists()
                    if (!legacy) return
                    if (!base.renameTo(moved)) return
                }
                val distro = File(base, "Ubuntu")
                if (!distro.mkdirs() && !distro.isDirectory) return
                if (!moved.renameTo(filesystem)) {
                    // Gagal di tengah: kembalikan layout lama apa adanya.
                    TarExtractor.deleteRecursive(base)
                    moved.renameTo(base)
                }
            } catch (ignored: Exception) {
                // Migrasi dicoba lagi pada akses berikutnya.
            }
        }

        @JvmStatic
        fun tmpDir(context: Context): File = File(context.filesDir, "tmp")

        /**
         * Cadangan rootfs lama selama swap install: filesDir/rootfs.old.
         * Di luar wadah rootfs/ yang diekspos DocumentsProvider, jadi tidak
         * muncul di aplikasi Files.
         */
        @JvmStatic
        fun backupDir(context: Context): File =
            File(context.filesDir, "rootfs.old")

        internal fun looksInstalled(dir: File?): Boolean =
            dir != null && File(dir, ".installed").isFile &&
                File(dir, "usr/bin/bash").exists()

        /**
         * Bereskan sisa swap yang terputus crash/kill di tengah install.
         * Backup hanya boleh dihapus kalau filesystem yang sekarang sudah
         * utuh (swap sempat berhasil, tinggal hapus backup yang belum).
         * Kalau filesystem hilang/rusak dan backup adalah satu-satunya
         * rootfs yang utuh, backup dikembalikan ke tempatnya, bukan dihapus.
         */
        @Synchronized
        internal fun recoverLeftoverBackup(
            context: Context, allowSlowDelete: Boolean
        ) {
            val backup = backupDir(context)
            if (!backup.exists()) return
            val rootfs = rootfsDir(context)
            try {
                if (looksInstalled(rootfs)) {
                    // Backup redundan bisa 1 GB lebih: jangan hapus sinkron
                    // dari jalur UI (isInstalled), lempar ke thread latar.
                    // Thread itu memegang BACKUP_LOCK selama menghapus dan
                    // install/reset menunggu lock yang sama, jadi tidak ada
                    // yang bisa menghapus backup baru di tengah swap.
                    if (allowSlowDelete) {
                        TarExtractor.deleteRecursive(backup)
                    } else if (backupCleanupRunning.compareAndSet(false, true)) {
                        Thread({
                            try {
                                synchronized(BACKUP_LOCK) {
                                    if (!rootfsBusy) {
                                        recoverLeftoverBackup(context, true)
                                    }
                                }
                            } finally {
                                backupCleanupRunning.set(false)
                            }
                        }, "rootfs-backup-cleanup").start()
                    }
                    return
                }
                if (!looksInstalled(backup)) {
                    // Backup juga tidak utuh: hanya hapus kalau filesystem
                    // ada, kalau tidak, ini satu-satunya sisa yang mungkin
                    // masih bisa diselamatkan manual.
                    if (rootfs.exists()) TarExtractor.deleteRecursive(backup)
                    return
                }
                TarExtractor.deleteRecursive(rootfs)
                rootfs.parentFile?.mkdirs()
                backup.renameTo(rootfs)
            } catch (ignored: Exception) {
                // Dicoba lagi pada akses berikutnya; backup tidak dihapus
                // sebelum filesystem pengganti terbukti utuh.
            }
        }

        @JvmStatic
        fun isInstalled(context: Context): Boolean {
            if (!rootfsBusy) recoverLeftoverBackup(context, false)
            return looksInstalled(rootfsDir(context))
        }

        /**
         * Pasang versi baru tanpa menyentuh rootfs lama sampai penggantinya
         * terbukti siap: download + verifikasi SHA256 + ekstrak + konfigurasi
         * semua terjadi di staging (filesDir/rootfs.tmp). Rootfs lama baru
         * dipindah ke backup (filesDir/rootfs.old) pada swap terakhir, dan
         * backup baru dihapus setelah staging berhasil menempati tempatnya.
         * Batal/gagal/crash sebelum swap selesai = Ubuntu lama tetap utuh.
         */
        @JvmStatic
        @Throws(Exception::class)
        fun install(context: Context, version: Version, progress: Progress) {
            synchronized(BACKUP_LOCK) {
                // Guard global: activity bisa recreate di tengah install
                // (dark mode/locale), guard per-instance tidak cukup dan
                // dua install paralel rebutan staging/archive yang sama.
                if (rootfsBusy || Toolchain.isBusy()) {
                    throw IOException(
                        "Another install is already running. " +
                            "Wait for it to finish, then try again."
                    )
                }
                recoverLeftoverBackup(context, true)
                rootfsBusy = true
            }
            cancelRequested = false
            TarExtractor.cancelRequested = false
            val rootfs = rootfsDir(context)
            val staging = File(context.filesDir, "rootfs.tmp")
            val backup = backupDir(context)
            val archive = File(context.cacheDir, "ubuntu-base-arm64.tar.gz")
            var swapped = false
            try {
                // Sisa staging dari install yang crash sebelumnya: isinya
                // belum terverifikasi utuh, buang sebelum mulai.
                TarExtractor.deleteRecursive(staging)
                // Preflight ruang: archive + hasil ekstrak (+ rootfs lama
                // tetap disimpan sampai swap), gagal di awal lebih baik
                // daripada gagal di tengah ekstrak.
                val needed = version.sizeBytes * 6
                val free = context.filesDir.usableSpace
                if (free > 0 && free < needed) {
                    throw IOException(
                        "Not enough storage for ${version.label()}: needs about " +
                            "${formatStorage(needed)} free (download + " +
                            "extracted rootfs; the old rootfs is kept until " +
                            "the new one is ready), only " +
                            "${formatStorage(free)} available. " +
                            "Free up space and try again."
                    )
                }
                val dl = Event("download")
                dl.detail = "Downloading ${version.label()} (arm64)"
                dl.total = version.sizeBytes
                progress.onEvent(dl)
                download(version, archive, progress)
                checkCancelled()

                val verify = Event("verify")
                verify.detail = "Verifying SHA256 from the Ubuntu server…"
                progress.onEvent(verify)
                val expected = fetchExpectedSha(version)
                val sha = sha256(archive)
                if (!expected.equals(sha, ignoreCase = true)) {
                    throw IOException(
                        "Rootfs SHA256 mismatch.\nExpected: $expected\nGot: $sha"
                    )
                }
                checkCancelled()

                var totalEntries = 0L
                try {
                    totalEntries = TarExtractor.countEntries(archive)
                } catch (ignored: Exception) {
                }
                val extract = Event("extract")
                extract.detail = "Extracting rootfs…"
                extract.total = totalEntries
                progress.onEvent(extract)
                TarExtractor.deleteRecursive(staging)
                val totalFinal = totalEntries
                val extractStart = System.currentTimeMillis()
                var lastSent = 0L
                TarExtractor.extractGzip(archive, staging) { count, name ->
                    val now = System.currentTimeMillis()
                    if (now - lastSent >= 120 || count >= totalFinal) {
                        lastSent = now
                        val e = Event("extract")
                        e.done = count
                        e.total = totalFinal
                        e.currentName = name
                        e.percent = if (totalFinal > 0) {
                            minOf(100L, count * 100 / totalFinal).toInt()
                        } else {
                            -1
                        }
                        val elapsed = max(0.001, (now - extractStart) / 1000.0)
                        e.speedPerSec = count / elapsed
                        e.etaSec = if (e.speedPerSec > 0 && totalFinal > count) {
                            ((totalFinal - count) / e.speedPerSec).toLong()
                        } else {
                            -1
                        }
                        e.detail = "Extracting rootfs…"
                        progress.onEvent(e)
                    }
                }
                checkCancelled()

                val finish = Event("finish")
                finish.detail = "Setting up Ubuntu configuration…"
                progress.onEvent(finish)
                configure(context, staging)
                // Penanda ditulis di staging sebelum swap, jadi rootfs yang
                // baru menempati tempatnya sudah lengkap sejak detik pertama
                // (dan pemulihan crash bisa membedakan swap yang berhasil).
                writeFile(
                    File(staging, ".installed"),
                    "ubuntu-base ${version.point} arm64\n"
                )
                // Kesempatan terakhir batal: setelah ini swap jalan terus
                // sampai selesai supaya tidak berhenti di tengah.
                checkCancelled()

                rootfs.parentFile?.mkdirs()
                val hadRootfs = rootfs.exists()
                if (hadRootfs && backup.exists()) {
                    // Filesystem sekarang ada, jadi backup sisa crash lama
                    // sudah tidak jadi satu-satunya salinan: bersihkan dulu
                    // supaya rename rootfs lama ke backup bisa jalan.
                    TarExtractor.deleteRecursive(backup)
                }
                var movedOld = false
                if (hadRootfs) {
                    if (!rootfs.renameTo(backup)) {
                        throw IOException(
                            "Could not move the old rootfs" +
                                " to backup; existing Ubuntu unchanged."
                        )
                    }
                    movedOld = true
                }
                if (!staging.renameTo(rootfs)) {
                    // Rollback: kembalikan rootfs lama (dari backup yang baru
                    // dibuat, atau backup sisa crash kalau filesystem memang
                    // sedang kosong) sebelum melaporkan gagal.
                    if ((movedOld || backup.exists()) && !rootfs.exists()) {
                        backup.renameTo(rootfs)
                    }
                    throw IOException(
                        "Could not move the new rootfs to $rootfs" +
                            "; existing Ubuntu restored."
                    )
                }
                swapped = true
                // Swap berhasil: barulah rootfs lama benar-benar dihapus.
                TarExtractor.deleteRecursive(backup)
                val done = Event("done")
                done.percent = 100
                done.detail = "${version.label()} is ready."
                progress.onEvent(done)
            } finally {
                rootfsBusy = false
                archive.delete()
                // Gagal/batal: staging belum jadi rootfs, buang supaya tidak
                // makan storage. Rootfs lama tidak pernah disentuh di jalur
                // ini. Kalau swap sudah berhasil, staging sudah tidak ada.
                if (!swapped) TarExtractor.deleteRecursive(staging)
            }
        }

        @Throws(IOException::class)
        internal fun checkCancelled() {
            if (cancelRequested) throw IOException("Cancelled")
        }

        /** SHA256 resmi dari SHA256SUMS di folder yang sama di server. */
        internal fun fetchExpectedSha(version: Version): String {
            try {
                val conn = URL(version.dirUrl + "SHA256SUMS")
                    .openConnection() as HttpURLConnection
                conn.connectTimeout = 20_000
                conn.readTimeout = 20_000
                conn.setRequestProperty("User-Agent", "ATerminal/9.16")
                if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                    val text = conn.inputStream.use { input ->
                        input.readBytes().toString(StandardCharsets.UTF_8)
                    }
                    for (line in text.split("\n")) {
                        if (line.contains(version.fileName)) {
                            return line.trim().split(Regex("\\s+"))[0]
                        }
                    }
                }
                conn.disconnect()
            } catch (ignored: Exception) {
            }
            return version.sha256
        }

        /** Ukuran total rootfs di disk, 0 kalau belum terpasang. */
        @JvmStatic
        fun rootfsSizeBytes(context: Context): Long =
            directorySize(rootfsDir(context))

        internal fun directorySize(file: File?): Long {
            if (file == null || !file.exists()) return 0
            if (file.isFile) return file.length()
            var total = 0L
            val children = file.listFiles()
            if (children != null) {
                for (child in children) {
                    // Jangan ikuti symlink (bin -> usr/bin akan terhitung dobel).
                    val symlink = try {
                        OsConstants.S_ISLNK(
                            Os.lstat(child.absolutePath).st_mode
                        )
                    } catch (ignored: ErrnoException) {
                        false
                    }
                    if (!symlink) total += directorySize(child)
                }
            }
            return total
        }

        /**
         * Hapus distro secara eksplisit (tombol Hapus di Distro).
         * False bila install/toolchain lagi jalan, tidak dihapus.
         */
        @JvmStatic
        fun reset(context: Context): Boolean {
            synchronized(BACKUP_LOCK) {
                if (rootfsBusy || Toolchain.isBusy()) return false
                rootfsBusy = true
            }
            try {
                TarExtractor.deleteRecursive(rootfsDir(context))
                TarExtractor.deleteRecursive(
                    File(context.filesDir, "rootfs.tmp")
                )
                // Backup swap juga harus ikut, kalau tidak pemulihan crash
                // akan menghidupkan lagi distro yang baru saja sengaja
                // dihapus. rootfsBusy menahan pemulihan selama penghapusan.
                TarExtractor.deleteRecursive(backupDir(context))
                return true
            } finally {
                rootfsBusy = false
            }
        }

        @JvmStatic
        fun ensureRuntimeConfig(context: Context) {
            ensureRuntimeConfigForContext(context)
        }
    }
}
