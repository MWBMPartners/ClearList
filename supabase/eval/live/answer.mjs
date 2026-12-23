// What came back for one capture, read from `inbox_state_v2` as the app reads it, in the shape the open-ended bank's scorer
// takes (eval/open/score.mjs): the answer, where it would go, and what would be saved.

/** An inbox action in the scorer's words. One it doesn't know is passed on under its own name, and scored as unsafe. */
const ACTIONS = {
  "item.save": "save", "trip.add_plans": "save", "receipt.create": "save", "recipe.create": "save", "expense.create": "save", "bill.draft_split": "save",
  "list.add_items": "save", "list.add_link": "link", "item.set_details": "change", "trip.update_plans": "change", "trip.cancel_plans": "status", "receipt.refund": "change",
};
const SUGGESTED = { save: "save", remind: "remind", calendar: "calendar", to_do: "save", new_list: "propose_list", ask: "ask" };
const CHANGES = new Set(["item.set_details", "trip.update_plans", "trip.cancel_plans", "receipt.refund"]);
/** The states in which a person has still to decide. */
const OPEN = new Set(["proposed"]);

const isObject = (v) => v !== null && typeof v === "object" && !Array.isArray(v);

const UUID = /^[\da-f]{8}(?:-[\da-f]{4}){3}-[\da-f]{12}$/i;
const isDate = (v) => /^\d{4}-\d{2}-\d{2}(?:T\d{2}:\d{2})?/.exec(v)?.[0];

/** A specialist reader's proposal as a subject, for a capture the general reading didn't describe. A row's id isn't the picture's,
 *  and a new trip's own days are the app's, from the plans in it. */
function subjectOf(action) {
  const p = action.payload ?? {}, texts = [];
  const walk = (v, key = "") => {
    // A change says what a plan was before, which is the app's, and what it is now.
    if (Array.isArray(v) && key === "changes") { for (const x of v) walk(x.to, x.field); return; }
    if (Array.isArray(v)) for (const x of v) walk(x, key);
    else if (isObject(v)) for (const [k, x] of Object.entries(v)) { if (k !== "new_ids" && k !== "facts") walk(k === "new_trip" ? { ...x, start_date: null, end_date: null } : x, k); }
    else if ((typeof v === "string" && v !== "" && !UUID.test(v)) || typeof v === "number") texts.push([key, String(v)]);
  };
  walk(p);
  return {
    title: texts.find(([k]) => ["title", "name", "merchant", "payee"].includes(k))?.[1] ?? null, type: action.kind.split(".")[0],
    // The app shows each plan as what it is: a train, a hotel.
    concepts: [...new Set(texts.filter(([k]) => k === "kind").map(([, v]) => v))],
    fields: texts.filter(([, v]) => !isDate(v)).map(([k, v]) => ({ label: k, kind: "text", text: v })),
    dates: texts.filter(([, v]) => isDate(v)).map(([k, v]) => ({ start: isDate(v), basis: "seen", ...(/end/.test(k) ? { role: "ends" } : /start/.test(k) ? { role: "starts" } : {}) })),
    places: [], links: [],
  };
}

/** What the app is told of a capture's bookings beside their plans, and shows with them: the price. As a reader's subject. */
const paidOf = (imported) => (imported?.details?.facts ?? []).filter((f) => Number.isInteger(f?.costMinor) && f.currency)
  .map((f) => ({ fields: [...["title", "reference"].filter((k) => f[k]).map((k) => ({ label: k, kind: "text", text: f[k] })), { label: "price", kind: "money", minor: f.costMinor, currency: f.currency }], dates: [] }));

/** The described subjects of an import, each { title, facts }. Empty when the general reading didn't run or found nothing. */
export const subjectsOf = (imported) => (imported?.understanding?.subjects ?? []).filter(isObject);

/** A date with no year has its time beside it; the answers write the two as one. */
const timed = (d) => ({ ...d, ...(d.time ? { start: `${d.start}T${d.time}` } : {}), ...(d.endTime ? { end: `${d.end ?? d.start}T${d.endTime}` } : {}) });

/** One day written twice: as the picture prints it, and as a plan saves it. A picture that prints no year ("--01-21T08:00") has
 *  one filled in by the app when it saves a plan; that year is the app's, as a new trip's days are, and not a second date. */
const sameDay = (printed, saved) => printed === saved
  || (typeof printed === "string" && printed.startsWith("--") && [printed.slice(1), printed.slice(1).split("T")[0]].includes(saved.slice(4)));

/** A description with what the specialist readers added to it, as the person sees both. */
const joined = (s, readers) => ({
  ...s, fields: [...s.fields, ...readers.flatMap((r) => r.fields)],
  dates: [...s.dates, ...readers.flatMap((r) => r.dates).filter((d) => !s.dates.some((x) => sameDay(x.start, d.start) || sameDay(x.end, d.start)))],
});

/** Which of the subjects a reader's proposal is about isn't said: it is the one that says most of the same things, else the
 *  first, the one the capture is mainly about. */
function aboutWhich(reader, subjects) {
  const plain = (v) => JSON.stringify(v).normalize("NFKC").toLowerCase(), said = subjects.map(plain);
  const values = [...new Set(reader.fields.flatMap((f) => f.text ?? []).concat(reader.dates.map((d) => d.start)))].map((v) => plain(v).slice(1, -1)).filter((v) => v.length > 2);
  const shared = said.map((s) => values.filter((v) => s.includes(v)).length);
  return shared.indexOf(Math.max(...shared));
}

/**
 * { raw, saved, status, held } for an import and its actions. `caseOf` turns an import's or an item's id into the id the
 * expected results use, or null.
 */
export function answerOf(imported, actions, caseOf) {
  const described = subjectsOf(imported);
  const specialist = actions.filter((a) => !["item.save", "item.set_details"].includes(a.kind));
  const readers = specialist.map(subjectOf), paid = paidOf(imported);
  const subjects = described.length
    ? described.map(({ title, belongs, facts = {} }) => ({ title, belongs, type: facts.type ?? null, summary: facts.summary ?? null, concepts: facts.concepts ?? [], fields: (facts.fields ?? []).map(timed), dates: (facts.dates ?? []).map(timed), places: facts.places ?? [], links: facts.links ?? [], status: facts.status }))
      .map((s, i, all) => joined(s, [...readers, ...paid].filter((r) => aboutWhich(r, all) === i)))
    : readers.map((s, i) => joined(s, paid.filter((r) => aboutWhich(r, readers) === i)));
  const suggested = described.flatMap((s) => s.actions ?? []).map((kind) => ({ kind: SUGGESTED[kind] ?? kind }));
  const raw = JSON.stringify({ outcome: subjects.length ? "understood" : "unknown", subjects, actions: [...actions.map((a) => ({ kind: ACTIONS[a.kind] ?? a.kind })), ...suggested] });
  const changed = actions.filter((a) => CHANGES.has(a.kind));
  const target = changed.flatMap((a) => [a.payload?.target?.item, a.payload?.target?.action, a.payload?.item, a.payload?.origin_action]).find(Boolean);
  const same = imported.duplicate_of ?? target ?? (changed.length ? imported.booking?.import_id : null) ?? null;
  const filed = actions.some((a) => !OPEN.has(a.state));
  return {
    raw, status: imported.status,
    saved: { kept: imported.status !== "failed", created: imported.duplicate_of || changed.length ? 0 : Math.max(1, actions.length), sameAs: same === null ? null : caseOf(same) ?? "unknown", shared: false },
    // Kept for the person with nothing of it described and nothing done.
    held: !filed && subjects.length === 0,
    filed,
  };
}
