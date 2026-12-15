package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.LocalizedError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Why an AI receipt read failed, worded as iOS words it (`ClaudeReceiptError`, ServicesClaudeReceiptService.swift:379-408). */
public sealed class ClaudeReceiptError(
    message: String,
) : Exception(message),
    LocalizedError {
    /** Signed out and no personal key: nothing can read the receipt with AI. */
    public class NoApiKey : ClaudeReceiptError("No Anthropic API key configured. Add one in Settings → Receipt AI.")

    public class ImageEncodingFailed : ClaudeReceiptError("Could not compress the receipt image for upload.")

    /** The Messages API answered [status]; [body] is its reply, kept for nothing but debugging. */
    public class ApiError(
        public val status: Int,
        public val body: String,
    ) : ClaudeReceiptError(
            when (status) {
                401 -> "Invalid API key (401). Check Settings → Receipt AI."
                429 -> "Rate limited (429). Please wait a moment and try again."
                else -> "API error $status. Check your key and connection."
            },
        )

    /** The reply wasn't a finished turn with a text block. */
    public class ResponseParsingFailed : ClaudeReceiptError("Could not read the API response structure.")

    /** The text Claude wrote isn't a receipt's JSON. */
    public class JsonParseFailed : ClaudeReceiptError("Claude returned data that could not be parsed as a receipt.")
}

/**
 * Reads a receipt photo with the person's own Anthropic key, straight from the device to the Messages API (iOS
 * `ClaudeReceiptService.parseDirect`, ServicesClaudeReceiptService.swift:121-146): the same model, prompt, headers and
 * timeout. The key is sent only in `x-api-key`, never logged or stored by this class. [read] answers Claude's text,
 * which `AiReceipt.parseJson` turns into a receipt; a lost connection is the transport's `IOException`.
 */
public class AnthropicReceiptClient(
    private val transport: HttpTransport,
    private val endpoint: String = ENDPOINT,
) {
    /** Sends [base64] (a standard-base64 JPEG) with [key] and answers the reply's text. */
    public suspend fun read(
        base64: String,
        key: String,
    ): String {
        val reply = transport.send(request(base64, key, endpoint), TIMEOUT)
        if (reply.status != 200) throw ClaudeReceiptError.ApiError(reply.status, reply.body)
        return replyText(reply.body)
    }

    public companion object {
        public const val ENDPOINT: String = "https://api.anthropic.com/v1/messages"
        public const val MODEL: String = "claude-sonnet-5-5"
        public const val ANTHROPIC_VERSION: String = "2023-06-01"

        /** The server-side fallback beta that `fallbacks: "default"` needs. */
        public const val ANTHROPIC_BETA: String = "server-side-fallback-2026-07-01"

        /** iOS `request.timeoutInterval = 90`: receipts can be large; give Claude time. */
        public val TIMEOUT: Duration = 90.seconds

        /**
         * iOS's structured prompt (ServicesClaudeReceiptService.swift:224-264), word for word: JSON only, names told
         * apart from the right-hand price column, a generic `normalizedName` so lines compare across shops, and an
         * honest confidence so unclear lines are flagged for review.
         */
        public val PROMPT: String =
            """
            You are a receipt parser. Analyse this receipt image carefully and extract its contents as JSON.

            CRITICAL RULES:
            1. Return ONLY a valid JSON object — no markdown, no code fences, no explanation.
            2. Distinguish item names from prices. On UK receipts prices appear in the RIGHT column. Item names are in the LEFT/MIDDLE columns.
            3. Include EVERY line item that has a price. Do not skip any products.
            4. For item names: keep the FULL name exactly as printed (e.g. "Tesco 2% Fat Greek Style Yogurt 500g").
            5. For normalizedName: the generic product a shopper would recognise in any store, in lowercase, so the same item compares across shops. Remove the store name, own-brand ranges (Finest, Taste the Difference, Extra Special, Specially Selected, Essential), manufacturer brands when an everyday generic name exists, marketing words (perfectly ripe, ripe & ready, fresh, loose, large, premium, British), weights, sizes, pack counts and prices. Keep words that change what the product is: semi skimmed vs whole, breast vs thighs, red vs green, smoked vs unsmoked, organic, free range, flavours. Examples:
               "Tesco Perfectly Ripe Mango" → "mango"
               "Sainsbury's Taste the Difference Mango" → "mango"
               "Mango Chutney 340g" → "mango chutney"
               "Tesco British Semi Skimmed Milk 2.272L" → "semi skimmed milk"
               "Hovis Soft White Bread 800g" → "white bread"
               "Free Range Eggs 12pk" → "free range eggs"
            6. If a quantity prefix exists like "3 x" or "QTY 3", capture it in the quantity field.
            7. unitPrice = totalPrice / quantity (calculate it).
            8. Ignore loyalty points lines, VAT-code letters (A/B/D), EAN barcodes, cashier names, and store headers.
            9. Use null for fields that are genuinely absent — never 0 for missing totals.
            10. confidence: your honest certainty (0.0–1.0) that BOTH the item name and its price are read correctly. Use 1.0 only for perfectly legible lines; use values below 0.85 for blurry, crumpled, cut-off, or ambiguous lines so they get flagged for review.

            Output this exact JSON structure:
            {
              "storeName": "string",
              "date": "YYYY-MM-DD or null",
              "paymentMethod": "string or null",
              "subtotal": number or null,
              "tax": number or null,
              "total": number or null,
              "items": [
                {
                  "name": "Full name as printed on receipt",
                  "normalizedName": "generic product, lowercase, no store/brand/size/marketing words",
                  "quantity": integer,
                  "unitPrice": decimal,
                  "totalPrice": decimal,
                  "confidence": decimal between 0.0 and 1.0
                }
              ]
            }
            """.trimIndent()

        /**
         * The request body (iOS `buildRequestBody`): Sonnet 5.5 thinks adaptively and thinking counts toward
         * `max_tokens`, so 8000 leaves room; low effort; the server-side refusal fallback; the photo, then the prompt.
         */
        public fun requestBody(base64: String): JsonObject =
            buildJsonObject {
                put("model", MODEL)
                put("max_tokens", MAX_TOKENS)
                putJsonObject("output_config") { put("effort", "low") }
                put("fallbacks", "default")
                putJsonArray("messages") {
                    addJsonObject {
                        put("role", "user")
                        putJsonArray("content") {
                            addJsonObject {
                                put("type", "image")
                                putJsonObject("source") {
                                    put("type", "base64")
                                    put("media_type", "image/jpeg")
                                    put("data", base64)
                                }
                            }
                            addJsonObject {
                                put("type", "text")
                                put("text", PROMPT)
                            }
                        }
                    }
                }
            }

        /** The POST to [endpoint] with [key], as iOS sends it. */
        public fun request(
            base64: String,
            key: String,
            endpoint: String = ENDPOINT,
        ): Request =
            Request
                .Builder()
                .url(endpoint)
                .header("x-api-key", key)
                .header("anthropic-version", ANTHROPIC_VERSION)
                .header("anthropic-beta", ANTHROPIC_BETA)
                .header("content-type", "application/json")
                .post(requestBody(base64).toString().toRequestBody("application/json".toMediaType()))
                .build()

        /**
         * The reply's text (iOS `extractTextFromResponse`): a finished turn (`stop_reason` `end_turn`, so a refusal or
         * a cut-off reply is refused), read by block type, since with adaptive thinking the first block can be an
         * (empty) thinking block.
         */
        public fun replyText(body: String): String {
            val envelope = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject
            val stopReason = envelope?.string("stop_reason")
            val content = envelope?.get("content") as? JsonArray
            if (stopReason != "end_turn" || content == null) throw ClaudeReceiptError.ResponseParsingFailed()
            val text =
                content
                    .mapNotNull { it as? JsonObject }
                    .firstOrNull { (it["type"] as? JsonPrimitive)?.content == "text" }
                    ?.get("text") as? JsonPrimitive
            return text?.takeIf { it.isString }?.content ?: throw ClaudeReceiptError.ResponseParsingFailed()
        }

        private const val MAX_TOKENS = 8000
    }
}
