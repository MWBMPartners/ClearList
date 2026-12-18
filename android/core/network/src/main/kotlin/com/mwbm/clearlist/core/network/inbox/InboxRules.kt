package com.mwbm.clearlist.core.network.inbox

import com.mwbm.clearlist.core.common.Ids
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/*
 * Learned rules as the device reads and edits them (iOS `InboxRule`, `InboxRulesAPI`, `InboxRulesText` and `InboxRulesModel`,
 * ServicesInboxRules.swift; S2-02, CONTRACT section 14). Settings ▸ Smart Inbox ▸ Learned Rules binds to [InboxRulesModel]; the inbox
 * sheet's "Always Do This" calls [InboxRulesApi.fromAction]. Six server RPCs: `inbox_rules`, `inbox_rule_edit`, `inbox_rule_disable`,
 * `inbox_rule_reset`, `inbox_rules_reset` and `inbox_rule_from_action`, each through the same transport as the other inbox RPCs.
 *
 * The server decides every state and writes every explanation; nothing here works one out. Nothing is logged.
 */

/** One learned or explicit rule, as `inbox_rules` shapes it. A missing field reads as a safe default: an unknown rule is only a suggestion. */
@Serializable
public data class InboxRule(
    /** Lower case. */
    val id: String,
    /** `explicit` (the person stated it) or `learned`. */
    val origin: String = "learned",
    /** `booking`, `receipt`, `recipe` or `link`. */
    val domain: String = "",
    /** How the rule matches: `merchant` or `host`. */
    val signal: String = "",
    val label: String = "",
    /** `file` or `dismiss`. */
    val outcome: String = "file",
    val fields: JsonElement? = null,
    val support: Int = 0,
    val against: Int = 0,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("disabled_at") val disabledAt: String? = null,
    @SerialName("last_used_at") val lastUsedAt: String? = null,
    val version: Int = 1,
    /** `active`, `suggested`, `conflict`, `expired` or `disabled`. */
    val state: String = "suggested",
    /** How many more supporting choices a learned rule needs before it acts. */
    val needed: Int = 0,
    /** One or two sentences, in the app's words, written by the server. */
    val explanation: String = "",
) {
    /** The list a link rule files into, if it names one. */
    val listHint: String? get() = ((fields as? JsonObject)?.get("list_hint") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}

@Serializable
public data class InboxRulesReply(
    val automation: Boolean = false,
    val rules: List<InboxRule> = emptyList(),
)

@Serializable
private data class InboxRuleReply(
    val rule: InboxRule,
)

/** The rules RPCs. [transport] is the seam: the app posts through the user's session, a test passes a fake. */
public class InboxRulesApi(
    private val transport: InboxTransport,
) {
    private suspend fun send(
        name: String,
        body: JsonObject,
    ): String {
        val answer =
            try {
                transport.rpc(name, body)
            } catch (e: Throwable) {
                throw InboxApiError.from(e)
            }
        if (answer.status !in 200..299) throw InboxApiError.from(answer.status, answer.body)
        return answer.body
    }

    private suspend fun <T> call(
        name: String,
        body: JsonObject,
        reply: kotlinx.serialization.DeserializationStrategy<T>,
    ): T {
        val text = send(name, body)
        return try {
            WIRE.decodeFromString(reply, text)
        } catch (_: kotlinx.serialization.SerializationException) {
            throw InboxApiError.Malformed
        } catch (_: IllegalArgumentException) {
            throw InboxApiError.Malformed
        }
    }

    public suspend fun rules(): InboxRulesReply = call("inbox_rules", JsonObject(emptyMap()), InboxRulesReply.serializer())

    /**
     * [changes] holds any of `outcome` and `fields`; an empty object keeps the target (accepting a suggestion, or confirming a paused or
     * expired rule). The rule becomes the person's own.
     */
    public suspend fun edit(
        rule: InboxRule,
        changes: JsonObject,
    ): InboxRule =
        call(
            "inbox_rule_edit",
            buildJsonObject {
                put("p_rule", rule.id.lowercase())
                put("p_version", rule.version)
                put("p_changes", changes)
            },
            InboxRuleReply.serializer(),
        ).rule

    public suspend fun setDisabled(
        rule: InboxRule,
        disabled: Boolean,
    ): InboxRule =
        call(
            "inbox_rule_disable",
            buildJsonObject {
                put("p_rule", rule.id.lowercase())
                put("p_version", rule.version)
                put("p_disabled", disabled)
            },
            InboxRuleReply.serializer(),
        ).rule

    /** Forgets the rule and what it learned from. A rule that is already gone counts as done. */
    public suspend fun reset(rule: InboxRule) {
        try {
            send(
                "inbox_rule_reset",
                buildJsonObject {
                    put("p_rule", rule.id.lowercase())
                    put("p_version", rule.version)
                },
            )
        } catch (e: InboxApiError.Refused) {
            if (e.hint != InboxApiError.Hint.NOT_FOUND) throw e
        }
    }

    public suspend fun resetAll() {
        send("inbox_rules_reset", JsonObject(emptyMap()))
    }

    /** "Always do this": an explicit rule for the action's most specific scope. `no_scope` comes back as `Refused(UNKNOWN)`. */
    public suspend fun fromAction(
        action: UUID,
        outcome: String = "file",
        fields: JsonObject = JsonObject(emptyMap()),
    ): InboxRule =
        call(
            "inbox_rule_from_action",
            buildJsonObject {
                put("p_action", Ids.wire(action))
                put("p_outcome", outcome)
                put("p_fields", fields)
            },
            InboxRuleReply.serializer(),
        ).rule

    private companion object {
        val WIRE =
            Json {
                ignoreUnknownKeys = true
                coerceInputValues = true
            }
    }
}

/** What a rule offers the person, by state, and the words for it (iOS `InboxRulesText`). */
public object InboxRulesText {
    public enum class Action(
        public val raw: String,
    ) {
        USE("use"),
        EDIT("edit"),
        PAUSE("pause"),
        RESUME("resume"),
        RESET("reset"),
    }

    public fun stateLabel(state: String): String =
        when (state) {
            "active" -> "Active"
            "suggested" -> "Suggested"
            "conflict", "disabled" -> "Paused"
            "expired" -> "Expired"
            else -> "Suggested"
        }

    /** The buttons a rule in [state] shows, in order. Reset is always last. */
    public fun actions(state: String): List<Action> =
        when (state) {
            "active" -> listOf(Action.EDIT, Action.PAUSE, Action.RESET)
            "suggested" -> listOf(Action.USE, Action.EDIT, Action.RESET)
            "conflict" -> listOf(Action.USE, Action.EDIT, Action.RESET)
            "expired" -> listOf(Action.USE, Action.RESET)
            "disabled" -> listOf(Action.RESUME, Action.RESET)
            else -> listOf(Action.RESET)
        }

    public fun title(action: Action): String =
        when (action) {
            Action.USE -> "Use This Rule"
            Action.EDIT -> "Edit…"
            Action.PAUSE -> "Pause"
            Action.RESUME -> "Resume"
            Action.RESET -> "Reset"
        }

    /** What a rule does, in one line. */
    public fun target(rule: InboxRule): String {
        if (rule.outcome == "dismiss") return "Suggest Dismissing"
        val hint = rule.listHint
        if (!hint.isNullOrEmpty()) return "File in “$hint”"
        return "File"
    }

    public fun scope(rule: InboxRule): String =
        when (rule.domain) {
            "receipt" -> "Receipts from ${rule.label}"
            "recipe" -> "Recipes from ${rule.label}"
            "booking" -> "Bookings from ${rule.label}"
            else -> "Links from ${rule.label}"
        }

    private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun JsonElement?.flag(): Boolean? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

    private fun InboxActionRow.rule(): JsonObject? = ((match as? JsonObject)?.get("rule")) as? JsonObject

    /**
     * The line on a row the policy filed (or held back) by a rule, from the action's stored `match.rule`. "Filed by your rule: ..." only
     * when the rule filed it; otherwise the explanation alone.
     */
    public fun ruleNote(action: InboxActionRow): String? {
        val rule = action.rule() ?: return null
        val text = rule["explanation"].text()?.takeIf { it.isNotEmpty() } ?: return null
        if (rule["automated"].flag() == true && action.state != "proposed") return "Filed by your rule: $text"
        return text
    }

    /** Whether the row has no rule behind it yet, so "Always Do This" has something to add. */
    public fun canOfferAlways(action: InboxActionRow): Boolean {
        if (action.state != "applied") return false
        if (action.rule()?.get("applied").flag() == true) return false
        return true
    }

    /** The link a confirmed action filed into, so a rule from it can remember the list. */
    public fun fieldsFor(action: InboxActionRow): JsonObject {
        if (action.kind == "list.add_link") {
            val hint = ((action.payload as? JsonObject)?.get("list_hint")).text()
            if (!hint.isNullOrEmpty()) return buildJsonObject { put("list_hint", hint) }
        }
        return JsonObject(emptyMap())
    }

    public fun message(error: InboxApiError): String =
        when (error) {
            is InboxApiError.Refused ->
                when (error.hint) {
                    InboxApiError.Hint.STALE_VERSION -> "That rule changed on another device. It has been reloaded."
                    InboxApiError.Hint.NOT_FOUND -> "That rule is already gone."
                    InboxApiError.Hint.INVALID_REQUEST -> "That rule can't be saved like that."
                    InboxApiError.Hint.UNKNOWN -> "ClearList can't make a rule from this item."
                    else -> SAVE_FAILED
                }
            InboxApiError.Offline, is InboxApiError.Server -> "ClearList couldn't reach your rules. Check your connection and try again."
            else -> SAVE_FAILED
        }

    public const val SAVE_FAILED: String = "ClearList couldn't save that. Try again."
    public const val READ_FAILED: String = "ClearList couldn't read your rules."
    public const val SAVED_DEFAULT: String = "Saved as a rule."
}

/** What Settings ▸ Smart Inbox ▸ Learned Rules shows and does (iOS `InboxRulesModel`). */
public class InboxRulesModel(
    private val api: InboxRulesApi,
) {
    public var rules: List<InboxRule> = emptyList()
        private set
    public var automation: Boolean = false
        private set
    public var isLoaded: Boolean = false
        private set
    public var isWorking: Boolean = false
        private set

    /** A plain sentence for the last failure, or null. */
    public var message: String? = null
        private set

    public suspend fun load() {
        try {
            val reply = api.rules()
            rules = reply.rules
            automation = reply.automation
            isLoaded = true
            message = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: InboxApiError) {
            message = InboxRulesText.message(e)
        } catch (_: Exception) {
            message = InboxRulesText.READ_FAILED
        }
    }

    /** Accepts a suggestion, or confirms a paused or expired rule, keeping its target. */
    public suspend fun use(rule: InboxRule): Unit = change(rule) { api.edit(rule, JsonObject(emptyMap())) }

    public suspend fun edit(
        rule: InboxRule,
        outcome: String,
        listHint: String?,
    ) {
        val fields: JsonObject =
            if (outcome == "file") {
                val hint = listHint?.trim().orEmpty()
                if (rule.domain == "link" && hint.isNotEmpty()) buildJsonObject { put("list_hint", hint) } else JsonObject(emptyMap())
            } else {
                JsonObject(emptyMap())
            }
        val changes =
            buildJsonObject {
                put("outcome", outcome)
                put("fields", fields)
            }
        change(rule) { api.edit(rule, changes) }
    }

    public suspend fun pause(rule: InboxRule): Unit = change(rule) { api.setDisabled(rule, true) }

    public suspend fun resume(rule: InboxRule): Unit = change(rule) { api.setDisabled(rule, false) }

    public suspend fun reset(rule: InboxRule) {
        run {
            api.reset(rule)
            rules = rules.filter { it.id != rule.id }
        }
    }

    public suspend fun resetAll() {
        run {
            api.resetAll()
            rules = emptyList()
        }
    }

    /** Replaces [rule] with the server's answer, so its state and explanation are the server's. */
    private suspend fun change(
        rule: InboxRule,
        work: suspend () -> InboxRule,
    ) {
        run {
            val updated = work()
            val index = rules.indexOfFirst { it.id == rule.id }
            rules = if (index >= 0) rules.toMutableList().also { it[index] = updated } else listOf(updated) + rules
        }
    }

    private suspend fun run(work: suspend () -> Unit) {
        isWorking = true
        message = null
        var reload = false
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: InboxApiError) {
            message = InboxRulesText.message(e)
            reload = e is InboxApiError.Refused && e.hint == InboxApiError.Hint.STALE_VERSION
        } catch (_: Exception) {
            message = InboxRulesText.SAVE_FAILED
        } finally {
            isWorking = false
        }
        if (reload) load()
    }
}
