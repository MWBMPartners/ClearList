package com.mwbm.clearlist.core.featureslogic

import java.io.ByteArrayOutputStream

/**
 * The JSON under [RecipeDocument] (ClearList V2 Phase 6): a small reader and a writer that give the same bytes on iOS and
 * Android. Keys are written in code point order, numbers as they were read, and only what JSON must escape is escaped. The
 * reader is bounded in size, depth and number of values, so a hostile page can't exhaust the device. A port of iOS
 * `RecipeJSON` (UtilitiesRecipeJSON.swift).
 */
public sealed interface RecipeJson {
    public data object Null : RecipeJson

    public data class Bool(
        public val value: Boolean,
    ) : RecipeJson

    /** The number as written, so one this version doesn't know comes back unchanged. */
    public data class Num(
        public val literal: String,
    ) : RecipeJson

    public data class Str(
        public val value: String,
    ) : RecipeJson

    public data class Arr(
        public val items: List<RecipeJson>,
    ) : RecipeJson

    public data class Obj(
        public val members: Map<String, RecipeJson> = emptyMap(),
    ) : RecipeJson {
        public operator fun get(key: String): RecipeJson? = members[key]

        public val sorted: List<Pair<String, RecipeJson>>
            get() = members.entries.map { it.key to it.value }.sortedWith { a, b -> compareCodePoints(a.first, b.first) }
    }

    public val text: String get() = buildString { write(this@RecipeJson, this) }

    public companion object {
        public const val MAX_DEPTH: Int = 64
        public const val MAX_VALUES: Int = 200_000
        public const val MAX_NUMBER_LENGTH: Int = 100

        public fun int(value: Int): RecipeJson = Num(value.toString())

        public fun string(value: String?): RecipeJson? = value?.let { Str(it) }

        /** An object of the pairs that have a value. */
        public fun obj(vararg pairs: Pair<String, RecipeJson?>): Obj {
            val members = LinkedHashMap<String, RecipeJson>()
            for ((key, value) in pairs) if (value != null) members[key] = value
            return Obj(members)
        }

        public fun compareCodePoints(
            a: String,
            b: String,
        ): Int {
            var i = 0
            while (i < a.length && i < b.length) {
                val x = a.codePointAt(i)
                val y = b.codePointAt(i)
                if (x != y) return x.compareTo(y)
                i += Character.charCount(x)
            }
            return a.length.compareTo(b.length)
        }

        private fun write(
            value: RecipeJson,
            out: StringBuilder,
        ) {
            when (value) {
                Null -> out.append("null")
                is Bool -> out.append(value.value)
                is Num -> out.append(value.literal)
                is Str -> writeString(value.value, out)
                is Arr -> {
                    out.append('[')
                    value.items.forEachIndexed { i, item ->
                        if (i > 0) out.append(',')
                        write(item, out)
                    }
                    out.append(']')
                }
                is Obj -> {
                    out.append('{')
                    value.sorted.forEachIndexed { i, (key, member) ->
                        if (i > 0) out.append(',')
                        writeString(key, out)
                        out.append(':')
                        write(member, out)
                    }
                    out.append('}')
                }
            }
        }

        private fun writeString(
            string: String,
            out: StringBuilder,
        ) {
            out.append('"')
            for (c in string) {
                when (c) {
                    '"' -> out.append("\\\"")
                    '\\' -> out.append("\\\\")
                    '\n' -> out.append("\\n")
                    '\r' -> out.append("\\r")
                    '\t' -> out.append("\\t")
                    '\b' -> out.append("\\b")
                    '\u000C' -> out.append("\\f")
                    else ->
                        if (c < ' ') {
                            out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                        } else {
                            out.append(c)
                        }
                }
            }
            out.append('"')
        }

        /**
         * Null for anything that isn't one JSON value, or is too big or deep. A repeated key keeps its last value; raw
         * control characters inside strings are let through, as broken pages have them.
         */
        public fun parse(
            text: String,
            maxBytes: Int,
        ): RecipeJson? {
            // A string has at least as many bytes as it has characters.
            if (text.length > maxBytes) return null
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.size > maxBytes) return null
            val reader = Reader(bytes)
            // A byte order mark.
            if (text.startsWith('\uFEFF')) reader.i = 3
            val value = reader.value(0) ?: return null
            reader.skipSpace()
            return value.takeIf { reader.i == bytes.size }
        }
    }

    private class Reader(
        val bytes: ByteArray,
    ) {
        var i = 0
        private var values = 0

        private fun at(c: Char): Boolean = i < bytes.size && bytes[i] == c.code.toByte()

        private fun skip(c: Char): Boolean {
            skipSpace()
            if (!at(c)) return false
            i++
            return true
        }

        fun skipSpace() {
            while (at(' ') || at('\t') || at('\n') || at('\r')) i++
        }

        private fun literal(word: String): Boolean {
            if (i + word.length > bytes.size || word.indices.any { bytes[i + it] != word[it].code.toByte() }) return false
            i += word.length
            return true
        }

        fun value(depth: Int): RecipeJson? {
            values++
            if (depth > MAX_DEPTH || values > MAX_VALUES) return null
            skipSpace()
            if (skip('{')) {
                val members = LinkedHashMap<String, RecipeJson>()
                if (skip('}')) return Obj(members)
                do {
                    skipSpace()
                    val key = string() ?: return null
                    if (!skip(':')) return null
                    members[key] = value(depth + 1) ?: return null
                } while (skip(','))
                return if (skip('}')) Obj(members) else null
            }
            if (skip('[')) {
                val items = mutableListOf<RecipeJson>()
                if (skip(']')) return Arr(items)
                do {
                    items.add(value(depth + 1) ?: return null)
                } while (skip(','))
                return if (skip(']')) Arr(items) else null
            }
            if (at('"')) return string()?.let { Str(it) }
            if (literal("null")) return Null
            if (literal("true")) return Bool(true)
            if (literal("false")) return Bool(false)
            return number()
        }

        private fun digits(): Int {
            val start = i
            while (i < bytes.size && bytes[i] in '0'.code.toByte()..'9'.code.toByte()) i++
            return i - start
        }

        private fun number(): RecipeJson? {
            val start = i
            if (at('-')) i++
            val zero = at('0')
            val whole = digits()
            if (whole == 0 || (zero && whole > 1)) return null
            if (at('.')) {
                i++
                if (digits() == 0) return null
            }
            if (at('e') || at('E')) {
                i++
                if (at('+') || at('-')) i++
                if (digits() == 0) return null
            }
            if (i - start > MAX_NUMBER_LENGTH) return null
            return Num(String(bytes, start, i - start, Charsets.UTF_8))
        }

        private fun hex4(): Int? {
            if (i + 4 > bytes.size) return null
            var value = 0
            for (k in i until i + 4) {
                val c = bytes[k].toInt().toChar()
                val digit =
                    when (c) {
                        in '0'..'9' -> c - '0'
                        in 'a'..'f' -> c - 'a' + 10
                        in 'A'..'F' -> c - 'A' + 10
                        else -> return null
                    }
                value = value * 16 + digit
            }
            i += 4
            return value
        }

        /** Half a surrogate pair on its own becomes U+FFFD, which is all either platform can keep alike. */
        private fun string(): String? {
            if (!at('"')) return null
            i++
            val out = ByteArrayOutputStream()

            fun append(code: Int) {
                val scalar = if (code in 0xD800..0xDFFF) 0xFFFD else code
                out.write(String(Character.toChars(scalar)).toByteArray(Charsets.UTF_8))
            }
            while (i < bytes.size) {
                val byte = bytes[i++].toInt()
                if (byte == '"'.code) return out.toString("UTF-8")
                if (byte != '\\'.code) {
                    out.write(byte)
                    continue
                }
                if (i >= bytes.size) return null
                val escape = bytes[i++].toInt()
                when (escape.toChar()) {
                    '"', '\\', '/' -> out.write(escape)
                    'n' -> out.write('\n'.code)
                    'r' -> out.write('\r'.code)
                    't' -> out.write('\t'.code)
                    'b' -> out.write('\b'.code)
                    'f' -> out.write(0x0C)
                    'u' -> {
                        val first = hex4() ?: return null
                        if (first in 0xD800 until 0xDC00 && at('\\') && i + 1 < bytes.size && bytes[i + 1] == 'u'.code.toByte()) {
                            val back = i
                            i += 2
                            val second = hex4() ?: return null
                            if (second in 0xDC00 until 0xE000) {
                                append(0x10000 + ((first - 0xD800) shl 10) + (second - 0xDC00))
                            } else {
                                append(first)
                                i = back
                            }
                        } else {
                            append(first)
                        }
                    }
                    else -> return null
                }
            }
            return null
        }
    }
}

internal val RecipeJson.stringValue: String? get() = (this as? RecipeJson.Str)?.value
internal val RecipeJson.boolValue: Boolean? get() = (this as? RecipeJson.Bool)?.value
internal val RecipeJson.arrayValue: List<RecipeJson>? get() = (this as? RecipeJson.Arr)?.items

/** A whole number written without a point or exponent. */
internal val RecipeJson.longValue: Long? get() = (this as? RecipeJson.Num)?.literal?.toLongOrNull()
