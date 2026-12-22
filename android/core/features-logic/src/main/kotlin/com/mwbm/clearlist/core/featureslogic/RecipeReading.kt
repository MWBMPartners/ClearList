package com.mwbm.clearlist.core.featureslogic

/**
 * Reading a recipe's own words (ClearList V2 Phase 6): times found in a step (offered, never applied), ISO 8601 durations,
 * servings, and a schema.org Recipe in JSON-LD. Nothing is fetched; V1's [RecipeImport] keeps its own reading, and its
 * `extractJsonLd` gives the blocks this takes. A port of iOS `RecipeReading` (UtilitiesRecipeReading.swift); the shared
 * vectors are iOS's ClearlistTests/RecipeDocumentVectors.json.
 */
public object RecipeReading {
    /** A time found in text, in whole minutes (rounded up); `low == high` unless it is a range. [text] is what was read. */
    public data class Duration(
        public val low: Int,
        public val high: Int,
        public val text: String,
    )

    public const val MAX_DURATIONS: Int = 10
    public const val MAX_FIELD_LENGTH: Int = 100_000
    public const val MAX_BLOCK_BYTES: Int = 5 * 1024 * 1024
    public const val MAX_BLOCKS: Int = 50
    public const val MAX_NODES: Int = 5000

    // Times in text

    /** Every time the text mentions. These are suggestions for a person to confirm: a schedule never takes one. */
    public fun durations(text: String): List<Duration> = Finder(text, bareM = false).all()

    /** Minutes when the whole text is one time and nothing else ("1h 30m", "25 minutes"). */
    public fun wholeMinutes(text: String): Int? {
        val finder = Finder(text, bareM = true)
        if (finder.tokens.isEmpty()) return null
        val (duration, next) = finder.duration(0) ?: return null
        return duration.low.takeIf { next == finder.tokens.size && duration.low == duration.high }
    }

    /** As V1 writes a time: "1h 30m". */
    public fun timeText(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        if (h > 0 && m > 0) return "${h}h ${m}m"
        return if (h > 0) "${h}h" else "${m}m"
    }

    private enum class Kind { NUMBER, WORD, MARK }

    /** [text] is in lower case for words; [start] and [end] are code points of the source. */
    private class Token(
        val kind: Kind,
        val text: String,
        val start: Int,
        val end: Int,
        val spaced: Boolean,
        val value: RecipeMath.Fraction? = null,
    )

    private val glyphs: Map<Int, Pair<Long, Long>> =
        mapOf('½' to (1L to 2L), '⅓' to (1L to 3L), '⅔' to (2L to 3L), '¼' to (1L to 4L), '¾' to (3L to 4L), '⅛' to (1L to 8L))
            .mapKeys { it.key.code }

    private val numberWords: Map<String, Long> =
        listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve")
            .withIndex()
            .associate { (i, word) -> word to i + 1L }

    private val unitSeconds: Map<String, Long> =
        listOf("h", "hr", "hrs", "hour", "hours").associateWith { 3600L } +
            listOf("min", "mins", "minute", "minutes").associateWith { 60L } +
            listOf("sec", "secs", "second", "seconds").associateWith { 1L }

    private val spaces: Set<Int> = setOf(0x20, 0x09, 0x0A, 0x0D, 0xA0, 0x2009, 0x202F)

    private fun isDigit(c: Int): Boolean = c >= '0'.code && c <= '9'.code

    private fun isDigits(text: String): Boolean = text.all { it in '0'..'9' }

    private fun codePoints(
        text: String,
        max: Int,
    ): IntArray =
        text
            .codePoints()
            .limit(max.toLong())
            .toArray()

    private fun string(
        chars: IntArray,
        from: Int,
        to: Int,
    ): String = String(chars, from, to - from)

    private fun tokens(chars: IntArray): List<Token> {
        val tokens = mutableListOf<Token>()
        var i = 0
        var spaced = false
        while (i < chars.size) {
            val c = chars[i]
            val start = i
            if (c in spaces) {
                spaced = true
                i++
                continue
            }
            val glyph = glyphs[c]
            if (isDigit(c)) {
                var whole = 0L
                var scale = 1L
                var long = false
                while (i < chars.size && isDigit(chars[i])) {
                    if (i - start < 6) whole = whole * 10 + (chars[i] - '0'.code) else long = true
                    i++
                }
                if (i + 1 < chars.size && (chars[i] == '.'.code || chars[i] == ','.code) && isDigit(chars[i + 1])) {
                    i++
                    var places = 0
                    while (i < chars.size && isDigit(chars[i])) {
                        if (places < 3) {
                            whole = whole * 10 + (chars[i] - '0'.code)
                            scale *= 10
                        } else {
                            long = true
                        }
                        places++
                        i++
                    }
                }
                val value = if (long) null else RecipeMath.Fraction.of(whole, scale)
                tokens.add(Token(Kind.NUMBER, string(chars, start, i), start, i, spaced, value))
            } else if (glyph != null) {
                i++
                val value = RecipeMath.Fraction.of(glyph.first, glyph.second)
                tokens.add(Token(Kind.NUMBER, string(chars, start, i), start, i, spaced, value))
            } else if (Character.isAlphabetic(c)) {
                while (i < chars.size && Character.isAlphabetic(chars[i])) i++
                val word = IntArray(i - start) { chars[start + it].let { x -> if (x >= 'A'.code && x <= 'Z'.code) x + 32 else x } }
                tokens.add(Token(Kind.WORD, string(word, 0, word.size), start, i, spaced))
            } else {
                i++
                tokens.add(Token(Kind.MARK, string(chars, start, i), start, i, spaced))
            }
            spaced = false
        }
        return tokens
    }

    private class Quantity(
        val value: RecipeMath.Fraction,
        val next: Int,
    )

    private class Part(
        val low: RecipeMath.Fraction,
        val high: RecipeMath.Fraction,
        val unit: Long,
        val next: Int,
    )

    /** [bareM]: a lone "m" is minutes, as in a time field but not in a step, where it may be metres. */
    private class Finder(
        text: String,
        private val bareM: Boolean,
    ) {
        private val chars = codePoints(text, RecipeDocument.MAX_STEP_TEXT)
        val tokens = tokens(chars)

        fun all(): List<Duration> {
            val found = mutableListOf<Duration>()
            var i = 0
            while (i < tokens.size && found.size < MAX_DURATIONS) {
                val next = duration(i)
                if (next != null) {
                    found.add(next.first)
                    i = next.second
                } else {
                    i++
                }
            }
            return found
        }

        private fun token(
            i: Int,
            kind: Kind,
        ): Token? = tokens.getOrNull(i)?.takeIf { it.kind == kind }

        private fun word(i: Int): String? = token(i, Kind.WORD)?.text

        private fun mark(i: Int): String? = token(i, Kind.MARK)?.text

        private fun number(i: Int): RecipeMath.Fraction? = token(i, Kind.NUMBER)?.value

        private fun whole(i: Int): Long? = number(i)?.takeIf { it.den == 1L && isDigits(tokens[i].text) }?.num

        private val half = RecipeMath.Fraction.of(1, 2)!!

        private fun andAHalf(i: Int): Boolean = word(i) == "and" && word(i + 1) == "a" && word(i + 2) == "half"

        /** "25", "1.5", "1½", "1 1/2", "3/4", "two", "1 and a half", "half an", "an". */
        private fun quantity(i: Int): Quantity? {
            if (word(i) == "half" && (word(i + 1) == "an" || word(i + 1) == "a")) return Quantity(half, i + 2)
            if ((word(i) == "an" || word(i) == "a") && word(i + 1) == "hour") return Quantity(RecipeMath.Fraction.of(1)!!, i + 1)
            var value: RecipeMath.Fraction
            var next = i + 1
            val n = number(i)
            if (n != null) {
                value = n
                if (whole(i) != null) {
                    val glyph =
                        number(i + 1)?.takeIf { part ->
                            val text = tokens[i + 1].text
                            part.num < part.den && text.codePointCount(0, text.length) == 1 && !isDigit(text.codePointAt(0))
                        }
                    val glyphSum = glyph?.let { value.adding(it) }
                    val top = whole(i + 1)
                    val bottom = whole(i + 3)
                    val mixed =
                        if (top != null && mark(i + 2) == "/" && bottom != null && top < bottom && bottom <= 100) {
                            RecipeMath.Fraction.of(top, bottom)?.let { value.adding(it) }
                        } else {
                            null
                        }
                    val under = whole(i + 2)
                    if (glyphSum != null) {
                        value = glyphSum
                        next = i + 2
                    } else if (mixed != null) {
                        value = mixed
                        next = i + 4
                    } else if (mark(i + 1) == "/" && under != null && under > 0 && under <= 100) {
                        RecipeMath.Fraction.of(value.num, under)?.let {
                            value = it
                            next = i + 3
                        }
                    }
                }
            } else {
                val spelt = word(i)?.let { numberWords[it] } ?: return null
                value = RecipeMath.Fraction.of(spelt) ?: return null
            }
            if (andAHalf(next)) {
                value.adding(half)?.let {
                    value = it
                    next += 3
                }
            }
            return Quantity(value, next)
        }

        /** A unit word here, a hyphen before it allowed ("30-minute"): its seconds and where it ends. */
        private fun unit(
            i: Int,
            afterHours: Boolean,
        ): Pair<Long, Int>? {
            val at = if (mark(i) == "-" && word(i + 1) != null) i + 1 else i
            val w = word(at) ?: return null
            unitSeconds[w]?.let { return it to at + 1 }
            return if (w == "m" && (bareM || afterHours)) 60L to at + 1 else null
        }

        /** One number (or range) and its unit, as seconds. */
        private fun part(
            i: Int,
            afterHours: Boolean,
        ): Part? {
            val first = quantity(i) ?: return null
            var high = first.value
            var next = first.next
            val separator = mark(next) in listOf("-", "–", "—") || word(next) == "to" || word(next) == "or"
            if (separator) {
                val second = quantity(next + 1)
                if (second != null && unit(second.next, afterHours) != null) {
                    if (second.value.compare(first.value) <= 0) return null
                    high = second.value
                    next = second.next
                }
            }
            val found = unit(next, afterHours) ?: return null
            var low = first.value
            var end = found.second
            if (andAHalf(end)) {
                val l = low.adding(half)
                val h = high.adding(half)
                if (l != null && h != null) {
                    low = l
                    high = h
                    end += 3
                }
            }
            return Part(low, high, found.first, end)
        }

        /** Parts from the largest unit down: "1 hr 10 min", "1h30", "2 hours and 15 minutes". */
        fun duration(i: Int): Pair<Duration, Int>? {
            // Not the middle of a number ("1.2.3", "1/2" read from its 2).
            val inside = i > 0 && number(i) != null && (mark(i - 1) == "/" || mark(i - 1) == ".")
            if (inside && !tokens[i].spaced && number(i - 2) != null) return null
            val first = part(i, afterHours = false) ?: return null
            var low = 0L
            var high = 0L

            fun add(
                l: RecipeMath.Fraction,
                h: RecipeMath.Fraction,
                unit: Long,
            ): Boolean {
                if (l.num > 100_000_000 || h.num > 100_000_000) return false
                low += (l.num * unit + l.den - 1) / l.den
                high += (h.num * unit + h.den - 1) / h.den
                return true
            }
            if (!add(first.low, first.high, first.unit)) return null
            var next = first.next
            var last = first.unit
            var end = tokens[next - 1].end
            while (last > 1) {
                var at = next
                if (mark(at) == "," || word(at) == "and") at++
                val more = part(at, afterHours = last == 3600L)
                if (more != null && more.unit < last && add(more.low, more.high, more.unit)) {
                    next = more.next
                    last = more.unit
                } else {
                    val minutes = if (last == 3600L && at == next) whole(at) else null
                    if (minutes == null || minutes >= 60 || tokens[at].spaced || unit(at + 1, afterHours = true) != null) break
                    val m = RecipeMath.Fraction.of(minutes) ?: break
                    if (!add(m, m, 60)) break
                    next = at + 1
                    last = 60
                }
                end = tokens[next - 1].end
            }
            val l = (low + 59) / 60
            val h = (high + 59) / 60
            if (l < 1 || h < l || h > CookPlan.MAX_MINUTES) return null
            return Duration(l.toInt(), h.toInt(), string(chars, tokens[i].start, end)) to next
        }
    }

    /** "PT1H30M", "P1DT2H", "PT1.5H" as whole minutes, rounded up. Null for none, zero, over a week, or months and years. */
    public fun isoMinutes(text: String): Int? {
        val chars = codePoints(text.uppercase(), 65)
        if (chars.size > 64 || chars.firstOrNull() != 'P'.code) return null
        var i = 1
        var inTime = false
        var seconds = 0L
        var any = false
        while (i < chars.size) {
            if (chars[i] == 'T'.code && !inTime) {
                inTime = true
                i++
                continue
            }
            var whole = 0L
            var scale = 1L
            var digits = 0
            var point = false
            while (i < chars.size && (isDigit(chars[i]) || chars[i] == '.'.code || chars[i] == ','.code)) {
                if (isDigit(chars[i])) {
                    digits++
                    if (digits > 9) return null
                    whole = whole * 10 + (chars[i] - '0'.code)
                    if (point) scale *= 10
                } else if (point) {
                    return null
                } else {
                    point = true
                }
                i++
            }
            if (digits == 0 || i >= chars.size) return null
            val designator = chars[i].toChar()
            val unit =
                when {
                    !inTime && (designator == 'Y' || designator == 'M') -> 0L
                    !inTime && designator == 'W' -> 604_800L
                    !inTime && designator == 'D' -> 86_400L
                    inTime && designator == 'H' -> 3600L
                    inTime && designator == 'M' -> 60L
                    inTime && designator == 'S' -> 1L
                    else -> return null
                }
            if (unit == 0L && whole != 0L) return null
            seconds += (whole * unit + scale - 1) / scale
            any = true
            i++
        }
        val minutes = (seconds + 59) / 60
        return if (any && minutes >= 1 && minutes <= CookPlan.MAX_MINUTES) minutes.toInt() else null
    }

    // Servings

    private val sizeWords = setOf("inch", "inches", "cm", "g", "kg", "ml", "l", "oz", "lb")

    /** The number of servings when the words give exactly one; "4-6", "1 1/2" and "a 9-inch cake" give none. */
    public fun servings(words: List<String>): Int? {
        val numbers = mutableSetOf<Long>()
        for (text in words) {
            val all = tokens(codePoints(text, RecipeDocument.MAX_WORDS))
            for ((i, token) in all.withIndex()) {
                if (token.kind != Kind.NUMBER) continue
                val value = token.value
                if (value == null || value.den != 1L || !isDigits(token.text)) return null
                val next = if (all.getOrNull(i + 1)?.text == "-") i + 2 else i + 1
                if (all.getOrNull(next)?.text in sizeWords) return null
                numbers.add(value.num)
            }
        }
        val only = numbers.singleOrNull() ?: return null
        return if (only >= 1 && only <= RecipeMath.MAX_SERVINGS) only.toInt() else null
    }

    // Page text

    private val entities: Map<String, String> =
        mapOf(
            "amp" to "&",
            "lt" to "<",
            "gt" to ">",
            "quot" to "\"",
            "apos" to "'",
            "nbsp" to "\u00A0",
            "frac12" to "½",
            "frac13" to "⅓",
            "frac23" to "⅔",
            "frac14" to "¼",
            "frac34" to "¾",
            "frac18" to "⅛",
            "deg" to "°",
            "ndash" to "–",
            "mdash" to "—",
            "hellip" to "…",
            "rsquo" to "’",
            "lsquo" to "‘",
            "rdquo" to "”",
            "ldquo" to "“",
            "times" to "×",
            "eacute" to "é",
            "egrave" to "è",
            "ecirc" to "ê",
            "agrave" to "à",
            "acirc" to "â",
            "ccedil" to "ç",
            "icirc" to "î",
            "iuml" to "ï",
            "ocirc" to "ô",
            "uuml" to "ü",
            "ouml" to "ö",
            "auml" to "ä",
            "ntilde" to "ñ",
            "copy" to "©",
            "reg" to "®",
            "trade" to "™",
            "middot" to "·",
            "bull" to "•",
        )

    private val breaks = setOf("br", "p", "li", "div", "ul", "ol", "tr", "h1", "h2", "h3", "h4", "h5", "h6")

    /**
     * HTML taken out of a field: tags dropped (block ones end a line), entities decoded once, spaces tidied, empty lines
     * and control characters removed. A field too long to be a recipe's gives nothing.
     */
    public fun lines(text: String): List<String> {
        val chars = codePoints(text, MAX_FIELD_LENGTH + 1)
        if (chars.size > MAX_FIELD_LENGTH) return emptyList()
        val plain = StringBuilder()
        var i = 0
        // The next ">" from here, so a page full of "<a" is read once.
        var close = -1
        while (i < chars.size) {
            val c = chars[i]
            val tag =
                c == '<'.code &&
                    i + 1 < chars.size &&
                    (Character.isAlphabetic(chars[i + 1]) || chars[i + 1] == '/'.code || chars[i + 1] == '!'.code)
            if (tag) {
                if (close <= i) {
                    close = i + 1
                    while (close < chars.size && chars[close] != '>'.code) close++
                }
                if (close < chars.size) {
                    var j = i + 1
                    if (chars[j] == '/'.code) j++
                    val name = StringBuilder()
                    while (j < close && name.length < 8 && chars[j] < 128 && (Character.isAlphabetic(chars[j]) || isDigit(chars[j]))) {
                        name.appendCodePoint(chars[j])
                        j++
                    }
                    if (name.toString().lowercase() in breaks) plain.append('\n')
                    i = close + 1
                    continue
                }
            }
            val entity = if (c == '&'.code) entity(chars, i) else null
            if (entity != null) {
                plain.append(entity.first)
                i = entity.second
                continue
            }
            plain.appendCodePoint(c)
            i++
        }
        return plain.split('\n').mapNotNull { line ->
            val words = mutableListOf<String>()
            val word = StringBuilder()
            var any = false

            fun end() {
                if (word.isNotEmpty()) words.add(word.toString())
                word.clear()
            }
            line.codePoints().forEach { x ->
                if (x in spaces) {
                    end()
                } else if (x >= 0x20 && x !in 0x7F..0x9F) {
                    word.appendCodePoint(x)
                    any = true
                }
            }
            end()
            if (any) words.joinToString(" ") else null
        }
    }

    private fun entity(
        chars: IntArray,
        start: Int,
    ): Pair<String, Int>? {
        var j = start + 1
        while (j < chars.size && j - start <= 10 && chars[j] != ';'.code) j++
        if (j >= chars.size || chars[j] != ';'.code || j <= start + 1) return null
        val name = string(chars, start + 1, j)
        entities[name]?.let { return it to j + 1 }
        if (!name.startsWith("#")) return null
        val hex = name.startsWith("#x") || name.startsWith("#X")
        val digits = name.drop(if (hex) 2 else 1)
        val valid = digits.all { it in '0'..'9' || (hex && it.lowercaseChar() in 'a'..'f') }
        if (digits.isEmpty() || !valid) return null
        val code = digits.toLongOrNull(if (hex) 16 else 10) ?: return null
        if (code > 0x10FFFF || code in 0xD800..0xDFFF) return null
        return String(Character.toChars(code.toInt())) to j + 1
    }

    /** The host of an http or https address, without "www.". */
    public fun host(url: String): String? {
        val lower = url.lowercase()
        val scheme = listOf("https://", "http://").firstOrNull { lower.startsWith(it) } ?: return null
        var rest = lower.drop(scheme.length).takeWhile { it != '/' && it != '?' && it != '#' }
        rest = rest.substring(rest.lastIndexOf('@') + 1)
        val colon = rest.lastIndexOf(':')
        if (colon >= 0 && isDigits(rest.substring(colon + 1))) rest = rest.substring(0, colon)
        val host = rest.removePrefix("www.")
        return host.takeIf { it.isNotEmpty() && RecipeDocument.fits(it, RecipeDocument.MAX_WORDS) }
    }

    // JSON-LD

    /**
     * The first schema.org Recipe in a page's JSON-LD blocks, as a document. [url] is the address the person gave, never
     * one the page claims. Null when there is none, or it is too big to keep whole.
     */
    public fun document(
        jsonLd: List<String>,
        url: String?,
    ): RecipeDocument? {
        for (block in jsonLd.take(MAX_BLOCKS)) {
            val root = RecipeJson.parse(block, MAX_BLOCK_BYTES) ?: continue
            val queue = mutableListOf(root)
            val found = mutableListOf<RecipeJson.Obj>()
            val byId = mutableMapOf<String, RecipeJson.Obj>()
            var next = 0
            while (next < queue.size && next < MAX_NODES) {
                val node = queue[next]
                next++
                if (node is RecipeJson.Arr) {
                    queue.addAll(node.items.take(MAX_NODES))
                } else if (node is RecipeJson.Obj) {
                    if ("Recipe" in types(node)) found.add(node)
                    val id = node["@id"]?.stringValue
                    if (id != null && (node["name"] != null || node["url"] != null)) byId[id] = node
                    for (key in listOf("@graph", "mainEntity", "mainEntityOfPage", "author", "publisher", "image")) {
                        node[key]?.let { queue.add(it) }
                    }
                }
            }
            val reader = JsonLd(byId)
            found.firstNotNullOfOrNull { reader.document(it, url) }?.let { return it }
        }
        return null
    }

    private fun types(obj: RecipeJson.Obj): List<String> {
        val value = obj["@type"]
        val names = value?.arrayValue?.mapNotNull { it.stringValue } ?: listOfNotNull(value?.stringValue)
        return names.map(::bare)
    }

    /** "https://schema.org/Recipe" and "schema:Recipe" are "Recipe". */
    private fun bare(name: String): String {
        val prefix = listOf("https://schema.org/", "http://schema.org/", "schema:").firstOrNull { name.startsWith(it) }
        return if (prefix == null) name else name.drop(prefix.length)
    }

    private class JsonLd(
        private val byId: Map<String, RecipeJson.Obj>,
    ) {
        private fun field(
            value: RecipeJson?,
            key: String,
        ): RecipeJson? = (value as? RecipeJson.Obj)?.get(key)

        /** `{"@id": …}` pointing elsewhere in the block. */
        private fun resolved(value: RecipeJson): RecipeJson {
            if (value !is RecipeJson.Obj || value["name"] != null || value["url"] != null) return value
            return value["@id"]?.stringValue?.let { byId[it] } ?: value
        }

        private fun list(value: RecipeJson?): List<RecipeJson> =
            when (value) {
                null, RecipeJson.Null -> emptyList()
                is RecipeJson.Arr -> value.items
                else -> listOf(value)
            }

        /** A field as one line. */
        private fun line(value: RecipeJson?): String? = value?.stringValue?.let { lines(it).joinToString(" ") }?.ifEmpty { null }

        private fun words(text: String): String = RecipeDocument.prefix(text, RecipeDocument.MAX_WORDS)

        private fun names(value: RecipeJson?): String? {
            val names = mutableListOf<String>()
            for (entry in list(value).take(20)) {
                val found = resolved(entry)
                val name = line(found) ?: line(field(found, "name"))
                if (name != null && name !in names) names.add(name)
            }
            return if (names.isEmpty()) null else words(names.joinToString(", "))
        }

        private fun webUrl(text: String?): String? = text?.takeIf { host(it) != null && RecipeDocument.fits(it, RecipeDocument.MAX_URL) }

        private fun image(value: RecipeJson?): String? =
            list(value).take(20).firstNotNullOfOrNull { entry ->
                val found = resolved(entry)
                webUrl(found.stringValue ?: field(found, "url")?.stringValue ?: field(found, "contentUrl")?.stringValue)
            }

        /** The ISO minutes and V1's words for them; anything else kept as written. */
        private fun time(value: RecipeJson?): Pair<Int?, String?> {
            val text = line(value) ?: return null to null
            isoMinutes(text)?.let { return it to timeText(it) }
            // "PT0M" says nothing.
            val second = text.getOrNull(1)
            if (text.uppercase().startsWith("P") && second != null && (second == 'T' || second in '0'..'9')) return null to null
            return wholeMinutes(text) to words(text)
        }

        private fun yieldOf(value: RecipeJson?): Pair<Int?, String?> {
            val found = mutableListOf<String>()
            for (entry in list(value).take(10)) {
                if (entry is RecipeJson.Num) {
                    found.add(entry.literal.removeSuffix(".0"))
                } else {
                    val text = line(entry)
                    if (text != null) {
                        found.add(text)
                    } else if (entry is RecipeJson.Obj) {
                        val amount = yieldOf(entry["value"]).second
                        if (amount != null) found.add(listOfNotNull(amount, line(entry["unitText"])).joinToString(" "))
                    }
                }
            }
            // The fullest wording; the first of equals.
            var longest: String? = null
            for (word in found) {
                if (word.codePointCount(0, word.length) > (longest?.let { it.codePointCount(0, it.length) } ?: 0)) longest = word
            }
            return servings(found) to longest?.let(::words)
        }

        private fun ingredientLines(value: RecipeJson?): List<String> {
            value?.stringValue?.let { return lines(it) }
            val result = mutableListOf<String>()
            for (entry in list(value)) {
                (line(entry) ?: line(field(entry, "name")) ?: line(field(entry, "text")))?.let { result.add(it) }
                if (result.size > RecipeDocument.MAX_INGREDIENTS) break
            }
            return result
        }

        private fun steps(
            value: RecipeJson,
            section: String?,
            depth: Int,
            out: MutableList<RecipeDocument.Step>,
        ) {
            if (depth > 8 || out.size > RecipeDocument.MAX_STEPS) return
            when (value) {
                is RecipeJson.Str ->
                    for (text in lines(value.value)) {
                        if (out.size <= RecipeDocument.MAX_STEPS) out.add(RecipeDocument.Step("", text, section))
                    }
                is RecipeJson.Arr -> for (item in value.items) steps(item, section, depth + 1, out)
                is RecipeJson.Obj -> {
                    val isSection = "HowToSection" in types(value)
                    val children = value["itemListElement"] ?: value["steps"]
                    val item = value["item"]
                    if (children != null && (isSection || line(value["text"]) == null)) {
                        val name = if (isSection) line(value["name"])?.let(::words) else null
                        steps(children, name ?: section, depth + 1, out)
                    } else if (item != null) {
                        steps(item, section, depth + 1, out)
                    } else {
                        val text = line(value["text"]) ?: line(value["name"]) ?: return
                        val minutes =
                            listOfNotNull(value["timeRequired"]?.stringValue, value["performTime"]?.stringValue)
                                .firstNotNullOfOrNull(::isoMinutes)
                        out.add(RecipeDocument.Step("", text, section, minutes))
                    }
                }
                else -> Unit
            }
        }

        fun document(
            obj: RecipeJson.Obj,
            url: String?,
        ): RecipeDocument? {
            val title = names(obj["name"]) ?: line(obj["headline"]) ?: return null
            val ingredients = ingredientLines(obj["recipeIngredient"] ?: obj["ingredients"])
            val found = mutableListOf<RecipeDocument.Step>()
            obj["recipeInstructions"]?.let { steps(it, null, 0, found) }
            // Part of a recipe would look like all of it.
            if (ingredients.isEmpty() && found.isEmpty()) return null
            if (ingredients.size > RecipeDocument.MAX_INGREDIENTS || found.size > RecipeDocument.MAX_STEPS) return null
            val (servings, servingsText) = yieldOf(obj["recipeYield"] ?: obj["yield"])
            val (prepMinutes, prepText) = time(obj["prepTime"])
            val (cookMinutes, cookText) = time(obj["cookTime"])
            val address = url?.takeIf { RecipeDocument.fits(it, RecipeDocument.MAX_URL) }
            val dietary =
                list(obj["suitableForDiet"]).take(RecipeDocument.MAX_DIETARY).mapNotNull { entry ->
                    val text = line(entry) ?: line(field(entry, "name")) ?: line(field(entry, "@id"))
                    text?.let { RecipeDocument.DietaryNote(RecipeDocument.prefix(bare(it), RecipeDocument.MAX_DIETARY_TEXT), true) }
                }
            val doc =
                RecipeDocument(
                    title = RecipeDocument.prefix(title, RecipeDocument.MAX_TITLE),
                    servings = servings,
                    servingsText = servingsText,
                    prepMinutes = prepMinutes,
                    prepText = prepText,
                    cookMinutes = cookMinutes,
                    cookText = cookText,
                    imageUrl = image(obj["image"]),
                    ingredients = ingredients.mapIndexed { i, text -> RecipeDocument.Ingredient.reading(text, "i${i + 1}") },
                    steps = found.mapIndexed { i, step -> step.copy(id = "s${ingredients.size + i + 1}") },
                    source =
                        RecipeDocument.Source(
                            url = address,
                            site = address?.let(::host),
                            author = names(obj["author"]),
                            publisher = names(obj["publisher"]),
                            typed = false,
                        ),
                    dietary = dietary,
                    seq = ingredients.size + found.size,
                )
            return doc.takeIf { it.encoded() != null }
        }
    }
}
