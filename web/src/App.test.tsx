import { renderToString } from "react-dom/server";
import { StaticRouter } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import { App } from "./App";

// Server rendering never runs effects, so the real <Navigate> renders nothing.
// Swap only it for a marker that names where it would have sent the visitor.
vi.mock("react-router-dom", async importOriginal => ({
  ...(await importOriginal<typeof import("react-router-dom")>()),
  Navigate: ({ to, replace }: { to: string; replace?: boolean }) => <i data-redirect={to} data-replace={String(replace)} />,
}));

const render = (path: string) => renderToString(<StaticRouter location={path}><App /></StaticRouter>);
const redirect = (path: string) => render(path).match(/data-redirect="([^"]*)" data-replace="(\w+)"/)?.slice(1);
const noPlaceholder = (html: string) => {
  expect(html).not.toContain("id000000000");
  expect(html).not.toContain("apps.apple.com/app/clearlist/id000000000");
};

afterEach(() => {
  vi.unstubAllEnvs();
});

async function landingHtml() {
  vi.resetModules();
  const { App: Fresh } = await import("./App");
  return renderToString(<StaticRouter location="/"><Fresh /></StaticRouter>);
}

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
  it("shows a disabled release button until a real release URL is set", async () => {
    vi.stubEnv("VITE_RELEASE_URL", "");
    const hidden = await landingHtml();
    expect(hidden).toContain('href="clearlist://">Open');
    expect(hidden).toContain("For iPhone and Android");
    expect(hidden).toContain("Release link coming soon");
    expect(hidden).not.toContain("testflight.apple.com");
    noPlaceholder(hidden);

    vi.stubEnv("VITE_RELEASE_URL", "https://testflight.apple.com/join/Ab123456");
    const shown = await landingHtml();
    expect(shown).toContain('href="https://testflight.apple.com/join/Ab123456"');
    expect(shown).toContain("for iPhone");
    expect(shown).not.toContain("Release link coming soon");
    noPlaceholder(shown);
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
