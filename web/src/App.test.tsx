import { renderToString } from "react-dom/server";
import { StaticRouter } from "react-router-dom";
import { describe, expect, it, vi } from "vitest";
import { App } from "./App";

// Server rendering never runs effects, so the real <Navigate> renders nothing.
// Swap only it for a marker that names where it would have sent the visitor.
vi.mock("react-router-dom", async importOriginal => ({
  ...(await importOriginal<typeof import("react-router-dom")>()),
  Navigate: ({ to, replace }: { to: string; replace?: boolean }) => <i data-redirect={to} data-replace={String(replace)} />,
}));

const render = (path: string) => renderToString(<StaticRouter location={path}><App /></StaticRouter>);
const redirect = (path: string) => render(path).match(/data-redirect="([^"]*)" data-replace="(\w+)"/)?.slice(1);

describe("routes", () => {
  it("sends legacy /auth/* and /lists/* links to /support, replacing the history entry", () => {
    for (const path of ["/auth", "/auth/callback", "/auth/reset/deep", "/lists", "/lists/abc", "/lists/abc/items/1"]) {
      expect(redirect(path), path).toEqual(["/support", "true"]);
    }
  });
  it("sends unknown paths to the landing page", () => {
    for (const path of ["/nope", "/join/abc", "/get/x", "/authentic", "/listsfoo"]) {
      expect(redirect(path), path).toEqual(["/", "true"]);
    }
  });
  it("shows the iPhone and Android landing without a placeholder store link", () => {
    const html = render("/");
    expect(html).toContain('href="clearlist://">Open');
    expect(html).toContain("ClearList");
    expect(html).toContain("For iPhone and Android");
    expect(html).toContain("Release link coming soon");
    expect(html).not.toContain("id000000000");
    expect(html).not.toContain("apps.apple.com");
    expect(html).not.toContain("Download on the App Store");
  });
  it("renders the real pages without redirecting", () => {
    expect(render("/support")).toContain("How can we help?");
    expect(render("/privacy")).toContain("Privacy");
    expect(redirect("/support")).toBeUndefined();
    expect(redirect("/privacy")).toBeUndefined();
    expect(redirect("/")).toBeUndefined();
  });
  it("shows the sign-out button only when a legacy session is stored", () => {
    expect(render("/support")).not.toContain("Sign out of browser");
  });
});
