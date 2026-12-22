package com.mwbm.clearlist.core.network.inbox

import com.mwbm.clearlist.core.network.HttpResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * The device RPCs in memory: versions, states, leases and the import statuses that follow them (CONTRACT section 11). The port of
 * iOS `InboxFakeServer` (InboxApplierTests.swift), which the store, applier and registration tests share.
 */
public class InboxFakeServer : InboxTransport {
    public data class Action(
        val id: UUID,
        val importId: UUID,
        val kind: String,
        var payload: JsonElement,
        var state: String,
        var version: Int = 1,
        var claimDevice: UUID? = null,
        var applied: Map<String, String>? = null,
        var undoId: UUID? = null,
        var seq: Int = 0,
    )

    public data class Import(
        val id: UUID,
        val itemId: UUID?,
        var status: String,
        var seq: Int = 0,
        var understanding: JsonObject? = null,
    )

    public val actions: MutableMap<UUID, Action> = LinkedHashMap()
    public val imports: MutableMap<UUID, Import> = LinkedHashMap()
    private var clock = 0
    private val recorded = ArrayList<Pair<String, JsonObject>>()

    /** One-shot failures by RPC name: the status and body to answer once. */
    public val failures: MutableMap<String, Pair<Int, String>> = HashMap()
    public var onCall: ((String) -> Unit)? = null

    /** False: a database without 20270102100000_inbox_dismiss_needs_review. */
    public var dismissesNeedsReview: Boolean = true

    /** Every call fails as it does with no connection. */
    public var offline: Boolean = false
    public var registrations: Int = 0
    public val revoked: MutableList<String> = ArrayList()

    public val calls: List<Pair<String, JsonObject>> get() = recorded
    public val names: List<String> get() = recorded.map { it.first }

    public fun count(name: String): Int = recorded.count { it.first == name }

    public fun bodies(name: String): List<JsonObject> = recorded.filter { it.first == name }.map { it.second }

    private fun tick(): Int = ++clock

    public fun addImport(
        status: String = "queued",
        itemId: UUID? = null,
    ): UUID {
        val id = UUID.randomUUID()
        imports[id] = Import(id, itemId, status, tick())
        return id
    }

    public fun addAction(
        kind: String,
        payload: JsonElement,
        state: String = "approved",
        importId: UUID? = null,
    ): UUID {
        val owner = importId ?: addImport()
        val id = UUID.randomUUID()
        actions[id] = Action(id, owner, kind, payload, state, seq = tick())
        refreshImport(owner)
        return id
    }

    public fun setState(
        id: UUID,
        state: String,
    ) {
        val action = actions[id] ?: return
        action.state = state
        action.version += 1
        action.seq = tick()
        refreshImport(action.importId)
    }

    private fun refreshImport(id: UUID) {
        val states = actions.values.filter { it.importId == id }.map { it.state }
        val status =
            when {
                "proposed" in states -> "needs_review"
                "approved" in states || "applying" in states -> "ready"
                "applied" in states -> "filed"
                "undone" in states -> "undone"
                "dismissed" in states -> "dismissed"
                else -> return
            }
        imports[id]?.let {
            it.status = status
            it.seq = tick()
        }
    }

    private val unresolved: Int get() = imports.values.count { it.status in setOf("needs_review", "failed", "quota_held", "consent_held") }

    private fun importJson(row: Import): JsonObject =
        buildJsonObject {
            put("id", row.id.toString())
            put("status", row.status)
            put("kind", "text")
            put("channel", "android_share")
            put("item_id", row.itemId?.toString())
            put("captured_at", "2026-12-18T09:30:00Z")
            put("created_at", "2026-12-18T09:30:00Z")
            row.understanding?.let { put("understanding", it) }
        }

    private fun actionJson(a: Action): JsonObject =
        buildJsonObject {
            put("id", a.id.toString())
            put("import_id", a.importId.toString())
            put("ordinal", 0)
            put("kind", a.kind)
            put("payload", a.payload)
            put("state", a.state)
            put("version", a.version)
            put("claim_device", a.claimDevice?.toString())
            put("applied_ids", a.applied?.let { map -> JsonObject(map.mapValues { JsonPrimitive(it.value) }) } ?: JsonNull)
            put("undo_id", a.undoId?.toString())
            put("created_at", "2026-12-18T09:30:00Z")
        }

    private fun answer(id: UUID): HttpResponse {
        val a = actions.getValue(id)
        val body =
            buildJsonObject {
                put("action", actionJson(a))
                put("import", importJson(imports.getValue(a.importId)))
                put("unresolved", unresolved)
            }
        return HttpResponse(200, body.toString())
    }

    private fun refusal(
        hint: String,
        details: JsonObject? = null,
        status: Int = 400,
    ): HttpResponse =
        HttpResponse(
            status,
            buildJsonObject {
                put("code", "P0001")
                put("message", "refused")
                put("hint", hint)
                if (details != null) put("details", details.toString())
            }.toString(),
        )

    private fun JsonObject.uuid(key: String): UUID? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.let {
            runCatching { UUID.fromString(it) }.getOrNull()
        }

    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

    override suspend fun rpc(
        name: String,
        body: JsonObject,
    ): HttpResponse {
        recorded += name to body
        onCall?.invoke(name)
        if (offline) throw java.io.IOException("offline")
        failures.remove(name)?.let { return HttpResponse(it.first, it.second) }
        return when (name) {
            "inbox_state" -> state(body)
            "inbox_decide" -> decide(body)
            "inbox_claim_apply" -> claim(body)
            "inbox_ack_applied" -> ack(body)
            "inbox_undo" -> undo(body)
            "inbox_dismiss_import" -> dismissImport(body)
            "inbox_register_capture_key" -> {
                registrations += 1
                val keyId = UUID.randomUUID().toString()
                val secret = "ab".repeat(32)
                HttpResponse(
                    200,
                    buildJsonObject {
                        put("key_id", keyId)
                        put("secret", secret)
                        put("token", "$keyId.$secret")
                        put("expires_at", "2027-12-18T00:00:00Z")
                    }.toString(),
                )
            }
            "inbox_revoke_capture_key" -> {
                revoked += (body["p_key"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                HttpResponse(200, """{"key_id":"x","revoked_at":"2026-12-18T00:00:00Z"}""")
            }
            else -> HttpResponse(404, """{"code":"PGRST202"}""")
        }
    }

    private fun state(body: JsonObject): HttpResponse {
        val since = (body["p_since"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
        val limit = body.int("p_limit") ?: 100
        val rows =
            (
                imports.values.filter { it.seq > since }.map { Triple(it.seq, it, null as Action?) } +
                    actions.values.filter { it.seq > since }.map { Triple(it.seq, null as Import?, it) }
            ).sortedBy { it.first }
        val page = rows.take(limit)
        val cursor = page.lastOrNull()?.first ?: since
        val reply =
            buildJsonObject {
                put("cursor", cursor.toString())
                put("more", rows.size > limit)
                put("unresolved", unresolved)
                put("counts", JsonObject(emptyMap()))
                put("imports", kotlinx.serialization.json.JsonArray(page.mapNotNull { it.second?.let(::importJson) }))
                put("actions", kotlinx.serialization.json.JsonArray(page.mapNotNull { it.third?.let(::actionJson) }))
                put("server_time", "2026-12-18T09:30:00Z")
            }
        return HttpResponse(200, reply.toString())
    }

    private fun stale(a: Action) =
        refusal(
            "stale_version",
            buildJsonObject {
                put("version", a.version)
                put("state", a.state)
            },
        )

    private fun decide(body: JsonObject): HttpResponse {
        val id = body.uuid("p_action")
        val a = id?.let { actions[it] } ?: return refusal("not_found", status = 404)
        if (body.int("p_version") != a.version) return stale(a)
        val decision = (body["p_decision"] as? JsonPrimitive)?.contentOrNull
        when {
            decision == "confirm" && a.state == "proposed" -> a.state = "approved"
            decision == "correct" && (a.state == "proposed" || a.state == "approved") -> {
                a.state = "approved"
                body["p_payload"]?.let { a.payload = it }
            }
            decision == "dismiss" && (a.state == "proposed" || a.state == "approved") -> a.state = "dismissed"
            decision == "needs_review" && a.state == "approved" -> a.state = "proposed"
            else -> return refusal("invalid_state", buildJsonObject { put("state", a.state) })
        }
        a.version += 1
        a.seq = tick()
        refreshImport(a.importId)
        return answer(a.id)
    }

    private fun claim(body: JsonObject): HttpResponse {
        val a = body.uuid("p_action")?.let { actions[it] } ?: return refusal("not_found", status = 404)
        val device = body.uuid("p_device")
        when {
            a.state == "approved" -> {
                a.state = "applying"
                a.claimDevice = device
                a.version += 1
                a.seq = tick()
            }
            a.state == "applying" && a.claimDevice == device -> Unit
            a.state == "applying" -> return refusal("claimed", buildJsonObject { put("claim_device", a.claimDevice.toString()) })
            a.state == "applied" -> return refusal("already_applied")
            else -> return refusal("invalid_state", buildJsonObject { put("state", a.state) })
        }
        refreshImport(a.importId)
        return answer(a.id)
    }

    private fun ack(body: JsonObject): HttpResponse {
        val a = body.uuid("p_action")?.let { actions[it] } ?: return refusal("not_found", status = 404)
        if (a.state == "applied" || a.state == "undone") return answer(a.id)
        if (a.state != "applying" || a.claimDevice != body.uuid("p_device")) return refusal("claimed")
        a.state = "applied"
        a.claimDevice = null
        a.applied = (body["p_applied"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.content } ?: emptyMap()
        a.version += 1
        a.seq = tick()
        refreshImport(a.importId)
        return answer(a.id)
    }

    private fun undo(body: JsonObject): HttpResponse {
        val a = body.uuid("p_action")?.let { actions[it] } ?: return refusal("not_found", status = 404)
        if (body.int("p_version") != a.version) return stale(a)
        if (a.state != "applied") return refusal("invalid_state", buildJsonObject { put("state", a.state) })
        a.state = "undone"
        a.undoId = UUID.randomUUID()
        a.version += 1
        a.seq = tick()
        refreshImport(a.importId)
        return answer(a.id)
    }

    private fun dismissImport(body: JsonObject): HttpResponse {
        val held = body.uuid("p_import")?.let { imports[it] } ?: return refusal("not_found", status = 404)
        if (held.status != "dismissed") {
            val open = actions.values.any { it.importId == held.id && it.state in setOf("proposed", "approved", "applying", "applied") }
            val accepted =
                held.status in setOf("consent_held", "quota_held", "failed", "duplicate") ||
                    (held.status == "needs_review" && dismissesNeedsReview)
            if (!accepted || open) return refusal("invalid_state", buildJsonObject { put("state", held.status) })
            held.status = "dismissed"
            held.seq = tick()
        }
        return HttpResponse(
            200,
            buildJsonObject {
                put("import", importJson(held))
                put("unresolved", unresolved)
            }.toString(),
        )
    }

    public companion object {
        /** The JSON of a literal, for a payload. */
        public fun json(text: String): JsonElement = Json.parseToJsonElement(text)
    }
}
