package lauz.dev.data.rootfs

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.webkit.MimeTypeMap
import lauz.dev.R
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.util.ArrayDeque
import java.util.Deque
import java.util.Locale

internal fun RootfsDocumentsProvider.baseDir(): File {
    // Path dasar tidak pernah berubah selama proses hidup; cache
    // supaya resolve symlink / query tidak mengulang migrasi +
    // mkdirs + stat legacy di setiap langkah.
    cachedBaseDir?.let { base ->
        if (!base.isDirectory) base.mkdirs()
        return base
    }
    // rootfsDir() sekalian memigrasi layout lama filesDir/rootfs
    // menjadi filesDir/rootfs/Ubuntu/filesystem bila perlu.
    val ctx = context!!
    RootfsInstaller.rootfsDir(ctx)
    val base = RootfsInstaller.rootfsBaseDir(ctx)
    val distro = RootfsInstaller.distroDir(ctx)
    base.mkdirs()
    val legacy = File(base, ".installed").exists() ||
        File(base, "usr/bin/bash").exists()
    if (!legacy) distro.mkdirs()
    cachedBaseDir = base
    return base
}

internal fun RootfsDocumentsProvider.filesystemDir(): File {
    cachedFilesystemDir?.let { return it }
    val filesystem = File(File(baseDir(), "Ubuntu"), "filesystem")
    cachedFilesystemDir = filesystem
    return filesystem
}

/**
 * Selesaikan symlink sampai target akhir dengan aturan path guest.
 * Selain target absolut guest (/usr/bin/awk) dan relatif, target yang
 * ditulis tool di dalam proot kadang berupa path host Android
 * (/data/data/lauz.dev/files/rootfs/Ubuntu/filesystem/...), path
 * struktural (/Ubuntu/filesystem/...), ~/..., atau beda huruf besar
 * kecil dari file aslinya (mis. hasil build Rust liboverlay.so yang
 * menunjuk /root/laps/... padahal foldernya Laps). Semua bentuk itu
 * dipetakan balik ke dalam filesystem; komponen di tengah path yang
 * berupa symlink guest juga diselesaikan, bukan diserahkan ke OS
 * (OS akan membaca target absolutnya sebagai path Android).
 * Batas 40 langkah sama seperti batas symlink kernel Linux.
 */
internal fun RootfsDocumentsProvider.resolveSymlink(link: File): File {
    val resolved = resolveComponents(link, 0)
    if (resolved.exists() || !RootfsDocumentsProvider.isSymlink(link)) {
        return resolved
    }
    // Artefak link2symlink proot: .l2s.<nama><counter> menunjuk
    // .l2s.<nama><counter>.0001. Bila file data itu sudah hilang
    // tapi counterpart hardlink-nya masih ada sebagai file biasa
    // (nama aslinya atau .l2s lain), pakai itu. Bila tidak ada,
    // kembalikan target apa adanya: pemanggil memperlakukannya
    // sebagai artefak internal putus (disembunyikan/dilewati).
    return l2sCounterpart(link, resolved) ?: resolved
}

/** Artefak .l2s.* proot yang targetnya sudah tidak ada. */
internal fun RootfsDocumentsProvider.isBrokenL2sArtifact(
    file: File, resolved: File? = null
): Boolean {
    if (!file.name.startsWith(".l2s.") ||
        !RootfsDocumentsProvider.isSymlink(file)
    ) {
        return false
    }
    return !(resolved ?: resolveSymlink(file)).exists()
}

private fun RootfsDocumentsProvider.l2sCounterpart(
    link: File, resolved: File
): File? {
    val names = listOf(resolved.name, link.name)
    for (name in names) {
        val match = Regex("""^\.l2s\.(.+?)(\d{4})(?:\.\d{4})?$""")
            .matchEntire(name) ?: continue
        val baseName = match.groupValues[1]
        val parents = listOfNotNull(resolved.parentFile, link.parentFile)
            .distinctBy { it.absolutePath }
        for (parent in parents) {
            val plain = File(parent, baseName)
            if (plain.exists() &&
                !RootfsDocumentsProvider.isSymlink(plain)
            ) {
                return plain
            }
            // Sibling harus persis .l2s.<nama><counter>: prefix
            // saja ikut menangkap file lain yang namanya berawalan
            // sama (mis. liboverlay.so.bak untuk liboverlay.so),
            // lalu open/copy mengembalikan isi .so yang salah.
            val siblingPattern = Regex(
                """^\.l2s\.${Regex.escape(baseName)}\d{4}(?:\.\d{4})?$"""
            )
            val sibling = parent.listFiles()?.firstOrNull { child ->
                siblingPattern.matches(child.name) &&
                    child.absolutePath != link.absolutePath &&
                    child.exists() &&
                    !RootfsDocumentsProvider.isSymlink(child)
            }
            if (sibling != null) return sibling
        }
    }
    return null
}

private fun RootfsDocumentsProvider.childExactOrCase(parent: File, name: String): File {
    val exact = File(parent, name)
    if (exact.exists() || RootfsDocumentsProvider.isSymlink(exact)) return exact
    val matches = parent.listFiles()?.filter {
        it.name.equals(name, ignoreCase = true)
    } ?: return exact
    return if (matches.size == 1) matches[0] else exact
}

private fun RootfsDocumentsProvider.resolveComponents(file: File, depth: Int): File {
    val filesystem = filesystemDir()
    val base = baseDir()
    val anchor: File
    val rel: String
    when {
        RootfsDocumentsProvider.isInside(file, filesystem) -> {
            anchor = filesystem
            rel = RootfsDocumentsProvider.normalizePath(file.absolutePath)
                .removePrefix(RootfsDocumentsProvider.normalizePath(filesystem.absolutePath))
        }
        RootfsDocumentsProvider.isInside(file, base) -> {
            anchor = base
            rel = RootfsDocumentsProvider.normalizePath(file.absolutePath)
                .removePrefix(RootfsDocumentsProvider.normalizePath(base.absolutePath))
        }
        else -> return file
    }
    var current = anchor
    for (part in rel.split("/")) {
        if (part.isEmpty() || part == ".") continue
        current = childExactOrCase(current, part)
        if (depth < 40 && RootfsDocumentsProvider.isSymlink(current)) {
            current = resolveSymlinkOnce(current, depth)
        }
    }
    return current
}

private fun RootfsDocumentsProvider.guestParts(path: String): List<String> {
    val parts: Deque<String> = ArrayDeque()
    for (part in path.split("/")) {
        if (part.isEmpty() || part == ".") continue
        if (part == "..") {
            if (!parts.isEmpty()) parts.removeLast()
        } else {
            parts.addLast(part)
        }
    }
    return parts.toList()
}

private fun RootfsDocumentsProvider.fileFromParts(anchor: File, parts: List<String>): File {
    var dest = anchor
    for (part in parts) dest = File(dest, part)
    return dest
}

/**
 * Suffix target symlink bila target adalah path host di bawah
 * [path], termasuk alias Android /data/data/<pkg> untuk
 * /data/user/0/<pkg> (dan sebaliknya): filesDir dilaporkan sebagai
 * salah satunya, tapi tool di proot bisa menulis symlink dengan
 * bentuk yang lain, dan pencocokan persis saja membuatnya terbaca
 * sebagai path guest /data/... yang tidak ada.
 */
private fun hostSuffix(target: String, path: String): String? {
    val variants = mutableListOf(path)
    if (path.startsWith("/data/user/")) {
        variants.add(path.replace(Regex("^/data/user/\\d+/"), "/data/data/"))
    }
    if (path.startsWith("/data/data/")) {
        variants.add("/data/user/0/" + path.removePrefix("/data/data/"))
    }
    for (variant in variants) {
        if (target == variant) return ""
        if (target.startsWith("$variant/")) {
            return target.removePrefix(variant)
        }
    }
    return null
}

private fun RootfsDocumentsProvider.resolveSymlinkOnce(link: File, depth: Int): File {
    val rawTarget = try {
        Os.readlink(link.absolutePath)
    } catch (e: ErrnoException) {
        return link
    }
    val target = rawTarget.removePrefix("file://")
    val filesystem = filesystemDir()
    val base = baseDir()
    val filesystemPath = RootfsDocumentsProvider.normalizePath(filesystem.absolutePath)
    val basePath = RootfsDocumentsProvider.normalizePath(base.absolutePath)
    val lexical: File = when {
        target == "~" -> File(filesystem, "root")
        target.startsWith("~/") ->
            fileFromParts(File(filesystem, "root"), guestParts(target.substring(2)))
        hostSuffix(target, filesystemPath) != null ->
            fileFromParts(
                filesystem,
                guestParts(hostSuffix(target, filesystemPath)!!)
            )
        hostSuffix(target, basePath) != null ->
            fileFromParts(base, guestParts(hostSuffix(target, basePath)!!))
        target == "/rootfs/Ubuntu/filesystem" ||
            target.startsWith("/rootfs/Ubuntu/filesystem/") ->
            fileFromParts(
                filesystem,
                guestParts(target.removePrefix("/rootfs/Ubuntu/filesystem"))
            )
        target == "/Ubuntu/filesystem" ||
            target.startsWith("/Ubuntu/filesystem/") ->
            fileFromParts(
                filesystem,
                guestParts(target.removePrefix("/Ubuntu/filesystem"))
            )
        target.startsWith("/") ->
            fileFromParts(filesystem, guestParts(target))
        else -> {
            val parent = link.parentFile ?: return link
            if (RootfsDocumentsProvider.isInside(parent, filesystem)) {
                val rel = RootfsDocumentsProvider.normalizePath(parent.absolutePath)
                    .removePrefix(filesystemPath)
                fileFromParts(filesystem, guestParts(rel + "/" + target))
            } else {
                val dest = File(
                    RootfsDocumentsProvider.normalizePath(
                        File(parent, target).absolutePath
                    )
                )
                if (RootfsDocumentsProvider.isInside(dest, base)) {
                    dest
                } else {
                    // Symlink area struktural menunjuk keluar rootfs:
                    // jangan kembalikan link-nya, open() OS akan
                    // mengikutinya keluar. Anggap rusak.
                    File(base, ".aterminal-invalid-symlink")
                }
            }
        }
    }
    return resolveComponents(lexical, depth + 1)
}

/** File fisik untuk documentId; symlink di tengah path diselesaikan. */
@Throws(FileNotFoundException::class)
internal fun RootfsDocumentsProvider.fileForDocumentId(
    documentId: String?, resolveFinal: Boolean
): File {
    val base = baseDir()
    if (documentId.isNullOrEmpty() || documentId == RootfsDocumentsProvider.ROOT_DOCUMENT_ID) {
        return base
    }
    var current = base
    val parts = documentId.split("/")
    for ((index, part) in parts.withIndex()) {
        if (part.isEmpty() || part == "." || part == "..") {
            throw FileNotFoundException("Invalid documentId: $documentId")
        }
        if (RootfsDocumentsProvider.isSymlink(current)) current = resolveSymlink(current)
        current = childExactOrCase(current, part)
        val last = index == parts.lastIndex
        if ((!last || resolveFinal) && RootfsDocumentsProvider.isSymlink(current)) {
            current = resolveSymlink(current)
        }
    }
    if (!RootfsDocumentsProvider.isInside(current, base)) {
        throw FileNotFoundException(
            "documentId outside rootfs: $documentId"
        )
    }
    return current
}

@Throws(FileNotFoundException::class)
internal fun RootfsDocumentsProvider.existingFile(documentId: String, resolveFinal: Boolean): File {
    val raw = fileForDocumentId(documentId, false)
    val rawIsSymlink = RootfsDocumentsProvider.isSymlink(raw)
    val file = if (resolveFinal && rawIsSymlink) resolveSymlink(raw) else raw
    if (!file.exists() && !rawIsSymlink) {
        throw FileNotFoundException("Not found: $documentId")
    }
    return file
}

internal fun RootfsDocumentsProvider.notifyChanged(documentId: String) {
    val ctx = context ?: return
    ctx.contentResolver.notifyChange(
        DocumentsContract.buildChildDocumentsUri(
            RootfsDocumentsProvider.AUTHORITY, RootfsDocumentsProvider.parentDocumentId(documentId)
        ), null
    )
    ctx.contentResolver.notifyChange(
        DocumentsContract.buildDocumentUri(RootfsDocumentsProvider.AUTHORITY, documentId), null
    )
}

// ---------- Query ----------
