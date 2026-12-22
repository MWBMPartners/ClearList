package com.mwbm.clearlist.core.featureslogic

import java.text.Normalizer

/**
 * ClearList V2 Phase 6 (docs/clearlist-v2/BRIEF.md §2.7): reading an ingredient line, scaling it by servings, converting
 * and combining amounts, and passing on allergen text. Amounts are exact fractions of integers, never a Double, and nothing
 * is guessed: a line that could be read two ways keeps the whole text as its name, with no amount. A port of iOS
 * `RecipeMath` (UtilitiesRecipeMath.swift); the shared vectors are iOS's ClearlistTests/RecipeVectors.json
 * (RecipeVectorsTest). Text is read by code point, as Swift reads Unicode scalars.
 */
public object RecipeMath {
    // Exact amounts

    /** A reduced fraction, zero or more. Arithmetic returns null rather than overflow. */
    @ConsistentCopyVisibility
    public data class Fraction private constructor(
        public val num: Long,
        public val den: Long,
    ) {
        public fun adding(other: Fraction): Fraction? {
            val g = gcd(den, other.den)
            return exact {
                val a = Math.multiplyExact(num, other.den / g)
                val b = Math.multiplyExact(other.num, den / g)
                of(Math.addExact(a, b), Math.multiplyExact(den / g, other.den))
            }
        }

        /** Cross-reduced first, so only a result that really doesn't fit is refused. */
        public fun multiplied(other: Fraction): Fraction? {
            val g1 = gcd(num, other.den)
            val g2 = gcd(other.num, den)
            return exact { of(Math.multiplyExact(num / g1, other.num / g2), Math.multiplyExact(den / g2, other.den / g1)) }
        }

        public fun divided(other: Fraction): Fraction? {
            if (other.num <= 0) return null
            return of(other.den, other.num)?.let { multiplied(it) }
        }

        /** -1, 0 or 1. Compares whole parts, then the rest upside down, so it never multiplies and can't overflow. */
        public fun compare(other: Fraction): Int {
            var a = num
            var b = den
            var c = other.num
            var d = other.den
            var sign = 1
            while (true) {
                val p = a / b
                val q = c / d
                if (p != q) return if (p < q) -sign else sign
                val r = a % b
                val s = c % d
                if (r == 0L || s == 0L) {
                    return if (r == s) {
                        0
                    } else if (r == 0L) {
                        -sign
                    } else {
                        sign
                    }
                }
                a = b
                b = r
                c = d
                d = s
                sign = -sign
            }
        }

        /** "3/2", or "2" when whole. */
        public val text: String get() = if (den == 1L) "$num" else "$num/$den"

        public companion object {
            public val ZERO: Fraction = Fraction(0, 1)

            public fun of(
                num: Long,
                den: Long = 1,
            ): Fraction? {
                if (num < 0 || den <= 0) return null
                val g = gcd(num, den)
                return Fraction(num / g, den / g)
            }
        }
    }

    /** "2-3 cloves" keeps both ends; a single amount has `low == high`. */
    public data class Amount(
        public val low: Fraction,
        public val high: Fraction = low,
    ) {
        public fun map(transform: (Fraction) -> Fraction?): Amount? {
            val l = transform(low) ?: return null
            val h = transform(high) ?: return null
            return Amount(l, h)
        }

        public fun adding(other: Amount): Amount? {
            val l = low.adding(other.low) ?: return null
            val h = high.adding(other.high) ?: return null
            return Amount(l, h)
        }

        /** "3/2", or "2..3" for a range. */
        public val text: String get() = if (low == high) low.text else "${low.text}..${high.text}"
    }

    // Units

    public enum class Unit(
        public val id: String,
    ) {
        G("g"),
        KG("kg"),
        MG("mg"),
        OZ("oz"),
        LB("lb"),
        ML("ml"),
        CL("cl"),
        L("l"),
        TSP("tsp"),
        TBSP("tbsp"),
        CUP("cup"),
        FLOZ("floz"),
        PINT("pint"),
        CLOVE("clove"),
        CAN("can"),
        PINCH("pinch"),
        ;

        public val isMass: Boolean get() = this == G || this == KG || this == MG || this == OZ || this == LB
        public val isVolume: Boolean
            get() = this == ML || this == CL || this == L || this == TSP || this == TBSP || this == CUP || this == FLOZ || this == PINT
    }

    /** What a cup, pint, fluid ounce or spoon holds. */
    public enum class Convention(
        public val id: String,
    ) {
        UK("uk"),
        US("us"),
        METRIC("metric"),
    }

    /**
     * Grams or millilitres in one of the unit; null for counted units. UK and metric spoons are 5 and 15 ml and their cup
     * 250 ml; UK pints and fluid ounces are imperial, metric ones 500 and 30 ml; US measures are the customary ones.
     */
    public fun baseSize(
        unit: Unit,
        convention: Convention,
    ): Fraction? {
        val us = convention == Convention.US
        val uk = convention == Convention.UK
        return when (unit) {
            Unit.G, Unit.ML -> Fraction.of(1)
            Unit.KG, Unit.L -> Fraction.of(1000)
            Unit.MG -> Fraction.of(1, 1000)
            Unit.CL -> Fraction.of(10)
            Unit.OZ -> Fraction.of(45_359_237, 1_600_000)
            Unit.LB -> Fraction.of(45_359_237, 100_000)
            Unit.TSP -> if (us) Fraction.of(157_725_491, 32_000_000) else Fraction.of(5)
            Unit.TBSP -> if (us) Fraction.of(473_176_473, 32_000_000) else Fraction.of(15)
            Unit.CUP -> if (us) Fraction.of(473_176_473, 2_000_000) else Fraction.of(250)
            Unit.FLOZ ->
                when {
                    us -> Fraction.of(473_176_473, 16_000_000)
                    uk -> Fraction.of(454_609, 16_000)
                    else -> Fraction.of(30)
                }
            Unit.PINT ->
                when {
                    us -> Fraction.of(473_176_473, 1_000_000)
                    uk -> Fraction.of(454_609, 800)
                    else -> Fraction.of(500)
                }
            Unit.CLOVE, Unit.CAN, Unit.PINCH -> null
        }
    }

    /** [approximate]: the recipe didn't say whose measures it uses, and the answer depends on it. */
    public data class Conversion(
        public val amount: Amount,
        public val approximate: Boolean,
    )

    /**
     * Mass to mass and volume to volume only; null for anything else (volume is never turned into mass) or on overflow.
     * [stated] is the recipe's own convention; [assumed] is used when it states none.
     */
    public fun convert(
        amount: Amount,
        from: Unit,
        to: Unit,
        stated: Convention?,
        assumed: Convention,
    ): Conversion? {
        if (from == to) return Conversion(amount, false)
        if (!((from.isMass && to.isMass) || (from.isVolume && to.isVolume))) return null

        fun factor(convention: Convention): Fraction? {
            val a = baseSize(from, convention) ?: return null
            val b = baseSize(to, convention) ?: return null
            return a.divided(b)
        }
        val f = factor(stated ?: assumed) ?: return null
        val converted = amount.map { it.multiplied(f) } ?: return null
        val depends =
            Convention.entries
                .map(::factor)
                .toSet()
                .size > 1
        return Conversion(converted, stated == null && depends)
    }

    // Ingredients

    /** The size of one can ("2 x 400g tins"). */
    public data class PackSize(
        public val amount: Fraction,
        public val unit: Unit,
    ) {
        public val text: String get() = "${amount.text} ${unit.id}"
    }

    /**
     * [original] is the line as the source wrote it. A null [amount] was not read, so the line is never scaled. [note] is
     * preparation or use ("finely chopped", "to taste"); anything that changes what to buy stays in the [name].
     */
    public data class Ingredient(
        public val original: String,
        public val amount: Amount?,
        public val unit: Unit?,
        public val name: String,
        public val note: String? = null,
        public val optional: Boolean = false,
        public val pack: PackSize? = null,
    ) {
        public val scalable: Boolean get() = amount != null
    }

    public const val MAX_LINE_LENGTH: Int = 500

    /** Reads one ingredient line. Whatever can't be read one way only comes back whole as the name, with no amount. */
    public fun parse(line: String): Ingredient {
        val collapsed = collapse(line)
        val whole = Ingredient(original = line, amount = null, unit = null, name = collapsed)
        if (collapsed.codePointCount(0, collapsed.length) > MAX_LINE_LENGTH) return whole
        val bulleted = listOf("- ", "* ", "• ", "· ").firstOrNull { collapsed.startsWith(it) }
        val (text, optional) = removingOptional(if (bulleted == null) collapsed else collapsed.substring(bulleted.length))
        val result = whole.copy(optional = optional)
        val scanner = Scanner(text)
        val first = scanner.at(0)
        if (first != null && (isDigit(first) || first in glyphs)) {
            val read = scanner.amountAndName() ?: return result
            return result.copy(amount = read.amount, unit = read.unit, pack = read.pack, name = read.name, note = read.note)
        }
        // "a pinch of salt", "a can of tomatoes", "pinch of salt": one of the unit named.
        val article = scanner.skip("a") || scanner.skip("an")
        val unit = scanner.unit()
        if (unit != null && (article || unit == Unit.PINCH)) {
            val named = scanner.name(afterUnit = true)
            val one = Fraction.of(1)
            if (named != null && one != null) {
                return result.copy(amount = Amount(one), unit = unit, name = named.first, note = named.second)
            }
        }
        val split = splitNote(text)
        return result.copy(name = split.first, note = split.second)
    }

    // Scaling

    public const val MAX_SERVINGS: Long = 1000

    /**
     * The ingredient for [to] servings instead of [from]. A line with no amount comes back unchanged; null for servings
     * outside 1..1000 or an amount too large to hold. A can's size never changes, only the number of cans.
     */
    public fun scale(
        ingredient: Ingredient,
        from: Long,
        to: Long,
    ): Ingredient? {
        if (from !in 1..MAX_SERVINGS || to !in 1..MAX_SERVINGS) return null
        val factor = Fraction.of(to, from) ?: return null
        val amount = ingredient.amount ?: return ingredient
        val scaled = amount.map { it.multiplied(factor) } ?: return null
        return ingredient.copy(amount = scaled)
    }

    // Showing an amount

    /** [text] is "1½", "250", "2–3" (a decimal point, not localised; the unit is the caller's to word). */
    public data class Shown(
        public val text: String,
        public val rounded: Boolean,
    )

    /**
     * Rounded for a kitchen; the exact amount is the caller's to keep. Grams, millilitres and milligrams are whole from 10
     * up and one decimal below; kilograms, litres and centilitres two decimals; everything else (spoons, cups, ounces,
     * counts) goes to ⅛ ¼ ⅓ ½ ⅔ ¾, or to halves from 10 up. A positive amount never shows as nothing.
     */
    public fun show(
        amount: Amount,
        unit: Unit?,
    ): Shown {
        val low = show(amount.low, unit)
        val high = show(amount.high, unit)
        return Shown(if (low.text == high.text) low.text else "${low.text}–${high.text}", low.rounded || high.rounded)
    }

    private fun show(
        value: Fraction,
        unit: Unit?,
    ): Shown {
        var whole = value.num / value.den
        val rest = Fraction.of(value.num % value.den, value.den) ?: Fraction.ZERO
        val places =
            when (unit) {
                Unit.G, Unit.ML, Unit.MG -> if (whole >= 10) 0 else 1
                Unit.KG, Unit.L, Unit.CL -> 2
                else -> return showKitchen(value, whole, rest)
            }
        val scale =
            if (places == 0) {
                1L
            } else if (places == 1) {
                10L
            } else {
                100L
            }
        // Half up: the largest step k with rest >= (2k - 1) / 2scale.
        var k = 0L
        while (k < scale) {
            val half = Fraction.of(2 * k + 1, 2 * scale) ?: break
            if (rest.compare(half) < 0) break
            k += 1
        }
        if (k == scale) {
            whole += 1
            k = 0
        }
        if (whole == 0L && k == 0L && value.num > 0) k = 1
        var text = "$whole"
        if (k > 0) text += "." + "$k".padStart(places, '0').trimEnd('0')
        return Shown(text, Fraction.of(k, scale) != rest || whole != value.num / value.den)
    }

    /** A kitchen fraction and the midpoint below the next step. */
    private class Step(
        val num: Long,
        val den: Long,
        val glyph: String,
        val below: Fraction?,
    )

    private fun step(
        num: Long,
        den: Long,
        glyph: String,
        midNum: Long,
        midDen: Long,
    ) = Step(num, den, glyph, Fraction.of(midNum, midDen))

    private val fineSteps by lazy {
        listOf(
            step(0, 1, "", 1, 16),
            step(1, 8, "⅛", 3, 16),
            step(1, 4, "¼", 7, 24),
            step(1, 3, "⅓", 5, 12),
            step(1, 2, "½", 7, 12),
            step(2, 3, "⅔", 17, 24),
            step(3, 4, "¾", 7, 8),
            step(1, 1, "", 2, 1),
        )
    }
    private val halfSteps by lazy { listOf(step(0, 1, "", 1, 4), step(1, 2, "½", 3, 4), step(1, 1, "", 2, 1)) }

    private fun showKitchen(
        value: Fraction,
        wholePart: Long,
        rest: Fraction,
    ): Shown {
        val steps = if (wholePart >= 10) halfSteps else fineSteps
        val step = steps.firstOrNull { rest.compare(it.below ?: Fraction.ZERO) < 0 } ?: steps.last()
        var whole = wholePart
        var n = step.num
        var d = step.den
        var glyph = step.glyph
        if (n == d) {
            whole += 1
            n = 0
            d = 1
            glyph = ""
        }
        if (whole == 0L && n == 0L && value.num > 0) {
            n = 1
            d = 8
            glyph = "⅛"
        }
        val text = if (whole == 0L && glyph.isNotEmpty()) glyph else "$whole$glyph"
        return Shown(text, Fraction.of(n, d) != rest || whole != wholePart)
    }

    // Combining

    /**
     * [ingredient] is already scaled to the servings wanted. [convention] is whose cups and spoons the recipe says it uses;
     * null when it doesn't say.
     */
    public data class Source(
        public val recipe: String,
        public val ingredient: Ingredient,
        public val convention: Convention? = null,
    )

    /** [approximate]: part of the total rests on an assumed cup, pint or spoon. */
    public data class Line(
        public val key: String,
        public val name: String,
        public val amount: Amount?,
        public val unit: Unit?,
        public val pack: PackSize?,
        public val optional: Boolean,
        public val approximate: Boolean,
        public val sources: List<Source>,
    )

    /**
     * Adds up ingredients from several recipes, in first-seen order. Only the same name (case, spacing and a few plurals
     * aside), can size, optional flag and family (mass, volume, one counted unit, a bare count or no amount) go together, so
     * chopped tomatoes stay apart from tomatoes and salted butter from unsalted.
     */
    public fun combine(
        sources: List<Source>,
        assumed: Convention,
    ): List<Line> {
        val lines = mutableListOf<Line>()
        for (source in sources) {
            val item = source.ingredient
            val key =
                itemKey(item.name, item.unit, item.amount != null, item.pack) + if (item.optional) "|optional" else ""
            val i = lines.indexOfFirst { it.key == key }
            val merged = if (i < 0) null else adding(source, lines[i], assumed)
            if (merged != null) {
                lines[i] = merged
            } else {
                // A total too large to hold starts a second line, so nothing is lost.
                lines.add(Line(key, item.name, item.amount, item.unit, item.pack, item.optional, false, listOf(source)))
            }
        }
        return lines
    }

    private fun adding(
        source: Source,
        line: Line,
        assumed: Convention,
    ): Line? {
        val all = line.sources + source
        val total = line.amount
        val more = source.ingredient.amount
        if (total == null || more == null) return line.copy(sources = all)
        val unit = line.unit
        val other = source.ingredient.unit
        if (unit != null && other != null && (unit.isMass || unit.isVolume)) {
            // Kept in the shared unit when every source means the same size by it; otherwise grams or millilitres.
            val sizes = all.map { baseSize(unit, it.convention ?: assumed) }.toSet()
            val base = if (unit.isMass) Unit.G else Unit.ML
            val shared = all.all { it.ingredient.unit == unit } && sizes.size == 1
            var sum: Amount? = null
            var approximate = false
            if (shared) {
                sum = total.adding(more)
            } else {
                // Summed again from the sources, each with its own convention.
                for (s in all) {
                    val amount = s.ingredient.amount ?: return null
                    val from = s.ingredient.unit ?: return null
                    val c = convert(amount, from, base, s.convention, assumed) ?: return null
                    approximate = approximate || c.approximate
                    sum = sum?.let { it.adding(c.amount) ?: return null } ?: c.amount
                }
            }
            if (sum == null || other.isMass != unit.isMass) return null
            return line.copy(amount = sum, unit = if (shared) unit else base, approximate = approximate, sources = all)
        }
        val sum = total.adding(more) ?: return null
        return line.copy(amount = sum, sources = all)
    }

    /** What two entries must share to be the same thing to buy. */
    public fun itemKey(
        name: String,
        unit: Unit?,
        hasAmount: Boolean,
        pack: PackSize?,
    ): String {
        val family =
            when {
                !hasAmount -> "none"
                unit == null -> "count"
                unit.isMass -> "mass"
                unit.isVolume -> "volume"
                else -> unit.id
            }
        return "${normalisedName(name)}|$family|${pack?.text ?: ""}"
    }

    public fun normalisedName(name: String): String {
        // Only some languages' lower-casing writes a final sigma: one form, so both platforms agree.
        val lowered = Normalizer.normalize(name.lowercase().replace('ς', 'σ'), Normalizer.Form.NFC)
        val text = collapse(lowered).trimEnd(',', '.', ';', ':')
        val words = text.split(" ").filter { it.isNotEmpty() }.toMutableList()
        // Only these plurals: a general rule would join "pepper" and "peppers".
        words.lastOrNull()?.let { last -> plurals[last]?.let { words[words.size - 1] = it } }
        return words.joinToString(" ")
    }

    private val plurals =
        mapOf(
            "eggs" to "egg",
            "onions" to "onion",
            "tomatoes" to "tomato",
            "potatoes" to "potato",
            "carrots" to "carrot",
            "lemons" to "lemon",
            "limes" to "lime",
            "apples" to "apple",
            "bananas" to "banana",
            "courgettes" to "courgette",
            "mushrooms" to "mushroom",
        )

    // Proposals for a list that already has items

    /** [userEdited]: the person typed or changed this quantity. */
    public data class Existing(
        public val id: String,
        public val name: String,
        public val amount: Amount?,
        public val unit: Unit?,
        public val userEdited: Boolean,
        public val pack: PackSize? = null,
    )

    public enum class ProposalKind(
        public val id: String,
    ) {
        /** Nothing on the list matches. */
        ADD("add"),

        /** A matching item nobody edited has another amount. */
        CHANGE("change"),

        /** A matching item the person edited: it stays as it is, and what the recipes need is offered beside it. */
        KEEP_EDITED("keepEdited"),
    }

    /** [line] is what the recipes need. */
    public data class Proposal(
        public val kind: ProposalKind,
        public val itemId: String?,
        public val line: Line,
    )

    /**
     * What could change on a list for these lines. Nothing is applied here; a line the list already covers exactly gives no
     * proposal. Each item answers for one line at most.
     */
    public fun propose(
        lines: List<Line>,
        existing: List<Existing>,
    ): List<Proposal> {
        val used = mutableSetOf<String>()
        val proposals = mutableListOf<Proposal>()
        for (line in lines) {
            val key = itemKey(line.name, line.unit, line.amount != null, line.pack)
            val item = existing.firstOrNull { it.id !in used && itemKey(it.name, it.unit, it.amount != null, it.pack) == key }
            if (item == null) {
                proposals.add(Proposal(ProposalKind.ADD, null, line))
                continue
            }
            used.add(item.id)
            if (item.amount == line.amount && item.unit == line.unit) continue
            proposals.add(Proposal(if (item.userEdited) ProposalKind.KEEP_EDITED else ProposalKind.CHANGE, item.id, line))
        }
        return proposals
    }

    // Allergens

    /**
     * [statements] are the sources' own words, each once, never worked out from ingredients. [unknown]: at least one source
     * says nothing, so nothing can be ruled out. There is no "free from".
     */
    public data class Allergens(
        public val statements: List<String>,
        public val unknown: Boolean,
    )

    public fun allergens(stated: List<String?>): Allergens {
        val texts = stated.map { collapse(it ?: "") }
        // The same words typed two ways ("é" as one character or two) are one statement, as Swift compares them.
        val statements = texts.filter { it.isNotEmpty() }.distinctBy { Normalizer.normalize(it, Normalizer.Form.NFC) }
        return Allergens(statements, texts.isEmpty() || texts.any { it.isEmpty() })
    }

    // Reading text

    private val spaces = charArrayOf(' ', '\t', '\n', '\r', '\u00A0', '\u2009', '\u202F')

    private val glyphs: Map<Int, Pair<Long, Long>> =
        mapOf(
            '½' to (1L to 2L),
            '⅓' to (1L to 3L),
            '⅔' to (2L to 3L),
            '¼' to (1L to 4L),
            '¾' to (3L to 4L),
            '⅕' to (1L to 5L),
            '⅖' to (2L to 5L),
            '⅗' to (3L to 5L),
            '⅘' to (4L to 5L),
            '⅙' to (1L to 6L),
            '⅚' to (5L to 6L),
            '⅛' to (1L to 8L),
            '⅜' to (3L to 8L),
            '⅝' to (5L to 8L),
            '⅞' to (7L to 8L),
        ).mapKeys { it.key.code }

    private val unitWords: Map<String, Unit> =
        listOf(
            Unit.G to "g gram grams gramme grammes",
            Unit.KG to "kg kgs kilo kilos kilogram kilograms",
            Unit.MG to "mg milligram milligrams",
            Unit.OZ to "oz ounce ounces",
            Unit.LB to "lb lbs pound pounds",
            Unit.ML to "ml mls millilitre millilitres milliliter milliliters",
            Unit.CL to "cl centilitre centilitres centiliter centiliters",
            Unit.L to "l litre litres liter liters",
            Unit.TSP to "tsp tsps teaspoon teaspoons",
            Unit.TBSP to "tbsp tbsps tbs tablespoon tablespoons",
            Unit.CUP to "cup cups",
            Unit.FLOZ to "floz",
            Unit.PINT to "pint pints pt",
            Unit.CLOVE to "clove cloves",
            Unit.CAN to "can cans tin tins",
            Unit.PINCH to "pinch pinches",
        ).flatMap { (unit, words) -> words.split(" ").map { it to unit } }.toMap()

    /** Words that make "2 …" a size or an unclear measure instead of two of something. */
    private val unclear = setOf("t", "c", "x", "cm", "mm", "inch", "inches")

    private val prepWords =
        (
            "finely roughly thinly thickly freshly chopped sliced diced minced crushed grated peeled melted softened beaten " +
                "drained rinsed halved quartered divided plus to for at cut deseeded seeded trimmed washed torn juiced zested " +
                "shredded cubed mashed sifted toasted or about removed stoned pitted cored separated"
        ).split(" ").toSet()

    private val usePhrases =
        listOf(
            "to taste",
            "to serve",
            "for serving",
            "for frying",
            "for dusting",
            "for greasing",
            "to garnish",
            "for garnish",
            "as needed",
            "as required",
        )

    private fun gcd(
        a: Long,
        b: Long,
    ): Long {
        var x = a
        var y = b
        while (y != 0L) {
            val r = x % y
            x = y
            y = r
        }
        return if (x == 0L) 1 else x
    }

    private inline fun <T> exact(block: () -> T): T? =
        try {
            block()
        } catch (_: ArithmeticException) {
            null
        }

    private fun isDigit(c: Int): Boolean = c >= '0'.code && c <= '9'.code

    private fun isLetter(c: Int): Boolean = Character.isAlphabetic(c)

    private fun codePoints(text: String): IntArray = text.codePoints().toArray()

    private fun string(
        chars: IntArray,
        from: Int,
        to: Int,
    ): String = String(chars, from, to - from)

    private fun collapse(text: String): String = text.split(*spaces).filter { it.isNotEmpty() }.joinToString(" ")

    private fun trimmed(text: String): String = collapse(text).trimEnd(',', ';', ':', ' ')

    /** A–Z only: the words looked for are English, and a wider case fold differs between platforms ("İ"). */
    private fun folded(text: String): String = String(CharArray(text.length) { if (text[it] in 'A'..'Z') text[it] + 32 else text[it] })

    private fun removingOptional(text: String): Pair<String, Boolean> {
        var result = text
        var optional = false
        while (true) {
            val at = folded(result).indexOf("(optional)")
            if (at < 0) break
            result = result.replaceRange(at, at + "(optional)".length, " ")
            optional = true
        }
        val suffix = listOf(", optional", " - optional", " optional").firstOrNull { folded(result).endsWith(it) }
        if (suffix != null) {
            result = result.dropLast(suffix.length)
            optional = true
        }
        val prefix = listOf("optional: ", "optional ").firstOrNull { folded(result).startsWith(it) }
        if (prefix != null) {
            result = result.drop(prefix.length)
            optional = true
        }
        return if (optional) trimmed(result) to true else text to false
    }

    /**
     * Takes preparation and use out of a name: brackets and text after a comma that start with a preparation word (or, in
     * brackets, a measure), and closing phrases like "to taste". Anything else stays part of the name.
     */
    private fun splitNote(text: String): Pair<String, String?> {
        val chars = codePoints(text)
        val kept = StringBuilder()
        val notes = mutableListOf<String>()
        var i = 0
        var commaNote: String? = null
        while (i < chars.size) {
            if (chars[i] == '('.code) {
                var close = i
                while (close < chars.size && chars[close] != ')'.code) close += 1
                if (close < chars.size) {
                    val inside = trimmed(string(chars, i + 1, close))
                    val first = if (inside.isEmpty()) null else inside.codePointAt(0)
                    if (first != null && (isDigit(first) || first in glyphs || firstWord(inside) in prepWords)) {
                        notes.add(inside)
                    } else {
                        kept.append(string(chars, i, close + 1))
                    }
                    i = close + 1
                    continue
                }
            }
            if (chars[i] == ','.code) {
                val after = trimmed(string(chars, i + 1, chars.size))
                if (firstWord(after) in prepWords) {
                    commaNote = after
                    break
                }
            }
            kept.appendCodePoint(chars[i])
            i += 1
        }
        commaNote?.let { notes.add(it) }
        var name = trimmed(kept.toString())
        val phrase = usePhrases.firstOrNull { folded(name).endsWith(" $it") }
        if (phrase != null) {
            notes.add(name.takeLast(phrase.length))
            name = trimmed(name.dropLast(phrase.length + 1))
        }
        if (name.isEmpty()) return text to null
        return name to notes.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

    private fun firstWord(text: String): String {
        val chars = codePoints(text)
        var end = 0
        while (end < chars.size && isLetter(chars[end])) end += 1
        return string(chars, 0, end).lowercase()
    }

    /** Walks the start of a line: a number, maybe a range, maybe a unit, then the name. */
    private class Scanner(
        text: String,
    ) {
        private val chars = codePoints(text)
        private var i = 0

        class Read(
            val amount: Amount,
            val unit: Unit?,
            val pack: PackSize?,
            val name: String,
            val note: String?,
        )

        fun at(index: Int): Int? = if (index >= 0 && index < chars.size) chars[index] else null

        private fun has(
            index: Int,
            c: Char,
        ): Boolean = at(index) == c.code

        private fun digit(index: Int): Boolean = at(index)?.let(::isDigit) ?: false

        private fun skipSpace() {
            if (has(i, ' ')) i += 1
        }

        /** Skips [word] and the space after it. */
        fun skip(word: String): Boolean {
            val end = i + word.length
            if (end >= chars.size || string(chars, i, end).lowercase() != word || chars[end] != ' '.code) return false
            i = end + 1
            return true
        }

        /** 1 to [max] digits: the value and how many. */
        private fun digits(max: Int): Pair<Long, Int>? {
            var j = i
            var value = 0L
            while (digit(j) && j - i <= max) {
                value = value * 10 + (chars[j] - '0'.code)
                j += 1
            }
            val count = j - i
            if (count < 1 || count > max) return null
            i = j
            return value to count
        }

        private fun slash(index: Int): Boolean = has(index, '/') || has(index, '\u2044')

        private fun separatorThenDigit(index: Int): Boolean = (has(index, '.') || has(index, ',')) && digit(index + 1)

        /** "2", "1.5", "1,5", "3/4", "½", "1½", "1 1/2". null when it isn't a number that reads one way only. */
        private fun number(): Fraction? {
            val glyph = at(i)?.let { glyphs[it] }
            if (glyph != null) {
                i += 1
                return Fraction.of(glyph.first, glyph.second)
            }
            val start = i
            val (whole, wholeCount) = digits(6) ?: return null
            if (chars[start] == '0'.code && wholeCount > 1) return null // "00 flour"
            var value: Fraction?
            if (separatorThenDigit(i)) {
                i += 1
                val (part, count) = digits(4) ?: return null
                // "1,000" is a thousand to some and one to others.
                if (count == 3 && whole != 0L) return null
                var scale = 1L
                repeat(count) { scale *= 10 }
                value = Fraction.of(whole * scale + part, scale)
            } else if (slash(i)) {
                i += 1
                val (den, _) = digits(3) ?: return null
                if (den !in 1..100 || whole !in 1..1000) return null
                value = Fraction.of(whole, den)
            } else {
                value = Fraction.of(whole)
                val space = if (has(i, ' ')) 1 else 0
                val mixed = at(i + space)?.let { glyphs[it] }
                if (mixed != null) {
                    i += space + 1
                    value = Fraction.of(mixed.first, mixed.second)?.let { value?.adding(it) }
                } else if (space == 1 && digit(i + 1)) {
                    // A mixed number only when what follows is a proper fraction.
                    var j = i + 1
                    while (digit(j)) j += 1
                    if (slash(j)) {
                        i += 1
                        val (n, _) = digits(3) ?: return null
                        i += 1
                        val (d, _) = digits(3) ?: return null
                        if (d > 100 || n < 1 || n >= d) return null
                        value = Fraction.of(n, d)?.let { value?.adding(it) }
                    }
                }
            }
            if (slash(i) || separatorThenDigit(i)) return null
            return value
        }

        /** The dash or "to" between the ends of a range, only when a number follows. */
        private fun rangeSeparator(): Boolean {
            var j = i
            if (has(j, ' ')) j += 1
            if (has(j, '-') || has(j, '–') || has(j, '—')) {
                j += 1
            } else if (j > i && has(j, 't') && has(j + 1, 'o') && has(j + 2, ' ')) {
                j += 2
            } else {
                return false
            }
            if (has(j, ' ')) j += 1
            val c = at(j) ?: return false
            if (!isDigit(c) && c !in glyphs) return false
            i = j
            return true
        }

        /** The word here, letters only, in lower case, and where it ends (past a closing full stop). */
        private fun word(index: Int): Pair<String, Int> {
            var j = index
            while (at(j)?.let(::isLetter) == true) j += 1
            val text = string(chars, index, j).lowercase()
            if (has(j, '.')) j += 1
            return text to j
        }

        /** A unit word here that ends at a space, comma, bracket, slash or the end of the line. */
        fun unit(): Unit? {
            var (text, end) = word(i)
            var found = unitWords[text]
            if ((text == "fl" || text == "fluid") && has(end, ' ')) {
                val (next, nextEnd) = word(end + 1)
                if (next == "oz" || next == "ounce" || next == "ounces") {
                    found = Unit.FLOZ
                    end = nextEnd
                }
            }
            // A capital T is a tablespoon to some, a small one a teaspoon: neither is read.
            if (found == null) return null
            val after = at(end)
            // By code point: `toChar` would read U+10028 as a bracket.
            if (after != null && " ,(/)".none { it.code == after }) return null
            i = end
            return found
        }

        /** "400g" or "14 oz": one weight or volume, the size of a can. */
        private fun packSize(): PackSize? {
            val start = i
            val amount = number()
            if (amount != null) {
                skipSpace()
                val unit = unit()
                if (unit != null && (unit.isMass || unit.isVolume) && amount.num > 0) return PackSize(amount, unit)
            }
            i = start
            return null
        }

        /** "(400g)" at this point, with the space after it. */
        private fun bracketedPack(): PackSize? {
            val start = i
            if (has(i, '(')) {
                i += 1
                val pack = packSize()
                if (pack != null && has(i, ')')) {
                    i += 1
                    skipSpace()
                    return pack
                }
            }
            i = start
            return null
        }

        private fun canUnit(): Boolean {
            val start = i
            if (unit() == Unit.CAN) {
                skipSpace()
                return true
            }
            i = start
            return false
        }

        fun amountAndName(): Read? {
            val low = number() ?: return null
            var high = low
            if (rangeSeparator()) {
                val second = number() ?: return null
                if (second.compare(low) <= 0 || rangeSeparator()) return null
                high = second
            }
            if (low.num <= 0) return null
            var amount = Amount(low, high)
            var unit: Unit? = null
            var pack: PackSize? = null
            val attached = at(i) != null && !has(i, ' ')
            skipSpace()
            var times = false
            if ((has(i, 'x') || has(i, 'X') || has(i, '×')) && (has(i + 1, ' ') || digit(i + 1))) {
                i += 1
                skipSpace()
                times = true
            }
            val beforeSize = i
            val size = bracketedPack() ?: packSize()
            if (size != null) {
                // "2 x 400g tins", "2 (14 oz) cans": anything else with two numbers is unclear.
                skipSpace()
                if (!canUnit()) return null
                unit = Unit.CAN
                pack = size
            } else if (!times) {
                i = beforeSize
                unit = unit()
                if (unit == null) {
                    if (attached) return null // "7up", "2%", "1st", "3-in-1"
                    if (word(i).first in unclear) return null
                } else {
                    if (has(i, '/')) return null // "200g/7oz"
                    skipSpace()
                    val weighed = unit
                    if ((weighed.isMass || weighed.isVolume) && canUnit()) {
                        // "400g tin of tomatoes": one can of that size.
                        val one = Fraction.of(1)
                        if (low != high || one == null) return null
                        pack = PackSize(low, weighed)
                        amount = Amount(one)
                        unit = Unit.CAN
                    } else if (weighed == Unit.CAN) {
                        pack = bracketedPack()
                    }
                }
            } else if (attached && digit(i)) {
                return null
            }
            skipSpace()
            val (name, note) = name(afterUnit = unit != null) ?: return null
            return Read(amount, unit, pack, name, note)
        }

        /** The rest of the line as a name; null when it can't be one ("2 eggs plus 1 yolk", "1 and a half cups"). */
        fun name(afterUnit: Boolean): Pair<String, String?>? {
            skipSpace()
            skip("of")
            val from = minOf(i, chars.size)
            val rest = string(chars, from, chars.size)
            val lower = rest.lowercase()
            if (listOf("plus ", "and ", "or ", "+", "&").any { lower.startsWith(it) }) return null
            // Checked after the notes are out, so "1 cup (240ml) milk" is milk.
            val (name, note) = splitNote(rest)
            if (name.isEmpty() || codePoints(name).none(::isLetter)) return null
            val first = name.codePointAt(0)
            if (isDigit(first)) {
                // Names that start with a number: "00 flour", "70% chocolate", "5 spice".
                val after = name.lowercase().trimStart { it in '0'..'9' }
                val known = name.startsWith("00 ") || listOf("%", " spice", "-spice").any { after.startsWith(it) }
                if (!known) return null
            } else if (!isLetter(first) && "'\"‘“".none { it.code == first }) {
                return null
            }
            if (!afterUnit && (name.lowercase() == "spice" || name.lowercase().startsWith("spice "))) return null
            val words = name.lowercase().split(" ").filter { it.isNotEmpty() }
            words.forEachIndexed { index, word ->
                if (word == "plus" || word == "+") return null
                val next = words.getOrNull(index + 1)?.codePointAt(0)
                if ((word == "and" || word == "or") && next != null && (isDigit(next) || next in glyphs)) return null
            }
            return name to note
        }
    }
}
