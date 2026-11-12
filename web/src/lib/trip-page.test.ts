import { describe, expect, it } from "vitest";
import { DEFAULT_SUPABASE_URL, TRIP_PAGE_CONNECT, tripPageConfig, tripToken } from "../../public/release.mjs";
import { dayRange, headerDate, layoutTrip, loadTrip, pageEndpoint, renderTrip, startTripPage } from "../../public/trip-page.mjs";
import tripHtml from "../../public/trip.html?raw";
import tripSource from "../../public/trip-page.mjs?raw";
import { supabaseUrl } from "./config";

const TOKEN = "A".repeat(43);
const ENDPOINT = "https://awflqeelefizohkgcopn.supabase.co/functions/v1/trip-page";
const ON = { tripPages: true, tripPageEndpoint: ENDPOINT };

// A fake DOM whose HTML-string setters throw.
class FakeNode {
  attributes: Record<string, string> = {};
  children: FakeNode[] = [];
  hidden = false;
  private text = "";
  listeners: Record<string, Array<() => void>> = {};
  constructor(public tag: string) {}
  get textContent(): string { return this.children.length ? this.children.map(c => c.textContent).join("") : this.text; }
  set textContent(v: string) { this.children = []; this.text = v; }
  set innerHTML(_: string) { throw new Error("innerHTML is forbidden"); }
  set outerHTML(_: string) { throw new Error("outerHTML is forbidden"); }
  insertAdjacentHTML() { throw new Error("insertAdjacentHTML is forbidden"); }
  setAttribute(k: string, v: string) { this.attributes[k] = String(v); }
  removeAttribute(k: string) { delete this.attributes[k]; }
  append(...nodes: FakeNode[]) { this.children.push(...nodes); }
  replaceChildren(...nodes: FakeNode[]) { this.children = nodes; this.text = ""; }
  addEventListener(type: string, fn: () => void) { (this.listeners[type] ??= []).push(fn); }
  click() { (this.listeners.click ?? []).forEach(fn => fn()); }
  walk(): FakeNode[] { return [this, ...this.children.flatMap(c => c.walk())]; }
}
function fakeDocument() {
  const byId = new Map<string, FakeNode>();
  for (const id of ["trip", "trip-title", "trip-dates", "trip-status", "trip-nodes", "trip-retry", "trip-note"]) byId.set(id, new FakeNode(id));
  byId.get("trip-retry")!.hidden = true; byId.get("trip-note")!.hidden = true;
  return {
    byId, getElementById: (id: string) => byId.get(id)!,
    createElement: (tag: string) => new FakeNode(tag),
  };
}
const location = (hash: string) => ({ hash, href: `https://clearl1st.mwbm.io/trip${hash}` });

type Call = { url: string; init: RequestInit };
function stubFetch(...replies: Array<{ status: number; body?: unknown } | "throw" | "badjson">) {
  const calls: Call[] = [];
  const fetchImpl = async (url: string, init: RequestInit) => {
    calls.push({ url, init });
    const r = replies[Math.min(calls.length - 1, replies.length - 1)];
    if (r === "throw") throw new TypeError("network");
    return { status: r === "badjson" ? 200 : r.status, json: async () => { if (r === "badjson") throw new SyntaxError("bad"); return r.body; } };
  };
  return { calls, fetchImpl };
}

const rome = (extra = {}) => ({ depth: 2, name: "Rome", emoji: "🧭", place: "Rome", tz: "Europe/Rome",
  days: ["2026-06-01", "2026-06-02", "2026-06-03", "2026-06-04"],
  plans: [{ day: "2026-06-02", start: "2026-06-02T08:30:00Z", end: null, minutes: 90, name: "Colosseum", place: "Colosseum" }], ...extra });
const page = (nodes: unknown[], extra = {}) => ({ v: 1, nodes, truncated: false, ...extra });
const italy = { depth: 1, name: "Italy", emoji: "🧭", place: "Italy", tz: "Europe/Rome", days: [], plans: [] };

describe("the trip page: token and configuration", () => {
  it("the token comes only from the fragment", () => {
    expect(tripToken(`#${TOKEN}`)).toBe(TOKEN);
    for (const bad of [`?token=${TOKEN}`, `#t=${TOKEN}`, `#${"A".repeat(42)}`, `#${"A".repeat(44)}`, `#${"A".repeat(42)}+`, `#${"A".repeat(40)}%2B`, "", "#", TOKEN, null, undefined]) expect(tripToken(bad as string)).toBeNull();
  });

  it("nothing is fetched when trip pages are off or the endpoint is wrong", async () => {
    const bad = [{ tripPages: false, tripPageEndpoint: ENDPOINT }, { tripPages: true }, {}, undefined,
      { tripPages: true, tripPageEndpoint: ENDPOINT.replace("https", "http") },
      { tripPages: true, tripPageEndpoint: "https://evil.example/functions/v1/trip-page" },
      { tripPages: true, tripPageEndpoint: ENDPOINT.replace("trip-page", "join") },
      { tripPages: true, tripPageEndpoint: `${ENDPOINT}?x=1` },
      { tripPages: "true", tripPageEndpoint: ENDPOINT }];
    for (const config of bad) {
      const d = fakeDocument(); const { calls, fetchImpl } = stubFetch({ status: 200, body: page([italy]) });
      expect(pageEndpoint(config)).toBeNull();
      expect(await startTripPage(d, location(`#${TOKEN}`), config, fetchImpl)).toBe("off");
      expect(calls).toHaveLength(0);
      expect(d.byId.get("trip-title")!.textContent).toBe("Trip pages aren't available yet");
      expect(d.byId.get("trip-nodes")!.children).toHaveLength(0);
    }
    expect(pageEndpoint(ON)).toBe(ENDPOINT);
  });

  it("makes no request without a token in the fragment", async () => {
    for (const hash of ["", "#", `#${"A".repeat(42)}`, `?token=${TOKEN}`]) {
      const d = fakeDocument(); const { calls, fetchImpl } = stubFetch({ status: 200, body: page([italy]) });
      expect(await startTripPage(d, location(hash), ON, fetchImpl)).toBe("unavailable");
      expect(calls).toHaveLength(0);
      expect(d.byId.get("trip-title")!.textContent).toBe("This trip link isn't available");
    }
  });

  it("the token is posted, never put in a URL, with no credentials or referrer", async () => {
    const { calls, fetchImpl } = stubFetch({ status: 200, body: page([italy]) });
    await loadTrip(fetchImpl, ENDPOINT, TOKEN);
    expect(calls).toEqual([{ url: ENDPOINT, init: { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ token: TOKEN }),
      credentials: "omit", referrerPolicy: "no-referrer", cache: "no-store", mode: "cors" } }]);
    // Through the whole controller too: no request URL carries the token.
    const d = fakeDocument(); const run = stubFetch({ status: 200, body: page([italy]) });
    await startTripPage(d, location(`#${TOKEN}`), ON, run.fetchImpl);
    for (const c of run.calls) { expect(c.url).not.toContain(TOKEN); expect(c.url).not.toContain("?"); expect(c.url).not.toContain("#"); }
    expect(JSON.stringify(run.calls.map(c => c.init.headers))).not.toContain(TOKEN);
  });

  it("the build flag: off by default, on only with 1, and only for the allowed origin", () => {
    expect(tripPageConfig({})).toEqual({ tripPages: false, tripPageEndpoint: null });
    expect(tripPageConfig({ VITE_TRIP_PAGES: "" })).toEqual({ tripPages: false, tripPageEndpoint: null });
    expect(tripPageConfig({ VITE_TRIP_PAGES: "1" })).toEqual({ tripPages: true, tripPageEndpoint: ENDPOINT });
    expect(tripPageConfig({ VITE_TRIP_PAGES: "1", VITE_SUPABASE_URL: DEFAULT_SUPABASE_URL })).toEqual({ tripPages: true, tripPageEndpoint: ENDPOINT });
    expect(() => tripPageConfig({ VITE_TRIP_PAGES: "1", VITE_SUPABASE_URL: "https://other.supabase.co" })).toThrow("connect-src");
    expect(() => tripPageConfig({ VITE_TRIP_PAGES: "yes" })).toThrow();
    expect(() => tripPageConfig({ VITE_TRIP_PAGES: "0" })).toThrow();
    expect(() => tripPageConfig({ VITE_TRIP_PAGES: "1", VITE_SUPABASE_URL: "nonsense" })).toThrow();
    // Whatever the flag builds is an endpoint the page accepts.
    expect(pageEndpoint(tripPageConfig({ VITE_TRIP_PAGES: "1" }))).toBe(ENDPOINT);
  });
});

describe("the trip page: replies and states", () => {
  it("replies map to states", async () => {
    const cases: Array<[Parameters<typeof stubFetch>[0], string]> = [
      [{ status: 200, body: page([italy]) }, "ok"], [{ status: 404, body: { code: "not_found" } }, "unavailable"],
      [{ status: 429, body: { code: "busy", retryAfter: 60 } }, "busy"], [{ status: 500 }, "failed"], [{ status: 503, body: { code: "unavailable" } }, "failed"],
      ["badjson", "failed"], [{ status: 200, body: { v: 2, nodes: [] } }, "failed"], [{ status: 200, body: { v: 1, nodes: "x" } }, "failed"], ["throw", "failed"],
    ];
    for (const [reply, state] of cases) {
      const { fetchImpl } = stubFetch(reply);
      expect((await loadTrip(fetchImpl, ENDPOINT, TOKEN)).state).toBe(state);
    }
    expect(await loadTrip(stubFetch({ status: 429, body: { retryAfter: 60 } }).fetchImpl, ENDPOINT, TOKEN)).toEqual({ state: "busy", retryAfter: 60 });
    expect(await loadTrip(stubFetch({ status: 429, body: "junk" }).fetchImpl, ENDPOINT, TOKEN)).toEqual({ state: "busy", retryAfter: null });
  });

  it("every error state shows its own words, and only failed offers Try Again, which fetches again", async () => {
    const words: Array<[Parameters<typeof stubFetch>[0], string, string]> = [
      [{ status: 404 }, "This trip link isn't available", "It may have been turned off or have expired. Ask whoever sent it for a new link."],
      [{ status: 429, body: { retryAfter: 5 } }, "This trip is busy right now", "Lots of people opened this link in the last hour. Try again later."],
      [{ status: 500 }, "Couldn't load the trip", "Check your connection and try again."],
    ];
    for (const [reply, title, status] of words) {
      const d = fakeDocument(); const { calls, fetchImpl } = stubFetch(reply);
      await startTripPage(d, location(`#${TOKEN}`), ON, fetchImpl);
      expect(d.byId.get("trip-title")!.textContent).toBe(title);
      expect(d.byId.get("trip-status")!.textContent).toBe(status);
      expect(d.byId.get("trip-retry")!.hidden).toBe(title === "Couldn't load the trip" ? false : true);
      expect(d.byId.get("trip-note")!.hidden).toBe(true);
      expect(d.byId.get("trip")!.attributes["aria-busy"]).toBe("false");
      expect(calls).toHaveLength(1);
    }
    const d = fakeDocument(); const { calls, fetchImpl } = stubFetch({ status: 500 }, { status: 200, body: page([italy]) });
    await startTripPage(d, location(`#${TOKEN}`), ON, fetchImpl);
    d.byId.get("trip-retry")!.click();
    await new Promise(r => setTimeout(r, 0));
    expect(calls).toHaveLength(2);
    expect(d.byId.get("trip-title")!.textContent).toContain("Italy");
    expect(d.byId.get("trip-retry")!.hidden).toBe(true);
    expect(d.byId.get("trip-note")!.hidden).toBe(false);
  });

  it("shows the trip's name with the emoji hidden from assistive technology", async () => {
    const d = fakeDocument();
    await startTripPage(d, location(`#${TOKEN}`), ON, stubFetch({ status: 200, body: page([italy, rome()]) }).fetchImpl);
    const title = d.byId.get("trip-title")!;
    expect(title.attributes.dir).toBe("auto");
    expect(title.children[0].attributes["aria-hidden"]).toBe("true");
    expect(title.children[1].textContent).toBe("Italy");
    expect(d.byId.get("trip-dates")!.textContent).toBe("Mon 1 – Thu 4 Jun");
  });
});

describe("the trip page: reading times and dates", () => {
  const model = (locale: string, viewerZone: string, nodes: unknown[]) => layoutTrip(page(nodes), { locale, viewerZone });
  it("times read in each stop's zone and the reader's clock", () => {
    const withEnd = rome({ plans: [{ day: "2026-06-02", start: "2026-06-02T08:30:00Z", end: "2026-06-02T10:00:00Z", minutes: null, name: "A", place: "" }] });
    expect(model("en-GB", "Asia/Tokyo", [italy, withEnd]).sections[0].days[1].plans[0].time).toBe("10:30–12:00");
    expect(model("en-US", "Asia/Tokyo", [italy, withEnd]).sections[0].days[1].plans[0].time).toMatch(/^10:30\sAM–12:00\sPM$/);
    const m = model("en-GB", "Asia/Tokyo", [italy, rome()]);
    expect(m.sections[0].days[1].plans[0]).toMatchObject({ time: "10:30 · 1 h 30 min", datetime: "2026-06-02T08:30:00Z", name: "Colosseum" });
    expect(m.sections[0].zoneNote).toBe("Times are local (Europe/Rome)");
    const noZone = rome({ tz: null });
    const n = model("en-GB", "Asia/Tokyo", [{ ...italy, tz: null }, noZone]);
    expect(n.sections[0].days[1].plans[0].time).toBe("17:30 · 1 h 30 min");
    expect(n.sections[0].zoneNote).toBe("Times are in your time zone");
    const none = rome({ plans: [{ day: "2026-06-02", start: null, end: null, minutes: null, name: "Wander", place: null }] });
    expect(model("en-GB", "UTC", [italy, none]).sections[0].days[1].plans[0].time).toBeNull();
    const short = rome({ plans: [{ day: "2026-06-02", start: "2026-06-02T08:30:00Z", end: null, minutes: 45, name: "X" }, { day: "2026-06-02", start: "2026-06-02T09:00:00Z", end: null, minutes: 120, name: "Y" }, { day: "2026-06-02", start: "2026-06-02T11:00:00Z", name: "Z" }] });
    expect(model("en-GB", "UTC", [italy, short]).sections[0].days[1].plans.map((p: { time: string }) => p.time)).toEqual(["10:30 · 45 min", "11:00 · 2 h", "13:00"]);
  });

  it("dates read as the app writes them", () => {
    expect(headerDate("2026-06-02")).toBe("Tue 2 Jun");
    expect(dayRange("2026-06-01", "2026-06-04")).toBe("Mon 1 – Thu 4 Jun");
    expect(dayRange("2026-05-30", "2026-06-02")).toBe("Sat 30 May – Tue 2 Jun");
    expect(dayRange("2026-12-30", "2027-01-01")).toBe("Wed 30 Dec 2026 – Fri 1 Jan 2027");
    expect(dayRange("2026-06-02", "2026-06-02")).toBe("Tue 2 Jun");
    const m = model("en-GB", "UTC", [italy, rome({ days: ["2026-06-01", "2026-06-02"], plans: [] }), rome({ name: "Florence", days: ["2026-06-03", "2026-06-04"], plans: [] })]);
    expect(m.sections.map(s => s.days.map((d: { title: string }) => d.title))).toEqual([["Day 1 · Mon 1 Jun", "Day 2 · Tue 2 Jun"], ["Day 3 · Wed 3 Jun", "Day 4 · Thu 4 Jun"]]);
  });

  it("stops nest and leaves show every day", () => {
    const sub = { depth: 3, name: "Vatican", emoji: "", place: "", tz: null, days: ["2026-06-03"], plans: [] };
    const noDates = { depth: 2, name: "Somewhere", emoji: "", place: "", tz: null, days: [], plans: [] };
    const m = model("en-GB", "UTC", [italy, rome(), sub, noDates]);
    // Rome has a sub-stop, so it shows only days with plans.
    expect(m.sections.map(s => [s.level, s.title])).toEqual([[2, "Rome"], [3, "Vatican"], [2, "Somewhere"]]);
    expect(m.sections[0].days.map((d: { title: string }) => d.title)).toEqual(["Day 2 · Tue 2 Jun"]);
    expect(m.sections[1].days[0].plans).toEqual([]);
    expect(m.sections[2].meta).toBe("No dates yet");
    expect(m.sections[2].emoji).toBeNull();
    // A leaf shows every day.
    const leaf = model("en-GB", "UTC", [italy, rome()]);
    expect(leaf.sections[0].days).toHaveLength(4);
    expect(leaf.sections[0].days[0].plans).toEqual([]);
    // Without stops: one section, no heading of its own.
    const bare = model("en-GB", "UTC", [{ ...italy, days: ["2026-06-01"], plans: [{ day: "2026-06-01", name: "Walk" }] }]);
    expect(bare.sections).toHaveLength(1);
    expect(bare.sections[0].title).toBeNull();
    // "Not in a stop" only when the root has stops and plans.
    const rootPlan = { ...italy, days: ["2026-06-01"], plans: [{ day: "2026-06-01", name: "Airport" }] };
    expect(model("en-GB", "UTC", [rootPlan, rome()]).sections.map(s => s.title)).toEqual(["Not in a stop", "Rome"]);
    expect(model("en-GB", "UTC", [{ ...italy, days: ["2026-06-01"] }, rome()]).sections.map(s => s.title)).toEqual(["Rome"]);
    expect(layoutTrip(page([italy, rome()], { truncated: true })).note).toBe("Some plans aren't shown.");
    expect(layoutTrip(page([italy, rome()])).note).toBeNull();
  });

  it("an invalid zone falls back to the reader's, and junk fields are ignored", () => {
    const m = layoutTrip(page([italy, rome({ tz: "Not/AZone" })]), { locale: "en-GB", viewerZone: "UTC" });
    expect(m.sections[0].days[1].plans[0].time).toMatch(/^0?8:30 · 1 h 30 min$/);
    const junk = layoutTrip({ v: 1, nodes: [null, 5, { depth: 9 }, { depth: 1, name: 7, days: "x", plans: {} }] } as never);
    expect(junk.title).toBe("Untitled trip");
  });
});

describe("the trip page: only ever text", () => {
  const payloads = ["<img src=x onerror=alert(1)>", "</script><script>alert(1)</script>", "javascript:alert(1)", "‮evil‬", "\"><svg onload=alert(1)>"];
  it("plan and stop text is exactly an element's textContent, with dir=auto and no stray attributes", async () => {
    const nodes = [{ ...italy, name: payloads[0] }, ...payloads.map((p, i) => rome({ name: p, place: payloads[(i + 1) % payloads.length], emoji: p,
      plans: [{ day: "2026-06-02", start: "2026-06-02T08:30:00Z", end: null, minutes: null, name: p, place: payloads[(i + 2) % payloads.length] }] }))];
    const d = fakeDocument();
    await startTripPage(d, location(`#${TOKEN}`), ON, stubFetch({ status: 200, body: page(nodes) }).fetchImpl);
    const all = d.byId.get("trip-nodes")!.children.flatMap(c => c.walk()).concat(d.byId.get("trip-title")!.children.flatMap(c => c.walk()));
    for (const p of payloads) {
      const hits = all.filter(n => n.textContent === p && n.children.length === 0);
      expect(hits.length).toBeGreaterThan(0);
      for (const h of hits) expect(["span", "p"]).toContain(h.tag);
    }
    // No node was ever created from markup, and every user-text span is direction-isolated.
    expect(all.every(n => /^(section|h\d|p|ol|li|time|span)$/.test(n.tag))).toBe(true);
    for (const n of all.filter(n => n.tag === "span" && !n.attributes["aria-hidden"])) expect(n.attributes.dir).toBe("auto");
    const allowed = /^(datetime|dir|class|id|aria-[a-z]+)$/;
    for (const n of all) for (const k of Object.keys(n.attributes)) expect(k).toMatch(allowed);
    expect(all.some(n => n.tag === "a" || n.tag === "img" || n.tag === "script")).toBe(false);
    expect(d.byId.get("trip-title")!.attributes.dir).toBe("auto");
  });

  it("right-to-left names render as text with their direction left to the browser", () => {
    const d = fakeDocument();
    const m = layoutTrip(page([{ ...italy, name: "رحلة إلى روما" }, rome({ name: "רומא", plans: [{ day: "2026-06-02", name: "الكولوسيوم" }] })]));
    const out = renderTrip(d, m).flatMap((n: FakeNode) => n.walk());
    const names = out.filter(n => n.attributes.dir === "auto").map(n => n.textContent);
    expect(names).toEqual(expect.arrayContaining(["רומא", "الكولوسيوم"]));
  });

  it("the page's source uses no HTML sinks", () => {
    expect(tripSource).not.toMatch(/innerHTML|outerHTML|insertAdjacentHTML|document\.write|eval\(|new Function|\.on[a-z]+\s*=/);
    expect(tripSource).not.toMatch(/localStorage|sessionStorage|document\.cookie|document\.title|history\.(replace|push)State/);
    expect(tripSource).not.toMatch(/location\.(href|search)|searchParams/);
  });

  it("trip.html carries the exact policy and no inline code", () => {
    const csp = tripHtml.match(/http-equiv="Content-Security-Policy" content="([^"]+)"/)![1];
    expect(csp).toBe("default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; connect-src https://awflqeelefizohkgcopn.supabase.co; base-uri 'none'; form-action 'none'; require-trusted-types-for 'script'; trusted-types 'none'");
    expect(csp.match(/connect-src (\S+);/)![1]).toBe(TRIP_PAGE_CONNECT);
    expect(TRIP_PAGE_CONNECT).toBe(new URL(supabaseUrl).origin);
    expect(tripHtml).not.toMatch(/<script(?![^>]*\ssrc=)[^>]*>/);
    expect(tripHtml).not.toMatch(/<script[^>]*>[^<]+<\/script>/);
    expect(tripHtml).not.toMatch(/\sstyle=|\son[a-z]+=|<style/i);
    expect(tripHtml).toContain('content="noindex,nofollow"');
    expect(tripHtml).toContain('content="no-referrer"');
    expect(tripHtml).toContain("<title>ClearList — Trip plan</title>");
    expect(tripHtml).toContain('data-page="trip"');
    expect(tripHtml).toContain('<script type="module" src="/trip-page.mjs">');
    expect(tripHtml).not.toMatch(/https?:\/\/(?!awflqeelefizohkgcopn)/);
  });
});
