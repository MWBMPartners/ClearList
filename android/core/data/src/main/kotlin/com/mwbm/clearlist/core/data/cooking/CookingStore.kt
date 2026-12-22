package com.mwbm.clearlist.core.data.cooking

import com.mwbm.clearlist.core.featureslogic.CookSessionState
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/**
 * Where cooking is kept (iOS `CookingStore`): one file per account, so one account never opens another's session. Beside
 * them, the ids of the alarms set, which iOS asks the notification centre for and Android can't list.
 */
public class CookingStore(
    private val directory: File,
) {
    private fun file(scope: String): File =
        File(
            directory,
            scope.map { if (it.isLetterOrDigit() || it == '-') it else '_' }.joinToString("") + ".json",
        )

    private val ledger: File get() = File(directory, LEDGER)

    public fun load(scope: String): CookSessionState? =
        try {
            file(scope).takeIf { it.isFile }?.let { JSON.decodeFromString(CookSessionState.serializer(), it.readText()) }
        } catch (_: IOException) {
            null
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    public fun save(
        state: CookSessionState,
        scope: String,
    ) {
        write(file(scope), JSON.encodeToString(CookSessionState.serializer(), state))
    }

    public fun delete(scope: String) {
        file(scope).delete()
    }

    /** Signing out, or deleting the account, takes its session with it: only this account's and the guest's are kept. */
    public fun deleteAll(except: Set<String>) {
        val keep = except.mapTo(HashSet()) { file(it).name }
        directory
            .listFiles()
            .orEmpty()
            .filter { it.name != LEDGER && it.name !in keep }
            .forEach { it.delete() }
    }

    /** The alarms set and not yet cancelled, and the account they are for. */
    public fun alarms(): Alarms {
        val lines =
            try {
                if (ledger.isFile) ledger.readLines().filter { it.isNotEmpty() } else emptyList()
            } catch (_: IOException) {
                emptyList()
            }
        return Alarms(lines.firstOrNull(), lines.drop(1).toCollection(LinkedHashSet()))
    }

    public fun setAlarms(
        scope: String,
        ids: Set<String>,
    ) {
        if (ids.isEmpty()) ledger.delete() else write(ledger, (listOf(scope) + ids).joinToString("\n"))
    }

    public data class Alarms(
        val scope: String?,
        val ids: Set<String>,
    )

    /** Whole or not at all: a half-written session would lose the queue. */
    private fun write(
        target: File,
        text: String,
    ) {
        try {
            directory.mkdirs()
            val next = File(directory, target.name + ".tmp")
            next.writeText(text)
            if (!next.renameTo(target)) next.delete()
        } catch (_: IOException) {
            // The disk is full: the session goes on in memory.
        }
    }

    private companion object {
        const val LEDGER = "alarms"
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
