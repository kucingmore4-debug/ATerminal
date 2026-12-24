package lauz.dev.ui.agents

import android.content.Intent
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import lauz.dev.ui.showSnackbar

// ---------- lampiran ----------

internal fun AgentsController.pickAttachment(mime: String = "*/*") {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
    intent.addCategory(Intent.CATEGORY_OPENABLE)
    intent.type = mime
    activity.startActivityForResult(intent,
        AgentsController.REQUEST_ATTACH)
}

internal fun AgentsController.onAttachmentPicked(uri: Uri?) {
    if (uri == null) return
    Thread({
        try {
            val mime = activity.contentResolver.getType(uri)
            val out = ByteArrayOutputStream()
            val input = activity.contentResolver.openInputStream(uri)
                ?: throw Exception("Couldn't open the file")
            input.use { stream ->
                val buffer = ByteArray(8192)
                while (true) {
                    val read = stream.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > 10 * 1024 * 1024) {
                        throw Exception("File is larger than 10 MB")
                    }
                }
            }
            val bytes = out.toByteArray()
            val segment = uri.lastPathSegment
            var name = if (segment.isNullOrEmpty()) "attachment"
                else segment
            if (name.contains("/")) {
                name = name.substring(name.lastIndexOf('/') + 1)
            }
            val fileName = name
            val fileMime = mime
            ui.post {
                attachmentName = fileName
                attachmentMime = fileMime
                attachmentBase64 =
                    Base64.encodeToString(bytes, Base64.NO_WRAP)
                attachmentText = if (fileMime != null
                        && (fileMime.startsWith("text/")
                        || fileMime == "application/json"))
                    String(bytes, StandardCharsets.UTF_8) else null
                refreshAttachmentChip()
                refreshComposerSend()
                setComposerExpanded(true)
            }
        } catch (e: Exception) {
            ui.post {
                activity.showSnackbar("Failed to attach: " + e.message)
            }
        }
    }, "agent-attach").start()
}

internal fun AgentsController.clearAttachment() {
    attachmentName = null
    attachmentMime = null
    attachmentBase64 = null
    attachmentText = null
}
