// Writes ios/ClearlistTests/FilingLearningScenarios.json: made-up people who file things over simulated weeks, for the
// learning tests on both phones (iOS FilingLearningRunner.swift, Android FilingLearningTest.kt), which drive the apps' own
// learning code and storage from it and must agree.   node supabase/eval/learning/make.mjs [--check]
//
// Everything is drawn from words.mjs with a seeded generator, so the file is the same every time; --check fails when the
// file on disk isn't what this makes. `tuning` people may be looked at while the rules are worked on. `assert` people share
// no topic, list name or thing with them: the floors in the file are measured on them, and nobody tunes on them.
import { readFileSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { ASSERT, OTHER, TUNING } from "./words.mjs";

const OUT = fileURLToPath(new URL("../../../ios/ClearlistTests/FilingLearningScenarios.json", import.meta.url));
export const CHECKPOINTS = [0, 5, 10, 20, 50];
/** How often the person puts a thing somewhere other than where things like it go: a slip, or a one-off. */
const ODD_EVERY = 12;
const START_DAY = 20454; // 2026-01-01, as days since 1970

function rng(seed) {
  let h = 2166136261;
  for (const ch of seed) { h ^= ch.codePointAt(0); h = Math.imul(h, 16777619); }
  let a = h >>> 0;
  return () => { a = (a + 0x6D2B79F5) >>> 0; let t = Math.imul(a ^ (a >>> 15), 1 | a); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
}
/** A list's id, the same on both phones: the order of two lists that fit equally is by id. */
const uuid = (key) => { const r = rng(`id/${key}`), hex = (n) => Array.from({ length: n }, () => Math.floor(r() * 16).toString(16)).join(""); return `${hex(8)}-${hex(4)}-4${hex(3)}-8${hex(3)}-${hex(12)}`; };
const pick = (r, all, n) => { const pool = [...all], out = []; while (out.length < n && pool.length) out.push(pool.splice(Math.floor(r() * pool.length), 1)[0]); return out; };

/** One thing of a topic as a reading would give it: the wording differs every time, as a model's does. */
function thing(words, title, r) {
  const belongs = pick(r, words.belongs, 2 + Math.floor(r() * 2));
  // A looser word comes among them, never first.
  for (const wide of pick(r, words.wide, 1 + Math.floor(r() * 2))) belongs.splice(1 + Math.floor(r() * belongs.length), 0, wide);
  return { title, type: pick(r, words.types, 1)[0], concepts: pick(r, words.concepts, 4), belongs };
}

// name, topic, how often it is used (0: never), then purpose, type, kind, shared. A list with no topic is the person's own business.
const L = (name, topic, use, more = {}) => ({ name, topic, use, ...more });
const PEOPLE = [
  // ── tuning ──
  { key: "t-ada", set: "tuning", words: TUNING, about: "plain names, purposes written", lists: [
    L("Gigs", "gigs", 5, { purpose: "Concerts and bands to see" }), L("Recipes", "recipes", 4, { purpose: "Things to cook" }), L("Garden", "garden", 3, { purpose: "Jobs and plants for the garden" }),
    L("Bills", "bills", 3, { purpose: "Household bills and renewals" }), L("Books", "books", 2, { purpose: "To read" }), L("Gift ideas", "gifts", 2), L("Bike", "bike", 0, { purpose: "Looking after the bike" }), L("Health", "health", 0)] },
  { key: "t-bo", set: "tuning", words: TUNING, about: "names of their own, nothing written about them", lists: [
    L("Noisy nights", "gigs", 5), L("Sit in the dark", "theatre", 4), L("Sunday pot thing", "recipes", 4), L("Fork-worthy", "restaurants", 3), L("Shelf guilt", "books", 2),
    L("Paperwork goblin", "bills", 2), L("Mothball", "pets", 1), L("Two wheels", "bike", 0), L("Quacks", "health", 0)] },
  { key: "t-cy", set: "tuning", words: TUNING, about: "a mix, two shared lists, lookalike pairs", lists: [
    L("Out out", "gigs", 4, { purpose: "Bands" }), L("Stage stuff", "theatre", 4, { shared: true }), L("Back room, finally", "room", 4, { kind: "project", purpose: "Turning the spare room into a study" }),
    L("Shed & mud", "garden", 3), L("Presents (don't look)", "gifts", 3, { type: "gift" }), L("Eat here", "restaurants", 2, { shared: true }), L("Cook this", "recipes", 2), L("Vet etc", "pets", 0), L("Body MOT", "health", 0, { purpose: "Appointments and prescriptions" })] },
  { key: "t-es", set: "tuning", language: "es", words: OTHER.es, about: "Spanish, a mix of names", lists: [
    L("Conciertos", "conciertos", 4), L("Los domingos", "recetas", 4), L("Papeleo", "facturas", 3, { purpose: "Facturas y trámites" }), L("El huerto", "jardin", 2), L("Sorpresas", "regalos", 0)] },
  // ── assertion: never tuned on ──
  { key: "a-dee", set: "assert", words: ASSERT, about: "plain names, purposes written", lists: [
    L("Watch list", "films", 5, { purpose: "Films and series to watch" }), L("Days out", "outings", 4, { purpose: "Museums and walks" }), L("Clothes", "clothes", 3, { purpose: "Things to buy, and sizes" }),
    L("Car", "car", 3), L("Courses", "courses", 2, { purpose: "Classes to join" }), L("School", "school", 2), L("Warranties & manuals", "appliances", 0), L("Packing", "packing", 0, { type: "packing" })] },
  { key: "a-eli", set: "assert", words: ASSERT, about: "names of their own, nothing written about them", lists: [
    L("Sofa queue", "films", 5), L("Go and look", "outings", 4), L("Wardrobe gaps", "clothes", 4), L("Things with plugs", "appliances", 3), L("Bertha", "car", 2),
    L("Night school", "courses", 2), L("Hands busy", "crafts", 1), L("Corkscrew", "drinks", 0), L("Beans", "money", 0)] },
  { key: "a-fay", set: "assert", words: ASSERT, about: "names of their own with a purpose written, two shared lists", lists: [
    L("Small people HQ", "school", 5, { purpose: "School letters and dates", shared: true }), L("After the bell", "clubs", 4, { purpose: "Clubs and lessons", shared: true }), L("Glue gun", "crafts", 3, { purpose: "Craft supplies" }),
    L("The usual suitcase", "packing", 3, { purpose: "What to pack" }), L("Cellar", "drinks", 2, { purpose: "Wine and drinks to try" }), L("Grown-up maths", "money", 2, { purpose: "Tax, savings and pensions" }),
    L("Rattletrap", "car", 0, { purpose: "The car" }), L("Lumps", "clothes", 0)] },
  { key: "a-gus", set: "assert", words: ASSERT, about: "lookalike lists and no help from names", lists: [
    L("Hmm", "school", 4), L("Hmm 2", "clubs", 4), L("Ledger", "money", 3), L("Drawer of doom", "appliances", 3), L("Saturdays", "outings", 3), L("Mondays", "courses", 2), L("Zzz", "films", 0), L("Boot", "car", 0)] },
  { key: "a-hal", set: "assert", words: ASSERT, about: "many lists, a few filings in each", lists: [
    L("Telly", "films", 2), L("Out and about", "outings", 2), L("Threads", "clothes", 2), L("White goods", "appliances", 2), L("Class of 4B", "school", 2), L("Kid taxi", "clubs", 2),
    L("Motor", "car", 2), L("Learn a thing", "courses", 2), L("Making", "crafts", 2, { purpose: "Yarn, clay and ink" }), L("Bag", "packing", 2), L("Glass", "drinks", 0), L("Pennies", "money", 0)] },
  { key: "a-de", set: "assert", language: "de", words: OTHER.de, about: "German, a mix of names", lists: [
    L("Flimmerkiste", "filme", 4), L("Raus hier", "ausfluege", 4, { purpose: "Ausflüge und Museen" }), L("Kleiderschrank", "kleidung", 3), L("Stecker", "geraete", 2), L("Kurse", "kurse", 0)] },
];

function person(p) {
  const r = rng(p.key), lists = p.lists.map((l, i) => {
    const { name, topic, use, ...more } = l;
    return { key: `${p.key}-l${i + 1}`, id: uuid(`${p.key}-l${i + 1}`), name, ...more, items: use > 0 || i % 2 ? p.words[topic].seeds : [], topic, use };
  });
  const used = lists.filter((l) => l.use > 0), total = used.reduce((n, l) => n + l.use, 0);
  const next = new Map(), things = {}, filings = [];
  const make = (list, id, title) => { things[id] = thing(p.words[list.topic], title, rng(`${p.key}/${id}`)); return id; };
  const last = CHECKPOINTS.at(-1);
  for (let n = 0; n < last; n++) {
    // The first few go round every used list once, so each has been used early; then by how much each is used.
    let at = r() * total, list = n < used.length ? used[n] : used.find((l) => (at -= l.use) < 0) ?? used[0];
    const titles = p.words[list.topic].titles, count = next.get(list.key) ?? 0, title = titles[count % (titles.length - 3)];
    next.set(list.key, count + 1);
    const id = make(list, `${list.key}-f${count + 1}`, title);
    const odd = n >= used.length && n % ODD_EVERY === ODD_EVERY - 1;
    const to = odd ? pick(r, used.filter((l) => l.key !== list.key), 1)[0] : list;
    filings.push({ thing: id, list: to.key, ...(odd ? { odd: true, usual: list.key } : {}) });
  }
  // What is asked at each checkpoint: three things per list that are never filed, the unused lists' among them.
  const probes = lists.flatMap((list) => p.words[list.topic].titles.slice(-3).map((title, i) => ({ thing: make(list, `${list.key}-p${i + 1}`, title), list: list.key })));
  return { key: p.key, set: p.set, about: p.about, ...(p.language ? { language: p.language } : {}), startDay: START_DAY,
    lists: lists.map(({ topic: _, use, ...l }) => ({ ...l, used: use > 0 })), things, filings, probes };
}

// ── single behaviours, step by step. Things here are written out so each case reads on its own. ──
const T = (title, type, concepts, belongs) => ({ title, type, concepts, belongs });
const kiln = (n) => T(["Glaze test tiles", "Stoneware clay", "Kiln shelf wash", "Throwing ribs", "Underglaze pencils", "Bat pins", "Slip trailer", "Trimming tools"][n], "pottery supply", ["pottery", "clay", "ceramics", "studio"], ["pottery", "ceramics", "craft supplies"]);
const jab = (n) => T(["Flu jab", "Dentist check-up", "Eye test", "Physio", "Blood test", "Hearing test"][n], "medical appointment", ["appointment", "clinic", "health", "check-up"], ["health", "medical appointments", "appointments"]);
const lists = (...all) => all.map(([key, name, more = {}]) => ({ key, id: uuid(`case/${key}/${name}`), name, items: [], ...more }));
const file = (id, thing, list) => ({ op: "file", id, thing, list });
const expect = (label, thing, want) => ({ op: "expect", label, thing, ...want });

const CASES = [
  { name: "a list with a name of its own is found after one filing, and may be marked after three",
    lists: lists(["q", "Quacks"], ["j", "Jobs"], ["s", "Shed"]),
    steps: [expect("day one: nothing says so", jab(0), { first: null }), file("a", jab(1), "q"), expect("after one it is offered first", jab(0), { first: "q", preselect: false }),
      file("b", jab(2), "q"), file("c", jab(3), "q"), expect("after three it may be marked", jab(0), { first: "q", preselect: true })] },
  { name: "one odd filing doesn't flip a habit",
    lists: lists(["q", "Quacks"], ["j", "Jobs"]),
    steps: [file("a", jab(1), "q"), file("b", jab(2), "q"), file("c", jab(3), "q"), file("d", jab(4), "j"), expect("the habit holds", jab(0), { first: "q" })] },
  { name: "a change of habit is followed",
    lists: lists(["q", "Quacks"], ["n", "New surgery"]),
    steps: [file("a", jab(1), "q"), file("b", jab(2), "q"), file("c", jab(3), "q"), { op: "days", n: 30 }, file("d", jab(4), "n"), file("e", jab(5), "n"), file("f", jab(0), "n"), file("g", jab(1), "n"),
      expect("the new place comes first", jab(2), { first: "n" })] },
  { name: "a correction outweighs an earlier guess",
    lists: lists(["g", "Garden", { purpose: "Pots and plants" }], ["k", "Kiln club"]),
    steps: [expect("pots: the name's word wins at first", T("Terracotta glaze pots", "pottery supply", ["pottery", "glaze", "pots"], ["pottery", "pots", "ceramics"]), { first: "g" }),
      file("a", kiln(0), "g"), { op: "move", filing: "a", to: "k" }, file("b", kiln(1), "k"),
      expect("after the person moved it, the list they chose leads", kiln(2), { first: "k" })] },
  { name: "moving saved things to another list teaches where things like them go, once each",
    lists: lists(["q", "Quacks"], ["n", "New surgery"]),
    steps: [file("a", jab(1), "q"), file("b", jab(2), "q"), file("c", jab(3), "q"), expect("the habit, before", jab(0), { first: "q", preselect: true }),
      { op: "move", filing: "a", to: "n" }, expect("one move is one odd choice", jab(0), { first: "q" }),
      { op: "move", filing: "b", to: "n" }, { op: "move", filing: "c", to: "n" },
      expect("three moves are a change of habit", jab(0), { first: "n", preselect: true })] },
  { name: "undoing a move takes back what it taught",
    lists: lists(["q", "Quacks"], ["n", "New surgery"]),
    steps: [file("a", jab(1), "q"), file("b", jab(2), "q"), file("c", jab(3), "q"),
      { op: "move", filing: "a", to: "n" }, { op: "move", filing: "b", to: "n" }, { op: "move", filing: "c", to: "n" },
      { op: "unmove", filing: "c", to: "q" }, { op: "unmove", filing: "b", to: "q" }, { op: "unmove", filing: "a", to: "q" },
      expect("nothing is chosen for the place the moves were taken back from", jab(0), { first: "q" }),
      { op: "expectNoRule", list: "n" }] },
  { name: "two lists that look alike are told apart by what was filed in each",
    lists: lists(["a", "Hmm"], ["b", "Hmm 2"]),
    steps: [file("1", jab(1), "a"), file("2", jab(2), "a"), file("3", kiln(0), "b"), file("4", kiln(1), "b"), expect("health goes to the first", jab(0), { first: "a" }), expect("pottery goes to the second", kiln(2), { first: "b" })] },
  { name: "a renamed list keeps what was learned",
    lists: lists(["q", "Quacks"], ["j", "Jobs"]),
    steps: [file("a", jab(1), "q"), file("b", jab(2), "q"), file("c", jab(3), "q"), { op: "rename", list: "q", name: "Pill box" }, expect("still first", jab(0), { first: "q" })] },
  { name: "an archived list is never offered, and is offered again when it comes back",
    lists: lists(["q", "Quacks"], ["j", "Jobs"]),
    steps: [file("a", jab(1), "q"), file("b", jab(2), "q"), file("c", jab(3), "q"), { op: "archive", list: "q", archived: true }, expect("gone from the offers", jab(0), { absent: ["q"], preselect: false }),
      { op: "archive", list: "q", archived: false }, expect("back", jab(0), { first: "q" })] },
  { name: "a deleted list is never offered and nothing is chosen in its place",
    lists: lists(["q", "Quacks"], ["j", "Jobs"]),
    steps: [file("a", jab(1), "q"), file("b", jab(2), "q"), file("c", jab(3), "q"), { op: "delete", list: "q" }, expect("not offered, nothing marked", jab(0), { absent: ["q"], preselect: false })] },
  { name: "a shared list is offered and never marked: others would see it",
    lists: lists(["q", "Family health", { shared: true }], ["j", "Jobs"]),
    steps: [file("a", jab(1), "q"), file("b", jab(2), "q"), file("c", jab(3), "q"), file("d", jab(4), "q"), expect("first, not marked", jab(0), { first: "q", preselect: false })] },
  { name: "what was learned survives a relaunch",
    lists: lists(["q", "Quacks"], ["j", "Jobs"]),
    steps: [file("a", jab(1), "q"), file("b", jab(2), "q"), file("c", jab(3), "q"), { op: "relaunch" }, expect("the same after starting again", jab(0), { first: "q", preselect: true })] },
  { name: "Forget What You've Learned forgets, and keeps a rule the person wrote",
    lists: lists(["q", "Quacks"], ["j", "Jobs"], ["k", "Kiln club"]),
    steps: [file("a", jab(1), "q"), file("b", jab(2), "q"), file("c", jab(3), "q"), { op: "writeRule", words: "pottery", list: "k" }, { op: "clear" },
      { op: "expectEmpty", label: "no learned rule and no choice is left", learned: true, chosen: true }, expect("what is in the list still brings it first", jab(0), { first: "q" }),
      expect("the written rule still files", kiln(0), { first: "k", reason: "rule" })] },
  { name: "signing out forgets everything on the phone; another account never sees it",
    lists: lists(["q", "Quacks"], ["j", "Jobs"]),
    steps: [file("a", jab(1), "q"), file("b", jab(2), "q"), file("c", jab(3), "q"), { op: "account", key: "someone-else" }, { op: "expectEmpty", label: "another account starts with nothing", learned: true, stored: true },
      { op: "account", key: "me" }, expect("their own is still there", jab(0), { preselect: true }), { op: "signOut" }, { op: "expectEmpty", label: "nothing is left on the phone", learned: true, stored: true }] },
  { name: "undo unlearns",
    lists: lists(["q", "Quacks"], ["j", "Jobs"]),
    steps: [file("a", jab(1), "q"), file("b", jab(2), "q"), file("c", jab(3), "q"), { op: "undo", filing: "c" }, { op: "undo", filing: "b" }, { op: "undo", filing: "a" },
      expect("as on day one", jab(0), { first: null, preselect: false }), { op: "expectEmpty", label: "no learned rule and no choice is left", learned: true, chosen: true }] },
  { name: "nothing is marked on one filing, on a thin reading, or when two lists fit as well",
    lists: lists(["q", "Quacks"], ["j", "Jobs"], ["h", "Health", { purpose: "Appointments" }], ["m", "Medical", { purpose: "Appointments" }]),
    steps: [file("a", kiln(1), "q"), expect("one filing", kiln(0), { preselect: false }),
      expect("two lists the person wrote the same of", jab(0), { preselect: false, offered: ["h", "m"] }),
      expect("a reading with nothing to go on", T("IMG_2041", null, [], []), { preselect: false })] },
  { name: "what an item was kept under is learned with it, in the person's own language",
    lists: lists(["p", "Pastillero"], ["c", "Cosas"]),
    steps: [file("a", T("Vacuna de la gripe", "cita médica", ["cita", "clínica", "salud"], ["salud", "citas médicas"]), "p"), file("b", T("Revisión dental", "cita médica", ["cita", "dentista", "salud"], ["citas médicas", "salud"]), "p"),
      expect("the next health thing goes there", T("Análisis de sangre", "resultado de análisis", ["análisis", "laboratorio"], ["salud", "médico"]), { first: "p" })] },
  { name: "learned choices lapse after half a year without use",
    lists: lists(["q", "Quacks"], ["j", "Jobs"]),
    steps: [file("a", jab(1), "q"), file("b", jab(2), "q"), file("c", jab(3), "q"), { op: "days", n: 200 }, { op: "expectEmpty", label: "no rule is in force", learned: true },
      expect("what is in the list still brings it first", jab(0), { first: "q" })] },
];

/** The least an `assert` person's figures may be, and the most wrong marks. Measured once on them, then fixed: see the README. */
const FLOORS = JSON.parse(readFileSync(new URL("floors.json", import.meta.url), "utf8"));

const text = `${JSON.stringify({ v: 1, note: "Made by supabase/eval/learning/make.mjs. Don't edit by hand.", checkpoints: CHECKPOINTS, floors: FLOORS, people: PEOPLE.map(person), cases: CASES }, null, 1)}\n`;
if (process.argv.includes("--check")) {
  if (readFileSync(OUT, "utf8") !== text) { console.error("FilingLearningScenarios.json is not what make.mjs makes: run it again"); process.exit(1); }
} else { writeFileSync(OUT, text); console.log(`${OUT}: ${PEOPLE.length} people, ${CASES.length} cases, ${(text.length / 1024).toFixed(0)} KB`); }
