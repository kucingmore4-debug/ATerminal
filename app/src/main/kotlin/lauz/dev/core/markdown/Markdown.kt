package lauz.dev.core.markdown

/**
 * Parser Markdown (CommonMark + GFM secukupnya) murni tanpa dependensi
 * Android, supaya bisa diuji di JVM. Hasilnya daftar Block; tiap Block
 * berisi Segment inline dengan flag gaya. Renderer span ada di
 * AgentsController. Aman untuk teks streaming yang belum lengkap: fence
 * belum ditutup, emphasis belum ketemu pasangan, dsb tidak crash dan
 * tampil apa adanya.
 */
class Markdown private constructor() {

    data class Segment(
        @JvmField val text: String,
        @JvmField val style: Int,
        @JvmField val link: String?,
    )

    enum class Kind { HEADING, PARA, CODE, QUOTE, HR, LIST, TABLE, DETAILS }

    class Block(@JvmField val kind: Kind) {
        @JvmField var level = 0
        @JvmField var raw = ""
        @JvmField var lang = ""
        @JvmField var segments: MutableList<Segment> = ArrayList()
        @JvmField var indent = 0
        @JvmField var marker = ""
        @JvmField var task: Boolean? = null
        @JvmField var tableRows: MutableList<MutableList<Segment>> = ArrayList()
        @JvmField var tableAlign = IntArray(0)
        @JvmField var children: MutableList<Block> = ArrayList()
        @JvmField var summary: MutableList<Segment> = ArrayList()
        @JvmField var open = false
    }

    companion object {
        const val BOLD = 1
        const val ITALIC = 2
        const val STRIKE = 4
        const val CODE = 8

        internal val ATX = Regex("""^(#{1,6})\s+(.*?)\s*#*\s*$""")
        internal val LIST = Regex("""^(\s*)([-*+]|\d{1,9}[.)])\s+(.*)$""")
        internal val SUMMARY =
            Regex("""<summary[^>]*>(.*?)</summary>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        internal val ORDERED_MARKER = Regex("""\d+[.)]""")
        internal val NUMERIC_CELL = Regex("""[-+]?[0-9][0-9.,%]*""")
        internal val WHITESPACE = Regex("""\s+""")
        internal val BR_TAG = Regex("""br\s*/?""", RegexOption.IGNORE_CASE)
        internal val AUTOLINK = Regex("""https?://[^\s]+""")
        internal val HTML_TAG = Regex(
            """/?(b|i|code|a|br|sub|sup|kbd|details|summary|div|span|p|ul|ol|li|pre|em|strong|s|u|del|ins|mark|small)(\s+[a-zA-Z-]+="[^"]*")*\s*/?""",
            RegexOption.IGNORE_CASE)

        @JvmStatic
        fun parse(markdown: String?): MutableList<Block> {
            return try {
                parseDepth(markdown, 0)
            } catch (e: StackOverflowError) {
                val para = Block(Kind.PARA)
                para.segments.add(Segment(markdown ?: "", 0, null))
                arrayListOf(para)
            }
        }

        private fun isHr(line: String): Boolean {
            val text = line.javaTrim()
            if (text.length < 3) return false
            val marker = text[0]
            if (marker != '-' && marker != '*' && marker != '_') return false
            var count = 0
            for (c in text) {
                if (c == marker) count++
                else if (c != ' ' && c != '\t') return false
            }
            return count >= 3
        }

        private fun parseDepth(markdown: String?, depth: Int): MutableList<Block> {
            val blocks = ArrayList<Block>()
            if (markdown == null) return blocks
            // split Kotlin mempertahankan string kosong di akhir,
            // sama seperti split("\n", -1) di Java.
            val lines = (if (markdown.contains('\r')) {
                markdown.replace("\r\n", "\n")
            } else {
                markdown
            }).split("\n")
            var i = 0
            while (i < lines.size) {
                val line = lines[i]
                val trimmed = line.javaTrim()
                if (trimmed.isEmpty()) {
                    i++
                    continue
                }
                if (trimmed.startsWith("<details", ignoreCase = true)) {
                    val html = StringBuilder(line)
                    var tagDepth = countTag(line, "<details") -
                        countTag(line, "</details")
                    i++
                    while (i < lines.size && tagDepth > 0) {
                        html.append('\n').append(lines[i])
                        tagDepth += countTag(lines[i], "<details") -
                            countTag(lines[i], "</details")
                        i++
                    }
                    blocks.add(detailsBlock(html.toString(), depth))
                    continue
                }
                if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                    val fenceChar = trimmed[0]
                    var fenceLen = 0
                    while (fenceLen < trimmed.length &&
                        trimmed[fenceLen] == fenceChar) fenceLen++
                    val info = trimmed.substring(fenceLen).javaTrim()
                    val code = StringBuilder()
                    i++
                    while (i < lines.size && !isFenceClose(
                            lines[i].javaTrim(), fenceChar, fenceLen)) {
                        if (code.isNotEmpty()) code.append('\n')
                        code.append(lines[i])
                        i++
                    }
                    if (i < lines.size) i++
                    val block = Block(Kind.CODE)
                    block.raw = code.toString()
                    block.lang = info.split(WHITESPACE)[0]
                    blocks.add(block)
                    continue
                }
                val atx = if (trimmed.startsWith("#")) {
                    ATX.matchEntire(trimmed)
                } else {
                    null
                }
                if (atx != null) {
                    val block = Block(Kind.HEADING)
                    block.level = atx.groupValues[1].length
                    block.segments = inline(atx.groupValues[2], 0, null)
                    blocks.add(block)
                    i++
                    continue
                }
                if (isHr(line)) {
                    blocks.add(Block(Kind.HR))
                    i++
                    continue
                }
                if (isTableStart(lines, i)) {
                    val block = Block(Kind.TABLE)
                    block.tableRows.add(tableRow(line))
                    block.tableAlign = tableAlign(lines[i + 1])
                    i += 2
                    while (i < lines.size && lines[i].contains("|") &&
                        lines[i].javaTrim().isNotEmpty()) {
                        block.tableRows.add(tableRow(lines[i]))
                        i++
                    }
                    applyNumericAlign(block)
                    blocks.add(block)
                    continue
                }
                if (trimmed.startsWith(">")) {
                    val quote = StringBuilder()
                    while (i < lines.size &&
                        lines[i].javaTrim().startsWith(">")) {
                        var text = lines[i].javaTrim().substring(1)
                        if (text.startsWith(" ")) text = text.substring(1)
                        if (quote.isNotEmpty()) quote.append('\n')
                        quote.append(text)
                        i++
                    }
                    val block = Block(Kind.QUOTE)
                    block.children = if (depth > 24) ArrayList()
                        else parseDepth(quote.toString(), depth + 1)
                    if (block.children.isEmpty()) {
                        val para = Block(Kind.PARA)
                        para.segments = inline(quote.toString(), 0, null)
                        block.children.add(para)
                    }
                    blocks.add(block)
                    continue
                }
                val list = if (isListStart(line)) {
                    LIST.matchEntire(line)
                } else {
                    null
                }
                if (list != null) {
                    val block = Block(Kind.LIST)
                    block.indent =
                        list.groupValues[1].replace("\t", "  ").length / 2
                    val marker = list.groupValues[2]
                    var text = list.groupValues[3]
                    if (marker.matches(ORDERED_MARKER)) {
                        block.marker = marker
                    } else if (text.startsWith("[ ] ")) {
                        block.task = false
                        text = text.substring(4)
                    } else if (text.startsWith("[x] ") ||
                        text.startsWith("[X] ")) {
                        block.task = true
                        text = text.substring(4)
                    }
                    block.segments = inline(text, 0, null)
                    blocks.add(block)
                    i++
                    continue
                }
                if (i + 1 < lines.size &&
                    isSetext(lines[i + 1].javaTrim())) {
                    val block = Block(Kind.HEADING)
                    block.level =
                        if (lines[i + 1].javaTrim().startsWith("=")) 1 else 2
                    block.segments = inline(trimmed, 0, null)
                    blocks.add(block)
                    i += 2
                    continue
                }
                val para = StringBuilder(line.javaTrim())
                var setextLevel = 0
                i++
                while (i < lines.size) {
                    val next = lines[i]
                    val nextTrim = next.javaTrim()
                    if (nextTrim.isEmpty() ||
                        (nextTrim.startsWith("#") &&
                            ATX.matches(nextTrim)) ||
                        isHr(next) ||
                        nextTrim.startsWith(">") ||
                        nextTrim.startsWith("```") ||
                        nextTrim.startsWith("~~~") ||
                        (isListStart(next) && LIST.matches(next)) ||
                        nextTrim.startsWith("<details",
                            ignoreCase = true) ||
                        isTableStart(lines, i)) {
                        break
                    }
                    if (isSetext(nextTrim)) {
                        setextLevel = if (nextTrim.startsWith("=")) 1 else 2
                        i++
                        break
                    }
                    para.append(' ').append(nextTrim)
                    i++
                }
                if (setextLevel > 0 && para.indexOf("\n") >= 0) {
                    val cut = para.lastIndexOf("\n")
                    val before = Block(Kind.PARA)
                    before.segments = inline(para.substring(0, cut), 0, null)
                    blocks.add(before)
                    val heading = Block(Kind.HEADING)
                    heading.level = setextLevel
                    heading.segments =
                        inline(para.substring(cut + 1), 0, null)
                    blocks.add(heading)
                } else {
                    val block = Block(
                        if (setextLevel > 0) Kind.HEADING else Kind.PARA)
                    block.level = setextLevel
                    block.segments = inline(para.toString(), 0, null)
                    blocks.add(block)
                }
            }
            return blocks
        }

        private fun isFenceClose(
            trimmed: String, fenceChar: Char, fenceLen: Int): Boolean {
            var count = 0
            while (count < trimmed.length && trimmed[count] == fenceChar) {
                count++
            }
            return count >= fenceLen &&
                trimmed.substring(count).javaTrim().isEmpty()
        }

        private fun countTag(text: String, tag: String): Int {
            var count = 0
            var at = 0
            while (true) {
                at = text.indexOf(tag, at, ignoreCase = true)
                if (at < 0) return count
                count++
                at += tag.length
            }
        }

        private fun detailsBlock(html: String, depth: Int): Block {
            val block = Block(Kind.DETAILS)
            val openEnd = html.indexOf('>')
            block.open = openEnd > 0 &&
                html.substring(0, openEnd)
                    .contains(" open", ignoreCase = true)
            var inner = if (openEnd >= 0) html.substring(openEnd + 1) else html
            val close = inner.lastIndexOf("</details>",
                ignoreCase = true)
            if (close >= 0) inner = inner.substring(0, close)
            val summary = SUMMARY.find(inner)
            if (summary != null) {
                block.summary =
                    inline(summary.groupValues[1].javaTrim(), 0, null)
                inner = inner.substring(0, summary.range.first) +
                    inner.substring(summary.range.last + 1)
            } else {
                block.summary = inline("Details", 0, null)
            }
            block.children = if (depth > 24) ArrayList()
                else parseDepth(inner.javaTrim(), depth + 1)
            return block
        }

        private fun tableAlign(separator: String): IntArray {
            var text = separator.javaTrim()
            if (text.startsWith("|")) text = text.substring(1)
            if (text.endsWith("|")) text = text.substring(0, text.length - 1)
            // split('|') Kotlin mempertahankan sel kosong di akhir,
            // sama seperti split("\\|", -1) di Java.
            val cells = text.split('|')
            val align = IntArray(cells.size)
            for (c in cells.indices) {
                val cell = cells[c].javaTrim()
                val left = cell.startsWith(":")
                val right = cell.endsWith(":")
                align[c] = when {
                    left && right -> 1
                    right -> 2
                    left -> 0
                    else -> -1
                }
            }
            return align
        }

        private fun applyNumericAlign(block: Block) {
            for (c in block.tableAlign.indices) {
                if (block.tableAlign[c] >= 0) continue
                var numeric = block.tableRows.size > 1
                var r = 1
                while (r < block.tableRows.size && numeric) {
                    val row = block.tableRows[r]
                    val value =
                        if (c < row.size) row[c].text.javaTrim() else ""
                    numeric = value.matches(NUMERIC_CELL)
                    r++
                }
                block.tableAlign[c] = if (numeric) 2 else 0
            }
        }

        private fun isTableStart(lines: List<String>, i: Int): Boolean {
            if (i + 1 >= lines.size || !lines[i].contains("|")) return false
            val sep = lines[i + 1].javaTrim()
            if (!sep.contains("-")) return false
            for (c in sep) {
                if (c != '|' && c != ':' && c != '-' &&
                    c != ' ' && c != '\t') return false
            }
            return countCells(sep) == countCells(lines[i])
        }

        /** Jumlah sel splitCells tanpa mengalokasi daftar sel. */
        private fun countCells(line: String): Int {
            var text = line.javaTrim()
            if (text.startsWith("|")) text = text.substring(1)
            if (text.endsWith("|") && !text.endsWith("\\|")) {
                text = text.substring(0, text.length - 1)
            }
            var cells = 1
            var inCode = false
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c == '\\' && i + 1 < text.length &&
                    text[i + 1] == '|') {
                    i++
                } else if (c == '`') {
                    inCode = !inCode
                } else if (c == '|' && !inCode) {
                    cells++
                }
                i++
            }
            return cells
        }

        private fun isSetext(trimmed: String): Boolean {
            if (trimmed.isEmpty()) return false
            val marker = trimmed[0]
            if (marker != '=' && marker != '-') return false
            for (c in trimmed) if (c != marker) return false
            return true
        }

        private fun isListStart(line: String): Boolean {
            for (c in line) {
                if (c == ' ' || c == '\t') continue
                return c == '-' || c == '*' || c == '+' ||
                    c in '0'..'9'
            }
            return false
        }

        /**
         * Offset sesudah baris kosong terakhir yang aman dijadikan
         * batas render inkremental: prefix sampai offset ini hasil
         * parse-nya tidak berubah oleh teks sesudahnya (tidak di
         * dalam fence kode / <details> yang belum ditutup).
         */
        @JvmStatic
        fun stablePrefixEnd(text: String, fromIndex: Int = 0): Int {
            // fromIndex harus awal baris sesudah batas stabil
            // sebelumnya (fence/details tertutup di sana), jadi
            // pemindaian cukup dari ekor, bukan dari awal teks.
            var stable = fromIndex
            var fenceChar = '\u0000'
            var fenceLen = 0
            var detailsDepth = 0
            var pos = fromIndex
            val length = text.length
            while (pos <= length) {
                var lineEnd = text.indexOf('\n', pos)
                if (lineEnd < 0) lineEnd = length
                var start = pos
                var end = lineEnd
                while (start < end && text[start] <= ' ') start++
                while (end > start && text[end - 1] <= ' ') end--
                if (fenceChar != '\u0000') {
                    var count = 0
                    while (start + count < end &&
                        text[start + count] == fenceChar) count++
                    if (count >= fenceLen && start + count >= end) {
                        fenceChar = '\u0000'
                        fenceLen = 0
                    }
                } else if (end - start >= 3 &&
                    (text.startsWith("```", start) ||
                        text.startsWith("~~~", start))) {
                    fenceChar = text[start]
                    fenceLen = 0
                    while (start + fenceLen < end &&
                        text[start + fenceLen] == fenceChar) fenceLen++
                } else if (start < end && text[start] == '<') {
                    val line = text.substring(start, end)
                    detailsDepth += countTag(line, "<details") -
                        countTag(line, "</details")
                    if (detailsDepth < 0) detailsDepth = 0
                }
                if (start >= end && fenceChar == '\u0000' &&
                    detailsDepth == 0) {
                    stable = minOf(length, lineEnd + 1)
                }
                if (lineEnd >= length) break
                pos = lineEnd + 1
            }
            return stable
        }

        private fun splitCells(line: String): MutableList<String> {
            var text = line.javaTrim()
            if (text.startsWith("|")) text = text.substring(1)
            if (text.endsWith("|") && !text.endsWith("\\|")) {
                text = text.substring(0, text.length - 1)
            }
            val cells = ArrayList<String>()
            val cell = StringBuilder()
            var inCode = false
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c == '\\' && i + 1 < text.length && text[i + 1] == '|') {
                    cell.append('|')
                    i++
                } else if (c == '`') {
                    inCode = !inCode
                    cell.append(c)
                } else if (c == '|' && !inCode) {
                    cells.add(cell.toString())
                    cell.clear()
                } else {
                    cell.append(c)
                }
                i++
            }
            cells.add(cell.toString())
            return cells
        }

        private fun tableRow(line: String): MutableList<Segment> {
            val cells = ArrayList<Segment>()
            for (cell in splitCells(line)) {
                val parsed = inline(cell.javaTrim(), 0, null)
                val plain = StringBuilder()
                var style = 0
                var link: String? = null
                for (segment in parsed) {
                    plain.append(segment.text)
                    style = style or segment.style
                    if (segment.link != null) link = segment.link
                }
                cells.add(Segment(plain.toString(), style, link))
            }
            return cells
        }

        @JvmStatic
        fun inline(text: String, style: Int, link: String?):
                MutableList<Segment> =
            inlineDepth(text, style, link, 0)

        /** Teks polos hasil render, untuk pengujian. */
        @JvmStatic
        fun plainText(markdown: String?): String {
            val out = StringBuilder()
            for (block in parse(markdown)) {
                if (out.isNotEmpty()) out.append('\n')
                when (block.kind) {
                    Kind.HR -> out.append("---")
                    Kind.CODE -> out.append(block.raw)
                    Kind.LIST -> {
                        repeat(block.indent) { out.append("  ") }
                        out.append(when {
                            block.task != null ->
                                if (block.task == true) "☑ " else "☐ "
                            block.marker.isEmpty() -> "• "
                            else -> block.marker + " "
                        })
                        appendSegments(out, block.segments)
                    }
                    Kind.TABLE -> {
                        for (r in block.tableRows.indices) {
                            if (r > 0) out.append('\n')
                            val row = block.tableRows[r]
                            for (c in row.indices) {
                                if (c > 0) out.append(" | ")
                                out.append(row[c].text)
                            }
                        }
                    }
                    Kind.QUOTE -> {
                        for (n in block.children.indices) {
                            if (n > 0) out.append('\n')
                            appendSegments(out, block.children[n].segments)
                        }
                    }
                    Kind.DETAILS -> {
                        appendSegments(out, block.summary)
                        for (child in block.children) {
                            out.append('\n')
                            appendSegments(out, child.segments)
                        }
                    }
                    else -> appendSegments(out, block.segments)
                }
            }
            return out.toString()
        }

        private fun appendSegments(
            out: StringBuilder, segments: List<Segment>) {
            for (segment in segments) out.append(segment.text)
        }
    }
}
