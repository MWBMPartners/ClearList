package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.RecipeJson.Companion.int
import com.mwbm.clearlist.core.featureslogic.RecipeJson.Companion.obj
import com.mwbm.clearlist.core.featureslogic.RecipeJson.Companion.string

/**
 * ClearList V2 Phase 6 (docs/clearlist-v2/BRIEF.md §2.7): the structured recipe, stored as one JSON value beside V1's
 * fields, which V1 goes on reading. An ingredient keeps the line as written and what [RecipeMath] read from it; a step
 * keeps its text. Fields a later version adds survive being saved here; a later major version opens read-only. Dietary and
 * allergen notes are only what the source or the person said: nothing here works them out, and there is no "free from". A
 * port of iOS `RecipeDocument` (UtilitiesRecipeDocument.swift); the shared vectors are iOS's
 * ClearlistTests/RecipeDocumentVectors.json (RecipeDocumentVectorsTest).
 */
public data class RecipeDocument(
    public val version: Long = CURRENT_VERSION,
    public val title: String = "",
    public val servings: Int? = null,
    /** The source's own words. */
    public val servingsText: String? = null,
    public val prepMinutes: Int? = null,
    public val prepText: String? = null,
    public val cookMinutes: Int? = null,
    public val cookText: String? = null,
    public val imageUrl: String? = null,
    public val ingredients: List<Ingredient> = emptyList(),
    public val steps: List<Step> = emptyList(),
    public val source: Source = Source(),
    public val dietary: List<DietaryNote> = emptyList(),
    /** The last number given to an ingredient or step, so an id is never used twice. */
    public val seq: Int = 0,
    public val extra: Map<String, RecipeJson> = emptyMap(),
    /** A later version's text, kept to be written back as it was. */
    val original: String? = null,
) {
    public data class Ingredient(
        public val id: String,
        /** The line as the source or the person wrote it. */
        public val text: String,
        public val name: String,
        public val amount: RecipeMath.Amount? = null,
        public val unit: RecipeMath.Unit? = null,
        public val pack: RecipeMath.PackSize? = null,
        public val optional: Boolean = false,
        public val section: String? = null,
        public val note: String? = null,
        public val extra: Map<String, RecipeJson> = emptyMap(),
    ) {
        /** For [RecipeMath]'s scaling and combining: what was read when the line was saved. */
        public val read: RecipeMath.Ingredient
            get() = RecipeMath.Ingredient(text, amount, unit, name, note, optional, pack)

        public companion object {
            public fun reading(
                line: String,
                id: String,
                section: String? = null,
            ): Ingredient {
                val r = RecipeMath.parse(line)
                return Ingredient(
                    id = id,
                    text = line,
                    name = prefix(r.name, MAX_INGREDIENT_LINE),
                    amount = r.amount,
                    unit = r.unit,
                    pack = r.pack,
                    optional = r.optional,
                    section = section,
                    note = r.note?.let { prefix(it, MAX_NOTE) },
                )
            }
        }
    }

    public data class Step(
        public val id: String,
        public val text: String,
        public val section: String? = null,
        /**
         * Stated by the source as a field, or confirmed by the person. A time found in the text is only ever offered
         * ([RecipeReading.durations]).
         */
        public val minutes: Int? = null,
        /** False: waiting (baking, resting). Null: nobody has said. */
        public val handsOn: Boolean? = null,
        /** Steps written earlier that this one waits for. Null: nobody has said, so it follows the one before it. */
        public val after: List<String>? = null,
        public val equipment: List<String> = emptyList(),
        public val extra: Map<String, RecipeJson> = emptyMap(),
    )

    public data class Source(
        public val url: String? = null,
        public val site: String? = null,
        public val author: String? = null,
        public val publisher: String? = null,
        /** Typed in by a person, not read from somewhere. */
        public val typed: Boolean = true,
        public val extra: Map<String, RecipeJson> = emptyMap(),
    )

    public data class DietaryNote(
        public val text: String,
        /** False: the person said it. */
        public val fromSource: Boolean,
        public val extra: Map<String, RecipeJson> = emptyMap(),
    )

    public val isReadOnly: Boolean get() = version > CURRENT_VERSION

    /** What a step waits for: what it says, else the step written before it. */
    public fun waits(index: Int): List<String> = steps[index].after ?: if (index == 0) emptyList() else listOf(steps[index - 1].id)

    /** Every step waits only for steps written before it, so nothing can wait in a circle. */
    val dependenciesValid: Boolean
        get() {
            val seen = mutableSetOf<String>()
            for (step in steps) {
                if (step.after.orEmpty().any { it !in seen }) return false
                seen.add(step.id)
            }
            return true
        }

    /** Everything within its bounds. A document that isn't is never saved. */
    val isWithinBounds: Boolean
        get() {
            fun minutes(m: Int?): Boolean = m == null || m in 1..CookPlan.MAX_MINUTES
            val top =
                fits(title, MAX_TITLE) &&
                    listOf(servingsText, prepText, cookText, source.site, source.author, source.publisher).all { fits(it, MAX_WORDS) } &&
                    fits(imageUrl, MAX_URL) &&
                    fits(source.url, MAX_URL) &&
                    (servings == null || servings in 1..RecipeMath.MAX_SERVINGS.toInt()) &&
                    minutes(prepMinutes) &&
                    minutes(cookMinutes) &&
                    seq in 0..MAX_SEQ &&
                    ingredients.size <= MAX_INGREDIENTS &&
                    steps.size <= MAX_STEPS &&
                    dietary.size <= MAX_DIETARY &&
                    dietary.all { fits(it.text, MAX_DIETARY_TEXT) }
            if (!top) return false
            val ids = mutableSetOf<String>()

            fun unique(id: String): Boolean = id.isNotEmpty() && fits(id, MAX_ID) && ids.add(id)
            for (i in ingredients) {
                val ok =
                    unique(i.id) &&
                        fits(i.text, MAX_INGREDIENT_LINE) &&
                        fits(i.name, MAX_INGREDIENT_LINE) &&
                        fits(i.section, MAX_WORDS) &&
                        fits(i.note, MAX_NOTE)
                if (!ok) return false
            }
            for (s in steps) {
                val ok =
                    unique(s.id) &&
                        fits(s.text, MAX_STEP_TEXT) &&
                        fits(s.section, MAX_WORDS) &&
                        minutes(s.minutes) &&
                        (s.after?.size ?: 0) <= MAX_STEPS &&
                        s.equipment.size <= MAX_EQUIPMENT &&
                        s.equipment.all { it.isNotEmpty() && fits(it, MAX_EQUIPMENT_NAME) }
                if (!ok) return false
            }
            return dependenciesValid
        }

    // Writing

    public val json: RecipeJson.Obj
        get() {
            fun merged(
                extra: Map<String, RecipeJson>,
                known: RecipeJson.Obj,
            ) = RecipeJson.Obj(extra + known.members)

            fun strings(values: List<String>) = RecipeJson.Arr(values.map { RecipeJson.Str(it) })
            val ingredientValues =
                ingredients.map { i ->
                    merged(
                        i.extra,
                        obj(
                            "id" to string(i.id),
                            "text" to string(i.text),
                            "name" to string(i.name),
                            "amount" to string(i.amount?.text),
                            "unit" to string(i.unit?.id),
                            "pack" to i.pack?.let { obj("amount" to string(it.amount.text), "unit" to string(it.unit.id)) },
                            "optional" to if (i.optional) RecipeJson.Bool(true) else null,
                            "section" to string(i.section),
                            "note" to string(i.note),
                        ),
                    )
                }
            val stepValues =
                steps.map { s ->
                    merged(
                        s.extra,
                        obj(
                            "id" to string(s.id),
                            "text" to string(s.text),
                            "section" to string(s.section),
                            "minutes" to s.minutes?.let(::int),
                            "handsOn" to s.handsOn?.let { RecipeJson.Bool(it) },
                            "after" to s.after?.let(::strings),
                            "equipment" to s.equipment.takeIf { it.isNotEmpty() }?.let(::strings),
                        ),
                    )
                }
            val sourceValue =
                merged(
                    source.extra,
                    obj(
                        "kind" to string(if (source.typed) "typed" else "imported"),
                        "url" to string(source.url),
                        "site" to string(source.site),
                        "author" to string(source.author),
                        "publisher" to string(source.publisher),
                    ),
                )
            val dietaryValues =
                dietary.map {
                    merged(
                        it.extra,
                        obj("text" to string(it.text), "from" to string(if (it.fromSource) "source" else "person")),
                    )
                }
            return merged(
                extra,
                obj(
                    "version" to RecipeJson.Num(version.toString()),
                    "seq" to int(seq),
                    "title" to string(title),
                    "servings" to servings?.let(::int),
                    "servingsText" to string(servingsText),
                    "prepMinutes" to prepMinutes?.let(::int),
                    "prepText" to string(prepText),
                    "cookMinutes" to cookMinutes?.let(::int),
                    "cookText" to string(cookText),
                    "imageURL" to string(imageUrl),
                    "ingredients" to RecipeJson.Arr(ingredientValues),
                    "steps" to RecipeJson.Arr(stepValues),
                    "source" to sourceValue,
                    "dietary" to dietaryValues.takeIf { it.isNotEmpty() }?.let { RecipeJson.Arr(it) },
                ),
            )
        }

    /** The value to store; the same bytes on both platforms. Null when something is out of bounds. */
    public fun encoded(): String? {
        if (original != null) return original
        if (!isWithinBounds) return null
        return json.text.takeIf { it.toByteArray(Charsets.UTF_8).size <= MAX_BYTES }
    }

    // V1

    /** V1's `Recipe` fields: everything as plain text. */
    public data class Plain(
        public val title: String,
        public val sourceUrl: String? = null,
        public val imageUrl: String? = null,
        public val servings: String? = null,
        public val prepTime: String? = null,
        public val cookTime: String? = null,
        public val ingredients: List<String> = emptyList(),
        public val instructions: List<String> = emptyList(),
    )

    /** What V1 is given to read: the same lines, in order. Sections aren't written into them. */
    val plain: Plain
        get() =
            Plain(
                title = title,
                sourceUrl = source.url,
                imageUrl = imageUrl,
                servings = servingsText ?: servings?.toString(),
                prepTime = prepText ?: prepMinutes?.let(RecipeReading::timeText),
                cookTime = cookText ?: cookMinutes?.let(RecipeReading::timeText),
                ingredients = ingredients.map { it.text },
                instructions = steps.map { it.text },
            )

    // Editing

    /** What the manual-entry screen sets on a step. */
    public data class StepDraft(
        public val text: String,
        public val section: String? = null,
        public val minutes: Int? = null,
        public val handsOn: Boolean? = null,
        public val after: List<String>? = null,
        public val equipment: List<String> = emptyList(),
    )

    public sealed interface Edit {
        public data class Title(
            public val title: String,
        ) : Edit

        /** The number and the words replace what was there. */
        public data class Servings(
            public val servings: Int?,
            public val text: String? = null,
        ) : Edit

        public data class Times(
            public val prep: Int?,
            public val cook: Int?,
        ) : Edit

        /** The person's own notes; the source's stay. */
        public data class Dietary(
            public val notes: List<String>,
        ) : Edit

        /** [at] null, or past the end: last. */
        public data class AddIngredient(
            public val line: String,
            public val section: String? = null,
            public val at: Int? = null,
        ) : Edit

        /** The line is read again; [optional] and [note] null take what it says. */
        public data class SetIngredient(
            public val id: String,
            public val line: String,
            public val section: String? = null,
            public val optional: Boolean? = null,
            public val note: String? = null,
        ) : Edit

        public data class MoveIngredient(
            public val id: String,
            public val to: Int,
        ) : Edit

        public data class RemoveIngredient(
            public val id: String,
        ) : Edit

        public data class AddStep(
            public val step: StepDraft,
            public val at: Int? = null,
        ) : Edit

        public data class SetStep(
            public val id: String,
            public val step: StepDraft,
        ) : Edit

        public data class MoveStep(
            public val id: String,
            public val to: Int,
        ) : Edit

        /** What waited for it then waits for what it waited for. */
        public data class RemoveStep(
            public val id: String,
        ) : Edit
    }

    public enum class EditError(
        public val id: String,
    ) {
        READ_ONLY("readOnly"),
        UNKNOWN_ID("unknownID"),

        /** Too long, too many or out of range. */
        OUT_OF_BOUNDS("outOfBounds"),

        /** A step would wait for one that isn't written before it. */
        BAD_DEPENDENCY("badDependency"),
    }

    public sealed interface EditResult {
        public data class Done(
            public val document: RecipeDocument,
        ) : EditResult

        public data class Refused(
            public val error: EditError,
        ) : EditResult
    }

    public fun applying(edit: Edit): EditResult {
        if (isReadOnly) return EditResult.Refused(EditError.READ_ONLY)
        val doc = edited(edit) ?: return EditResult.Refused(EditError.UNKNOWN_ID)
        if (!doc.dependenciesValid) return EditResult.Refused(EditError.BAD_DEPENDENCY)
        return if (doc.encoded() == null) EditResult.Refused(EditError.OUT_OF_BOUNDS) else EditResult.Done(doc)
    }

    /** Null when the id it names isn't there. */
    private fun edited(edit: Edit): RecipeDocument? {
        fun <T> List<T>.inserting(
            item: T,
            at: Int?,
        ): List<T> = toMutableList().apply { add((at ?: size).coerceIn(0, size), item) }

        fun <T> List<T>.moving(
            from: Int,
            to: Int,
        ): List<T> = (this - this[from]).inserting(this[from], to)

        fun ingredient(id: String) = ingredients.indexOfFirst { it.id == id }.takeIf { it >= 0 }

        fun step(id: String) = steps.indexOfFirst { it.id == id }.takeIf { it >= 0 }

        fun make(
            draft: StepDraft,
            id: String,
            extra: Map<String, RecipeJson>,
        ) = Step(id, draft.text, draft.section, draft.minutes, draft.handsOn, draft.after, draft.equipment, extra)
        return when (edit) {
            is Edit.Title -> copy(title = edit.title)
            is Edit.Servings -> copy(servings = edit.servings, servingsText = edit.text)
            // The source's words stay only beside the number they were read as.
            is Edit.Times ->
                copy(
                    prepMinutes = edit.prep,
                    prepText = if (edit.prep == prepMinutes) prepText else null,
                    cookMinutes = edit.cook,
                    cookText = if (edit.cook == cookMinutes) cookText else null,
                )
            is Edit.Dietary -> copy(dietary = dietary.filter { it.fromSource } + edit.notes.map { DietaryNote(it, false) })
            is Edit.AddIngredient -> {
                val new = Ingredient.reading(edit.line, "i${seq + 1}", edit.section)
                copy(seq = seq + 1, ingredients = ingredients.inserting(new, edit.at))
            }
            is Edit.SetIngredient -> {
                val i = ingredient(edit.id) ?: return null
                val read = Ingredient.reading(edit.line, edit.id, edit.section)
                val new =
                    read.copy(optional = edit.optional ?: read.optional, note = edit.note ?: read.note, extra = ingredients[i].extra)
                copy(ingredients = ingredients.toMutableList().also { it[i] = new })
            }
            is Edit.MoveIngredient -> {
                val i = ingredient(edit.id) ?: return null
                copy(ingredients = ingredients.moving(i, edit.to))
            }
            is Edit.RemoveIngredient -> {
                val i = ingredient(edit.id) ?: return null
                copy(ingredients = ingredients.filterIndexed { j, _ -> j != i })
            }
            is Edit.AddStep -> copy(seq = seq + 1, steps = steps.inserting(make(edit.step, "s${seq + 1}", emptyMap()), edit.at))
            is Edit.SetStep -> {
                val i = step(edit.id) ?: return null
                copy(steps = steps.toMutableList().also { it[i] = make(edit.step, edit.id, steps[i].extra) })
            }
            is Edit.MoveStep -> {
                val i = step(edit.id) ?: return null
                copy(steps = steps.moving(i, edit.to))
            }
            is Edit.RemoveStep -> {
                val i = step(edit.id) ?: return null
                val inherited = waits(i)
                copy(
                    steps =
                        steps.filterIndexed { j, _ -> j != i }.map { s ->
                            val after = s.after
                            if (after == null || edit.id !in after) {
                                s
                            } else {
                                s.copy(after = after.flatMap { if (it == edit.id) inherited else listOf(it) }.distinct())
                            }
                        },
                )
            }
        }
    }

    public companion object {
        public const val CURRENT_VERSION: Long = 1
        public const val MAX_BYTES: Int = 1_000_000
        public const val MAX_INGREDIENTS: Int = 500
        public const val MAX_STEPS: Int = 300
        public const val MAX_TITLE: Int = 300
        public const val MAX_INGREDIENT_LINE: Int = 2000
        public const val MAX_STEP_TEXT: Int = 10_000

        /** Servings, section, author, publisher and other one-line words. */
        public const val MAX_WORDS: Int = 200
        public const val MAX_NOTE: Int = 1000
        public const val MAX_URL: Int = 2000
        public const val MAX_EQUIPMENT: Int = 10
        public const val MAX_EQUIPMENT_NAME: Int = 40
        public const val MAX_DIETARY: Int = 30
        public const val MAX_DIETARY_TEXT: Int = 500
        public const val MAX_ID: Int = 40
        private const val MAX_SEQ = 1_000_000

        internal fun prefix(
            text: String,
            max: Int,
        ): String = if (text.codePointCount(0, text.length) <= max) text else text.substring(0, text.offsetByCodePoints(0, max))

        internal fun fits(
            text: String?,
            max: Int,
        ): Boolean = text == null || text.codePointCount(0, text.length) <= max

        /** Every line kept as it is. Null when something is too long or too many to hold: V1's fields are then all there is. */
        public fun from(plain: Plain): RecipeDocument? {
            val tooMuch =
                plain.ingredients.size > MAX_INGREDIENTS ||
                    plain.instructions.size > MAX_STEPS ||
                    plain.ingredients.any { !fits(it, MAX_INGREDIENT_LINE) }
            if (tooMuch) return null
            val count = plain.ingredients.size
            val doc =
                RecipeDocument(
                    title = plain.title,
                    source =
                        Source(
                            url = plain.sourceUrl,
                            site = plain.sourceUrl?.let(RecipeReading::host),
                            typed = plain.sourceUrl == null,
                        ),
                    imageUrl = plain.imageUrl,
                    servingsText = plain.servings,
                    servings = plain.servings?.let { RecipeReading.servings(listOf(it)) },
                    prepText = plain.prepTime,
                    prepMinutes = plain.prepTime?.let(RecipeReading::wholeMinutes),
                    cookText = plain.cookTime,
                    cookMinutes = plain.cookTime?.let(RecipeReading::wholeMinutes),
                    ingredients = plain.ingredients.mapIndexed { i, line -> Ingredient.reading(line, "i${i + 1}") },
                    steps = plain.instructions.mapIndexed { i, line -> Step("s${count + i + 1}", line) },
                    seq = count + plain.instructions.size,
                )
            return doc.takeIf { it.encoded() != null }
        }

        // Reading

        /**
         * Null for what isn't a recipe document. A version this build knows must be wholly within bounds, so nothing is
         * quietly cut; a later one opens with what can be read, and is written back untouched.
         */
        public fun decode(text: String): RecipeDocument? {
            val root = RecipeJson.parse(text, MAX_BYTES) as? RecipeJson.Obj ?: return null
            val version = root["version"]?.longValue ?: return null
            if (version < 1) return null
            val reader = Fields(root.members)
            reader.take("version")
            val title = reader.string("title", MAX_TITLE) ?: ""
            val servings = reader.int("servings", 1..RecipeMath.MAX_SERVINGS.toInt())
            val servingsText = reader.string("servingsText", MAX_WORDS)
            val prepMinutes = reader.int("prepMinutes", 1..CookPlan.MAX_MINUTES)
            val prepText = reader.string("prepText", MAX_WORDS)
            val cookMinutes = reader.int("cookMinutes", 1..CookPlan.MAX_MINUTES)
            val cookText = reader.string("cookText", MAX_WORDS)
            val imageUrl = reader.string("imageURL", MAX_URL)
            val seq = reader.int("seq", 0..MAX_SEQ) ?: 0
            val ingredients = reader.objects("ingredients", MAX_INGREDIENTS, ::ingredient)
            val steps = reader.objects("steps", MAX_STEPS, ::step)
            var source = Source()
            reader.take("source")?.let { value ->
                if (value !is RecipeJson.Obj) {
                    reader.fail()
                } else {
                    val f = Fields(value.members)
                    val kind = f.string("kind", MAX_WORDS)
                    if (kind != null && kind != "typed" && kind != "imported") f.fail()
                    source =
                        Source(
                            typed = kind != "imported",
                            url = f.string("url", MAX_URL),
                            site = f.string("site", MAX_WORDS),
                            author = f.string("author", MAX_WORDS),
                            publisher = f.string("publisher", MAX_WORDS),
                        ).copy(extra = f.rest)
                    if (f.failed) reader.fail()
                }
            }
            val dietary =
                reader.objects("dietary", MAX_DIETARY) { f ->
                    val words = f.string("text", MAX_DIETARY_TEXT) ?: return@objects null
                    // Who said it is never guessed.
                    val from = f.string("from", MAX_WORDS)
                    if (from != "source" && from != "person") f.fail()
                    DietaryNote(words, from == "source", f.rest)
                }
            val doc =
                RecipeDocument(
                    version,
                    title,
                    servings,
                    servingsText,
                    prepMinutes,
                    prepText,
                    cookMinutes,
                    cookText,
                    imageUrl,
                    ingredients,
                    steps,
                    source,
                    dietary,
                    seq,
                    reader.rest,
                )
            if (doc.isReadOnly) return doc.copy(original = text)
            return doc.takeIf { !reader.failed && it.isWithinBounds }
        }

        private fun ingredient(f: Fields): Ingredient? {
            val id = f.string("id", MAX_ID) ?: return null
            val text = f.string("text", MAX_INGREDIENT_LINE) ?: return null
            val name = f.string("name", MAX_INGREDIENT_LINE) ?: ""
            val amount = f.string("amount", MAX_WORDS)?.let { f.check(amount(it)) }
            val unit = f.string("unit", MAX_WORDS)?.let { f.check(unit(it)) }
            // A pack is exactly these two: a new field in it needs a new version.
            val pack =
                f.take("pack")?.let { value ->
                    val fields = value as? RecipeJson.Obj
                    val a = fields?.get("amount")?.stringValue?.let(::fraction)
                    val u = fields?.get("unit")?.stringValue?.let(::unit)
                    f.check(if (a != null && u != null) RecipeMath.PackSize(a, u) else null)
                }
            val optional = f.bool("optional") ?: false
            val section = f.string("section", MAX_WORDS)
            val note = f.string("note", MAX_NOTE)
            return Ingredient(id, text, name, amount, unit, pack, optional, section, note, f.rest)
        }

        private fun step(f: Fields): Step? {
            val id = f.string("id", MAX_ID) ?: return null
            val text = f.string("text", MAX_STEP_TEXT) ?: return null
            val section = f.string("section", MAX_WORDS)
            val minutes = f.int("minutes", 1..CookPlan.MAX_MINUTES)
            val handsOn = f.bool("handsOn")
            val after = f.strings("after", MAX_STEPS, MAX_ID)
            val equipment = f.strings("equipment", MAX_EQUIPMENT, MAX_EQUIPMENT_NAME).orEmpty()
            return Step(id, text, section, minutes, handsOn, after, equipment, f.rest)
        }

        private fun unit(id: String): RecipeMath.Unit? = RecipeMath.Unit.entries.firstOrNull { it.id == id }

        private fun fraction(text: String): RecipeMath.Fraction? {
            val parts = text.split("/").map { it.toLongOrNull() ?: return null }
            if (parts.size > 2) return null
            return RecipeMath.Fraction.of(parts[0], parts.getOrElse(1) { 1L })
        }

        /** "3/2", or "2..3". */
        public fun amount(text: String): RecipeMath.Amount? {
            val ends = text.split("..")
            if (ends.size > 2) return null
            val low = fraction(ends[0]) ?: return null
            val high = if (ends.size == 2) fraction(ends[1]) ?: return null else low
            return if (low.compare(high) <= 0) RecipeMath.Amount(low, high) else null
        }
    }

    /** One object's fields, taken as they are read; what is left is what this version doesn't know. */
    private class Fields(
        members: Map<String, RecipeJson>,
    ) {
        val rest: MutableMap<String, RecipeJson> = LinkedHashMap(members)
        var failed = false
            private set

        fun fail() {
            failed = true
        }

        fun <T> check(value: T?): T? {
            if (value == null) fail()
            return value
        }

        fun take(key: String): RecipeJson? = rest.remove(key)

        fun string(
            key: String,
            max: Int,
        ): String? = take(key)?.let { value -> check(value.stringValue?.takeIf { fits(it, max) }) }

        fun int(
            key: String,
            range: IntRange,
        ): Int? = take(key)?.let { value -> check(value.longValue?.takeIf { it >= range.first && it <= range.last }?.toInt()) }

        fun bool(key: String): Boolean? = take(key)?.let { check(it.boolValue) }

        fun strings(
            key: String,
            count: Int,
            max: Int,
        ): List<String>? {
            val value = take(key) ?: return null
            val items = value.arrayValue
            if (items == null || items.size > count) {
                fail()
                return null
            }
            val strings = items.mapNotNull { item -> item.stringValue?.takeIf { fits(it, max) } }
            if (strings.size != items.size) fail()
            return strings
        }

        fun <T> objects(
            key: String,
            count: Int,
            read: (Fields) -> T?,
        ): List<T> {
            val value = take(key) ?: return emptyList()
            val items = value.arrayValue
            if (items == null) {
                fail()
                return emptyList()
            }
            if (items.size > count) fail()
            val result = mutableListOf<T>()
            for (item in items.take(count)) {
                val fields = Fields((item as? RecipeJson.Obj)?.members.orEmpty())
                val entry = read(fields)
                if (entry != null) result.add(entry) else fail()
                if (fields.failed) fail()
            }
            return result
        }
    }
}
