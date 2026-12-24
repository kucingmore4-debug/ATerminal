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

/**
 * Toolchain native permanen di rootfs: Android NDK custom
 * (HomuHomu833/android-ndk-custom) dan CMake+Ninja custom
 * (HomuHomu833/cmake-custom). Hanya varian aarch64-linux-gnu yang
 * diambil, karena itu yang jalan di Ubuntu rootfs (glibc); varian
 * linux-android itu bionic buat Termux.
 *
 * Pasang di /opt/toolchain/ndk dan /opt/toolchain/cmake lewat staging:
 * download + verifikasi ukuran/SHA256 (bila GitHub memberi digest) +
 * ekstrak di staging dulu, folder lama baru ditukar setelah staging
 * terbukti berisi binary yang diharapkan. Batal/gagal di tengah =
 * toolchain lama tetap utuh.
 *
 * Ekstrak .tar.xz dikerjakan guest (tar + xz-utils, dipasang lewat apt
 * bila belum ada) karena Android tidak punya decoder xz bawaan dan
 * menulis decoder xz sendiri jauh lebih rawan daripada memakai tar
 * Ubuntu yang memang sudah ada di rootfs.
 */
class Toolchain private constructor() {

    class Component(
        @JvmField val id: String,
        @JvmField val label: String,
        @JvmField val repo: String,
        @JvmField val dirName: String
    ) {
        fun assetName(tag: String): String =
            if (id == "ndk") {
                "android-ndk-$tag-aarch64-linux-gnu.tar.xz"
            } else {
                "cmake-aarch64-linux-gnu.tar.xz"
            }

        fun downloadUrl(tag: String): String =
            "https://github.com/$repo/releases/download/$tag/${assetName(tag)}"

        fun guestDir(): String = "/opt/toolchain/$dirName"

        /** File yang wajib ada di staging sebelum swap dianggap sah. */
        fun requiredFiles(): Array<String> =
            if (id == "ndk") {
                arrayOf(
                    "ndk-build",
                    "toolchains/llvm/prebuilt/linux-arm64/bin/clang",
                    "build/cmake/android.toolchain.cmake"
                )
            } else {
                arrayOf("bin/cmake", "bin/ninja")
            }
    }

    class Release(
        @JvmField val component: Component,
        @JvmField val tag: String,
        @JvmField val assetName: String,
        @JvmField val url: String,
        @JvmField val sizeBytes: Long,
        @JvmField val sha256: String?
    ) {
        fun label(): String =
            if (component.id == "ndk") "NDK $tag" else "CMake $tag"
    }

    class Event(
        @JvmField var stage: String,
        @JvmField var component: Component?
    ) {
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

    internal fun interface LineSink {
        fun onLine(line: String)
    }

    companion object {
        @JvmField
        val NDK: Component = Component(
            "ndk", "Android NDK", "HomuHomu833/android-ndk-custom", "ndk"
        )

        @JvmField
        val CMAKE: Component = Component(
            "cmake", "CMake + Ninja", "HomuHomu833/cmake-custom", "cmake"
        )

        @JvmField
        val COMPONENTS: Array<Component> = arrayOf(NDK, CMAKE)

        @JvmField
        @Volatile
        var cancelRequested: Boolean = false

        @Volatile
        internal var guestProcess: Process? = null

        internal val busy = AtomicBoolean()

        @JvmStatic
        fun isBusy(): Boolean = busy.get()

        // ---------- status terpasang ----------

        @JvmStatic
        fun toolchainDir(context: Context): File =
            File(RootfsInstaller.rootfsDir(context), "opt/toolchain")

        @JvmStatic
        fun componentDir(context: Context, component: Component): File =
            File(toolchainDir(context), component.dirName)

        /** Versi terpasang dari penanda, null bila belum terpasang. */
        @JvmStatic
        fun installedVersion(
            context: Context, component: Component
        ): String? {
            val dir = componentDir(context, component)
            // Binary wajib harus ada, penanda saja tidak cukup: file bisa
            // kehapus lewat Files dan UI tidak boleh bilang "up to date"
            // sambil mengunci tombol install.
            for (required in component.requiredFiles()) {
                if (!File(dir, required).exists()) return null
            }
            val marker = File(dir, ".toolchain-version")
            if (marker.isFile) {
                try {
                    val text = readFile(marker).trim()
                    if (text.isNotEmpty()) return text
                } catch (ignored: Exception) {
                }
            }
            // Folder ada tapi penanda hilang (mis. dipasang manual).
            return "?"
        }

        @JvmStatic
        fun anyInstalled(context: Context): Boolean =
            COMPONENTS.any { installedVersion(context, it) != null }

        /** Banding versi: negatif bila a lebih lama dari b. */
        @JvmStatic
        fun compareVersions(component: Component, a: String?, b: String?): Int {
            if (a == null || a == "?") return -1
            if (b == null) return 1
            val pa = versionParts(a)
            val pb = versionParts(b)
            val n = max(pa.size, pb.size)
            for (i in 0 until n) {
                val va = if (i < pa.size) pa[i] else 0
                val vb = if (i < pb.size) pb[i] else 0
                if (va != vb) return va.compareTo(vb)
            }
            // Angka sama: rilis stabil di atas prerelease (r31 > r31-beta1).
            val aPre = a.contains("-")
            val bPre = b.contains("-")
            if (aPre != bPre) return if (aPre) -1 else 1
            return a.compareTo(b)
        }

        internal fun versionParts(version: String): List<Int> {
            val parts = ArrayList<Int>()
            // Suffix prerelease (-beta1) bukan bagian angka versi.
            val base = version.split("-", limit = 2)[0]
            for (piece in base.replace(Regex("[^0-9]+"), ".").split(".")) {
                if (piece.isEmpty()) continue
                try {
                    parts.add(piece.toInt())
                } catch (ignored: NumberFormatException) {
                }
            }
            return parts
        }

        // ---------- daftar rilis ----------

        internal fun prefs(context: Context): SharedPreferences =
            context.getSharedPreferences("toolchain", Context.MODE_PRIVATE)

        /** Rilis terakhir yang pernah berhasil diambil, tanpa jaringan. */
        @JvmStatic
        fun cachedReleases(
            context: Context, component: Component
        ): MutableList<Release> {
            val text = prefs(context)
                .getString("releases:" + component.id, null)
            val out = ArrayList<Release>()
            if (text == null) return out
            try {
                val parsed = Json.parse(text)
                if (parsed is List<*>) {
                    for (item in parsed) {
                        if (item is Map<*, *>) {
                            @Suppress("UNCHECKED_CAST")
                            val map = item as Map<String, Any?>
                            out.add(
                                Release(
                                    component,
                                    Json.str(map, "tag") ?: "",
                                    Json.str(map, "asset") ?: "",
                                    Json.str(map, "url") ?: "",
                                    Json.num(map, "size", -1),
                                    Json.str(map, "sha256")
                                )
                            )
                        }
                    }
                }
            } catch (ignored: Exception) {
            }
            return out
        }

        @JvmStatic
        fun cachedLatest(context: Context, component: Component): Release? {
            val cached = cachedReleases(context, component)
            return if (cached.isEmpty()) null else cached[0]
        }

        internal fun cacheReleases(
            context: Context, component: Component,
            releases: List<Release>
        ) {
            val list = ArrayList<Any>()
            for (r in releases) {
                list.add(
                    Json.map(
                        "tag", r.tag, "asset", r.assetName,
                        "url", r.url, "size", r.sizeBytes,
                        "sha256", r.sha256 ?: ""
                    )
                )
            }
            prefs(context).edit()
                .putString(
                    "releases:" + component.id, Json.stringify(list)
                )
                .putLong(
                    "releasesAt:" + component.id,
                    System.currentTimeMillis()
                )
                .apply()
        }

        /**
         * Ambil daftar rilis dari GitHub API. Rate limit / offline memakai
         * cache terakhir; bila cache kosong, fallback feed atom rilis
         * (nama asset dan URL download-nya berpola tetap di kedua repo).
         * Melempar IOException berpesan jelas bila semua jalur gagal.
         */
        @JvmStatic
        @Throws(IOException::class)
        fun fetchReleases(
            context: Context, component: Component
        ): MutableList<Release> {
            var apiError: String? = null
            try {
                val releases = fetchFromApi(component)
                if (releases.isNotEmpty()) {
                    cacheReleases(context, component, releases)
                    return releases
                }
                apiError = "No aarch64-linux-gnu asset in the " +
                    component.repo + " release"
            } catch (e: IOException) {
                // Respons API rusak/terpotong (Json melempar
                // IllegalArgumentException) juga jatuh ke cache/atom.
                apiError = e.message
            } catch (e: RuntimeException) {
                apiError = e.message
            }
            val cached = cachedReleases(context, component)
            if (cached.isNotEmpty()) return cached
            try {
                val releases = fetchFromAtom(component)
                if (releases.isNotEmpty()) {
                    cacheReleases(context, component, releases)
                    return releases
                }
            } catch (ignored: IOException) {
            }
            throw IOException(
                apiError ?: ("Could not fetch the release list for " +
                    component.label +
                    ". Check your connection and try again.")
            )
        }

        /**
         * Pasang komponen terpilih berurutan. Persen keseluruhan ditimbang
         * ukuran unduhan (NDK jauh lebih besar dari CMake): download
         * 0-55%, ekstrak 55-97%, sisanya verifikasi/swap.
         */
        @JvmStatic
        @Throws(Exception::class)
        fun install(
            context: Context, releases: List<Release>, progress: Progress
        ) {
            if (!busy.compareAndSet(false, true)) {
                throw IOException(
                    "A toolchain install/delete is already " +
                        "running. Wait for it to finish, then try again."
                )
            }
            try {
                installInternal(context, releases, progress)
            } finally {
                busy.set(false)
            }
        }

        @JvmStatic
        fun requestCancel() {
            cancelRequested = true
            guestProcess?.destroy()
        }

        @Throws(IOException::class)
        internal fun checkCancelled() {
            if (cancelRequested) throw IOException("Cancelled")
        }

        /**
         * Hapus seluruh /opt/toolchain termasuk sisa staging/old.
         * False bila install toolchain lagi jalan, tidak dihapus.
         */
        @JvmStatic
        fun deleteAll(context: Context): Boolean {
            if (!busy.compareAndSet(false, true)) return false
            try {
                TarExtractor.deleteRecursive(toolchainDir(context))
                return true
            } finally {
                busy.set(false)
            }
        }

        internal fun tail(text: String?, maxChars: Int): String {
            if (text == null) return ""
            val trimmed = text.trim()
            return if (trimmed.length <= maxChars) trimmed
            else trimmed.substring(trimmed.length - maxChars)
        }

        @Throws(Exception::class)
        internal fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buf = ByteArray(128 * 1024)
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
        internal fun readFile(file: File): String =
            FileInputStream(file).use { readAll(it) }

        @Throws(IOException::class)
        internal fun writeFile(file: File, content: String) {
            file.parentFile?.mkdirs()
            FileOutputStream(file).use { os ->
                os.write(content.toByteArray(StandardCharsets.UTF_8))
            }
        }
    }
}
