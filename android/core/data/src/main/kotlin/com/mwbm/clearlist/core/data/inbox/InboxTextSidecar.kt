package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import java.io.File

/**
 * The device's own text for a file, with the page count when it is known (iOS `InboxOCRResult`). [text] is already bounded
 * ([InboxTextSidecar.bounded]); null when nothing useful was read.
 */
public data class InboxSidecar(
    val text: String? = null,
    val pages: Int? = null,
)

/**
 * Reads the text a PDF or image holds, on the device (iOS `InboxOCR.read`; GDPR sweep DEV-12). It blocks, so call it from a
 * background thread, and it never throws: any failure, timeout or interruption is an empty [InboxSidecar] and the file goes
 * without a sidecar, as before.
 */
public fun interface InboxSidecarReader {
    /** [timeoutMillis] is how long the whole read of this file may take ([InboxTextSidecar.TIMEOUT_MILLIS] at most). */
    public fun read(
        file: File,
        mime: String,
        timeoutMillis: Long,
    ): InboxSidecar

    /** [read] with a picture's text in blocks ([com.mwbm.clearlist.core.featureslogic.TextBlocks], V2); [read]'s own by default. */
    public fun readBlocks(
        file: File,
        mime: String,
        timeoutMillis: Long,
    ): InboxSidecar = read(file, mime, timeoutMillis)

    /** The payloads of the QR and bar codes in an image, read on the device; none for a reader that reads no codes. */
    public fun codes(file: File): List<String> = emptyList()
}

/**
 * The sidecar's bounds, and the cut that applies them (iOS `InboxTextSidecar`, UtilitiesInboxMultipart.swift; CONTRACT.md
 * section 2). Written without regular expressions or locale calls, so ART gives the same cut as the JVM.
 */
public object InboxTextSidecar {
    /** CONTRACT.md: `text` on a file item, in characters (code points). */
    public const val MAX_CHARACTERS: Int = 50_000

    /** The sidecar's JSON-encoded size, so one item always fits the envelope (56 KiB budget) with room for its other fields. */
    public const val MAX_ENCODED_BYTES: Int = 40_000

    /** Less than this many letters or digits is noise (a blank scan), not a text. */
    public const val MIN_USEFUL_CHARACTERS: Int = 8

    /** `raw` tidied and cut to the bounds, or null when nothing useful is left. */
    public fun bounded(raw: String): String? {
        val lines = ArrayList<String>()
        var blank = 0
        for (line in raw.split('\n')) {
            val trimmed = trim(line)
            if (trimmed.isEmpty()) {
                blank += 1
                if (blank == 1 && lines.isNotEmpty()) lines.add("")
                continue
            }
            blank = 0
            lines.add(trimmed)
        }
        var scalars = trim(lines.joinToString("\n")).codePoints().filter { it == 9 || it == 10 || it >= 32 }.toArray()
        // Control characters other than tab and LF are noise (and JSON would escape them to six bytes).
        if (scalars.size > MAX_CHARACTERS) scalars = scalars.copyOf(MAX_CHARACTERS)
        var text = String(scalars, 0, scalars.size)
        // Halve the overshoot until the encoded form fits (escapes and multi-byte letters make it larger than the count).
        while (encodedBytes(text) > MAX_ENCODED_BYTES) {
            val all = text.codePoints().toArray()
            val keep = maxOf(1, all.size * MAX_ENCODED_BYTES / maxOf(encodedBytes(text), 1) - 1)
            text = String(all, 0, keep)
        }
        text = trim(text)
        val useful = text.codePoints().filter { isAlphanumeric(it) }.count()
        return if (useful >= MIN_USEFUL_CHARACTERS) text else null
    }

    /** True when [text] is within both bounds. */
    public fun fits(text: String): Boolean =
        text.codePointCount(0, text.length) <= MAX_CHARACTERS && encodedBytes(text) <= MAX_ENCODED_BYTES

    /**
     * Bytes of [text] as a JSON string, quotes included, counted as iOS's `JSONEncoder` writes it: UTF-8, with `"`, `\`, `/`,
     * tab and line feed escaped to two bytes and any other control character to six. (The wire form here leaves `/` alone, so
     * the count is, as on iOS, a little over what is sent.)
     */
    public fun encodedBytes(text: String): Int {
        var bytes = 2
        var index = 0
        while (index < text.length) {
            val cp = text.codePointAt(index)
            index += Character.charCount(cp)
            bytes +=
                when {
                    cp == '"'.code || cp == '\\'.code || cp == '/'.code || cp == 8 || cp == 9 || cp == 10 || cp == 12 || cp == 13 -> 2
                    cp < 0x20 -> 6
                    cp < 0x80 -> 1
                    cp < 0x800 -> 2
                    cp < 0x10000 -> 3
                    else -> 4
                }
        }
        return bytes
    }

    /** At most this many codes, of at most this many characters each, are kept (iOS `InboxOCR.maxCodes`). */
    public const val MAX_CODES: Int = 5
    public const val MAX_CODE_LENGTH: Int = 2_048

    /**
     * [text] with a "Code:" line for each code worth keeping (iOS `InboxOCR.adding(codes:to:)`, ServicesInboxOCR.swift). A
     * sign-in secret is never kept: a one-time password's code is left out, and a Wi-Fi code loses its password; a web address
     * is cleaned as every captured link is.
     */
    public fun adding(
        codes: List<String>,
        text: String?,
    ): String? {
        val lines = kept(codes).map { "Code: $it" }
        return if (lines.isEmpty()) text else bounded((lines + text.orEmpty()).joinToString("\n"))
    }

    /** The web addresses among [codes], cleaned as they are written into the text. */
    public fun webLinks(codes: List<String>): List<String> = kept(codes).filter(::isWeb)

    private fun isWeb(code: String): Boolean =
        code.startsWith("http://", ignoreCase = true) || code.startsWith("https://", ignoreCase = true)

    private fun kept(codes: List<String>): List<String> =
        codes
            .mapNotNull { raw ->
                var code = trim(raw)
                if (code.isEmpty() || code.startsWith("otpauth", ignoreCase = true)) return@mapNotNull null
                if (code.startsWith("wifi:", ignoreCase = true)) {
                    code = withoutWifiPassword(code)
                } else if (isWeb(code)) {
                    code = InboxUrlSanitizer.clean(code)
                }
                ServerBounds.text(code, MAX_CODE_LENGTH)
            }.distinct()
            .take(MAX_CODES)

    /** A `WIFI:` code's fields, split at unescaped semicolons, without the `P:` one. No regular expression, so ART agrees. */
    private fun withoutWifiPassword(code: String): String {
        val head = code.substring(0, 5)
        val fields = ArrayList<String>()
        val field = StringBuilder()
        var escaped = false
        for (c in code.substring(5)) {
            field.append(c)
            if (c == ';' && !escaped) {
                fields += field.toString()
                field.clear()
            }
            escaped = c == '\\' && !escaped
        }
        fields += field.toString()
        return head + fields.filterNot { it.startsWith("P:", ignoreCase = true) }.joinToString("")
    }

    private fun trim(text: String): String = SwiftText.trimmed(text)

    /** Swift's `CharacterSet.alphanumerics`: letters, marks and numbers. */
    private fun isAlphanumeric(cp: Int): Boolean =
        when (Character.getType(cp).toByte()) {
            Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER, Character.MODIFIER_LETTER,
            Character.OTHER_LETTER, Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK,
            Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER,
            -> true
            else -> false
        }

    /**
     * The text of a scanned PDF's pages, one at a time and in order (iOS `recognizeScannedPDF`): at most [maxPages] of the
     * [pageCount], stopping as soon as the text is past the cap or [shouldStop] says so, and bounded as any sidecar.
     * [read] renders and reads one page and gives its text (null when it can't).
     */
    public fun fromPages(
        pageCount: Int,
        maxPages: Int,
        shouldStop: () -> Boolean = { false },
        read: (page: Int) -> String?,
    ): String? {
        val collected = StringBuilder()
        var scalars = 0
        for (index in 0 until minOf(pageCount, maxPages)) {
            if (shouldStop()) return null
            val chunk = read(index)
            if (!chunk.isNullOrEmpty()) {
                collected.append(chunk).append('\n')
                scalars += chunk.codePointCount(0, chunk.length)
            }
            if (scalars > MAX_CHARACTERS) break
        }
        return if (shouldStop()) null else bounded(collected.toString())
    }

    /** Pages of a scanned PDF rendered and read (iOS `InboxOCR.maxScannedPDFPages`). */
    public const val MAX_SCANNED_PDF_PAGES: Int = 5

    /** The longest side, in pixels, of a rendered scanned page (iOS `scannedPageLongestSide`). */
    public const val SCANNED_PAGE_LONGEST_SIDE: Int = 2_000

    /** The whole read of one file gives up after this long, in milliseconds (iOS `InboxOCR.timeout`, 20 s). */
    public const val TIMEOUT_MILLIS: Long = 20_000
}
