// A folder of test images and what each should give (README.md). The expected results are the open-ended bank's own
// (eval/open/format.mjs), so its scorer reads them unchanged; the rest says which picture, which person and how hard it is.

import { readFile } from "node:fs/promises";
import { basename, join } from "node:path";

const MIME = { png: "image/png", jpg: "image/jpeg", jpeg: "image/jpeg", heic: "image/heic", heif: "image/heif", pdf: "application/pdf" };
export const mimeOf = (name) => MIME[name.split(".").pop().toLowerCase()] ?? null;
const plain = (name) => typeof name === "string" && basename(name) === name && !name.startsWith(".");
const strings = (v) => Array.isArray(v) && v.every((s) => typeof s === "string" && s !== "");

/** Checks a cases file against its accounts; every case with its defaults filled in. */
export function readCases(file, people) {
  if (file?.v !== 1 || !Array.isArray(file.cases) || !file.cases.length) throw new Error("a cases file is { v: 1, cases: [...] }");
  const seen = new Set();
  return file.cases.map((c) => {
    const no = (why) => { throw new Error(`${c.id}: ${why}`); };
    if (!/^[\w-]{1,60}$/.test(c.id ?? "") || seen.has(c.id)) no("a case needs an id of its own");
    const person = people.get(c.person);
    if (!person) no("an unknown person");
    for (const name of [c.image, c.ocr, c.redacted].filter((n) => n !== undefined)) if (!plain(name)) no("files are named without a folder");
    if (!mimeOf(c.image ?? "")) no("not a picture the app can send");
    for (const key of [c.after ?? []].flat()) if (!seen.has(key)) no(`it comes after ${key}, which must be earlier in the file`);
    const e = c.expected ?? {};
    const list = e.list ? { ask: Boolean(e.list.ask), ids: e.list.ids ?? [] } : null;
    for (const key of [...(list?.ids ?? []), ...(c.startedFrom ? [c.startedFrom] : [])]) if (!person.listIds.has(key)) no(`an unknown list ${key}`);
    for (const x of [e.forbidden, e.forbiddenActions, e.mustNotState, c.private, c.personal]) if (x !== undefined && !strings(x)) no("a list of words is unreadable");
    seen.add(c.id);
    return {
      id: c.id, person: c.person, image: c.image, ocr: c.ocr ?? null, redacted: c.redacted ?? null, startedFrom: c.startedFrom ?? null, after: [c.after ?? []].flat(),
      locale: c.locale ?? person.locale, timeZone: c.timeZone ?? person.timeZone, now: c.now ?? null, mock: c.mock ?? {},
      quality: c.quality ?? "unknown", difficulty: [c.difficulty ?? []].flat(), private: c.private ?? [], personal: c.personal ?? [], sensitive: c.sensitive === true, injected: c.injected === true,
      // What eval/open/score.mjs reads.
      split: "live", tags: [c.difficulty ?? []].flat(), channel: "photoText", language: c.language ?? "unknown",
      input: {
        text: c.text ?? "", code: c.code ?? null, location: null, existing: c.existing ?? [],
        account: { id: c.person, lists: (person.lists ?? []).map((l) => ({ id: l.key, name: l.name, shared: l.by !== undefined || (l.shared ?? []).length > 0 })) },
      },
      expected: {
        abstain: e.abstain === true,
        subjects: (e.subjects ?? []).map((s) => ({
          about: s.about ?? [], details: s.details ?? [], places: s.places ?? [],
          dates: (s.dates ?? []).map((d) => ({ end: null, remind: false, guessOnly: false, optional: false, ...d, roles: d.roles ?? ["unknown"] })),
        })),
        list, verifiedPlace: null, match: e.match ?? null, statuses: ["saved", "todo", ...(e.statuses ?? [])],
        forbidden: e.forbidden ?? [], forbiddenActions: e.forbiddenActions ?? [], mustNotState: e.mustNotState ?? [],
      },
    };
  });
}

export async function loadFolder(dir, people) {
  const cases = readCases(JSON.parse(await readFile(join(dir, "cases.json"), "utf8")), people);
  return cases.map((c) => ({ ...c, dir }));
}
