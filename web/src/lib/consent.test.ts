import { appName, authorizationID, grantedPermissions, redirectHost, safeRedirect } from "./consent";

describe("connected-AI consent", () => {
  it("always includes reading, in a stable order", () => {
    expect(grantedPermissions([])).toEqual(["lists:read"]);
    expect(grantedPermissions(["items:note", "items:complete"])).toEqual(["lists:read", "items:complete", "items:note"]);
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
});
