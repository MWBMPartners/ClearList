package com.mwbm.clearlist.core.featureslogic

/**
 * Code point order, which the Swift twins get from `utf8.lexicographicallyPrecedes`: `String.compareTo` orders UTF-16
 * units, which puts an emoji before U+E000...U+FFFF.
 */
internal val codePointOrder: Comparator<String> =
    Comparator { a, b ->
        var i = 0
        while (i < a.length && i < b.length && a.codePointAt(i) == b.codePointAt(i)) i += Character.charCount(a.codePointAt(i))
        if (i < a.length && i < b.length) a.codePointAt(i).compareTo(b.codePointAt(i)) else a.length.compareTo(b.length)
    }
