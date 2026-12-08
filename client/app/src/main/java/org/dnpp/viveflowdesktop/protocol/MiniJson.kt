package org.dnpp.viveflowdesktop.protocol

/**
 * Lightweight, zero-dependency RFC-8259 JSON parser and serializer.
 *
 * Avoids Android's stubbed `org.json.JSONObject` in pure JVM unit tests and keeps third-party
 * JSON libraries out of the APK. Enforces a strict recursion depth cap against malformed input.
 */
object MiniJson {
    private const val MAX_DEPTH = 32

    class JsonObj(
        val entries: Map<String, Any?>,
    ) {
        fun has(key: String): Boolean = entries.containsKey(key) && entries[key] != null

        fun optString(
            key: String,
            fallback: String = "",
        ): String = entries[key] as? String ?: fallback

        fun optBoolean(
            key: String,
            fallback: Boolean = false,
        ): Boolean = entries[key] as? Boolean ?: fallback

        fun optInt(
            key: String,
            fallback: Int = 0,
        ): Int = (entries[key] as? Number)?.toInt() ?: fallback

        fun optLong(
            key: String,
            fallback: Long = 0L,
        ): Long = (entries[key] as? Number)?.toLong() ?: fallback

        fun optDouble(
            key: String,
            fallback: Double = 0.0,
        ): Double = (entries[key] as? Number)?.toDouble() ?: fallback

        fun optObj(key: String): JsonObj? = entries[key] as? JsonObj

        fun optArr(key: String): List<Any?>? {
            @Suppress("UNCHECKED_CAST")
            return entries[key] as? List<Any?>
        }
    }

    fun parseObject(text: String): JsonObj? {
        val parser = Parser(text)
        val root = parser.parseValue(0) ?: return null
        parser.skipWhitespace()
        if (!parser.isAtEnd()) {
            return null
        }
        return root as? JsonObj
    }

    fun buildObject(builder: ObjectBuilder.() -> Unit): String {
        val ob = ObjectBuilder()
        ob.builder()
        return ob.build()
    }

    fun escapeString(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u")
                        sb.append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    class ObjectBuilder {
        private val fields = ArrayList<String>(8)

        fun put(
            key: String,
            value: String,
        ) {
            fields.add("${escapeString(key)}:${escapeString(value)}")
        }

        fun put(
            key: String,
            value: Int,
        ) {
            fields.add("${escapeString(key)}:$value")
        }

        fun put(
            key: String,
            value: Long,
        ) {
            fields.add("${escapeString(key)}:$value")
        }

        fun put(
            key: String,
            value: Double,
        ) {
            if (value.isFinite()) {
                fields.add("${escapeString(key)}:$value")
            }
        }

        fun put(
            key: String,
            value: Boolean,
        ) {
            fields.add("${escapeString(key)}:$value")
        }

        fun putStringList(
            key: String,
            values: List<String>,
        ) {
            val joined = values.joinToString(",") { escapeString(it) }
            fields.add("${escapeString(key)}:[$joined]")
        }

        fun putRawObject(
            key: String,
            rawJson: String,
        ) {
            fields.add("${escapeString(key)}:$rawJson")
        }

        fun build(): String = fields.joinToString(separator = ",", prefix = "{", postfix = "}")
    }

    private class Parser(
        private val s: String,
    ) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos >= s.length

        fun skipWhitespace() {
            while (pos < s.length) {
                when (s[pos]) {
                    ' ', '\t', '\r', '\n' -> pos++
                    else -> return
                }
            }
        }

        fun parseValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) return null
            skipWhitespace()
            if (pos >= s.length) return null
            return when (s[pos]) {
                '{' -> parseObj(depth + 1)
                '[' -> parseArr(depth + 1)
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", JsonNull)
                '-', in '0'..'9' -> parseNumber()
                else -> null
            }
        }

        private fun parseObj(depth: Int): JsonObj? {
            pos++ // '{'
            skipWhitespace()
            if (pos < s.length && s[pos] == '}') {
                pos++
                return JsonObj(emptyMap())
            }
            val map = LinkedHashMap<String, Any?>()
            while (pos < s.length) {
                skipWhitespace()
                if (pos >= s.length || s[pos] != '"') return null
                val key = parseString() ?: return null
                skipWhitespace()
                if (pos >= s.length || s[pos] != ':') return null
                pos++
                val rawVal = parseValue(depth) ?: return null
                map[key] = if (rawVal === JsonNull) null else rawVal
                skipWhitespace()
                if (pos >= s.length) return null
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return JsonObj(map)
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun parseArr(depth: Int): List<Any?>? {
            pos++ // '['
            skipWhitespace()
            if (pos < s.length && s[pos] == ']') {
                pos++
                return emptyList()
            }
            val list = ArrayList<Any?>()
            while (pos < s.length) {
                val rawVal = parseValue(depth) ?: return null
                list.add(if (rawVal === JsonNull) null else rawVal)
                skipWhitespace()
                if (pos >= s.length) return null
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun parseString(): String? {
            if (pos >= s.length || s[pos] != '"') return null
            pos++
            val sb = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                if (c == '"') return sb.toString()
                if (c.code < 0x20) return null
                if (c == '\\') {
                    if (pos >= s.length) return null
                    when (val esc = s[pos++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > s.length) return null
                            val hex = s.substring(pos, pos + 4)
                            val code = hex.toIntOrNull(16) ?: return null
                            sb.append(code.toChar())
                            pos += 4
                        }
                        else -> return null
                    }
                } else {
                    sb.append(c)
                }
            }
            return null
        }

        private fun <T : Any> parseLiteral(
            word: String,
            result: T,
        ): T? {
            if (s.regionMatches(pos, word, 0, word.length)) {
                pos += word.length
                return result
            }
            return null
        }

        private fun parseNumber(): Number? {
            val start = pos
            if (pos < s.length && s[pos] == '-') pos++
            if (pos >= s.length || s[pos] !in '0'..'9') return null
            if (s[pos] == '0') {
                pos++
            } else {
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            var isFloat = false
            if (pos < s.length && s[pos] == '.') {
                isFloat = true
                pos++
                if (pos >= s.length || s[pos] !in '0'..'9') return null
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                if (pos >= s.length || s[pos] !in '0'..'9') return null
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            val token = s.substring(start, pos)
            if (!isFloat) {
                val asLong = token.toLongOrNull()
                if (asLong != null) return asLong
            }
            val asDouble = token.toDoubleOrNull() ?: return null
            return if (asDouble.isFinite()) asDouble else null
        }
    }

    private object JsonNull
}
