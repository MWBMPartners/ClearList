package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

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

/**
 * The jobs of a bills' or votes' outbox (iOS `OutboxRunner`, ServicesOutbox.swift): one send at a time, the retry after a
 * failure, and the work launched beside them.
 */
internal class OutboxRunner(
    private val scope: CoroutineScope,
    /** Waits [Duration] and answers whether to go on (false once cancelled). */
    private val sleep: suspend (Duration) -> Boolean,
    /** Sends what is waiting. */
    private val send: suspend () -> Unit,
) {
    var failures = 0
    private var flushJob: Job? = null
    private var retryJob: Job? = null
    private val tasks = LinkedHashMap<UUID, Job>()

    /** A call while a run is going waits for it. */
    suspend fun flush() {
        flushJob?.let {
            it.join()
            return
        }
        lateinit var job: Job
        job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    send()
                } finally {
                    if (flushJob === job) flushJob = null
                }
            }
        flushJob = job
        job.join()
    }

    /** One more failure: a run of its own after 1, 2, 4, 8, 16, then 30 s for every later one. */
    fun backOff() {
        failures += 1
        retry(RETRY_DELAYS[(failures - 1).coerceIn(0, RETRY_DELAYS.size - 1)])
    }

    /** A run after [delay], in place of any already waiting. */
    fun retry(delay: Duration) {
        retryJob?.cancel()
        lateinit var job: Job
        job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    if (!sleep(delay) || !isActive) return@launch
                } finally {
                    if (retryJob === job) retryJob = null
                }
                // A timer's flush: after the run that set it (which may still be ending), a run of its own.
                flushJob?.join()
                flush()
            }
        retryJob = job
        job.start()
    }

    fun launch(work: suspend () -> Unit) {
        val id = UUID.randomUUID()
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    work()
                } finally {
                    tasks.remove(id)
                }
            }
        tasks[id] = job
        job.start()
    }

    /** Stops the retry, the send and every launched job. */
    fun suspend() {
        retryJob?.cancel()
        retryJob = null
        flushJob?.cancel()
        flushJob = null
        tasks.values.toList().forEach { it.cancel() }
        tasks.clear()
    }

    /** Waits until nothing launched, sending or waiting to retry is left, nor any of [others] (tests). */
    suspend fun settle(others: () -> List<Job?>) {
        repeat(SETTLE_ROUNDS) {
            val next =
                tasks.values.firstOrNull { !it.isCompleted }
                    ?: (listOf(flushJob, retryJob) + others()).filterNotNull().firstOrNull { !it.isCompleted }
                    ?: return
            next.join()
        }
    }

    private companion object {
        val RETRY_DELAYS = listOf(1, 2, 4, 8, 16, 30).map { it.seconds }
        const val SETTLE_ROUNDS = 1_000
    }
}
