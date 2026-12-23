// Whose name is masked: a person's is, a business's isn't (docs/gdpr/PII_LAYER.md, "name"). It writes the same sentence
// round made-up people and made-up businesses, with every ending a sentence can have, and reads them with the detector the
// server uses. A person counts as missed when part of their name stays readable; a business as lost when part is masked.
//
//   node supabase/eval/pii/names.mjs                     the first set
//   node supabase/eval/pii/names.mjs --set second        other names and sentences, for proving a fix
//   node supabase/eval/pii/names.mjs --detector <path>   another copy of detect.ts (the one before a fix)
//   node supabase/eval/pii/names.mjs --show 20           some of what went wrong
//
// Every name is made up here. No model, no network, nothing real.
import { pathToFileURL } from "node:url";
import { resolve } from "node:path";

const arg = (name, or) => { const i = process.argv.indexOf(`--${name}`); return i < 0 ? or : process.argv[i + 1]; };
const second = arg("set", "first") === "second", show = Number(arg("show", 0));
const here = new URL("../../functions/_shared/pii/detect.ts", import.meta.url);
const { detect } = await import(arg("detector", null) ? pathToFileURL(resolve(arg("detector"))).href : here.href);

const PEOPLE = second
  ? ["Ingeborg Threlkeld", "Kwabena Mbatha", "Marisol Quintanar", "Rhodri Abernathy", "Delphine Szczepanek", "Tobiasz Ystrad"]
  : ["Una Corrigan", "Desmond Okonjo", "Halvard Lindqvist", "Ottavia Marchetti", "Priya Vance", "Keziah Featherstone"];
const BUSINESSES = second
  ? ["Thistle Barn", "Oak And Ember", "Harbourline", "The Quiet Fox", "Velvet Anchor", "Fennimore Crisp", "Sprocket Yard", "Luma"]
  : ["Copper Kettle", "Blue Finch", "Marlowe Tile", "The Salt Room", "Brightwater", "Pebble Lane", "Nordlys", "Wren Works"];

// People are named beside something that says so: a label, a title, a greeting, a signature, a word that takes a person.
const PERSON = second
  ? ["Passenger: {}#", "Lead guest: {}#", "Hello {},\nYour table is ready.", "Kind regards,\n{}", "Mrs {} will meet you there#", "The appointment is with Dr {}#",
    "Your driver is {}#", "Checked in by {}#", "On behalf of {}#", "Dinner with {} at 19:30#", "Coffee with {}#", "Reserved for {}#", "Many thanks,\n{}\nFront desk"]
  : ["Guest: {}#", "Name: {}#", "Dear {},\nThank you for your booking.", "Best regards,\n{}", "Mr {} will meet you there#", "Your appointment is with Ms {}#",
    "Your host is {}#", "Served by {}#", "In the name of {}#", "Lunch with {} at 12:30#", "Meeting with {}#", "Booked by {}#", "My name is {}#"];
const BUSINESS = second
  ? ["Thank you for dining with {}#", "Your reservation with {} is confirmed#", "We look forward to welcoming you to {}#", "Thank you for your order from {}#", "Payment to {}#",
    "{}#\n14 Copper Street, Eskholme", "Welcome to {}#", "Your stay at {}#", "Thanks for choosing {}#", "You have booked with {}#", "Collected from {}#", "Hello from {}#", "Receipt from {}#"]
  : ["Thank you for booking with {}#", "Your order with {} is on its way#", "See you soon at {}#", "Thanks for visiting {}#", "Paid to {}#",
    "{}#\n3 Mill Row, Thornmere", "Your table at {} is booked#", "A message from {}#", "Your visit to {}#", "Appointment with {}#", "Tickets from {}#", "Greetings from {}#", "Your parcel from {}#"];
// What follows the name: nothing, a mark, or a full stop and the next sentence.
const ENDS = second
  ? ["", ".", "!", ",", "\nTotal 24.10", ". Table for two at 20:00.", ". Parking is free.", ". Kids eat free on Sundays.", ". Bring photo ID."]
  : ["", ".", "!", ",", "\nSaturday 9 January 2027", ". See you at 19:30.", ". Doors open at 18:00.", ". Please arrive early.", ". Room 14 is ready."];

const shown = { person: [], business: [] };
function run(kind, names, frames) {
  let all = 0, wrong = 0;
  const by = new Map();
  for (const frame of frames) for (const name of names) for (const end of frame.includes("#") ? ENDS : [""]) {
    const text = frame.replace("{}", name).replace("#", end), at = text.indexOf(name);
    const masked = new Uint8Array(text.length);
    for (const s of detect(text)) masked.fill(1, s.start, s.end);
    const hidden = [...name].filter((ch, i) => /\p{L}/u.test(ch) && masked[at + i]).length, letters = name.replace(/\P{L}/gu, "").length;
    const bad = kind === "person" ? hidden < letters : hidden > 0;
    const row = by.get(end) ?? [0, 0]; row[1]++; all++;
    if (bad) { row[0]++; wrong++; shown[kind].push(text.replace(/\n/g, " / ")); }
    by.set(end, row);
  }
  return { all, wrong, by };
}
const pct = (a, b) => `${(100 * a / b).toFixed(1)}%`;
const people = run("person", PEOPLE, PERSON), shops = run("business", BUSINESSES, BUSINESS);
console.log(`${second ? "second" : "first"} set\n${"after the name".padEnd(34)}${"people missed".padEnd(16)}businesses masked`);
for (const end of ENDS) console.log(`${JSON.stringify(end).padEnd(34)}${pct(...people.by.get(end)).padEnd(16)}${pct(...shops.by.get(end))}`);
console.log(`${"all".padEnd(34)}${pct(people.wrong, people.all).padEnd(16)}${pct(shops.wrong, shops.all)}   (${people.all} and ${shops.all} texts)`);
const some = (list) => list.filter((_, i) => i % Math.max(1, Math.floor(list.length / show)) === 0).slice(0, show);
if (show) { console.log("\npeople missed:\n" + some(shown.person).join("\n")); console.log("\nbusinesses masked:\n" + some(shown.business).join("\n")); }
