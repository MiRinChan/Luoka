package io.github.libreluoka.naruru.scripts

object ScriptJson {
    // Keep fractions and large numbers exact, including exponent notation.
    private data class NumberToken(val text: String)

    fun numberValue(value: Any?): Double? = when (value) {
        is NumberToken -> value.text.toDoubleOrNull()
        is Number -> value.toDouble()
        else -> null
    }

    fun parse(text: String): Any? = Reader(text).read()

    fun stringify(value: Any?): String = when (value) {
        null, is Boolean, is Int, is Long -> value.toString()
        is NumberToken -> value.text
        is Double -> value.also { require(it.isFinite()) }.toString()
        is Float -> value.also { require(it.isFinite()) }.toString()
        is String -> buildString {
            append('"')
            for (c in value) when {
                c == '"' || c == '\\' -> append('\\').append(c)
                c < ' ' || c.isSurrogate() -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> append(c)
            }
            append('"')
        }
        is Map<*, *> -> value.entries.joinToString(",", "{", "}") {
            stringify(it.key as String) + ":" + stringify(it.value)
        }
        is Iterable<*> -> value.joinToString(",", "[", "]", transform = ::stringify)
        else -> error("Unsupported JSON type")
    }

    private val number = Regex("""-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")

    private class Reader(val text: String) {
        var pos = 0

        fun read(): Any? {
            val result = value(0)
            space()
            require(pos == text.length)
            return result
        }

        private fun space() {
            while (pos < text.length && text[pos] in " \n\r\t") pos++
        }

        private fun take(c: Char): Boolean {
            if (text.getOrNull(pos) != c) return false
            pos++
            return true
        }

        private fun value(depth: Int): Any? {
            require(depth <= 48)
            space()
            return when {
                take('{') -> {
                    val obj = linkedMapOf<String, Any?>()
                    space()
                    if (!take('}')) {
                        do {
                            space()
                            val key = string()
                            require(key !in obj)
                            space()
                            require(take(':'))
                            obj[key] = value(depth + 1)
                            space()
                        } while (take(','))
                        require(take('}'))
                    }
                    obj
                }
                take('[') -> {
                    val items = mutableListOf<Any?>()
                    space()
                    if (!take(']')) {
                        do {
                            items.add(value(depth + 1))
                            space()
                        } while (take(','))
                        require(take(']'))
                    }
                    items
                }
                text.getOrNull(pos) == '"' -> string()
                text.startsWith("true", pos) -> true.also { pos += 4 }
                text.startsWith("false", pos) -> false.also { pos += 5 }
                text.startsWith("null", pos) -> null.also { pos += 4 }
                else -> {
                    val token = requireNotNull(number.matchAt(text, pos)).value
                    pos += token.length
                    token.toLongOrNull() ?: NumberToken(token)
                }
            }
        }

        private fun string(): String = buildString {
            require(take('"'))
            while (!take('"')) {
                require(pos < text.length)
                val c = text[pos++]
                require(c >= ' ')
                if (c != '\\') {
                    append(c)
                    continue
                }
                require(pos < text.length)
                append(when (val escape = text[pos++]) {
                    '"', '\\', '/' -> escape
                    'b' -> '\b'
                    'f' -> '\u000c'
                    'n' -> '\n'
                    'r' -> '\r'
                    't' -> '\t'
                    'u' -> {
                        require(pos + 4 <= text.length)
                        val hex = text.substring(pos, pos + 4)
                        require(hex.all { it in "0123456789abcdefABCDEF" })
                        pos += 4
                        hex.toInt(16).toChar()
                    }
                    else -> throw IllegalArgumentException("Invalid escape")
                })
            }
        }
    }
}
