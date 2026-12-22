// A released app's session with Smart Inbox, as inbox-v1-wire.test.mjs records and replays it (V2 P4-1). Not a test file.
import { randomUUID } from "node:crypto";
import "./inbox-test-ref-key.mjs";
import { flightLd, owner, pageWith } from "./inbox-worker-harness.mjs";

export const concertLd = { "@type": "EventReservation", reservationNumber: "GX4401", reservationFor: { "@type": "MusicEvent", name: "The Lanterns",
  startDate: "2027-03-05T19:30:00+00:00", endDate: "2027-03-05T22:00:00+00:00", location: { "@type": "Place", name: "Corn Hall" } } };
export const hotelLd = { "@type": "LodgingReservation", reservationNumber: "HB20931", reservationFor: { "@type": "LodgingBusiness", name: "Casa Azul",
  address: { "@type": "PostalAddress", streetAddress: "12 Rua Nova", addressLocality: "Lisbon" } }, checkinTime: "2027-01-12T15:00:00+00:00",
  checkoutTime: "2027-01-15T11:00:00+00:00" };
const recipeLd = { "@type": "Recipe", name: "Leek soup", recipeYield: "4", recipeIngredient: ["3 leeks", "1 litre stock"],
  recipeInstructions: ["Chop.", "Simmer for 20 minutes."] };

export const ITEMS = {
  flight: ["https://skylark.example/booking/1", pageWith([flightLd])],
  concert: ["https://tickets.example/order/2", pageWith([concertLd])],
  hotel: ["https://stays.example/order/3", pageWith([hotelLd])],
  listing: ["https://venue.example/whats-on/4", pageWith([{ ...concertLd.reservationFor, name: "Open Mic" }])],
  recipe: ["https://recipes.example/leek-soup", pageWith([recipeLd])],
  link: ["https://reading.example/article", pageWith([], { title: "An article" })],
};

/** [uid]'s RPCs as PostgREST answers them: {ok, data} or the refusal's code, hint and detail. */
export const rpc = (w, uid) => async (fn, args = {}) => {
  const names = Object.keys(args);
  const values = Object.values(args).map((v) => v !== null && typeof v === "object" ? JSON.stringify(v) : v);
  try {
    return { ok: true, data: (await w.as(uid, `SELECT public.${fn}(${names.map((n, i) => `${n} => $${i + 1}`).join(", ")}) AS r`, values))[0].r };
  } catch (e) { return { ok: false, code: e.code, message: e.message, hint: e.hint ?? null, detail: e.detail ?? null }; }
};

const CLOCKS = new Set(["cursor", "server_time", "created_at", "updated_at", "claim_until", "undone_at", "resolved_at", "retain_until", "at"]);
/** [value] with its ids numbered in order of appearance and the database's clock blanked; everything else as answered. */
export function normalise(value) {
  const ids = new Map();
  const text = (s) => s.replace(/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/gi, (id) => {
    const key = id.toLowerCase();
    if (!ids.has(key)) ids.set(key, `id-${ids.size + 1}`);
    return ids.get(key);
  }).replace(/("claim_until" : ")[^"]+/g, "$1time");
  const walk = (v, key) => {
    if (v === null) return null;
    if (CLOCKS.has(key)) return "time";
    if (typeof v === "string") return text(v);
    if (Array.isArray(v)) return v.map((x) => walk(x));
    if (typeof v !== "object") return v;
    // Sorted by the numbered name: jsonb orders keys by their bytes, so an id used as a key would come in a random order.
    return Object.fromEntries(Object.entries(v).map(([k, x]) => [text(k), k, x]).sort(([a], [b]) => a < b ? -1 : 1).map(([k, raw, x]) => [k, walk(x, raw)]));
  };
  return walk(value);
}

/** Submits and works each of ITEMS for the owner, in order; the first action of each, by name. */
export async function propose(w, names = Object.keys(ITEMS)) {
  const at = {};
  for (const name of names) {
    const [url, page] = ITEMS[name];
    w.pages.set(url, page);
    const { import_id } = await w.submitUrl(owner, url);
    await w.run();
    at[name] = (await w.actions(import_id))[0];
  }
  return at;
}

/** Every answer a released app gets while it reviews, files, corrects, undoes and dismisses the items above. [between] runs
 *  after the items are proposed (a newer app reading them, say): it must leave no trace here. */
export async function transcript(w, between = async () => {}) {
  const call = rpc(w, owner), device = randomUUID(), tablet = randomUUID();
  const out = [];
  const say = async (step, fn, args) => { const answer = await call(fn, args); out.push({ step, answer }); };
  const at = await propose(w);
  await between(at);
  const id = (n) => at[n].id;
  await say("state", "inbox_state", {});
  await say("confirm the concert", "inbox_decide", { p_action: id("concert"), p_decision: "confirm", p_version: 1 });
  await say("confirm it twice", "inbox_decide", { p_action: id("concert"), p_decision: "confirm", p_version: 1 });
  await say("claim it", "inbox_claim_apply", { p_action: id("concert"), p_device: device });
  await say("claim it on a tablet", "inbox_claim_apply", { p_action: id("concert"), p_device: tablet });
  const ids = at.concert.payload.new_ids;
  const applied = { [ids.trip]: "trip-print", [ids.plans[0]]: "plan-print" };
  await say("acknowledge it", "inbox_ack_applied", { p_action: id("concert"), p_device: device, p_applied: applied });
  await say("acknowledge it late", "inbox_ack_applied", { p_action: id("concert"), p_device: tablet, p_applied: applied });
  await say("claim it after filing", "inbox_claim_apply", { p_action: id("concert"), p_device: tablet });
  await say("undo it", "inbox_undo", { p_action: id("concert"), p_version: 4 });
  const flight = structuredClone(at.flight.payload);
  flight.new_trip.title = "Lisbon in January";
  await say("correct the flight", "inbox_decide", { p_action: id("flight"), p_decision: "correct", p_version: 1, p_payload: flight });
  await say("send it back", "inbox_decide", { p_action: id("flight"), p_decision: "needs_review", p_version: 2 });
  await say("an unknown field", "inbox_decide", { p_action: id("flight"), p_decision: "correct", p_version: 3,
    p_payload: { ...flight, destination: { calendar: true } } });
  await say("dismiss the listing", "inbox_decide", { p_action: id("listing"), p_decision: "dismiss", p_version: 1 });
  await say("claim before confirming", "inbox_claim_apply", { p_action: id("hotel"), p_device: device });
  await say("somebody else's action", "inbox_undo", { p_action: "00000000-0000-4000-8000-00000000dead", p_version: 1 });
  await say("history of the hotel", "inbox_entity_history", { p_import: at.hotel.import_id });
  await say("settings", "inbox_get_settings", {});
  await say("state at the end", "inbox_state", {});
  // The apps may also read the tables they are granted (select=*).
  for (const table of ["inbox_actions", "inbox_imports", "inbox_settings"]) {
    out.push({ step: `columns of ${table}`, answer: Object.keys((await w.as(owner, `SELECT * FROM ${table} LIMIT 1`))[0]).sort() });
  }
  return normalise(out);
}
