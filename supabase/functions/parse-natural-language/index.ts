/** Retired endpoint. Never read credentials, request bodies, or call providers. */
Deno.serve((_request: Request) => new Response(JSON.stringify({
  error: "This natural-language service has been retired.",
}), {
  status: 410,
  headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
}));
