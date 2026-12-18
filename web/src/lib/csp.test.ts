import { describe, expect, it } from "vitest";
import apache from "../../public/.htaccess?raw";
import headers from "../../public/_headers?raw";
import siteScript from "../../public/site.mjs?raw";
import releaseScript from "../../public/release.mjs?raw";

// GDPR sweep WEB-03: the Content-Security-Policy in public/.htaccess (Apache, the live host) and public/_headers (Netlify-style
// hosts) is the same policy, and every page the site serves needs nothing outside it.
const apacheCsp = /Header always set Content-Security-Policy "([^"]+)"/.exec(apache)?.[1] ?? "";
const headersCsp = /^\s+Content-Security-Policy: (.+)$/m.exec(headers)?.[1] ?? "";

function directives(policy: string) {
  return new Map(policy.split(";").map((part) => part.trim().split(/\s+/)).filter((p) => p[0]).map(([name, ...values]) => [name, values] as const));
}
const policy = directives(apacheCsp);

/** Every HTML page the site serves: the source pages, and the built ones when `npm run build` has run. */
function pages(): { name: string; html: string }[] {
  const sources = {
    ...import.meta.glob("../../index.html", { query: "?raw", import: "default", eager: true }),
    ...import.meta.glob("../../public/*.html", { query: "?raw", import: "default", eager: true }),
    ...import.meta.glob("../../dist/*.html", { query: "?raw", import: "default", eager: true }),
  } as Record<string, string>;
  return Object.entries(sources).map(([name, html]) => ({ name: name.replace("../../", ""), html }));
}

describe("Content-Security-Policy", () => {
  it("is the same policy for Apache and for _headers", () => {
    expect(apacheCsp).not.toBe("");
    expect(headersCsp).toBe(apacheCsp);
  });

  it("denies by default and allows only the site itself", () => {
    expect(policy.get("default-src")).toEqual(["'self'"]);
    expect(policy.get("script-src")).toEqual(["'self'"]);
    expect(policy.get("style-src")).toEqual(["'self'"]);
    expect(policy.get("connect-src")).toEqual(["'self'"]);
    expect(policy.get("object-src")).toEqual(["'none'"]);
    expect(policy.get("base-uri")).toEqual(["'none'"]);
    expect(policy.get("frame-ancestors")).toEqual(["'none'"]);
    expect(policy.get("form-action")).toEqual(["'self'"]);
    expect(apacheCsp).not.toMatch(/unsafe-inline|unsafe-eval|\*/);
  });

  it("covers every page: no inline script or style, no handler, no other origin", () => {
    const all = pages();
    expect(all.length).toBeGreaterThanOrEqual(4);
    for (const { name, html } of all) {
      // A script element must load a file; a style element or a style attribute would need 'unsafe-inline'.
      for (const script of html.matchAll(/<script\b([^>]*)>/gi)) expect(script[1], `${name} inline script`).toMatch(/\bsrc=/i);
      expect(html, `${name} <style>`).not.toMatch(/<style\b/i);
      expect(html, `${name} style attribute`).not.toMatch(/\sstyle=/i);
      expect(html, `${name} event handler`).not.toMatch(/\son[a-z]+=/i);
      expect(html, `${name} javascript: link`).not.toMatch(/javascript:/i);
      // What a page loads (script, stylesheet, image, frame, form) is on its own origin.
      for (const m of html.matchAll(/<(?:script|img|iframe|source|embed|object)\b[^>]*\s(?:src|data)="([^"]+)"/gi)) {
        expect(m[1], `${name} loads ${m[1]}`).toMatch(/^(\/(?!\/)|\.|data:image\/)/);
      }
      for (const m of html.matchAll(/<link\b[^>]*\srel="(?:stylesheet|icon|preload|modulepreload)"[^>]*>/gi)) {
        const href = /\shref="([^"]+)"/i.exec(m[0])?.[1] ?? "";
        expect(href, `${name} links ${href}`).toMatch(/^\/(?!\/)/);
      }
      for (const m of html.matchAll(/<form\b[^>]*\saction="([^"]+)"/gi)) expect(m[1], `${name} form`).toMatch(/^\/(?!\/)/);
    }
  });

  it("the public page scripts make no network call and run no string as code", () => {
    for (const [file, source] of [["site.mjs", siteScript], ["release.mjs", releaseScript]]) {
      expect(source, file).not.toMatch(/\bfetch\s*\(|XMLHttpRequest|WebSocket|EventSource|sendBeacon|\beval\s*\(|new Function/);
    }
  });
});
