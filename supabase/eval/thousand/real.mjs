#!/usr/bin/env node
// Where things would really be filed, beside score.mjs's frozen figure, which asks the plain item's rules about everything:
//   node supabase/eval/thousand/real.mjs --from <folder of make.mjs> --runs <run folder>,<run folder>… [--misses first|asked|wrong]
// A plain item goes by those same rules, and is offered the lists used last after them, as in the app. A booking, a link or
// shopping goes through the app's booking code (AppFiling.swift), with the details and the proposal the phone would be given,
// read from a copy of the run's own database. A receipt or a recipe has a place of its own: the app offers no list for it.
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { diskDb } from "../../tests/schema-fixture.mjs";
import { flag } from "../live/server.mjs";
import { HOME } from "../live/spend.mjs";
import { idOf } from "../live/world.mjs";
import { NOW } from "./forms.mjs";
import { heldPrivate, marked } from "./marking.mjs";
import { scored, share } from "./score.mjs";
import { TONGUES } from "./tongues.mjs";
import { SECOND_KINDS } from "./second.mjs";
import { THIRD_KINDS } from "./third.mjs";
import { FOURTH_KINDS } from "./fourth.mjs";
import { FIFTH_KINDS } from "./fifth.mjs";
import { SIXTH_KINDS } from "./sixth.mjs";
import { TOPICS } from "./topics.mjs";

const here = (p) => fileURLToPath(new URL(p, import.meta.url)), DAY = Math.floor(Date.parse(NOW) / 864e5);
/** InboxActionRow.takesDestination, without the plain item's own two. */
const PLACED = ["trip.add_plans", "list.add_link", "list.add_items"], PLAIN = ["item.save", "item.set_details"];

function program() {
  const root = here("../../../ios/"), files = [...readFileSync(join(root, "scripts/check-filing-learning.sh"), "utf8").matchAll(/"\$ios_root\/(Clearlist\/\w+\.swift)"/g)].map((m) => join(root, m[1]));
  // Filing.swift as it is, but for its own `main`.
  const filing = readFileSync(here("Filing.swift"), "utf8").replace("@main\n", ""), digest = createHash("sha256").update(filing);
  for (const f of [...files, here("AppFiling.swift")]) digest.update(readFileSync(f));
  const dir = join(HOME, "rules"), name = `thousand-app-${digest.digest("hex").slice(0, 16)}`, out = join(dir, name), copy = join(dir, `${name}.swift`);
  mkdirSync(dir, { recursive: true });
  if (!existsSync(out)) {
    writeFileSync(copy, filing);
    execFileSync("xcrun", ["swiftc", "-parse-as-library", "-swift-version", "5", "-default-isolation", "MainActor", "-O", "-module-cache-path", join(dir, "ModuleCache"), ...files, copy, here("AppFiling.swift"), "-o", out], { stdio: ["ignore", "ignore", "inherit"] });
  }
  return out;
}

/** What the phone is given for these cases: { case id → { details, actions } }. The run's own database isn't touched. */
async function given(run, rows) {
  const dir = mkdtempSync(join(tmpdir(), "thousand-")), out = new Map();
  cpSync(join(run, "world/db"), join(dir, "db"), { recursive: true });
  const db = await diskDb(join(dir, "db")), query = async (sql, p = []) => (await db.query(sql, p)).rows;
  try {
    for (const { s } of rows) {
      await db.exec("RESET ROLE");
      const [row] = await query("SELECT id, owner_id FROM public.inbox_imports WHERE item_id = $1", [idOf("capture-item", s.id)]);
      if (!row) continue;
      await query("SELECT set_config('request.jwt.claim.sub', $1, false), set_config('request.jwt.claim.role', 'authenticated', false)", [row.owner_id]);
      await db.exec("SET ROLE authenticated");
      const [{ state }] = await query("SELECT public.inbox_state_v2(p_since => NULL, p_limit => 100, p_contract => 2) AS state");
      out.set(s.id, { details: state.imports.find((i) => i.id === row.id)?.details ?? null, actions: state.actions.filter((a) => a.import_id === row.id).sort((a, b) => a.ordinal - b.ordinal) });
    }
  } finally { await db.close(); rmSync(dir, { recursive: true, force: true }); }
  return out;
}

const KINDS = [...TOPICS, ...TONGUES.flatMap((t) => t.topics), ...SECOND_KINDS, ...THIRD_KINDS, ...FOURTH_KINDS, ...FIFTH_KINDS, ...SIXTH_KINDS].flatMap((t) => t.kinds), kindOf = new Map(KINDS.flatMap((k) => k.titles.map((t) => [t, k])));
/** Earlier filings that came as bookings: those of this very kind of thing did if this one does, with its type; of the others,
 *  those that turn up as an appointment or a ticket. */
function earlier(s, type, alike) {
  const mine = s.items[0]?.is?.kind.type;
  return Object.fromEntries((s.history ?? []).filter((h) => h.op === "file").flatMap((h) => {
    const k = kindOf.get(h.thing.title.replace(/ \(\d+\)$/, ""));
    if (!k) return [];
    return k.type === mine ? alike ? [[h.id, type]] : [] : k.forms.some((f) => ["appt", "ticket", "stay"].includes(f)) ? [[h.id, "event"]] : [];
  }));
}

/** The lists somebody filed into last, best first, that can take an item. */
export function recent(s) {
  const at = new Map(), shut = new Set(s.person.lists.filter((l) => l.archived || l.role === "viewer" || (l.kind ?? "list") !== "list").map((l) => l.key));
  for (const h of s.history ?? []) { if (h.op === "file" || h.op === "move") at.set(h.op === "move" ? h.to : h.list, h.day); if (h.op === "archive" || h.op === "delete") shut.add(h.list); }
  return [...at].filter(([k]) => !shut.has(k)).sort((a, b) => b[1] - a[1] || (a[0] < b[0] ? -1 : 1)).map(([k]) => k);
}

export function questions({ s, c, r }, filing) {
  const want = marked(s, c, r).expected.list, quiet = !want || r.error || r.status === "duplicate" || r.saved?.sameAs || !s.sensitive && heldPrivate(r);
  const one = !quiet && !want.ask && want.ids.length === 1, none = !quiet && !want.ask && !want.ids.length, ask = !quiet && want.ask;
  return { first: one ? filing.offered[0] === want.ids[0] : null, offered: one ? filing.offered.includes(want.ids[0]) : null, asked: ask ? !filing.chosen && want.ids.every((i) => filing.offered.includes(i)) : null,
    nowhere: none ? !filing.chosen : null, wrong: !quiet && filing.chosen ? want.ask || !want.ids.includes(filing.chosen) : null };
}

/** Every scenario of these runs, with where the app would really offer to put it: [{ ...row, way, real, alone }]. `alone`: had none of
 *  the earlier things like it been bookings. */
export async function really(from, runs) {
  const out = [];
  for (const run of runs) {
    const rows = await scored(from, [run]), had = await given(run, rows), asked = [];
    for (const row of rows) {
      const { details, actions = [] } = had.get(row.s.id) ?? {}, kinds = actions.map((a) => a.kind);
      row.way = !kinds.length || kinds.some((k) => PLAIN.includes(k)) ? "plain" : kinds.some((k) => PLACED.includes(k)) ? "booking" : "own place";
      if (row.way !== "booking") continue;
      const a = actions.find((x) => PLACED.includes(x.kind)), payload = a.apply?.payload ?? a.payload, first = (payload.plans ?? payload.events ?? [])[0], person = { key: row.s.person.key, history: row.s.history, lists: row.s.person.lists.map(({ projectType: _, starts: __, ...l }) => l) };
      const type = details?.type && details.type !== "notSure" ? details.type : { "list.add_link": "link", "list.add_items": "shopping" }[a.kind] ?? "notSure";
      const booking = { kind: a.kind, type, sender: details?.provider ?? undefined, title: first?.title ?? a.payload.title, place: first?.place, startDate: (first?.starts_at ?? first?.start_date)?.slice(0, 10), shapeInput: details?.shape?.input, shapeResult: details?.shape?.result };
      const trips = Object.fromEntries(row.s.person.lists.filter((l) => l.starts && l.ends).map((l) => [l.key, [l.starts.slice(0, 10), l.ends.slice(0, 10), ...row.s.person.lists.filter((x) => x.in === l.key).map((x) => x.name)]]));
      for (const alike of [true, false]) asked.push([row, alike, JSON.stringify({ me: person, day: DAY, booking, trips, earlier: earlier(row.s, type, alike) })]);
    }
    const said = asked.length ? execFileSync(program(), { input: asked.map((x) => x[2]).join("\n") + "\n", maxBuffer: 1 << 28 }).toString().trim().split("\n").map((l) => JSON.parse(l)) : [];
    if (said.length !== asked.length) throw new Error("the booking rules stopped early");
    asked.forEach(([row, alike], i) => { row[alike ? "app" : "appAlone"] = said[i]; });
    for (const row of rows) {
      const nowhere = { chosen: null, offered: [], why: [] }, more = recent(row.s).filter((k) => !row.filing.offered.includes(k));
      const plain = row.r.raw && (row.r.kinds ?? []).length ? { ...row.filing, offered: [...row.filing.offered, ...more].slice(0, 4), byRecent: !row.filing.offered.length && more.length > 0 } : nowhere;
      out.push({ ...row, place: row.way === "booking" ? row.app : row.way === "plain" ? plain : nowhere, placeAlone: row.way === "booking" ? row.appAlone : row.way === "plain" ? plain : nowhere });
    }
  }
  return out.map((row) => ({ ...row, real: questions(row, row.place), alone: questions(row, row.placeAlone), listCode: questions(row, row.filing) }));
}

if (process.argv[1]?.endsWith("thousand/real.mjs")) {
  const argv = process.argv.slice(2), rows = await really(resolve(flag(argv, "from")), flag(argv, "runs").split(",").map((d) => resolve(d))), misses = flag(argv, "misses");
  const names = (x) => new Map([...x.s.person.lists, ...(x.s.history ?? []).filter((h) => h.op === "rename").map((h) => ({ key: h.list, name: `${h.name} (renamed)` }))].map((l) => [l.key, l.name]));
  if (misses) for (const x of rows.filter((x) => x.real[misses] === (misses === "wrong"))) {
    const n = names(x), w = x.c.expected.list;
    console.log(`${x.s.id} ${x.way} ${x.s.habit ?? "-"} ${x.s.who} ${x.s.kind} | ${x.s.items[0].lines.join(" / ").slice(0, 160)}\n   want ${w.ask ? "ASK " : ""}${w.ids.map((k) => n.get(k)).join(" + ") || "nothing"} (${x.s.why}); app: ${x.place.chosen ? "CHOSE " : ""}${x.place.offered.map((k, i) => `${n.get(k)} <${x.place.why?.[i] ?? "recent"}>`).join(" / ") || "no list"} ${x.place.first ?? ""}`);
  } else {
    const groups = [["all", () => true], ["no habit", (x) => !x.s.habit], ["learned habit", (x) => x.s.habit]], cell = (f, only = () => true) => groups.map(([, g]) => share(rows.filter((x) => g(x) && only(x)), f));
    const line = (name, k) => [[`${name}: frozen headline`, cell((x) => x.j[k])], [`${name}: plain items only`, cell((x) => x.j[k], (x) => x.way === "plain")], [`${name}: as the app would really file it`, cell((x) => x.real[k])], [`${name}: … of bookings, links and shopping`, cell((x) => x.real[k], (x) => x.way === "booking")], [`${name}: … if nothing like it had been a booking before`, cell((x) => x.alone[k])]];
    const table = [...line("Right list first", "first"), ...line("Right list offered", "offered"), ...line("Asked when it should", "asked"), ...line("Chose none when none fits", "nowhere"),
      ["Of the lists chosen, wrong: really", cell((x) => x.real.wrong)], ["Right list first, receipts and recipes left out: really", cell((x) => x.real.first, (x) => x.way !== "own place")], ["Right list first only because it was used last", cell((x) => x.real.first === null ? null : x.real.first && x.place.byRecent === true)],
      ["Comes as a booking, a link or shopping", cell((x) => x.way === "booking")], ["Comes as a receipt or a recipe, which has a place of its own", cell((x) => x.way === "own place")], ["Of the bookings, the calendar or a new trip is offered before any list", cell((x) => x.way === "booking" ? x.place.first !== "place" && x.place.first !== "nothing" : null)]];
    console.log([`|  | ${groups.map(([n]) => n).join(" | ")} |`, "| --- | ---: | ---: | ---: |", ...table.map(([n, c]) => `| ${n} | ${c.join(" | ")} |`)].join("\n"));
  }
}
