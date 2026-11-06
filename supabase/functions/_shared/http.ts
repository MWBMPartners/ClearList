/** Response helpers shared by the ClearList Edge functions. */

// Bearer-token APIs (no cookies), so a wildcard origin exposes nothing extra.
export const corsHeaders: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

/** JSON response. Never cached: bodies are per-user or per-request. */
export function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store", ...corsHeaders },
  });
}

/** `{ error }` JSON with [status]. */
export function error(status: number, message: string): Response {
  return json({ error: message }, status);
}

export function preflight(): Response {
  return new Response(null, { status: 204, headers: corsHeaders });
}

/** A POST-only endpoint: answers CORS preflights, refuses other methods, and turns anything [handle] throws into a 500. */
export function postHandler(handle: (req: Request) => Promise<Response>): (req: Request) => Promise<Response> {
  return async req => {
    if (req.method === "OPTIONS") return preflight();
    if (req.method !== "POST") return error(405, "Method not allowed");
    try {
      return await handle(req);
    } catch (err) {
      console.error("Unhandled error:", err instanceof Error ? err.name : "unknown");
      return error(500, "Internal server error");
    }
  };
}

/** Why [readJson] refused a body: missing, unparseable, or over its limit. */
export class BodyError extends Error {
  tooLarge: boolean;
  constructor(tooLarge: boolean) { super(tooLarge ? "Request body too large" : "Invalid JSON body"); this.tooLarge = tooLarge; }
}

/** The request's JSON body, read as a stream so a missing or false Content-Length can't get past [maxBytes].
 *  Read errors other than [BodyError] propagate. */
export async function readJson(req: Request, maxBytes: number): Promise<unknown> {
  if (!req.body) throw new BodyError(false);
  const reader = req.body.getReader();
  const decoder = new TextDecoder();
  let bytes = 0;
  let text = "";
  try {
    while (true) {
      const chunk = await reader.read();
      if (chunk.done) break;
      bytes += chunk.value.byteLength;
      if (bytes > maxBytes) {
        await reader.cancel();
        throw new BodyError(true);
      }
      text += decoder.decode(chunk.value, { stream: true });
    }
    text += decoder.decode();
  } finally { reader.releaseLock(); }
  try { return JSON.parse(text); }
  catch { throw new BodyError(false); }
}

/** Handler for a retired endpoint: never reads credentials or the body and never calls out. */
export function retired(message: string): (req: Request) => Response {
  return () => json({ error: message }, 410);
}
