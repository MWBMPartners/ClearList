import { tripToken } from "./release.mjs";

// The read-only trip page. The token lives in the URL fragment and is only ever
// POSTed in a body. Every piece of trip text reaches the page through
// textContent; nothing here builds markup from data.

const ENDPOINT = /^https:\/\/[a-z0-9]{20}\.supabase\.co\/functions\/v1\/trip-page$/;
const ISO_DAY = /^\d{4}-\d{2}-\d{2}$/;
const WEEKDAYS = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];
const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];

export function pageEndpoint(config) {
  const endpoint = config?.tripPageEndpoint;
  return config?.tripPages === true && typeof endpoint === "string" && ENDPOINT.test(endpoint) ? endpoint : null;
}

export async function loadTrip(fetchImpl, endpoint, token) {
  let response;
  try {
    response = await fetchImpl(endpoint, {
      method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ token }),
      credentials: "omit", referrerPolicy: "no-referrer", cache: "no-store", mode: "cors",
    });
    if (response.status === 404) return { state: "unavailable" };
    if (response.status === 429) {
      let retryAfter = null;
      try { const body = await response.json(); if (Number.isInteger(body?.retryAfter)) retryAfter = body.retryAfter; } catch { /* no hint */ }
      return { state: "busy", retryAfter };
    }
    if (response.status !== 200) return { state: "failed" };
    const page = await response.json();
    return page && page.v === 1 && Array.isArray(page.nodes) ? { state: "ok", page } : { state: "failed" };
  } catch { return { state: "failed" }; }
}

// ---- dates (English, UTC arithmetic on ISO dates, as the apps write them) ----
const utc = day => { const [y, m, d] = day.split("-").map(Number); return Date.UTC(y, m - 1, d); };
const parts = day => { const t = new Date(utc(day)); return { weekday: WEEKDAYS[t.getUTCDay()], day: t.getUTCDate(), month: MONTHS[t.getUTCMonth()], year: t.getUTCFullYear() }; };

/** "Tue 2 Jun" */
export function headerDate(day) { const p = parts(day); return `${p.weekday} ${p.day} ${p.month}`; }

/** "Mon 1 – Thu 4 Jun", "Sat 30 May – Tue 2 Jun", "Wed 30 Dec 2026 – Fri 1 Jan 2027". */
export function dayRange(first, last) {
  if (first === last) return headerDate(first);
  const a = parts(first), b = parts(last);
  if (a.year !== b.year) return `${a.weekday} ${a.day} ${a.month} ${a.year} – ${b.weekday} ${b.day} ${b.month} ${b.year}`;
  if (a.month === b.month) return `${a.weekday} ${a.day} – ${b.weekday} ${b.day} ${b.month}`;
  return `${a.weekday} ${a.day} ${a.month} – ${b.weekday} ${b.day} ${b.month}`;
}

/** "1 h 30 min", "45 min", "2 h" */
export function duration(minutes) {
  const h = Math.floor(minutes / 60), m = minutes % 60;
  return [h ? `${h} h` : "", m ? `${m} min` : ""].filter(Boolean).join(" ");
}

function clock(locale, zone, fallback) {
  const make = timeZone => new Intl.DateTimeFormat(locale, { hour: "numeric", minute: "2-digit", timeZone });
  try { return make(zone); } catch { try { return make(fallback); } catch { return new Intl.DateTimeFormat("en-GB", { hour: "numeric", minute: "2-digit" }); } }
}

const text = v => (typeof v === "string" ? v : "");
const instant = v => (typeof v === "string" && /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/.test(v) && !Number.isNaN(Date.parse(v)) ? v : null);

/** @param {any} page @param {{locale?: string, viewerZone?: string}} [options] */
export function layoutTrip(page, { locale = "en-GB", viewerZone } = {}) {
  const nodes = (Array.isArray(page?.nodes) ? page.nodes : []).filter(n => n && Number.isInteger(n.depth) && n.depth >= 1 && n.depth <= 3);
  const daysOf = n => (Array.isArray(n.days) ? n.days.filter(d => typeof d === "string" && ISO_DAY.test(d)) : []);
  const union = [...new Set(nodes.flatMap(daysOf))].sort();
  const dayNumber = day => Math.round((utc(day) - utc(union[0])) / 86400000) + 1;
  const root = nodes[0] && nodes[0].depth === 1 ? nodes[0] : null;
  const hasStops = nodes.some(n => n.depth > 1);

  const section = (n, level, title, hasChildren) => {
    const days = daysOf(n);
    const zone = typeof n.tz === "string" && n.tz ? n.tz : null;
    const fmt = clock(locale, zone ?? viewerZone, viewerZone);
    const plans = Array.isArray(n.plans) ? n.plans.filter(p => p && typeof p.day === "string" && days.includes(p.day) && text(p.name)) : [];
    const shown = days.filter(d => !hasChildren || plans.some(p => p.day === d));
    const range = days.length ? dayRange(days[0], days[days.length - 1]) : "No dates yet";
    return {
      level, title, emoji: text(n.emoji) || null,
      meta: [range, text(n.place)].filter(Boolean).join(" · "),
      zoneNote: shown.length ? (zone ? `Times are local (${zone})` : "Times are in your time zone") : null,
      days: shown.map(day => ({
        title: `Day ${dayNumber(day)} · ${headerDate(day)}`,
        plans: plans.filter(p => p.day === day).map(p => {
          const start = instant(p.start), end = start ? instant(p.end) : null;
          let time = null;
          if (start) {
            time = fmt.format(new Date(start));
            if (end) time += `–${fmt.format(new Date(end))}`;
            else if (Number.isInteger(p.minutes) && p.minutes >= 1) time += ` · ${duration(p.minutes)}`;
          }
          return { time, datetime: start, name: text(p.name), place: text(p.place) || null };
        }),
      })),
    };
  };

  const sections = [];
  if (root) {
    if (!hasStops) sections.push({ ...section(root, 1, null, false), meta: "" });
    else {
      const s = section(root, 2, "Not in a stop", true);
      if (s.days.length) sections.push({ ...s, emoji: null, meta: "" });
    }
  }
  nodes.forEach((n, i) => {
    if (n.depth < 2) return;
    const next = nodes[i + 1];
    sections.push(section(n, n.depth, text(n.name) || "Untitled stop", !!next && next.depth > n.depth));
  });
  return {
    title: root ? text(root.name) || "Untitled trip" : "Untitled trip", emoji: root ? text(root.emoji) || null : null,
    dates: union.length ? dayRange(union[0], union[union.length - 1]) : "",
    sections, note: page?.truncated === true ? "Some plans aren't shown." : null,
  };
}

// ---- DOM ----
function el(document, tag, { text: content, cls, dir } = {}) {
  const e = document.createElement(tag);
  if (content !== undefined) e.textContent = content;
  if (cls) e.setAttribute("class", cls);
  if (dir) e.setAttribute("dir", "auto");
  return e;
}
function emojiSpan(document, emoji) {
  const s = el(document, "span", { text: emoji, cls: "emoji" });
  s.setAttribute("aria-hidden", "true");
  return s;
}

export function renderTrip(document, model) {
  const out = [];
  model.sections.forEach((s, i) => {
    const sec = el(document, "section");
    if (s.title !== null) {
      const id = `trip-s${i}`;
      const h = el(document, `h${s.level}`);
      h.setAttribute("id", id);
      if (s.emoji) h.append(emojiSpan(document, s.emoji));
      h.append(el(document, "span", { text: s.title, dir: true }));
      sec.setAttribute("aria-labelledby", id);
      sec.append(h);
      if (s.meta) sec.append(el(document, "p", { text: s.meta, cls: "meta", dir: true }));
    }
    if (s.zoneNote) sec.append(el(document, "p", { text: s.zoneNote, cls: "zone" }));
    const dayLevel = s.title === null ? 2 : s.level + 1;
    s.days.forEach(d => {
      sec.append(el(document, `h${dayLevel}`, { text: d.title }));
      if (!d.plans.length) { sec.append(el(document, "p", { text: "Nothing planned", cls: "empty" })); return; }
      const list = el(document, "ol");
      d.plans.forEach(p => {
        const li = el(document, "li");
        if (p.time) {
          const t = el(document, "time", { text: p.time });
          t.setAttribute("datetime", p.datetime);
          li.append(t);
        }
        li.append(el(document, "span", { text: p.name, cls: "name", dir: true }));
        if (p.place) li.append(el(document, "span", { text: p.place, cls: "place", dir: true }));
        list.append(li);
      });
      sec.append(list);
    });
    out.push(sec);
  });
  return out;
}

const STATES = {
  loading: ["Loading the trip…", ""],
  off: ["Trip pages aren't available yet", "Ask whoever sent this link to share the trip with you in ClearList."],
  unavailable: ["This trip link isn't available", "It may have been turned off or have expired. Ask whoever sent it for a new link."],
  busy: ["This trip is busy right now", "Lots of people opened this link in the last hour. Try again later."],
  failed: ["Couldn't load the trip", "Check your connection and try again."],
};

/** @param {any} document @param {any} location @param {any} config @param {any} fetchImpl @param {{locale?: string, viewerZone?: string}} [options] */
export function startTripPage(document, location, config, fetchImpl, { locale = "en-GB", viewerZone } = {}) {
  const $ = id => document.getElementById(id);
  const main = $("trip"), title = $("trip-title"), dates = $("trip-dates"), status = $("trip-status");
  const nodes = $("trip-nodes"), retry = $("trip-retry"), note = $("trip-note");
  const show = state => {
    const [heading, body] = STATES[state];
    title.replaceChildren(); title.textContent = heading;
    title.removeAttribute("dir");
    status.textContent = body; dates.textContent = "";
    nodes.replaceChildren(); retry.hidden = state !== "failed"; note.hidden = true;
    main.setAttribute("aria-busy", state === "loading" ? "true" : "false");
    return state;
  };
  const endpoint = pageEndpoint(config);
  if (!endpoint) return Promise.resolve(show("off"));
  if (!tripToken(location.hash)) return Promise.resolve(show("unavailable"));
  let busy = false;
  const run = async () => {
    if (busy) return null;
    busy = true;
    try {
      // Read the fragment afresh; it is passed to loadTrip and nowhere else.
      const token = tripToken(location.hash);
      if (!token) return show("unavailable");
      show("loading");
      const result = await loadTrip(fetchImpl, endpoint, token);
      if (result.state !== "ok") return show(result.state);
      const model = layoutTrip(result.page, { locale, viewerZone });
      title.replaceChildren(); title.setAttribute("dir", "auto");
      if (model.emoji) title.append(emojiSpan(document, model.emoji));
      title.append(el(document, "span", { text: model.title, dir: true }));
      dates.textContent = model.dates; status.textContent = "";
      nodes.replaceChildren(...renderTrip(document, model));
      note.textContent = model.note ? `${model.note} Read-only. This is the plan as it is now.` : "Read-only. This is the plan as it is now.";
      note.hidden = false; retry.hidden = true;
      main.setAttribute("aria-busy", "false");
      return "ok";
    } finally { busy = false; }
  };
  retry.addEventListener("click", () => { void run(); });
  return run();
}

if (typeof document !== "undefined") {
  void startTripPage(document, window.location, window.CLEARLIST_CONFIG, window.fetch.bind(window), {
    locale: navigator.language || "en-GB", viewerZone: new Intl.DateTimeFormat().resolvedOptions().timeZone,
  });
}
