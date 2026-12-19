package com.mwbm.clearlist.core.platform

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.mwbm.clearlist.core.data.ShoppingNotices
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ListColors
import com.mwbm.clearlist.core.featureslogic.LiveItem
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveStart
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveState
import com.mwbm.clearlist.core.featureslogic.ShoppingMode
import com.mwbm.clearlist.core.featureslogic.ShoppingNotice
import org.json.JSONArray
import org.json.JSONObject

/**
 * The shopping notification (iOS's Live Activity, PLAN §6.3) on the `shopping` channel. From Android 16 it's a Live
 * Update: an ongoing notification asking to be promoted, with a [NotificationCompat.ProgressStyle] bar in the list's
 * colour and the count in its status-bar chip; before that, a standard ongoing notification with the same words, the
 * extra line and a progress bar. Both read "🛒 Groceries · 3 left" over "Next: …" (docs/widgets/DESIGN.md §6.6, OWNER REVIEW), in the
 * list's colour as the app's style draws it, and the next item's emoji in a ring of progress (iOS's
 * lock-screen ring), and carry up to three of the current aisle's rows as actions, each tap going to [tapReceiver]
 * with the row's list, item, state and the account it was shown for ([ShoppingTap]). After Done the last state shows
 * for five seconds; a receipt scan has a notice of its own. Each notice keeps what it shows in its extras, so a tap
 * in a process started just to take it can redraw it ([shownShopping]).
 */
public class AndroidShoppingNotices(
    private val context: Context,
    /** Settings ▸ Currency, for the basket's "~£8.40". */
    private val currencyCode: () -> String,
    private val tapReceiver: Class<out BroadcastReceiver>,
    /** The app's style (`AppStyle.raw`): the list's colour is the style's shade of it (docs/widgets/DESIGN.md §6.6). */
    private val styleRaw: () -> String = { ClearlistStyle.NATIVE.raw },
) : ShoppingNotices {
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    override fun isEnabled(): Boolean {
        if (!ClearlistNotifications.canPost(context)) return false
        ClearlistNotifications.createChannels(context)
        return manager?.getNotificationChannel(ClearlistNotifications.SHOPPING)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    override fun show(notice: ShoppingNotices.Notice) {
        if (!isEnabled()) return
        try {
            NotificationManagerCompat.from(context).notify(id(notice.kind), build(notice))
        } catch (_: SecurityException) {
            // The permission went between the check and the post.
        }
    }

    override fun dismiss(kind: ShoppingNotices.Kind) {
        NotificationManagerCompat.from(context).cancel(id(kind))
    }

    override fun shownShopping(): ShoppingNotices.Notice? {
        val shown = manager?.activeNotifications?.firstOrNull { it.id == SHOPPING_NOTIFICATION } ?: return null
        return decode(shown.notification.extras)?.takeIf { !it.ending }
    }

    /** The notification for [notice] (public for the tests, which read what it holds). */
    public fun build(notice: ShoppingNotices.Notice): android.app.Notification {
        val text = ShoppingNotice.of(notice.start, notice.state, currencyCode())
        val accent = accent(text.accentColorHex)
        val lines = listOfNotNull(text.text, text.subText, text.extra)
        val builder =
            NotificationCompat
                .Builder(context, ClearlistNotifications.SHOPPING)
                .setSmallIcon(R.drawable.ic_stat_clearlist)
                .setColor(accent)
                .setSubText(text.subText)
                .setContentTitle(text.title)
                .setContentText(text.text)
                .setLargeIcon(ring(text, accent))
                .setTicker(text.accessibilityLabel)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setOngoing(!notice.ending)
                .setRequestPromotedOngoing(!notice.ending)
                .setShortCriticalText(text.chip)
                .addExtras(encode(notice))
                .apply { ClearlistNotifications.openApp(context)?.let(::setContentIntent) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            builder.setStyle(
                NotificationCompat
                    .ProgressStyle()
                    .setProgressSegments(listOf(NotificationCompat.ProgressStyle.Segment(maxOf(text.progressMax, 1)).setColor(accent)))
                    .setProgress(text.progress)
                    .setProgressIndeterminate(text.indeterminate),
            )
        } else {
            builder
                .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
                .setProgress(text.progressMax, text.progress, text.indeterminate)
        }
        if (notice.ending) {
            builder.setTimeoutAfter(ShoppingNotices.LINGER_MILLIS)
        } else {
            text.rows.forEachIndexed { index, row -> builder.addAction(0, row.label, tap(row.item, notice.accountScope, index)) }
        }
        return builder.build()
    }

    /**
     * The list's colour as the app's style draws it (`ListColors.of(hex, style, dark).base`, DESIGN §6.6): Ledger's ink, Tint's
     * and Native's darkened or lightened shades. A colour that doesn't parse is the default blue.
     */
    private fun accent(hex: String): Int {
        val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        return runCatching { ListColors.of(hex, ClearlistStyle.fromRaw(styleRaw()), night).base.toArgb() }.getOrDefault(DEFAULT_ACCENT)
    }

    /** A row's tap: the row's list and item, the state it showed and the account, to [tapReceiver]. */
    private fun tap(
        item: LiveItem,
        accountScope: String,
        index: Int,
    ): PendingIntent {
        val intent =
            Intent(context, tapReceiver)
                .setAction(ShoppingTap.ACTION)
                // One PendingIntent per row: the data tells them apart.
                .setData(Uri.parse("clearlist-shopping://toggle/${item.listId}/${item.id}"))
                .putExtra(ShoppingTap.EXTRA_LIST, item.listId)
                .putExtra(ShoppingTap.EXTRA_ITEM, item.id)
                .putExtra(ShoppingTap.EXTRA_CHECKED, item.isChecked)
                .putExtra(ShoppingTap.EXTRA_ACCOUNT, accountScope)
        return PendingIntent.getBroadcast(context, index + 1, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** iOS's lock-screen ring: the list's colour at 20% all round, the collected part solid, the emoji inside. */
    private fun ring(
        text: ShoppingNotice,
        accent: Int,
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val size = (RING_DP * density).toInt().coerceAtLeast(1)
        val stroke = RING_STROKE_DP * density
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val bounds = RectF(stroke / 2, stroke / 2, size - stroke / 2, size - stroke / 2)
        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = stroke
                strokeCap = Paint.Cap.ROUND
            }
        if (text.indeterminate) {
            canvas.drawCircle(size / 2f, size / 2f, size / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(accent, 0.15f) })
        } else {
            paint.color = withAlpha(accent, 0.2f)
            canvas.drawArc(bounds, 0f, 360f, false, paint)
            val fraction = if (text.progressMax > 0) text.progress.toFloat() / text.progressMax else 0f
            paint.color = accent
            if (fraction > 0f) canvas.drawArc(bounds, -90f, 360f * fraction, false, paint)
        }
        val emoji =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = (if (text.indeterminate) SCAN_EMOJI_DP else EMOJI_DP) * density
                textAlign = Paint.Align.CENTER
            }
        val baseline = size / 2f - (emoji.descent() + emoji.ascent()) / 2
        canvas.drawText(text.emoji, size / 2f, baseline, emoji)
        return bitmap
    }

    private fun withAlpha(
        color: Int,
        alpha: Float,
    ): Int = (color and 0x00FFFFFF) or ((alpha * 255).toInt() shl 24)

    private fun id(kind: ShoppingNotices.Kind): Int =
        when (kind) {
            ShoppingNotices.Kind.SHOPPING -> SHOPPING_NOTIFICATION
            ShoppingNotices.Kind.RECEIPT_SCAN -> RECEIPT_SCAN_NOTIFICATION
        }

    public companion object {
        /**
         * The trip's and the scan's notices, untagged (ClearlistNotifications' notices each have a tag, so their ids
         * never meet these).
         */
        public const val SHOPPING_NOTIFICATION: Int = 3
        public const val RECEIPT_SCAN_NOTIFICATION: Int = 4

        private const val EXTRA_SHOWN = "com.mwbm.clearlist.shopping.shown"
        private const val DEFAULT_ACCENT = 0xFF007AFF.toInt()
        private const val RING_DP = 54f
        private const val RING_STROKE_DP = 5f
        private const val EMOJI_DP = 22f
        private const val SCAN_EMOJI_DP = 26f

        /** What [notice] shows, as its notification's extras keep it. */
        internal fun encode(notice: ShoppingNotices.Notice): Bundle {
            val start = notice.start
            val state = notice.state
            val json =
                JSONObject()
                    .put("listId", start.listId)
                    .put("listName", start.listName)
                    .put("listEmoji", start.listEmoji)
                    .put("totalItems", start.totalItems)
                    .put("accent", start.accentColorHex)
                    .put("mode", start.mode.name)
                    .put("shared", JSONArray(start.sharedListIds))
                    .put("account", notice.accountScope)
                    .put("ending", notice.ending)
                    .put("checked", state.checkedCount)
                    .putOpt("aisle", state.currentAisle)
                    .putOpt("estimate", state.estimatedTotal)
                    .putOpt("aisleProgress", state.aisleProgress)
                    .putOpt("totalAisles", state.totalAisles)
                    .putOpt("found", state.scanItemsFound)
                    .putOpt("store", state.scanStoreName)
                    .putOpt("total", state.totalItems)
                    .putOpt(
                        "items",
                        state.currentAisleItems?.let { items ->
                            JSONArray(
                                items.map {
                                    JSONObject()
                                        .put("id", it.id)
                                        .put("listId", it.listId)
                                        .put("name", it.name)
                                        .put("emoji", it.emoji)
                                        .put("checked", it.isChecked)
                                },
                            )
                        },
                    )
            return Bundle().apply { putString(EXTRA_SHOWN, json.toString()) }
        }

        /** The notice [extras] were encoded from, or null when they aren't one's. */
        internal fun decode(extras: Bundle?): ShoppingNotices.Notice? {
            val text = extras?.getString(EXTRA_SHOWN) ?: return null
            return runCatching {
                val json = JSONObject(text)
                val start =
                    ShoppingLiveStart(
                        listId = json.getString("listId"),
                        listName = json.getString("listName"),
                        listEmoji = json.getString("listEmoji"),
                        totalItems = json.getInt("totalItems"),
                        accentColorHex = json.getString("accent"),
                        mode = ShoppingMode.valueOf(json.getString("mode")),
                        sharedListIds =
                            json.optJSONArray("shared")?.let { array -> (0 until array.length()).map { array.getString(it) } }.orEmpty(),
                    )
                val items =
                    json.optJSONArray("items")?.let { array ->
                        (0 until array.length()).map { index ->
                            val item = array.getJSONObject(index)
                            LiveItem(
                                item.getString("id"),
                                item.getString("listId"),
                                item.getString("name"),
                                item.getString("emoji"),
                                item.getBoolean("checked"),
                            )
                        }
                    }
                val state =
                    ShoppingLiveState(
                        checkedCount = json.getInt("checked"),
                        currentAisle = json.optString("aisle").takeIf { json.has("aisle") },
                        estimatedTotal = json.optDouble("estimate").takeIf { json.has("estimate") },
                        aisleProgress = json.optInt("aisleProgress").takeIf { json.has("aisleProgress") },
                        totalAisles = json.optInt("totalAisles").takeIf { json.has("totalAisles") },
                        scanItemsFound = json.optInt("found").takeIf { json.has("found") },
                        scanStoreName = json.optString("store").takeIf { json.has("store") },
                        currentAisleItems = items,
                        totalItems = json.optInt("total").takeIf { json.has("total") },
                    )
                ShoppingNotices.Notice(start, state, json.getString("account"), json.getBoolean("ending"))
            }.getOrNull()
        }
    }
}

/** A tap on a row of the shopping notification, as its broadcast carries it (iOS `ToggleItemIntent`'s parameters). */
public data class ShoppingTap(
    val listId: String,
    val itemId: String,
    /** The state the row showed: the tap asks for the other (iOS `checked: !isChecked`). */
    val isChecked: Boolean,
    val accountScope: String,
) {
    public companion object {
        public const val ACTION: String = "com.mwbm.clearlist.action.TOGGLE_SHOPPING_ITEM"
        internal const val EXTRA_LIST: String = "listID"
        internal const val EXTRA_ITEM: String = "itemID"
        internal const val EXTRA_CHECKED: String = "isChecked"
        internal const val EXTRA_ACCOUNT: String = "accountScope"

        /** The tap [intent] carries, or null for any other intent. */
        public fun from(intent: Intent): ShoppingTap? {
            if (intent.action != ACTION || !intent.hasExtra(EXTRA_CHECKED)) return null
            return ShoppingTap(
                listId = intent.getStringExtra(EXTRA_LIST) ?: return null,
                itemId = intent.getStringExtra(EXTRA_ITEM) ?: return null,
                isChecked = intent.getBooleanExtra(EXTRA_CHECKED, false),
                accountScope = intent.getStringExtra(EXTRA_ACCOUNT) ?: return null,
            )
        }
    }
}
