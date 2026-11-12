import { describe, expect, it } from "vitest";
import { createServer, preview } from "vite";
import { androidReleaseURL, assetLinks, releaseURL, invitationLink } from "../../public/release.mjs";
import { renderPublicPage } from "../../public/site.mjs";
import invite from "../../public/invite.html?raw";
import get from "../../public/open-app.html?raw";
import apache from "../../public/.htaccess?raw";
import redirects from "../../public/_redirects?raw";
import headers from "../../public/_headers?raw";
import robots from "../../public/robots.txt?raw";
import sitemap from "../../public/sitemap.xml?raw";
import appSource from "../App.tsx?raw";
import authSource from "../auth.tsx?raw";
import { sessionStorageKey } from "./config";

function page(kind: string) {
  const elements = new Map<string, { hidden: boolean; textContent: string; attributes: Record<string, string>; setAttribute: (k: string, v: string) => void }>();
  for (const id of ["open-app", "install-app", "install-android", "release-unavailable", "title", "description"]) {
    elements.set(id, { hidden: id.startsWith("install-"), textContent: "", attributes: {}, setAttribute(k, v) { this.attributes[k] = v; } });
  }
  return { body: { dataset: { page: kind } }, getElementById: (id: string) => elements.get(id)! };
}
describe("release configuration", () => {
  it("permits only real HTTPS App Store and TestFlight destinations", () => {
    expect(releaseURL("https://apps.apple.com/gb/app/clearlist/id123456789")).toContain("id123456789");
    expect(releaseURL("https://testflight.apple.com/join/Ab123456")).toContain("Ab123456");
    expect(releaseURL(undefined)).toBeNull();
    expect(() => releaseURL(undefined, true)).toThrow("required");
    for (const url of ["https://apps.apple.com/app/clearlist/id000000000", "javascript:alert(1)", "https://apps.apple.com.evil.test/app/id123", "https://evil.test", "https://testflight.apple.com/join/Ab123456?next=https://evil.test", "http://apps.apple.com/app/id123", "https://user@apps.apple.com/app/id123", "https://apps.apple.com:444/app/id123", "not a url"]) expect(() => releaseURL(url)).toThrow();
  });
  it("permits only ClearList's own Google Play listing", () => {
    const play = "https://play.google.com/store/apps/details?id=com.mwbm.clearlist";
    expect(androidReleaseURL(play)).toBe(play);
    expect(androidReleaseURL(undefined)).toBeNull();
    for (const url of ["https://play.google.com/store/apps/details?id=com.evil.app", `${play}&referrer=https://evil.test`,
      "https://play.google.com.evil.test/store/apps/details?id=com.mwbm.clearlist", "http://play.google.com/store/apps/details?id=com.mwbm.clearlist",
      "https://play.google.com/store/apps/dev?id=com.mwbm.clearlist", `${play}#x`, "not a url"]) expect(() => androidReleaseURL(url)).toThrow();
  });
  it("builds Android App Links only from real SHA-256 signing fingerprints", () => {
    const fingerprint = Array.from({ length: 32 }, (_, i) => i.toString(16).padStart(2, "0")).join(":");
    expect(assetLinks(undefined)).toBeNull();
    expect(assetLinks(` ${fingerprint} , `)).toEqual([{ relation: ["delegate_permission/common.handle_all_urls"],
      target: { namespace: "android_app", package_name: "com.mwbm.clearlist", sha256_cert_fingerprints: [fingerprint.toUpperCase()] } }]);
    for (const bad of ["AA:BB", fingerprint.replace(/:/g, ""), `${fingerprint}:00`, "<script>"]) expect(() => assetLinks(bad)).toThrow();
  });
  it("has an honest unavailable state on the real static pages", () => {
    for (const html of [invite, get]) {
      expect(html).toContain('src="/release-config.js"');
      expect(html).toContain('src="/site.mjs"');
      expect(html).toContain("Release link coming soon");
      expect(html).not.toContain("id000000000");
      expect(html).not.toContain("accept_invite");
    }
    expect(apache).toContain("^join/?$ invite.html");
    expect(apache).toContain("^get/?$ open-app.html");
    expect(redirects).toContain("/join /invite.html 200");
    expect(invite).toContain('data-page="invite"');
    expect(get).toContain('href="clearlist://"');
  });
  it("routes /trip to the static trip page, with its policy, noindex and a module MIME type", () => {
    const csp = "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; connect-src https://awflqeelefizohkgcopn.supabase.co; base-uri 'none'; form-action 'none'; require-trusted-types-for 'script'; trusted-types 'none'";
    expect(apache).toContain("RewriteRule ^trip/?$ trip.html [L]");
    expect(apache).not.toMatch(/RewriteRule \^trip\/\?\$ trip.html \[[^\]]*QSA/);
    expect(apache).toMatch(/<Files "trip.html">[\s\S]*Content-Security-Policy "/);
    expect(apache).toContain(csp);
    expect(apache).toContain('X-Robots-Tag "noindex, nofollow"');
    expect(apache).toMatch(/<IfModule mod_mime.c>\s*AddType text\/javascript .mjs\s*<\/IfModule>/);
    expect(redirects.indexOf("/trip /trip.html 200")).toBeGreaterThan(-1);
    expect(redirects.indexOf("/trip/ /trip.html 200")).toBeGreaterThan(-1);
    expect(redirects.indexOf("/trip /trip.html 200")).toBeLessThan(redirects.indexOf("/* /index.html 200"));
    for (const path of ["/trip", "/trip/", "/trip.html"]) {
      const block = headers.split("\n\n").find(b => b.startsWith(`${path}\n`));
      expect(block).toContain(`Content-Security-Policy: ${csp}`);
      expect(block).toContain("X-Robots-Tag: noindex, nofollow");
      expect(block).toContain("Cache-Control: no-cache");
    }
    expect(robots).toContain("Disallow: /trip");
    expect(sitemap).not.toContain("/trip");
  });
});
describe("actual public-page controller", () => {
  it("only hands a bounded valid token to the fixed native scheme", () => {
    const document = page("invite");
    renderPublicPage(document, { href: "https://clearl1st.mwbm.io/join?token=abc123&next=https://evil.test" });
    expect(document.getElementById("open-app").attributes.href).toBe("clearlist://joinList?token=abc123");
    expect(document.getElementById("install-app").hidden).toBe(true);
    expect(document.getElementById("release-unavailable").hidden).toBe(false);
  });
  it("rejects XSS, missing and oversized tokens without inserting their text", () => {
    for (const token of ["", '<img src=x onerror="alert(1)">', "a".repeat(201), "javascript:alert(1)"]) {
      const document = page("invite");
      renderPublicPage(document, { href: `https://clearl1st.mwbm.io/join?token=${encodeURIComponent(token)}` });
      expect(document.getElementById("open-app").hidden).toBe(true);
      expect(document.getElementById("title").textContent).toBe("This invitation is incomplete");
      expect(invitationLink(token)).toBeNull();
    }
  });
  it("fails closed for malformed runtime config and shows a valid configured release", () => {
    const document = page("get");
    renderPublicPage(document, { href: "https://clearl1st.mwbm.io/get?redirect=https://evil.test" }, { releaseURL: "https://evil.test" });
    expect(document.getElementById("install-app").hidden).toBe(true);
    renderPublicPage(document, { href: "https://clearl1st.mwbm.io/get" }, { releaseURL: "https://apps.apple.com/app/id123456789" });
    expect(document.getElementById("install-app").attributes.href).toBe("https://apps.apple.com/app/id123456789");
    expect(document.getElementById("release-unavailable").hidden).toBe(true);
    expect(document.getElementById("install-android").hidden).toBe(true);
  });
  it("offers Google Play alone when only the Android release is configured, and ignores a forged one", () => {
    const forged = page("get");
    renderPublicPage(forged, { href: "https://clearl1st.mwbm.io/get" }, { androidReleaseURL: "https://evil.test" });
    expect(forged.getElementById("install-android").hidden).toBe(true);
    expect(forged.getElementById("release-unavailable").hidden).toBe(false);
    const document = page("invite");
    const play = "https://play.google.com/store/apps/details?id=com.mwbm.clearlist";
    renderPublicPage(document, { href: "https://clearl1st.mwbm.io/join?token=abc123" }, { androidReleaseURL: play });
    expect(document.getElementById("install-android").attributes.href).toBe(play);
    expect(document.getElementById("install-android").hidden).toBe(false);
    expect(document.getElementById("install-app").hidden).toBe(true);
    expect(document.getElementById("release-unavailable").hidden).toBe(true);
  });
  it("withdraws browser sign-in and auto redemption but leaves legacy account support", () => {
    expect(appSource).not.toContain("PendingInvite");
    expect(appSource).not.toContain("AuthPage");
    expect(appSource).toContain("Sign out of browser");
    expect(appSource).toContain("older email account");
  });
  it("loads supabase-js only to sign out an existing legacy session", () => {
    expect(sessionStorageKey).toBe("sb-awflqeelefizohkgcopn-auth-token");
    expect(authSource).not.toMatch(/^import .*supabase/m);
    expect(authSource).toContain('await import("./lib/supabase")');
    expect(authSource).not.toContain("getSession");
  });
});

describe("dev and preview servers", () => {
  const root = decodeURIComponent(new URL("../..", import.meta.url).pathname);
  const options = { root, configFile: `${root}vite.config.ts`, logLevel: "silent" as const };
  const pages = async (base: string, paths: string[]) => Promise.all(paths.map(async path => {
    const response = await fetch(new URL(path, base));
    return `${response.status} ${(await response.text()).match(/data-page="\w+"|id="root"/)?.[0] ?? "other"}`;
  }));
  const production = ["join?token=abc123", "join/?token=abc123", "get", "get/", "trip", "trip/"];
  const asProduction = ['200 data-page="invite"', '200 data-page="invite"', '200 data-page="get"', '200 data-page="get"', '200 data-page="trip"', '200 data-page="trip"'];

  it("serve /join and /get as the static pages, as production's route files do", async () => {
    const dev = await createServer({ ...options, server: { host: "127.0.0.1", port: 0, hmr: false, watch: null }, optimizeDeps: { noDiscovery: true } });
    try {
      await dev.listen();
      const base = dev.resolvedUrls!.local[0];
      expect(await pages(base, production)).toEqual(asProduction);
      // Only those exact paths: anything below /join is the app, as in production.
      expect(await pages(base, ["join/abc", "trip/abc", "/"])).toEqual(['200 id="root"', '200 id="root"', '200 id="root"']);
    } finally { await dev.close(); }

    // public/ stands in for dist/: the build copies these pages unchanged.
    const built = await preview({ ...options, build: { outDir: "public" }, preview: { host: "127.0.0.1", port: 0 } });
    try {
      expect(await pages(built.resolvedUrls!.local[0], production)).toEqual(asProduction);
    } finally { await built.close(); }
  }, 30_000);
});

describe("deployment configuration", () => {
  it("requires pinned host identity and never places password in command arguments", async () => {
    const { deploymentPlan } = await import("../../scripts/deploy.mjs");
    const base = { SFTP_HOST: "example.test", SFTP_USER: "website", SFTP_PASSWORD: "sensitive-test-value", SFTP_KNOWN_HOSTS: "verified-host-line", REMOTE_PATH: "/home/site/public", DEPLOY_CHANNEL: "dev" };
    const plan = deploymentPlan(base, "/tmp/test-deploy");
    expect(plan.args.join(" ")).toContain("StrictHostKeyChecking=yes");
    expect(plan.args).toContain("--env-password");
    expect(plan.args.join(" ")).not.toContain(base.SFTP_PASSWORD);
    expect(() => deploymentPlan({ ...base, SFTP_KNOWN_HOSTS: "" }, "/tmp/test")).toThrow("verified host");
    expect(() => deploymentPlan({ ...base, DEPLOY_CHANNEL: "live" }, "/tmp/test")).toThrow("required");
    for (const remote of ["/", "/././", "//./.", "/home/.", "/home/../", "/home/site/.", "/home/site; bye", "/home/site\ninjected"]) expect(() => deploymentPlan({ ...base, REMOTE_PATH: remote }, "/tmp/test")).toThrow();
  });
});
