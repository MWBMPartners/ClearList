/** parse-receipt `mode: "bill"` (docs/plans/designs/M7-bills.md §3.4): scan's reservation, finish and refund structure with the bill request and parser. */
import type { ReceiptStore, ScanQuota } from "./handler.ts";
import { ANTHROPIC_URL, MODEL, readReply, type ProviderReply } from "./anthropic.ts";
import { billRequest } from "./bill.ts";
import { BillParseError, parseBillJson, type ParsedBill } from "./bill-validation.ts";
import type { RequestBody } from "./validation.ts";
import { error as jsonError, json } from "../_shared/http.ts";

const UNEXPECTED_FORMAT = "Receipt parsing returned an unexpected format. Please try a clearer photo.";

/** Calls Claude for a reserved bill scan. Every path out records the outcome,
 *  and every failure gives the reserved scan back. */
export async function scanBill(store: ReceiptStore, userID: string, q: ScanQuota, body: RequestBody, apiKey: string,
  fetcher: typeof fetch): Promise<Response> {
  const reservation = q.reservation_id!;
  const started = Date.now();
  let finished = false;
  const finish = async (success: boolean, errorCode: string | null, reply?: ProviderReply) => {
    finished = true;
    try {
      await store.finish(reservation, userID, {
        success, errorCode, model: reply?.model ?? MODEL, inputTokens: reply?.inputTokens ?? 0,
        outputTokens: reply?.outputTokens ?? 0, latencyMs: Date.now() - started,
      });
    } catch {
      // Non-fatal. An unrecorded reservation is released after 15 minutes.
      console.error("Failed to record bill scan outcome");
    }
  };
  const fail = async (status: number, message: string, errorCode: string, reply?: ProviderReply) => {
    await finish(false, errorCode, reply);
    return jsonError(status, message);
  };

  try {
    let res: Response;
    try {
      res = await fetcher(ANTHROPIC_URL, billRequest(body, apiKey));
    } catch {
      console.error("Anthropic request failed");
      return await fail(504, "Receipt parsing timed out. Please try again.", "NETWORK");
    }
    if (!res.ok) {
      // Do not log provider bodies; they can contain receipt content.
      console.error(`Anthropic API error ${res.status}`);
      await res.body?.cancel();
      return await fail(502, "Receipt parsing temporarily unavailable", `HTTP_${res.status}`);
    }

    let reply: ProviderReply;
    try {
      reply = readReply(await res.json());
    } catch {
      return await fail(502, UNEXPECTED_FORMAT, "JSON_PARSE_ERROR");
    }
    if (reply.stopReason === "refusal") return await fail(422, "Couldn't read this bill.", "REFUSAL", reply);
    if (reply.stopReason === "max_tokens") {
      return await fail(502, "This bill is too long to read in one scan.", "MAX_TOKENS", reply);
    }
    if (reply.stopReason !== "end_turn" && reply.stopReason !== "stop_sequence") {
      return await fail(502, UNEXPECTED_FORMAT, "UNEXPECTED_STOP", reply);
    }
    let bill: ParsedBill;
    try {
      bill = parseBillJson(reply.text as string, body.currencyHint);
    } catch (error) {
      if (error instanceof BillParseError) {
        return error.code === "NO_LINES"
          ? await fail(422, "Couldn't find any items on this bill.", "NO_LINES", reply)
          : await fail(422, "This bill is too large to split.", "TOO_LARGE", reply);
      }
      console.error("Bill provider returned an invalid response");
      return await fail(502, UNEXPECTED_FORMAT, "JSON_PARSE_ERROR", reply);
    }

    await finish(true, null, reply);
    return json({
      bill,
      freeScansRemaining: q.free_remaining,
      freeScansPerMonth: q.free_per_month,
      resetsAt: q.resets_at,
    });
  } finally {
    if (!finished) await finish(false, "INTERNAL");
  }
}
