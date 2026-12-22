package com.mwbm.clearlist.core.featureslogic

/**
 * The order of a recipe's steps as the editor sets it (ClearList V2, BRIEF §2.7; iOS `StepOrder`,
 * UtilitiesStepOrder.swift): moving a step, what a step starts after, and which steps can be done at the same time. A step
 * only ever waits for steps above it, so nothing can wait in a circle, and nothing a person set is changed to make a move
 * fit: the move is refused instead. The shared vectors are iOS's ClearlistTests/StepOrderVectors.json.
 */
public object StepOrder {
    public data class Row(
        val id: String,
        /** Steps above that this one starts after. Null: nobody has said, so it follows the one above. */
        val after: List<String>? = null,
    )

    /** A move that can't be made: the step at [later] starts after the one at [earlier], as they are now. */
    public data class Blocked(
        val later: Int,
        val earlier: Int,
    )

    /** What the step at [index] starts after. */
    public fun waits(
        rows: List<Row>,
        index: Int,
    ): List<String> = rows[index].after ?: if (index == 0) emptyList() else listOf(rows[index - 1].id)

    /** Every step that is finished before the one at [index] starts, directly or through another. */
    public fun before(
        rows: List<Row>,
        index: Int,
    ): Set<String> {
        val done = HashMap<String, Set<String>>()
        for (i in 0..index) {
            val all = HashSet<String>()
            for (id in waits(rows, i)) {
                all += id
                done[id]?.let { all += it }
            }
            done[rows[i].id] = all
        }
        return done[rows[index].id].orEmpty()
    }

    // Moving and removing

    /** Why the step at [from] can't go to [to]; null when it can. */
    public fun blocked(
        rows: List<Row>,
        from: Int,
        to: Int,
    ): Blocked? {
        if (from !in rows.indices || to !in rows.indices || from == to) return null
        val order = rows.indices.toMutableList().apply { add(to, removeAt(from)) }
        val placed = HashSet<String>()
        for (i in order) {
            val missing = rows[i].after.orEmpty().firstOrNull { it !in placed }
            if (missing != null) {
                val earlier = rows.indexOfFirst { it.id == missing }
                if (earlier >= 0) return Blocked(i, earlier)
            }
            placed += rows[i].id
        }
        return null
    }

    /** The rows with the step moved. Null when it can't be. */
    public fun moved(
        rows: List<Row>,
        from: Int,
        to: Int,
    ): List<Row>? {
        if (from !in rows.indices || to !in rows.indices || blocked(rows, from, to) != null) return null
        return rows.toMutableList().apply { add(to, removeAt(from)) }
    }

    /** Without the step at [index]: what started after it starts after what it started after (`RecipeDocument`'s rule). */
    public fun removing(
        rows: List<Row>,
        index: Int,
    ): List<Row> {
        if (index !in rows.indices) return rows
        val gone = rows[index].id
        val inherited = waits(rows, index)
        return rows.filterIndexed { i, _ -> i != index }.map { row ->
            val after = row.after
            if (after == null || gone !in after) {
                row
            } else {
                row.copy(after = after.flatMap { if (it == gone) inherited else listOf(it) }.distinct())
            }
        }
    }

    // Choosing

    /** [ids] in the order of the steps above [index]; anything else is dropped. */
    private fun above(
        rows: List<Row>,
        index: Int,
        ids: Collection<String>,
    ): List<String> = rows.take(index).map { it.id }.filter { it in ids }

    private fun List<Row>.setting(
        index: Int,
        after: List<String>?,
    ): List<Row> = mapIndexed { i, row -> if (i == index) row.copy(after = after) else row }

    /** Ticks or unticks step [id] in what the step at [index] starts after. Only a step above can be chosen. */
    public fun toggled(
        rows: List<Row>,
        index: Int,
        id: String,
    ): List<Row> {
        if (index !in rows.indices || rows.take(index).none { it.id == id }) return rows
        val chosen = waits(rows, index).let { if (id in it) it - id else it + id }
        return rows.setting(index, above(rows, index, chosen))
    }

    /** Whether the step can be done at the same time as the one above it. */
    public fun isSideBySide(
        rows: List<Row>,
        index: Int,
    ): Boolean = index > 0 && index < rows.size && rows[index - 1].id !in before(rows, index)

    /** On: it starts after what the step above starts after. Off: the usual order again. */
    public fun settingSideBySide(
        rows: List<Row>,
        index: Int,
        on: Boolean,
    ): List<Row> {
        if (index <= 0 || index >= rows.size) return rows
        return rows.setting(index, if (on) waits(rows, index - 1) else null)
    }

    /**
     * Steps the one at [index] might also need to wait for: it is in the usual order, the step above it was given its own,
     * and so these could still be going. Only ever offered. Empty when there is nothing to say.
     */
    public fun suggestion(
        rows: List<Row>,
        index: Int,
    ): List<String> {
        if (index < 2 || index >= rows.size || rows[index].after != null || rows[index - 1].after == null) return emptyList()
        val done = before(rows, index)
        val missing = (0 until index).filter { rows[it].id !in done }
        val covered = missing.flatMapTo(HashSet()) { before(rows, it) }
        return missing.map { rows[it].id }.filter { it !in covered }
    }

    /** Takes the suggestion up. */
    public fun accepting(
        rows: List<Row>,
        index: Int,
    ): List<Row> {
        val extra = suggestion(rows, index)
        if (extra.isEmpty()) return rows
        return rows.setting(index, above(rows, index, waits(rows, index) + extra))
    }
}
