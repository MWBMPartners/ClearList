import { createElement } from "react";
import { renderToString } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";
import { build, createServer, preview } from "vite";
import { androidReleaseURL, assetLinks, releaseURL, invitationLink } from "../../public/release.mjs";
import { groupInvitation, renderPublicPage } from "../../public/site.mjs";
import invite from "../../public/invite.html?raw";
import get from "../../public/open-app.html?raw";
import apache from "../../public/.htaccess?raw";
import appSource from "../App.tsx?raw";
import authSource from "../auth.tsx?raw";
import vectorsSource from "../../../supabase/tests/invite-token-vectors.json?raw";
import viteConfig from "../../vite.config.ts?raw";
import headers from "../../public/_headers?raw";
import aasaSource from "../../public/.well-known/apple-app-site-association?raw";
import { useLegacySession } from "../auth";
import { sessionStorageKey } from "./config";
import notFound from "../../public/404.html?raw";

const signOutMock = vi.hoisted(() => vi.fn());
vi.mock("./supabase", () => ({ supabase: { auth: { signOut: signOutMock } } }));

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
    const play = "https://play.google.com/store/apps/details?id=ltd.mwbmpartners.clearlist";
    expect(androidReleaseURL(play)).toBe(play);
    expect(androidReleaseURL(undefined)).toBeNull();
    for (const url of ["https://play.google.com/store/apps/details?id=com.evil.app", `${play}&referrer=https://evil.test`,
      "https://play.google.com.evil.test/store/apps/details?id=ltd.mwbmpartners.clearlist", "http://play.google.com/store/apps/details?id=ltd.mwbmpartners.clearlist",
      "https://play.google.com/store/apps/dev?id=ltd.mwbmpartners.clearlist", `${play}#x`, "not a url"]) expect(() => androidReleaseURL(url)).toThrow();
  });
  it("builds Android App Links only from real SHA-256 signing fingerprints", () => {
    const fingerprint = Array.from({ length: 32 }, (_, i) => i.toString(16).padStart(2, "0")).join(":");
    expect(assetLinks(undefined)).toBeNull();
    expect(assetLinks(` ${fingerprint} , `)).toEqual([{ relation: ["delegate_permission/common.handle_all_urls"],
      target: { namespace: "android_app", package_name: "ltd.mwbmpartners.clearlist", sha256_cert_fingerprints: [fingerprint.toUpperCase()] } }]);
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
    expect(invite).toContain('data-page="invite"');
    expect(get).toContain('href="clearlist://"');
  });
  it("serves .mjs as JavaScript on Apache, since both pages load /site.mjs as a module", () => {
    expect(invite).toContain('<script type="module" src="/site.mjs">');
    expect(get).toContain('<script type="module" src="/site.mjs">');
    expect(apache).toMatch(/<IfModule mod_mime.c>\s*AddType text\/javascript .mjs\s*<\/IfModule>/);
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
  it("says it is a group, and how many lists, only when the link says so (P5)", () => {
    const group = page("invite");
    renderPublicPage(group, { href: "https://clearl1st.mwbm.io/join?token=abc123&layout=group&lists=4" });
    expect(group.getElementById("open-app").attributes.href).toBe("clearlist://joinList?token=abc123");
    expect(group.getElementById("title").textContent).toBe("You’re invited to join a folder.");
    expect(group.getElementById("description").textContent).toBe("Open this invitation in ClearList to join the folder (4 lists).");
    const one = new URL("https://x.test/join?token=a&layout=group&lists=1").searchParams;
    expect(groupInvitation(one)?.description).toContain("(1 list)");
    // Anything that isn't a small whole number is left out, never printed; other layouts are the plain invite.
    for (const lists of ["", "-1", "51", "4.5", "<b>", "1".repeat(4)]) {
      expect(groupInvitation(new URLSearchParams({ layout: "group", lists }))?.description).toBe("Open this invitation in ClearList to join the folder.");
    }
    expect(groupInvitation(new URLSearchParams({ lists: "4" }))).toBeNull();
    expect(groupInvitation(new URLSearchParams({ layout: "itinerary", lists: "4" }))).toBeNull();
    const plain = page("invite");
    renderPublicPage(plain, { href: "https://clearl1st.mwbm.io/join?token=abc123&layout=itinerary&lists=4" });
    expect(plain.getElementById("title").textContent).toBe("");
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
    const play = "https://play.google.com/store/apps/details?id=ltd.mwbmpartners.clearlist";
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
  const production = ["join?token=abc123", "join/?token=abc123", "get", "get/"];
  const asProduction = ['200 data-page="invite"', '200 data-page="invite"', '200 data-page="get"', '200 data-page="get"'];

  it("serve /join and /get as the static pages, as production's route files do", async () => {
    const dev = await createServer({ ...options, server: { host: "127.0.0.1", port: 0, hmr: false, watch: null }, optimizeDeps: { noDiscovery: true } });
    try {
      await dev.listen();
      const base = dev.resolvedUrls!.local[0];
      expect(await pages(base, production)).toEqual(asProduction);
      // Vite still serves the SPA here. Apache does not: unknown paths, including /join/abc, are HTTP 404.
      expect(await pages(base, ["join/abc", "/"])).toEqual(['200 id="root"', '200 id="root"']);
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
  it("accepts a docroot folder inside the SFTP home, but never the home itself or a way out of it", async () => {
    const { deploymentPlan } = await import("../../scripts/deploy.mjs");
    const base = { SFTP_HOST: "example.test", SFTP_USER: "website", SFTP_PASSWORD: "sensitive-test-value", SFTP_KNOWN_HOSTS: "verified-host-line", DEPLOY_CHANNEL: "dev" };
    const mirrorTarget = (remote: string) => deploymentPlan({ ...base, REMOTE_PATH: remote }, "/tmp/test").args.join(" ").match(/web\/dist\/ (\S+);/)?.[1];
    expect(mirrorTarget("/home/site/public")).toBe("/home/site/public/");
    for (const remote of ["clearl1st.mwbm.io", "clearl1st.mwbm.io/", "~/clearl1st.mwbm.io", " clearl1st.mwbm.io\n"]) expect(mirrorTarget(remote)).toBe("clearl1st.mwbm.io/");
    for (const remote of [".ssh", ".ssh/", "..x", "site/.ssh", "/home/u/.ssh", "/home/site/.private", "foo//bar", "foo/../bar", "foo/./bar", "foo/..x"]) expect(() => deploymentPlan({ ...base, REMOTE_PATH: remote }, "/tmp/test")).toThrow();
    expect(mirrorTarget("sites/clearl1st.mwbm.io")).toBe("sites/clearl1st.mwbm.io/");
    for (const remote of ["", " ", ".", "./", "~", "~/", "..", "~/..", "site/..", "site/../..", "-rf", "~user/site", "site; bye", "site\ninjected", "site dir"]) expect(() => deploymentPlan({ ...base, REMOTE_PATH: remote }, "/tmp/test")).toThrow();
  });
});

const slashed = ["/join", "/join/", "/get", "/get/"];
const pageFor = (path: string) => (path.startsWith("/join") ? "/invite.html" : "/open-app.html");

describe("route maps for /join and /get", () => {
  const viteMap = new Map([...viteConfig.matchAll(/\["(\/[\w/]+)", "(\/[\w.-]+)"\]/g)].map(m => [m[1], m[2]]));
  const apacheRules = [...apache.matchAll(/RewriteRule \^(\S+)\$ (\S+) \[L,QSA\]/g)].map(m => ({ pattern: new RegExp(`^${m[1]}$`), page: `/${m[2]}` }));

  it("send the same four paths to the same two pages in dev and on Apache, keeping the query", () => {
    for (const path of slashed) {
      expect(viteMap.get(path), `vite ${path}`).toBe(pageFor(path));
      expect(apacheRules.find(rule => rule.pattern.test(path.slice(1)))?.page, `.htaccess ${path}`).toBe(pageFor(path));
    }
    expect(viteMap.size).toBe(4);
    expect(apacheRules).toHaveLength(2); // QSA on both: the invite token survives the rewrite
    expect(apache).toContain("ErrorDocument 404 /404.html");
    expect(apache).not.toMatch(/RewriteRule \^ index\.html/);
    const served = (path: string) => {
      const relative = path.replace(/^\//, "");
      const rules = [...apache.matchAll(/RewriteRule \^(\S+)\$ (\S+) \[L(?:,QSA)?\]/g)].map(m => ({ pattern: new RegExp(`^${m[1]}$`), page: m[2] }));
      return rules.find(rule => rule.pattern.test(relative))?.page;
    };
    for (const path of ["/privacy", "/privacy/", "/support", "/support/", "/delete-account", "/delete-account/", "/auth", "/auth/", "/auth/callback/", "/lists", "/lists/", "/lists/abc/items/1/"]) {
      expect(served(path), path).toBe("index.html");
    }
    expect(served("/nope")).toBeUndefined();
    expect(served("/privacy/extra")).toBeUndefined();
    expect(notFound).toContain("<title>ClearList — Page not found</title>");
    expect(notFound).not.toContain(">404<");
    expect(notFound).toContain('data-page="missing"');
    expect(notFound).toContain("This page isn’t here.");
  });
  it("are matched by the iOS universal-link file for /join, /join/ (with a token) and /get", () => {
    const components = JSON.parse(aasaSource).applinks.details[0].components as { "/": string; "?"?: { token: string } }[];
    const byPath = new Map(components.map(component => [component["/"], component]));
    expect(byPath.get("/join")?.["?"]).toEqual({ token: "?*" });
    expect(byPath.get("/join/")?.["?"]).toEqual({ token: "?*" });
    expect(byPath.has("/get")).toBe(true);
    expect(byPath.get("/get")?.["?"]).toBeUndefined();
  });
});

describe("apple-app-site-association", () => {
  const aasa = JSON.parse(aasaSource);
  it("is valid JSON naming the iOS team and bundle, and no other app", () => {
    expect(aasa.applinks.apps).toEqual([]);
    expect(aasa.applinks.details).toHaveLength(1);
    expect(aasa.applinks.details[0].appIDs).toEqual(["Y5XK559SV9.com.mwbm.Clearlist"]);
  });
  it("lets only /join, /join/ and /get open the app, and /join needs a token", () => {
    const components = aasa.applinks.details[0].components as { "/": string; "?"?: Record<string, string> }[];
    expect(components.map(component => component["/"])).toEqual(["/join", "/join/", "/get"]);
    for (const component of components.filter(component => component["/"].startsWith("/join"))) expect(component["?"]).toEqual({ token: "?*" });
  });
  it("is served as JSON by both route-file hosts", () => {
    expect(headers).toMatch(/\/\.well-known\/apple-app-site-association\n\s+Content-Type: application\/json/);
    expect(apache).toMatch(/<Files "apple-app-site-association">\s*Header set Content-Type "application\/json"/);
  });
});

describe("security headers", () => {
  const wanted = { "Referrer-Policy": "no-referrer", "X-Content-Type-Options": "nosniff", "X-Frame-Options": "DENY" };
  it("every host's files set the same three on everything, since invite URLs carry a secret", () => {
    const catchAll = headers.split(/\n(?=\S)/).find(block => block.startsWith("/*\n")) ?? "";
    for (const [name, value] of Object.entries(wanted)) {
      expect(catchAll, `_headers ${name}`).toContain(`${name}: ${value}`);
      expect(apache, `.htaccess ${name}`).toContain(`Header always set ${name} "${value}"`);
    }
  });
  it("keeps the two token pages out of search indexes and referrers", () => {
    for (const html of [invite, get]) {
      expect(html).toContain('<meta name="robots" content="noindex">');
      expect(html).toContain('<meta name="referrer" content="no-referrer">');
    }
  });
});

describe("invite token rule shared with the join Edge function", () => {
  const vectors = JSON.parse(vectorsSource) as { accepted: string[]; refused: string[] };
  const fromQuery = (query: string) => {
    const document = page("invite");
    renderPublicPage(document, { href: `https://clearl1st.mwbm.io/join${query}` });
    return document.getElementById("open-app").hidden ? null : document.getElementById("open-app").attributes.href;
  };
  it("accepts and refuses the same vectors as the page", () => {
    expect(vectors.accepted.length).toBeGreaterThan(3);
    for (const token of vectors.accepted) expect(fromQuery(`?token=${encodeURIComponent(token)}`), token).toBe(`clearlist://joinList?token=${encodeURIComponent(token)}`);
    for (const token of vectors.refused) expect(fromQuery(`?token=${encodeURIComponent(token)}`), token).toBeNull();
  });
  it("uses the first of a repeated token parameter, as the Edge function does", () => {
    expect(fromQuery("?token=first&token=second")).toBe("clearlist://joinList?token=first");
    expect(fromQuery("?token=%3Cx%3E&token=second")).toBeNull();
  });
});

describe("legacy sign-out", () => {
  function session() {
    const store = new Map<string, string>([[sessionStorageKey, "{}"], ["clearlist.displayName", "Ann"]]);
    const storage = { getItem: (key: string) => store.get(key) ?? null, removeItem: (key: string) => void store.delete(key), setItem: (key: string, value: string) => void store.set(key, value) };
    const pending = new Map([["clearlist.pendingInvite", "token"]]);
    vi.stubGlobal("localStorage", storage);
    vi.stubGlobal("sessionStorage", { getItem: (key: string) => pending.get(key) ?? null, removeItem: (key: string) => void pending.delete(key) });
    let hook!: ReturnType<typeof useLegacySession>;
    const Probe = () => { hook = useLegacySession(); return null; };
    renderToString(createElement(Probe));
    return { store, pending, hook: () => hook };
  }
  it("sees a stored session, signs out locally, and clears the browser's leftovers", async () => {
    const { store, pending, hook } = session();
    expect(hook().signedIn).toBe(true);
    signOutMock.mockImplementationOnce(async () => { store.delete(sessionStorageKey); return { error: null }; });
    await hook().signOut();
    expect(signOutMock).toHaveBeenLastCalledWith({ scope: "local" });
    expect([...store.keys()]).toEqual([]);
    expect(pending.size).toBe(0);
  });
  it("is signed out when no session is stored", () => {
    vi.stubGlobal("localStorage", { getItem: () => null });
    let signedIn = true;
    renderToString(createElement(() => { signedIn = useLegacySession().signedIn; return null; }));
    expect(signedIn).toBe(false);
  });
  it("tolerates an error once the session is gone, and throws while it is still stored", async () => {
    const gone = session();
    signOutMock.mockImplementationOnce(async () => { gone.store.delete(sessionStorageKey); return { error: new Error("network") }; });
    await expect(gone.hook().signOut()).resolves.toBeUndefined();
    const stuck = session();
    const failure = new Error("network");
    signOutMock.mockImplementationOnce(async () => ({ error: failure }));
    await expect(stuck.hook().signOut()).rejects.toBe(failure);
    expect(stuck.store.get("clearlist.displayName")).toBe("Ann"); // nothing is cleared on failure
  });
});

describe("production build", () => {
  const root = decodeURIComponent(new URL("../..", import.meta.url).pathname);
  const env = (globalThis as unknown as { process: { env: Record<string, string | undefined> } }).process.env;
  const names = ["VITE_RELEASE_URL", "VITE_ANDROID_RELEASE_URL", "ANDROID_CERT_SHA256", "REQUIRE_RELEASE_URL"];
  async function built(settings: Record<string, string>) {
    const saved = Object.fromEntries(names.map(key => [key, env[key]]));
    for (const key of names) delete env[key];
    Object.assign(env, settings);
    try {
      const result = await build({ root, configFile: `${root}vite.config.ts`, logLevel: "silent", mode: "production", build: { write: false } });
      const output = (Array.isArray(result) ? result[0] : result as { output: { fileName: string; type: string; source?: string }[] }).output;
      const read = (file: string) => { const asset = output.find(item => item.fileName === file); return asset && "source" in asset ? String(asset.source) : null; };
      return { config: read("release-config.js"), assetlinks: read(".well-known/assetlinks.json") };
    } finally {
      for (const key of names) { if (saved[key] === undefined) delete env[key]; else env[key] = saved[key]; }
    }
  }
  const configOf = (source: string | null) => JSON.parse(source!.match(/Object\.freeze\((.*)\);$/)![1]);
  const fingerprint = Array.from({ length: 32 }, (_, i) => i.toString(16).padStart(2, "0")).join(":").toUpperCase();

  it("fails on an invalid release URL, and on a missing one only when required", async () => {
    await expect(built({ VITE_RELEASE_URL: "https://evil.test" })).rejects.toThrow("VITE_RELEASE_URL");
    await expect(built({ VITE_ANDROID_RELEASE_URL: "https://evil.test" })).rejects.toThrow("VITE_ANDROID_RELEASE_URL");
    await expect(built({ REQUIRE_RELEASE_URL: "1" })).rejects.toThrow("required");
  }, 60_000);
  it("emits release-config.js with only validated URLs, and assetlinks.json only with fingerprints", async () => {
    const plain = await built({});
    expect(configOf(plain.config)).toEqual({ releaseURL: null, androidReleaseURL: null });
    expect(plain.assetlinks).toBeNull();
    const play = "https://play.google.com/store/apps/details?id=ltd.mwbmpartners.clearlist";
    const full = await built({ VITE_RELEASE_URL: "https://testflight.apple.com/join/Ab123456", VITE_ANDROID_RELEASE_URL: play, ANDROID_CERT_SHA256: fingerprint });
    expect(configOf(full.config)).toEqual({ releaseURL: "https://testflight.apple.com/join/Ab123456", androidReleaseURL: play });
    expect(JSON.parse(full.assetlinks!)[0].target).toEqual({ namespace: "android_app", package_name: "ltd.mwbmpartners.clearlist", sha256_cert_fingerprints: [fingerprint] });
    await expect(built({ ANDROID_CERT_SHA256: "AA:BB" })).rejects.toThrow("ANDROID_CERT_SHA256");
  }, 60_000);
});
