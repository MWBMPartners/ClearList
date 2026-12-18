package com.mwbm.clearlist.feature.bills

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.data.BillStoreError
import com.mwbm.clearlist.core.data.PaymentHandles
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.BalanceContext
import com.mwbm.clearlist.core.featureslogic.BalanceRow
import com.mwbm.clearlist.core.featureslogic.BalanceText
import com.mwbm.clearlist.core.featureslogic.PartyKey
import com.mwbm.clearlist.core.featureslogic.PaymentLinks
import com.mwbm.clearlist.core.featureslogic.PaymentProvider
import com.mwbm.clearlist.core.featureslogic.SettleUpForm
import com.mwbm.clearlist.core.network.ErrorText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

// Settle Up (holiday plan M8, docs/plans/designs/M8-balances.md §9.4): record that a debt was paid, in part or in full, in its own
// currency or all currencies between two people at once; open the payee's Monzo, PayPal or Revolut link. A payment to another member
// waits for them to confirm it ("Mark as Sent"); one that counts at once (they're a guest or have left, you're the one receiving, or
// it's a personal list) is "Mark as Paid". iOS: ViewsSettleUpSheet.swift.

/** What Settle Up reads beyond the Balances page's context: the payee's links, and whether the server has payments. */
@HiltViewModel
public class SettleUpViewModel
    @Inject
    constructor(
        private val env: BalancesEnvironment,
    ) : ViewModel() {
        private val linksState = MutableStateFlow<Map<String, PaymentHandles>?>(null)
        private var loaded = false

        /** The payees' links of the list, once read (null: not yet, or none could be). */
        public val links: StateFlow<Map<String, PaymentHandles>?> = linksState

        /** False once the server said it has no payment links. */
        public val linksAvailable: StateFlow<Boolean?> =
            MutableStateFlow<Boolean?>(null).also { holder ->
                viewModelScope.launch { env.linksAvailable.collect { holder.value = it } }
            }

        /** False once the server is known to lack M8's payments. */
        public val balancesAvailable: StateFlow<Boolean?> =
            MutableStateFlow<Boolean?>(null).also { holder ->
                viewModelScope.launch { env.balancesAvailable.collect { holder.value = it } }
            }

        /** The sheet opened: a shared scope's links are read (iOS `load`, :132-137). */
        public fun load(
            shared: Boolean,
            linksRoot: UUID?,
        ) {
            if (loaded) return
            loaded = true
            if (shared && linksRoot != null) viewModelScope.launch { linksState.update { env.links(linksRoot) } }
        }

        /** Records [plan] on [listId] through the scope's store; the stores' refusals are thrown as [BillStoreError]. */
        public suspend fun record(
            plan: com.mwbm.clearlist.core.featureslogic.SettlementPlan,
            listId: UUID?,
            shared: Boolean,
        ) {
            env.store(shared).record(plan, listId)
        }
    }

/** A provider's link, built and waiting for its confirmation (iOS `PendingLink`). */
private data class PendingLink(
    val provider: PaymentProvider,
    val url: String,
    val payee: String,
    val amountText: String,
)

private const val RETURN_WINDOW_MINUTES = 30L

/** Settle Up for [row] as a sheet over the Balances screen (iOS `SettleUpSheet`). */
@Composable
internal fun SettleUpSheet(
    context: BalanceContext,
    row: BalanceRow,
    linksRoot: UUID?,
    onDismiss: () -> Unit,
) {
    val owner = rememberBillShowing()
    val viewModel = hiltViewModel<SettleUpViewModel>(owner, key = "settle-up")
    val links by viewModel.links.collectAsStateWithLifecycle()
    val linksAvailable by viewModel.linksAvailable.collectAsStateWithLifecycle()
    val balances by viewModel.balancesAvailable.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.load(context.isShared, linksRoot) }
    SettleUpContent(
        context,
        row,
        links,
        linksAvailable,
        balances,
        record = { plan -> viewModel.record(plan, context.recordListId, context.isShared) },
        onDismiss = onDismiss,
    )
}

/** The sheet over what it reads: the payee's [links], whether the server has them and payments, and [record]. */
@Composable
internal fun SettleUpContent(
    context: BalanceContext,
    row: BalanceRow,
    links: Map<String, PaymentHandles>?,
    linksAvailable: Boolean?,
    balances: Boolean?,
    record: suspend (com.mwbm.clearlist.core.featureslogic.SettlementPlan) -> Unit,
    onDismiss: () -> Unit,
    /** "Settle Everything in GBP" is on as the sheet opens (a screenshot's). */
    initialConvert: Boolean = false,
) {
    val locale = LocalLocale.current.platformLocale
    val initial = remember { PaymentLinks.amountText(remainingOf(context, row), row.currency) }
    var amountText by rememberSaveable { mutableStateOf(initial) }
    var convert by rememberSaveable { mutableStateOf(initialConvert) }
    var linkChoice by remember { mutableStateOf<PendingLink?>(null) }
    var openedLink by remember { mutableStateOf<PendingLink?>(null) }
    var openedAt by remember { mutableStateOf<Instant?>(null) }
    var showReturnPrompt by rememberSaveable { mutableStateOf(false) }
    var copied by rememberSaveable { mutableStateOf<String?>(null) }
    var errorMessage by rememberSaveable { mutableStateOf<String?>(null) }
    // A payment is on its way to the store: a second tap before the sheet closes records nothing more (the M8 milestone review:
    // the store call suspends, so a double tap recorded a personal payment twice; iOS records synchronously, then dismisses).
    var recording by remember { mutableStateOf(false) }
    val androidContext = LocalContext.current
    val scope = rememberCoroutineScope()
    val form = SettleUpForm(context, row, amountText, convert, locale)
    val recordOnce: (com.mwbm.clearlist.core.featureslogic.SettlementPlan, () -> Unit) -> Unit = { plan, done ->
        if (!recording) {
            recording = true
            scope.launch {
                try {
                    record(plan)
                    done()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    recording = false
                    errorMessage = ErrorText.message(failure)
                }
            }
        }
    }
    // The person comes back from the provider's app: the "Did you pay" prompt, within 30 minutes (iOS `scenePhase`, :95-99).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val at = openedAt
        if (at != null && openedLink != null && Duration.between(at, Instant.now()) < Duration.ofMinutes(RETURN_WINDOW_MINUTES)) {
            openedAt = null
            showReturnPrompt = true
        }
    }
    val balancesUnavailable = context.isShared && balances == false
    BillSheet(onDismiss) { close ->
        val recordNow: () -> Unit = { form.plan()?.let { plan -> recordOnce(plan, close) } }
        SheetBar(
            stringResource(R.string.balances_settle_up),
            BAR_HEIGHT,
            BAR_CENTRE,
            leading = {
                SheetButton(
                    stringResource(R.string.bill_cancel),
                    barButtonText(),
                    Modifier.testTag(BalanceTags.SETTLE_CANCEL),
                    onClick = close,
                )
            },
        )
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            FormSections(
                listOfNotNull(
                    headerSection(form),
                    amountSection(form, amountText, { amountText = it }, convert, { convert = it }),
                    paySection(form, links, linksAvailable, balancesUnavailable, copied, onLink = { linkChoice = it }, onCopy = { text ->
                        copyAmount(androidContext, text)
                        copied = text
                    }),
                    markSection(form, balancesUnavailable, recordNow),
                ),
            )
            SettleFooter(context.compliance)
            Spacer(Modifier.height(32.dp))
        }
        NavigationBarClearance()
    }
    linkChoice?.let { link ->
        Prompt(
            stringResource(R.string.settle_open_title, link.provider.domain),
            onDismiss = { linkChoice = null },
            buttons = {
                PromptButton(stringResource(R.string.bill_cancel), { linkChoice = null })
                PromptButton(stringResource(R.string.settle_open, link.provider.domain), {
                    linkChoice = null
                    openedLink = link
                    openedAt = Instant.now()
                    openLink(androidContext, link.url)
                }, bold = true)
            },
        ) {
            PromptMessage(
                if (link.provider == PaymentProvider.REVOLUT) {
                    stringResource(R.string.settle_open_message_revolut, link.payee, link.amountText)
                } else {
                    stringResource(R.string.settle_open_message, link.payee, link.amountText, link.provider.displayName)
                },
            )
        }
    }
    if (showReturnPrompt) {
        openedLink?.let { link ->
            Prompt(
                stringResource(R.string.settle_did_you_pay, link.payee, link.amountText),
                onDismiss = { showReturnPrompt = false },
                buttons = {
                    PromptButton(stringResource(R.string.settle_not_yet), { showReturnPrompt = false })
                    PromptButton(
                        stringResource(if (form.waits) R.string.settle_mark_sent else R.string.settle_mark_paid),
                        {
                            showReturnPrompt = false
                            form.plan()?.let { plan -> recordOnce(plan, onDismiss) }
                        },
                        bold = true,
                    )
                },
            ) {}
        }
    }
    errorMessage?.let { message ->
        Prompt(
            stringResource(R.string.balances_error_title),
            onDismiss = { errorMessage = null },
            buttons = { PromptButton(stringResource(R.string.bill_ok), { errorMessage = null }, bold = true) },
        ) { PromptMessage(message) }
    }
}

private fun remainingOf(
    context: BalanceContext,
    row: BalanceRow,
): Long =
    com.mwbm.clearlist.core.featureslogic.BalanceRowState
        .remaining(row, context.ledger)

private fun openLink(
    context: Context,
    url: String,
) {
    // Revolut and PayPal links open the provider's own app or website (iOS `openURL`).
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // Nothing opens it: the person is still on the sheet.
    }
}

private fun copyAmount(
    context: Context,
    text: String,
) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(text, text))
}

// Sections (iOS :152-296)

@Composable
private fun headerSection(form: SettleUpForm): FormSection {
    val context = form.context
    val title = BalanceText.settleTitle(form.payerKey, form.payeeKey, context.names, context.ledger)
    return FormSection(
        null,
        listOf { position ->
            FormRow(position) {
                BasicText(
                    title,
                    Modifier.testTag(BalanceTags.SETTLE_TITLE).semantics { heading() },
                    style = billText(AppTextStyle.TITLE3, ClearlistTheme.colors.text, FontWeight.SemiBold),
                )
            }
        },
    )
}

@Composable
private fun amountSection(
    form: SettleUpForm,
    amountText: String,
    onAmount: (String) -> Unit,
    convert: Boolean,
    onConvert: (Boolean) -> Unit,
): FormSection {
    val colors = ClearlistTheme.colors
    // Errors as orange text (house rule): the system red was 3.6:1 on a form row.
    val warning = WarningText.color()
    val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
    val converting = form.converting
    val locale = form.locale
    if (converting != null) {
        for (code in converting.amounts.keys.sorted()) {
            val part = BalanceText.part(converting, code, locale) ?: continue
            rows +=
                { position ->
                    FormRow(position, Modifier.testTag(BalanceTags.settlePart(code))) { BasicText(part, style = formBody(colors.text)) }
                }
        }
        rows +=
            { position ->
                FormRow(position, Modifier.testTag(BalanceTags.SETTLE_TOTAL)) {
                    BasicText(
                        BalanceText.planTotal(converting, locale),
                        style = formBody(colors.text).copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        form.context.table?.let { table ->
            rows +=
                { position ->
                    FormRow(position) {
                        BasicText(BalanceText.rates(table, locale), style = billText(AppTextStyle.FOOTNOTE, colors.textSecondary))
                    }
                }
        }
    } else {
        val limit = BalanceText.amountLimit(form.remaining, form.row.currency, locale)
        val amountLabel = stringResource(R.string.settle_amount)
        val placeholder = stringResource(R.string.settle_amount_placeholder)
        rows +=
            { position ->
                FormRow(position) {
                    BasicText(amountLabel, style = formBody(colors.text))
                    Spacer(Modifier.width(8.dp))
                    BillTextField(
                        amountText,
                        onAmount,
                        placeholder,
                        Modifier
                            .weight(1f)
                            .testTag(BalanceTags.SETTLE_AMOUNT)
                            .semantics {
                                contentDescription = amountLabel
                                // The rule it broke, read with the field (§9.9).
                                if (!form.amountInRange) stateDescription = limit
                            },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        textAlign = TextAlign.End,
                    )
                }
            }
        if (!form.amountInRange) {
            rows += { position -> FormRow(position) { BasicText(limit, style = billText(AppTextStyle.FOOTNOTE, warning)) } }
        }
        if (form.tooLarge) {
            rows +=
                { position ->
                    FormRow(position) {
                        BasicText(BillStoreError.PaymentTooLarge().message.orEmpty(), style = billText(AppTextStyle.FOOTNOTE, warning))
                    }
                }
        }
    }
    form.convertedPlan?.let { plan ->
        rows +=
            { position ->
                FormToggleRow(
                    position,
                    BalanceText.convertToggle(form.context.home),
                    convert,
                    onConvert,
                    // The toggle's value reads its state, then the total (§9.9): a state description replaces TalkBack's On/Off.
                    Modifier.testTag(BalanceTags.SETTLE_CONVERT).semantics {
                        stateDescription = BalanceText.convertValue(plan, convert, locale)
                    },
                )
            }
    }
    return FormSection(null, rows)
}

/** Pay With (§9.4): only when I'm paying and the payee has links, or to say they have none; nothing otherwise. */
@Composable
private fun paySection(
    form: SettleUpForm,
    links: Map<String, PaymentHandles>?,
    linksAvailable: Boolean?,
    balancesUnavailable: Boolean,
    copied: String?,
    onLink: (PendingLink) -> Unit,
    onCopy: (String) -> Unit,
): FormSection? {
    val context = form.context
    val names = context.names
    if (balancesUnavailable || !names.isMe(form.payerKey)) return null
    val target = form.payAmount ?: return null
    val (minor, currency) = target
    val payeeId = PartyKey.userId(form.payeeKey)
    val handles = payeeId?.let { links?.get(it) }
    val colors = ClearlistTheme.colors
    val payee = names.name(form.payeeKey, context.ledger)
    val header = stringResource(R.string.settle_pay_with)
    if (handles != null && !handles.isEmpty) {
        val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
        for (provider in handles.providers.filter { it.isOffered(currency) }) {
            val label = stringResource(R.string.settle_pay_label, provider.displayName, provider.domain)
            rows +=
                { position ->
                    FormRow(
                        position,
                        Modifier
                            .testTag(BalanceTags.settlePay(provider.raw))
                            .clickable(role = Role.Button) {
                                val handle = handles[provider]
                                val url = handle?.let { PaymentLinks.url(provider, it, minor, currency) }
                                if (url != null) {
                                    onLink(PendingLink(provider, url, payee, MinorUnits.text(minor, currency, form.locale)))
                                }
                            }.clearAndSetSemantics {
                                contentDescription = label
                                role = Role.Button
                            },
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            BasicText(provider.displayName, style = formBody(colors.text))
                            BasicText(provider.domain, style = billText(AppTextStyle.FOOTNOTE, colors.textSecondary))
                        }
                    }
                }
        }
        val copyAmountLabel = stringResource(R.string.settle_copy_amount)
        rows +=
            { position ->
                FormRow(
                    position,
                    Modifier
                        .testTag(
                            BalanceTags.SETTLE_COPY_AMOUNT,
                        ).clickable(role = Role.Button) { onCopy(PaymentLinks.amountText(minor, currency)) },
                ) {
                    BillSymbol("doc.on.doc", 17f, colors.accent)
                    Spacer(Modifier.width(8.dp))
                    BasicText(copyAmountLabel, style = formBody(colors.accent))
                }
            }
        if (copied != null) {
            val text = stringResource(R.string.settle_copied, copied)
            rows += { position -> FormRow(position) { BasicText(text, style = billText(AppTextStyle.FOOTNOTE, colors.textSecondary)) } }
        }
        return FormSection(header, rows)
    }
    if (payeeId != null && links != null && linksAvailable != false) {
        val text = stringResource(R.string.settle_no_links, payee)
        return FormSection(
            header,
            listOf { position ->
                FormRow(position, Modifier.testTag(BalanceTags.SETTLE_NO_LINKS)) { BasicText(text, style = formBody(formSecondaryText())) }
            },
        )
    }
    return null
}

@Composable
private fun markSection(
    form: SettleUpForm,
    balancesUnavailable: Boolean,
    record: () -> Unit,
): FormSection {
    val colors = ClearlistTheme.colors
    val rows = mutableListOf<@Composable (FormRowPosition) -> Unit>()
    if (balancesUnavailable) {
        val text = stringResource(R.string.settle_unavailable)
        rows +=
            { position ->
                FormRow(
                    position,
                    Modifier.testTag(BalanceTags.SETTLE_UNAVAILABLE),
                ) { BasicText(text, style = formBody(formSecondaryText())) }
            }
    } else {
        val enabled = form.plan() != null
        val waits = form.waits
        val label = stringResource(if (waits) R.string.settle_mark_sent else R.string.settle_mark_paid)
        rows +=
            { position ->
                FormRow(
                    position,
                    Modifier.testTag(BalanceTags.SETTLE_MARK_PAID).clickable(enabled = enabled, role = Role.Button, onClick = record),
                ) {
                    BasicText(
                        label,
                        style = formBody(if (enabled) colors.accent else formSecondaryText()).copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        if (waits) {
            val note = stringResource(R.string.settle_confirm_note, form.confirmerName)
            rows +=
                { position ->
                    FormRow(position, Modifier.testTag(BalanceTags.SETTLE_CONFIRM_NOTE)) {
                        BasicText(note, style = billText(AppTextStyle.FOOTNOTE, colors.textSecondary))
                    }
                }
        }
    }
    return FormSection(null, rows)
}

@Composable
private fun SettleFooter(compliance: String) {
    val color = formSecondaryText()
    val style = billText(AppTextStyle.FOOTNOTE, color)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp).padding(top = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BillSymbol("info.circle", 13f, color)
            BasicText(compliance, style = style)
        }
        BasicText(stringResource(R.string.settle_disclaimer), Modifier.testTag(BalanceTags.SETTLE_DISCLAIMER), style = style)
    }
}
