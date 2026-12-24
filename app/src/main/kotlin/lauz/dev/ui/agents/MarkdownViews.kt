package lauz.dev.ui.agents

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.max
import kotlin.math.min
import lauz.dev.R
import lauz.dev.core.markdown.Markdown
import lauz.dev.ui.common.BottomSheet
import lauz.dev.ui.font
import lauz.dev.ui.showSnackbar

// ---------- markdown: block views ----------
// Pola ChatGPT/Claude/GitHub mobile: tipografi lega, code block
// kartu rounded + label bahasa + copy, quote garis ungu, tabel
// bergaris bisa scroll horizontal, list hanging indent.

internal fun AgentsController.roundedBg(
    fill: Int, stroke: Int, radiusDp: Float
): GradientDrawable {
    val drawable = GradientDrawable()
    drawable.setColor(fill)
    drawable.cornerRadius = dp(radiusDp).toFloat()
    if (stroke != 0) drawable.setStroke(max(1, dp(1f)), stroke)
    return drawable
}

internal fun AgentsController.markdownText(
    segments: List<Markdown.Segment>, size: Float, textColor: Int
): TextView {
    val view = text("", size, textColor, "serif")
    val out = SpannableStringBuilder()
    appendSegments(out, segments)
    view.text = out
    view.setLineSpacing(0f, 1.5f)
    view.selectableNoFocus()
    view.movementMethod = LinkMovementMethod.getInstance()
    view.highlightColor = 0x557C6CFF.toInt()
    return view
}

internal fun AgentsController.markdownView(
    markdown: String, baseSize: Float, textColor: Int,
    cacheable: Boolean = true
): LinearLayout {
    // Cache hanya teks kecil/selesai: versi streaming dan teks
    // besar tidak boleh menahan salinan string + pohon block di
    // LRU (32 entri) di RAM terbatas.
    val useCache = cacheable && markdown.length in 1..16384
    var blocks = if (useCache) markdownCache[markdown] else null
    if (blocks == null) {
        blocks = Markdown.parse(markdown)
        if (useCache) markdownCache[markdown] = blocks
    }
    return markdownBlocksView(blocks, baseSize, textColor)
}

private val HEADING_SIZES =
    floatArrayOf(1.75f, 1.5f, 1.25f, 1.125f, 1f, 0.94f)
private val LIST_BULLETS = arrayOf("•", "◦", "▸")

internal fun AgentsController.markdownBlocksView(
    blocks: List<Markdown.Block>, baseSize: Float, textColor: Int
): LinearLayout {
    val box = LinearLayout(activity)
    box.orientation = LinearLayout.VERTICAL
    appendMarkdownBlocks(box, blocks, baseSize, textColor, null)
    return box
}

/** Tambahkan view block ke box yang sudah ada (render inkremental
 *  streaming: prefix stabil tidak dibangun ulang, hanya ekor).
 *  Mengembalikan Kind block terakhir untuk margin berikutnya. */
internal fun AgentsController.appendMarkdownBlocks(
    box: LinearLayout, blocks: List<Markdown.Block>,
    baseSize: Float, textColor: Int, prevKind: Markdown.Kind?
): Markdown.Kind? {
    var prev = prevKind
    for (block in blocks) {
        val view: View
        val topMargin: Int
        when (block.kind) {
            Markdown.Kind.HEADING -> {
                val level = min(max(block.level, 1), 6)
                val headBox = LinearLayout(activity)
                headBox.orientation = LinearLayout.VERTICAL
                val head = markdownText(
                    block.segments, baseSize * HEADING_SIZES[level - 1],
                    color(R.color.text_primary))
                head.typeface = Typeface.create(
                    activity.font("serif"), Typeface.BOLD)
                head.setLineSpacing(0f, 1.2f)
                headBox.addView(head)
                view = headBox
                topMargin = if (prev == null) 0
                    else if (level <= 2) 18 else if (level == 3) 15 else 12
            }
            Markdown.Kind.CODE -> {
                view = codeCard(block)
                topMargin = if (prev == null) 0 else 12
            }
            Markdown.Kind.QUOTE -> {
                val row = LinearLayout(activity)
                row.orientation = LinearLayout.HORIZONTAL
                val bar = View(activity)
                bar.setBackgroundColor(0xFF5B6472.toInt())
                row.addView(bar, LinearLayout.LayoutParams(
                    max(1, dp(2f)),
                    ViewGroup.LayoutParams.MATCH_PARENT))
                val inner = markdownBlocksView(
                    block.children, baseSize, textColor)
                val innerParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                innerParams.leftMargin = dp(14f)
                row.addView(inner, innerParams)
                view = row
                topMargin = if (prev == null) 0 else 10
            }
            Markdown.Kind.DETAILS -> {
                view = detailsView(block, baseSize, textColor)
                topMargin = if (prev == null) 0 else 8
            }
            Markdown.Kind.HR -> {
                val rule = View(activity)
                rule.setBackgroundColor(color(R.color.border))
                topMargin = if (prev == null) 4 else 14
                val hrParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    max(1, dp(1f)))
                hrParams.topMargin = dp(topMargin.toFloat())
                hrParams.bottomMargin = dp(2f)
                box.addView(rule, hrParams)
                prev = block.kind
                continue
            }
            Markdown.Kind.LIST -> {
                val row = LinearLayout(activity)
                row.orientation = LinearLayout.HORIZONTAL
                val marker = if (block.task != null)
                    if (block.task == true) "☑" else "☐"
                    else if (block.marker.isEmpty())
                        LIST_BULLETS[min(block.indent, 2)]
                    else block.marker
                val markerColor = if (block.task == true)
                    color(R.color.accent_2) else textColor
                val markerView = text(
                    marker, baseSize * 0.95f, markerColor, "serif")
                markerView.gravity = Gravity.END
                val markerWidth = if (block.marker.length > 2) 34 else 22
                row.addView(markerView, LinearLayout.LayoutParams(
                    dp(markerWidth.toFloat()),
                    ViewGroup.LayoutParams.WRAP_CONTENT))
                val item = markdownText(block.segments, baseSize, textColor)
                if (block.task == true) {
                    item.setTextColor(color(R.color.text_muted))
                }
                val itemParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                itemParams.leftMargin = dp(8f)
                row.addView(item, itemParams)
                topMargin = if (prev == null) 0
                    else if (prev == Markdown.Kind.LIST) 4 else 9
                val listParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT)
                listParams.topMargin = dp(topMargin.toFloat())
                listParams.leftMargin = dp((block.indent * 20).toFloat())
                box.addView(row, listParams)
                prev = block.kind
                continue
            }
            Markdown.Kind.TABLE -> {
                view = tableView(block, baseSize)
                topMargin = if (prev == null) 0 else 12
            }
            else -> {
                view = markdownText(block.segments, baseSize, textColor)
                topMargin = if (prev == null) 0
                    else if (prev == Markdown.Kind.LIST) 10 else 9
            }
        }
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        params.topMargin = dp(topMargin.toFloat())
        box.addView(view, params)
        prev = block.kind
    }
    return prev
}

internal fun AgentsController.detailsView(
    block: Markdown.Block, baseSize: Float, textColor: Int
): View {
    val box = LinearLayout(activity)
    box.orientation = LinearLayout.VERTICAL
    val keyText = StringBuilder()
    for (segment in block.summary) {
        keyText.append(segment.text)
    }
    // Kunci hanya summary: saat streaming children bertambah,
    // details yang dibuka user tidak boleh tertutup sendiri.
    val key = keyText.toString()
    val closedKey = "\u0000closed:" + key
    var expanded = !expandedDetails.contains(closedKey) &&
        (block.open || expandedDetails.contains(key))
    val head = LinearLayout(activity)
    head.orientation = LinearLayout.HORIZONTAL
    head.gravity = Gravity.CENTER_VERTICAL
    head.setPadding(dp(2f), dp(5f), dp(2f), dp(5f))
    head.setBackgroundResource(R.drawable.bg_row_ripple)
    head.isClickable = true
    val chevron = text(
        if (expanded) "˅" else "›", baseSize,
        color(R.color.text_muted), "sansm")
    chevron.gravity = Gravity.CENTER
    head.addView(chevron, LinearLayout.LayoutParams(
        dp(24f), ViewGroup.LayoutParams.WRAP_CONTENT))
    val summary = markdownText(block.summary, baseSize, textColor)
    summary.setLineSpacing(0f, 1.35f)
    head.addView(summary, LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    box.addView(head)
    // Isi details tertutup tidak dibangun sama sekali sampai
    // pertama dibuka (hemat view/span untuk isi panjang).
    val body = LinearLayout(activity)
    body.orientation = LinearLayout.VERTICAL
    body.setPadding(dp(24f), dp(2f), 0, dp(2f))
    body.visibility = if (expanded) View.VISIBLE else View.GONE
    var bodyBuilt = false
    fun buildBody() {
        if (bodyBuilt) return
        bodyBuilt = true
        appendMarkdownBlocks(body, block.children,
            baseSize, textColor, null)
    }
    if (expanded) buildBody()
    box.addView(body)
    head.setOnClickListener {
        expanded = !expanded
        if (expanded) {
            expandedDetails.add(key)
            expandedDetails.remove(closedKey)
            buildBody()
        } else {
            expandedDetails.remove(key)
            // <details open> yang ditutup user tidak boleh
            // terbuka lagi saat view dibangun ulang.
            expandedDetails.add(closedKey)
        }
        chevron.text = if (expanded) "˅" else "›"
        if (expanded) animateExpandIn(body)
        else animateCollapseOut(body)
    }
    return box
}

private val CODE_KEYWORDS = setOf(
    "fun", "val", "var", "class", "object", "interface",
    "public", "private", "protected", "static", "final",
    "void", "int", "long", "float", "double", "boolean",
    "bool", "char", "return", "if", "else", "for", "while",
    "do", "switch", "case", "break", "continue", "new",
    "this", "super", "extends", "implements", "import",
    "package", "namespace", "using", "const", "let",
    "function", "async", "await", "def", "lambda", "None",
    "True", "False", "null", "true", "false", "nil",
    "struct", "enum", "union", "typedef", "template",
    "typename", "virtual", "override", "inline", "extern",
    "unsigned", "signed", "short", "sizeof", "in", "of",
    "try", "catch", "finally", "throw", "throws", "yield",
    "when", "is", "as", "not", "and", "or", "print",
    "echo", "then", "fi", "done", "local", "export")

private val CODE_PATTERN = Pattern.compile(
    "(//[^\\n]*|#[^\\n]*|/\\*[\\s\\S]*?\\*/)" +
        "|(\"(?:\\\\.|[^\"\\\\])*\"" +
        "|'(?:\\\\.|[^'\\\\])*'" +
        "|`(?:\\\\.|[^`\\\\])*`)" +
        "|\\b(\\d[\\w.]*)\\b" +
        "|\\b([A-Za-z_]\\w*)\\b(\\s*\\()?"
)

internal fun AgentsController.highlightedCode(code: String): CharSequence {
    if (code.length > 20000) return code
    val out = SpannableStringBuilder(code)
    val matcher = CODE_PATTERN.matcher(code)
    while (matcher.find()) {
        val word = matcher.group(4)
        val spanColor: Int
        if (matcher.group(1) != null) spanColor = 0xFF6A737D.toInt()
        else if (matcher.group(2) != null) spanColor = 0xFF9ECE6A.toInt()
        else if (matcher.group(3) != null) spanColor = 0xFFFF9E64.toInt()
        else if (word != null && CODE_KEYWORDS.contains(word)) {
            spanColor = 0xFFC792EA.toInt()
        } else if (matcher.group(5) != null) spanColor = 0xFF82AAFF.toInt()
        else if (word != null && Character.isUpperCase(word[0])) {
            spanColor = 0xFF7DCFFF.toInt()
        } else continue
        val end = if (matcher.group(5) != null)
            matcher.end(4) else matcher.end()
        out.setSpan(ForegroundColorSpan(spanColor), matcher.start(),
            end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (matcher.group(1) != null) {
            out.setSpan(StyleSpan(Typeface.ITALIC),
                matcher.start(), end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
    return out
}

internal fun AgentsController.copyCode(code: String) {
    val clipboard = activity
        .getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText("code", code))
    activity.showSnackbar("Code copied")
}

internal fun AgentsController.showCodeSheet(lang: String, code: String) {
    val sheet = BottomSheet(activity, 0.94f)
    val box = sheet.scrollContent(16)
    val head = LinearLayout(activity)
    head.orientation = LinearLayout.HORIZONTAL
    head.gravity = Gravity.CENTER_VERTICAL
    head.addView(
        text(lang, 14f, color(R.color.text_primary), "mono"),
        LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    val copy = text("⧉ Copy", 13f, color(R.color.accent), "sansm")
    copy.setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
    copy.setBackgroundResource(R.drawable.bg_selector_pill)
    copy.setOnClickListener { copyCode(code) }
    head.addView(copy)
    box.addView(head)
    val hScroll = HorizontalScrollView(activity)
    hScroll.isHorizontalScrollBarEnabled = false
    val body = text("", 13f, 0xFFD6DEEB.toInt(), "mono")
    body.text = highlightedCode(code)
    body.setLineSpacing(0f, 1.45f)
    body.selectableNoFocus()
    body.setPadding(dp(4f), dp(12f), dp(16f), dp(16f))
    hScroll.addView(body, ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT))
    box.addView(hScroll)
    sheet.show()
}

internal fun AgentsController.codeCard(block: Markdown.Block): View {
    val card = LinearLayout(activity)
    card.orientation = LinearLayout.VERTICAL
    card.background = glass(
        AgentsController.GLASS_DEEP, AgentsController.GLASS_BORDER, 14f)
    val head = LinearLayout(activity)
    head.orientation = LinearLayout.HORIZONTAL
    head.gravity = Gravity.CENTER_VERTICAL
    head.setPadding(dp(12f), dp(5f), dp(6f), dp(5f))
    val rawLang = if (block.lang.isEmpty()) "code" else block.lang
    val lang = rawLang.substring(0, 1).uppercase(Locale.ROOT) +
        rawLang.substring(1)
    val langView = text(lang, 12.5f, color(R.color.text_muted), "mono")
    head.addView(langView, LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    val code = block.raw
    val copy = text("⧉", 16f, color(R.color.text_muted), "sans")
    copy.gravity = Gravity.CENTER
    copy.setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
    copy.setBackgroundResource(R.drawable.bg_row_ripple)
    copy.isClickable = true
    copy.setOnClickListener { copyCode(code) }
    head.addView(copy)
    val expand = text("⤢", 16f, color(R.color.text_muted), "sans")
    expand.gravity = Gravity.CENTER
    expand.setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
    expand.setBackgroundResource(R.drawable.bg_row_ripple)
    expand.isClickable = true
    expand.setOnClickListener { showCodeSheet(lang, code) }
    head.addView(expand)
    card.addView(head)
    val scroll = HorizontalScrollView(activity)
    scroll.isHorizontalScrollBarEnabled = false
    val body = text("", 13f, 0xFFD6DEEB.toInt(), "mono")
    body.text = highlightedCode(code)
    body.setLineSpacing(0f, 1.45f)
    body.selectableNoFocus()
    body.setPadding(dp(12f), dp(8f), dp(12f), dp(10f))
    scroll.addView(body, ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT))
    card.addView(scroll)
    return card
}

internal fun AgentsController.tableView(
    block: Markdown.Block, baseSize: Float
): View {
    var cols = 0
    for (row in block.tableRows) {
        cols = max(cols, row.size)
    }
    if (cols == 0) return View(activity)
    val weight = FloatArray(cols)
    for (row in block.tableRows) {
        for (c in row.indices) {
            val len = row[c].text.length
            weight[c] = max(weight[c], min(28f, 6f + len))
        }
    }
    var totalWeight = 0f
    for (w in weight) totalWeight += w
    var available = chatMessages?.width ?: 0
    if (available <= 0) {
        available = activity.resources.displayMetrics
            .widthPixels - dp(72f)
    } else {
        available -= dp(40f)
    }
    val minCol = dp(76f)
    val tableWidth = max(available, cols * minCol)
    val widths = IntArray(cols)
    var assigned = 0
    for (c in 0 until cols) {
        widths[c] = max(minCol, Math.round(
            tableWidth * weight[c] / totalWeight))
        assigned += widths[c]
    }
    widths[cols - 1] += tableWidth - assigned
    if (widths[cols - 1] < minCol) widths[cols - 1] = minCol
    val scroll = HorizontalScrollView(activity)
    scroll.isHorizontalScrollBarEnabled = false
    scroll.isFillViewport = true
    val table = LinearLayout(activity)
    table.orientation = LinearLayout.VERTICAL
    for (r in block.tableRows.indices) {
        val row = LinearLayout(activity)
        row.orientation = LinearLayout.HORIZONTAL
        val cells = block.tableRows[r]
        for (c in 0 until cols) {
            val cell = if (c < cells.size) cells[c]
                else Markdown.Segment("", 0, null)
            val cellView = markdownText(
                listOf(cell), baseSize * 0.94f,
                color(R.color.text_primary))
            if (r == 0) {
                cellView.typeface = Typeface.create(
                    activity.font("serif"), Typeface.BOLD)
            }
            val align = if (c < block.tableAlign.size)
                block.tableAlign[c] else 0
            cellView.gravity = if (align == 1) Gravity.CENTER
                else if (align == 2) Gravity.END else Gravity.START
            cellView.setLineSpacing(0f, 1.3f)
            cellView.setPadding(dp(10f), dp(7f), dp(10f), dp(7f))
            cellView.background = roundedBg(
                0, AgentsController.GLASS_BORDER_BRIGHT, 0f)
            row.addView(cellView, LinearLayout.LayoutParams(
                widths[c],
                ViewGroup.LayoutParams.MATCH_PARENT))
        }
        table.addView(row, LinearLayout.LayoutParams(
            tableWidth, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    scroll.addView(table, ViewGroup.LayoutParams(
        tableWidth, ViewGroup.LayoutParams.WRAP_CONTENT))
    return scroll
}
