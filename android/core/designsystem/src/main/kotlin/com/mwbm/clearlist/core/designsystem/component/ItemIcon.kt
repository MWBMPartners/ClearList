package com.mwbm.clearlist.core.designsystem.component

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.catalog.ItemCatalog
import com.mwbm.clearlist.core.catalog.ItemEmoji
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.ItemIconLibrary
import com.mwbm.clearlist.core.featureslogic.ThingKinds
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListType
import java.util.concurrent.ConcurrentHashMap

/**
 * The pictures of the things people buy, pack or give, from the assets' item-icons.txt (iOS `ItemIcons.library`). Read
 * once; the app reads it off the main thread as it starts.
 */
public object ItemIcons {
    @Volatile private var loaded: ItemIconLibrary? = null

    public fun library(context: Context): ItemIconLibrary =
        loaded ?: synchronized(this) {
            loaded ?: ItemIconLibrary(
                asset(context, "item-icons.txt"),
            ).also { loaded = it }
        }

    @Volatile private var loadedKinds: ThingKinds? = null

    /** What the inbox knows things by (assets/kinds.txt, iOS's file). */
    public fun kinds(context: Context): ThingKinds =
        loadedKinds ?: synchronized(this) {
            loadedKinds ?: ThingKinds(asset(context, "kinds.txt"), library(context)).also { loadedKinds = it }
        }

    private fun asset(
        context: Context,
        name: String,
    ): String =
        context.assets
            .open(name)
            .bufferedReader()
            .use { it.readText() }

    private val paths = ConcurrentHashMap<String, List<Path>>()

    /** [drawing]'s body, solid part, lines on it and lines around it, each on a 48 × 48 square. */
    internal fun paths(drawing: String): List<Path> =
        paths.getOrPut(drawing) { drawing.split('|').map { PathParser().parsePathString(it).toPath().asAndroidPath() } }

    /**
     * Draws [drawing] across [side] pixels of [canvas], which must be a layer of its own: the body hides what is behind it
     * but lets the page show through, and a line that crosses the solid part is cut out of it (iOS `ItemIcon.draw`).
     */
    internal fun draw(
        canvas: Canvas,
        drawing: String,
        side: Float,
        ink: Int,
    ) {
        val (body, part, inner, outer) = paths(drawing)
        val fill =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ink
                strokeMiter = 4f
            }
        val outline =
            Paint(fill).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.9f
            }
        val detail =
            Paint(outline).apply {
                strokeWidth = 2.2f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
        val erase = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        canvas.save()
        canvas.scale(side / 48f, side / 48f)
        canvas.drawPath(outer, detail)
        canvas.drawPath(body, Paint(fill).apply { xfermode = erase })
        canvas.drawPath(body, outline)
        canvas.drawPath(part, fill)
        canvas.drawPath(part, outline)
        canvas.drawPath(inner, detail)
        canvas.clipPath(part)
        canvas.drawPath(inner, Paint(detail).apply { xfermode = erase })
        canvas.restore()
    }

    /** [drawing] in black on a bitmap [pixels] square, for a widget to tint. */
    public fun bitmap(
        drawing: String,
        pixels: Int,
    ): Bitmap =
        Bitmap.createBitmap(pixels, pixels, Bitmap.Config.ARGB_8888).also {
            draw(Canvas(it), drawing, pixels.toFloat(), android.graphics.Color.BLACK)
        }
}

/** Settings ▸ Appearance ▸ Pictures Next to Items, and the emoji the person chose per name: the app provides them. */
public data class ItemPictureSettings(
    val isOn: Boolean = true,
    val remembered: Map<String, String> = emptyMap(),
)

public val LocalItemPictures: ProvidableCompositionLocal<ItemPictureSettings> = compositionLocalOf { ItemPictureSettings() }

/** What stands beside a name: an emoji, or a drawing. */
public data class ShownPicture(
    val emoji: String?,
    val drawing: String?,
)

/** Where an item's picture is worked out (iOS `ItemPicture.shown`). */
public data class ItemPictures(
    private val library: ItemIconLibrary,
    private val settings: ItemPictureSettings,
) {
    /**
     * For an item called [name]: the [emoji] someone chose for it (`ItemEmoji.shown`), else the drawing for its name; null
     * with the pictures off.
     */
    public fun shown(
        emoji: String?,
        name: String,
        aisle: AisleCategory,
        type: ListType,
    ): ShownPicture? {
        if (!settings.isOn) return null
        if (emoji != null) return ShownPicture(emoji, null)
        return library.drawing(name, aisle, type)?.let { ShownPicture(null, it) }
    }

    /**
     * For a name with no item behind it (a line of a receipt, something bought before). Pass [emoji] only where it came
     * from an item: a receipt's lines carry their aisle's emoji, which nobody chose.
     */
    public fun named(
        name: String,
        emoji: String? = null,
        aisle: AisleCategory = AisleCategory.OTHER,
        type: ListType = ListType.GROCERY,
    ): ShownPicture? {
        val given = emoji ?: settings.remembered[ItemCatalog.key(name)].orEmpty()
        return shown(ItemEmoji.shown(given, name, settings.remembered), name, aisle, type)
    }
}

@Composable
public fun rememberItemPictures(): ItemPictures {
    val context = LocalContext.current
    val settings = LocalItemPictures.current
    return remember(context, settings) { ItemPictures(ItemIcons.library(context), settings) }
}

/** The picture beside a name with no item behind it; nothing with the pictures off. */
@Composable
public fun NamedItemPicture(
    name: String,
    size: Float,
    modifier: Modifier = Modifier,
    emoji: String? = null,
    aisle: AisleCategory = AisleCategory.OTHER,
) {
    val picture = rememberItemPictures().named(name, emoji, aisle)
    ItemPicture(picture?.emoji, picture?.drawing, size, modifier)
}

/**
 * An item's picture, [size] points across at every font size (iOS `ItemPictureView`; grown with the text, it took the room
 * the name needs): the [emoji] someone chose for it, else the [drawing] for its name; nothing without either. Decorative:
 * the name beside it says what it is.
 */
@Composable
public fun ItemPicture(
    emoji: String?,
    drawing: String?,
    size: Float,
    modifier: Modifier = Modifier,
    ink: Color = ClearlistTheme.colors.text,
) {
    val side = size.dp
    if (emoji != null) {
        // An emoji's glyph is wider than its point size; the names beside both start at the same place.
        Box(modifier.widthIn(min = side).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            val points = with(LocalDensity.current) { (size * 0.8f).dp.toSp().value }
            BasicText(emoji, style = AppFont.app(points).copy(color = ink))
        }
    } else if (drawing != null) {
        Canvas(modifier.size(side).clearAndSetSemantics {}) {
            drawIntoCanvas {
                val canvas = it.nativeCanvas
                val layer = canvas.saveLayer(0f, 0f, this.size.width, this.size.height, null)
                ItemIcons.draw(canvas, drawing, this.size.width, ink.toArgb())
                canvas.restoreToCount(layer)
            }
        }
    }
}
