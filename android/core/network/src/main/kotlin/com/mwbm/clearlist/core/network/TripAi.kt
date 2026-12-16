package com.mwbm.clearlist.core.network

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.seconds

/** Drafts are deliberately separate from list items: only server acceptance creates an ordinary plan. */
@Serializable
public data class TripAiState(
    val tripId: String = "",
    val ownerId: String = "",
    val canManage: Boolean = false,
    val available: Boolean = false,
    val adminIds: List<String> = emptyList(),
    val alwaysAllow: Boolean = false,
    val members: List<TripAiMember> = emptyList(),
    val suggestions: List<TripAiSuggestion> = emptyList(),
    val run: TripAiRun? = null,
    val questions: List<TripAiQuestion> = emptyList(),
)

@Serializable
public data class TripAiMember(
    val id: String,
    val name: String = "",
    val role: String = "viewer",
)

@Serializable
public data class TripAiRun(
    val id: String,
    val status: String,
    val error: String? = null,
)

@Serializable
public data class TripAiQuestion(
    val id: String,
    val title: String,
    val options: List<TripAiOption>,
)

@Serializable
public data class TripAiOption(
    val id: String,
    val label: String,
)

@Serializable
public data class TripAiPlace(
    val name: String,
    val lat: Double,
    val lng: Double,
    val tz: String,
    val address: String? = null,
)

@Serializable
public data class TripAiSuggestion(
    val id: String,
    val revision: Int,
    val listId: String,
    val name: String,
    val dayDate: String? = null,
    val startAt: String? = null,
    val endAt: String? = null,
    val zone: String = "UTC",
    val place: TripAiPlace? = null,
    val reason: String = "",
    val travelMinutes: Int? = null,
    val travelMode: String = "walk",
    val needsChecking: Boolean = true,
    val status: String = "suggested",
    val pollOpen: Boolean = false,
    val interested: Int = 0,
    val notInterested: Int = 0,
    val myVote: String? = null,
    val acceptedItemId: String? = null,
)

public class TripAiClient(
    private val rpc: SupabaseRpc,
) {
    public suspend fun call(
        tripId: String,
        op: String,
        fields: JsonObject = JsonObject(emptyMap()),
    ): TripAiState {
        val reply =
            rpc.edgeFunction(
                "trip-ai",
                buildJsonObject {
                    put("op", op)
                    put("tripId", tripId.lowercase())
                    fields.forEach { (key, value) -> if (key != "op" && key != "tripId") put(key, value) }
                },
                120.seconds,
            )
        if (reply.status !in 200..299) throw SupabaseError.http(reply.status, reply.body)
        return json.decodeFromString<TripAiState>(reply.body)
    }

    public companion object {
        public val json: Json = Json { ignoreUnknownKeys = true }
    }
}
