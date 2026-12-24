package lauz.dev.core.json

/**
 * JSON minimal untuk ACP: parse + stringify tanpa dependensi.
 * Nilai dipetakan ke Map/List/String/Long/Double/Boolean/null.
 */
class Json private constructor(private val text: String) {
    private var pos = 0

    companion object {
        @JvmStatic
        fun parse(text: String): Any? {
            val json = Json(text)
            json.skipWhitespace()
            val value = json.readValue()
            json.skipWhitespace()
            if (json.pos != json.text.length) {
                throw IllegalArgumentException(
                    "Invalid JSON at position " + json.pos)
            }
            return value
        }

        @JvmStatic
        fun parseObject(text: String): Map<String, Any?> =
            obj(parse(text))
                ?: throw IllegalArgumentException("JSON is not an object")

        @JvmStatic
        fun stringify(value: Any?): String {
            val out = StringBuilder()
            write(out, value)
            return out.toString()
        }

        // ---------- helper akses ----------

        @Suppress("UNCHECKED_CAST")
        @JvmStatic
        fun obj(value: Any?): Map<String, Any?>? =
            value as? Map<String, Any?>

        @Suppress("UNCHECKED_CAST")
        @JvmStatic
        fun arr(value: Any?): List<Any?>? = value as? List<Any?>

        @JvmStatic
        fun obj(map: Map<String, Any?>?, key: String): Map<String, Any?>? =
            if (map == null) null else obj(map[key])

        @JvmStatic
        fun arr(map: Map<String, Any?>?, key: String): List<Any?>? =
            if (map == null) null else arr(map[key])

        @JvmStatic
        fun str(map: Map<String, Any?>?, key: String): String? =
            map?.get(key) as? String

        @JvmStatic
        fun str(map: Map<String, Any?>?, key: String, fallback: String?): String? =
            str(map, key) ?: fallback

        @JvmStatic
        fun bool(map: Map<String, Any?>?, key: String, fallback: Boolean): Boolean =
            map?.get(key) as? Boolean ?: fallback

        @JvmStatic
        fun num(map: Map<String, Any?>?, key: String, fallback: Long): Long =
            (map?.get(key) as? Number)?.toLong() ?: fallback

        @JvmStatic
        fun map(vararg pairs: Any?): MutableMap<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            var i = 0
            while (i + 1 < pairs.size) {
                map[pairs[i].toString()] = pairs[i + 1]
                i += 2
            }
            return map
        }

        @JvmStatic
        fun list(vararg items: Any?): MutableList<Any?> =
            items.toMutableList()

        // ---------- writer ----------

        private fun write(out: StringBuilder, value: Any?) {
            when (value) {
                null -> out.append("null")
                is String -> writeString(out, value)
                is Boolean, is Number -> out.append(value)
                is Map<*, *> -> {
                    out.append('{')
                    var first = true
                    for ((key, entryValue) in value) {
                        if (!first) out.append(',')
                        first = false
                        writeString(out, key.toString())
                        out.append(':')
                        write(out, entryValue)
                    }
                    out.append('}')
                }
                is List<*> -> {
                    out.append('[')
                    var first = true
                    for (item in value) {
                        if (!first) out.append(',')
                        first = false
                        write(out, item)
                    }
                    out.append(']')
                }
                else -> writeString(out, value.toString())
            }
        }

        private fun writeString(out: StringBuilder, value: String) {
            out.append('"')
            for (c in value) {
                when (c) {
                    '"' -> out.append("\\\"")
                    '\\' -> out.append("\\\\")
                    '\b' -> out.append("\\b")
                    '\u000C' -> out.append("\\f")
                    '\n' -> out.append("\\n")
                    '\r' -> out.append("\\r")
                    '\t' -> out.append("\\t")
                    else -> if (c < ' ') {
                        out.append(String.format("\\u%04x", c.code))
                    } else {
                        out.append(c)
                    }
                }
            }
            out.append('"')
        }
    }

    // ---------- parser ----------

    private fun skipWhitespace() {
        while (pos < text.length) {
            val c = text[pos]
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++
            else break
        }
    }

    private fun peek(): Char {
        if (pos >= text.length) {
            throw IllegalArgumentException("Truncated JSON")
        }
        return text[pos]
    }

    private fun readValue(): Any? = when (peek()) {
        '{' -> readObject()
        '[' -> readArray()
        '"' -> readString()
        't' -> {
            expect("true")
            true
        }
        'f' -> {
            expect("false")
            false
        }
        'n' -> {
            expect("null")
            null
        }
        else -> readNumber()
    }

    private fun expect(literal: String) {
        if (!text.regionMatches(pos, literal, 0, literal.length)) {
            throw IllegalArgumentException("Invalid JSON at position $pos")
        }
        pos += literal.length
    }

    private fun readObject(): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        pos++
        skipWhitespace()
        if (peek() == '}') {
            pos++
            return map
        }
        while (true) {
            skipWhitespace()
            val key = readString()
            skipWhitespace()
            if (peek() != ':') {
                throw IllegalArgumentException("JSON: missing ':'")
            }
            pos++
            skipWhitespace()
            map[key] = readValue()
            skipWhitespace()
            val c = peek()
            pos++
            if (c == '}') return map
            if (c != ',') throw IllegalArgumentException("JSON: missing ','")
        }
    }

    private fun readArray(): List<Any?> {
        val list = ArrayList<Any?>()
        pos++
        skipWhitespace()
        if (peek() == ']') {
            pos++
            return list
        }
        while (true) {
            skipWhitespace()
            list.add(readValue())
            skipWhitespace()
            val c = peek()
            pos++
            if (c == ']') return list
            if (c != ',') throw IllegalArgumentException("JSON: missing ','")
        }
    }

    private fun readString(): String {
        if (peek() != '"') {
            throw IllegalArgumentException("JSON: expected a string")
        }
        pos++
        val out = StringBuilder()
        while (true) {
            if (pos >= text.length) {
                throw IllegalArgumentException("Truncated JSON")
            }
            val c = text[pos++]
            if (c == '"') return out.toString()
            if (c != '\\') {
                out.append(c)
                continue
            }
            if (pos >= text.length) {
                throw IllegalArgumentException("Truncated JSON")
            }
            when (val esc = text[pos++]) {
                '"' -> out.append('"')
                '\\' -> out.append('\\')
                '/' -> out.append('/')
                'b' -> out.append('\b')
                'f' -> out.append('\u000C')
                'n' -> out.append('\n')
                'r' -> out.append('\r')
                't' -> out.append('\t')
                'u' -> {
                    val code = readHex4()
                    if (Character.isHighSurrogate(code.toChar())
                        && pos + 1 < text.length
                        && text[pos] == '\\' && text[pos + 1] == 'u'
                    ) {
                        pos += 2
                        val low = readHex4()
                        out.appendCodePoint(
                            Character.toCodePoint(code.toChar(), low.toChar()))
                    } else {
                        out.append(code.toChar())
                    }
                }
                else -> throw IllegalArgumentException("JSON: invalid escape")
            }
        }
    }

    private fun readHex4(): Int {
        if (pos + 4 > text.length) {
            throw IllegalArgumentException("Truncated JSON")
        }
        val value = text.substring(pos, pos + 4).toInt(16)
        pos += 4
        return value
    }

    private fun readNumber(): Any {
        val start = pos
        var floating = false
        while (pos < text.length) {
            val c = text[pos]
            if (c in '0'..'9' || c == '-' || c == '+') {
                pos++
            } else if (c == '.' || c == 'e' || c == 'E') {
                floating = true
                pos++
            } else {
                break
            }
        }
        if (start == pos) {
            throw IllegalArgumentException("Invalid JSON at position $pos")
        }
        val number = text.substring(start, pos)
        return try {
            if (floating) number.toDouble() else number.toLong()
        } catch (e: NumberFormatException) {
            number.toDouble()
        }
    }
}
