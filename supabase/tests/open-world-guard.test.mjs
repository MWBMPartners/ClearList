// UNI-09 (docs/clearlist-v2/ADDENDUM_UNIVERSAL.md): a never-before-seen thing must not need a category in code. This fails
// when somebody makes a kind of thing depend on code: an enum of types in the general schema or prompt, a branch on a type's
// or a label's words in a generic path, or a kind of thing written there as a value. Then it shows things nobody listed going
// through the server's rules and, in ios/ClearlistTests/OpenWorldVectors.json, through both phones' (OpenWorldTests.swift,
// OpenWorldTest.kt).
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { EXTRACT_DOMAINS } from "../functions/_shared/inbox/adapter.ts";
import { validateActionPayload } from "../functions/_shared/inbox/contract.ts";
import { placeholdered, prepareSource, SYSTEM_PROMPTS } from "../functions/_shared/inbox/prompts.ts";
import { conforms, SCHEMAS } from "../functions/_shared/inbox/schemas.ts";
import { readUnderstanding } from "../functions/_shared/inbox/understand.ts";
import { itemActions } from "../functions/inbox-worker/items.ts";

const root = new URL("../../", import.meta.url);
const read = (path) => readFileSync(new URL(path, root), "utf8");

const IOS = "ios/Clearlist/", ANDROID = "android/";
const CORE = `${ANDROID}core/features-logic/src/main/kotlin/com/mwbm/clearlist/core/featureslogic/`;
const DESIGN = `${ANDROID}core/designsystem/src/main/kotlin/com/mwbm/clearlist/core/designsystem/component/`;
const DETAIL = `${ANDROID}feature/itemdetail/src/main/kotlin/com/mwbm/clearlist/feature/itemdetail/`;
/** The paths every kind of thing goes through. The specialist readers (bookings, receipts, recipes, links) aren't among them. */
const GENERIC = [
  "supabase/functions/_shared/inbox/understand.ts", "supabase/functions/inbox-worker/items.ts",
  ...["UtilitiesListPurpose", "UtilitiesDestinationSuggest", "UtilitiesItemDetailsLayout", "UtilitiesItemDetailText", "UtilitiesItemDetailsStore",
    "ViewsItemDetails", "ViewsInboxItemReview", "ServicesInboxItemActions"].map((f) => `${IOS}${f}.swift`),
  ...["ListPurpose", "DestinationSuggest", "ItemDetailsLayout", "CurrencyOffers"].map((f) => `${CORE}${f}.kt`),
  ...["DetailText", "ReadingOffers"].map((f) => `${DESIGN}${f}.kt`),
  ...["ItemFactsSection", "ItemFactsEditor", "ItemFactsEditing"].map((f) => `${DETAIL}${f}.kt`),
  `${ANDROID}feature/inbox/src/main/kotlin/com/mwbm/clearlist/feature/inbox/InboxItemViews.kt`,
  `${ANDROID}core/data/src/main/kotlin/com/mwbm/clearlist/core/data/inbox/InboxItemActions.kt`,
];

/** Everything that is allowed to name a kind of thing, and why. Add to it only for a reason of the same sort. */
const ALLOWED = {
  // The general schema's closed lists. None of them says what a thing is.
  enums: {
    sensitive: null, // what must not be kept at all
    helper: ["none", ...["booking", "receipt", "recipe", "shopping_list", "invoice", "link"]], // the specialist readers
    "subjects.look": ["place", "event", "product", "document", "plant", "vehicle", "home", "food", "media", "note", "other"], // an icon, no more
    "subjects.fields.kind": null, "subjects.fields.basis": null, // how a value is typed and known
    "subjects.dates.role": null, "subjects.dates.basis": null, // what a date does
    "subjects.places.role": null, "subjects.places.basis": null,
    "subjects.actions": null, // what the app can do
    "change.what": null, // whether it tells of a change to something arranged before, whatever that thing is
  },
  // The nine old item types and the everyday words of the list kinds they file into.
  words: {
    DestinationSuggest: ["travel", "trip", "holiday", "event", "appointment", "shopping", "shop", "grocery", "receipt", "expense", "recipe", "link", "reading", "document"],
    // Words too wide to tell one list from another, and forms the stemmer must leave apart.
    ListPurpose: ["booking", "ticket", "shopping", "appointment"],
  },
  // The two prompt lines that name the specialist readers and what is never kept.
  promptLines: [/^- helper:/, /^- sensitive/],
};

/** Ordinary kinds of thing. A generic path has no business with any of them. */
const KINDS = `wine beer whisky coffee tea cheese paint tile wallpaper furniture sofa chair lamp shoe dress clothing watch jewellery
warranty insurance passport licence license visa medicine prescription vaccine pet dog cat horse car bike bicycle boat tyre
book novel film movie album song game toy gift voucher coupon ticket concert gig theatre museum restaurant hotel flight ferry
poster flyer leaflet parcel subscription bill invoice contract tenancy mortgage appliance boiler battery bulb seed
receipt recipe booking appointment shopping grocery travel holiday expense`.split(/\s+/);
const kind = (word) => KINDS.find((k) => word === k || word === `${k}s` || word === `${k}es`);

/** Code without its comments. */
const code = (source) => source.replace(/\/\*[\s\S]*?\*\//g, "").replace(/(^|[^:"'\\])\/\/(?!\/).*$/gm, "$1").replace(/^\s*\/\/.*$/gm, "");

/** A value that holds the reading's own words for what a thing is, however it is reached or normalised. */
const WORDS_OF_A_THING = String.raw`(?<![\w"])(?:type|label|concepts?|belongs|title|summary|typeName|thingType)\b(?![\w"])(?:\??\)|\??\.(?:lowercase|lowercased|toLowerCase|trim|trimmed)(?:\(\))?)*[?!]{0,2}`;
const LIT = String.raw`(?:"[^"\n]+"|'[^'\n]+')`;
const BRANCHES = [
  String.raw`${WORDS_OF_A_THING}\s*[!=]==?\s*${LIT}`,
  String.raw`${LIT}\s*[!=]==?\s*(?:[\w$]+[?!]?\.)*${WORDS_OF_A_THING}`,
  String.raw`\b(?:switch|when)\s*\(?\s*(?:[\w$]+[?!]?\.)*${WORDS_OF_A_THING}\s*\)?\s*\{`,
  String.raw`${WORDS_OF_A_THING}\.(?:includes|contains|hasPrefix|hasSuffix|startsWith|endsWith|matches|match|localizedCaseInsensitiveContains)\(\s*(?:${LIT}|/|Regex)`,
  String.raw`(?:/[^/\n]+/[a-z]*\.(?:test|exec)|Regex\([^)\n]*\)\.(?:matches|containsMatchIn))\([^)\n]*${WORDS_OF_A_THING}`,
  String.raw`(?:\[[^\]\n]*${LIT}[^\]\n]*\]|(?:listOf|setOf|Set)\([^)\n]*${LIT}[^)\n]*\))\)?\.(?:includes|contains|has)\((?:[\w$]+[?!]?\.)*${WORDS_OF_A_THING}`,
  String.raw`${WORDS_OF_A_THING}\s+!?in\s+(?:listOf|setOf)\(`,
  String.raw`\b[A-Z][A-Z_]{2,}\[\s*(?:[\w$]+[?!]?\.)*${WORDS_OF_A_THING}\s*\]`,
].map((p) => new RegExp(p, "g"));

/** What `source` (of the file `path`) does that ties a kind of thing to code. */
export function slips(path, source) {
  const text = code(source).replace(/typeof [\w.?[\]]+\s*[!=]==?\s*"\w+"/g, "");
  const allowed = Object.entries(ALLOWED.words).find(([file]) => path.includes(file))?.[1] ?? [];
  const found = BRANCHES.flatMap((re) => [...text.matchAll(re)].map((m) => `branches on what a thing is: ${m[0]}`));
  const named = (word) => { const w = word.trim().toLowerCase(); if (kind(w) && !allowed.includes(w)) found.push(`names a kind of thing: ${word}`); };
  // A literal that is just the word, an enum case, or an object key.
  for (const m of text.matchAll(/"([^"\n\\]{3,30})"|'([^'\n\\]{3,30})'|`([^`\n$]{3,30})`/g)) named(m[1] ?? m[2] ?? m[3]);
  for (const m of text.matchAll(/\bcase\s+\.?([a-z]+)\b|[{,]\s*([a-z]+)\s*:\s*["'[{]/g)) named(m[1] ?? m[2]);
  // Words inside a pattern that is matched against text.
  for (const m of text.matchAll(/(?:Regex\(\s*"|=\s*\/|\(\s*\/)([^"/\n]+)/g)) for (const w of m[1].split(/[^A-Za-z]+/)) named(w);
  return found;
}

test("no generic path branches on a kind of thing, or names one", () => {
  for (const path of GENERIC) assert.deepEqual(slips(path, read(path)), [], path);
});

test("the guard sees a slip and leaves ordinary code alone", () => {
  const at = "x/ItemDetailsLayout.kt";
  for (const slip of [
    `if (type === "wine label") {}`, `when (capture.type?.lowercase()) { "a" -> 1 }`, `if facts.type?.lowercased().contains("warran") == true {}`,
    `["plant", "tile"].contains(field.label)`, `val icons = mapOf("wine" to "bottle")`, `if (subject.belongs.includes("garage")) {}`,
    `case paint`, `const RE = /\\b(?:paint|tile)\\b/;`, `if ("loan slip" == s.type) {}`, `ICONS[facts.type]`,
  ]) assert.notEqual(slips(at, slip).length, 0, slip);
  for (const fine of [
    `// a wine label is one example`, `if (typeof raw.title === "string") {}`, `if (part === "type") {}`, `if (facts.type == null) {}`,
    `val words = "Move it to another list"`, `if (title == "") {}`, `Text("Book by")`, `if (field.kind == "money") {}`, `label = stringResource(R.string.details_type)`,
  ]) assert.deepEqual(slips(at, fine), [], fine);
});

test("the general schema has no list of types, and type, label and belongs are free text", () => {
  const found = {};
  const walk = (schema, path) => {
    if (schema.enum) found[path] = schema.enum;
    for (const [key, child] of Object.entries(schema.properties ?? {})) walk(child, path ? `${path}.${key}` : key);
    if (schema.items) walk(schema.items, path);
  };
  walk(SCHEMAS.understand, "");
  assert.deepEqual(Object.keys(found).sort(), Object.keys(ALLOWED.enums).sort(), "a closed list was added or removed");
  for (const [path, values] of Object.entries(ALLOWED.enums)) if (values) assert.deepEqual([...found[path]].sort(), [...values].sort(), path);
  assert.ok(EXTRACT_DOMAINS.every((d) => ALLOWED.enums.helper.includes(d)), "a specialist reader was added: say why in ALLOWED");
  const subject = SCHEMAS.understand.properties.subjects.items.properties;
  for (const free of [subject.type, subject.title, subject.fields.items.properties.label, subject.belongs.items, subject.concepts.items]) assert.deepEqual(free, { type: "string" });
});

test("the general prompt lists no types to choose from", () => {
  const lines = SYSTEM_PROMPTS.understand.split("\n").filter((l) => !ALLOWED.promptLines.some((re) => re.test(l.trim())));
  for (const line of lines) {
    for (const word of line.toLowerCase().split(/[^a-z]+/)) assert.ok(!kind(word), `the prompt names a kind of thing: ${line}`);
    if (/^\s*- (?:type|label|belongs):/.test(line)) assert.doesNotMatch(line, /one of|choose from|must be|either/i, line);
  }
});

// ---------------------------------------------------------------- things nobody listed

const VECTORS = JSON.parse(read("ios/ClearlistTests/OpenWorldVectors.json"));
const empty = { title: "", type: "", look: "other", concepts: [], summary: "", fields: [], dates: [], places: [], links: [], missing: [], contradictions: [], actions: [] };
const id = (n) => `00000000-0000-4000-8000-0000000000${String(n).padStart(2, "0")}`;

test("things nobody listed are kept as they are said, and unclear ones claim nothing", () => {
  assert.ok(VECTORS.filter((v) => v.saved.title).length >= 4 && VECTORS.filter((v) => !v.saved.title).length >= 2);
  for (const [n, v] of VECTORS.entries()) {
    const reply = { sensitive: "none", helper: "none", subjects: v.reply.map((s) => ({ ...empty, ...s })) };
    assert.equal(conforms(reply, SCHEMAS.understand), null, v.name);
    const input = { capturedAt: "2026-12-18T10:00:00Z", timeZone: "Europe/London", locale: "en-GB", structured: null, kind: "text", url: null, title: null, file: null, text: v.text };
    const source = prepareSource(input);
    const { understanding } = readUnderstanding(reply, { haystack: source.hasText ? source.evidence : null, locale: "en-GB", map: placeholdered(source, [], true).map, url: null });
    const [row, ...more] = itemActions(understanding, { item: null }, { import: { id: id(n), captured_at: input.capturedAt }, actions: [] }, [], () => id(n + 50));
    assert.equal(more.length, 0, v.name);
    assert.equal(row.kind, "item.save");
    assert.equal(row.state, "proposed", "always for the person to review");
    assert.ok(validateActionPayload("item.save", row.payload).ok, v.name);
    const { source: _, ...facts } = row.payload.facts;
    assert.deepEqual({ ...(row.payload.title ? { title: row.payload.title } : {}), facts }, v.saved, v.name);
    assert.deepEqual(understanding.subjects[0]?.belongs ?? [], v.belongs ?? [], v.name);
  }
});
