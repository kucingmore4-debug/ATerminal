package lauz.dev.core.markdown

import java.util.Locale

// String.trim() Java membuang char <= ' ', beda dari trim() Kotlin
// yang membuang semua whitespace Unicode; pertahankan perilaku lama.
internal fun String.javaTrim(): String = trim { it <= ' ' }

// toLowerCase() Java memakai locale default; lowercase() Kotlin
// tidak, jadi samakan eksplisit.
internal fun String.javaLower(): String = lowercase(Locale.getDefault())

internal fun inlineDepth(
    text: String, style: Int, link: String?, depth: Int):
        MutableList<Markdown.Segment> {
    val out = ArrayList<Markdown.Segment>()
    if (depth > 24) {
        out.add(Markdown.Segment(text, style, link))
        return out
    }
    val plain = StringBuilder()
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c == '\\' && i + 1 < text.length &&
            isPunctuation(text[i + 1])) {
            plain.append(text[i + 1])
            i += 2
            continue
        }
        if (c == '&') {
            val semi = text.indexOf(';', i + 1)
            if (semi > i && semi - i <= 10) {
                val entity = text.substring(i + 1, semi)
                var decoded: String? = when (entity) {
                    "amp" -> "&"
                    "lt" -> "<"
                    "gt" -> ">"
                    "quot" -> "\""
                    "apos" -> "'"
                    "nbsp" -> " "
                    else -> null
                }
                if (decoded == null && entity.startsWith("#")) {
                    try {
                        decoded = entity.substring(1).toInt()
                            .toChar().toString()
                    } catch (ignored: Exception) {
                    }
                }
                if (decoded != null) {
                    plain.append(decoded)
                    i = semi + 1
                    continue
                }
            }
        }
        if (c == '`') {
            var ticks = 1
            while (i + ticks < text.length &&
                text[i + ticks] == '`') ticks++
            val fence = text.substring(i, i + ticks)
            val end = text.indexOf(fence, i + ticks)
            if (end > i) {
                flush(out, plain, style, link)
                out.add(Markdown.Segment(
                    text.substring(i + ticks, end).javaTrim(),
                    style or Markdown.CODE, link))
                i = end + ticks
                continue
            }
        }
        if (c == '!' && i + 1 < text.length && text[i + 1] == '[') {
            val linkEnd = linkEnd(text, i + 1)
            if (linkEnd != null) {
                flush(out, plain, style, link)
                val alt = text.substring(i + 2, linkEnd[0])
                out.add(Markdown.Segment(
                    "🖼 " + if (alt.isEmpty()) "image" else alt,
                    style,
                    text.substring(linkEnd[0] + 2, linkEnd[1])))
                i = linkEnd[1] + 1
                continue
            }
        }
        if (c == '[') {
            val linkEnd = linkEnd(text, i)
            if (linkEnd != null) {
                flush(out, plain, style, link)
                val url = text.substring(linkEnd[0] + 2, linkEnd[1])
                    .javaTrim().split(Markdown.WHITESPACE)[0]
                out.addAll(inlineDepth(
                    text.substring(i + 1, linkEnd[0]),
                    style, url, depth + 1))
                i = linkEnd[1] + 1
                continue
            }
        }
        if (c == '<') {
            val end = text.indexOf('>', i + 1)
            if (end > i) {
                val tag = text.substring(i + 1, end).javaTrim()
                if (tag.matches(Markdown.BR_TAG)) {
                    plain.append('\n')
                    i = end + 1
                    continue
                }
                if (tag.matches(Markdown.AUTOLINK)) {
                    flush(out, plain, style, link)
                    out.add(Markdown.Segment(tag, style, tag))
                    i = end + 1
                    continue
                }
                if (tag.matches(Markdown.HTML_TAG)) {
                    i = end + 1
                    continue
                }
            }
        }
        if (c == 'h' && (text.startsWith("http://", i) ||
            text.startsWith("https://", i))) {
            var end = i
            while (end < text.length &&
                !Character.isWhitespace(text[end]) &&
                text[end] != '<') end++
            var url = text.substring(i, end)
            while (url.isNotEmpty() && ".,;:!?".contains(
                    url.substring(url.length - 1))) {
                url = url.substring(0, url.length - 1)
            }
            if (url.length > 8) {
                flush(out, plain, style, link)
                out.add(Markdown.Segment(url, style, url))
                i += url.length
                continue
            }
        }
        val emphasis = if (c == '*' || c == '_' || c == '~') {
            emphasisAt(text, i)
        } else {
            null
        }
        if (emphasis != null) {
            flush(out, plain, style, link)
            out.addAll(inlineDepth(
                text.substring(i + emphasis[0], emphasis[1]),
                style or emphasis[2], link, depth + 1))
            i = emphasis[1] + emphasis[0]
            continue
        }
        plain.append(c)
        i++
    }
    flush(out, plain, style, link)
    return out
}

private val EMPHASIS_MARKERS =
    arrayOf("***", "___", "**", "__", "~~", "*", "_")
private val EMPHASIS_FLAGS = intArrayOf(
    Markdown.BOLD or Markdown.ITALIC,
    Markdown.BOLD or Markdown.ITALIC, Markdown.BOLD, Markdown.BOLD,
    Markdown.STRIKE, Markdown.ITALIC, Markdown.ITALIC)

/** {panjang marker, indeks akhir isi, flag} atau null. */
internal fun emphasisAt(text: String, i: Int): IntArray? {
    for (m in EMPHASIS_MARKERS.indices) {
        val marker = EMPHASIS_MARKERS[m]
        if (!text.startsWith(marker, i)) continue
        if (marker.startsWith("_") && i > 0 &&
            Character.isLetterOrDigit(text[i - 1])) {
            return null
        }
        val contentStart = i + marker.length
        if (contentStart >= text.length ||
            Character.isWhitespace(text[contentStart])) {
            return null
        }
        var search = contentStart
        while (true) {
            val end = text.indexOf(marker, search)
            if (end <= contentStart) return null
            val before = text[end - 1]
            val after = end + marker.length
            val underscoreIntraword = marker.startsWith("_") &&
                after < text.length &&
                Character.isLetterOrDigit(text[after])
            if (!Character.isWhitespace(before) &&
                !underscoreIntraword) {
                return intArrayOf(marker.length, end, EMPHASIS_FLAGS[m])
            }
            search = end + 1
        }
    }
    return null
}

/** {indeks ']', indeks ')'} untuk [teks](url) mulai di '[', atau null. */
internal fun linkEnd(text: String, open: Int): IntArray? {
    val close = text.indexOf(']', open + 1)
    if (close < 0 || close + 1 >= text.length ||
        text[close + 1] != '(') return null
    val end = text.indexOf(')', close + 2)
    if (end < 0) return null
    return intArrayOf(close, end)
}

internal fun isPunctuation(c: Char): Boolean =
    "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~".indexOf(c) >= 0

internal fun flush(
    out: MutableList<Markdown.Segment>, plain: StringBuilder,
    style: Int, link: String?) {
    if (plain.isEmpty()) return
    out.add(Markdown.Segment(plain.toString(), style, link))
    plain.clear()
}
