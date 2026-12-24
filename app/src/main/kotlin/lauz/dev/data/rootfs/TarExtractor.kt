package lauz.dev.data.rootfs

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream

/**
 * Ekstraktor tar.gz minimal untuk rootfs Ubuntu: ustar + pax (path/linkpath)
 * + GNU longname/longlink, symlink, hardlink (jadi copy), dan permission.
 * Device node dan fifo dilewati karena tidak bisa dibuat tanpa root;
 * proot bind /dev dari host.
 */
class TarExtractor private constructor() {

    fun interface Progress {
        fun onProgress(entriesDone: Long, currentName: String)
    }

    companion object {
        private const val BLOCK = 512

        @JvmField
        @Volatile
        var cancelRequested: Boolean = false

        /** Hitung total entri tar tanpa menulis apa pun (untuk persen ekstrak). */
        @JvmStatic
        @Throws(IOException::class)
        fun countEntries(archive: File): Long {
            var count = 0L
            BufferedInputStream(
                GZIPInputStream(FileInputStream(archive), 64 * 1024)
            ).use { input ->
                val header = ByteArray(BLOCK)
                while (true) {
                    val read = readFully(input, header, 0, BLOCK)
                    if (read < BLOCK || isZeroBlock(header)) break
                    val size = readOctal(header, 124, 12)
                    val type = header[156].toInt().toChar()
                    skipEntry(input, size)
                    if (type != 'L' && type != 'K' && type != 'x' && type != 'g') {
                        count++
                    }
                }
            }
            return count
        }

        @JvmStatic
        @Throws(IOException::class)
        fun extractGzip(archive: File, destDir: File, progress: Progress?) {
            BufferedInputStream(
                GZIPInputStream(FileInputStream(archive), 64 * 1024)
            ).use { input ->
                extract(input, destDir, progress)
            }
        }

        @JvmStatic
        @Throws(IOException::class)
        fun extract(input: InputStream, destDir: File, progress: Progress?) {
            if (!destDir.exists() && !destDir.mkdirs()) {
                throw IOException("Could not create $destDir")
            }
            val destCanonical = destDir.canonicalPath
            val header = ByteArray(BLOCK)
            var longName: String? = null
            var longLink: String? = null
            var pax: Map<String, String>? = null
            val deferredHardlinks = ArrayList<Array<String>>()
            var count = 0L

            while (true) {
                val read = readFully(input, header, 0, BLOCK)
                if (read == 0) break
                if (read < BLOCK) throw IOException("Truncated tar at header")
                if (isZeroBlock(header)) break

                var name = readString(header, 0, 100)
                val mode = readOctal(header, 100, 8)
                val size = readOctal(header, 124, 12)
                val mtime = readOctal(header, 136, 12)
                val type = header[156].toInt().toChar()
                var linkName = readString(header, 157, 100)
                val prefix = readString(header, 345, 155)
                if (prefix.isNotEmpty()) name = "$prefix/$name"

                longName?.let { name = it; longName = null }
                longLink?.let { linkName = it; longLink = null }
                pax?.let {
                    it["path"]?.let { path -> name = path }
                    it["linkpath"]?.let { linkpath -> linkName = linkpath }
                    pax = null
                }

                when (type) {
                    'L' -> {
                        longName = readEntryAsString(input, size)
                        continue
                    }
                    'K' -> {
                        longLink = readEntryAsString(input, size)
                        continue
                    }
                    'x' -> {
                        pax = parsePax(readEntryAsString(input, size))
                        continue
                    }
                    'g' -> {
                        skipEntry(input, size)
                        continue
                    }
                    else -> Unit
                }

                val clean = cleanName(name)
                if (clean.isNullOrEmpty()) {
                    skipEntry(input, size)
                    continue
                }
                val out = File(destDir, clean)
                // Cegah path traversal lewat nama entry (../).
                val parentCanonical = out.parentFile?.canonicalPath
                    ?: destCanonical
                if (parentCanonical != destCanonical &&
                    !parentCanonical.startsWith(destCanonical + File.separator)
                ) {
                    skipEntry(input, size)
                    continue
                }

                when (type) {
                    '5' -> { // direktori
                        ensureDir(out)
                        chmod(out, mode)
                        skipEntry(input, size)
                    }
                    '2' -> { // symlink (target boleh absolut: itu path guest)
                        ensureParent(out)
                        deleteIfExists(out)
                        try {
                            Os.symlink(linkName, out.absolutePath)
                        } catch (e: ErrnoException) {
                            throw IOException("symlink $clean -> $linkName", e)
                        }
                        skipEntry(input, size)
                    }
                    '1' -> { // hardlink: jadikan copy isi file target
                        ensureParent(out)
                        deleteIfExists(out)
                        val target = File(destDir, cleanName(linkName)!!)
                        if (target.isFile) {
                            copyFile(target, out)
                            chmod(out, mode)
                        } else {
                            deferredHardlinks.add(
                                arrayOf(clean, linkName, mode.toString())
                            )
                        }
                        skipEntry(input, size)
                    }
                    '0', '\u0000', '7' -> { // file biasa
                        ensureParent(out)
                        deleteIfExists(out)
                        FileOutputStream(out).use { os ->
                            copyEntry(input, os, size)
                        }
                        chmod(out, mode)
                        if (mtime > 0) out.setLastModified(mtime * 1000L)
                    }
                    else -> skipEntry(input, size) // device, fifo, dll: lewati
                }

                count++
                if (cancelRequested) throw IOException("Cancelled")
                if (progress != null && count % 25L == 0L) {
                    progress.onProgress(count, clean)
                }
            }

            for (link in deferredHardlinks) {
                val target = File(destDir, cleanName(link[1])!!)
                val out = File(destDir, link[0])
                if (target.isFile && !out.exists()) {
                    copyFile(target, out)
                    chmod(out, link[2].toLong())
                }
            }
            progress?.onProgress(count, "")
        }

        private fun cleanName(name: String?): String? {
            if (name == null) return null
            var n = name.trim()
            while (n.startsWith("./")) n = n.substring(2)
            while (n.startsWith("/")) n = n.substring(1)
            if (n == ".") return ""
            // Tolak komponen .. di mana pun.
            for (part in n.split("/")) {
                if (part == "..") return null
            }
            return n
        }

        private fun parsePax(data: String): Map<String, String> {
            val map = HashMap<String, String>()
            var i = 0
            while (i < data.length) {
                val space = data.indexOf(' ', i)
                if (space < 0) break
                val len = try {
                    data.substring(i, space).toInt()
                } catch (e: NumberFormatException) {
                    break
                }
                if (len <= 0 || i + len > data.length) break
                val record = data.substring(space + 1, i + len).trim()
                val eq = record.indexOf('=')
                if (eq > 0) {
                    map[record.substring(0, eq)] = record.substring(eq + 1)
                }
                i += len
            }
            return map
        }

        @Throws(IOException::class)
        private fun readEntryAsString(input: InputStream, size: Long): String {
            if (size > 1024 * 1024) {
                throw IOException("Tar entry too large: $size")
            }
            val buf = ByteArray(size.toInt())
            val read = readFully(input, buf, 0, buf.size)
            if (read < buf.size) throw IOException("Truncated tar")
            skipPadding(input, size)
            return String(buf, StandardCharsets.UTF_8).trim()
        }

        @Throws(IOException::class)
        private fun copyEntry(input: InputStream, os: OutputStream, size: Long) {
            val buf = ByteArray(64 * 1024)
            var remaining = size
            while (remaining > 0) {
                val toRead = minOf(buf.size.toLong(), remaining).toInt()
                val read = input.read(buf, 0, toRead)
                if (read < 0) throw IOException("Truncated tar in file contents")
                os.write(buf, 0, read)
                remaining -= read
            }
            skipPadding(input, size)
        }

        @Throws(IOException::class)
        private fun skipEntry(input: InputStream, size: Long) {
            var remaining = size + padding(size)
            val buf = ByteArray(8192)
            while (remaining > 0) {
                val read = input.read(
                    buf, 0, minOf(buf.size.toLong(), remaining).toInt()
                )
                if (read < 0) throw IOException("Truncated tar while skipping")
                remaining -= read
            }
        }

        private fun padding(size: Long): Long {
            val rem = size % BLOCK
            return if (rem == 0L) 0 else BLOCK - rem
        }

        @Throws(IOException::class)
        private fun skipPadding(input: InputStream, size: Long) {
            var pad = padding(size)
            val buf = ByteArray(BLOCK)
            while (pad > 0) {
                val read = input.read(
                    buf, 0, minOf(buf.size.toLong(), pad).toInt()
                )
                if (read < 0) throw IOException("Truncated tar in padding")
                pad -= read
            }
        }

        @Throws(IOException::class)
        private fun readFully(
            input: InputStream, buf: ByteArray, off: Int, len: Int
        ): Int {
            var total = 0
            while (total < len) {
                val read = input.read(buf, off + total, len - total)
                if (read < 0) break
                total += read
            }
            return total
        }

        private fun isZeroBlock(header: ByteArray): Boolean =
            header.all { it == 0.toByte() }

        private fun readString(buf: ByteArray, off: Int, len: Int): String {
            var end = off
            while (end < off + len && buf[end] != 0.toByte()) end++
            return String(buf, off, end - off, StandardCharsets.UTF_8).trim()
        }

        private fun readOctal(buf: ByteArray, off: Int, len: Int): Long {
            // GNU base-256 untuk nilai besar.
            if (buf[off].toInt() and 0x80 != 0) {
                var value = (buf[off].toInt() and 0x7f).toLong()
                for (i in 1 until len) {
                    value = (value shl 8) or (buf[off + i].toLong() and 0xffL)
                }
                return value
            }
            val s = readString(buf, off, len).trim()
            if (s.isEmpty()) return 0
            return try {
                s.toLong(8)
            } catch (e: NumberFormatException) {
                0
            }
        }

        @Throws(IOException::class)
        private fun ensureDir(dir: File) {
            if (dir.isDirectory) return
            deleteIfExists(dir)
            if (!dir.mkdirs() && !dir.isDirectory) {
                throw IOException("Could not create directory $dir")
            }
        }

        @Throws(IOException::class)
        private fun ensureParent(file: File) {
            file.parentFile?.let { ensureDir(it) }
        }

        private fun deleteIfExists(file: File) {
            // File.exists() false untuk symlink rusak, jadi cek lexists via lstat.
            val exists = try {
                Os.lstat(file.absolutePath)
                true
            } catch (e: ErrnoException) {
                false
            }
            if (exists) deleteRecursive(file)
        }

        @JvmStatic
        fun deleteRecursive(file: File) {
            if (file.isDirectory && !isSymlink(file)) {
                file.listFiles()?.forEach { deleteRecursive(it) }
            }
            file.delete()
        }

        private fun isSymlink(file: File): Boolean = try {
            OsConstants.S_ISLNK(Os.lstat(file.absolutePath).st_mode)
        } catch (e: ErrnoException) {
            false
        }

        @Throws(IOException::class)
        private fun copyFile(src: File, dst: File) {
            FileInputStream(src).use { input ->
                FileOutputStream(dst).use { os ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        os.write(buf, 0, read)
                    }
                }
            }
        }

        private fun chmod(file: File, mode: Long) {
            if (mode <= 0) return
            try {
                Os.chmod(file.absolutePath, (mode and 0xFFF).toInt()) // 07777
            } catch (ignored: ErrnoException) {
                // Permission terbaik yang bisa; proot fake-root menutupi sisanya.
            }
        }
    }
}
