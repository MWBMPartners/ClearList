package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.UnicodeRegex
import java.text.Normalizer
import java.util.Locale

/**
 * The inbox's words for health, identity, bank and legal matters (iOS `SensitiveWords`, UtilitiesListDescription.swift): the
 * server's `SENSITIVE_RULES` (`_shared/inbox/classify.ts`), one for one. Both are held to
 * ios/ClearlistTests/SensitiveWordsVectors.json, so change them together.
 */
public object SensitiveWords {
    private val rules: List<List<Pair<Regex, Int>>> =
        listOf(
            listOf(
                """\bnhs (?:number|no\.?)\b""" to 2,
                """\b(?:medical|health) records?\b""" to 2,
                """\b(?:diagnos(?:is|ed)|prescription|prescribed|test results?|blood tests?|discharge summary)\b""" to 2,
                """\b(?:patient|clinic|consultant|dosage|medication|symptoms|gp surgery|hospital number)\b""" to 1,
            ),
            listOf(
                """(?:^|\s)p<[a-z]{3}[a-z<]{5,}""" to 2,
                """\bpassport (?:number|no\.?)\s*:?\s*(?=[a-z]*\d)[a-z0-9]{6,9}\b""" to 2,
                """\b(?:national insurance number|social security number|driving licen[cs]e number|""" +
                    """tax (?:reference|identification) number|biometric residence)\b""" to 2,
                """\b[a-ceghj-pr-tw-z]{2} ?\d{2} ?\d{2} ?\d{2} ?[a-d]\b""" to 1,
                """\b(?:date of birth|place of birth|nationality)\b""" to 1,
            ),
            listOf(
                """\b(?:bank statement|statement period|opening balance|closing balance)\b""" to 2,
                """\b(?:iban|bic|swift)\s*:?\s*[a-z]{2}\d{2}[a-z0-9 ]{10,30}""" to 2,
                """\bsort code\s*:?\s*\d{2}(?: ?- ?\d{2}){2}\b""" to 2,
                """\b(?:account number|overdraft|direct debits?|standing orders?)\b""" to 1,
            ),
            listOf(
                """\b(?:without prejudice|power of attorney|county court|high court|claim form|""" +
                    """witness statement|statutory declaration)\b""" to 2,
                """\b(?:claimant|defendant|solicitors?|tribunal|summons|case number|hereby|tenancy agreement)\b""" to 1,
            ),
        ).map { group -> group.map { (pattern, score) -> UnicodeRegex.compile(pattern) to score } }

    /** The text is of such a matter: a class of it scores two. */
    public fun isHeld(text: String): Boolean = most(text) >= 2

    /** It has any word of one at all. */
    public fun mentions(text: String): Boolean = most(text) > 0

    private fun most(text: String): Int {
        val folded = fold(text)
        return rules.maxOf { group -> group.sumOf { (rule, score) -> if (rule.containsMatchIn(folded)) score else 0 } }
    }

    private val marks = UnicodeRegex.compile("""\p{M}+""")
    private val spaces = UnicodeRegex.compile("""\s+""")
    private val quotes = UnicodeRegex.compile("""[\u2018-\u201B\u2032\u0060\u00B4]""")
    private val dashes = UnicodeRegex.compile("""[\u2010-\u2015\u2212]""")

    /** `norm` in `_shared/inbox/prompts.ts`: no accents or capitals, plain quotes and dashes, single spaces. */
    internal fun fold(text: String): String {
        val plain =
            Normalizer
                .normalize(text, Normalizer.Form.NFKD)
                .replace(marks, "")
                .replace(quotes, "'")
                .replace(dashes, "-")
        return Normalizer
            .normalize(plain, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .replace(spaces, " ")
            .trim()
    }
}
