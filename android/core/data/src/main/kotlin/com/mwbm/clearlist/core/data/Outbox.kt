package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/** A call whose failure (offline, the account changed) reads as no answer; this coroutine's own cancellation still ends it. */
internal suspend fun <T> attempt(call: suspend () -> T): T? =
    try {
        call()
    } catch (_: CancellationException) {
        currentCoroutineContext().ensureActive()
        null
    } catch (_: Exception) {
        null
    }

/** The bills', votes' and trip AI's files: `{"v":…,"scope":"<user id>",…}`, each read back only for the account that wrote it. */
internal object ScopedJsonFile {
    /** Null when the file is missing, unreadable, another version's or another account's. */
    fun read(
        file: File,
        scope: String,
        version: Long,
    ): JsonObject? = readJson(file)?.takeIf { BillWire.int64(it["v"]) == version && BillWire.string(it["scope"]) == scope }

    /** A guest has no files. */
    fun write(
        file: File,
        scope: String,
        version: Long,
        members: JsonObjectBuilder.() -> Unit,
    ) {
        if (scope == ClearList.GUEST_SCOPE) return
        val json =
            buildJsonObject {
                put("v", version)
                put("scope", scope)
                members()
            }
        writeAtomically(file, json.toString())
    }
}
