package com.mwbm.clearlist.core.wear

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

/**
 * The cooking step in hand, for the ongoing notification and the watch (ClearList V2 G9; iOS `CookingGlance`): the step's
 * text and its timer, and nothing else of the recipe.
 */
public data class CookingGlance(
    val stepId: String,
    val text: String,
    /** "Step 3 of 8". */
    val number: Int,
    val total: Int,
    val status: Status,
    /** Seconds left when last worked out; null for a step with no timer. */
    val remaining: Long?,
    /** While running, on this phone's clock. */
    val endsAt: Instant?,
    /** The session is over by itself after this. */
    val expiresAt: Instant,
    val canTap: Boolean,
) {
    public enum class Status(
        public val raw: String,
    ) {
        WAITING("waiting"),
        READY("ready"),
        RUNNING("running"),
        PAUSED("paused"),
    }

    public fun isTimeUp(at: Instant): Boolean = status == Status.RUNNING && endsAt?.let { it <= at } == true

    public fun encode(): ByteArray =
        JsonObject(
            buildMap<String, JsonElement> {
                put("stepID", JsonPrimitive(stepId))
                put("text", JsonPrimitive(text))
                put("number", JsonPrimitive(number))
                put("total", JsonPrimitive(total))
                put("status", JsonPrimitive(status.raw))
                remaining?.let { put("remaining", JsonPrimitive(it)) }
                endsAt?.let { put("endsAt", JsonPrimitive(it.epochSecond)) }
                put("expiresAt", JsonPrimitive(expiresAt.epochSecond))
                put("canTap", JsonPrimitive(canTap))
            },
        ).toString().toByteArray(Charsets.UTF_8)

    public companion object {
        public const val MAX_TEXT: Int = 200

        /** Null for none, or one that can't be read. */
        public fun decode(bytes: ByteArray?): CookingGlance? =
            runCatching {
                val o = Json.parseToJsonElement((bytes ?: return null).toString(Charsets.UTF_8)) as JsonObject

                fun text(key: String): String? = (o[key] as? JsonPrimitive)?.content

                fun number(key: String): Long? = text(key)?.toLongOrNull()
                CookingGlance(
                    stepId = text("stepID")!!,
                    text = text("text")!!,
                    number = number("number")!!.toInt(),
                    total = number("total")!!.toInt(),
                    status = Status.entries.first { it.raw == text("status") },
                    remaining = number("remaining"),
                    endsAt = number("endsAt")?.let(Instant::ofEpochSecond),
                    expiresAt = Instant.ofEpochSecond(number("expiresAt")!!),
                    canTap = text("canTap") == "true",
                )
            }.getOrNull()
    }
}
