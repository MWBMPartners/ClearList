package com.mwbm.clearlist.core.data.ask

import com.mwbm.clearlist.core.featureslogic.AskConsent
import com.mwbm.clearlist.core.featureslogic.AskRouting
import com.mwbm.clearlist.core.featureslogic.AskText
import com.mwbm.clearlist.core.featureslogic.AskWord
import com.mwbm.clearlist.core.featureslogic.ItemNameSplitting
import com.mwbm.clearlist.core.featureslogic.ListAdd
import com.mwbm.clearlist.core.featureslogic.NativeCommand
import com.mwbm.clearlist.core.network.AskClient
import com.mwbm.clearlist.core.network.AskFailure
import com.mwbm.clearlist.core.network.AskStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

// "Add or ask anything…" on V2's Home (ClearList V2 P5-1; iOS `AskHome`, ViewsHomeAsk.swift): plain words are added as quick
// add adds them; a command `NativeCommand` understands is carried out here, with no network; anything else opens Ask
// ClearList, only while `status` says it is there.

public class AskHome(
    private val actions: AskActions,
    /** Null while signed out: then there is no Ask. */
    private val client: () -> AskClient?,
    private val ledger: (scope: String) -> AskAppliedLedger,
) {
    private val statusFlow = MutableStateFlow<AskStatus?>(null)
    public val status: StateFlow<AskStatus?> = statusFlow.asStateFlow()

    private val cardFlow = MutableStateFlow<AskCommandCard?>(null)
    public val card: StateFlow<AskCommandCard?> = cardFlow.asStateFlow()

    private val sessionFlow = MutableStateFlow<AskSession?>(null)
    public val session: StateFlow<AskSession?> = sessionFlow.asStateFlow()

    private val openFlow = MutableStateFlow<UUID?>(null)

    /** A list a command asked to open; the screen says when it has ([opened]). */
    public val openRequest: StateFlow<UUID?> = openFlow.asStateFlow()

    private val receiptsFlow = MutableStateFlow<AskCommandCard.Press.Receipts?>(null)

    /** Receipts to open over Home; the screen says when it has ([receiptsOpened]). */
    public val receiptsRequest: StateFlow<AskCommandCard.Press.Receipts?> = receiptsFlow.asStateFlow()

    private val commands = AskCommands(actions)
    private val receipts = AskReceipts(actions)

    /** The keyboard stays for the next item, but not over an answer (iOS `keepsTyping`). */
    public val keepsTyping: Boolean
        get() = cardFlow.value?.rows.isNullOrEmpty() && sessionFlow.value == null && receiptsFlow.value == null

    public val available: Boolean get() = AskConsent.offersAsk(statusFlow.value)

    public fun opened() {
        openFlow.value = null
    }

    public fun receiptsOpened() {
        receiptsFlow.value = null
    }

    /** The account changed: nothing of the last one stays on screen. */
    public fun reset() {
        statusFlow.value = null
        cardFlow.value = null
        sessionFlow.value = null
        openFlow.value = null
        receiptsFlow.value = null
    }

    public suspend fun refresh() {
        val client = client()
        if (client == null) {
            statusFlow.value = null
            return
        }
        val account = actions.accountScope
        val status =
            try {
                client.status()
            } catch (_: AskFailure) {
                null
            }
        // The account's private lists, before Ask can be opened.
        if (actions.accountScope == account && AskConsent.offersAsk(status)) actions.readLocks(client)
        if (actions.accountScope == account) statusFlow.value = status
    }

    // The box

    /** Return in the box. True clears the field. [listId] is the list the box shows. */
    public suspend fun submit(
        text: String,
        listId: UUID,
        /** Dictated words that are no command are each an item, as dictation on a list adds them. */
        spoken: Boolean = false,
    ): Boolean {
        val records = actions.read()
        actions.bookingMove(records, text)?.let { move ->
            val add = AskCommandCard.Button(AskText(AskWord.ADD_AS_ITEM), AskCommandCard.Press.AddAsItem)
            cardFlow.value = move.copy(buttons = move.buttons + add)
            return true
        }
        val input = actions.commandInput(records, text, listId)
        val outcome = NativeCommand.read(input)
        if (AskRouting.mayBeReceipts(outcome)) {
            receipts.result(text, available)?.let {
                show(it, text)
                return true
            }
        }
        when (val route = AskRouting.route(text, outcome, available)) {
            AskRouting.Route.Add -> return addPlain(if (spoken) ItemNameSplitting.names(text) else listOf(text), listId)
            AskRouting.Route.Ask -> ask(text)
            is AskRouting.Route.Command -> {
                run(route.outcome, listId, chosen = false)
                offerAsItem(text, route.outcome)
            }
        }
        return true
    }

    /** The Ask button: what the person's own receipts answer needs no AI. */
    public suspend fun askFirst(text: String): Boolean {
        val found = receipts.result(text, askAvailable = true)
        if (found == null || found.opens) return ask(text)
        show(found, text)
        return true
    }

    private fun show(
        found: AskReceipts.Found,
        text: String,
    ) {
        val add = AskCommandCard.Button(AskText(AskWord.ADD_AS_ITEM), AskCommandCard.Press.AddAsItem)
        cardFlow.value = found.card.copy(text = text, buttons = found.card.buttons + add)
        // Only what is seen changes, and Back undoes it: it just opens.
        if (found.opens) receiptsFlow.value = AskCommandCard.Press.Receipts()
    }

    /** Quick add, as it has always worked (a typed amount), with an Undo. */
    public suspend fun addPlain(
        text: String,
        listId: UUID,
        /** Dictated: each thing said is an item. */
        spoken: Boolean = false,
    ): Boolean = addPlain(if (spoken) ItemNameSplitting.names(text) else listOf(text), listId)

    /** Each name as an item, with one Undo for them all. */
    private suspend fun addPlain(
        names: List<String>,
        listId: UUID,
    ): Boolean {
        val list = actions.read().list(listId) ?: return false
        val items =
            names.filter { it.isNotBlank() }.map { name ->
                val typed = ListAdd.typed(name, list)
                typed?.let { NativeCommand.NewItem(it.name, it.quantity, it.unit) } ?: NativeCommand.NewItem(name.trim())
            }
        if (items.isEmpty()) return false
        val applied = actions.add(items, list, typed = true) as? AskApplied.Done ?: return false
        show(commands.applied(applied))
        return true
    }

    /** A booking's card under the box, tapped. */
    public suspend fun move(
        itemId: String,
        tripId: String,
    ) {
        val card = cardFlow.value ?: return
        // Taken off first, so a second tap finds no button.
        cardFlow.value = card.copy(buttons = emptyList())
        val result = commands.applied(actions.moveBooking(itemId, tripId))
        if (result is AskCommands.Result.Card) cardFlow.value = result.card.copy(text = card.text)
    }

    /**
     * False when Ask can't open: the words stay in the box. [pickedIds] are records already chosen; [composes] opens the
     * field with the words in it, and nothing is prepared until the person says.
     */
    public fun ask(
        text: String,
        pickedIds: List<String> = emptyList(),
        composes: Boolean = false,
    ): Boolean {
        val status = statusFlow.value ?: return false
        val client = client() ?: return false
        if (!available) return false
        cardFlow.value = null
        sessionFlow.value =
            AskSession(text, status, client, actions, ledger(actions.accountScope), pickedIds, composes) { statusFlow.value = it }
        return true
    }

    public fun closeSession() {
        sessionFlow.value = null
    }

    /** Words that were read as something else can still be an item. Adding commands already are. */
    private fun offerAsItem(
        text: String,
        outcome: NativeCommand.Outcome,
    ) {
        if (outcome is NativeCommand.Outcome.Add) return
        if (outcome is NativeCommand.Outcome.Choose &&
            (outcome.reason == NativeCommand.ChoiceReason.LIST || outcome.reason == NativeCommand.ChoiceReason.SPLIT)
        ) {
            return
        }
        // Opening happens at once; the card waits on Home for when the person comes back.
        val card = cardFlow.value ?: AskCommandCard(AskText(AskWord.OPENED))
        cardFlow.value =
            card.copy(
                text = text,
                buttons = card.buttons + AskCommandCard.Button(AskText(AskWord.ADD_AS_ITEM), AskCommandCard.Press.AddAsItem),
            )
    }

    /** A button on the card, run. [boxListId] is the list the box shows. */
    public suspend fun run(
        outcome: NativeCommand.Outcome,
        boxListId: UUID?,
        chosen: Boolean = true,
    ) {
        val text = cardFlow.value?.text.orEmpty()
        when (val result = commands.result(outcome, boxListId, chosen)) {
            is AskCommands.Result.Open -> {
                cardFlow.value = null
                openFlow.value = result.listId
            }
            is AskCommands.Result.Card -> cardFlow.value = result.card.copy(text = text)
        }
    }

    public suspend fun undo() {
        val card = cardFlow.value ?: return
        val undo = card.undo ?: return
        // Taken off first, so a second tap finds nothing to undo.
        cardFlow.value = card.copy(undo = null)
        cardFlow.value = AskCommandCard(undo())
    }

    /** The other reading of an "and": take the first back and add that. */
    public suspend fun instead(
        items: List<NativeCommand.NewItem>,
        listId: UUID,
    ) {
        val card = cardFlow.value ?: return
        val undo = card.undo ?: return
        cardFlow.value = card.copy(undo = null, buttons = emptyList())
        undo()
        val list = actions.read().list(listId) ?: return
        show(commands.applied(actions.add(items, list, typed = true)))
    }

    public fun dismissCard() {
        cardFlow.value = null
    }

    /** Notifications are off, so the reminder on the card won't ring. */
    public fun notificationsRefused() {
        val card = cardFlow.value?.takeIf { it.needsNotifications } ?: return
        cardFlow.value =
            card.copy(
                needsNotifications = false,
                rows = card.rows + AskCommandCard.Row(AskText(AskWord.NOTIFICATIONS_OFF)),
            )
    }

    public fun notificationsAllowed() {
        cardFlow.value = cardFlow.value?.copy(needsNotifications = false)
    }

    private fun show(result: AskCommands.Result) {
        if (result is AskCommands.Result.Card) cardFlow.value = result.card
    }
}
