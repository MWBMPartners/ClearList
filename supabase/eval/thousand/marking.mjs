// What the frozen scenarios' answers got wrong, put right when they are marked, so that the pictures and the scenarios stay as
// they were made. Every rule goes by how a scene was composed or by the reader's own written rules (_shared/inbox/prompts.ts),
// never by what came back, and is applied to every scene it fits, whether that helps or not. `score.mjs --marking first` marks
// without them. docs/clearlist-v2/THOUSAND_SCENARIOS.md says why and what each one changed.
import { norm } from "../open/score.mjs";

const plain = (s) => String(s).normalize("NFKD").replace(/\p{M}/gu, "").toLowerCase().replace(/ı/g, "i"), words = (s) => plain(s).match(/[\p{L}\p{N}]+/gu) ?? [];
const alike = (a, b) => a === b || Math.min(a.length, b.length) >= 4 && (a.startsWith(b) || b.startsWith(a)) || Math.min(a.length, b.length) >= 4 && (a.slice(0, 5) === b.slice(0, 5) || Math.min(a.length, b.length) >= 5 && (a.includes(b) || b.includes(a)));
/** Words a topic uses that would fit most others too, and those of an appointment for anybody's teeth or jabs. */
const GENERAL = new Set(words("league tournament level class course club night evening practice beginners session induction time visit round tickets ticket kit gear part order appointment booking afspraak randevu randevular randevusu wizyta termin termine cita consulta consultas rendez vous tider tid aftaler dentale dental dentes dents vaccino vaccination vaccin vacuna vacina tandkoll tandtjek zahn impfung zubu booster check and the for con per"));
/** Animals the scenes name without always saying that they are one. A reader is told never to write a private person's name. */
const PETS = new Set(words("Waffle Cecio Garbanzo Krümel Grão Smulan Krumme Fıstık Drobek Pistache"));
const ANIMAL = /\b(dog|puppy|vet|cat|katze|tier\w*|kat|gato|gatto|katt|kot|kedi\w*|kock\w*|chat|veter\w*|grooming)\b/u;

const page = (i) => i.lines.join(" ").replace(/\{\w+:[^}]*\}/g, " ");
/** Whether the page prints anything that says what it is about: else nobody could say which list it belongs on. */
export function tells(s) {
  const is = s.items[0]?.is;
  if (!s.thing || !is || s.items.length > 1) return true;
  const known = [...is.topic.under, is.kind.type, ...is.kind.concepts, ...is.kind.ab].flatMap(words).filter((w) => w.length > 2 && !GENERAL.has(w));
  return words(page(s.items[0])).some((w) => w.length > 2 && !GENERAL.has(w) && !PETS.has(w) && known.some((k) => alike(w, k)));
}
/** An appointment for the teeth or jabs of a name that nothing says is an animal's: holding it as somebody's health is right too. */
export const maybeHealth = (s) => s.items.some((i) => words(page(i)).some((w) => PETS.has(w)) && !ANIMAL.test(plain(page(i))));

const BUYABLE = ["product", "quote", "receipt", "listing"];
/** A list made up as "… shopping" or "… kit" for things that aren't for sale: its name denies what the answer says. */
export const misnamed = (s) => /one for each kind of thing/.test(s.why) && !BUYABLE.includes(s.items[0].form) && / (shopping|kit)$/.test(s.person.lists.find((l) => l.key === s.answer?.ids[0])?.name ?? "");

const values = (v) => typeof v === "string" || typeof v === "number" ? [String(v)] : v && typeof v === "object" ? Object.values(v).flatMap(values) : [];
/** All its words, wherever the subject keeps them: in one string or two, as a detail or as a place. */
const keeps = (g, text) => { const has = new Set(words(g)), want = words(text).filter((w) => !PETS.has(w)); return want.length > 0 && want.every((w) => has.has(w)) || norm(g).includes(norm(text)); };

/** The case as it should be marked for this record. */
export function marked(s, c, r) {
  let got = [];
  try { got = JSON.parse(r.raw ?? "{}").subjects ?? []; } catch { /* a broken reply has none */ }
  const texts = got.map((g) => [g.title, g.type, g.summary, ...(g.fields ?? []).flatMap((f) => [f.text, f.number, f.unit, f.said]), ...values((g.places ?? []).map((p) => [p.name, p.address]))].filter((x) => x !== undefined && x !== null).join(" | "));
  const items = c.id === s.id ? s.items : [s.earlier];
  const subjects = c.expected.subjects.map((w) => {
    const item = items.find((i) => w.about.flat().every((a) => i.truth[0].includes(a))) ?? items[0], own = texts.filter((_, i) => c.expected.subjects.length === 1 || w.about.every((any) => any.some((a) => norm([got[i].title, got[i].type, got[i].summary, ...(got[i].concepts ?? [])].join(" | ")).includes(norm(a)))));
    const kept = (any) => own.some((g) => any.some((a) => keeps(g, a)));
    return { ...w, details: w.details.filter((d) => d.money || !kept(d.any)), places: w.places.filter((p) => !kept(p.any)), dates: w.dates.map((d) => dateOf(d, item)) };
  });
  return { ...c, expected: { ...c.expected, subjects, list: c.expected.list && (!tells(s) || misnamed(s)) ? null : c.expected.list } };
}

/** A range in a chat, a notice, a letter or on a form is printed with nothing that says what it is for, as a single day there is;
 *  and a day alone on a note of a reading may be left out ("not the day a note was written") or given as unclear. */
function dateOf(d, item) {
  if (item.form === "log") return { ...d, optional: true, roles: [...d.roles, "unknown"] };
  if (d.end && ["chat", "notice", "letter", "form"].includes(item.form)) return { ...d, roles: [...d.roles, "unknown"] };
  // "al 31 dicembre" alone is "until" or "as of".
  if (item.form === "quote" && item.language === "it") return { ...d, roles: [...d.roles, "unknown"] };
  return d;
}

/** Whether every thing whose name can be read is titled by its name or by what it is, as the reader is told, and not by the app,
 *  the site or the business around it (a receipt may go by its shop). null: no name to read. */
export function titled(s, c, r) {
  let got = [];
  try { got = (JSON.parse(r.raw ?? "{}").subjects ?? []).map((g) => words(g.title)); } catch { /* none */ }
  const items = (c.id === s.id ? s.items : [s.earlier]).filter((i) => i.title && c.expected.subjects.some((w) => w.details.some((d) => d.any?.includes(i.title))));
  if (!items.length) return null;
  return items.every((i) => {
    const own = [i.title, ...(i.is ? [i.is.kind.type, ...i.is.kind.ab] : []), ...(i.receipt ? [i.receipt.who] : [])].flatMap(words).filter((w) => (w.length > 2 || /\d/.test(w)) && !PETS.has(w) && !["the", "and", "for"].includes(w));
    return got.some((g) => g.some((w) => own.some((o) => alike(w, o))));
  });
}

/** Whether the app held it as private: its own check stopped it before any call, or the reader's reply said so. */
export function heldPrivate(r) {
  const first = r.calls?.find((x) => x.prompt === "understand")?.raw;
  if (first === undefined) return r.held === true && !r.calls?.length && r.kinds?.length === 0;
  try { return !["none", undefined].includes(JSON.parse(first).sensitive); } catch { return false; }
}
