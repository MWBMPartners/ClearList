// The Smart Inbox worker test harness (batch S1-08): the real worker store, pipeline, batch lane and handler over the queue
// fixture's PGlite database and its Storage stand-in, with a simulated or recorded model client, a stubbed page fetcher, and
// every log line, audit event and request recorded. No network, no secrets. Not a test file itself.
import { randomUUID } from "node:crypto";
import { createWorkerHandler } from "../functions/inbox-worker/handler.ts";
import { pollOvernight, submitOvernight } from "../functions/inbox-worker/batch.ts";
import { runInstant } from "../functions/inbox-worker/pipeline.ts";
import { WorkerStore } from "../functions/inbox-worker/store.ts";
import { abstainingSimulator, cannedMessage, createModelClient } from "../functions/_shared/inbox/model.ts";
import { supabaseInboxStorage } from "../functions/_shared/inbox/storage.ts";
import { SCHEMAS } from "../functions/_shared/inbox/schemas.ts";
import { BUCKET, envelope, fileItem, other, owner, queueFixture, textItem, urlItem } from "./inbox-fixture.mjs";
import { tokenise } from "../functions/_shared/pii/tokenise.ts";
import { CLASSIFY_REPLIES, fixture, manifest, REPLIES, spy } from "./inbox-replies.mjs";

export { BUCKET, envelope, fileItem, other, owner, textItem, urlItem };

/** Fixture texts by id, for the simulator to recognise a request's document. */
const TEXTS = new Map(await Promise.all(manifest.items.filter((i) => i.kind === "text").map(async (i) => [i.id, (await fixture(i.id)).text])));
export const textOf = (id) => TEXTS.get(id);
const SCHEMA_TASK = new Map(Object.entries(SCHEMAS).map(([task, schema]) => [schema, task]));

/** Every text a request sends the model. */
const requestText = (body) => body.messages.flatMap((m) => m.content).map((b) => b.text ?? b.source?.data ?? "").join("\n");

/** What a careful model answers: the recorded reply of the fixture whose document the request carries. */
export function recordedSimulator(body) {
  const task = SCHEMA_TASK.get(body.output_config.format.schema);
  const squash = (t) => t.replace(/\s+/g, " ").trim();
  const text = squash(requestText(body));
  // The router sends the fixture's text with its personal values as placeholders (G-D1): either form is recognised.
  const id = [...TEXTS].find(([, t]) => text.includes(squash(t).slice(0, 60)) || text.includes(squash(tokenise(t).text).slice(0, 60)))?.[0];
  const payload = task === "classify" ? CLASSIFY_REPLIES[id] : task && id ? REPLIES[id] : undefined;
  return payload === undefined ? abstainingSimulator(body) : cannedMessage(body, payload);
}

export const flightLd = { "@type": "FlightReservation", reservationNumber: "QX7RTZ", reservationFor: { "@type": "Flight", flightNumber: "214", airline: { name: "Skylark Air", iataCode: "SK" },
  departureAirport: { name: "London Gatwick" }, departureTime: "2027-01-12T07:45:00+00:00", arrivalAirport: { name: "Lisbon Humberto Delgado" }, arrivalTime: "2027-01-12T11:05:00+00:00" } };
export const pageWith = (jsonLd, meta = {}) => ({ jsonLd, meta });

/**
 * The worker's world. [simulator] answers the model (default: the recorded replies of the fixtures); [pages] maps a URL to the
 * structured data the page fetcher returns. Returns the fixture plus: [store], [deps] (a fresh set each call, so a test can
 * override [trace], [now] and the rest), [model] (the spying client), [events] and [logs].
 */
export async function workerFixture({ simulator = recordedSimulator, consent = true, smart = true, autoFile = false, open = true, polls = 0, pro = true, base = null } = {}) {
  const f = base ?? await queueFixture();
  if (open && !base) await f.open();
  if (consent) for (const uid of [owner, other]) await f.consent(uid);
  if (pro) for (const uid of [owner, other]) await f.grant(uid);
  for (const uid of [owner, other]) await f.setSettings(uid, { smart_filing: smart, auto_file: autoFile, default_lane: "instant" });
  // Tests run passes back to back: no minimum gap between pass starts (S1-15; the gate's own tests set the limits).
  await f.service("UPDATE clearlist_inbox_guards SET instant_gap_ms = 0, batch_submit_gap_s = 0, batch_poll_gap_s = 0 WHERE id");
  const store = new WorkerStore(f.client);
  const storage = supabaseInboxStorage(f.client.storage);
  const model = spy(createModelClient({ mode: "simulated", simulator, batchPollsUntilEnded: polls }));
  const pages = new Map();
  const logs = [];
  const trace = [];
  const world = { store, storage, model, pages, logs, trace };
  const deps = (over = {}) => ({
    store, storage, client: model, fetchPage: async (url) => pages.get(url) ?? null, now: () => Date.now(), newUuid: () => randomUUID(),
    wait: async () => {}, log: (line) => logs.push(line), trace: (stage) => trace.push(stage), ...over,
  });
  /** [uid] submits one item; its import entry {item_id, import_id, status} and the uploads. */
  const submitItem = async (uid, item, { row = {}, lane, attachments } = {}) => {
    if (lane) await f.setSettings(uid, { default_lane: lane });
    const r = await f.submit(uid, envelope([item], row), attachments ? { attachments } : {});
    if (!r.ok) throw Object.assign(new Error(r.message), r);
    return { ...r.data.imports[0], uploads: r.data.uploads, data: r.data };
  };
  const submitText = (uid, text, opts) => submitItem(uid, textItem(text), opts);
  const submitFixture = (uid, id, opts) => submitText(uid, textOf(id), opts);
  const submitUrl = (uid, url, opts) => submitItem(uid, urlItem(url), opts);
  /** Stores a file item's original at the path the submit returned. */
  const putObject = async (entry, bytes, contentType = "application/pdf") => {
    const up = entry.uploads[0];
    const r = await f.client.storage.from(BUCKET).upload(up.object_path, Buffer.from(bytes), { contentType, upsert: false });
    if (r.error) throw r.error;
  };
  const events = async (importId) => (await f.db.query("SELECT actor, event, detail FROM inbox_events WHERE import_id = $1 ORDER BY id", [importId])).rows;
  const extractions = async (importId) => (await f.db.query("SELECT * FROM inbox_extractions WHERE import_id = $1 ORDER BY version", [importId])).rows;
  const actions = async (importId) => (await f.db.query("SELECT * FROM inbox_actions WHERE import_id = $1 ORDER BY extraction_version, ordinal", [importId])).rows;
  const taskOf = async (importId) => (await f.db.query("SELECT t.* FROM clearlist_ai_tasks t WHERE t.unit_ref = $1", [importId])).rows[0];
  const spends = async (uid) => (await f.db.query("SELECT * FROM clearlist_ai_spend WHERE user_id = $1 ORDER BY id", [uid])).rows;
  const job = async (importId) => (await f.db.query("SELECT * FROM inbox_jobs WHERE import_id = $1 ORDER BY created_at DESC LIMIT 1", [importId])).rows[0];
  const run = (over) => runInstant(deps(over));
  const submitNight = (over) => submitOvernight(deps(over));
  const poll = (over) => pollOvernight(deps(over));
  /** Makes job [importId] ready now (its backoff or deferral over). */
  const ready = (importId) => f.db.query("UPDATE inbox_jobs SET run_after = now() - interval '1 second' WHERE import_id = $1 AND state = 'pending'", [importId]);
  return { ...f, ...world, deps, submitItem, submitText, submitFixture, submitUrl, putObject, events, extractions, actions, taskOf, spends, job, run,
    submitNight, poll, ready };
}

/** The worker handler over a fixture, with [secret]; the requests it started are awaited by [settled]. */
export function handlerFor(w, { secret = "s3cret", cronSecret } = {}) {
  const started = [];
  const handler = createWorkerHandler({ secret, cronSecret, worker: () => w.deps(), background: (start) => { started.push(start()); } });
  const call = (body, { auth = `Bearer ${secret}`, method = "POST" } = {}) => handler(new Request("https://project.supabase.co/functions/v1/inbox-worker", {
    method, headers: { "Content-Type": "application/json", ...(auth === null ? {} : { Authorization: auth }) }, ...(method === "POST" ? { body: typeof body === "string" ? body : JSON.stringify(body) } : {}) }));
  return { call, started, settled: () => Promise.all(started.splice(0)) };
}

/** Captures console output for the length of [fn]; the lines. */
export async function captured(fn) {
  const lines = [];
  const real = ["log", "error", "warn", "info"].map((n) => [n, console[n]]);
  for (const [n] of real) console[n] = (...a) => { lines.push(a.map((x) => typeof x === "string" ? x : JSON.stringify(x)).join(" ")); };
  try { return { result: await fn(), lines }; } finally { for (const [n, fn2] of real) console[n] = fn2; }
}
