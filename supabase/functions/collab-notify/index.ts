/** Retired endpoint. Collaboration uses the app's current realtime service. */
Deno.serve((_request: Request) => new Response(JSON.stringify({
  error: "This collaboration notification service has been retired.",
}), {
  status: 410,
  headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
}));
