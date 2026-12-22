package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.SwiftText
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * One line a recogniser found, and its corners in pixels from the picture's top left, y down: the text's own top left, top right,
 * bottom right and bottom left, so a turned page is read as it was written.
 */
public class TextPiece(
    public val text: String,
    public val corners: List<Double>,
)

/**
 * The text read from a picture, in the order a person reads it (V2; iOS UtilitiesTextBlocks.swift, with the same answers on
 * ios/ClearlistTests/TextBlocksVectors.json). A recogniser gives loose lines with their places; sorted by height alone, two cards
 * side by side come out mixed line by line. Here the lines that stand together make a block, a table keeps its rows, and the blocks
 * follow each other with a blank line between. It goes by where the text stands and whether it is a number, never by what it says.
 * Pure.
 */
public object TextBlocks {
    public fun text(pieces: List<TextPiece>): String = blocks(pieces).joinToString("\n\n") { it.joinToString("\n") }

    /** The blocks in reading order, each its lines; what stands on one line of a block is joined with two spaces. */
    public fun blocks(pieces: List<TextPiece>): List<List<String>> {
        val runs = runs(upright(pieces))
        if (runs.isEmpty()) return emptyList()
        return ordered(tables(stacks(runs).map(::Block))).map { block -> block.rows.map { row -> row.joinToString("  ") { it.text } } }
    }

    // Shapes

    /** An upright box, y down. On a right-to-left page x runs from the right, so "left" always means "read first". */
    private class Box(
        val left: Double,
        val top: Double,
        val right: Double,
        val bottom: Double,
        val text: String = "",
    ) {
        val height get() = bottom - top
        val width get() = right - left
        val middle get() = (top + bottom) / 2

        fun over(o: Box) = minOf(right, o.right) - maxOf(left, o.left)

        fun beside(o: Box) = minOf(bottom, o.bottom) - maxOf(top, o.top) > 0

        fun union(o: Box) = Box(minOf(left, o.left), minOf(top, o.top), maxOf(right, o.right), maxOf(bottom, o.bottom))
    }

    /** What a column holds: numbers, words, words with numbers, or not one sort of thing. */
    private enum class Sort { VALUES, WORDS, CODED, VARIED }

    private class Block(
        boxes: List<Box>,
    ) {
        val rows: List<List<Box>>
        val box = boxes.reduce(Box::union)

        init {
            val made = mutableListOf<MutableList<Box>>()
            for (b in boxes.sortedWith(compareBy(Box::middle, Box::left))) {
                val first = made.lastOrNull()?.first()
                if (first != null && lined(b, first)) made.last() += b else made += mutableListOf(b)
            }
            rows = made.map { it.sortedWith(compareBy(Box::left, Box::middle)) }
        }

        /** The first row of three or more may be a heading. */
        val sort: Sort
            get() {
                val all = rows.map { row -> sort(row.joinToString(" ") { it.text }) }
                val own = if (all.size >= 3) all.drop(1) else all
                return listOf(Sort.VALUES, Sort.WORDS, Sort.CODED).firstOrNull { s -> own.count { it == s } * 5 >= own.size * 4 }
                    ?: Sort.VARIED
            }

        /** The first row is set in another size than the rest: a title over its card, a small heading over its value. */
        val isHeaded: Boolean
            get() {
                val sizes = rows.map { it[0].height }
                val rest = sizes.drop(1).sorted()
                if (rest.isEmpty()) return false
                val usual = rest[rest.size / 2]
                return maxOf(sizes[0], usual) > 1.3 * minOf(sizes[0], usual)
            }

        /** Lines too long to be labels: running text. */
        val isProse get() = rows.map { row -> row.sumOf { it.text.codePointCount(0, it.text.length) } }.sorted()[rows.size / 2] > 24

        /** How many tenths of these rows have one of [o]'s on the same line, give or take [slack] of a line. */
        fun shared(
            o: Block,
            slack: Double = 0.35,
        ): Int =
            rows.count { r -> o.rows.any { abs(it[0].middle - r[0].middle) <= slack * minOf(it[0].height, r[0].height) } } * 10 / rows.size
    }

    /** A value is mostly its number: "1.45", "2 x", "10:30", "350,00 kr". */
    private fun sort(text: String): Sort {
        val scalars = text.codePoints().toArray()
        if (scalars.none { Character.getType(it).toByte() == Character.DECIMAL_DIGIT_NUMBER }) return Sort.WORDS
        var run = 0
        var longest = 0
        var letters = 0
        for (u in scalars) {
            if (Character.isAlphabetic(u)) {
                run += 1
                letters += 1
                longest = maxOf(longest, run)
            } else {
                run = 0
            }
        }
        return if (longest <= 3 && letters <= 4) Sort.VALUES else Sort.CODED
    }

    // Steps

    /**
     * The boxes with the page's turn taken out: first the way most of the text runs, then what is left of it in the long lines (a
     * recogniser often gives a short piece of a tilted line a level box), which changes down a page seen at an angle.
     */
    private fun upright(pieces: List<TextPiece>): List<Box> {
        val given =
            pieces.mapNotNull { p ->
                val text = SwiftText.trimmedOfSpaces(p.text.replace('\r', ' ').replace('\n', ' '))
                if (text.isEmpty() || p.corners.size != 8) null else TextPiece(text, p.corners)
            }
        val dx = given.fold(0.0) { sum, p -> sum + p.corners[2] - p.corners[0] }
        val dy = given.fold(0.0) { sum, p -> sum + p.corners[3] - p.corners[1] }
        val length = sqrt(dx * dx + dy * dy)
        val cos = if (length > 0) dx / length else 1.0
        val sin = if (length > 0) dy / length else 0.0
        val long = mutableListOf<Lean>()
        val boxes =
            given.map { p ->
                val c = p.corners

                fun side(
                    a: Int,
                    b: Int,
                ): Double {
                    val x = c[b] - c[a]
                    val y = c[b + 1] - c[a + 1]
                    return sqrt(x * x + y * y)
                }
                val x = (c[0] + c[2] + c[4] + c[6]) / 4
                val y = (c[1] + c[3] + c[5] + c[7]) / 4
                val across = x * cos + y * sin
                val down = y * cos - x * sin
                val width = (side(0, 2) + side(6, 4)) / 2
                val height = (side(0, 6) + side(2, 4)) / 2
                val run = (c[2] - c[0]) * cos + (c[3] - c[1]) * sin
                if (run > 0 && width >= 5 * height) long += Lean(down, ((c[3] - c[1]) * cos - (c[2] - c[0]) * sin) / run)
                Box(across - width / 2, down - height / 2, across + width / 2, down + height / 2, p.text)
            }
        val lean = lean(long)
        val centre = ((boxes.minOfOrNull { it.left } ?: 0.0) + (boxes.maxOfOrNull { it.right } ?: 0.0)) / 2
        val rightToLeft = given.sumOf { leaning(it.text) } < 0
        return boxes.map { b ->
            val shift = (lean.at + lean.slope * b.middle) * ((b.left + b.right) / 2 - centre)
            Box(if (rightToLeft) -b.right else b.left, b.top - shift, if (rightToLeft) -b.left else b.right, b.bottom - shift, b.text)
        }
    }

    /** A line's slope and how far down the page it stands. */
    private class Lean(
        val at: Double,
        val slope: Double,
    )

    /** The slope of the lines at the top ([Lean.at]) and how it changes down the page: the middle one of what every two of them say. */
    private fun lean(long: List<Lean>): Lean {
        if (long.isEmpty()) return Lean(0.0, 0.0)

        fun middle(v: List<Double>) = v.sorted()[v.size / 2]
        val changes = mutableListOf<Double>()
        if (long.size >= 4) {
            for (i in long.indices) {
                for (j in i + 1 until long.size) {
                    if (long[i].at != long[j].at) changes += (long[j].slope - long[i].slope) / (long[j].at - long[i].at)
                }
            }
        }
        val change = if (changes.isEmpty()) 0.0 else middle(changes)
        return Lean(middle(long.map { it.slope - change * it.at }), change)
    }

    /** Letters written left to right, less those written right to left (Hebrew, Arabic and their neighbours). */
    private fun leaning(text: String): Int =
        text.codePoints().toArray().sumOf { u ->
            when {
                !Character.isAlphabetic(u) -> 0
                u in 0x0590..0x08FF || u in 0xFB1D..0xFDFF || u in 0xFE70..0xFEFF -> -1
                else -> 1
            }
        }

    /** Pieces a word space apart on one line are one run. */
    private fun runs(boxes: List<Box>): List<List<Box>> {
        val group = boxes.indices.toMutableList()
        for (a in boxes.indices) {
            for (b in a + 1 until boxes.size) {
                val h = minOf(boxes[a].height, boxes[b].height)
                if (abs(boxes[a].middle - boxes[b].middle) <= 0.5 * h && -boxes[a].over(boxes[b]) <= h) group.join(a, b)
            }
        }
        return group.groups().map { g -> g.map { boxes[it] } }
    }

    /** Runs that stand under each other: each is the only one below the other. A heading over two columns belongs to neither. */
    private fun stacks(runs: List<List<Box>>): List<List<Box>> {
        val boxes = runs.map { it.reduce(Box::union) }

        fun covers(
            a: Box,
            b: Box,
        ) = a.over(b) >= 0.3 * minOf(a.width, b.width)

        fun line(
            a: Int,
            b: Int,
        ) = (boxes[a].height + boxes[b].height) / 2

        fun gap(
            a: Int,
            b: Int,
        ) = boxes[b].top - boxes[a].bottom

        fun under(
            a: Int,
            b: Int,
        ) = a != b && boxes[b].middle > boxes[a].middle && !lined(boxes[b], boxes[a]) && covers(boxes[a], boxes[b])
        val below =
            boxes.indices.map { a ->
                val all = boxes.indices.filter { under(a, it) && gap(a, it) <= 3 * line(a, it) }
                all.filter { b -> all.none { under(it, b) } }
            }
        val above = below.flatten().groupingBy { it }.eachCount()
        val pairs = boxes.indices.mapNotNull { a -> below[a].singleOrNull()?.takeIf { above[it] == 1 }?.let { a to it } }
        val gaps = pairs.map { (a, b) -> gap(a, b) }.sorted()
        // A page set wide apart all over is still one block.
        val usual = if (gaps.isEmpty()) 0.0 else gaps[gaps.size / 2]
        val group = boxes.indices.toMutableList()
        for ((a, b) in pairs) if (gap(a, b) <= maxOf(1.4 * line(a, b), 1.25 * usual)) group.join(a, b)
        return group.groups().map { g -> g.flatMap { runs[it] } }
    }

    /** Two that stand on one line. */
    private fun lined(
        a: Box,
        b: Box,
    ) = abs(a.middle - b.middle) <= 0.5 * minOf(a.height, b.height)

    /**
     * Columns whose rows go together become one block: an item and its price, a label and its value. Columns that each hold a bit of
     * everything are things of their own.
     */
    private fun tables(blocks: List<Block>): List<Block> {
        val sorts = blocks.map { it.sort }

        fun apart(
            a: Box,
            b: Box,
        ) = a.over(b) <= 0.1 * minOf(a.width, b.width)
        val pairs = mutableListOf<Pair<Int, Int>>()
        for (l in blocks.indices) {
            for (r in blocks.indices) {
                val a = blocks[l].box
                val b = blocks[r].box
                if (l == r || !a.beside(b) || a.left >= b.left || !apart(a, b)) continue
                val between =
                    blocks.indices.any { k ->
                        val c = blocks[k].box
                        k != l && k != r && c.beside(a) && c.beside(b) && c.left > a.left && c.right < b.right && apart(c, a) && apart(c, b)
                    }
                if (!between) pairs += l to r
            }
        }
        val group = blocks.indices.toMutableList()
        val priced = mutableSetOf<Int>()
        // Numbers belong to what is read before them.
        for ((l, r) in pairs) {
            if (sorts[r] == Sort.VALUES && goes(blocks[l], blocks[r])) {
                group.join(l, r)
                priced += r
            }
        }
        for ((l, r) in pairs) if (sorts[r] != Sort.VALUES && goes(blocks[l], blocks[r], priced = l in priced)) group.join(l, r)
        return group.groups().map { g -> Block(g.flatMap { blocks[it].rows.flatten() }) }
    }

    /** Whether two columns are read row by row. [priced]: the left one is numbers that already belong to what is before them. */
    private fun goes(
        l: Block,
        r: Block,
        priced: Boolean = false,
    ): Boolean {
        val there = l.shared(r)
        val back = r.shared(l)
        val labels = l.rows.size > 1 && !l.isHeaded && !(l.isProse && r.isProse)
        return when {
            r.sort == Sort.VALUES -> r.shared(l, slack = 0.5) >= 6
            l.sort == Sort.VALUES -> there >= 6 && !priced || there >= 9 && back >= 9
            l.sort == Sort.VARIED && r.sort == Sort.VARIED -> false
            l.sort == Sort.WORDS -> labels && there >= 8 && back >= 5
            else -> labels && there >= 9 && back >= 9
        }
    }

    /** Top to bottom; where blocks stand side by side for a while, one column after the other. */
    private fun ordered(blocks: List<Block>): List<Block> {
        if (blocks.size < 2) return blocks
        val bands = mutableListOf<MutableList<Block>>()
        var bottom = Double.NEGATIVE_INFINITY
        for (b in blocks.sortedWith(compareBy({ it.box.top }, { it.box.left }))) {
            if (b.box.top >= bottom || bands.isEmpty()) bands += mutableListOf(b) else bands.last() += b
            bottom = maxOf(bottom, b.box.bottom)
        }
        val out = mutableListOf<Block>()
        var at = 0
        while (at < bands.size) {
            if (bands[at].size > 1) {
                val end =
                    (bands.size downTo at + 1).firstOrNull { end ->
                        val columns = if (bands[end - 1].size > 1) columns(bands.subList(at, end).flatten()) else null
                        columns?.also { out += it.flatMap(::ordered) } != null
                    }
                if (end != null) {
                    at = end
                    continue
                }
            }
            out += bands[at]
            at += 1
        }
        return out
    }

    /**
     * The two sides of the widest gap that runs all the way down, if they do stand side by side: the two sides of a chat don't. Sides
     * that are read row by row are one block after all.
     */
    private fun columns(blocks: List<Block>): List<List<Block>>? {
        val sorted = blocks.sortedWith(compareBy({ it.box.left }, { it.box.top }))

        fun facing(
            a: List<Block>,
            b: List<Block>,
        ) = a.count { x -> b.any { it.box.beside(x.box) } } * 2 >= a.size
        var right = sorted[0].box.right
        var widest = 0.0
        var sides: List<List<Block>>? = null
        for (i in 1 until sorted.size) {
            val gap = sorted[i].box.left - right
            val two = listOf(sorted.subList(0, i), sorted.subList(i, sorted.size))
            if (gap > widest && facing(two[0], two[1]) && facing(two[1], two[0])) {
                widest = gap
                sides = two
            }
            right = maxOf(right, sorted[i].box.right)
        }
        if (sides == null) return null
        val whole = sides.map { side -> Block(side.flatMap { it.rows.flatten() }) }
        return if (goes(whole[0], whole[1])) listOf(listOf(Block(sides.flatten().flatMap { it.rows.flatten() }))) else sides
    }

    /** Puts [b]'s group with [a]'s, in a list that holds each one's group. */
    private fun MutableList<Int>.join(
        a: Int,
        b: Int,
    ) {
        val from = this[b]
        val to = this[a]
        for (i in indices) if (this[i] == from) this[i] = to
    }

    /** The members of each group, in the order of its first. */
    private fun List<Int>.groups(): List<List<Int>> = indices.groupBy { this[it] }.values.toList()
}
