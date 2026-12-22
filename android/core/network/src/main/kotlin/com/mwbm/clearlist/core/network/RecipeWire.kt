package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.LocalizedError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.util.UUID

/** The recipe calls (docs/API_CONTRACT.md §16.3-§16.5; iOS `RecipeWire`, ServicesRecipeSharing.swift). Online only, never queued. */
public object RecipeWire {
    public const val SAVE_PATH: String = "/rest/v1/rpc/clearlist_save_recipe"
    public const val READ_PATH: String = "/rest/v1/rpc/clearlist_read_recipe"
    public const val SHARE_PATH: String = "/rest/v1/rpc/clearlist_share_recipe"
    public const val LINKED_PATH: String = "/rest/v1/rpc/clearlist_linked_recipes"

    public fun deletePath(recipe: UUID): String = "/rest/v1/recipes?id=eq.${Ids.wire(recipe)}"

    /** What the plan's members may read. Nothing until the author says so. */
    public enum class Share(
        public val raw: String,
        public val title: String,
    ) {
        // OWNER REVIEW.
        NONE("none", "Nothing"),
        RECIPE("recipe", "The recipe"),
        WITH_DIETARY("with_dietary", "The recipe and my dietary notes"),
    }

    /** [isConflict]: another device saved since, or the server's copy is gone ([revision] 0). Nothing was stored. */
    public data class Saved(
        val isConflict: Boolean,
        val revision: Int,
    )

    /** [document] is the recipe's JSON text, null for a recipe with none. */
    public data class Read(
        val revision: Int,
        val mine: Boolean,
        val document: String?,
        val dietaryWithheld: Boolean,
    )

    public data class Linked(
        val linkId: UUID,
        val recipeId: UUID,
        val name: String,
        val revision: Int,
        val mine: Boolean,
        /** The author's own choice; null on others'. */
        val share: Share? = null,
    )

    public fun saveBody(
        recipe: UUID,
        document: String,
        revision: Int,
    ): JsonObject =
        buildJsonObject {
            put("p_recipe", Ids.wire(recipe))
            put("p_document", document)
            put("p_revision", revision)
        }

    public fun readBody(recipe: UUID): JsonObject = buildJsonObject { put("p_recipe", Ids.wire(recipe)) }

    public fun shareBody(
        project: UUID,
        link: UUID,
        share: Share,
    ): JsonObject =
        buildJsonObject {
            put("p_project", Ids.wire(project))
            put("p_link", Ids.wire(link))
            put("p_share", share.raw)
        }

    public fun linkedBody(project: UUID): JsonObject = buildJsonObject { put("p_project", Ids.wire(project)) }

    public fun saved(body: String): Saved? {
        val reply = parse(body) ?: return null
        val status = reply.text("status")?.takeIf { it == "saved" || it == "conflict" } ?: return null
        return Saved(status == "conflict", reply.int("revision") ?: return null)
    }

    public fun read(body: String): Read? {
        val reply = parse(body) ?: return null
        // The document is JSON in the reply, or its text.
        val document = reply.text("document") ?: (reply["document"] as? JsonObject)?.toString()
        return Read(reply.int("revision") ?: return null, reply.flag("mine"), document, reply.flag("dietaryWithheld"))
    }

    public fun linked(body: String): List<Linked>? {
        val rows = parse(body)?.get("recipes") as? JsonArray ?: return null
        return rows.mapNotNull { element ->
            val row = element as? JsonObject ?: return@mapNotNull null
            Linked(
                linkId = Ids.parse(row.text("linkId")) ?: return@mapNotNull null,
                recipeId = Ids.parse(row.text("recipeId")) ?: return@mapNotNull null,
                name = row.text("name") ?: "Recipe",
                revision = row.int("revision") ?: 0,
                mine = row.flag("mine"),
                share = row.text("share")?.let { raw -> Share.entries.firstOrNull { it.raw == raw } },
            )
        }
    }

    public sealed interface Refusal {
        /** 404 PGRST202: the migration isn't live. */
        public data object Unavailable : Refusal

        public data object AccountUnavailable : Refusal

        public data object Forbidden : Refusal

        public data object ReadOnly : Refusal

        public data object TargetUnavailable : Refusal

        public data object RateLimited : Refusal

        public data object InvalidRequest : Refusal

        public data object TooMany : Refusal

        public data object Conflict : Refusal

        public data class Other(
            val status: Int,
        ) : Refusal
    }

    public fun refusal(
        status: Int,
        body: String,
    ): Refusal {
        val reply = parse(body)
        val code = reply?.text("code")
        val hint = reply?.text("hint")
        return when {
            status == 404 && code == "PGRST202" -> Refusal.Unavailable
            code == "42501" && hint == "account_unavailable" -> Refusal.AccountUnavailable
            code == "42501" && hint == "read_only" -> Refusal.ReadOnly
            code == "42501" && hint == "target_unavailable" -> Refusal.TargetUnavailable
            code == "42501" && hint == "rate_limited" -> Refusal.RateLimited
            code == "42501" -> Refusal.Forbidden
            code == "22023" -> Refusal.InvalidRequest
            code == "23514" && hint == "too_many" -> Refusal.TooMany
            else -> Refusal.Other(status)
        }
    }

    // OWNER REVIEW: every refusal text. No promises.
    public fun message(refusal: Refusal): String =
        when (refusal) {
            Refusal.Unavailable -> "Sharing recipes isn't available yet."
            Refusal.TargetUnavailable -> "That recipe can't be opened."
            Refusal.RateLimited -> "Too many changes for now. Try again in an hour."
            Refusal.TooMany -> "You've reached the limit of shared recipes."
            Refusal.ReadOnly -> "You can only view this plan."
            Refusal.Conflict -> "This recipe changed on another device. Open it to choose which to keep."
            Refusal.Forbidden -> "You can't do this on this plan."
            Refusal.AccountUnavailable, Refusal.InvalidRequest, is Refusal.Other -> "That didn't go through. Try again."
        }

    private fun parse(body: String): JsonObject? =
        try {
            Json.parseToJsonElement(body) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

    private fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull ?: false
}

/** A recipe call refused. */
public class RecipeSharingError(
    public val refusal: RecipeWire.Refusal,
) : Exception(RecipeWire.message(refusal)),
    LocalizedError
