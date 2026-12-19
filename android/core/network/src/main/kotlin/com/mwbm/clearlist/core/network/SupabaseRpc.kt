package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.PushPlatform
import com.mwbm.clearlist.core.model.RsvpStatus
import com.mwbm.clearlist.core.sync.ListAlertPrefs
import com.mwbm.clearlist.core.sync.ListAlertsHost
import com.mwbm.clearlist.core.sync.NotifyReply
import com.mwbm.clearlist.core.sync.SyncJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** `rpc/accept_invite`'s answer. Errors come back as HTTP 200 with only [error] set. */
@Serializable
public data class AcceptInviteResult(
    val success: Boolean? = null,
    val error: String? = null,
    val role: String? = null,
    @SerialName("already_member") val alreadyMember: Boolean? = null,
    @SerialName("list_id") val listId: String? = null,
    @SerialName("list_name") val listName: String? = null,
    @SerialName("list_emoji") val listEmoji: String? = null,
    @SerialName("list_type") val listType: String? = null,
    @SerialName("accent_color_hex") val accentColorHex: String? = null,
    val budget: Double? = null,
    @SerialName("owner_id") val ownerId: String? = null,
) {
    /** Joined (or already a member) of a list with a readable id; anything else is a failure. */
    val joinedListId: UUID? get() = listId?.takeIf { success == true }?.let { runCatching { UUID.fromString(it) }.getOrNull() }
}

/** A join code as the server makes it (API_CONTRACT §3.43). */
@Serializable
public data class JoinCode(
    /** `ABCDE-FGHJK`. */
    val code: String,
    /** `YYYY-MM-DDTHH:MM:SSZ`: 15 minutes on, or the invite's expiry if sooner. */
    val expiresAt: String,
)

/** What a failed join-code call means (API_CONTRACT §3.43). */
public object JoinCodes {
    /**
     * The server's switch for standalone watches is off (`0A000 join_codes_off`, matched on the error's code and not the
     * status), or the server has no such function (404 `PGRST202`): either way the feature isn't there.
     */
    public fun isOff(error: SupabaseError.Http): Boolean = error.code == "0A000" || (error.status == 404 && error.code == "PGRST202")
}

/** RPCs and Edge functions (API_CONTRACT §3), as iOS calls them. */
public class SupabaseRpc(
    private val config: SupabaseConfig,
    private val auth: AuthClient,
    private val rest: SupabaseRest,
) {
    // Invites

    /** Joins a list. The server checks the token hash, expiry, revocation and use limit, then adds the membership. */
    public suspend fun acceptInvite(token: String): AcceptInviteResult =
        SupabaseRest.decode(rpc("accept_invite", buildJsonObject { put("p_token", token) }), AcceptInviteResult.serializer())

    // Join codes (docs/widgets/DESIGN.md §7.6; API_CONTRACT §3.43)

    /**
     * Makes a one-time code for a watch to join through [inviteId] (`clearlist_create_join_code`, API_CONTRACT §3.43): ten
     * symbols shown as `ABCDE-FGHJK`, good for 15 minutes. The code is shown once and never stored or logged. Fails with
     * [SupabaseError.Http]; [JoinCodes.isOff] says whether the server's switch for standalone watches is off.
     */
    public suspend fun createJoinCode(inviteId: UUID): JoinCode =
        SupabaseRest.decode(
            rpc("clearlist_create_join_code", buildJsonObject { put("p_invite", Ids.wire(inviteId)) }),
            JoinCode.serializer(),
        )

    // Push and alerts

    /** Links this device's push token to the account. Android always registers FCM; `environment` is still required. */
    public suspend fun registerPushDevice(
        token: String,
        environment: String,
        platform: PushPlatform,
        key: String? = null,
    ) {
        fun body(withKey: Boolean) =
            buildJsonObject {
                put("p_token", token)
                put("p_environment", environment)
                // iOS's two-argument call means APNs; the column defaults to it.
                if (platform != PushPlatform.APNS) put("p_platform", platform.raw)
                // The end-to-end push key (PUSH_E2E.md section 4.1); every registration carries it.
                if (withKey && key != null) put("p_key", key)
            }
        try {
            rpc("clearlist_register_push_device", body(withKey = true))
        } catch (e: SupabaseError.Http) {
            // A server from before the key migration answers 404 PGRST202: repeat the call once without the key.
            if (key == null || e.status != 404 || e.code != "PGRST202") throw e
            rpc("clearlist_register_push_device", body(withKey = false))
        }
    }

    public suspend fun unregisterPushDevice(token: String) {
        rpc("clearlist_unregister_push_device", buildJsonObject { put("p_token", token) })
    }

    /**
     * Tells the server this device's ongoing shopping notice shows [listIds] (API_CONTRACT §3.4a): the FCM token and no activity
     * token, so other members' ticks reach it as sealed `live` pushes. Every failure is the caller's to ignore: a server without
     * the migration answers 404 `PGRST202`, and the notice still runs.
     */
    public suspend fun registerLiveActivity(
        deviceToken: String,
        listIds: List<UUID>,
    ) {
        rpc(
            "clearlist_register_live_activity",
            buildJsonObject {
                put("p_device_token", deviceToken)
                put("p_kind", "shopping")
                put("p_lists", JsonArray(listIds.map { JsonPrimitive(Ids.wire(it)) }))
            },
        )
    }

    /** The shopping notice ended (API_CONTRACT §3.4a): idempotent, and only the caller's own row goes. */
    public suspend fun endLiveActivity(deviceToken: String) {
        rpc(
            "clearlist_end_live_activity",
            buildJsonObject {
                put("p_device_token", deviceToken)
                put("p_kind", "shopping")
            },
        )
    }

    public suspend fun fetchListAlertPrefs(): ListAlertPrefs =
        SupabaseRest.decode(rpc("clearlist_notification_prefs", JsonObject(emptyMap())), ListAlertPrefs.serializer())

    public suspend fun setListAlertPrefs(prefs: ListAlertPrefs): ListAlertPrefs =
        SupabaseRest.decode(
            rpc(
                "clearlist_set_notification_prefs",
                buildJsonObject {
                    put("p_items_given", prefs.itemsGiven)
                    put("p_items_collected", prefs.itemsCollected)
                },
            ),
            ListAlertPrefs.serializer(),
        )

    /** Mutes or unmutes one shared list's alerts for the caller. True when their membership row matched. */
    public suspend fun setListMuted(
        listId: UUID,
        muted: Boolean,
    ): Boolean =
        rpc(
            "clearlist_set_list_muted",
            buildJsonObject {
                put("p_list", Ids.wire(listId))
                put("p_muted", muted)
            },
        ).trim() == "true"

    /** The caller's reply to a list's event; null takes it back. */
    public suspend fun setRsvp(
        listId: UUID,
        status: RsvpStatus?,
    ) {
        rpc(
            "clearlist_set_rsvp",
            buildJsonObject {
                put("p_list", Ids.wire(listId))
                put("p_status", status?.let { JsonPrimitive(it.raw) } ?: JsonNull)
            },
        )
    }

    /** Asks `list-notify` to tell a shared list what the user did. The raw reply goes back; see `ListAlerts.outcome`. */
    public suspend fun notifyList(
        listId: UUID,
        kind: ListAlertKind,
        itemIds: List<UUID>,
    ): HttpResponse =
        edgeFunction(
            "list-notify",
            buildJsonObject {
                put("listId", Ids.wire(listId))
                put("kind", kind.raw)
                if (itemIds.isNotEmpty()) put("itemIds", JsonArray(itemIds.map { JsonPrimitive(Ids.wire(it)) }))
            },
            NOTIFY_TIMEOUT,
        )

    // Link previews

    /**
     * Asks `link-preview` for a page's title, picture and price (iOS `SupabaseManager.linkPreview`,
     * ServicesSupabaseManager.swift:1280-1285; API_CONTRACT §3.14). [language] is a BCP 47 tag for the page's
     * Accept-Language; the server falls back to en-GB. The raw reply comes back: [LinkPreviewReply.outcome] reads it.
     */
    public suspend fun linkPreview(
        url: String,
        language: String,
    ): HttpResponse =
        edgeFunction(
            "link-preview",
            buildJsonObject {
                put("url", url)
                put("language", language)
            },
            LINK_PREVIEW_TIMEOUT,
        )

    // Places and weather (holiday plan M4)

    /**
     * Asks `places` to autocomplete, geocode or time a journey (API_CONTRACT §3.15; Android's place search, as iPhone
     * searches with MapKit and has no such call). [body] is the op's request ([PlacesReply] builds them); the raw reply
     * comes back for [PlacesReply.suggestions] or [PlacesReply.places] to read. The server's own deadline is 8 s.
     */
    public suspend fun places(body: JsonObject): HttpResponse = edgeFunction("places", body, PLACES_TIMEOUT)

    /**
     * Asks `weather` for a place's days or one day's hours (iOS `SupabaseManager.weather`,
     * ServicesSupabaseManager.swift:1232-1280; API_CONTRACT §3.16). [body] comes from `WeatherRequest`; the raw reply
     * comes back for [WeatherReply.days] or [WeatherReply.hours] to read. The server's own deadline is 10 s.
     */
    public suspend fun weather(body: JsonObject): HttpResponse = edgeFunction("weather", body, WEATHER_TIMEOUT)

    // Receipts

    /**
     * Asks `parse-receipt` which runs of a photo's OCR [lines] to paint over (`mode: "redact-plan"`, IMAGE_REDACTION §2.1;
     * 15 s). No model call and no scan used. Any failure throws: the caller then doesn't send the photo.
     */
    public suspend fun redactPlan(lines: List<String>): RedactPlan {
        val reply = edgeFunction("parse-receipt", PhotoRedactionWire.planBody(lines), REDACT_PLAN_TIMEOUT)
        return PhotoRedactionWire.plan(reply.status, reply.body)
    }

    /** The account's AI scan allowance this month. */
    public suspend fun fetchScanBalance(): ScanBalance = ScanBalance.decodeRpc(rpc("clearlist_scan_balance", JsonObject(emptyMap())))

    /**
     * Sends a JPEG receipt (standard base64) to `parse-receipt`. Throws
     * [ScanLimitError] when the month's AI scans are used up and
     * [SupabaseError.RateLimited] after too many failed attempts.
     */
    public suspend fun parseReceipt(
        imageBase64: String,
        mimeType: String = "image/jpeg",
        redaction: RedactionAttachment? = null,
    ): ReceiptResponse {
        val reply =
            edgeFunction(
                "parse-receipt",
                buildJsonObject {
                    put("imageBase64", imageBase64)
                    put("mimeType", mimeType)
                }.let { body -> redaction?.addTo(body) ?: body },
                RECEIPT_TIMEOUT,
            )
        return receiptResponse(reply.status, reply.body)
    }

    /**
     * Reads a restaurant bill (`parse-receipt` `mode: "bill"`, M7 §3.1; iOS `parseBill`, ServicesSupabaseManager.swift:1074-1084).
     * It reserves one of the same monthly AI scans as a receipt, and the server gives it back on any failure.
     * [currencyHint] (the device's currency) is sent only when it's three letters A-Z ([billScanBody]). Throws as
     * [parseReceipt] does, and [BillScanError.Unavailable] when the server has no bill mode yet.
     */
    public suspend fun parseBill(
        imageBase64: String,
        currencyHint: String?,
        redaction: RedactionAttachment? = null,
    ): BillResponse {
        val reply = edgeFunction("parse-receipt", billScanBody(imageBase64, currencyHint, redaction), RECEIPT_TIMEOUT)
        return billResponse(reply.status, reply.body)
    }

    /**
     * Reads a booking (`parse-receipt` `mode: "booking"`, M9b design §1.4; iOS `parseBooking`): one of the same monthly AI
     * scans as a receipt, which the server gives back on any failure. [body] is [bookingScanBody]. Throws as [parseReceipt]
     * does, and [BookingImportError.Unavailable] when the server has no booking mode yet.
     */
    public suspend fun parseBooking(body: JsonObject): BookingResponse {
        val reply = edgeFunction("parse-receipt", body, RECEIPT_TIMEOUT)
        return bookingResponse(reply.status, reply.body)
    }

    /**
     * Asks `list-notify` to announce a shared bill to its other members (kind `bill`, M7 §4.1; iOS `notifyBill`,
     * ServicesSupabaseManager.swift:1223-1229): `{listId, kind: "bill", billId}`, lowercase, 20 s. The raw reply comes back;
     * the bill outbox reads it. The server sends it once per bill, for its creator only.
     */
    public suspend fun notifyBill(
        listId: UUID,
        billId: UUID,
    ): HttpResponse =
        edgeFunction(
            "list-notify",
            buildJsonObject {
                put("listId", Ids.wire(listId))
                put("kind", "bill")
                put("billId", Ids.wire(billId))
            },
            NOTIFY_TIMEOUT,
        )

    /**
     * Asks `list-notify` to announce a payment's step (kind `settlement`, M8 §3.5.6; iOS `notifySettlement`):
     * `{listId, kind: "settlement", settlementId}` (any row of the payment), lowercase, 20 s. The server picks the step and
     * its hearer; the raw reply comes back for the outbox.
     */
    public suspend fun notifySettlement(
        listId: UUID,
        settlementId: UUID,
    ): HttpResponse =
        edgeFunction(
            "list-notify",
            buildJsonObject {
                put("listId", Ids.wire(listId))
                put("kind", "settlement")
                put("settlementId", Ids.wire(settlementId))
            },
            NOTIFY_TIMEOUT,
        )

    /** The ECB's daily rates (the `fx` function, M8 §4.3; iOS `fx()`): `POST {}`, 15 s. The raw reply comes back for `FxReplies`. */
    public suspend fun fx(): HttpResponse = edgeFunction("fx", JsonObject(emptyMap()), FX_TIMEOUT)

    // Recipes

    /** A recipe by its share code. Public recipes read without signing in. */
    public suspend fun fetchRecipe(shareCode: String): SharedRecipe {
        val code = PagedPull.queryValue(shareCode) ?: throw SupabaseError.InvalidUrl()
        val reply = recipeGet("/rest/v1/recipes?share_code=eq.$code&select=*", "Recipe fetch failed")
        return SupabaseRest.decode(reply, ListSerializer(SharedRecipe.serializer())).firstOrNull()
            ?: throw SupabaseError.Http(404, "Recipe not found (code: $shareCode)")
    }

    public suspend fun fetchIngredients(recipeId: String): List<SharedRecipeIngredient> {
        val id = PagedPull.queryValue(recipeId) ?: throw SupabaseError.InvalidUrl()
        val reply = recipeGet("/rest/v1/recipe_ingredients?recipe_id=eq.$id&order=sort_order.asc&select=*", "Ingredients fetch failed")
        return SupabaseRest.decode(reply, ListSerializer(SharedRecipeIngredient.serializer()))
    }

    /**
     * With the session when one is usable (refreshed first: a stored token is
     * often expired on a cold launch from a recipe link, and an expired JWT is
     * refused even for public rows), otherwise with the anon key.
     */
    private suspend fun recipeGet(
        path: String,
        failure: String,
    ): String {
        val bearer = auth.refreshIfNeeded() ?: config.anonKey
        val reply = auth.send(SupabaseRequests.recipe(config, path, bearer))
        if (reply.status != 200) throw SupabaseError.Http(reply.status, failure)
        return reply.body
    }

    // Plumbing

    /** `POST /rest/v1/rpc/<name>`; zero-argument RPCs get `{}`. */
    private suspend fun rpc(
        name: String,
        body: JsonObject,
    ): String = rest.request("/rest/v1/rpc/$name", "POST", body)

    /** POSTs to an Edge Function as the signed-in account and hands back the raw reply. */
    public suspend fun edgeFunction(
        name: String,
        body: JsonObject,
        timeout: Duration,
    ): HttpResponse {
        val lease = auth.accountLease
        val token = auth.validToken()
        auth.validate(lease)
        SupabaseRest.requireFinite(body)
        return auth.send(SupabaseRequests.function(config, name, token, body), timeout)
    }

    public companion object {
        public val NOTIFY_TIMEOUT: Duration = 20.seconds

        /** iOS `edgeFunction("fx", …, timeout: 15)`. */
        public val FX_TIMEOUT: Duration = 15.seconds
        public val RECEIPT_TIMEOUT: Duration = 90.seconds

        /** The redaction plan call (IMAGE_REDACTION §4.1 step 3). */
        public val REDACT_PLAN_TIMEOUT: Duration = 15.seconds

        /** iOS `edgeFunction("link-preview", …, timeout: 12)`: the server's own deadline is 8 s. */
        public val LINK_PREVIEW_TIMEOUT: Duration = 12.seconds

        /** `places` (M4 design §5): the server's deadline is 8 s, as link-preview's. */
        public val PLACES_TIMEOUT: Duration = 12.seconds

        /** iOS `edgeFunction("weather", …, timeout: 15)`: the server's own deadline is 10 s. */
        public val WEATHER_TIMEOUT: Duration = 15.seconds

        /** What a `parse-receipt` reply means (iOS `receiptResponse(status:data:)`). */
        public fun receiptResponse(
            status: Int,
            body: String,
        ): ReceiptResponse {
            ScanLimitError.from(status, body)?.let { throw it }
            PhotoRedactionWire.stale(status, body)?.let { throw it }
            if (status == 429) throw SupabaseError.RateLimited(messageOr(body, "Too many scan attempts. Try again later."))
            if (status != 200) throw SupabaseError.Http(status, messageOr(body, "HTTP $status"))
            val json =
                try {
                    SyncJson.parseToJsonElement(body) as? JsonObject
                } catch (e: IllegalArgumentException) {
                    throw SupabaseError.DecodingFailed(e.message ?: "parse-receipt")
                } ?: throw SupabaseError.DecodingFailed("parse-receipt returned no object")
            val receipt = SupabaseRest.decode(json["receipt"]?.toString() ?: "null", SupabaseReceipt.serializer())
            return ReceiptResponse(receipt, ScanBalance.from(json))
        }

        /** `{"mode":"bill","imageBase64":…,"currencyHint":…}`, the hint only when it's exactly three letters A-Z (iOS `billScanBody`, :1001-1005). */
        public fun billScanBody(
            imageBase64: String,
            currencyHint: String?,
            redaction: RedactionAttachment? = null,
        ): JsonObject =
            buildJsonObject {
                put("mode", "bill")
                put("imageBase64", imageBase64)
                currencyHint?.takeIf { hint -> hint.length == 3 && hint.all { it in 'A'..'Z' } }?.let { put("currencyHint", it) }
            }.let { body -> redaction?.addTo(body) ?: body }

        /**
         * [receiptResponse]'s mapping (402 `scan_limit`, 429, other statuses), for a bill (iOS `billResponse`,
         * ServicesSupabaseManager.swift:1092-1110); a 200 without a `bill` (an older server's grocery `receipt`) is
         * [BillScanError.Unavailable].
         */
        public fun billResponse(
            status: Int,
            body: String,
        ): BillResponse {
            ScanLimitError.from(status, body)?.let { throw it }
            PhotoRedactionWire.stale(status, body)?.let { throw it }
            if (status == 429) throw SupabaseError.RateLimited(messageOr(body, "Too many scan attempts. Try again later."))
            if (status != 200) throw SupabaseError.Http(status, messageOr(body, "HTTP $status"))
            val json =
                try {
                    SyncJson.parseToJsonElement(body) as? JsonObject
                } catch (e: IllegalArgumentException) {
                    throw SupabaseError.DecodingFailed(e.message ?: "parse-receipt")
                } ?: throw SupabaseError.DecodingFailed("parse-receipt returned no object")
            val bill = (json["bill"] as? JsonObject)?.let(SupabaseBill::from) ?: throw BillScanError.Unavailable()
            return BillResponse(bill, ScanBalance.from(json))
        }

        /**
         * §1.4 exactly: `{"mode":"booking", <one source>, "today", "locale"?, "tripStart"?, "tripEnd"?}` (iOS
         * `bookingScanBody`). An absent value is left out, never `null` (the server answers `<key> must be a string` to a
         * null source); nothing else (`currencyHint`, `mimeType`) is sent, and `ocrText` only with a redacted photo ([RedactionAttachment], DV-02). [locale] is its language-REGION when it
         * has both; the trip's days go together or not at all.
         */
        public fun bookingScanBody(
            source: BookingScanSource,
            today: String,
            locale: Locale,
            tripStart: String?,
            tripEnd: String?,
            redaction: RedactionAttachment? = null,
        ): JsonObject =
            buildJsonObject {
                put("mode", "booking")
                when (source) {
                    is BookingScanSource.Text -> put("text", source.text)
                    is BookingScanSource.Image -> put("imageBase64", source.base64)
                    is BookingScanSource.Pdf -> put("pdfBase64", source.base64)
                }
                put("today", today)
                bookingLocale(locale)?.let { put("locale", it) }
                if (tripStart != null && tripEnd != null) {
                    put("tripStart", tripStart)
                    put("tripEnd", tripEnd)
                }
            }.let { body -> if (source is BookingScanSource.Image) redaction?.addTo(body) ?: body else body }

        /**
         * The request's `locale`: language-REGION, null without both (iOS `locale.language.languageCode` and `locale.region`). The
         * language comes from the language tag, not `Locale.language`: on ART that keeps the old ISO codes (`iw`, `in`, `ji`), where
         * iOS and the JDK say `he`, `id` and `yi`, so a phone in Hebrew would send `iw-IL` (M9b T11; pinned on a device by
         * `:compat:device`).
         */
        internal fun bookingLocale(locale: Locale): String? {
            if (locale.language.isEmpty() || locale.country.isEmpty()) return null
            return locale.toLanguageTag().substringBefore('-') + "-" + locale.country
        }

        /**
         * [billResponse]'s mapping (402 `scan_limit`, 429, other statuses), for a booking (iOS `bookingResponse`); a 422
         * `Unsupported mode` and a 200 without a `booking` (an older server's grocery `receipt`) are
         * [BookingImportError.Unavailable].
         */
        public fun bookingResponse(
            status: Int,
            body: String,
        ): BookingResponse {
            ScanLimitError.from(status, body)?.let { throw it }
            PhotoRedactionWire.stale(status, body)?.let { throw it }
            if (status == 429) throw SupabaseError.RateLimited(messageOr(body, "Too many scan attempts. Try again later."))
            if (status == 422 && messageOr(body, "") == BookingImportError.UNSUPPORTED_MODE) throw BookingImportError.Unavailable()
            if (status != 200) throw SupabaseError.Http(status, messageOr(body, "HTTP $status"))
            val json =
                try {
                    SyncJson.parseToJsonElement(body) as? JsonObject
                } catch (e: IllegalArgumentException) {
                    throw SupabaseError.DecodingFailed(e.message ?: "parse-receipt")
                } ?: throw SupabaseError.DecodingFailed("parse-receipt returned no object")
            val booking = json["booking"] as? JsonObject ?: throw BookingImportError.Unavailable()
            val truncated = (booking["truncated"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: false
            return BookingResponse(booking["entries"], truncated, ScanBalance.from(json))
        }

        private fun messageOr(
            body: String,
            fallback: String,
        ): String = SupabaseError.messageIn(body) ?: fallback
    }
}

/** `ListAlerts`' view of the app: the session, these calls, and whether the list still has edits to upload. */
public class SupabaseListAlertsHost(
    private val auth: AuthClient,
    private val rpc: SupabaseRpc,
    private val unsentItems: (UUID) -> Boolean,
) : ListAlertsHost {
    override val isAuthenticated: Boolean get() = auth.isAuthenticated
    override val accountScope: String get() = auth.accountScope

    override suspend fun notifyList(
        listId: UUID,
        kind: ListAlertKind,
        itemIds: List<UUID>,
    ): NotifyReply = rpc.notifyList(listId, kind, itemIds).let { NotifyReply(it.status, it.body) }

    override suspend fun registerPushDevice(
        token: String,
        environment: String,
        platform: PushPlatform,
        key: String?,
    ) {
        rpc.registerPushDevice(token, environment, platform, key)
    }

    override suspend fun unregisterPushDevice(token: String) {
        rpc.unregisterPushDevice(token)
    }

    override fun hasUnsentItems(listId: UUID): Boolean = unsentItems(listId)

    override suspend fun registerLiveActivity(
        token: String,
        listIds: List<UUID>,
    ) {
        rpc.registerLiveActivity(token, listIds)
    }

    override suspend fun endLiveActivity(token: String) {
        rpc.endLiveActivity(token)
    }
}
