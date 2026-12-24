package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.LocalizedError
import com.mwbm.clearlist.core.model.ProjectLayout
import com.mwbm.clearlist.core.model.ProjectRole
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/** The project link RPCs (docs/API_CONTRACT.md §14.2-§14.5; iOS `ProjectWire`, ServicesProjectLinks.swift). */
public object ProjectWire {
    public const val LINKS_PATH: String = "/rest/v1/rpc/clearlist_project_links"
    public const val ADD_PATH: String = "/rest/v1/rpc/clearlist_project_add_link"
    public const val REMOVE_PATH: String = "/rest/v1/rpc/clearlist_project_remove_link"

    public fun linksBody(project: UUID): JsonObject = buildJsonObject { put("p_project", Ids.wire(project)) }

    public fun addBody(
        project: UUID,
        role: ProjectRole,
        list: UUID?,
        recipe: UUID?,
    ): JsonObject =
        buildJsonObject {
            put("p_project", Ids.wire(project))
            put("p_role", role.raw)
            if (list != null) put("p_list", Ids.wire(list))
            if (recipe != null) put("p_recipe", Ids.wire(recipe))
        }

    public fun removeBody(
        project: UUID,
        link: UUID,
    ): JsonObject =
        buildJsonObject {
            put("p_project", Ids.wire(project))
            put("p_link", Ids.wire(link))
        }

    public data class Link(
        val id: UUID,
        val role: ProjectRole,
        val state: State,
        /** "list", "trip" or "recipe"; null when private. */
        val kind: String? = null,
        val targetId: UUID? = null,
        val name: String? = null,
        val emoji: String? = null,
    ) {
        public enum class State(
            public val raw: String,
        ) {
            OPEN("open"),
            GONE("gone"),
            PRIVATE("private"),
        }
    }

    public data class Links(
        val canEdit: Boolean,
        val links: List<Link>,
    )

    /** The link's id in [ADD_PATH]'s reply (the one already there, for a repeat). */
    public fun addedLink(body: String): UUID? = parse(body)?.let { Ids.parse(it.text("linkId")) }

    public fun links(body: String): Links? {
        val reply = parse(body) ?: return null
        val rows = reply["links"] as? JsonArray ?: return null
        val links =
            rows.mapNotNull { element ->
                val row = element as? JsonObject ?: return@mapNotNull null
                val id = Ids.parse(row.text("id")) ?: return@mapNotNull null
                // An unknown state reads as private, and a private link carries nothing but its id and role.
                val state = Link.State.entries.firstOrNull { it.raw == row.text("state") } ?: Link.State.PRIVATE
                val role = ProjectRole.fromWire(row.text("role"))
                if (state == Link.State.PRIVATE) {
                    Link(id, role, state)
                } else {
                    Link(id, role, state, row.text("kind"), Ids.parse(row.text("targetId")), row.text("name"), row.text("emoji"))
                }
            }
        return Links((reply["canEdit"] as? JsonPrimitive)?.booleanOrNull ?: false, links)
    }

    public sealed interface Refusal {
        /** 404 PGRST202: the migration isn't live. */
        public data object Unavailable : Refusal

        public data object AccountUnavailable : Refusal

        public data object Forbidden : Refusal

        public data object ReadOnly : Refusal

        public data object TargetUnavailable : Refusal

        public data object InvalidRequest : Refusal

        public data object NotAProject : Refusal

        public data object NotLinkable : Refusal

        public data object TooMany : Refusal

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
            code == "42501" -> Refusal.Forbidden
            code == "22023" -> Refusal.InvalidRequest
            code == "23514" && hint == "not_a_project" -> Refusal.NotAProject
            code == "23514" && hint == "not_linkable" -> Refusal.NotLinkable
            code == "23514" && hint == "too_many" -> Refusal.TooMany
            else -> Refusal.Other(status)
        }
    }

    // OWNER REVIEW: every refusal text. No promises.
    public fun message(refusal: Refusal): String =
        when (refusal) {
            Refusal.Unavailable -> "Links aren't available yet. Update ClearList and try again later."
            Refusal.ReadOnly -> "You can only view this project."
            Refusal.TargetUnavailable -> "That can't be linked. You may no longer have it."
            Refusal.NotLinkable -> "A folder or a project can't be linked."
            Refusal.TooMany -> "A project holds up to ${ProjectLayout.MAX_LINKS} links."
            Refusal.Forbidden -> "You can't do this on this project."
            Refusal.AccountUnavailable, Refusal.InvalidRequest, Refusal.NotAProject, is Refusal.Other ->
                "That didn't go through. Try again."
        }

    private fun parse(body: String): JsonObject? =
        try {
            Json.parseToJsonElement(body) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}

/** A link call refused. */
public class ProjectError(
    public val refusal: ProjectWire.Refusal,
) : Exception(ProjectWire.message(refusal)),
    LocalizedError
