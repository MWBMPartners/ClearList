import {
  appIdentity, appName, authorizationID, canAllow, consentHeading, grantedPermissions, isMissingFunction, needsConfirmation,
  permissionsRequest, redirectHost, safeRedirect,
} from "./consent";

// What getAuthorizationDetails says: the app's own claims, which anyone can make.
const fakeClaude = { clientID: "c-1", name: "Claude", redirectURI: "https://evil.test/api/mcp/auth_callback" };
const claude = { clientID: "c-2", name: "My connector", redirectURI: "https://claude.ai/api/mcp/auth_callback" };
const claudeCode = { clientID: "c-3", name: "Claude Code", redirectURI: "http://localhost:6274/callback" };

describe("connected-AI consent", () => {
  it("always includes reading, in a stable order", () => {
    expect(grantedPermissions([])).toEqual(["lists:read"]);
    expect(grantedPermissions(["items:note", "items:complete"])).toEqual(["lists:read", "items:complete", "items:note"]);
    expect(grantedPermissions(["items:note", "items:complete"], false)).toEqual(["lists:read"]);
  });

  it("accepts only a plausible authorization id", () => {
    expect(authorizationID("?authorization_id=abc12345-XYZ_9")).toBe("abc12345-XYZ_9");
    expect(authorizationID("?authorization_id=<script>")).toBeNull();
    expect(authorizationID("?code=1")).toBeNull();
  });

  it("only redirects to https (or a local app callback)", () => {
    expect(safeRedirect("https://claude.ai/api/mcp/auth_callback?code=1&state=2")).toBe("https://claude.ai/api/mcp/auth_callback?code=1&state=2");
    expect(safeRedirect("http://localhost:6274/callback?code=1")).toBe("http://localhost:6274/callback?code=1");
    expect(safeRedirect("javascript:alert(1)")).toBeNull();
    expect(safeRedirect("http://evil.test/cb")).toBeNull();
    expect(safeRedirect(undefined)).toBeNull();
  });

  it("shows where Allow sends you", () => {
    expect(redirectHost("https://claude.ai/api/mcp/auth_callback")).toBe("claude.ai");
    expect(redirectHost("http://localhost:6274/callback")).toBe("localhost:6274");
    expect(redirectHost("javascript:alert(1)")).toBeNull();
    expect(redirectHost(42)).toBeNull();
  });

  it("names the app safely", () => {
    expect(appName("  Claude \n ")).toBe("Claude");
    expect(appName("")).toBe("An AI app");
    expect(appName("x".repeat(200))).toHaveLength(80);
  });

  it("names an app only when the database verified it", () => {
    const verified = appIdentity({ client_id: "c-2", claimed_name: "My connector", verified: true, verified_name: "Claude",
      redirect_host: "claude.ai", local: false }, claude);
    expect(verified).toEqual({ kind: "verified", name: "Claude", host: "claude.ai" });
    expect(consentHeading(verified)).toBe("Claude wants to connect to your ClearList");
    expect(needsConfirmation(verified)).toBe(false);

    const fake = appIdentity({ client_id: "c-1", claimed_name: "Claude", verified: false, verified_name: null,
      redirect_host: "evil.test", local: false }, fakeClaude);
    expect(fake).toEqual({ kind: "unknown", claimedName: "Claude", host: "evil.test" });
    expect(consentHeading(fake)).toBe("An app ClearList doesn't recognise wants to connect");
    expect(consentHeading(fake)).not.toContain("Claude");
  });

  it("treats an app as unknown whenever the check is missing, failed or doesn't add up", () => {
    // ai_consent_details not deployed (404) or failed: the app's own name is only a claim.
    expect(appIdentity(null, claude)).toEqual({ kind: "unknown", claimedName: "My connector", host: "claude.ai" });
    expect(appIdentity("oops", fakeClaude).kind).toBe("unknown");
    // A verified answer for another app, or another host than the browser will go to.
    const answer = { client_id: "c-2", verified: true, verified_name: "Claude", redirect_host: "claude.ai", local: false };
    expect(appIdentity({ ...answer, client_id: "c-9" }, claude).kind).toBe("unknown");
    expect(appIdentity(answer, { ...claude, redirectURI: "https://evil.test/cb" }).kind).toBe("unknown");
    expect(appIdentity({ ...answer, verified_name: "" }, claude).kind).toBe("unknown");
    expect(appIdentity({ ...answer, verified: "true" }, claude).kind).toBe("unknown");
    // The browser's own reading of the redirect wins: user info isn't the host.
    expect(appIdentity(null, { ...fakeClaude, redirectURI: "https://claude.ai@evil.test/cb" }).host).toBe("evil.test");
  });

  it("recognises an app on this computer only when both checks agree", () => {
    const local = appIdentity({ client_id: "c-3", claimed_name: "Claude Code", verified: false, verified_name: null,
      redirect_host: "localhost:6274", local: true }, claudeCode);
    expect(local).toEqual({ kind: "local", claimedName: "Claude Code", host: "localhost:6274" });
    expect(consentHeading(local)).toBe("An app on this computer wants to connect");
    expect(canAllow(local, false)).toBe(true);
    expect(appIdentity({ local: true }, fakeClaude).kind).toBe("unknown");
  });

  it("an unrecognised app needs the person's confirmation for Allow and for changes", () => {
    const fake = appIdentity(null, fakeClaude);
    expect(canAllow(fake, false)).toBe(false);
    expect(canAllow(fake, true)).toBe(true);
    const ticked = ["lists:read", "items:complete", "items:note"] as const;
    expect(permissionsRequest(fakeClaude, fake, ticked, false)).toEqual({ p_client_id: "c-1", p_client_name: "Claude",
      p_scopes: ["lists:read"], p_confirm_unverified: false });
    expect(permissionsRequest(fakeClaude, fake, ticked, true)).toEqual({ p_client_id: "c-1", p_client_name: "Claude",
      p_scopes: ["lists:read", "items:complete", "items:note"], p_confirm_unverified: true });
    const verified = { kind: "verified", name: "Claude", host: "claude.ai" } as const;
    expect(permissionsRequest(claude, verified, ["items:complete"], false)).toEqual({ p_client_id: "c-2", p_client_name: "Claude",
      p_scopes: ["lists:read", "items:complete"], p_confirm_unverified: false });
    // An older database without the check takes the old arguments.
    expect(permissionsRequest(fakeClaude, fake, ticked, true, true)).not.toHaveProperty("p_confirm_unverified");
  });

  it("knows when the database doesn't have the function yet", () => {
    expect(isMissingFunction({ code: "PGRST202" })).toBe(true);
    expect(isMissingFunction({ code: "42501" }, 404)).toBe(true);
    expect(isMissingFunction({ code: "42501" }, 403)).toBe(false);
    expect(isMissingFunction(null)).toBe(false);
  });
});
