package com.mwbm.clearlist.feature.bills

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.mwbm.clearlist.feature.analytics.ExportFileProvider
import java.io.File
import java.util.UUID

// "Share as Text" and "Share as Image" (docs/plans/designs/M7-bills.md §5.5, §6; iOS ShareLink(item: summary) and
// ImageRenderer(content: BillSummaryCard), ViewsBillClaimView.swift:301-313, ViewsBillTotalsSheet.swift:62-84).

/** The Android share sheet with [text] (iOS `ShareLink(item: BillText.summary(...))`). */
internal fun Context.shareBillText(text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    startActivity(Intent.createChooser(send, getString(R.string.bill_summary_preview)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** The card's colours (the style's surface and text, as `BillSummaryCard` reads `Theme.current`). */
internal data class BillCardColors(
    val surface: Int,
    val text: Int,
    val secondary: Int,
)

/**
 * The summary as a picture (iOS `BillSummaryCard`): 360 points wide at scale 3 = 1080 px, on the style's surface with a 16-point
 * radius; the first line bold and large, the last (the compliance label) small and secondary, blank lines a small gap.
 */
internal fun renderBillCard(
    text: String,
    colors: BillCardColors,
): Bitmap {
    val scale = CARD_SCALE
    val width = (360 * scale).toInt()
    val padding = 20 * scale
    val inner = (width - 2 * padding).toInt()
    val lines = text.split("\n")

    fun paint(
        size: Float,
        color: Int,
        bold: Boolean,
    ) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size * scale
        this.color = color
        typeface = if (bold) Typeface.create(Typeface.DEFAULT, Typeface.BOLD) else Typeface.DEFAULT
    }

    data class Block(
        val layout: StaticLayout?,
        val gap: Float,
    )
    val blocks =
        lines.mapIndexed { index, line ->
            when {
                line.isEmpty() -> Block(null, 8 * scale)
                else -> {
                    val last = line == lines.last()
                    val p =
                        when {
                            index == 0 -> paint(CARD_TITLE, colors.text, true)
                            last -> paint(CARD_FOOTNOTE, colors.secondary, false)
                            else -> paint(CARD_BODY, colors.text, false)
                        }
                    Block(
                        StaticLayout.Builder
                            .obtain(line, 0, line.length, p, inner)
                            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                            .build(),
                        4 * scale,
                    )
                }
            }
        }
    val height = (2 * padding + blocks.sumOf { ((it.layout?.height ?: 0) + it.gap).toDouble() } - 4 * scale).toInt().coerceAtLeast(1)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawRoundRect(
        RectF(0f, 0f, width.toFloat(), height.toFloat()),
        16 * scale,
        16 * scale,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color =
                colors.surface
        },
    )
    var y = padding
    for (block in blocks) {
        block.layout?.let {
            canvas.save()
            canvas.translate(padding, y)
            it.draw(canvas)
            canvas.restore()
            y += it.height
        }
        y += block.gap
    }
    return bitmap
}

private const val CARD_SCALE = 3f
private const val CARD_TITLE = 20f
private const val CARD_BODY = 17f
private const val CARD_FOOTNOTE = 13f

/**
 * Renders [text] as the summary picture and writes it to `cacheDir/exports/bill-<id>.png`. This is the slow part of Share as
 * Image (a 1080 px bitmap and its PNG), so it is for a background thread; [shareBillImage] opens the share sheet.
 */
internal fun Context.writeBillImage(
    text: String,
    colors: BillCardColors,
    bill: UUID,
): File {
    val directory = File(cacheDir, ExportFileProvider.DIRECTORY).apply { mkdirs() }
    val file = File(directory, "bill-$bill.png")
    val bitmap = renderBillCard(text, colors)
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    bitmap.recycle()
    return file
}

/** Opens the share sheet for the picture [file] (made by [writeBillImage]), through the export provider. */
internal fun Context.shareBillImage(file: File) {
    val uri = ExportFileProvider.uriFor(this, file)
    val send =
        Intent(Intent.ACTION_SEND)
            .setType("image/png")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(file.name, uri)
    val chooser = Intent.createChooser(send, getString(R.string.bill_summary_preview))
    startActivity(chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
}
