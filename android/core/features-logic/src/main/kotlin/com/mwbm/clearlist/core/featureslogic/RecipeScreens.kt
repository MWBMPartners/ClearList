package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.model.Recipe
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.math.BigInteger
import java.text.Normalizer
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/*
 * The logic behind ClearList V2's recipe and meal plan screens (BRIEF §2.7): a port of iOS UtilitiesRecipeScreens.swift.
 * The pasted text's cases are iOS's ClearlistTests/RecipeTextVectors.json.
 */

// Amounts

public object RecipeLineText {
    /** A unit's word, as a list item holds it. */
    public fun word(unit: RecipeMath.Unit): String =
        when (unit) {
            RecipeMath.Unit.L -> "L"
            RecipeMath.Unit.FLOZ -> "fl oz"
            else -> unit.id
        }

    /** "1½ tbsp", "2–3", "2 × 400 g". Null without an amount. A leading "about" where it was rounded. */
    public fun amount(
        amount: RecipeMath.Amount?,
        unit: RecipeMath.Unit?,
        pack: RecipeMath.PackSize? = null,
    ): String? {
        if (amount == null) return null
        val shown = RecipeMath.show(amount, unit)
        var text = if (shown.rounded) "about ${shown.text}" else shown.text
        if (pack != null) text += " × ${RecipeMath.show(RecipeMath.Amount(pack.amount), pack.unit).text} ${word(pack.unit)}"
        if (unit != null) text += " ${word(unit)}"
        return text
    }

    /** [asWritten] is the source's own line, when what is shown isn't it. */
    public data class Line(
        public val text: String,
        public val asWritten: String? = null,
    )

    /**
     * The line for [wanted] servings of a recipe written for [servings]. As written when nothing changes, or when the
     * amount or the servings are unknown: an unclear amount is never turned into a number.
     */
    public fun line(
        ingredient: RecipeDocument.Ingredient,
        servings: Int?,
        wanted: Int?,
    ): Line {
        val asWritten = Line(ingredient.text)
        if (servings == null || wanted == null || servings == wanted || ingredient.amount == null) return asWritten
        val scaled = RecipeMath.scale(ingredient.read, servings.toLong(), wanted.toLong()) ?: return asWritten
        val amount = amount(scaled.amount, scaled.unit, scaled.pack) ?: return asWritten
        var text = "$amount ${ingredient.name}"
        ingredient.note?.let { text += ", $it" }
        if (ingredient.optional) text += " (optional)"
        return Line(text, ingredient.text)
    }

    /** "25 min", "1 h 30". */
    public fun time(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return if (h == 0) {
            "$m min"
        } else if (m == 0) {
            "$h h"
        } else {
            "$h h $m"
        }
    }

    /** What a recipe takes from start to finish, as far as it says. */
    public fun time(document: RecipeDocument): String? {
        val known = listOfNotNull(document.prepMinutes, document.cookMinutes)
        return if (known.isEmpty()) document.cookText ?: document.prepText else time(known.sum())
    }

    /** An ingredient in two columns. */
    public data class Columns(
        public val amount: String?,
        public val words: String,
    )

    /**
     * The source's own words are only parted where its amount ends, never rewritten: an amount written another way
     * stays in the words.
     */
    public fun columns(
        ingredient: RecipeDocument.Ingredient,
        servings: Int?,
        wanted: Int?,
    ): Columns {
        if (line(ingredient, servings, wanted).asWritten != null && servings != null && wanted != null) {
            RecipeMath.scale(ingredient.read, servings.toLong(), wanted.toLong())?.let { scaled ->
                var words = ingredient.name
                ingredient.note?.let { words += ", $it" }
                if (ingredient.optional) words += " (optional)"
                return Columns(amount(scaled.amount, scaled.unit, scaled.pack), words)
            }
        }
        val text = ingredient.text
        val whole = Columns(null, text)
        val amount = amount(ingredient.amount, ingredient.unit, ingredient.pack) ?: return whole
        var at = 0
        for (character in amount) {
            if (character == ' ') continue
            while (at < text.length && text[at] == ' ') at++
            if (at >= text.length || !text[at].equals(character, ignoreCase = true)) return whole
            at++
        }
        // "2 l" is not the start of "2 lemons".
        if (text.getOrNull(at) != ' ') return whole
        return Columns(text.substring(0, at), text.substring(at).trim())
    }
}

/** A recipe's colour, always the same for its name (iOS `RecipeHue`: the same sum and the same list). */
public object RecipeHue {
    private val all =
        listOf("#FF2D55", "#34C759", "#FF9500", "#007AFF", "#AF52DE", "#30B0C7", "#FF3B30", "#5856D6")

    public fun hex(name: String): String {
        var sum = 2_166_136_261u
        for (byte in name.lowercase().toByteArray()) sum = (sum xor byte.toUByte().toUInt()) * 16_777_619u
        return all[(sum % all.size.toUInt()).toInt()]
    }
}

// A list item's quantity

/** What a list item holds for an ingredient: one number and a unit, so a range is bought at its upper end. */
public object MealQuantity {
    public data class Quantity(
        public val quantity: Double,
        public val unit: String,
    )

    public fun item(
        amount: RecipeMath.Amount?,
        unit: RecipeMath.Unit?,
        pack: RecipeMath.PackSize?,
    ): Quantity {
        if (amount == null) return Quantity(1.0, "each")
        // Up to the next hundredth, in whole numbers.
        val den = BigInteger.valueOf(amount.high.den)
        val (whole, rest) = BigInteger.valueOf(amount.high.num).multiply(BigInteger.valueOf(100)).divideAndRemainder(den)
        val value = (if (rest.signum() > 0) whole + BigInteger.ONE else whole).toDouble() / 100
        var word = unit?.let(RecipeLineText::word) ?: "each"
        if (pack != null) {
            word = "× ${RecipeMath.show(RecipeMath.Amount(pack.amount), pack.unit).text} ${RecipeLineText.word(pack.unit)}" +
                (unit?.let { " ${RecipeLineText.word(it)}" } ?: "")
        }
        return Quantity(value, word)
    }

    /**
     * An item as [MealShopping.propose] sees it. One the plan added and nobody has touched says what the plan gave it.
     * Anything else is the person's: its amount is read from its quantity, where "1 each" says nothing.
     */
    public fun shopping(
        id: String,
        name: String,
        quantity: Double,
        word: String,
        done: Boolean,
        record: MealShoppingRecord?,
    ): MealShopping.Item {
        if (record != null) {
            val given = item(record.amount, record.unit, record.pack)
            if (given.quantity == quantity && given.unit == word) {
                return MealShopping.Item(id, name, record.amount, record.unit, record.pack, done = done)
            }
        }
        val unit = RecipeMath.Unit.entries.firstOrNull { RecipeLineText.word(it).equals(word, ignoreCase = true) }
        var amount: RecipeMath.Amount? = null
        if (!(quantity == 1.0 && word == "each") && quantity > 0 && quantity < 1_000_000) {
            amount = RecipeMath.Fraction.of(Math.round(quantity * 100), 100)?.let { RecipeMath.Amount(it) }
        }
        return MealShopping.Item(id, name, amount, unit, userEdited = true, done = done)
    }
}

// Pasted text

/**
 * A recipe read from text a person pasted, or that the device read from a photo or a file. It only fills the editor:
 * nothing is saved until they check it and tap Save. Nothing is sent anywhere.
 */
public data class RecipeTextDraft(
    public val title: String = "",
    public val servings: Int? = null,
    public val ingredients: List<String> = emptyList(),
    public val steps: List<String> = emptyList(),
) {
    public companion object {
        private val ingredientHeadings = setOf("ingredients", "you will need", "you'll need")
        private val stepHeadings = setOf("method", "instructions", "directions", "steps", "preparation")
        private val bullets = listOf("- ", "* ", "• ", "· ")

        private enum class Section { UNKNOWN, INGREDIENTS, STEPS }

        public fun read(text: String): RecipeTextDraft {
            var title = ""
            var servings: Int? = null
            val ingredients = mutableListOf<String>()
            val steps = mutableListOf<String>()
            var section = Section.UNKNOWN
            for (raw in text.split(*newlines)) {
                var line = SwiftText.trimmedOfSpaces(raw)
                if (line.isEmpty()) continue
                val heading = SwiftText.lowercased(line).trim { it == ':' || it == '#' || it == ' ' }
                if (heading in ingredientHeadings) {
                    section = Section.INGREDIENTS
                    continue
                }
                if (heading in stepHeadings) {
                    section = Section.STEPS
                    continue
                }
                // A servings line is never an ingredient or a step, even when its number isn't one ("Serves 4-6").
                if (isServings(line)) {
                    servings = RecipeReading.servings(listOf(line.dropWhile { !isNumber(it) }))
                    continue
                }
                for (bullet in bullets) line = line.removePrefix(bullet)
                if (title.isEmpty() && section == Section.UNKNOWN) {
                    title = RecipeDocument.prefix(line.trim { it == '#' || it == ' ' }, RecipeDocument.MAX_TITLE)
                    continue
                }
                val numbered = unnumbered(line)
                when (section) {
                    Section.INGREDIENTS -> ingredients += line
                    Section.STEPS -> steps += numbered ?: line
                    // Without headings: a short line starting with an amount is an ingredient, the rest are steps.
                    Section.UNKNOWN ->
                        if (numbered == null && line.codePointCount(0, line.length) <= 80 && RecipeMath.parse(line).amount != null) {
                            ingredients += line
                        } else {
                            steps += numbered ?: line
                        }
                }
            }
            return RecipeTextDraft(
                title,
                servings,
                ingredients.take(RecipeDocument.MAX_INGREDIENTS).map { RecipeDocument.prefix(it, RecipeDocument.MAX_INGREDIENT_LINE) },
                steps.take(RecipeDocument.MAX_STEPS).map { RecipeDocument.prefix(it, RecipeDocument.MAX_STEP_TEXT) },
            )
        }

        private val newlines = arrayOf("\r\n", "\n", "\r", "\u000B", "\u000C", "\u0085", "\u2028", "\u2029")

        private fun isNumber(char: Char): Boolean =
            when (Character.getType(char).toByte()) {
                Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
                else -> false
            }

        /** "Serves 4", "Servings: 4". */
        private fun isServings(line: String): Boolean {
            val lower = SwiftText.lowercased(line)
            return line.codePointCount(0, line.length) <= 30 &&
                listOf("serves", "servings", "makes").any { lower.startsWith(it) } &&
                line.any(::isNumber)
        }

        /** "2. Stir" → "Stir". Null when the line isn't numbered. */
        private fun unnumbered(line: String): String? {
            val digits = line.takeWhile(::isNumber)
            if (digits.isEmpty() || digits.length > 3) return null
            val rest = line.drop(digits.length)
            return if (rest.startsWith(". ") || rest.startsWith(") ")) rest.drop(2) else null
        }
    }
}

// The editor's fields

/** Why the editor can't save. */
public enum class RecipeFormProblem { TITLE, SERVINGS, TIMES }

public data class RecipeForm(
    public val title: String = "",
    public val servings: String = "",
    public val prepMinutes: String = "",
    public val cookMinutes: String = "",
    public val ingredients: List<Line> = emptyList(),
    public val steps: List<Step> = emptyList(),
    /** The person's own dietary and allergen notes, one a line. The source's stay as they are. */
    public val dietary: String = "",
    /** Comma separated. Kept on the person's own recipe, never shared. */
    public val tags: String = "",
    public val notes: String = "",
) {
    /** [key] tells the screen's rows apart; [documentId] is the document's id for a line that was there already. */
    public data class Line(
        public val text: String = "",
        public val documentId: String? = null,
        public val key: String = UUID.randomUUID().toString(),
    )

    public data class Step(
        public val text: String = "",
        public val minutes: String = "",
        public val handsOn: Boolean? = null,
        /** Comma separated. */
        public val equipment: String = "",
        public val documentId: String? = null,
        public val key: String = UUID.randomUUID().toString(),
        /** The keys of the rows above that this one starts after ([StepOrder]). Null: it follows the one above. */
        public val after: List<String>? = null,
    )

    /** The steps as [StepOrder] sees them. */
    public val stepRows: List<StepOrder.Row>
        get() = steps.map { StepOrder.Row(it.key, it.after) }

    /** The steps in the order of [rows], with what each starts after. A row not there is removed. */
    public fun withSteps(rows: List<StepOrder.Row>): RecipeForm {
        val held = steps.associateBy { it.key }
        return copy(steps = rows.mapNotNull { row -> held[row.id]?.copy(after = row.after) })
    }

    /** Why it can't be saved, or null. */
    public val problem: RecipeFormProblem?
        get() {
            if (SwiftText.trimmed(title).isEmpty()) return RecipeFormProblem.TITLE
            val count = number(servings)
            if (count != null && count !in 1..RecipeMath.MAX_SERVINGS.toInt()) return RecipeFormProblem.SERVINGS
            val times = listOf(prepMinutes, cookMinutes) + steps.map { it.minutes }
            if (times.mapNotNull(::number).any { it !in 1..CookPlan.MAX_MINUTES }) return RecipeFormProblem.TIMES
            return null
        }

    /**
     * [base] with these fields. A line whose words are unchanged keeps everything that was read or added to it. Null when
     * something is wrong or too long.
     */
    public fun document(base: RecipeDocument): RecipeDocument? {
        if (problem != null || base.isReadOnly) return null
        val count = number(servings)
        var doc = base.copy(title = SwiftText.trimmed(title))
        if (count != base.servings) doc = doc.copy(servings = count, servingsText = null)
        val timed = doc.applying(RecipeDocument.Edit.Times(number(prepMinutes), number(cookMinutes)))
        doc = (timed as? RecipeDocument.EditResult.Done)?.document ?: return null
        var seq = doc.seq
        val old = base.ingredients.associateBy { it.id }.toMutableMap()
        val lines =
            ingredients.filter { SwiftText.trimmed(it.text).isNotEmpty() }.map { line ->
                val text = SwiftText.trimmed(line.text)
                val was = line.documentId?.let { old.remove(it) }
                when {
                    was == null -> RecipeDocument.Ingredient.reading(text, "i${++seq}")
                    was.text == text -> was
                    else -> RecipeDocument.Ingredient.reading(text, was.id, was.section).copy(extra = was.extra)
                }
            }
        val oldSteps = base.steps.associateBy { it.id }.toMutableMap()
        // A step left empty is dropped as a removed one is.
        var filled = this
        while (true) {
            val empty = filled.steps.indexOfFirst { SwiftText.trimmed(it.text).isEmpty() }
            if (empty < 0) break
            filled = filled.withSteps(StepOrder.removing(filled.stepRows, empty))
        }
        val ids = HashMap<String, String>()
        val written =
            filled.steps.map { step ->
                val was = step.documentId?.let { oldSteps.remove(it) } ?: RecipeDocument.Step("s${++seq}", "")
                ids[step.key] = was.id
                was.copy(
                    text = SwiftText.trimmed(step.text),
                    minutes = number(step.minutes),
                    handsOn = step.handsOn,
                    equipment = words(step.equipment),
                    after = step.after?.mapNotNull { ids[it] },
                )
            }
        // A step can only wait for one written before it. The editor keeps that so; nothing else is let through.
        val earlier = mutableSetOf<String>()
        val ordered =
            written.map { step ->
                val after = step.after?.filter { it in earlier }
                earlier += step.id
                step.copy(after = after)
            }
        val mine = dietary.lines().map(SwiftText::trimmed).filter { it.isNotEmpty() }
        val kept = base.dietary.filter { !it.fromSource }.map { it.text }
        val notes =
            if (mine == kept) {
                doc.dietary
            } else {
                base.dietary.filter { it.fromSource } + mine.map { RecipeDocument.DietaryNote(it, false) }
            }
        return doc.copy(ingredients = lines, steps = ordered, seq = seq, dietary = notes).takeIf { it.encoded() != null }
    }

    public companion object {
        public fun of(
            document: RecipeDocument,
            tags: List<String> = emptyList(),
            notes: String = "",
        ): RecipeForm {
            val rows =
                document.steps.map {
                    Step(it.text, it.minutes?.toString().orEmpty(), it.handsOn, it.equipment.joinToString(", "), it.id)
                }
            val keys = rows.associate { it.documentId to it.key }
            val steps =
                rows.mapIndexed { i, row -> row.copy(after = document.steps[i].after?.mapNotNull { keys[it] }) }
            return RecipeForm(
                title = document.title,
                servings = document.servings?.toString().orEmpty(),
                prepMinutes = document.prepMinutes?.toString().orEmpty(),
                cookMinutes = document.cookMinutes?.toString().orEmpty(),
                ingredients = document.ingredients.map { Line(it.text, it.id) },
                steps = steps,
                dietary = document.dietary.filter { !it.fromSource }.joinToString("\n") { it.text },
                tags = tags.joinToString(", "),
                notes = notes,
            )
        }

        public fun of(draft: RecipeTextDraft): RecipeForm =
            RecipeForm(
                title = draft.title,
                servings = draft.servings?.toString().orEmpty(),
                ingredients = draft.ingredients.map { Line(it) },
                steps = draft.steps.map { Step(it) },
            )

        /** Comma separated words, each once. */
        public fun words(text: String): List<String> =
            text
                .split(",")
                .map(SwiftText::trimmed)
                .filter { it.isNotEmpty() }
                .distinctBy(SwiftText::lowercased)

        /** Null for nothing typed; -1 for what isn't a whole number. */
        private fun number(text: String): Int? {
            val trimmed = SwiftText.trimmed(text)
            return if (trimmed.isEmpty()) null else trimmed.toIntOrNull() ?: -1
        }
    }
}

// Search

public object RecipeSearch {
    /** Every word typed is somewhere in the title, an ingredient or a tag (a cuisine and a category are tags). */
    public fun matches(
        query: String,
        title: String,
        ingredients: List<String>,
        tags: List<String>,
    ): Boolean {
        val haystack = folded((listOf(title) + ingredients + tags).joinToString("\n"))
        return query.split(' ', '\t', '\n', '\u00A0').filter { it.isNotEmpty() }.all { folded(it) in haystack }
    }

    /** Without case and accents. */
    private fun folded(text: String): String =
        SwiftText.lowercased(
            Normalizer.normalize(text, Normalizer.Form.NFD).filter { Character.getType(it).toByte() != Character.NON_SPACING_MARK },
        )
}

// The week

public object MealWeek {
    /** "2026-12-26". */
    public fun day(date: LocalDate): String = date.toString()

    public fun date(day: String): LocalDate? = runCatching { LocalDate.parse(day) }.getOrNull()

    /** The seven days of the week holding [date], starting on [firstDay]. */
    public fun days(
        date: LocalDate,
        firstDay: DayOfWeek,
    ): List<String> {
        val back = (date.dayOfWeek.value - firstDay.value + 7) % 7
        val first = date.minusDays(back.toLong())
        return (0L until 7L).map { day(first.plusDays(it)) }
    }
}

// Link ids

/** A plan's link ids change when a personal plan is shared: its meals and shopping items must follow (§16.1). */
public object MealLinks {
    /** The meal's text with its link moved, or null when nothing in it changes. */
    public fun movedMeal(
        text: String?,
        ids: Map<UUID, UUID>,
    ): String? {
        val meal = text?.let(PlannedMeal::decode) ?: return null
        val new = moved(meal.link, ids) ?: return null
        return meal.changed(link = new).encoded()
    }

    public fun movedShopping(
        text: String?,
        ids: Map<UUID, UUID>,
    ): String? {
        val record = text?.let(MealShoppingRecord::decode) ?: return null
        val new = moved(record.link, ids) ?: return null
        return record.changed(link = new).encoded()
    }

    private fun moved(
        link: String?,
        ids: Map<UUID, UUID>,
    ): String? {
        val old = link?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: return null
        return ids[old]?.takeIf { it != old }?.toString()
    }
}

// A recipe as V2 reads and writes it (iOS ServicesRecipeLibrary.swift)

private val tagList = ListSerializer(String.serializer())

/** The structured recipe: the stored one, else what V1's fields say. Null when those are too big to hold. */
public val Recipe.document: RecipeDocument?
    get() =
        documentJson?.let(RecipeDocument::decode)
            ?: RecipeDocument.from(
                RecipeDocument.Plain(name, sourceUrl, imageUrl, servings, prepTime, cookTime, ingredients, instructions),
            )

public val Recipe.tags: List<String>
    get() = tagsJson?.let { runCatching { Json.decodeFromString(tagList, it) }.getOrNull() } ?: emptyList()

public fun Recipe.withTags(tags: List<String>): Recipe = copy(tagsJson = if (tags.isEmpty()) null else Json.encodeToString(tagList, tags))

/** The ingredient lines a search looks through. */
public val Recipe.ingredientLines: List<String> get() = document?.ingredients?.map { it.text } ?: ingredients

/** The document saved, with V1's fields beside it for anything that still reads them. Null when it is out of bounds. */
public fun Recipe.applying(
    document: RecipeDocument,
    now: Instant,
): Recipe? {
    val text = document.encoded() ?: return null
    val plain = document.plain
    return copy(
        name = plain.title,
        sourceUrl = plain.sourceUrl,
        imageUrl = plain.imageUrl,
        servings = plain.servings,
        prepTime = plain.prepTime,
        cookTime = plain.cookTime,
        ingredients = plain.ingredients,
        instructions = plain.instructions,
        documentJson = text,
        updatedAt = now,
    )
}
