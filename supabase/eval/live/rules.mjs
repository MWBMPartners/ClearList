// The apps' shared rules, run on this Mac: which places a capture is offered, and which reminders it gets. The rules are
// the iPhone app's Swift files, compiled as ios/scripts/check-item-facts.sh compiles them. A checkout without them
// (they arrive with the uni-rules work) has no runner, and the report then says "not measured".

import { execFileSync, spawn } from "node:child_process";
import { createHash } from "node:crypto";
import { existsSync, mkdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { createInterface } from "node:readline";
import { fileURLToPath } from "node:url";
import { HOME } from "./spend.mjs";

const IOS = fileURLToPath(new URL("../../../ios/", import.meta.url));
/** The rules' own files, as the script that checks them names them: a file they come to need is then needed here too. */
function sources(ios) {
  const script = join(ios, "scripts/check-item-facts.sh");
  return existsSync(script) ? [...readFileSync(script, "utf8").matchAll(/"\$ios_root\/(Clearlist\/\w+\.swift)"/g)].map((m) => m[1]) : [];
}

/** { ask(question) → answer, close() }, or null when this checkout has no such rules. `ios` is another checkout's folder. */
export function openRules({ ios = IOS, cache = join(HOME, "rules") } = {}) {
  const files = [...sources(ios), "scripts/UniversalAnswers.swift"].map((f) => join(ios, f));
  if (!files.every(existsSync) || !/enum ListPurposeAnswer\b/.test(readFileSync(files.at(-1), "utf8"))) return null;
  files.push(fileURLToPath(new URL("RulesLine.swift", import.meta.url)));
  const digest = createHash("sha256");
  for (const f of files) digest.update(readFileSync(f));
  const program = join(cache, digest.digest("hex").slice(0, 16));
  if (!existsSync(program)) {
    mkdirSync(cache, { recursive: true });
    try { execFileSync("xcrun", ["swiftc", "-parse-as-library", "-swift-version", "5", "-default-isolation", "MainActor", "-O", "-module-cache-path", join(cache, "ModuleCache"), ...files, "-o", program],
      { stdio: ["ignore", "ignore", "pipe"] }); } catch (e) { throw new Error(`the filing rules in ${ios} don't compile:\n${String(e.stderr).slice(0, 1500)}`, { cause: e.status }); }
  }
  const child = spawn(program, [], { stdio: ["pipe", "pipe", "ignore"] });
  const waiting = [];
  createInterface({ input: child.stdout }).on("line", (line) => waiting.shift()?.ok(JSON.parse(line)));
  child.on("exit", () => { for (const w of waiting.splice(0)) w.no(new Error("the shared rules stopped")); });
  return {
    ask: (question) => new Promise((ok, no) => { waiting.push({ ok, no }); child.stdin.write(`${JSON.stringify(question)}\n`); }),
    close: () => child.stdin.end(),
  };
}

const KIND = { group: "group", project: "project", trip: "trip" };

/** What the app would ask about one described subject, for a made-up person's lists. */
export function question(person, subject, { startedFrom = null, now, zone }) {
  const id = (key) => person.listIds.get(key);
  const lists = (person.lists ?? []).map((l) => ({
    id: id(l.key), name: l.name, purpose: l.purpose, about: l.about, type: l.type, lastDay: l.ends?.slice(0, 10), kind: KIND[l.kind] ?? "list", groupId: person.lists.find((x) => x.key === l.in)?.kind === "group" ? id(l.in) : undefined,
    archived: l.archived === true, shared: l.by !== undefined || (l.shared ?? []).length > 0, editable: l.role !== "viewer", items: [
      // What was filed there before is in it, with what it is, as the app keeps it.
      ...(person.past ?? []).filter((p) => p.list === l.key).map((p) => ({ title: p.title, type: p.type, concepts: p.concepts, belongs: p.belongs, chosen: true })),
      ...(l.items ?? []).map((i) => ({ title: typeof i === "string" ? i : i.name })),
    ],
  }));
  const from = person.lists?.find((l) => l.key === startedFrom);
  const today = now.slice(0, 10);
  return {
    places: {
      lists, facts: subject.facts, title: subject.title ?? undefined, belongs: subject.belongs, today, account: person.id,
      ...(from ? { startedIn: { calendar: false, kind: KIND[from.kind] ?? "list", id: id(from.key) } } : {}),
      ...(person.past?.length ? { learn: person.past.map((p) => ({ account: person.id, meaning: { title: p.title, type: p.type, concepts: p.concepts ?? [], confirmed: true },
        choice: { calendar: false, kind: KIND[person.lists.find((l) => l.key === p.list)?.kind] ?? "list", id: id(p.list) }, day: p.day ?? today, times: p.times ?? 1 })) } : {}),
    },
    // Every reminder the person could have had, so one on a date that mustn't have any shows.
    dates: { facts: subject.facts, settings: { on: true }, now: now.slice(0, 16).replace(/Z?$/, "Z"), zone },
  };
}
