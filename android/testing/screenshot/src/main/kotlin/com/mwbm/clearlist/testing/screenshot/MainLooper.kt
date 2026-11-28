package com.mwbm.clearlist.testing.screenshot

import android.os.Looper
import android.os.Message
import android.os.MessageQueue
import android.os.SystemClock
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The main looper, run by a Robolectric test with a deadline (every module whose tests run on Robolectric has this one
 * on its test classpath). `ShadowLooper.idle()` and `idleFor()` run tasks until none is due and never return while the
 * main looper keeps getting new work, so a wait built on them never reaches its own deadline. Here the looper is stepped
 * one task at a time, the deadline is checked at every step, and a timeout fails naming what the looper ran meanwhile and
 * what it still has queued, so the work that keeps it busy shows. (`:app`'s unit tests that hung for hours weren't this:
 * the whole JVM froze, see [SerializedSQLiteConnection].)
 */
public object MainLooper {
    /** What a test waits for by default, as the waits this replaces did. */
    public val TIMEOUT: Duration = 10.seconds

    /**
     * Runs the main looper's due tasks, one at a time, until none is (what `shadowOf(Looper.getMainLooper()).idle()`
     * does), failing once [timeout] has passed.
     */
    public fun idle(timeout: Duration = TIMEOUT) {
        val watch = Watch("the main looper to go idle", timeout)
        watch.idle()
    }

    /**
     * Moves the test's clock on by [duration], running every task due by then in time order (what
     * `shadowOf(Looper.getMainLooper()).idleFor(duration)` does, ShadowPausedLooper's IdleForRunnable), failing once
     * [timeout] of real time has passed.
     */
    public fun idleFor(
        duration: java.time.Duration,
        timeout: Duration = TIMEOUT,
    ) {
        val watch = Watch("the main looper to run ${duration.toMillis()} ms of its tasks", timeout)
        val looper = shadowOf(Looper.getMainLooper())
        val end = SystemClock.uptimeMillis() + duration.toMillis()
        var next = looper.nextScheduledTaskTime.toMillis()
        while (next != 0L && next <= end) {
            watch.check()
            ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(next - SystemClock.uptimeMillis()))
            watch.idle()
            next = looper.nextScheduledTaskTime.toMillis()
        }
        ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(end - SystemClock.uptimeMillis()))
        watch.idle()
    }

    /**
     * Waits for [condition], running the main looper's due tasks before each look and sleeping [poll] between looks;
     * fails naming [what] once [timeout] has passed.
     */
    public fun waitFor(
        what: String,
        timeout: Duration = TIMEOUT,
        poll: Long = 10,
        condition: () -> Boolean,
    ) {
        val watch = Watch(what, timeout)
        while (!condition()) {
            watch.check()
            watch.idle()
            if (condition()) return
            watch.check()
            Thread.sleep(poll)
        }
    }

    /** One wait: its deadline, and what the looper ran while it lasted. */
    private class Watch(
        private val what: String,
        private val timeout: Duration,
    ) {
        private val deadline = System.nanoTime() + timeout.inWholeNanoseconds
        private val ran = LinkedHashMap<String, Int>()
        private var steps = 0L
        private val looper = shadowOf(Looper.getMainLooper())

        /** Steps the looper until nothing is due, checking the deadline before every task. */
        fun idle() {
            while (!looper.isIdle) {
                check()
                head()?.let { message -> describe(message).let { ran[it] = (ran[it] ?: 0) + 1 } }
                steps += 1
                looper.runOneTask()
            }
        }

        fun check() {
            if (System.nanoTime() < deadline) return
            throw AssertionError(
                buildString {
                    append("Timed out after $timeout waiting for $what. ")
                    append("The main looper ran $steps tasks meanwhile")
                    if (ran.isNotEmpty()) {
                        append(", most often: ")
                        append(
                            ran.entries
                                .sortedByDescending { it.value }
                                .take(MOST)
                                .joinToString("; ") { "${it.value} × ${it.key}" },
                        )
                    }
                    append(". Still queued: ")
                    append(queued().ifEmpty { listOf("nothing") }.joinToString("; "))
                },
            )
        }
    }

    // The queue's messages, read for the diagnosis only. In PAUSED looper mode Robolectric's own accessors
    // (`ShadowPausedMessageQueue.getHead`, `ShadowMessage.getNext`) throw, so the queue's list is read as its fields hold
    // it (`MessageQueue.mMessages`, `Message.next`), under the queue's lock as MessageQueue reads it. A queue that can't be
    // read that way reads as "unreadable", and the looper still runs through `runOneTask`.
    private val messagesField = runCatching { MessageQueue::class.java.getDeclaredField("mMessages").apply { isAccessible = true } }
    private val nextField = runCatching { Message::class.java.getDeclaredField("next").apply { isAccessible = true } }

    /** The queued messages, first due first, at most [limit]; null when the queue can't be read. */
    private fun messages(limit: Int): List<Message>? {
        val queue = Looper.getMainLooper().queue
        val first = messagesField.getOrNull() ?: return null
        val next = nextField.getOrNull() ?: return null
        return try {
            synchronized(queue) {
                val found = mutableListOf<Message>()
                var message = first.get(queue) as Message?
                while (message != null && found.size < limit) {
                    found += message
                    message = next.get(message) as Message?
                }
                found
            }
        } catch (_: ReflectiveOperationException) {
            null
        }
    }

    /** The message the looper runs next (the first due one with a handler: a sync barrier holds none). */
    private fun head(): Message? = messages(MOST * 4)?.firstOrNull { it.target != null }

    /** Every message the main looper has queued, as [describe] names them, with when each is due. */
    private fun queued(): List<String> {
        val now = SystemClock.uptimeMillis()
        val messages = messages(MOST * 4) ?: return listOf("unreadable")
        return messages.map { message ->
            val due = message.`when` - now
            "${describe(message)} (${if (due <= 0) "due" else "in $due ms"})"
        }
    }

    /** A message by what it runs: its callback (a coroutine's continuation names its suspend function), else its handler. */
    private fun describe(message: Message): String {
        val callback = message.callback
        val target = message.target
        return when {
            callback != null -> "${callback.javaClass.name} [${callback.toString().take(TEXT)}]"
            target != null -> "${target.javaClass.name} what=${message.what}${message.obj?.let { " obj=${it.javaClass.name}" }.orEmpty()}"
            else -> "a sync barrier"
        }
    }

    private const val MOST = 8
    private const val TEXT = 240
}
