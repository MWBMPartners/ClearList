package com.mwbm.clearlist.core.data.ask

import com.mwbm.clearlist.core.featureslogic.AskDate
import com.mwbm.clearlist.core.featureslogic.AskText
import com.mwbm.clearlist.core.featureslogic.AskWord
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptAmount
import com.mwbm.clearlist.core.featureslogic.ReceiptSearch
import com.mwbm.clearlist.core.featureslogic.record

// What Home shows for words about receipts (the owner, 25 December 2026; iOS ServicesAskReceipts.swift): `ReceiptSearch`
// reads them on this device and the answer is the receipts' own information, never a photo (none is kept). Nothing is sent
// and no AI is used.

public class AskReceipts(
    private val actions: AskActions,
) {
    public data class Found(
        val card: AskCommandCard,
        /** The Receipts page itself is what was asked for. */
        val opens: Boolean = false,
    )

    /** Null when it isn't about receipts, or Ask ClearList may know better. */
    public suspend fun result(
        text: String,
        askAvailable: Boolean,
    ): Found? {
        val question = ReceiptSearch.read(text, actions.today(), actions.firstWeekday()) ?: return null
        val stored = actions.receipts()
        val receipts = stored.associateBy { it.id.toString() }
        val answer = ReceiptSearch.answer(question, stored.map { it.record(actions.deviceZone()) }) ?: return null
        val money = actions.money()

        fun about(title: AskText) = about(title, question, answer)
        val all =
            AskCommandCard.Button(
                AskText(AskWord.OPEN_RECEIPTS),
                AskCommandCard.Press.Receipts(question.words.joinToString(" ")),
            )

        return when (answer) {
            ReceiptSearch.Answer.Page -> Found(AskCommandCard(AskText(AskWord.RECEIPTS_OPENED)), opens = true)

            is ReceiptSearch.Answer.Nothing ->
                if (!answer.known && askAvailable && !question.saysReceipt) {
                    null
                } else {
                    Found(AskCommandCard(about(AskText(AskWord.RECEIPTS_NONE)), buttons = listOf(all)))
                }

            is ReceiptSearch.Answer.Found -> {
                val found = answer.ids.mapNotNull(receipts::get)
                when (found.size) {
                    0 -> null
                    1 -> Found(card(found[0], money))
                    else ->
                        Found(
                            AskCommandCard(
                                about(AskText.of(AskWord.RECEIPTS_COUNT, found.size)),
                                rows(found, money),
                                listOf(all),
                            ),
                        )
                }
            }

            is ReceiptSearch.Answer.Spent -> {
                val found = answer.from.mapNotNull(receipts::get)
                val counted =
                    if (found.size == 1) {
                        AskText(AskWord.RECEIPTS_ON_ONE)
                    } else {
                        AskText.of(AskWord.RECEIPTS_ADDED_UP, found.size)
                    }
                // What was counted, when it was only some lines: "milk" is also in "Milk Chocolate".
                val lines = if (answer.items.isEmpty()) emptyList() else lineRows(answer.items, money)
                Found(
                    AskCommandCard(
                        about(AskText.of(AskWord.RECEIPTS_SPENT, money(answer.total))),
                        listOf(AskCommandCard.Row(counted)) + lines + rows(found, money),
                        listOf(all),
                    ),
                )
            }

            is ReceiptSearch.Answer.Bought ->
                Found(
                    AskCommandCard(
                        about(AskText(AskWord.RECEIPTS_BOUGHT)),
                        listOf(AskCommandCard.Row(AskText.of(AskWord.RECEIPTS_FROM, answer.from.size))) + lineRows(answer.lines, money),
                        listOf(all),
                    ),
                )

            is ReceiptSearch.Answer.Named -> {
                val receipt = receipts[answer.on] ?: return null
                val line = answer.line
                val price = question.kind == ReceiptSearch.Question.Kind.PRICE
                val day = AskDate(receipt.receiptDate)
                val title =
                    if (price) {
                        AskText.of(AskWord.RECEIPTS_PRICE, line.name, money(line.each))
                    } else {
                        AskText.of(AskWord.RECEIPTS_LAST_BOUGHT, line.name, day)
                    }
                val cost =
                    when {
                        line.quantity > 1 ->
                            AskCommandCard.Row(
                                AskText.of(AskWord.RECEIPTS_QUANTITY, line.quantity, money(line.each)),
                                amount = money(line.total),
                            )
                        price -> null
                        else -> AskCommandCard.Row(AskText(AskWord.RECEIPTS_IT_COST), amount = money(line.total))
                    }
                Found(
                    AskCommandCard(
                        title,
                        listOfNotNull(cost, AskCommandCard.Row(shopDay(receipt), receiptId = receipt.id)),
                        listOf(open(receipt)),
                    ),
                )
            }
        }
    }

    /** "… at “tesco” in November 2026". */
    private fun about(
        title: AskText,
        question: ReceiptSearch.Question,
        answer: ReceiptSearch.Answer,
    ): AskText {
        var text = title

        fun add(
            word: AskWord,
            words: List<String>,
        ) {
            if (words.isNotEmpty()) text = AskText.of(word, text, words.joinToString(" "))
        }
        // Where the words didn't say which, what was found does: a shop's receipts, or some lines of them.
        val any =
            when (answer) {
                is ReceiptSearch.Answer.Spent -> if (answer.items.isEmpty()) AskWord.RECEIPTS_AT else AskWord.RECEIPTS_ON
                is ReceiptSearch.Answer.Bought -> AskWord.RECEIPTS_AT
                else -> AskWord.RECEIPTS_FOR
            }
        add(any, question.any)
        add(if (question.kind == ReceiptSearch.Question.Kind.SPENT) AskWord.RECEIPTS_ON else AskWord.RECEIPTS_FOR, question.item)
        add(AskWord.RECEIPTS_AT, question.store)
        question.span?.let { text = AskText.of(AskWord.RECEIPTS_WHEN, text, it.words) }
        return text
    }

    private fun shopDay(receipt: Receipt) = AskText.of(AskWord.RECEIPTS_SHOP_DAY, receipt.storeName, AskDate(receipt.receiptDate))

    private fun open(receipt: Receipt) =
        AskCommandCard.Button(
            AskText(AskWord.OPEN_RECEIPT),
            AskCommandCard.Press.Receipts(receiptId = receipt.id),
            prominent = true,
        )

    private fun rows(
        receipts: List<Receipt>,
        money: (Double) -> String,
    ): List<AskCommandCard.Row> = limited(receipts.map { AskCommandCard.Row(shopDay(it), amount = money(it.total), receiptId = it.id) })

    private fun lineRows(
        lines: List<ReceiptSearch.Line>,
        money: (Double) -> String,
    ): List<AskCommandCard.Row> =
        limited(
            lines.map {
                val words =
                    if (it.quantity > 1) AskText.of(AskWord.RECEIPTS_QUANTITY, it.quantity, it.name) else AskText.plain(it.name)
                AskCommandCard.Row(words, amount = money(it.total))
            },
        )

    private fun limited(rows: List<AskCommandCard.Row>): List<AskCommandCard.Row> {
        val limit = AskCommands.ROW_LIMIT
        return if (rows.size <= limit) {
            rows
        } else {
            rows.take(limit) + AskCommandCard.Row(AskText.of(AskWord.AND_MORE, rows.size - limit))
        }
    }

    /** Everything one receipt says. */
    private fun card(
        receipt: Receipt,
        money: (Double) -> String,
    ): AskCommandCard {
        val record = receipt.record(actions.deviceZone())
        val rows = lineRows(record.lines, money).toMutableList()

        fun total(
            word: AskWord,
            value: Double,
        ) {
            rows += AskCommandCard.Row(AskText(word), amount = money(value))
        }
        ReceiptAmount.sanitized(receipt.subtotal)?.let { total(AskWord.RECEIPTS_SUBTOTAL, it) }
        ReceiptAmount.sanitized(receipt.tax)?.let { total(AskWord.RECEIPTS_TAX, it) }
        total(AskWord.RECEIPTS_TOTAL, record.total)
        for ((word, text) in listOf(
            AskWord.RECEIPTS_PAID to receipt.paymentMethod,
            AskWord.RECEIPTS_ADDRESS to receipt.storeAddress,
            AskWord.RECEIPTS_NOTES to receipt.notes,
        )) {
            if (!text.isNullOrEmpty()) rows += AskCommandCard.Row(AskText.of(word, text))
        }
        return AskCommandCard(shopDay(receipt), rows, listOf(open(receipt)))
    }
}
