package lauz.dev.ui.agents

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.provider.DocumentsContract
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.regex.Pattern
import lauz.dev.R
import lauz.dev.core.markdown.Markdown
import lauz.dev.data.rootfs.RootfsDocumentsProvider
import lauz.dev.ui.MainActivity
import lauz.dev.ui.common.BottomSheet
import lauz.dev.ui.showSnackbar
import lauz.dev.ui.openTerminalWithCommand

// ---------- preview file ----------

internal fun AgentsController.readGuestText(guestPath: String): String? {
    try {
        val file = guestFile(guestPath)
        if (!file.isFile || file.length() > 512 * 1024) return null
        FileInputStream(file).use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                out.write(buffer, 0, read)
            }
            return out.toString(StandardCharsets.UTF_8.name())
        }
    } catch (e: Exception) {
        return null
    }
}

internal fun AgentsController.isImagePath(path: String): Boolean {
    val lower = path.lowercase(Locale.ROOT)
    return lower.endsWith(".png") || lower.endsWith(".jpg")
            || lower.endsWith(".jpeg") || lower.endsWith(".webp")
            || lower.endsWith(".gif")
}

/** Sheet preview file persis mockup: Diff | File | Preview. */
internal fun AgentsController.showFilePreview(
        entry: AgentsController.Entry) {
    val sheet = BottomSheet(activity, 0.9f)
    val box = LinearLayout(activity)
    box.orientation = LinearLayout.VERTICAL
    box.setPadding(dp(18), dp(6), dp(18), dp(10))
    sheet.content().addView(box, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT))

    val head = LinearLayout(activity)
    head.orientation = LinearLayout.HORIZONTAL
    head.gravity = Gravity.CENTER_VERTICAL
    head.addView(fileIconView(entry.filePath, 46))
    val headTexts = LinearLayout(activity)
    headTexts.orientation = LinearLayout.VERTICAL
    val headParams = LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    headParams.leftMargin = dp(12)
    headParams.rightMargin = dp(8)
    val name = text(fileNameOf(entry.filePath), 17,
        color(R.color.text_primary), "sansm")
    name.maxLines = 1
    name.ellipsize = TextUtils.TruncateAt.MIDDLE
    headTexts.addView(name)
    val path = text(fileDirOf(entry.filePath), 12,
        color(R.color.text_faint), "sans")
    path.maxLines = 1
    path.ellipsize = TextUtils.TruncateAt.START
    headTexts.addView(path)
    head.addView(headTexts, headParams)
    head.addView(badge(if (entry.fileCreated) "Created" else "Edited",
        entry.fileCreated))
    val spacer = LinearLayout(activity)
    head.addView(spacer, LinearLayout.LayoutParams(dp(8), dp(1)))
    addPlusMinus(head, entry)
    val close = text("✕", 15, color(R.color.text_muted), "sans")
    close.gravity = Gravity.CENTER
    close.setBackgroundResource(R.drawable.bg_icon_circle)
    close.setOnClickListener { sheet.dismiss() }
    val closeParams = LinearLayout.LayoutParams(dp(40), dp(40))
    closeParams.leftMargin = dp(10)
    head.addView(close, closeParams)
    box.addView(head)

    // Segmented Diff | File | Preview
    val segment = LinearLayout(activity)
    segment.orientation = LinearLayout.HORIZONTAL
    segment.background = glass(AgentsController.GLASS_DEEP,
        AgentsController.GLASS_BORDER, 14f)
    segment.setPadding(dp(4), dp(4), dp(4), dp(4))
    val segmentParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT)
    segmentParams.topMargin = dp(10)
    box.addView(segment, segmentParams)
    val tabs = arrayOf("Diff", "File", "Preview")
    val tabViews = arrayOfNulls<TextView>(3)
    for (i in tabs.indices) {
        val tab = text(tabs[i], 14.5f, color(R.color.text_primary), "sansm")
        tab.gravity = Gravity.CENTER
        tab.minHeight = dp(44)
        segment.addView(tab, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        tabViews[i] = tab
    }

    val contentFrame = FrameLayout(activity)
    contentFrame.background = glass(AgentsController.GLASS_DEEP,
        AgentsController.GLASS_BORDER, 14f)
    val frameParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
    frameParams.topMargin = dp(8)
    box.addView(contentFrame, frameParams)

    // Sheet tampil seketika dengan kerangka; baca file + hitung
    // diff/baris di background, render bertahap per chunk.
    val tabGeneration = intArrayOf(0)
    val showTab = arrayOfNulls<Runnable>(3)
    for (i in 0 until 3) {
        val index = i
        showTab[i] = Runnable {
            for (j in 0 until 3) {
                tabViews[j]!!.background = if (j == index)
                    glass(AgentsController.GLASS_SELECTED, 0x667C6CFF, 11f)
                    else null
                tabViews[j]!!.setTextColor(if (j == index) Color.WHITE
                    else color(R.color.text_muted))
            }
            val generation = ++tabGeneration[0]
            contentFrame.removeAllViews()
            val loading = text("Loading…", 13,
                color(R.color.text_muted), "sans")
            loading.gravity = Gravity.CENTER
            contentFrame.addView(loading, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT))
            val faint = color(R.color.text_faint)
            Thread {
                val data = try {
                    previewData(entry, index, faint)
                } catch (e: OutOfMemoryError) {
                    PreviewData.Message(
                        "Couldn't load the preview (out of memory).")
                } catch (e: Exception) {
                    PreviewData.Message(
                        "Couldn't load the preview: " + e.message)
                }
                activity.runOnUiThread {
                    if (tabGeneration[0] != generation) return@runOnUiThread
                    contentFrame.removeAllViews()
                    contentFrame.addView(previewView(data, sheet),
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT))
                }
            }.start()
        }
        tabViews[i]!!.setOnClickListener { showTab[index]?.run() }
    }
    showTab[if (entry.hasDiff) 0 else 1]?.run()

    val actions = LinearLayout(activity)
    actions.orientation = LinearLayout.HORIZONTAL
    val actionsParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT)
    actionsParams.topMargin = dp(8)
    box.addView(actions, actionsParams)
    val copy = secondaryButton("Copy path")
    copy.textSize = 13f
    copy.setOnClickListener {
        val clipboard = activity
            .getSystemService(Context.CLIPBOARD_SERVICE)
                as ClipboardManager?
        clipboard?.setPrimaryClip(
            ClipData.newPlainText("path", entry.filePath))
        activity.showSnackbar("Path copied: " + entry.filePath)
    }
    actions.addView(copy, LinearLayout.LayoutParams(0, dp(50), 1f))
    val files = secondaryButton("Open in Files")
    files.textSize = 13f
    val filesParams = LinearLayout.LayoutParams(0, dp(50), 1f)
    filesParams.leftMargin = dp(8)
    files.setOnClickListener { openInFiles(entry.filePath) }
    actions.addView(files, filesParams)
    val terminal = primaryButton("Open in Terminal")
    terminal.textSize = 13f
    val terminalParams = LinearLayout.LayoutParams(0, dp(50), 1.25f)
    terminalParams.leftMargin = dp(8)
    terminal.setOnClickListener {
        sheet.dismiss()
        val dir = fileDirOf(entry.filePath).replace("'", "'\\''")
        activity.openTerminalWithCommand(fileNameOf(entry.filePath),
            "cd '" + dir + "'")
    }
    actions.addView(terminal, terminalParams)
    sheet.show()
}

internal fun AgentsController.openInFiles(guestPath: String) {
    try {
        val documentId = "Ubuntu/filesystem" + guestPath
        val uri = DocumentsContract.buildDocumentUri(
            RootfsDocumentsProvider.AUTHORITY, documentId)
        val intent = Intent(Intent.ACTION_VIEW)
        intent.setDataAndType(uri, "*/*")
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        activity.startActivity(intent)
    } catch (e: Exception) {
        activity.showSnackbar("Couldn't open in Files: " + e.message)
    }
}

// ---------- data preview (dihitung di background, di-cache) ----------

internal class PreviewLine(
    val prefix: String,
    val text: String,
    val fg: Int,
    val bg: Int,
    val syntax: Boolean
)

internal sealed class PreviewData {
    class Lines(val lines: List<PreviewLine>) : PreviewData()
    class MdBlocks(val blocks: List<String>) : PreviewData()
    class Image(val bitmap: android.graphics.Bitmap) : PreviewData()
    class Message(val text: String) : PreviewData()
}

/** Cache kecil hasil hitung preview; kunci path+mtime+ukuran+hash diff. */
internal object PreviewCache {
    // Budget karakter total, bukan cuma jumlah entri: 6 hasil
    // 512 KB tetap bisa menahan belasan MB span/teks.
    private const val MAX_ENTRY_CHARS = 600_000
    private const val MAX_LINES_CHARS = 1_500_000
    private const val MAX_BLOCKS_CHARS = 1_000_000
    private val lines = LinkedHashMap<String, List<PreviewLine>>()
    private val blocks = LinkedHashMap<String, List<String>>()
    private var linesChars = 0
    private var blocksChars = 0
    private fun linesSize(value: List<PreviewLine>): Int {
        var total = 0
        for (line in value) total += line.prefix.length + line.text.length
        return total
    }
    @Synchronized fun getLines(key: String) = lines[key]
    @Synchronized fun putLines(key: String, value: List<PreviewLine>) {
        val size = linesSize(value)
        if (size > MAX_ENTRY_CHARS) return
        lines.remove(key)?.let { linesChars -= linesSize(it) }
        lines[key] = value
        linesChars += size
        while (lines.size > 6 || linesChars > MAX_LINES_CHARS) {
            val eldest = lines.keys.first()
            linesChars -= linesSize(lines.remove(eldest)!!)
        }
    }
    @Synchronized fun getBlocks(key: String) = blocks[key]
    @Synchronized fun putBlocks(key: String, value: List<String>) {
        var size = 0
        for (block in value) size += block.length
        if (size > MAX_ENTRY_CHARS) return
        blocks.remove(key)?.let { old ->
            for (block in old) blocksChars -= block.length
        }
        blocks[key] = value
        blocksChars += size
        while (blocks.size > 4 || blocksChars > MAX_BLOCKS_CHARS) {
            val eldest = blocks.keys.first()
            for (block in blocks.remove(eldest)!!) {
                blocksChars -= block.length
            }
        }
    }
}

internal fun AgentsController.previewCacheKey(
        entry: AgentsController.Entry, tab: Int): String {
    val file = try { guestFile(entry.filePath) } catch (e: Exception) { null }
    val stamp = if (file != null && file.isFile)
        file.lastModified().toString() + ":" + file.length() else "none"
    val diffHash = (entry.fileOldText?.hashCode() ?: 0) * 31 +
        entry.fileNewText.hashCode()
    return tab.toString() + "|" + entry.filePath + "|" + stamp +
        "|" + entry.hasDiff + "|" + diffHash
}

/** Jalan di background thread: baca file, hitung baris diff/file. */
internal fun AgentsController.previewData(
        entry: AgentsController.Entry, tab: Int, faint: Int): PreviewData {
    val key = previewCacheKey(entry, tab)
    if (tab == 2 && isImagePath(entry.filePath)) {
        return try {
            val file = guestFile(entry.filePath)
            val bounds = BitmapFactory.Options()
            bounds.inJustDecodeBounds = true
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val opts = BitmapFactory.Options()
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 1080
                    || bounds.outHeight / (sample * 2) >= 1080) {
                sample *= 2
            }
            opts.inSampleSize = sample
            val bitmap = BitmapFactory.decodeFile(file.absolutePath, opts)
            if (bitmap != null) PreviewData.Image(bitmap)
            else PreviewData.Message("Couldn't read the image.")
        } catch (e: Exception) {
            PreviewData.Message("Couldn't read the image.")
        }
    }
    if (tab == 2 && entry.filePath.lowercase(Locale.ROOT)
            .endsWith(".md")) {
        PreviewCache.getBlocks(key)?.let { return PreviewData.MdBlocks(it) }
        val current = readGuestText(entry.filePath)
            ?: return PreviewData.Message(UNREADABLE)
        val blocks = mdBlocks(current)
        PreviewCache.putBlocks(key, blocks)
        return PreviewData.MdBlocks(blocks)
    }
    PreviewCache.getLines(key)?.let { return PreviewData.Lines(it) }
    val current = readGuestText(entry.filePath)
    val lines = if (tab == 0 && entry.hasDiff) {
        diffLines(entry, current, faint)
    } else {
        fileLines(current, faint)
    }
    // UNREADABLE tidak di-cache: file yang muncul lagi (atau
    // menyusut di bawah 512 KB) harus terbaca di buka berikutnya.
    if (current != null || (tab == 0 && entry.hasDiff)) {
        PreviewCache.putLines(key, lines)
    }
    return PreviewData.Lines(lines)
}

internal const val UNREADABLE = "Couldn't read the file from Ubuntu " +
    "(it may have been moved/deleted, or is >512 KB)."

/**
 * Pecah markdown jadi blok maks 120 baris DAN maks
 * PREVIEW_CHUNK_CHARS karakter (mana dulu). Baris tunggal yang
 * lebih panjang dari cap dipotong jadi blok-blok berurutan,
 * sisanya tetap bisa dilihat lewat Show more.
 */
internal fun mdBlocks(text: String): List<String> {
    if (text.length <= PREVIEW_CHUNK_CHARS &&
            text.count { it == '\n' } < PREVIEW_CHUNK) {
        return listOf(text)
    }
    val blocks = ArrayList<String>()
    val current = StringBuilder()
    var currentLines = 0
    fun flush() {
        if (currentLines > 0) {
            blocks.add(current.toString())
            current.setLength(0)
            currentLines = 0
        }
    }
    for (line in text.split("\n")) {
        var rest = line
        while (rest.length > PREVIEW_CHUNK_CHARS) {
            flush()
            blocks.add(rest.substring(0, PREVIEW_CHUNK_CHARS))
            rest = rest.substring(PREVIEW_CHUNK_CHARS)
        }
        if (currentLines > 0 &&
                (currentLines >= PREVIEW_CHUNK ||
                    current.length + 1 + rest.length >
                        PREVIEW_CHUNK_CHARS)) {
            flush()
        }
        if (currentLines > 0) current.append('\n')
        current.append(rest)
        currentLines++
    }
    flush()
    return if (blocks.isEmpty()) listOf(text) else blocks
}

/**
 * Baris fisik yang sangat panjang dipecah jadi segmen maks
 * PREVIEW_SEGMENT_CHARS; segmen lanjutan berprefix "↳" supaya
 * jelas masih baris yang sama dan tidak ada isi yang hilang.
 * Chunk render lalu dibatasi karakter, bukan cuma baris.
 */
internal fun addPreviewSegments(
        out: ArrayList<PreviewLine>, prefix: String, text: String,
        fg: Int, bg: Int, syntax: Boolean) {
    if (text.length <= PREVIEW_SEGMENT_CHARS) {
        out.add(PreviewLine(prefix, text, fg, bg, syntax))
        return
    }
    val continuation = if (prefix.length >= 2) {
        " ".repeat(prefix.length - 2) + "↳ "
    } else {
        "↳ "
    }
    var start = 0
    var first = true
    while (start < text.length) {
        val end = minOf(text.length, start + PREVIEW_SEGMENT_CHARS)
        out.add(PreviewLine(
            if (first) prefix else continuation,
            text.substring(start, end), fg, bg, syntax))
        first = false
        start = end
    }
}

internal fun AgentsController.diffLines(
        entry: AgentsController.Entry, currentText: String?,
        faint: Int): List<PreviewLine> {
    val out = ArrayList<PreviewLine>()
    val start = diffStartLine(entry, currentText)
    // Cap total diff untuk preview: teks ACP tidak dibatasi
    // 512 KB seperti baca file. Tiap sisi maks separuh budget
    // supaya sisi baru tidak kelaparan oleh sisi lama.
    val sideCap = PREVIEW_DIFF_MAX_CHARS / 2
    val oldRaw = entry.fileOldText ?: ""
    val newRaw = entry.fileNewText
    var truncated = oldRaw.length > sideCap || newRaw.length > sideCap
    val oldLines = if (oldRaw.isEmpty()) emptyList()
        else oldRaw.substring(0, minOf(oldRaw.length, sideCap))
            .split("\n")
    val newLines = if (newRaw.isEmpty()) emptyList()
        else newRaw.substring(0, minOf(newRaw.length, sideCap))
            .split("\n")
    out.add(PreviewLine("", "  " + start + " – " +
        (start + maxOf(newLines.size, oldLines.size) - 1) +
        "    " + fileNameOf(entry.filePath), faint, 0, false))
    var budget = PREVIEW_DIFF_MAX_LINES
    var number = start
    for (line in oldLines) {
        if (budget <= 0) { truncated = true; break }
        budget--
        addPreviewSegments(out, "",
            number.toString() + "  -  " + line,
            0xFFFCA5A5.toInt(), 0xCC1A0A0E.toInt(), false)
        number++
    }
    number = start
    for (line in newLines) {
        if (budget <= 0) { truncated = true; break }
        budget--
        addPreviewSegments(out, "",
            number.toString() + "  +  " + line,
            0xFFA7F3C9.toInt(), 0xCC071A14.toInt(), false)
        number++
    }
    if (truncated) {
        out.add(PreviewLine("", "… diff truncated for preview " +
            "(too large to show fully here). " +
            "Open the file to see the rest.", faint, 0, false))
    }
    return out
}

internal fun AgentsController.fileLines(
        currentText: String?, faint: Int): List<PreviewLine> {
    if (currentText == null) {
        return listOf(PreviewLine("", UNREADABLE, faint, 0, false))
    }
    val lines = currentText.split("\n")
    val width = lines.size.toString().length
    val out = ArrayList<PreviewLine>(lines.size)
    for (i in lines.indices) {
        addPreviewSegments(out,
            String.format("%" + width + "d", i + 1) + "  ",
            lines[i], 0, 0, true)
    }
    return out
}

/** Nomor baris awal potongan baru di file sekarang, 1-based. */
internal fun AgentsController.diffStartLine(
        entry: AgentsController.Entry, currentText: String?): Int {
    val newText = entry.fileNewText
    if (currentText == null || newText.isNullOrEmpty()) {
        return 1
    }
    val firstLine = newText.substringBefore("\n").trim()
    if (firstLine.isEmpty()) return 1
    val lines = currentText.split("\n")
    for (i in lines.indices) {
        if (lines[i].trim() == firstLine) return i + 1
    }
    return 1
}

// ---------- render bertahap (main thread, per chunk) ----------

internal const val PREVIEW_CHUNK = 120
internal const val PREVIEW_CHUNK_CHARS = 24 * 1024
internal const val PREVIEW_SEGMENT_CHARS = 8 * 1024
internal const val PREVIEW_INITIAL_CHUNKS = 2
internal const val PREVIEW_DIFF_MAX_CHARS = 256 * 1024
internal const val PREVIEW_DIFF_MAX_LINES = 6000

internal fun AgentsController.previewView(
        data: PreviewData, sheet: BottomSheet): View {
    return when (data) {
        is PreviewData.Lines -> chunkedCodeScroll(data.lines, sheet)
        is PreviewData.MdBlocks -> chunkedMdScroll(data.blocks, sheet)
        is PreviewData.Image -> {
            val image = ImageView(activity)
            image.setImageBitmap(data.bitmap)
            image.scaleType = ImageView.ScaleType.FIT_CENTER
            image.setPadding(dp(12), dp(12), dp(12), dp(12))
            image
        }
        is PreviewData.Message -> {
            val view = text(data.text, 13,
                color(R.color.text_muted), "sans")
            view.gravity = Gravity.CENTER
            view.setPadding(dp(16), dp(16), dp(16), dp(16))
            view
        }
    }
}

/**
 * Render per chunk maks 120 baris DAN maks PREVIEW_CHUNK_CHARS
 * karakter: awal 2 chunk, tiap klik Show more 1 chunk. File
 * 5000 baris / 1 baris 512 KB tidak pernah membangun span/layout
 * raksasa sekaligus di UI thread.
 */
internal fun AgentsController.chunkedCodeScroll(
        lines: List<PreviewLine>, sheet: BottomSheet): View {
    val vertical = ScrollView(activity)
    vertical.isVerticalScrollBarEnabled = false
    val horizontal = HorizontalScrollView(activity)
    horizontal.isHorizontalScrollBarEnabled = false
    val column = LinearLayout(activity)
    column.orientation = LinearLayout.VERTICAL
    column.setPadding(dp(12), dp(12), dp(16), dp(16))
    horizontal.addView(column, ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT))
    vertical.addView(horizontal, ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT))
    sheet.registerScrollable(vertical)

    var shown = 0
    val more = secondaryButton("")
    more.textSize = 13f
    fun addChunks(chunkCount: Int) {
        // Tombol more yang sudah jadi child harus dipindah ke
        // akhir, bukan dibiarkan nyangkut di tengah column.
        column.removeView(more)
        var chunksLeft = chunkCount
        while (chunksLeft > 0 && shown < lines.size) {
            var end = shown
            var chars = 0
            while (end < lines.size && end - shown < PREVIEW_CHUNK) {
                val len = lines[end].prefix.length +
                    lines[end].text.length + 1
                if (end > shown &&
                        chars + len > PREVIEW_CHUNK_CHARS) break
                chars += len
                end++
            }
            column.addView(chunkTextView(lines.subList(shown, end)),
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT))
            shown = end
            chunksLeft--
        }
        if (shown < lines.size) {
            val params = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44))
            params.topMargin = dp(10)
            column.addView(more, params)
            more.text = "Show more · " + (lines.size - shown) +
                " lines left"
        }
    }
    more.setOnClickListener { addChunks(1) }
    addChunks(PREVIEW_INITIAL_CHUNKS)
    return vertical
}

internal fun AgentsController.chunkTextView(
        chunk: List<PreviewLine>): TextView {
    val out = SpannableStringBuilder()
    val faint = color(R.color.text_faint)
    for (line in chunk) {
        if (out.isNotEmpty()) out.append('\n')
        if (line.prefix.isNotEmpty()) {
            val start = out.length
            out.append(line.prefix)
            out.setSpan(ForegroundColorSpan(faint), start, out.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (line.syntax) {
            appendSyntax(out, line.text)
        } else {
            val start = out.length
            out.append(line.text)
            if (line.fg != 0) {
                out.setSpan(ForegroundColorSpan(line.fg), start,
                    out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (line.bg != 0) {
                out.setSpan(BackgroundColorSpan(line.bg), start,
                    out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }
    val view = text("", 12, color(R.color.text_primary), "mono")
    view.text = out
    view.selectableNoFocus()
    view.setLineSpacing(0f, 1.25f)
    return view
}

internal fun AgentsController.chunkedMdScroll(
        blocks: List<String>, sheet: BottomSheet): View {
    val scroll = ScrollView(activity)
    scroll.isVerticalScrollBarEnabled = false
    val column = LinearLayout(activity)
    column.orientation = LinearLayout.VERTICAL
    column.setPadding(dp(12), dp(10), dp(12), dp(12))
    scroll.addView(column, ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT))
    sheet.registerScrollable(scroll)
    var shown = 0
    val more = secondaryButton("")
    more.textSize = 13f
    fun addBlocks(count: Int) {
        column.removeView(more)
        var left = count
        while (left > 0 && shown < blocks.size) {
            column.addView(markdownView(blocks[shown], 16f,
                color(R.color.text_primary)))
            shown++
            left--
        }
        if (shown < blocks.size) {
            val params = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44))
            params.topMargin = dp(10)
            column.addView(more, params)
            more.text = "Show more"
        }
    }
    more.setOnClickListener { addBlocks(1) }
    addBlocks(PREVIEW_INITIAL_CHUNKS)
    return scroll
}

private val SYNTAX_PATTERN: Pattern = Pattern.compile(
    "\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'" +
            "|\\b(public|private|protected|static|final|void|" +
            "class|interface|enum|return|if|else|for|while|new|" +
            "import|package|extends|implements|throws|try|catch|" +
            "function|const|let|var|def|async|await|val|fun|" +
            "object|override|int|long|boolean|float|double)\\b" +
            "|\\b\\d+(\\.\\d+)?\\b")

/** Syntax sederhana: keyword ungu, string hijau, komentar abu. */
internal fun AgentsController.appendSyntax(
        out: SpannableStringBuilder, line: String) {
    val trimmed = line.trim()
    if (trimmed.startsWith("//") || trimmed.startsWith("#")) {
        val start = out.length
        out.append(line)
        out.setSpan(ForegroundColorSpan(color(R.color.text_faint)),
            start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return
    }
    val matcher = SYNTAX_PATTERN.matcher(line)
    var pos = 0
    while (matcher.find()) {
        out.append(line, pos, matcher.start())
        val start = out.length
        out.append(line, matcher.start(), matcher.end())
        val token = matcher.group()
        val tokenColor = if (token.startsWith("\"")
                || token.startsWith("'")) 0xFFA7F3C9.toInt()
            else if (Character.isDigit(token[0])) 0xFFFFB74D.toInt()
            else 0xFFB39DDB.toInt()
        out.setSpan(ForegroundColorSpan(tokenColor), start,
            out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        pos = matcher.end()
    }
    out.append(line, pos, line.length)
}
