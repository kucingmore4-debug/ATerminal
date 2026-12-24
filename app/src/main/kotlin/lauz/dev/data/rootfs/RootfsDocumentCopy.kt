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

@Throws(IOException::class)
internal fun RootfsDocumentsProvider.copyRecursive(
    source: File, dest: File, buffer: ByteArray = ByteArray(64 * 1024)
) {
    if (RootfsDocumentsProvider.isSymlink(source)) {
        try {
            Os.symlink(
                Os.readlink(source.absolutePath), dest.absolutePath
            )
        } catch (e: ErrnoException) {
            throw IOException(e.message)
        }
        return
    }
    if (source.isDirectory) {
        if (!dest.mkdir()) throw IOException("Could not create $dest")
        val children = source.listFiles()
        if (children != null) {
            for (child in children) {
                // Artefak .l2s putus proot dilewati, dan satu
                // symlink putus lain yang gagal disalin tidak
                // menggagalkan copy seluruh folder.
                if (isBrokenL2sArtifact(child)) continue
                try {
                    // Buffer yang sama dipakai ulang seluruh
                    // rekursi, bukan alokasi 64K baru per file.
                    copyRecursive(child, File(dest, child.name), buffer)
                } catch (e: IOException) {
                    if (!RootfsDocumentsProvider.isSymlink(child)) {
                        throw e
                    }
                    try {
                        deleteRecursiveQuiet(File(dest, child.name))
                    } catch (ignored: Exception) {
                    }
                }
            }
        }
    } else {
        FileInputStream(source).use { input ->
            FileOutputStream(dest).use { out ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                }
            }
        }
    }
    dest.setLastModified(source.lastModified())
    try {
        Os.chmod(
            dest.absolutePath,
            Os.lstat(source.absolutePath).st_mode and 0x1FF // 0777
        )
    } catch (ignored: ErrnoException) {
    }
}

@Throws(FileNotFoundException::class)
internal fun RootfsDocumentsProvider.checkNotIntoItself(
    sourceDocumentId: String, targetParentDocumentId: String
) {
    if (targetParentDocumentId == sourceDocumentId ||
        targetParentDocumentId.startsWith("$sourceDocumentId/")
    ) {
        throw FileNotFoundException("Cannot copy a folder into itself")
    }
}

/**
 * Versi path fisik: target parent bisa berupa symlink ke folder
 * source itu sendiri dengan documentId berbeda, lolos cek leksikal
 * di atas lalu copy rekursif masuk ke dirinya tanpa henti.
 */
@Throws(FileNotFoundException::class)
internal fun RootfsDocumentsProvider.checkNotIntoItselfFiles(
    source: File, targetParent: File
) {
    if (RootfsDocumentsProvider.isSymlink(source) ||
        !source.isDirectory
    ) {
        return
    }
    val sourcePath = try {
        source.canonicalPath
    } catch (ignored: IOException) {
        source.absolutePath
    }
    val targetPath = try {
        targetParent.canonicalPath
    } catch (ignored: IOException) {
        targetParent.absolutePath
    }
    if (targetPath == sourcePath ||
        targetPath.startsWith("$sourcePath/")
    ) {
        throw FileNotFoundException("Cannot copy a folder into itself")
    }
}

private fun deleteRecursiveQuiet(file: File) {
    if (!RootfsDocumentsProvider.isSymlink(file) && file.isDirectory) {
        file.listFiles()?.forEach { deleteRecursiveQuiet(it) }
    }
    file.delete()
}
