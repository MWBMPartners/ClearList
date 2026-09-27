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

export function preflight(): Response {
  return new Response(null, { status: 204, headers: corsHeaders });
}

/** Handler for a retired endpoint: never reads credentials or the body and never calls out. */
export function retired(message: string): (req: Request) => Response {
  return () => json({ error: message }, 410);
}
