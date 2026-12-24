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

/**
 * DocumentsProvider supaya rootfs bisa dibuka dari aplikasi Files Android
 * (copy, paste, delete, rename, buat file/folder, buka file di app lain).
 *
 * Struktur yang ditampilkan mengikuti path fisiknya:
 * filesDir/rootfs (root provider) > Ubuntu > filesystem > isi Ubuntu.
 * Jadi documentId adalah path relatif dari filesDir/rootfs, contoh
 * "Ubuntu/filesystem/root/.bashrc". Tiga folder struktural (rootfs, Ubuntu,
 * filesystem) tidak bisa dihapus/diganti nama/dipindah dari Files; isinya
 * bebas dikelola.
 *
 * Symlink di dalam filesystem diselesaikan dengan aturan guest: target
 * absolut seperti /usr/bin dibaca sebagai filesystem/usr/bin, bukan path
 * Android. Menghapus symlink menghapus link-nya saja, bukan targetnya.
 */
class RootfsDocumentsProvider : DocumentsProvider() {

    // Cache path dasar; diisi baseDir()/filesystemDir() di
    // RootfsDocumentPaths.kt. Path-nya tetap selama proses hidup.
    internal var cachedBaseDir: File? = null
    internal var cachedFilesystemDir: File? = null

    override fun onCreate(): Boolean {
        // Provider dibuat di main thread saat proses start: jangan
        // migrasi layout/mkdirs di sini. baseDir() jalan malas di
        // query pertama (binder thread).
        return true
    }

    // ---------- Path dasar ----------

    override fun queryRoots(projection: Array<String>?): Cursor {
        val columns = projection ?: DEFAULT_ROOT_PROJECTION
        val cursor = MatrixCursor(columns)
        val row = cursor.newRow()
        for (column in columns) {
            when (column) {
                DocumentsContract.Root.COLUMN_ROOT_ID -> row.add(ROOT_ID)
                DocumentsContract.Root.COLUMN_DOCUMENT_ID ->
                    row.add(ROOT_DOCUMENT_ID)
                DocumentsContract.Root.COLUMN_TITLE -> row.add("ATerminal")
                DocumentsContract.Root.COLUMN_SUMMARY ->
                    row.add("rootfs/Ubuntu/filesystem")
                DocumentsContract.Root.COLUMN_FLAGS -> row.add(
                    DocumentsContract.Root.FLAG_LOCAL_ONLY or
                        DocumentsContract.Root.FLAG_SUPPORTS_CREATE or
                        DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD or
                        DocumentsContract.Root.FLAG_SUPPORTS_SEARCH
                )
                DocumentsContract.Root.COLUMN_MIME_TYPES -> row.add("*/*")
                DocumentsContract.Root.COLUMN_AVAILABLE_BYTES ->
                    row.add(baseDir().freeSpace)
                DocumentsContract.Root.COLUMN_ICON ->
                    row.add(R.drawable.ic_launcher)
                else -> row.add(null)
            }
        }
        return cursor
    }

    private fun addDocumentRow(
        cursor: MatrixCursor, columns: Array<String>,
        documentId: String, file: File
    ) {
        // Stat hanya untuk kolom yang diminta, dan isSymlink cukup
        // sekali: folder besar (usr/bin) sebelumnya membayar
        // lstat/readlink/stat berulang untuk tiap baris.
        val link = isSymlink(file)
        val resolved by lazy { if (link) resolveSymlink(file) else file }
        val directory by lazy { resolved.isDirectory }
        val row = cursor.newRow()
        for (column in columns) {
            when (column) {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID ->
                    row.add(documentId)
                DocumentsContract.Document.COLUMN_DISPLAY_NAME ->
                    row.add(displayName(documentId, file))
                DocumentsContract.Document.COLUMN_MIME_TYPE -> row.add(
                    if (directory) DocumentsContract.Document.MIME_TYPE_DIR
                    else mimeType(file.name)
                )
                DocumentsContract.Document.COLUMN_FLAGS -> {
                    var flags = 0
                    if (directory) {
                        flags = flags or
                            DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE
                    } else {
                        flags = flags or
                            DocumentsContract.Document.FLAG_SUPPORTS_WRITE
                    }
                    if (!isProtected(documentId)) {
                        flags = flags or
                            DocumentsContract.Document.FLAG_SUPPORTS_DELETE or
                            DocumentsContract.Document.FLAG_SUPPORTS_RENAME or
                            DocumentsContract.Document.FLAG_SUPPORTS_COPY or
                            DocumentsContract.Document.FLAG_SUPPORTS_MOVE or
                            DocumentsContract.Document.FLAG_SUPPORTS_REMOVE
                    }
                    row.add(flags)
                }
                DocumentsContract.Document.COLUMN_SIZE ->
                    row.add(if (directory) null else resolved.length())
                DocumentsContract.Document.COLUMN_LAST_MODIFIED ->
                    row.add(resolved.lastModified())
                DocumentsContract.Document.COLUMN_SUMMARY -> {
                    var summary: String? = null
                    if (link) {
                        try {
                            val target = Os.readlink(file.absolutePath)
                            summary = if (resolved.exists()) {
                                "→ $target"
                            } else {
                                "Broken symlink → $target"
                            }
                        } catch (ignored: ErrnoException) {
                        }
                    }
                    row.add(summary)
                }
                else -> row.add(null)
            }
        }
    }

    @Throws(FileNotFoundException::class)
    override fun queryDocument(
        documentId: String, projection: Array<String>?
    ): Cursor {
        val columns = projection ?: DEFAULT_DOCUMENT_PROJECTION
        val cursor = MatrixCursor(columns)
        addDocumentRow(
            cursor, columns, documentId, existingFile(documentId, false)
        )
        return cursor
    }

    @Throws(FileNotFoundException::class)
    override fun queryChildDocuments(
        parentDocumentId: String, projection: Array<String>?,
        sortOrder: String?
    ): Cursor {
        val columns = projection ?: DEFAULT_DOCUMENT_PROJECTION
        val cursor = MatrixCursor(columns)
        val parent = existingFile(parentDocumentId, true)
        if (!parent.isDirectory) {
            throw FileNotFoundException("Not a folder: $parentDocumentId")
        }
        val children = parent.listFiles() ?: return cursor
        // Tentukan folder/bukan sekali per anak sebelum sort.
        // Comparator lama menyelesaikan symlink di setiap
        // perbandingan: O(n log n) lstat+readlink untuk folder
        // besar seperti usr/bin.
        val decorated = children.mapNotNull { child ->
            val resolved = if (isSymlink(child)) {
                resolveSymlink(child)
            } else {
                child
            }
            // Artefak .l2s putus proot disembunyikan: klien Files
            // yang copy folder membuka tiap anak satu-satu, satu
            // artefak putus menggagalkan seluruh copy.
            if (isBrokenL2sArtifact(child, resolved)) {
                null
            } else {
                child to resolved.isDirectory
            }
        }.sortedWith { a, b ->
            if (a.second != b.second) {
                if (a.second) -1 else 1
            } else {
                a.first.name.compareTo(b.first.name, ignoreCase = true)
            }
        }
        for ((child, _) in decorated) {
            val childId = if (parentDocumentId == ROOT_DOCUMENT_ID) {
                child.name
            } else {
                parentDocumentId + "/" + child.name
            }
            addDocumentRow(cursor, columns, childId, child)
        }
        return cursor
    }

    override fun querySearchDocuments(
        rootId: String, query: String?, projection: Array<String>?
    ): Cursor {
        val columns = projection ?: DEFAULT_DOCUMENT_PROJECTION
        val cursor = MatrixCursor(columns)
        val needle = query?.lowercase(Locale.US) ?: ""
        // Bawa File bersama documentId: sebelumnya tiap node
        // menyusuri ulang path dari base (lstat per komponen).
        // Cap node yang dikunjungi supaya search kata langka tidak
        // menyapu seluruh rootfs (100k+ file) di binder thread
        // sampai Files timeout.
        val stack: Deque<Pair<String, File>> = ArrayDeque()
        stack.add(ROOT_DOCUMENT_ID to baseDir())
        var found = 0
        var visited = 0
        while (!stack.isEmpty() && found < 100 && visited < 20_000) {
            val (documentId, file) = stack.removeFirst()
            visited++
            if (documentId != ROOT_DOCUMENT_ID &&
                !isBrokenL2sArtifact(file) &&
                file.name.lowercase(Locale.US).contains(needle)
            ) {
                addDocumentRow(cursor, columns, documentId, file)
                found++
            }
            // Folder symlink tidak dituruni: mencegah siklus dan
            // keluar dari rootfs lewat target symlink.
            if (!isSymlink(file) && file.isDirectory) {
                val children = file.listFiles()
                if (children != null) {
                    for (child in children) {
                        stack.addLast(
                            (if (documentId == ROOT_DOCUMENT_ID) {
                                child.name
                            } else {
                                documentId + "/" + child.name
                            }) to child
                        )
                    }
                }
            }
        }
        return cursor
    }

    override fun isChildDocument(
        parentDocumentId: String, documentId: String
    ): Boolean {
        // documentId dengan komponen .. / absolut bukan anak
        // folder mana pun di rootfs, termasuk root provider.
        if (documentId.startsWith("/") ||
            documentId.split("/").any { it == ".." || it.isEmpty() }
        ) {
            return false
        }
        if (parentDocumentId == ROOT_DOCUMENT_ID) return true
        return documentId == parentDocumentId ||
            documentId.startsWith("$parentDocumentId/")
    }

    @Throws(FileNotFoundException::class)
    override fun getDocumentType(documentId: String): String {
        val file = existingFile(documentId, true)
        return if (file.isDirectory) {
            DocumentsContract.Document.MIME_TYPE_DIR
        } else {
            mimeType(file.name)
        }
    }

    // ---------- Baca / tulis ----------

    @Throws(FileNotFoundException::class)
    override fun openDocument(
        documentId: String, mode: String, signal: CancellationSignal?
    ): ParcelFileDescriptor {
        val raw = fileForDocumentId(documentId, false)
        val file = fileForDocumentId(documentId, true)
        val writing = mode.contains("w") || mode.contains("a")
        if (!file.exists()) {
            if (!writing) {
                if (isSymlink(raw)) {
                    val target = try {
                        Os.readlink(raw.absolutePath)
                    } catch (ignored: ErrnoException) {
                        "?"
                    }
                    throw FileNotFoundException(
                        "Broken symlink: $documentId → $target " +
                            "(target not found in Ubuntu)"
                    )
                }
                throw FileNotFoundException("Not found: $documentId")
            }
            file.parentFile?.mkdirs()
            try {
                if (!file.createNewFile()) {
                    throw FileNotFoundException(
                        "Could not create $documentId"
                    )
                }
            } catch (e: IOException) {
                throw FileNotFoundException(e.message)
            }
        }
        if (file.isDirectory) {
            throw FileNotFoundException("Could not open folder: $documentId")
        }
        if (writing && !file.canWrite()) file.setWritable(true)
        return ParcelFileDescriptor.open(
            file, ParcelFileDescriptor.parseMode(mode)
        )
    }

    @Throws(FileNotFoundException::class)
    override fun createDocument(
        parentDocumentId: String, mimeType: String, displayName: String
    ): String {
        val parent = existingFile(parentDocumentId, true)
        if (!parent.isDirectory) {
            throw FileNotFoundException("Not a folder: $parentDocumentId")
        }
        var name = checkedName(displayName)
        val directory = mimeType == DocumentsContract.Document.MIME_TYPE_DIR
        if (!directory && !name.contains(".")) {
            val ext = MimeTypeMap.getSingleton()
                .getExtensionFromMimeType(mimeType)
            if (ext != null && ext != "bin") name = "$name.$ext"
        }
        val dest = uniqueFile(parent, name)
        try {
            val ok = if (directory) dest.mkdir() else dest.createNewFile()
            if (!ok) throw IOException("Could not create ${dest.name}")
            Os.chmod(dest.absolutePath, if (directory) 0x1ED else 0x1A4) // 0755 / 0644
        } catch (e: IOException) {
            throw FileNotFoundException(e.message)
        } catch (e: ErrnoException) {
            throw FileNotFoundException(e.message)
        }
        val documentId = childDocumentId(parentDocumentId, dest.name)
        notifyChanged(documentId)
        return documentId
    }

    @Throws(FileNotFoundException::class)
    override fun deleteDocument(documentId: String) {
        if (isProtected(documentId)) {
            throw FileNotFoundException(
                "Structural folder rootfs/Ubuntu/filesystem cannot be deleted"
            )
        }
        val file = existingFile(documentId, false)
        try {
            deleteRecursive(file)
        } catch (e: IOException) {
            throw FileNotFoundException(e.message)
        }
        notifyChanged(documentId)
    }

    @Throws(FileNotFoundException::class)
    override fun removeDocument(documentId: String, parentDocumentId: String) {
        deleteDocument(documentId)
    }

    @Throws(FileNotFoundException::class)
    override fun renameDocument(
        documentId: String, displayName: String
    ): String {
        if (isProtected(documentId)) {
            throw FileNotFoundException(
                "Structural folder rootfs/Ubuntu/filesystem cannot be renamed"
            )
        }
        val file = existingFile(documentId, false)
        val dest = File(file.parentFile, checkedName(displayName))
        if (dest.absolutePath == file.absolutePath) {
            // Rename ke nama yang sama: sukses tanpa perubahan,
            // bukan error "name already in use" oleh dirinya sendiri.
            return documentId
        }
        if (dest.exists() || isSymlink(dest)) {
            throw FileNotFoundException("Name already in use: $displayName")
        }
        if (!file.renameTo(dest)) {
            throw FileNotFoundException("Could not rename $documentId")
        }
        val newId = childDocumentId(parentDocumentId(documentId), dest.name)
        notifyChanged(documentId)
        notifyChanged(newId)
        return newId
    }

    @Throws(FileNotFoundException::class)
    override fun copyDocument(
        sourceDocumentId: String, targetParentDocumentId: String
    ): String {
        if (isProtected(sourceDocumentId)) {
            throw FileNotFoundException(
                "Structural folder rootfs/Ubuntu/filesystem cannot be copied whole"
            )
        }
        checkNotIntoItself(sourceDocumentId, targetParentDocumentId)
        val source = existingFile(sourceDocumentId, false)
        val targetParent = existingFile(targetParentDocumentId, true)
        if (!targetParent.isDirectory) {
            throw FileNotFoundException(
                "Not a folder: $targetParentDocumentId"
            )
        }
        checkNotIntoItselfFiles(source, targetParent)
        val dest = uniqueFile(targetParent, source.name)
        try {
            copyRecursive(source, dest)
        } catch (e: IOException) {
            // Jangan tinggalkan salinan setengah jadi.
            try {
                deleteRecursive(dest)
            } catch (ignored: Exception) {
            }
            throw FileNotFoundException(e.message)
        }
        val documentId = childDocumentId(targetParentDocumentId, dest.name)
        notifyChanged(documentId)
        return documentId
    }

    @Throws(FileNotFoundException::class)
    override fun moveDocument(
        sourceDocumentId: String, sourceParentDocumentId: String,
        targetParentDocumentId: String
    ): String {
        if (isProtected(sourceDocumentId)) {
            throw FileNotFoundException(
                "Structural folder rootfs/Ubuntu/filesystem cannot be moved"
            )
        }
        checkNotIntoItself(sourceDocumentId, targetParentDocumentId)
        val source = existingFile(sourceDocumentId, false)
        val targetParent = existingFile(targetParentDocumentId, true)
        if (!targetParent.isDirectory) {
            throw FileNotFoundException(
                "Not a folder: $targetParentDocumentId"
            )
        }
        checkNotIntoItselfFiles(source, targetParent)
        val dest = uniqueFile(targetParent, source.name)
        if (!source.renameTo(dest)) {
            try {
                copyRecursive(source, dest)
            } catch (e: IOException) {
                // Copy gagal: bersihkan dest parsial, source utuh.
                try {
                    deleteRecursive(dest)
                } catch (ignored: Exception) {
                }
                throw FileNotFoundException(e.message)
            }
            try {
                deleteRecursive(source)
            } catch (ignored: IOException) {
                // Copy sudah lengkap di dest; gagal menghapus source
                // menyisakan duplikat, bukan alasan menghapus dest
                // (itu bisa menghilangkan satu-satunya salinan utuh).
            }
        }
        val documentId = childDocumentId(targetParentDocumentId, dest.name)
        notifyChanged(sourceDocumentId)
        notifyChanged(documentId)
        return documentId
    }

    companion object {
        const val AUTHORITY: String = "lauz.dev.documents"
        internal const val ROOT_ID = "rootfs"
        internal const val ROOT_DOCUMENT_ID = "."

        internal val DEFAULT_ROOT_PROJECTION: Array<String> = arrayOf(
            DocumentsContract.Root.COLUMN_ROOT_ID,
            DocumentsContract.Root.COLUMN_DOCUMENT_ID,
            DocumentsContract.Root.COLUMN_TITLE,
            DocumentsContract.Root.COLUMN_SUMMARY,
            DocumentsContract.Root.COLUMN_FLAGS,
            DocumentsContract.Root.COLUMN_MIME_TYPES,
            DocumentsContract.Root.COLUMN_AVAILABLE_BYTES,
            DocumentsContract.Root.COLUMN_ICON
        )

        internal val DEFAULT_DOCUMENT_PROJECTION: Array<String> = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_FLAGS,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SUMMARY
        )

        /**
         * Beri tahu Files bahwa isi distro berubah dari luar provider
         * (install/hapus Ubuntu, install/hapus toolchain), supaya tidak
         * menampilkan isi lama sampai di-refresh manual.
         */
        @JvmStatic
        fun notifyDistroChanged(context: Context?) {
            if (context == null) return
            val resolver = context.contentResolver
            resolver.notifyChange(
                DocumentsContract.buildRootsUri(AUTHORITY), null
            )
            for (id in arrayOf(
                ROOT_DOCUMENT_ID, "Ubuntu",
                "Ubuntu/filesystem", "Ubuntu/filesystem/opt"
            )) {
                resolver.notifyChange(
                    DocumentsContract.buildChildDocumentsUri(AUTHORITY, id),
                    null
                )
            }
        }

        internal fun isProtected(documentId: String): Boolean =
            documentId.isEmpty() ||
                documentId == ROOT_DOCUMENT_ID ||
                // childExactOrCase memetakan id beda huruf besar
                // kecil ("ubuntu/filesystem") ke folder struktural
                // yang sama, jadi proteksinya juga harus
                // case-insensitive; kalau tidak, delete/move/copy
                // id itu menghapus/memindah seluruh distro.
                documentId.equals("Ubuntu", ignoreCase = true) ||
                documentId.equals("Ubuntu/filesystem", ignoreCase = true)

        internal fun parentDocumentId(documentId: String): String {
            val slash = documentId.lastIndexOf('/')
            return if (slash < 0) ROOT_DOCUMENT_ID
            else documentId.substring(0, slash)
        }

        internal fun displayName(documentId: String, file: File): String =
            if (documentId == ROOT_DOCUMENT_ID) "rootfs" else file.name

        internal fun isSymlink(file: File): Boolean = try {
            OsConstants.S_ISLNK(Os.lstat(file.absolutePath).st_mode)
        } catch (e: ErrnoException) {
            false
        }

        internal fun isInside(file: File, parent: File): Boolean {
            val path = normalizePath(file.absolutePath)
            val root = normalizePath(parent.absolutePath)
            return path == root || path.startsWith("$root/")
        }

        internal fun normalizePath(path: String): String {
            val parts: Deque<String> = ArrayDeque()
            for (part in path.split("/")) {
                if (part.isEmpty() || part == ".") continue
                if (part == "..") {
                    if (!parts.isEmpty()) parts.removeLast()
                } else {
                    parts.addLast(part)
                }
            }
            val sb = StringBuilder()
            for (part in parts) sb.append('/').append(part)
            return if (sb.isEmpty()) "/" else sb.toString()
        }

        internal fun mimeType(name: String): String {
            val dot = name.lastIndexOf('.')
            if (dot > 0 && dot < name.length - 1) {
                val ext = name.substring(dot + 1).lowercase(Locale.US)
                val mime = MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(ext)
                if (mime != null) return mime
                if (ext == "md") return "text/markdown"
                if (ext == "log" || ext == "conf" || ext == "cfg" ||
                    ext == "ini" || ext == "toml"
                ) return "text/plain"
                if (ext == "sh" || ext == "bash") return "text/x-shellscript"
                if (ext == "py") return "text/x-python"
                if (ext == "yaml" || ext == "yml") return "text/yaml"
            }
            return "application/octet-stream"
        }

        @Throws(FileNotFoundException::class)
        private fun checkedName(displayName: String?): String {
            val name = displayName?.trim() ?: ""
            if (name.isEmpty() || name.contains("/") ||
                name == "." || name == ".."
            ) {
                throw FileNotFoundException("Invalid name: $displayName")
            }
            return name
        }

        private fun uniqueFile(parent: File, name: String): File {
            var dest = File(parent, name)
            if (!dest.exists() && !isSymlink(dest)) return dest
            val dot = name.lastIndexOf('.')
            val stem = if (dot > 0) name.substring(0, dot) else name
            val ext = if (dot > 0) name.substring(dot) else ""
            var i = 1
            while (true) {
                dest = File(parent, "$stem ($i)$ext")
                if (!dest.exists() && !isSymlink(dest)) return dest
                i++
            }
        }

        internal fun childDocumentId(
            parentDocumentId: String, name: String
        ): String =
            if (parentDocumentId == ROOT_DOCUMENT_ID) name
            else "$parentDocumentId/$name"

        @Throws(IOException::class)
        private fun deleteRecursive(file: File) {
            if (!isSymlink(file) && file.isDirectory) {
                val children = file.listFiles()
                if (children != null) {
                    // Satu anak gagal (mis. symlink putus/izin)
                    // tidak menghentikan penghapusan anak lain.
                    var failure: IOException? = null
                    for (child in children) {
                        try {
                            deleteRecursive(child)
                        } catch (e: IOException) {
                            if (failure == null) failure = e
                        }
                    }
                    if (failure != null &&
                        children.any {
                            it.exists() || isSymlink(it)
                        }
                    ) {
                        throw failure
                    }
                }
            }
            if (!file.delete() && (file.exists() || isSymlink(file))) {
                file.setWritable(true)
                if (!file.delete()) {
                    throw IOException("Could not delete $file")
                }
            }
        }
    }
}
