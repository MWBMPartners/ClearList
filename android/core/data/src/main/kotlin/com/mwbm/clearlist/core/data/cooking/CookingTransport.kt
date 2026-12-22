package com.mwbm.clearlist.core.data.cooking

import com.mwbm.clearlist.core.featureslogic.CookQueuedTap
import com.mwbm.clearlist.core.featureslogic.CookRefusal
import com.mwbm.clearlist.core.featureslogic.CookReply
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseRest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/** A call that didn't give a session. */
public class CookingRefused(
    public val refusal: CookRefusal,
) : Exception(refusal.name)

/** The `clearlist_cook_*` calls (API_CONTRACT §16.6); a test's fake answers them. Each throws [CookingRefused]. */
public interface CookingTransport {
    public suspend fun start(
        project: String,
        plan: String,
        cooks: List<String>,
    ): CookReply

    /** [session] null: the project's live one, with no taps. */
    public suspend fun sync(
        project: String,
        session: String?,
        after: Int,
        events: JsonArray,
    ): CookReply

    public suspend fun end(
        project: String,
        session: String,
    )
}

/** What goes on the wire. */
public object CookingWire {
    public const val START_PATH: String = "/rest/v1/rpc/clearlist_cook_start"
    public const val SYNC_PATH: String = "/rest/v1/rpc/clearlist_cook_sync"
    public const val END_PATH: String = "/rest/v1/rpc/clearlist_cook_end"

    public fun startBody(
        project: String,
        plan: String,
        cooks: List<String>,
    ): JsonObject =
        buildJsonObject {
            put("p_project", project)
            put("p_plan", plan)
            putJsonArray("p_cooks") { cooks.forEach { add(it) } }
        }

    public fun syncBody(
        project: String,
        session: String?,
        after: Int,
        events: JsonArray,
    ): JsonObject =
        buildJsonObject {
            put("p_project", project)
            if (session == null) put("p_session", JsonNull) else put("p_session", session)
            put("p_after", after)
            put("p_events", events)
        }

    public fun endBody(
        project: String,
        session: String,
    ): JsonObject =
        buildJsonObject {
            put("p_project", project)
            put("p_session", session)
        }

    /** The queued taps: each says how long ago it was at [ago], never the phone's time. */
    public fun events(
        taps: List<CookQueuedTap>,
        ago: (CookQueuedTap) -> Long,
    ): JsonArray =
        buildJsonArray {
            for (tap in taps) {
                add(
                    buildJsonObject {
                        put("id", tap.id)
                        put("kind", tap.kind)
                        put("step", tap.step)
                        put("ago", maxOf(0L, ago(tap)))
                        put("seen", tap.seen)
                    },
                )
            }
        }
}

public class SupabaseCookingTransport(
    private val rest: SupabaseRest,
) : CookingTransport {
    private suspend fun call(
        path: String,
        body: JsonObject,
    ): String {
        val reply: HttpResponse =
            try {
                rest.billRequest(path, "POST", body)
            } catch (_: IOException) {
                throw CookingRefused(CookRefusal.OFFLINE)
            } catch (_: SupabaseError) {
                throw CookingRefused(CookRefusal.OFFLINE)
            } catch (_: CancellationException) {
                // The account changed under the call; a cancelled caller still cancels.
                currentCoroutineContext().ensureActive()
                throw CookingRefused(CookRefusal.OFFLINE)
            }
        if (reply.status !in 200..299) throw CookingRefused(CookRefusal.from(reply.status, reply.body))
        return reply.body
    }

    private fun session(body: String): CookReply = CookReply.decode(body) ?: throw CookingRefused(CookRefusal.OFFLINE)

    override suspend fun start(
        project: String,
        plan: String,
        cooks: List<String>,
    ): CookReply = session(call(CookingWire.START_PATH, CookingWire.startBody(project, plan, cooks)))

    override suspend fun sync(
        project: String,
        session: String?,
        after: Int,
        events: JsonArray,
    ): CookReply = session(call(CookingWire.SYNC_PATH, CookingWire.syncBody(project, session, after, events)))

    override suspend fun end(
        project: String,
        session: String,
    ) {
        call(CookingWire.END_PATH, CookingWire.endBody(project, session))
    }
}
