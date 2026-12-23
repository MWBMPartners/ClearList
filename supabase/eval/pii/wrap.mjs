// How much of a private value stays readable when a line break splits it (docs/gdpr/PII_LAYER.md, "Values split across
// lines"). It makes its own values, breaks each at every point, and reads the pages with the detector the server uses.
//
//   node supabase/eval/pii/wrap.mjs                     the first set
//   node supabase/eval/pii/wrap.mjs --set second        other values, labels and layouts, for proving a fix
//   node supabase/eval/pii/wrap.mjs --set message       a message with the value in it, wrapped as a phone wraps it at every
//                                                       width from 14 to 44 characters: only the breaks that really happen
//   node supabase/eval/pii/wrap.mjs --seed 7 --each 3   other values; more of each kind
//   node supabase/eval/pii/wrap.mjs --detector <path>   another copy of detect.ts (the one before a fix)
//   node supabase/eval/pii/wrap.mjs --misses ip         what stayed readable, for one kind (or "all")
//
// Every value is made up here, with the check digits its kind asks for. No model, no network, nothing real.
import { pathToFileURL } from "node:url";
import { resolve } from "node:path";

const arg = (name, or) => { const i = process.argv.indexOf(`--${name}`); return i < 0 ? or : process.argv[i + 1]; };
const set = arg("set", "first"), second = set === "second";
const seed = Number(arg("seed", second ? 20_271 : set === "message" ? 903 : 41));
const each = Number(arg("each", 2));
const misses = arg("misses", null);
const here = new URL("../../functions/_shared/pii/detect.ts", import.meta.url);
const { detect } = await import(arg("detector", null) ? pathToFileURL(resolve(arg("detector"))).href : here.href);

// ---------------------------------------------------------------- made-up values

let state = seed >>> 0;
const random = () => { state = (state + 0x6d2b79f5) >>> 0; let t = state; t = Math.imul(t ^ (t >>> 15), t | 1); t ^= t + Math.imul(t ^ (t >>> 7), t | 61); return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
const int = (a, b) => a + Math.floor(random() * (b - a + 1));
const pick = (list) => list[int(0, list.length - 1)];
const digits = (n, first = "0123456789") => pick([...first]) + Array.from({ length: n - 1 }, () => int(0, 9)).join("");
const from = (set, n) => Array.from({ length: n }, () => pick([...set])).join("");
const LET = "ABCDEFGHJKLMNPRSTUVWXYZ", HEX = "0123456789abcdef";
const group = (s, ...sizes) => { const out = []; let at = 0; for (const n of sizes) { out.push(s.slice(at, at + n)); at += n; } return out; };
/** The first value [make] gives that [ok] takes. */
const until = (make, ok) => { for (;;) { const v = make(); if (ok(v)) return v; } };
const luhnSum = (d) => [...d].reverse().reduce((s, c, i) => s + (i % 2 ? (c * 2 > 9 ? c * 2 - 9 : c * 2) : +c), 0);
const luhn = (d) => luhnSum(d) % 10 === 0;
const weighted = (d, w) => w.reduce((s, x, i) => s + x * d[i], 0);
const mod97 = (s) => { let r = 0; for (const c of s) r = (c >= "A" ? r * 100 + c.charCodeAt(0) - 55 : r * 10 + +c) % 97; return r; };
const pad = (n, w = 2) => String(n).padStart(w, "0");
const iban = (country, body) => country + pad(98 - mod97(body + country + "00")) + body;
const FIRST = second ? ["Tobiasz", "Ingeborg", "Delphine", "Rhodri", "Marisol", "Kwabena"] : ["Una", "Desmond", "Priya", "Halvard", "Ottavia", "Keziah"];
const LAST = second ? ["Szczepanek", "Threlkeld", "Abernathy", "Quintanar", "Ystrad-Owen", "Mbatha"] : ["Corrigan", "Okonjo", "Featherstonhaugh", "Lindqvist", "Marchetti", "Vance-Hale"];
const STREETS = second ? ["Saltmarsh Crescent", "Upper Tannery Lane", "Wheelwright Avenue", "Old Kiln Drive"] : ["Mill Row", "Rowan Close", "Copperbeech Road", "Harbour View Terrace"];
const TOWNS = second ? ["Eskholme", "Pentrebach", "Market Overby"] : ["Thornmere", "Wexcombe", "Little Aldbury"];
const MONTHS = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];

const nhs = () => until(() => digits(10, "4567"), (d) => { const c = 11 - (weighted(d, [10, 9, 8, 7, 6, 5, 4, 3, 2]) % 11); return c !== 10 && (c === 11 ? 0 : c) === +d[9]; });
const steuer = () => until(() => digits(11, "123456789"), (d) => { let p = 10; for (let i = 0; i < 10; i++) { const s = (+d[i] + p) % 10 || 10; p = (s * 2) % 11; } return (11 - p) % 10 === +d[10]; });
const ahv = () => { const d = "756" + digits(9); const s = [...d].reduce((a, c, i) => a + c * (i % 2 ? 3 : 1), 0); return d + ((10 - (s % 10)) % 10); };
const insee = () => { const d = pick("12") + digits(2) + pad(int(1, 12)) + digits(2, "1234567") + digits(6); return d + pad(97 - Number(BigInt(d) % 97n)); };
const vinOf = () => until(() => from("ABCDEFGHJKLMNPRSTUVWXYZ0123456789", 17), (v) => {
  const val = (c) => (c >= "0" && c <= "9" ? +c : { A: 1, B: 2, C: 3, D: 4, E: 5, F: 6, G: 7, H: 8, J: 1, K: 2, L: 3, M: 4, N: 5, P: 7, R: 9, S: 2, T: 3, U: 4, V: 5, W: 6, X: 7, Y: 8, Z: 9 }[c]);
  const r = [8, 7, 6, 5, 4, 3, 2, 10, 0, 9, 8, 7, 6, 5, 4, 3, 2].reduce((s, w, i) => s + w * val(v[i]), 0) % 11;
  return v[8] === (r === 10 ? "X" : String(r)) && (v.match(/\d/g) ?? []).length >= 4 && (v.match(/[A-Z]/g) ?? []).length >= 4;
});

// Of a link, only what follows its "?" is private: the detector keeps the site and the page on purpose.
/** Each kind: its label in each set, a value, and whether the detector means to catch it without its label. */
const KINDS = {
  email: [["Email", "Reach me at"], () => pick([`${pick(FIRST)}.${pick(LAST).split("-")[0]}@example.org`, `${pick(LAST).split("-")[0]}${int(10, 99)}@mail.example.com`, `${pick(FIRST)}_${pick(LAST).split("-")[0]}@post-box.example.net`]).toLowerCase(), true],
  phone: [["Phone", "Tel."], () => `07700 900${digits(3)}`, true],
  "phone, abroad": [["Mobile", "Call"], () => `+${pick(["34 612", "33 612", "49 171"])} ${digits(3)} ${digits(3)}`, true],
  card: [["Card number", "Paid with"], () => group(until(() => "4" + digits(15), luhn), 4, 4, 4, 4).join(second ? "-" : " "), true],
  iban: [["IBAN", "Send it to"], () => { const v = pick([iban("GB", from("WESTBUKB", 4) + digits(14)), iban("DE", digits(18)), iban("ES", digits(20))]); return second ? v : v.replace(/(.{4})(?=.)/g, "$1 "); }, true],
  "sort code": [["Sort code", "sort code"], () => group(digits(6), 2, 2, 2).join("-"), false],
  account: [["Account number", "account no."], () => (second ? digits(8, "1234567") : group(digits(8, "1234567"), 4, 4).join(" ")), false],
  wallet: [["Wallet", "Send ETH to"], () => "0x" + from(HEX, 40), true],
  "NI number": [["NI number", "National Insurance"], () => `${pick(["JG", "AB", "CE", "PX"])} ${group(digits(6), 2, 2, 2).join(" ")} ${pick("ABCD")}`, true],
  "NHS number": [["NHS number", "NHS no"], () => group(nhs(), 3, 3, 4).join(" "), true],
  SSN: [["SSN", "Social security"], () => `${digits(3, "12345")}-${pad(int(10, 99))}-${digits(4, "123456789")}`, true],
  passport: [["Passport no", "Passport number:"], () => (second ? digits(9, "123456789") : pick([group(digits(9, "123456789"), 3, 3, 3).join(" "), `${from(LET, 2)}${digits(7)}`])), false],
  "driving licence": [["Driving licence", "Licence no:"], () => `${from(LET, 5)}${digits(1)}${pad(int(1, 12))}${digits(3)}${from(LET, 2)}9${from(LET, 2)}`, true],
  DNI: [["DNI", "su DNI"], () => { const n = digits(8); return n + "TRWAGMYFPDXBNJZSQVHLCKE"[n % 23]; }, true],
  INSEE: [["Numéro de sécurité sociale", "INSEE"], () => { const v = insee(); return second ? v : group(v, 1, 2, 2, 2, 3, 3, 2).join(" "); }, true],
  AHV: [["AHV-Nr.", "AHV"], () => group(ahv(), 3, 4, 4, 2).join("."), true],
  "Steuer-ID": [["Steuer-ID", "Steueridentifikationsnummer"], () => { const v = steuer(); return second ? v : group(v, 2, 3, 3, 3).join(" "); }, true],
  "tax number (SIN)": [["SIN", "Social insurance number:"], () => group(until(() => digits(9, "1234567"), luhn), 3, 3, 3).join(" "), true],
  personnummer: [["Personnummer", "personnummer:"], () => { const d = until(() => `${pad(int(50, 99))}${pad(int(1, 12))}${pad(int(1, 28))}${digits(4)}`, luhn); return `${d.slice(0, 6)}-${d.slice(6)}`; }, true],
  VIN: [["VIN", "Chassis no:"], vinOf, true],
  IMEI: [["IMEI", "Serial number:"], () => until(() => digits(15, "3"), luhn), false],
  MAC: [["MAC address", "Wi-Fi device"], () => Array.from({ length: 6 }, (_, i) => (i ? from(HEX, 2) : pick("abcdef") + pick(HEX))).join(second ? "-" : ":"), true],
  UUID: [["Device", "id"], () => [8, 4, 4, 4, 12].map((n) => from(HEX, n)).join("-"), true],
  "birth date": [["Date of birth", "DOB:"], () => pick([`${int(1, 28)} ${pick(MONTHS)} ${int(1950, 2004)}`, `${pad(int(1, 28))}/${pad(int(1, 12))}/${int(1950, 2004)}`]), false],
  "IP address": [["IP address", "Signed in from"], () => `203.${int(0, 199)}.${int(100, 254)}.${int(10, 254)}`, true],
  "IPv6 address": [["IP address", "Signed in from"], () => `2001:db8:${from(HEX, 4)}:${from(HEX, 3)}a::${from(HEX, 4)}`, true],
  plate: [["Registration", "Car reg:"], () => `${from("ABCDEFGHJKLMNOPRSTUVWXY".replace(/[O]/g, ""), 2)}${pick(["12", "19", "23", "68", "71"])} ${from("ABCDEFGHJKLMNPRSTUVWXYZ", 3)}`, true],
  "plate, abroad": [["Kennzeichen", "Plate:"], () => `${from(LET, 2)}-${from(LET, 2)} ${digits(4, "123456789")}`, false],
  reference: [["Booking reference", "Confirmation code:"], () => pick([`${from(LET, 2)}-${digits(3)}-${digits(2)}`, `${from(LET, 2)}${digits(2)}${from(LET, 2)}${digits(1)}`, `${from(LET, 3)}${digits(6)}`]), false],
  name: [["Name:", "Guest:"], () => `${pick(FIRST)} ${pick(LAST)}`, false],
  "name, greeted": [["Dear", "Hello"], () => `${pick(FIRST)} ${pick(LAST)},`, false],
  "name, after Mr or Ms": [["Mr", "Mrs"], () => `${pick(FIRST)} ${pick(LAST)}`, false],
  "name, on a ticket": [["Passenger:", "Passenger"], () => `${pick(LAST).split("-")[0]}/${pick(FIRST)}`.toUpperCase(), false],
  // The street is the value: the detector keeps a town and a country, on purpose (PII_LAYER.md, "address").
  address: [["Address:", "Deliver to"], () => `${int(2, 180)} ${pick(STREETS)}`, true, () => `, ${pick(TOWNS)}`],
  "address, with a flat": [["Home address:", "I live at"], () => `Flat ${int(2, 40)}, ${int(2, 180)} ${pick(STREETS)}`, true, () => `, ${pick(TOWNS)}`],
  "address, abroad": [["Adresse:", "Dirección:"], () => (second ? `Calle del ${pick(["Romero", "Alfarero", "Molino Viejo"])} ${int(2, 90)}` : pick([`${int(2, 90)} rue des ${pick(["Tisserands", "Lilas", "Vanniers"])}`, `${pick(["Kranichsteiner", "Holunder", "Eschen"])}${pick([" Weg", "straße", "allee"])} ${int(2, 90)}`])), true],
  postcode: [["Postcode", "Post code:"], () => `${pick(["LS", "CF", "EH", "NE", "BS"])}${int(1, 19)} ${digits(1)}${from("ABDEFGHJLNPQRSTUWXYZ", 2)}`, true],
  "postcode, abroad": [["Address:", "Address:"], () => (second ? `${pick("KLMN")}${digits(1)}${pick("ABCEG")} ${digits(1)}${pick("HJKL")}${digits(1)}` : `${pick(["D04", "T12", "H91"])} ${pick("ACDEFHKNPRTVWXY")}${digits(1)}${pick("ACDEFHKNPRTVWXY")}${digits(1)}`), true],
  "link's query": [["See", "Open"], () => `https://trips.example/view?token=${from(LET + HEX, 14)}${int(0, 9)}&u=${digits(5)}`, true],
  health: [["Note:", "Please note"], () => pick(["gluten intolerance", "severe nut allergy", "wheelchair user", "type 1 diabetes", "sickle cell"]), true],
  "Wi-Fi password": [["Wi-Fi password:", "WLAN-Passwort:"], () => `${pick(["Seagull", "Lantern", "Pebble", "Thicket"])}${pick("!#-_")}${pick(["Harbour", "Meadow", "Copper"])}${digits(2)}`, false],
  PIN: [["PIN", "Passcode:"], () => (second ? digits(6) : digits(4)), false],
  "door code": [["Door code", "The key safe code is"], () => (second ? pick([`${digits(3)} ${digits(3)}`, `${digits(4)}`]) : pick([`${digits(2)}-${digits(2)}-${digits(1)}`, digits(4), `${digits(2)} ${digits(2)}`])), false],
  "long number": [["Meter", "Policy"], () => group(digits(12, "123456789"), 4, 4, 4).join(second ? "-" : " "), true],
  handle: [["Find me at", "Follow"], () => `@${pick(FIRST)}_${pick(LAST).split("-")[0]}${int(1, 99)}`.toLowerCase(), true],
  website: [["Portfolio:", "Website:"], () => `https://${pick(LAST).split("-")[0].toLowerCase()}-${pick(["prints", "ceramics", "sound"])}.example/work`, false],
};

// ---------------------------------------------------------------- pages

const FILLER = second
  ? "the ferry was late again so we ate on the quay and watched them load the vans until it rained and then ran for the shelter by the ticket hut where a kind man lent us his umbrella and some biscuits for the wait".split(" ")
  : "we had a lovely time and everyone said the garden looked better than ever although the gate still sticks when it is wet so please push it hard and mind the step on your way in because the light is broken too".split(" ");
/** [n] lines of ordinary words, each as long as fits in [width]. */
function prose(n, width) {
  const out = [];
  let k = int(0, 20);
  for (let i = 0; i < n; i++) { let line = FILLER[k++ % FILLER.length]; while (line.length + 1 + FILLER[k % FILLER.length].length <= width) line += ` ${FILLER[k++ % FILLER.length]}`; out.push(line); }
  return out;
}
/** What stands after the value goes on in the same column: the value's line takes the words that fit in [width]. */
function goesOn(two, words, width) {
  const out = [two];
  for (const w of words.split(" ")) if (out.at(-1).length + 1 + w.length <= width) out[out.length - 1] += ` ${w}`; else out.push(w);
  return out;
}
/** Each layout puts what is broken ([one], [two]) on a page; [two] is the start of a line. */
const LAYOUTS = second ? {
  bubble: (one, two) => ["Marta", "ok here you go, tell me if", "it works for you", one, `${two} thanks so much`, "18:42"],
  slip: (one, two) => ["      THE COPPER KETTLE", "        14 items", one, two, "        TOTAL 23.60", "      THANK YOU"],
  letter: (one, two) => { const w = Math.max(one.length, 24); return [...prose(3, w), one, ...goesOn(two, "as we agreed on the phone", w), ...prose(2, w)]; },
} : {
  alone: (one, two) => [one, two],
  paragraph: (one, two) => { const w = Math.max(one.length, 20); return [...prose(2, w), one, ...goesOn(two, "and that is all for now", w), ...prose(2, w)]; },
  form: (one, two) => ["Summary", "Qty: 2", one, two, "Paid: 18.40", "Thank you"],
};
const LEAD = " ".repeat(second ? 7 : 3);
const alnum = /[\p{L}\p{N}]/u;

const table = new Map();
const all = { points: 0, left: 0, chars: 0, shown: 0, whole: 0, wholeLeft: 0 }, ways = new Map(), pages = new Map();
const add = (map, key, left) => { const t = map.get(key) ?? { points: 0, left: 0 }; t.points++; t.left += left ? 1 : 0; map.set(key, t); };

/** How many letters and digits of the parts of [value] ([ranges] of [text]) no span covers. */
function readable(text, ranges) {
  const spans = detect(text);
  let shown = 0, chars = 0;
  for (const [s, e] of ranges) for (let i = s; i < e; i++) if (alnum.test(text[i])) { chars++; if (!spans.some((x) => x.start <= i && i < x.end)) shown++; }
  return { shown, chars, text: [...text].map((ch, i) => (ch !== "\n" && spans.some((x) => x.start <= i && i < x.end) ? "█" : ch)).join("") };
}

/** [text] in lines of [width]: words go to the next line whole, and one longer than a line is cut (as `break-word`). Also
 *  where each character went. */
function wrap(text, width) {
  let out = "", column = 0;
  const to = new Int32Array(text.length);
  for (const m of text.matchAll(/(\S+)(\s*)/g)) {
    if (column > 0 && column + m[1].length > width) { out = `${out.trimEnd()}\n`; column = 0; }
    for (let i = 0; i < m[1].length; i++) { if (column === width) { out += "\n"; column = 0; } to[m.index + i] = out.length; out += m[1][i]; column++; }
    if (column < width) { out += " "; column++; } else { out += "\n"; column = 0; }
  }
  return { text: out.trimEnd(), to };
}
if (set === "message") {
  for (const [kind, [labels, make, bare, tail]] of Object.entries(KINDS)) {
    const row = { points: 0, left: 0, whole: 0, wholeLeft: 0, bare };
    table.set(kind, row);
    for (let n = 0; n < each; n++) for (const label of labels) {
      const value = make(), open = kind === "link's query" ? value.indexOf("?") : 0, lead = prose(1, int(20, 70))[0];
      const said = `${lead}. ${label} ${value}${tail ? tail() : ""} ${prose(1, 50)[0]}`, at = lead.length + 2 + label.length + 1;
      const plain = readable(said, [[at + open, at + value.length]]);
      row.whole++; if (plain.shown) row.wholeLeft++;
      for (let width = 14; width <= 44; width++) {
        const { text, to } = wrap(said, width);
        if (!text.slice(to[at - 2], to[at + value.length - 1]).includes("\n")) continue;
        const ranges = []; for (let i = open; i < value.length; i++) if (value[i] !== " ") ranges.push([to[at + i], to[at + i] + 1]);
        const r = readable(text, ranges);
        row.points++; all.points++; all.chars += r.chars; all.shown += r.shown;
        if (r.shown) { row.left++; all.left++; }
        add(ways, text.slice(to[at], to[at + value.length - 1]).includes("\n") ? "value broken" : "after the label", r.shown); add(pages, width < 24 ? "14 to 23 wide" : width < 34 ? "24 to 33 wide" : "34 to 44 wide", r.shown);
        if (r.shown && misses && (misses === "all" || misses === kind)) console.log(`${kind} | ${width} |`, JSON.stringify(text), "→", JSON.stringify(r.text));
      }
    }
  }
}
for (const [kind, [labels, make, bare, tail]] of set === "message" ? [] : Object.entries(KINDS)) {
  const row = { points: 0, left: 0, whole: 0, wholeLeft: 0, bare };
  table.set(kind, row);
  for (let n = 0; n < each; n++) {
    const label = labels[second ? 1 : 0], value = make(), after = tail ? tail() : "";
    const lineOf = `${label} ${value}`;
    for (const [layout, page] of Object.entries(LAYOUTS)) {
      const whole = page(lineOf, after ? after.slice(2) : "see you there").join("\n");
      const at = whole.indexOf(value), open = kind === "link's query" ? value.indexOf("?") : 0;
      row.whole++;
      if (readable(whole, [[at + open, at + value.length]]).shown) { row.wholeLeft++; if (n === 0 && misses && (misses === "all" || misses === kind)) console.log(`${kind} | on one line | ${layout} |`, JSON.stringify(whole)); }
      for (let i = 0; i < value.length; i++) {
        if (value[i] === " " || (i > 0 && value[i - 1] === " ")) { if (value[i] === " ") continue; }
        // i = 0: the label ends the line and the value starts the next. A space at the break is the break.
        const head = value.slice(0, i).trimEnd(), rest = value.slice(i);
        const between = i > 0 && value[i - 1] === " ";
        // A hyphen is added inside a word or between two groups of digits, never beside a mark or between two words.
        const added = i > 0 && alnum.test(head.at(-1)) && alnum.test(rest[0]) && (!between || (/\d/.test(head.at(-1)) && /\d/.test(rest[0])));
        for (const way of ["plain", "leading spaces", ...(added ? ["hyphen"] : [])]) {
          const one = `${label}${head ? ` ${head}` : ""}${way === "hyphen" ? "-" : ""}`, two = `${way === "leading spaces" ? LEAD : ""}${rest}${after}`;
          const lines = page(one, two), k = lines.indexOf(one);
          const start = lines.slice(0, k).reduce((s, l) => s + l.length + 1, 0);
          const text = lines.join("\n"), s1 = start + label.length + 1, s2 = start + one.length + 1 + (way === "leading spaces" ? LEAD.length : 0);
          const r = readable(text, [...(head.length > open ? [[s1 + open, s1 + head.length]] : []), [s2 + Math.max(0, open - i), s2 + rest.length]]);
          row.points++; all.points++; all.chars += r.chars; all.shown += r.shown;
          if (r.shown) { row.left++; all.left++; }
          add(ways, i === 0 ? "after the label" : way, r.shown); add(pages, layout, r.shown);
          if (r.shown && misses && (misses === "all" || misses === kind)) console.log(`${kind} | ${way} | ${layout} |`, JSON.stringify(lines.slice(k, k + 2).join("\n")), "→", JSON.stringify(r.text.split("\n").slice(k, k + 2).join("\n")));
        }
      }
    }
  }
}

const share = (a, b) => `${(100 * a / Math.max(1, b)).toFixed(1)}%`;
if (!misses) {
  console.log(`${set} set, seed ${seed}, ${each} of each kind, ${all.points} pages`);
  console.log(`${"kind".padEnd(24)}${"unlabelled too".padEnd(16)}${"on one line".padEnd(13)}broken`);
  for (const [kind, r] of table) console.log(`${kind.padEnd(24)}${(r.bare ? "yes" : "label only").padEnd(16)}${share(r.wholeLeft, r.whole).padEnd(13)}${share(r.left, r.points)}`);
  console.log(`part stayed readable: ${share(all.left, all.points)} of break points (${all.left} of ${all.points}); ${share(all.shown, all.chars)} of the values' letters and digits`);
  console.log([...ways].map(([k, t]) => `${k} ${share(t.left, t.points)}`).join(" | "));
  console.log([...pages].map(([k, t]) => `${k} ${share(t.left, t.points)}`).join(" | "));
}
