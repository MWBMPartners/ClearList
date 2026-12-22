package com.mwbm.clearlist.feature.share

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.exifinterface.media.ExifInterface
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.mwbm.clearlist.core.data.inbox.InboxSidecar
import com.mwbm.clearlist.core.data.inbox.InboxSidecarReader
import com.mwbm.clearlist.core.data.inbox.InboxTextSidecar
import com.mwbm.clearlist.core.featureslogic.TextBlocks
import com.mwbm.clearlist.core.featureslogic.TextPiece
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * The device's own text for a stored PDF or image (iOS `InboxOCR`, ServicesInboxOCR.swift; GDPR sweep DEV-12), so the server can
 * skip sending the image to the model. ML Kit text recognition (the dependency the receipt scanner uses) reads an image from the
 * file itself, after its metadata was stripped (DEV-03). Android cannot read a PDF's own text layer cheaply (PdfRenderer has
 * none before Android 15), so a PDF's first [InboxTextSidecar.MAX_SCANNED_PDF_PAGES] pages are rendered one at a time on white,
 * 2,000 px on the long side, and read the same way, as iOS reads a scan with no text layer. Everything is bounded: the read gives
 * up at the time it is given, stops as soon as the text is full, holds one page in memory, and logs nothing. Any failure,
 * timeout or interruption is no sidecar, and the file goes without one.
 *
 * Blocks: the capture calls it on a background thread.
 */
public class MlKitInboxSidecarReader
    @Inject
    constructor() : InboxSidecarReader {
        private val client: TextRecognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

        override fun read(
            file: File,
            mime: String,
            timeoutMillis: Long,
        ): InboxSidecar = read(file, mime, timeoutMillis, blocks = false)

        override fun readBlocks(
            file: File,
            mime: String,
            timeoutMillis: Long,
        ): InboxSidecar = read(file, mime, timeoutMillis, blocks = true)

        private fun read(
            file: File,
            mime: String,
            timeoutMillis: Long,
            blocks: Boolean,
        ): InboxSidecar {
            if (mime != "application/pdf" && !mime.startsWith("image/")) return InboxSidecar()
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis.coerceIn(0, InboxTextSidecar.TIMEOUT_MILLIS))
            return try {
                if (mime == "application/pdf") readPdf(file, deadline, blocks) else InboxSidecar(readImage(file, deadline, blocks))
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                InboxSidecar()
            } catch (_: Exception) {
                InboxSidecar()
            } catch (_: OutOfMemoryError) {
                InboxSidecar()
            }
        }

        /** iOS `InboxOCR.codes(imageAt:)`. Any failure is no codes. */
        override fun codes(file: File): List<String> =
            try {
                val bitmap = decode(file) ?: return emptyList()
                val scanner = BarcodeScanning.getClient()
                try {
                    Tasks
                        .await(scanner.process(InputImage.fromBitmap(bitmap, rotation(file))), CODE_SECONDS, TimeUnit.SECONDS)
                        .mapNotNull { it.rawValue }
                } finally {
                    scanner.close()
                    bitmap.recycle()
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                emptyList()
            } catch (_: Exception) {
                emptyList()
            } catch (_: OutOfMemoryError) {
                emptyList()
            }

        private fun readImage(
            file: File,
            deadline: Long,
            blocks: Boolean,
        ): String? {
            val bitmap = decode(file) ?: return null
            return try {
                val rotation = rotation(file)
                recognise(bitmap, rotation, deadline, blocks)
            } finally {
                bitmap.recycle()
            }
        }

        private fun readPdf(
            file: File,
            deadline: Long,
            blocks: Boolean,
        ): InboxSidecar =
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    val pages = renderer.pageCount
                    val text =
                        InboxTextSidecar.fromPages(
                            pageCount = pages,
                            maxPages = InboxTextSidecar.MAX_SCANNED_PDF_PAGES,
                            shouldStop = { Thread.currentThread().isInterrupted || System.nanoTime() > deadline },
                        ) { index ->
                            val page = render(renderer, index) ?: return@fromPages null
                            try {
                                recognise(page, 0, deadline, blocks)
                            } finally {
                                page.recycle()
                            }
                        }
                    InboxSidecar(text, pages.takeIf { it > 0 })
                }
            }

        /** One page as a white-backed bitmap whose longest side is [InboxTextSidecar.SCANNED_PAGE_LONGEST_SIDE] pixels. */
        private fun render(
            renderer: PdfRenderer,
            index: Int,
        ): Bitmap? =
            renderer.openPage(index).use { page ->
                val longest = maxOf(page.width, page.height)
                if (longest <= 0) return null
                val scale = InboxTextSidecar.SCANNED_PAGE_LONGEST_SIDE.toFloat() / longest
                val width = (page.width * scale).toInt().coerceAtLeast(1)
                val height = (page.height * scale).toInt().coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                Canvas(bitmap).drawColor(Color.WHITE)
                page.render(bitmap, null, Matrix().apply { setScale(scale, scale) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            }

        /** The image decoded no larger than the page size a scan is read at (a photo is often 12 MP or more). */
        private fun decode(file: File): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            if (longest <= 0) return null
            var sample = 1
            while (longest / (sample * 2) >= InboxTextSidecar.SCANNED_PAGE_LONGEST_SIDE * 3 / 2) sample *= 2
            return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        }

        /** The degrees the stored photo must turn to stand upright (the strip keeps the orientation flag, DEV-03). */
        private fun rotation(file: File): Int =
            try {
                when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } catch (_: Exception) {
                0
            }

        private fun recognise(
            bitmap: Bitmap,
            rotation: Int,
            deadline: Long,
            blocks: Boolean,
        ): String? {
            val left = deadline - System.nanoTime()
            if (left <= 0) return null
            val latch = CountDownLatch(1)
            var result: Text? = null
            val task: Task<Text> = client.process(InputImage.fromBitmap(bitmap, rotation))
            task.addOnCompleteListener { done ->
                result = done.takeIf { it.isSuccessful }?.result
                latch.countDown()
            }
            if (!latch.await(left, TimeUnit.NANOSECONDS)) return null
            return result?.let {
                InboxTextSidecar.bounded(if (blocks) TextBlocks.text(pieces(it)) else order(it, bitmap.width, bitmap.height, rotation))
            }
        }

        private companion object {
            const val CODE_SECONDS = 5L

            /** ML Kit's corners run clockwise from the text's own top left, as [TextPiece]'s do; else the line's box. */
            fun pieces(text: Text): List<TextPiece> =
                text.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                    val corners =
                        line.cornerPoints?.takeIf { it.size == 4 }?.flatMap { listOf(it.x, it.y) }
                            ?: line.boundingBox?.run { listOf(left, top, right, top, right, bottom, left, bottom) }
                    corners?.let { TextPiece(line.text, it.map(Int::toDouble)) }
                }

            /** V1's order: top to bottom, then left to right for lines at the same height (iOS `lines(from:)`, 1% of the height). */
            fun order(
                text: Text,
                width: Int,
                height: Int,
                rotation: Int,
            ): String {
                val upright = if (rotation == 90 || rotation == 270) width else height
                val tolerance = upright * 0.01
                val lines =
                    text.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                        line.boundingBox?.let { Triple(line.text, (it.top + it.bottom) / 2.0, it.left) }
                    }
                val sorted =
                    lines.sortedWith { a, b ->
                        if (kotlin.math.abs(a.second - b.second) >
                            tolerance
                        ) {
                            a.second.compareTo(b.second)
                        } else {
                            a.third.compareTo(b.third)
                        }
                    }
                return sorted.joinToString("\n") { it.first }
            }
        }
    }
