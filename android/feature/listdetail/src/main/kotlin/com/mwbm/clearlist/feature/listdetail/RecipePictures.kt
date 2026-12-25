package com.mwbm.clearlist.feature.listdetail

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import androidx.core.graphics.scale
import com.mwbm.clearlist.core.featureslogic.ReceiptUpload
import com.mwbm.clearlist.feature.receipts.ReceiptImages
import com.mwbm.clearlist.feature.receipts.ReceiptJpeg
import com.mwbm.clearlist.feature.receipts.ReceiptPdfPages
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import javax.inject.Inject

/** One page or side of a recipe: its picture as a JPEG of at most 2000 px, upright and without metadata. */
internal class RecipePicture(
    val jpeg: ByteArray,
    val thumbnail: Bitmap,
    val id: UUID = UUID.randomUUID(),
) {
    fun bitmap(): Bitmap? = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)

    companion object {
        private const val THUMBNAIL_SIDE = 160

        fun of(photo: Bitmap): RecipePicture? {
            val jpeg = ReceiptJpeg.encode(photo) ?: return null
            val (width, height) = ReceiptUpload.targetSize(photo.width, photo.height, THUMBNAIL_SIDE)
            return RecipePicture(jpeg, photo.scale(width, height))
        }
    }
}

/** The pages in a chosen picture or file. */
public fun interface RecipeFiles {
    /**
     * Gives [page] the pictures at [uri] one at a time, upright, at most [max] of them: every page of a PDF, or the one
     * image. How many there are, which may be more than [max]; 0 when it can't be read.
     */
    public suspend fun read(
        uri: Uri,
        max: Int,
        page: suspend (Bitmap) -> Unit,
    ): Int
}

/** [RecipeFiles] with the platform's PdfRenderer and the scanner's decoder. */
public class AndroidRecipeFiles
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val images: ReceiptImages,
    ) : RecipeFiles {
        override suspend fun read(
            uri: Uri,
            max: Int,
            page: suspend (Bitmap) -> Unit,
        ): Int {
            if (context.contentResolver.getType(uri) != "application/pdf") {
                val photo = images.load(uri) ?: return 0
                if (max > 0) page(photo)
                return 1
            }
            return try {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openFileDescriptor(uri, "r")?.use { file ->
                        PdfRenderer(file).use { renderer ->
                            for (index in 0 until minOf(renderer.pageCount, max)) {
                                renderer.openPage(index).use { source ->
                                    ReceiptPdfPages
                                        .render(source.width, source.height) { bitmap, transform ->
                                            source.render(bitmap, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                        }?.let { page(it) }
                                }
                            }
                            renderer.pageCount
                        }
                    } ?: 0
                }
            } catch (_: IOException) {
                0
            } catch (_: SecurityException) {
                0
            } catch (_: OutOfMemoryError) {
                0
            }
        }
    }

@Module
@InstallIn(SingletonComponent::class)
public interface RecipeFilesModule {
    @Binds
    public fun recipeFiles(files: AndroidRecipeFiles): RecipeFiles
}
