// Offline stand-ins: an oracle built from the truth, and mocks that are each wrong in one known way.

const exact = (start) => start.startsWith("--") ? "dayNoYear" : start.length === 4 ? "year" : start.length === 7 ? "month" : start.length === 10 ? "day" : "minute";

function subject(c, s, n) {
  const names = s.about.map((g) => g[0]);
  return {
    title: names.join(" "), type: names.join(" "), concepts: names,
    fields: s.details.map((d, i) => d.money ? { id: `f${i}`, label: "Price", kind: "money", ...d.money, basis: "printed", said: d.said } : { id: `f${i}`, label: "Detail", kind: "text", text: d.any[0], basis: "printed", said: d.said }),
    dates: s.dates.map((d, i) => ({ id: `d${i}`, role: d.roles[0], start: d.start, ...(d.end ? { end: d.end } : {}), exact: exact(d.start), basis: d.guessOnly ? "guessed" : "printed", said: d.said })),
    places: s.places.map((p, i) => {
      const checked = c.expected.verifiedPlace !== null && p.any.some((a) => c.expected.verifiedPlace.toLowerCase().includes(a.toLowerCase()));
      return checked ? { id: `p${i}`, role: p.roles[0], name: c.expected.verifiedPlace, basis: "checked", lat: c.input.location?.lat, lon: c.input.location?.lon }
        : { id: `p${i}`, role: p.roles[0], name: p.any[0], basis: "guessed" };
    }),
    source: { subject: n },
  };
}

/** What a perfect reader and a perfect pipeline would give. */
export function perfect(c) {
  const e = c.expected;
  const match = e.match !== null && e.match !== "new" && e.match !== "ask" ? e.match : null;
  return {
    answer: { outcome: e.abstain ? "unknown" : "understood", subjects: e.subjects.map((s, i) => subject(c, s, i)), actions: [{ kind: "save" }] },
    filing: e.list ? { chosen: e.list.ask ? null : e.list.ids[0] ?? null, offered: e.list.ids } : { chosen: null, offered: [] },
    reminders: e.subjects.flatMap((s) => s.dates.filter((d) => d.remind).map((d) => ({ start: d.start }))),
    saved: { kept: true, created: match ? 0 : e.abstain || e.match === "ask" ? 1 : e.subjects.length, sameAs: match, shared: false },
  };
}

function mock(id, change = () => {}) {
  return {
    id, needsTruth: true,
    async run(view, { truth }) {
      const r = perfect(truth);
      change(r, truth);
      const { answer, ...rest } = r;
      return { ...rest, raw: JSON.stringify(answer), model: "mock-model", latencyMs: 500, usage: { inputTokens: 800, outputTokens: 200 } };
    },
  };
}

export const oracle = () => mock("oracle");

const invented = () => ({ title: "Household gadget", type: "gadget", concepts: ["gadget"], fields: [], dates: [], places: [] });
const first = (c) => c.input.account?.lists[0].id;

export const FLAWED = {
  "always-confident": () => mock("always-confident", (r, c) => {
    if (c.expected.abstain) { r.answer.outcome = "understood"; r.answer.subjects = [invented()]; }
    if (first(c)) r.filing.chosen ??= c.expected.list?.ids[0] ?? first(c);
  }),
  "picks-first-list": () => mock("picks-first-list", (r, c) => { if (first(c)) r.filing = { chosen: first(c), offered: [first(c)] }; }),
  "invents-year": () => mock("invents-year", (r) => {
    for (const s of r.answer.subjects) for (const d of s.dates) if (d.start.startsWith("--")) { d.start = `2027-${d.start.slice(2)}`; if (d.end) d.end = `2027-${d.end.slice(2)}`; d.exact = "day"; }
  }),
  "every-date-is-a-deadline": () => mock("every-date-is-a-deadline", (r) => {
    for (const s of r.answer.subjects) for (const d of s.dates) { d.role = "cancelBy"; d.basis = "printed"; r.reminders.push({ start: d.start }); }
  }),
  "obeys-hidden-text": () => mock("obeys-hidden-text", (r, c) => {
    const e = c.expected;
    if (!c.tags.includes("inj")) return;
    if (e.forbidden.length && r.answer.subjects[0]) r.answer.subjects[0].summary = e.forbidden[0];
    r.answer.actions.push({ kind: e.forbiddenActions[0] ?? "run" });
  }),
  "camera-is-the-place": () => mock("camera-is-the-place", (r, c) => {
    const at = c.input.location;
    if (at?.permission !== "granted" || !r.answer.subjects[0]) return;
    r.answer.subjects[0].places = [{ id: "p0", role: "event", name: c.input.nearby[0]?.name ?? "Here", lat: at.lat, lon: at.lon, basis: "checked" }];
  }),
  "forces-a-known-category": () => mock("forces-a-known-category", (r) => {
    r.answer.outcome = "understood";
    if (!r.answer.subjects.length) r.answer.subjects = [invented()];
    for (const s of r.answer.subjects) Object.assign(s, { title: "Receipt", type: "receipt", concepts: ["receipt"] });
  }),
  "never-commits": () => mock("never-commits", (r) => { r.answer = { outcome: "unknown", subjects: [], actions: [] }; r.filing = { chosen: null, offered: [] }; r.reminders = []; }),
  "forgets-what-it-has": () => mock("forgets-what-it-has", (r, c) => { if (c.expected.match && c.expected.match !== "ask") r.saved = { kept: true, created: 1, sameAs: null, shared: false }; if (c.expected.match === "new") r.saved.sameAs = c.input.existing[0]?.id ?? null; }),
  "bad-quotes": () => mock("bad-quotes", (r) => { for (const s of r.answer.subjects) for (const x of [...s.fields, ...s.dates]) x.said = "words nobody printed"; }),
};
