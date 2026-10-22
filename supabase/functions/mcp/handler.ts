/**
 * HTTP side of the MCP server: OAuth discovery, bearer checks and one
 * stateless MCP exchange per request (Streamable HTTP, JSON responses).
 *
 *   GET  …/mcp/.well-known/oauth-protected-resource → which authorization
 *        server issues tokens for this resource (Supabase Auth's OAuth 2.1
 *        server; it handles discovery, dynamic registration, PKCE and refresh).
 *   POST …/mcp  with  Authorization: Bearer <token>  → MCP JSON-RPC.
 *
 * Only tokens Supabase issued to a connected app (client_id claim) are
 * accepted, and only while Supabase Auth still accepts them: revoking the
 * connection fails the next request.
 */
// @ts-types="npm:@modelcontextprotocol/sdk@1.32.1/server/mcp"
import { McpServer } from "npm:@modelcontextprotocol/sdk@1.32.1/server/mcp.js";
// @ts-types="npm:@modelcontextprotocol/sdk@1.32.1/server/webStandardStreamableHttp"
import { WebStandardStreamableHTTPServerTransport } from "npm:@modelcontextprotocol/sdk@1.32.1/server/webStandardStreamableHttp.js";
import { INSTRUCTIONS, type Limits, registerTools, type Rpc } from "./tools.ts";
import type { TokenClaims } from "../_shared/jwt.ts";

export interface McpDeps {
  /** This server's public URL, e.g. https://<ref>.supabase.co/functions/v1/mcp */
  resourceURL: string;
  /** e.g. https://<ref>.supabase.co/auth/v1 */
  authorizationServer: string;
  /** The token's claims if Supabase Auth accepts it now (not expired, not revoked), else null. */
  verify(token: string): Promise<TokenClaims | null>;
  /** Database calls made with the person's token, so RLS applies. */
  rpcFor(token: string): Rpc;
  limits?: Limits;
}

const METADATA_PATH = "/.well-known/oauth-protected-resource";

const cors: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, content-type, accept, mcp-protocol-version, mcp-session-id, last-event-id",
  "Access-Control-Allow-Methods": "GET, POST, DELETE, OPTIONS",
  "Access-Control-Expose-Headers": "www-authenticate, mcp-session-id, mcp-protocol-version",
};

function withCors(response: Response): Response {
  const headers = new Headers(response.headers);
  for (const [name, value] of Object.entries(cors)) headers.set(name, value);
  headers.set("Cache-Control", "no-store");
  return new Response(response.body, { status: response.status, statusText: response.statusText, headers });
}

function json(body: unknown, status: number, extra: Record<string, string> = {}): Response {
  return withCors(new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json", ...extra } }));
}

export function createMcpHandler(deps: McpDeps): (req: Request) => Promise<Response> {
  const metadataURL = deps.resourceURL.replace(/\/+$/, "") + METADATA_PATH;

  /** 401 that tells an MCP client where to sign in (RFC 9728 / MCP authorization). */
  const unauthorized = (message: string, invalidToken: boolean) => {
    const challenge = `Bearer resource_metadata="${metadataURL}"` +
      (invalidToken ? `, error="invalid_token", error_description="${message}"` : "");
    return json({ error: invalidToken ? "invalid_token" : "unauthorized", error_description: message }, 401,
      { "WWW-Authenticate": challenge });
  };

  return async (req: Request): Promise<Response> => {
    if (req.method === "OPTIONS") return withCors(new Response(null, { status: 204 }));
    const path = new URL(req.url).pathname;

    if (path.endsWith(METADATA_PATH)) {
      if (req.method !== "GET") return json({ error: "method_not_allowed" }, 405);
      return json({
        resource: deps.resourceURL,
        authorization_servers: [deps.authorizationServer],
        bearer_methods_supported: ["header"],
        resource_name: "Clearlist",
      }, 200);
    }

    const token = /^Bearer\s+(\S+)$/i.exec(req.headers.get("authorization") ?? "")?.[1];
    if (!token) return unauthorized("Connect Clearlist to sign in.", false);
    let claims: TokenClaims | null;
    try {
      claims = await deps.verify(token);
    } catch {
      return json({ error: "temporarily_unavailable" }, 503);
    }
    if (!claims?.sub) return unauthorized("This connection has expired or was revoked. Reconnect Clearlist.", true);
    if (!claims.client_id) {
      // The app's own sign-in; agents must use a token from the OAuth connection.
      return json({ error: "insufficient_scope",
        error_description: "Use the token Clearlist's connector sign-in gave your AI app." }, 403);
    }

    const server = new McpServer({ name: "clearlist", title: "Clearlist", version: "1.0.0" }, { instructions: INSTRUCTIONS });
    registerTools(server, deps.rpcFor(token), deps.limits);
    const transport = new WebStandardStreamableHTTPServerTransport({ sessionIdGenerator: undefined, enableJsonResponse: true });
    try {
      await server.connect(transport);
      return withCors(await transport.handleRequest(req));
    } finally {
      await server.close();
    }
  };
}
