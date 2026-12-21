package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.AppGroupInboxError
import com.mwbm.clearlist.core.featureslogic.ClearlistIntentError
import com.mwbm.clearlist.core.network.DeepLink
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine

/** An intent's reply as the app shows it: the intent's title and iOS's words. */
public data class ShortcutReply(
    val title: String,
    val message: String,
    /** Shown for a moment: the intent opened a list as its answer (iOS `openAppWhenRun`). */
    val isBrief: Boolean = false,
)

/** Runs a shortcut link ([DeepLink.Shortcut]); [NONE] ignores them. */
public fun interface ShortcutLinks {
    public suspend fun run(link: DeepLink.Shortcut)

    public companion object {
        public val NONE: ShortcutLinks = ShortcutLinks { }
    }
}

/**
 * A launcher shortcut or App Action that opened the app (iOS: Siri or the Shortcuts app running an App Intent): its
 * intent runs ([ClearlistIntents]) and the reply shows as Siri shows iOS's dialog, in an alert ([reply]), or for a
 * moment for Start Shopping, whose answer is the list it opens. A refusal shows the same way, in iOS's words. Export
 * Analytics Data's JSON goes to the share sheet ([export]), where iOS's Shortcuts action hands it to the next action.
 * A link naming no intent the app knows, or missing a parameter its intent needs, does nothing. Use from the main thread.
 */
public class ShortcutRunner(
    private val intents: ClearlistIntents,
) : ShortcutLinks {
    private val mutableReply = MutableStateFlow<ShortcutReply?>(null)
    private val mutableExport = MutableStateFlow<String?>(null)

    /** The reply to show, until [replyShown]. */
    public val reply: StateFlow<ShortcutReply?> get() = mutableReply.asStateFlow()

    /** The AI export to hand to the share sheet, until [exportShared]. */
    public val export: StateFlow<String?> get() = mutableExport.asStateFlow()

    public fun replyShown() {
        mutableReply.value = null
    }

    public fun exportShared() {
        mutableExport.value = null
    }

    override suspend fun run(link: DeepLink.Shortcut) {
        val request = AppIntentRequest.of(link) ?: return
        val intent = request.intent
        val reply =
            try {
                intents.perform(request)
            } catch (e: AiPermissionException) {
                return show(intent, e)
            } catch (e: ClearlistIntentError) {
                return show(intent, e)
            } catch (e: AppGroupInboxError) {
                return show(intent, e)
            }
        val value = reply.value
        if (!value.isNullOrEmpty()) {
            mutableExport.value = value
        } else {
            mutableReply.value = ShortcutReply(intent.title, reply.dialog, isBrief = true)
        }
    }

    /** iOS shows a thrown error's description in the intent's place. */
    private fun show(
        intent: AppIntent,
        error: Exception,
    ) {
        mutableReply.value = ShortcutReply(intent.title, error.message.orEmpty(), isBrief = true)
    }
}

/**
 * The launcher's shortcuts (iOS's App Shortcuts, AppIntentsShortcutsProvider.swift, which Spotlight offers): Start
 * Shopping is static (`shortcuts.xml`), as its intent needs no permission; the other App Shortcuts that need nothing
 * said ([DYNAMIC]) are published while AI & Automation allows their intents, which iOS refuses otherwise, and a copy
 * pinned to the home screen is turned off meanwhile, saying why in iOS's words. The ones that need words (an item, a
 * list's name, a destination) are App Actions only.
 */
public object AppShortcuts {
    public val STATIC: List<AppIntent> = listOf(AppIntent.START_SHOPPING)

    public val DYNAMIC: List<AppIntent> = listOf(AppIntent.READ_GROCERY_LIST, AppIntent.GROCERY_COUNT, AppIntent.GROCERY_SPENDING)

    /** Each of [DYNAMIC] with why it's off now (null while it's allowed), then again as AI & Automation changes. */
    public fun refusals(ai: AiSettings): Flow<Map<AppIntent, String?>> =
        combine(DYNAMIC.map { ai.refusalFlow(it.permissions, requireNotNull(it.action)) }) { refusals -> DYNAMIC.zip(refusals).toMap() }
}
