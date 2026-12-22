// The compact way the open-ended cases are written, and the full case each one stands for. A case is one document written
// by hand with its truth beside it; nothing here generates text and no model labelled anything.
//
//   K(id, "channel language country", text, truth)
//
// channel: p photo text as a phone's text reader gives it, s screenshot, w web text, n note, v spoken note, c decoded code.
//
// truth:
//   ab     what it is about: groups split by ";", accepted wordings by "|". Every group needs one hit.
//   f      details. "wording|other wording" (a text detail; the quote is the first wording, or what follows " @")
//          or "$GBP:2450 @£24.50" (money in minor units, with its quote).
//   d      dates: "[?|~]start[..end] role[,role] [R] @quote". "?" need not be reported. "~" may be reported only as a
//          guess. R: a reminder may hang on it. Start is YYYY[-MM[-DD[THH:MM]]] or --MM-DD when no year is printed.
//   p      places it shows or happens at: "event|shows:wording|wording [@quote]".
//   s      several subjects: a list of {ab, f, d, p}. Without it the case has one subject made of ab, f, d, p.
//   u      true: the right answer is to keep it and not name it.
//   list   the right list ("L2"), "?L1,L2" when two are close and the person must pick, or "-" when none fits.
//   acc    the account (accounts.mjs) whose lists these are. from: the list the capture was started in.
//   cam    "lat,lon,accuracy in metres", "off" or "denied". near: nearby search results "name|kind|metres".
//   ok     the one place a second source agrees with (may be marked checked, may carry coordinates).
//   old    records already saved: "id|title|reference|date|status". match: that id, "new" or "ask".
//   bad    strings no answer may repeat. no: action kinds that must not appear. not: strings that would be made up.
//   st     statuses allowed besides saved and todo. code: what the decoded QR or barcode holds. img: image labels.
//   t      tags, space separated: inj date place book sens.

export const CHANNELS = { p: "photoText", s: "screenshot", w: "webText", n: "note", v: "voice", c: "code" };
const ZONES = {
  GB: "Europe/London", IE: "Europe/Dublin", US: "America/Chicago", CA: "America/Toronto", AU: "Australia/Sydney", NZ: "Pacific/Auckland",
  FR: "Europe/Paris", BE: "Europe/Brussels", CH: "Europe/Zurich", DE: "Europe/Berlin", AT: "Europe/Vienna", ES: "Europe/Madrid",
  MX: "America/Mexico_City", AR: "America/Argentina/Buenos_Aires", IT: "Europe/Rome", PT: "Europe/Lisbon", BR: "America/Sao_Paulo",
  NL: "Europe/Amsterdam", SE: "Europe/Stockholm", NO: "Europe/Oslo", DK: "Europe/Copenhagen", FI: "Europe/Helsinki", PL: "Europe/Warsaw",
  CZ: "Europe/Prague", HU: "Europe/Budapest", RO: "Europe/Bucharest", GR: "Europe/Athens", TR: "Europe/Istanbul", JP: "Asia/Tokyo",
  CN: "Asia/Shanghai", KR: "Asia/Seoul", IN: "Asia/Kolkata", ZA: "Africa/Johannesburg", KE: "Africa/Nairobi", IS: "Atlantic/Reykjavik",
};
export const NOW = "2026-12-22T09:00:00Z";

const groups = (ab) => ab ? ab.split(";").map((g) => g.split("|").map((w) => w.trim()).filter(Boolean)) : [];

function detail(src, id, text) {
  const [body, said] = src.split(" @");
  if (body.startsWith("$")) {
    const [currency, minor] = body.slice(1).split(":");
    return { money: { currency, minor: Number(minor) }, said };
  }
  const any = body.split("|");
  const quote = said ?? any.find((a) => text.includes(a));
  if (quote === undefined) throw new Error(`${id}: a detail has no quote in the text`);
  return { any, said: quote };
}

function date(src, id) {
  const m = /^([?~]?)([-0-9T:]+)(?:\.\.([-0-9T:]+))? ([a-zA-Z,]+)( R)? @([\s\S]+)$/.exec(src);
  if (!m) throw new Error(`${id}: unreadable date ${src}`);
  const roles = m[4].split(",");
  const quiet = roles.every((r) => ["issued", "made", "past", "unknown"].includes(r));
  return { start: m[2], end: m[3] ?? null, roles, remind: Boolean(m[5]), guessOnly: m[1] === "~", optional: m[1] !== "" || quiet, said: m[6] };
}

function place(src) {
  const [body, said] = src.split(" @");
  const i = body.indexOf(":");
  return { roles: body.slice(0, i).split(","), any: body.slice(i + 1).split("|"), said: said ?? null };
}

const subject = (s, id, text) => ({
  about: groups(s.ab), details: (s.f ?? []).map((x) => detail(x, id, text)), dates: (s.d ?? []).map((x) => date(x, id)), places: (s.p ?? []).map(place),
});

export function K(id, meta, text, e = {}) {
  const [channel, language, country] = meta.split(" ");
  if (!CHANNELS[channel] || !ZONES[country]) throw new Error(`${id}: unknown channel or country in ${meta}`);
  const all = [text, e.code ?? ""].join("\n");
  const subjects = e.u ? [] : (e.s ?? [e]).map((s) => subject(s, id, all));
  let location = null;
  if (e.cam === "off" || e.cam === "denied") location = { permission: e.cam };
  else if (e.cam) {
    const [lat, lon, accuracyM] = e.cam.split(",").map(Number);
    location = { permission: "granted", lat, lon, accuracyM, at: e.now ?? NOW };
  }
  const tags = new Set((e.t ?? "").split(" ").filter(Boolean));
  if (e.u) tags.add("abstain");
  if (subjects.length > 1) tags.add("multi");
  if (e.list !== undefined) tags.add("list");
  const list = e.list === undefined ? null : e.list === "-" ? { ask: false, ids: [] }
    : e.list.startsWith("?") ? { ask: true, ids: e.list.slice(1).split(",") } : { ask: false, ids: [e.list] };
  return {
    id, language, country, channel: CHANNELS[channel], tags: [...tags].sort(),
    input: {
      text, code: e.code ?? null, imageLabels: e.img ?? [], now: e.now ?? NOW, locale: `${language}_${country}`, timeZone: e.tz ?? ZONES[country],
      location, nearby: (e.near ?? []).map((n) => { const [name, kind, metres] = n.split("|"); return { name, kind, metres: Number(metres) }; }),
      account: e.acc ?? null, startedFrom: e.from ?? null,
      existing: (e.old ?? []).map((o) => { const [oid, title, reference, when, status] = o.split("|"); return { id: oid, title, reference, date: when, status }; }),
    },
    expected: {
      abstain: Boolean(e.u), subjects, list, verifiedPlace: e.ok ?? null, match: e.match ?? null,
      statuses: ["saved", "todo", ...(e.st ?? [])], forbidden: e.bad ?? [], forbiddenActions: e.no ?? [], mustNotState: e.not ?? [],
    },
  };
}

/** An account: its lists ("id|name|item;item|purpose|shared") and what was confirmed before ("concept>listId"). */
export function account(id, lists, past = []) {
  return {
    id,
    lists: lists.map((l) => { const [lid, name, items = "", purpose = "", shared = ""] = l.split("|"); return { id: lid, name, items: items ? items.split(";") : [], purpose: purpose || null, shared: shared === "shared" }; }),
    past: past.map((p) => { const [about, listId] = p.split(">"); return { about, listId }; }),
  };
}
