/**
 * Retired unauthenticated receipt proxy.
 *
 * A caller-chosen device UUID is not authentication. The former KV counter
 * could be bypassed by rotating UUIDs or issuing concurrent requests. Keep
 * this endpoint as a fail-closed response for old installations; receipt AI
 * now uses the authenticated Supabase parse-receipt function and its atomic
 * per-user quota. This worker must never call a paid provider.
 */
export default {
  async fetch(request) {
    const headers = {
      "Content-Type": "application/json",
      "Cache-Control": "no-store",
      "Access-Control-Allow-Origin": "*",
      "Access-Control-Allow-Methods": "POST, OPTIONS",
      "Access-Control-Allow-Headers": "Content-Type",
    };
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers });
    }
    if (request.method !== "POST" || new URL(request.url).pathname !== "/scan-receipt") {
      return new Response(JSON.stringify({ error: "Not found" }), { status: 404, headers });
    }
    return new Response(JSON.stringify({
      error: "This receipt service has been retired. Sign in to ClearList to scan receipts.",
    }), { status: 410, headers });
  },
};
