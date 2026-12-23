// Identity documents read by their layout (docs/gdpr/PII_LAYER.md, "Identity documents"). A licence, an identity card or
// a passport prints its fields by number ("3. 11.03.1976 LEEDS") or with the label on the line above, often in two
// languages, so no word such as "born" stands beside a birth date, and a phone's reader may misread a character. Where a
// page is clearly such a document, its fields are known by their place: names, birth date and place, the document's
// numbers and the address. Dates of issue and expiry, the authority, the nationality and the classes stay.
//
// The page has to show it: the document's name on a line of its own, and fields that fit (dates beside 4a and 4b, a birth
// date years before the other dates, labels such a document prints). A numbered list, a recipe or an agenda has none.
// Every pattern is bounded, and at most 80 stretches of 60 lines are read.

import * as L from "./lexicon.ts";

/** `keep`: a date of issue or expiry, which a reminder needs. */
export type IdentityField = { start: number; end: number; kind: "name" | "dob" | "id" | "address" | "keep" };
type Lines = { readonly count: number; start(n: number): number; line(n: number): string };

const B0 = "(?<![\\p{L}\\p{N}])", B1 = "(?![\\p{L}\\p{N}])";
const TITLE = new RegExp(`${B0}(?:${L.IDENTITY_TITLES})${B1}`, "iu");
const TITLES = new RegExp(`${B0}(?:${L.IDENTITY_TITLES})${B1}`, "giu");
type Label = keyof typeof L.IDENTITY_LABELS;
const LABELS = (Object.entries(L.IDENTITY_LABELS) as [Label, string][]).map(([label, words]) => [label, new RegExp(`^(?:${words})${B1}`, "iu")] as const);

/** A digit as a reader may give it. */
const D = "[\\dOoIl|SBZ]", DAY = `${D}{1,2}`, YEAR4 = "[12Il|Z][\\dOo][\\dOoIl|SBZ]{2}", YEAR = `(?:${YEAR4}|\\d{2})`;
const MONTHS = "jan|feb|f[ée]v|mar|m[äa]r|m[ae]i|may|mrt|apr|abr|avr|jun|juin|giu|haz|jul|juil|lug|aug|ago|ao[uû]t|sep|set|sept|oct|okt|ott|out|eki|nov|kas|dec|d[ée]c|dez|dic|ara|ene|gen|oca|[şs]ub|nis";
const DATE = new RegExp(`(?<![\\p{L}\\d])(?:(?<y1>${YEAR4})(?<s1>[-./ ])(?<m1>${DAY})\\k<s1>(?<d1>${DAY})|(?<d2>${DAY})(?<s2>[ ]?[-./][ ]?|[ ])(?<m2>${DAY})\\k<s2>(?<y2>${YEAR})|(?<d3>${DAY})[ .-]{1,2}(?<m3>${MONTHS})\\p{L}{0,7}\\.?(?:[ ]?\\/[ ]?\\p{L}{3,9}\\.?)?[ .-]{1,2}(?<y3>${YEAR}))(?![\\p{L}\\d]|[-./]\\d|[ ]\\d{4}(?!\\d))`, "giu");
const digits = (s: string) => Number(s.replace(/[Oo]/g, "0").replace(/[Il|]/g, "1").replace(/Z/g, "2").replace(/S/g, "5").replace(/B/g, "8"));

/** A date and the year it falls in: two digits are the century that keeps it in the past of an expiry date. */
type Dated = { start: number; end: number; year: number };
function datesIn(line: string): Dated[] {
  const out: Dated[] = [];
  for (const m of line.matchAll(DATE)) {
    const g = m.groups!, y = digits(g.y1 ?? g.y2 ?? g.y3), a = digits(g.d1 ?? g.d2 ?? g.d3), b = g.m3 ? 1 : digits(g.m1 ?? g.m2);
    if (a < 1 || b < 1 || a > 31 || b > 31 || (a > 12 && b > 12)) continue;
    out.push({ start: m.index, end: m.index + m[0].length, year: y < 100 ? (y > 40 ? 1900 + y : 2000 + y) : y });
  }
  return out;
}

/** The order an identity document's numbered fields come in. */
const ORDER = ["1", "2", "3", "4", "4a", "4b", "4c", "4d", "5", "6", "7", "8", "9", "10", "11", "12"];
const HEAD = /^[ \t•·*|-]{0,6}(?:(1[0-9]|[1-9])(?:[ ]?([a-dA-D])(?![\p{L}\d]))?|([lI|ZSB])(?=[.,)]))(?:[ ]?([.,):])(?=[ \t]|$|\p{L}|\d{1,2}[-./ ]\d{1,2}[-./ ]\d{2})|(?=[ \t]|$))/u;
/** Both names in one field: "1,2 NAME". */
const BOTH = /^[ \t]{0,6}1[ ]?[,./&+][ ]?2[.)]?(?=[ \t]|$)/;
const INNER = /[ \t](?:(4)[ ]?([a-dA-D])(?![\p{L}\d])[.,):]?|([2-9]|1[0-9])[.)](?=[ \t]))/gu;
const MISREAD: Record<string, string> = { l: "1", I: "1", "|": "1", Z: "2", S: "5", B: "8" };
/** A numbered field: its number and where its value is, in the text. */
type Field = { mark: string; line: number; start: number; end: number; loose: boolean };

/** What each line of a stretch gives: its numbered fields, its labels, or neither. */
type Row = { n: number; at: number; text: string; fields: Field[]; labels: Label[]; rest: number; title: boolean };

function fieldsOf(n: number, at: number, text: string): Field[] {
  const both = BOTH.exec(text);
  if (both) {
    const start = at + both[0].length + /^[ \t]*/.exec(text.slice(both[0].length))![0].length, end = Math.max(start, at + text.trimEnd().length);
    return [{ mark: "1", line: n, start, end, loose: false }, { mark: "2", line: n, start, end, loose: false }];
  }
  const head = HEAD.exec(text);
  // A line that begins with a whole date has no number of its own.
  if (!head || datesIn(text)[0]?.start === /^\s*/.exec(text)![0].length) return [];
  const out: Field[] = [];
  const mark = head[3] ? MISREAD[head[3]] : head[1] + (head[2] ?? "").toLowerCase();
  if (head[2] && head[1] !== "4") return [];
  out.push({ mark, line: n, start: head[0].length, end: text.length, loose: !head[4] && !head[2] });
  INNER.lastIndex = Math.max(0, head[0].length - 1);
  for (let m; (m = INNER.exec(text)) && out.length < 8;) {
    const next = m[1] ? `4${m[2].toLowerCase()}` : m[3], last = out[out.length - 1];
    // An address has numbers of its own: only the classes follow it.
    const from = ORDER.indexOf(last.mark), to = ORDER.indexOf(next);
    if (!m[1] && (last.mark === "8" ? next !== "9" : to <= from || to > from + 4)) continue;
    last.end = m.index;
    out.push({ mark: next, line: n, start: m.index + m[0].length, end: text.length, loose: false });
  }
  for (const f of out) {
    const v = text.slice(f.start, f.end), lead = v.length - v.trimStart().length;
    f.start += lead; f.end = f.start + v.trim().length;
    f.start += at; f.end += at;
  }
  return out;
}

/** The labels [text] begins with ("Surname/Nom (1)", "Sex  Nationality"), and where its value starts. */
function labelsOf(text: string): { labels: Label[]; rest: number } {
  const labels: Label[] = [];
  let i = /^[ \t•·*|]{0,6}/.exec(text)![0].length;
  for (let k = 0; k < 8; k++) {
    // The longest label that stands here; "place and date of birth" is two.
    const found = LABELS.map(([label, re]) => [label, re.exec(text.slice(i, i + 60))?.[0].length ?? 0] as const);
    const longest = Math.max(...found.map(([, length]) => length));
    if (longest === 0) break;
    for (const [label, length] of found) if (length === longest) labels.push(label);
    i += longest;
    i += /^(?:[ \t]{0,3}[/|,;:.-]|[ \t]{0,2}[(\[][\p{L}\d]{1,3}[.)\]]{1,2}|[ \t]){0,6}/u.exec(text.slice(i, i + 40))![0].length;
  }
  return { labels, rest: i };
}

/** Whether [text] names the document and does nothing else: no sentence ("Bring your driving licence"), no label with
 *  its number ("Passport no: …"). */
function isTitle(text: string): boolean {
  if (text.length > 90 || !TITLE.test(text)) return false;
  const bare = text.replace(TITLES, " ").replace(/\([^()]{0,20}\)/g, " ");
  return !/(?:^|[\s,;:.!?])\p{Ll}{2,}/u.test(bare.replace(/(?<![\p{L}])(?:of|the|de|del|della|di|du|der|das|die|und|and|et|la|le|van|do|da|y|e)(?![\p{L}])/gu, " ")) && !/\d|[:#?!]/.test(bare) && !/(?<!\p{L})(?:no|nr|number|nummer|num[ée]ro|n[°º])(?!\p{L})/iu.test(bare);
}

/** Letters, and no more digits than a reader misreads: a name or a place. */
const WORDS = /^(?=.*\p{L}{2})[\p{L}\p{M}'’.,()\/ -]{2,60}$/u;
const nameLike = (v: string) => WORDS.test(v) || (/^[\p{L}\p{M}\d'’., -]{3,60}$/u.test(v) && (v.match(/\d/g) ?? []).length === 1 && (v.match(/\p{L}/gu) ?? []).length >= 4);
/** A document's number: groups of capitals and digits, digits enough, one character of another kind at most. */
const NUMBER = /(?<![\p{L}\p{N}])[A-Z0-9#]{1,20}(?:[ ./-][A-Z0-9#]{1,12}){0,5}(?![\p{L}\p{N}])/gu;
const numberLike = (v: string, least: number) => { const s = v.replace(/[^A-Z0-9#]/g, ""); return s.length >= least && s.length <= 24 && (s.match(/\d/g) ?? []).length >= 3; };
/** The number after a label that asks for one: a digit is enough. */
const documentNumber = (v: string) => /^[A-Z0-9# ./-]{6,30}$/.test(v.toUpperCase()) && /\d/.test(v) && !/ [A-Z]{4,}/.test(v.toUpperCase());
/** Words an identity document prints about itself or its country: never the holder's name. */
const HEADING = /(?<!\p{L})(?:republic|republik|bundesrepublik|r[ée]publique|repubblica|rep[úu]blica|kingdom|k[öo]nigreich|koninkrijk|reino|union|europe(?:an)?|government|ministry|state|province|cumhuriyeti|speci?men|licen[cs]e|licence|card|class|signature)(?!\p{L})/iu;
const COUNTRY = (v: string) => { const words = v.toLowerCase().normalize("NFD").replace(/\p{M}/gu, "").split(/[^\p{L}]+/u).filter(Boolean); return words.length > 0 && words.every((w) => L.PLACE_WORDS.has(w) || L.COUNTRY_WORDS.has(w)); };

const WINDOW = 60, MOST = 40;

/** Gives each of [needs], in order, the first of the next four [rows] that fits it, with the lines after it that nothing
 *  else takes. */
function align(needs: ((r: Row) => boolean)[], rows: readonly Row[]): Row[][] {
  const starts: number[] = [];
  let p = 0;
  for (const need of needs) {
    const near = rows.slice(p, p + 4).findIndex(need);
    starts.push(near < 0 ? -1 : p + near);
    if (near >= 0) p += near + 1;
  }
  return starts.map((from, x) => from < 0 ? [] : rows.slice(from, starts.slice(x + 1).find((s) => s >= 0) ?? rows.length));
}

/** The private fields of the identity documents in [text]. */
export function identityFields(text: string, lines: Lines): IdentityField[] {
  // Where to look: around a document's name or its field 4a or 4b, and, with a share of its own so that a long text's
  // lists can't use it up, around a line that begins with 4 or with a birth date's label.
  const sure: number[] = [], maybe: number[] = [];
  const near = (list: number[], n: number) => list.length > 0 && n < list[list.length - 1] + 10;
  for (let n = 0; n < lines.count && sure.length < MOST; n++) {
    const line = lines.line(n);
    if (line.length > 240 || line.length < 2) continue;
    if (!near(sure, n) && (/(?:^|[ \t])4[ ]?[abAB][.,):]?(?:[ \t]|$)/.test(line) || isTitle(line.trim()))) sure.push(n);
    else if (maybe.length < MOST && !near(maybe, n) && n < 4000 && (/^[ \t]{0,6}4[.,):]?(?:[ \t]|$)/.test(line) || labelsOf(line).labels.includes("birth"))) maybe.push(n);
  }
  return [...sure, ...maybe].flatMap((n) => documentIn(text, lines, Math.max(0, n - 14), Math.min(lines.count, n + WINDOW - 14)));
}

function documentIn(text: string, lines: Lines, from: number, to: number): IdentityField[] {
  const rows: Row[] = [];
  for (let n = from; n < to; n++) {
    const line = lines.line(n).replace(/\r$/, "");
    if (line.length > 240 || !line.trim()) continue;
    const at = lines.start(n), title = isTitle(line.trim()), fields = title ? [] : fieldsOf(n, at, line);
    const lead = fields.length ? fields[0].start - at : 0;
    const { labels, rest } = title ? { labels: [], rest: 0 } : labelsOf(line.slice(lead));
    rows.push({ n, at, text: line, fields, labels, rest: lead + rest, title });
  }
  const value = (f: { start: number; end: number }) => text.slice(f.start, f.end);

  // A field's number on a line of its own: its value is on the next line or, when several numbers stand together, the
  // values follow in the same order, each fitting its field.
  const plain = (r: Row) => !r.title && r.fields.length === 0;
  const dated = (r: Row) => datesIn(r.text).length > 0;
  const fits = (mark: string) => (r: Row) => {
    const v = r.text.trim();
    if (mark === "3" || mark === "4a" || mark === "4b") return dated(r);
    if (mark === "4d" || mark === "5") return !dated(r) && numberLike(v.toUpperCase(), 5);
    if (mark === "8") return !dated(r) && (/\d/.test(v) || v.includes(","));
    return !dated(r) || mark === "4" || mark === "7" || mark === "9";
  };
  for (let i = 0; i < rows.length; i++) {
    // Under 7 stands a signature, which is no text.
    const bare: Field[] = [];
    let k = i;
    for (; k < rows.length && rows[k].fields.length > 0 && rows[k].fields.every((f) => f.start === f.end); k++) bare.push(...rows[k].fields.filter((f) => f.mark !== "7" || rows[k + 1]?.fields.length === 0));
    if (k === i) continue;
    // A value may begin with a number of its own ("8." / "14 MILL ROW").
    const own = (r: Row) => { if (r.fields.length === 1 && r.fields[0].loose) r.fields = []; };
    if (k < rows.length) own(rows[k]);
    if (bare.length >= 3) rows.slice(k, k + 24).forEach(own);
    const under: Row[] = [];
    for (let j = k; j < rows.length && under.length < 24 && plain(rows[j]); j++) under.push(rows[j]);
    align(bare.map((f) => fits(f.mark)), under).forEach((found, x) => {
      if (!found.length) return;
      const [r] = found, f = bare[x];
      f.start = r.at + r.text.length - r.text.trimStart().length; f.end = r.at + r.text.trimEnd().length; f.line = r.n;
    });
    i = k - 1;
  }
  const fields = rows.flatMap((r) => r.fields).filter((f) => f.end > f.start);
  const taken = new Set(fields.map((f) => f.line));

  // The dates of the page, and which of them is a birth date: years before the others.
  const dates = rows.flatMap((r) => (r.fields.length ? r.fields.filter((f) => f.line === r.n) : [{ start: r.at, end: r.at + r.text.length }])
    .flatMap((part) => datesIn(value(part)).map((d) => ({ start: part.start + d.start, end: part.start + d.end, year: d.year, line: r.n }))));
  const latest = Math.max(...dates.map((d) => d.year), 0);
  const early = (d: Dated) => latest - d.year >= 14 && latest - d.year <= 125;
  const dateIn = (f: Field) => dates.find((d) => d.start >= f.start && d.start - f.start <= 14 && d.end <= f.end);
  const by = (mark: string) => fields.filter((f) => f.mark === mark);
  // After a birth date stands nothing, or a place: never a sentence ("3. 04.07.1988 new cover").
  const bornIn = (mark: string) => by(mark).some((f) => { const d = dateIn(f); return d !== undefined && early(d) && !/^[\s,;:–-]*\p{Ll}/u.test(text.slice(d.end, f.end)); });

  // ---- does the page show it is one?
  const title = rows.some((r) => r.title);
  const issued = ["4a", "4b"].filter((m) => by(m).some(dateIn)).length;
  const born = bornIn("3") || bornIn("4") || (issued > 0 && by("3").some(dateIn));
  const named = by("1").some((f) => nameLike(value(f))) && by("2").some((f) => nameLike(value(f)));
  const numbered = [...by("5"), ...by("4d")].some((f) => /^(?:\p{L}{2,8}(?:[/ ]\p{L}{2,8})?[.:]? )?[A-Z0-9# -]{6,}/u.test(value(f)) && /\d{2}/.test(value(f)));
  const classes = by("9").some((f) => /^(?:CLASS |AM|A1|A2|A|B1|B|C1|C|D)(?![a-z])/.test(value(f)));
  const kinds = new Set(rows.flatMap((r) => r.labels));
  const labelled = kinds.size >= 5 ? 3 : kinds.size >= 3 ? 2 : 0;
  const shown = (born ? 2 : 0) + issued + (named ? 1 : 0) + (numbered ? 1 : 0) + (classes ? 1 : 0);
  const old = dates.some(early);
  // With its name on the page three signs are enough; without it, only a layout nothing else has.
  const isOne = title
    ? shown >= 3 || (labelled >= 2 && old && (kinds.has("birth") || born)) || (labelled === 3 && kinds.has("birth"))
    : (shown >= 5 && bornIn("3")) || (named && bornIn("4") && ["7", "9"].every((m) => by(m).some(dateIn))) ||
      (labelled === 3 && ["name", "birth", "expiry"].every((l) => kinds.has(l as Label)) && old);
  if (!isOne) return [];

  // ---- its fields
  const out: IdentityField[] = [];
  const add = (start: number, end: number, kind: IdentityField["kind"]) => {
    while (start < end && /[\s,;:./|-]/.test(text[start])) start++;
    while (end > start && /[\s,;:|/-]/.test(text[end - 1])) end--;
    if (end > start) out.push({ start, end, kind });
  };
  const licence = issued > 0 || by("4c").length > 0 || by("4d").length > 0;
  const rowAt = new Map(rows.map((r, i) => [r.n, i]));
  /** The lines after [n] that go on with its field: no number, no label, no title. */
  const goesOn = (n: number, most: number, ok: (v: string) => boolean) => {
    const more: Row[] = [];
    for (const r of rows.slice(rowAt.get(n)! + 1, rowAt.get(n)! + 1 + most)) {
      if (!plain(r) || r.labels.length || taken.has(r.n) || !ok(r.text.trim())) break;
      more.push(r);
    }
    return more;
  };
  const whole = (r: Row, kind: IdentityField["kind"]) => add(r.at, r.at + r.text.length, kind);
  /** The value of [f] after the words a licence prints before it ("DOB", "DLN", "NAME/NOM"). */
  const inside = (f: Field) => f.start + /^(?:(?:DOB|DDN|DLN?|DL|LIC|NO|NUMBER|NUM[ÉE]RO|ID|LN|FN|DD|R[ÉE]F|NAME|NOM|ADDRESS|ADRESSE)(?![\p{L}\p{N}])[./:# \t]{0,3}){0,4}/iu.exec(value(f))![0].length;
  const isName = (v: string) => nameLike(v) && !HEADING.test(v) && !COUNTRY(v) && datesIn(v).length === 0;
  const nameLines = new Set<number>();

  for (const f of fields) {
    const from = inside(f), v = text.slice(from, f.end), date = dateIn(f);
    if (f.mark === "1" || f.mark === "2") {
      if (date) continue;
      add(from, f.end, "name"); nameLines.add(f.line);
      for (const r of goesOn(f.line, 2, isName)) { whole(r, "name"); nameLines.add(r.n); }
    } else if ((f.mark === "3" || f.mark === "4") && date && (early(date) || (licence && f.mark === "3"))) {
      // The place of birth stands after the date, or under it.
      add(from, f.end, "dob");
      if (licence) for (const r of goesOn(f.line, 1, (s) => WORDS.test(s))) whole(r, "dob");
    } else if (f.mark === "4d" || (f.mark === "5" && licence)) {
      if (numberLike(v.toUpperCase(), 5)) add(from, f.end, "id");
    } else if (f.mark === "6" && !licence && WORDS.test(v)) {
      add(from, f.end, "address");
    } else if (f.mark === "8" && licence && (/\d/.test(v) || v.includes(","))) {
      add(from, f.end, "address");
      for (const r of goesOn(f.line, 3, (s) => datesIn(s).length === 0 && !/^(?:sex|hgt|eyes|class|iss|exp)/i.test(s))) whole(r, "address");
    } else if (f.mark === "7" && isName(v)) add(from, f.end, "name");
  }
  // A name whose field number was not read stands before the birth date.
  const birth = fields.find((f) => f.mark === "3" && dateIn(f));
  if (birth && licence) {
    let missing = ["1", "2"].filter((m) => by(m).length === 0).length;
    for (let i = rowAt.get(birth.line)! - 1; missing > 0 && i >= 0; i--) {
      const r = rows[i];
      if (nameLines.has(r.n) || (r.fields.length && !taken.has(r.n))) continue;
      if (!plain(r) || r.labels.length || taken.has(r.n) || !isName(r.text.trim())) break;
      whole(r, "name"); missing--;
    }
  }

  // No number and no label for the name: it stands under the title, with the address under it.
  if (!nameLines.size && !kinds.has("name")) {
    let k = rows.findIndex((r) => r.title) + 1, names = 0, streets = 0;
    while (k > 0 && k < rows.length && rows[k].title) k++;
    for (; k > 0 && k < rows.length && plain(rows[k]) && !rows[k].labels.length && !taken.has(rows[k].n); k++) {
      const v = rows[k].text.trim();
      if (streets === 0 && names < 2 && isName(v)) { whole(rows[k], "name"); names++; }
      else if (names > 0 && streets < 3 && datesIn(v).length === 0 && (streets > 0 || /\d/.test(v))) { whole(rows[k], "address"); streets++; }
      else if (names > 0 || !(COUNTRY(v) || HEADING.test(v))) break;
    }
  }

  // All the labels first and the values after them, in the same order: an address takes the lines that are left over.
  const inOrder = new Map<number, { start: number; end: number }[]>();
  let columns = 0;
  for (let i = 0; i < rows.length; i++) {
    let k = i;
    while (k < rows.length && rows[k].labels.length && !rows[k].text.slice(rows[k].rest).trim()) k++;
    if (k - i < 3) { i = Math.max(i, k - 1); continue; }
    const heads = rows.slice(i, k), under: Row[] = [];
    for (let j = k; j < rows.length && under.length < 24 && !rows[j].title && !rows[j].labels.length; j++) under.push(rows[j]);
    if (under.length < 3) { i = k - 1; continue; }
    columns = Math.max(columns, under.length);
    const need = (h: Row) => (r: Row) => {
      const v = r.text.trim();
      if (h.labels.some((l) => l === "birth" || l === "issue" || l === "expiry")) return dated(r);
      if (dated(r)) return false;
      return h.labels.includes("number") ? documentNumber(v) : h.labels.includes("name") || h.labels.includes("birthplace") ? nameLike(v) : true;
    };
    align(heads.map(need), under).forEach((found, x) => {
      // What is left over at the end may be the last label's: an address above it took a line of it.
      const most = heads[x].labels.includes("address") ? 4 : x === heads.length - 1 && !heads[x].labels.includes("other") ? 3 : 1;
      inOrder.set(heads[x].n, found.slice(0, most).map((r) => ({ start: r.at, end: r.at + r.text.length })));
    });
    i = k - 1;
  }

  // Labels, each with its value beside it or on the lines under it.
  rows.forEach((r, i) => {
    if (!r.labels.length) return;
    const has = (l: Label) => r.labels.includes(l);
    const rest = r.text.slice(r.rest).trim();
    let values: { start: number; end: number }[] = rest ? [{ start: r.at + r.rest, end: r.at + r.text.length }] : [];
    if (inOrder.has(r.n)) values = inOrder.get(r.n)!;
    else if (!rest) {
      // A label in two languages may take two lines.
      let k = i + 1;
      while (k < rows.length && k <= i + 2 && rows[k].labels.length && rows[k].labels.some(has) && !rows[k].text.slice(rows[k].rest).trim()) k++;
      const most = has("address") ? 3 : r.labels.every((l) => l === "name") ? 2 : 1;
      for (let taken = 0; k < rows.length && taken < most; k++, taken++) {
        const next = rows[k];
        if (next.title || next.labels.length || (next.fields.length && !has("address"))) break;
        values.push({ start: next.at, end: next.at + next.text.length });
      }
    }
    if (has("address") && values.length && rest) for (const s of goesOn(r.n, 2, (x) => datesIn(x).length === 0)) values.push({ start: s.at, end: s.at + s.text.length });
    for (const x of values) {
      const v = text.slice(x.start, x.end).trim(), dated = dates.filter((d) => d.start >= x.start && d.end <= x.end);
      if (has("birth")) { const d = dated.find(early) ?? (r.labels.every((l) => l === "birth" || l === "birthplace") ? dated[0] : undefined); if (d) add(d.start, d.end, "dob"); }
      if (has("birthplace")) { const d = dated[0]; for (const [a, b] of d ? [[x.start, d.start], [d.end, x.end]] : [[x.start, x.end]]) if (WORDS.test(text.slice(a, b).trim())) add(a, b, "address"); }
      else if (has("name") && r.labels.every((l) => l === "name") && isName(v)) add(x.start, x.end, "name");
      else if (has("address") && !dated.length) add(x.start, x.end, "address");
      else if (has("number") && documentNumber(v) && !dated.length) add(x.start, x.end, "id");
    }
  });

  // Every other birth date, and every other number long enough to be the document's, between its first and last field.
  const seen = rows.filter((r) => r.title || r.fields.length || r.labels.length).map((r) => r.n);
  const top = seen[0] - 2, bottom = seen[seen.length - 1] + 3 + columns;
  for (const d of dates) if (d.line >= top && d.line <= bottom) add(d.start, d.end, early(d) || out.some((f) => f.kind === "dob" && f.start < d.end && f.end > d.start) ? "dob" : "keep");
  for (const r of rows) {
    if (r.n < top || r.n > bottom || r.title) continue;
    for (const m of r.text.matchAll(NUMBER)) {
      // One word of eight to twelve capitals and digits is a card's number with two digits already.
      if (!(numberLike(m[0], 7) && /(?:\d\D*){4}/.test(m[0])) && !(/^[A-Z0-9]{8,12}$/.test(m[0]) && /\d\D*\d/.test(m[0]))) continue;
      const start = r.at + m.index, end = start + m[0].length;
      if (dates.some((d) => d.start < end && d.end > start) || out.some((f) => f.start < end && f.end > start)) continue;
      // Words before the number are no part of it.
      const lead = /^(?:[A-Z]{2,}[ -](?=.*\d{4}))*/.exec(m[0])![0].length;
      if (/^(?:[A-Z]{1,3}[ ])?\d{1,7}(?:[.,]\d{3})*[.,]\d{2}$/.test(m[0].slice(lead))) continue;
      add(numberLike(m[0].slice(lead), 7) ? start + lead : start, end, "id");
    }
  }
  return out;
}
