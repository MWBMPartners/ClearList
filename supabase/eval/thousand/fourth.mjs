#!/usr/bin/env node
// A fourth, small set about one thing only: a notice that follows a booking, and whether it is tied to the right one.
//   node supabase/eval/thousand/fourth.mjs --to <folder>
// q0001–q0070 (`half: "linked"`): a booking, then a notice about it. q0071–q0100 (`half: "apart"`): a booking, or two, then
// something that mustn't be tied to the wrong one, or to any. Each scenario's `aim` says what it tries, dealt independently of
// everything else about it. Written from how such businesses write to people. The server's code that ties a notice to a booking,
// its tests and every run's results were left closed while this was written.
import { mkdirSync, writeFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { flag } from "../live/server.mjs";
import { BOOKED, cap, kindOf, pad, pen as firstPen } from "./forms.mjs";
import { scenarios } from "./make.mjs";
import { EVERYDAY, OPAQUE, SAID, TONGUES, TOPICS } from "./topics4.mjs";

export const l = (s) => s.split("|"), times = (parts) => parts.flatMap(([v, n]) => Array(n).fill(v));
const POOL = {
  words: {
    first: l("Aurelie|Barnaby|Cressida|Desmond|Eluned|Fergus|Ghislaine|Horatio|Ilse|Jemima|Kasimir|Lysander|Montague|Ned|Ophelia|Prudence|Rufina|Seraphina|Thaddeus|Ulrich|Vivek|Wendell|Xiomara|Zadie"),
    last: l("Applegarth|Blenkinsop|Crabtree|Dollimore|Entwistle|Fanshawe|Greenhalgh|Hathersage|Inglethorpe|Juxon|Kilbride|Lonsdale|Mompesson|Nakamura|Ollerenshaw|Popplewell|Ramsbottom|Swindlehurst"),
    town: l("Applemere|Burnt Oakley|Cobblers Reach|Dunsop Magna|Eelwick|Folly Cross|Gannet Point|Hobhole|Ilderton Quay|Jessamy|Knott End Parva|Limpet Bay|Monks Barrow|Nunsmoor|Osier Bridge|Plover Sands"),
    hall: l("Orangery|Sail Loft|Threshing Floor|Observatory|Turbine Room|Guildhall Cellar|Weaving Shed|Lido|Pump Room|Malthouse|Cloister|Winter Garden"),
    brand: l("Applejack & Rowe|Beeswing|Candlewick Row|Dandelion Clock|Eiderdown|Foxglove & Son|Greyhound Lane|Hatstand|Isinglass|Jackstraw|Kittiwake|Lamplight Company|Merrythought|North by Nettle|Oddfellow Court|Quillfeather"),
    street: l("Anchor Loke|Baker's Dozen|Candle Court|Dovehouse Way|Elbow Lane|Friary Stairs|Gimcrack Hill|Hatters' Row"),
  },
  local: {
    fr: ["Salle des Fileuses|Le Grand Séchoir|Pavillon du Lac", "Maison Clochette|Atelier Plume|Au Vieux Phare", "rue des Lanternes|allée du Verger", "Aigrefeuille-sur-Lac|Pontclair"], de: ["Spinnereisaal|Großes Trockenhaus|Pavillon am See", "Haus Glöckchen|Werkhof Feder|Am Alten Leuchtturm", "Laternengasse|Obstgartenweg", "Seefelden am Moor|Klarbrück"],
    es: ["Sala de las Hilanderas|El Secadero|Pabellón del Lago", "Casa Campanilla|Taller Pluma|El Faro Viejo", "calle de los Faroles|paseo del Huerto Alto", "Lagunaclara|Puenteclaro"], it: ["Sala delle Filatrici|L'Essiccatoio|Padiglione del Lago", "Casa Campanella|Bottega Piuma|Al Vecchio Faro", "via delle Lanterne|viale del Frutteto", "Lagochiaro|Pontechiaro"],
    nl: ["De Spinzaal|Het Droogpakhuis|Paviljoen aan het Meer", "Huis Klokje|Werkhuis Veer|De Oude Vuurtoren", "Lantaarnstraat|Boomgaardpad", "Meerveld|Helderbrug"], pt: ["Sala das Fiandeiras|O Secador|Pavilhão do Lago", "Casa Campainha|Oficina Pluma|O Farol Velho", "rua das Lanternas|alameda do Pomar", "Lagoa Clara|Ponte Clara"],
    sv: ["Spinnsalen|Torkhuset|Sjöpaviljongen", "Hus Blåklocka|Verkstad Fjäder|Gamla Fyren", "Lyktgatan|Fruktgårdsvägen", "Sjöklara|Klarbro"], pl: ["Sala Prządek|Stara Suszarnia|Pawilon nad Jeziorem", "Dom Dzwoneczek|Pracownia Pióro|Stara Latarnia", "ulica Latarniowa|aleja Sadowa", "Jezierzany Małe|Jasny Most"],
    da: ["Spindesalen|Tørrehuset|Søpavillonen", "Hus Blåklokke|Værksted Fjer|Det Gamle Fyrtårn", "Lygtegade|Frugthaven", "Søklar|Klarebro"], tr: ["İplikçiler Salonu|Kurutma Evi|Göl Köşkü", "Çıngırak Evi|Tüy Atölyesi|Eski Fener", "Fenerler Sokak|Meyvelik Yolu", "Gölpınar Köyü|Akköprü"],
    cs: ["Sál přadlen|Stará sušárna|Pavilon u jezera", "Dům Zvoneček|Dílna Pírko|Starý maják", "Lucernová ulice|Sadová alej", "Jezeřany|Světlý Most"],
  },
  english: { price: "Each", total: "Comes to", due: "Send it by", ref: "Booking ID", booked: "", moved: "", now: "", cancelled: "", from: "Nights from", until: "up to", tickets: "Each" },
  codes: ["QF", "NB", "SJ", "OW", "YP", "BR"],
};

// ── codes ──
export const LETTERS = "BCDFGHJKLMNPQRSTVWXYZ", some = (r, from, n) => Array.from({ length: n }, () => r.pick([...from])).join(""), digits = (r, n) => some(r, "0123456789", n).replace(/^0/, "4");
/** How businesses print their codes: [what it looks like, how many of a hundred, one of them]. */
const FORMATS = {
  "digits": [10, (r) => digits(r, 7)], "a short number": [4, (r) => digits(r, 4)], "letters only": [8, (r) => some(r, LETTERS, 6)], "letters and digits": [10, (r) => `${some(r, LETTERS, 1)}${digits(r, 2)}${some(r, LETTERS, 1)}${digits(r, 5)}`],
  "hyphen: a word and a number": [9, (r) => `${r.pick(l("OTTER|MAPLE|RIVET|SALMON|TULIP|WALNUT|COMET|PEBBLE"))}-${digits(r, 4)}`], "hyphen: a prefix and noughts": [9, (r) => `${r.pick(["RSV", "BKG", "WEB", "ORD"])}-000${digits(r, 5)}`], "hyphen: groups of digits": [8, (r) => `00${digits(r, 2)}-${digits(r, 4)}-${r.int(1, 9)}`],
  "hyphen: small letters": [6, (r) => `${r.int(2, 9)}${some(r, "abcdef", 1)}${r.int(2, 9)}${some(r, "abcdef", 1)}-${r.int(2, 9)}${r.int(2, 9)}${some(r, "abcdef", 2)}`], "hyphen: digits and a letter": [8, (r) => `${r.int(21, 29)}-${digits(r, 3)}-${some(r, LETTERS, 1)}`],
  "slash": [12, (r) => r.pick([() => `${some(r, LETTERS, 1)}/${digits(r, 4)}/${r.int(11, 98)}`, () => `${r.int(11, 98)}/${some(r, LETTERS, 1)}/${digits(r, 4)}`])()], "spaces: digits": [9, (r) => `${digits(r, 3)} ${digits(r, 3)} ${digits(r, 3)}`], "spaces: letters and digits": [7, (r) => r.pick([() => `${r.pick(POOL.codes)}${r.int(2, 9)} ${some(r, LETTERS, 1)}${r.int(2, 9)}${some(r, LETTERS, 1)}`, () => `${r.int(11, 98)} ${some(r, LETTERS, 1)} ${digits(r, 4)}`])()],
};
/** The next code along, as the next customer would be given: one character apart. */
const nextTo = (code) => code.replace(/[0-9A-Za-z](?=[^0-9A-Za-z]*$)/, (x) => /\d/.test(x) ? String((Number(x) + 1) % 10) : x === "Z" ? "Y" : x === "f" ? "e" : String.fromCharCode(x.charCodeAt(0) + 1));

/** What stands beside the notice. "#" is the sender, the date, the number or the sum. */
const BESIDE = {
  from: ["From: #", "Sender  #"], sent: ["Sent: #", "Date: #", "Received #"], phone: ["Any trouble, ring #", "Tel #", "We're on # till six"], back: ["# is on its way back to you", "Refund: #"], paid: ["Your # carries over", "Already paid: #"],
  customer: ["Customer number #", "Member no. #", "Client #"], voucher: ["Have a coffee on us: #", "# takes a bit off your next visit", "Voucher #, good until you use it"], sign: ["#", "# team", "From all of us at #"],
};
const LABELS = ["Reservation number", "Booking ID", "Confirmation number", "Order number", "Appointment ID", "Order no.", "Ticket number"];
const ODD = ["On our sheet you are", "Say this at the gate:", "Ask for", "Our docket:", "Type this in at the door:", "Look on the board for", "Job sheet", "What we call it here:", "Locator", "Your slip says", "Keyed in as", "Folder"];
const INSIDE = ["When you write back, put # in the subject line.", "On our side this was #.", "Anything you send us should carry #.", "Tell whoever picks up that it's about #.", "We had it in the system as #.", "The till will know you by #.", "Give them # at the counter and they'll find you."];
export const PLACES = ["after a usual label", "after an unusual phrase", "alone on the next line", "inside a sentence"];

/** One of several, where there are several. */
const one = (c, v) => Array.isArray(v) ? c.any(...v) : v;
const filled = (list, value) => list.map((s) => s.replace("#", () => value));
/** The lines that print a code: on the booking's own page (`first`), or on the notice. */
function coded(c, code, place, first = false) {
  if (c.shared?.[1] === code) return [`${c.shared[0]}: {ref:${code}}`];
  const { LABELS, ODD, INSIDE, SAID } = c.w, own = SAID[c.language], ref = `{ref:${c.w.printed?.(c, code, first) ?? code}}`, label = own ? own.label : c.label ?? c.any(...c.w.labels?.(c) ?? LABELS);
  if (place === "none") return [];
  if (place === "inside a sentence") return [own ? own.inside.replace("{ref}", ref) : c.any(...INSIDE).replace("#", ref)];
  if (place === "after an unusual phrase") return [`${own ? `${own.odd}:` : c.any(...ODD)} ${ref}`];
  if (place === "alone on the next line") { const said = (own ? c.any(own.label, own.odd) : c.any(label, label, ...ODD)).replace(/:$/, ""); return c.r.chance(0.5) ? [said, ref] : [`${said}\n${ref}`]; }
  return [`${label}${c.any(":", "")} ${ref}`];
}

// ── the pen ──
const penOf = (w) => (r, o) => {
  const c = firstPen(r, { ...o, pool: w.POOL }), p = c.plan = o.plan;
  c.w = w;
  c.code = () => w.FORMATS[p.format][1](r);
  if (w.extras) return Object.assign(c, w.extras(c, r, p));
  c.label = p.sameLabel ? r.pick(LABELS) : null;
  // What the page prints besides, the same on every page of one business: the number it knows this person by, and its telephone.
  c.customer = c.any(`${r.int(11, 98)} ${r.int(1000, 9999)}`, String(r.int(20000, 99999)), `${some(r, LETTERS, 1)}${r.int(1000, 9999)}`);
  c.phone = { US: `(312) 555-01${r.int(10, 99)}`, CA: `(604) 555-01${r.int(10, 99)}`, FR: `01 99 00 ${r.int(10, 99)} ${r.int(10, 99)}`, DE: `030 23125 ${r.int(100, 999)}`, GB: `0117 496 0${r.int(100, 999)}` }[c.country] ?? `+44 117 496 0${r.int(100, 999)}`;
  c.voucher = c.any(`SORRY${r.pick([10, 15, 20])}`, `COMEBACK${r.pick([10, 15])}`, `BREW-${r.int(1000, 9999)}`, `TREAT ${r.int(2, 9)}${some(r, LETTERS, 1)}${r.int(2, 9)}`);
  c.shared = p.shared ? { "a customer number": ["Customer number", c.customer], "a venue code": ["Venue code", `${some(r, LETTERS, 2)}${r.int(100, 999)}`], "a voucher code": ["Paid with voucher", `GIFT-${r.int(1000, 9999)}`] }[p.shared] : null;
  return c;
};
/** A date in other print: the first day and the last of a stay, or a day and an hour. */
function days(c, w) {
  const bare = w.text.replace(`${c.say.from} `, ""), cut = bare.includes(" – ") ? " – " : ` ${c.say.until.toLowerCase()} `;
  return bare.split(cut);
}
const reprint = (w, text) => ({ ...w, text, truth: (roles) => w.truth(roles).replace(/@[\s\S]*$/, () => `@${text}`) });
/** The day a booking was for, as a later page may name it, without its hour. It may be given as a date, or left out. */
function dayOf(c, booking) {
  const [, start, , , text] = /^d (.+?)(\.\.(\S+))? \S+ R @([\s\S]+)$/.exec(booking.truth.find((t) => /^d \S+ \S+ R @/.test(t))), day = start.split("T")[0], [first] = days(c, { text }), said = text.includes(c.say.from) || text.includes(" – ") ? first : text.slice(0, text.lastIndexOf(", "));
  return { text: said, start, truth: `d ?${day} starts,past,unknown @${said}` };
}

// ── the bookings ──
const BOOKED_AS = ["That's you booked", "We have you on the list", "All signed up, thank you", "Settled. Can't wait to meet you", "Your place is safe with us"];
const typed = (kind) => cap(kind.type);
/** The codes a booking page prints: its own, and one that this person's other bookings with the business have too. */
export function codes(c, ref) { const s = c.shared; return [...(s && c.plan.shareOnly ? [] : coded(c, ref, c.plan.earlier, true)), ...(s ? [`${s[0]}: ${c.plan.shareOnly ? `{ref:${s[1]}}` : s[1]}`] : c.plan.beside.customer && c.plan.customerBefore ? [c.en ? c.w.BESIDE.customer[0].replace("#", c.customer) : c.w.SAID[c.language].customer.replace("{customer}", c.customer)] : [])]; }
/** What sets off out of doors is met somewhere, not held in a room. */
const OUTDOORS = new Set(["boats", "balloon", "airport", "coachtrips", "ghosts", "surfing"]);
const FORMS = {
  ticket(c, title, kind) {
    const by = c.by ?? c.brand(), hall = c.hall(), w = c.when({ style: "timed" }), m = c.money(9, 85), ref = c.shared && c.plan.shareOnly ? c.shared[1] : c.code(), seat = c.en ? c.any(`Row ${c.r.int(2, 19)}, place ${c.r.int(1, 30)}`, `Group ${c.any("red", "green", "blue")}`, "Come to the side entrance") : null;
    return { by, surfaces: ["ticket", "email", "web"], lines: [`# ${title}`, typed(kind), w.text, c.en && OUTDOORS.has(topicOf(c, kind).key) ? `Meet at the ${hall.replace(/^The /, "")}` : hall, ...(seat ? [seat] : []), m.text, ...codes(c, ref), by], booking: { kind: "event", ref, paid: m.text }, truth: [kindOf(kind, "ticket"), `f ${title}`, `p event:${hall}`, w.truth("starts"), m.truth, BOOKED] };
  },
  appt(c, title, kind) {
    const by = c.by ?? c.brand(), w = c.when({ style: "timed" }), ref = c.shared && c.plan.shareOnly ? c.shared[1] : c.code(), more = c.en && c.r.chance(0.5) ? [c.any("Somebody over 18 needs to be there", "We'll text when we set off", "Wear something you don't mind spoiling", "Allow an hour and a half")] : [];
    return { by, surfaces: ["email", "chat", "web", "paper"], lines: [by, c.en ? c.any(...BOOKED_AS) : c.say.booked, title, typed(kind), w.text, ...codes(c, ref), ...more], booking: { kind: "event", ref }, truth: [kindOf(kind, "appointment,booking"), `f ${title}`, `f ${by}`, w.truth("starts"), BOOKED] };
  },
  stay(c, title, kind) {
    const by = c.by ?? c.brand(), made = c.when({ style: "multi" }), w = made, m = c.money(45, 260), ref = c.shared && c.plan.shareOnly ? c.shared[1] : c.code();
    return { by, surfaces: ["email", "web", "paper"], lines: [`# ${title}`, typed(kind), w.text, c.town, `${c.say.total} ${m.text}`, ...codes(c, ref), by], booking: { kind: "hotel", ref, paid: m.text }, truth: [kindOf(kind, "stay,booking,reservation"), `f ${title}`, m.truth, w.truth("starts"), BOOKED] };
  },
};

// ── what the notices say ──
/** [the words, which bookings they suit when not all]. "{new}" is the new date, "{old}" the day it was. */
const OFF = [["This has fallen through, I'm sorry to say."], ["You're no longer down for this, as you asked us on the phone."], ["We have stood the team down and are sending your money back."], ["Please ignore our earlier message: we can't do this one."], ["We've rubbed your name out, so your day is free again."],
  ["This has been withdrawn and there is nothing left for you to do."], ["The pipes have burst and we are closed until further notice. Make other plans for the day, please."], ["We got your note that you're busy that day. Somebody from the waiting list has it now."], ["Regretfully we are pulling out of this one."], ["Too few people signed up, so nobody will be there on the day.", "ticket"],
  ["All undone for you. Thanks for telling us in good time."], ["There will be nothing on that day now. Every penny goes back to the card you used."], ["We're shutting for good at the end of the month and can't honour this."], ["Consider yourself released: we have closed your booking without a fee."], ["You changed your mind and that's fine. We've struck it off."],
  ["The storm took half our roof, so we can't keep this one."], ["Our van has died and we won't be coming out to you.", "appt"], ["The person you were going to see has left, and we have no one to put in their place.", "appt"], ["Your host can no longer take you in, and the whole amount is on its way back.", "stay"], ["The room has gone back to its owners, so there is no bed for you here.", "stay"],
  ["The company has gone home early from its tour. Your ticket won't open the door, and we've paid you back.", "ticket"], ["The organisers have pulled the plug. Keep your ticket as a souvenir.", "ticket"]];
const OFF_PLAIN = [["This is cancelled."], ["We have cancelled your reservation, as requested."], ["Cancellation notice"], ["Status: cancelled"], ["The organiser has cancelled."], ["Cancelled by you"], ["Cancelled and refunded in full"], ["Please note that this date has been cancelled."], ["CANCELLED"], ["We regret that we must cancel."]];
const MOVED = [["{new} is yours now instead."], ["Two parties were given the same slot, so it's {new} for yours."], ["Please cross out what we told you and write in {new}."], ["You're down for {new} from now on."], ["As agreed on the phone, {new} it is."], ["We jumped the gun with the first date. The right one is {new}."], ["The snow beat us. We'll have another go on {new}."],
  ["We have carried you over to {new}, at no extra cost."], ["Same place, same people, another day: {new}."], ["There was a swap with another group, which puts you on {new}."], ["We've let the old time go and are holding {new} for you."], ["Your spot slides along to {new}."], ["It turns out {old} is a holiday, so we'll open up for you on {new}.", "ticket"], ["{old} is no good for our driver. It'll be {new}.", "appt"],
  ["Nothing changes except the day, which is {new}."], ["You wanted a different slot and one has opened up: {new}."], ["Somebody's off sick, so expect us on {new} instead.", "appt"], ["Your old ticket still works, only now it's for {new}.", "ticket"], ["The rooms are being painted, so your nights are now {new}.", "stay"], ["Swap {old} for {new} in your diary, please."]];
const MOVED_PLAIN = [["This has been rescheduled to {new}."], ["We have rescheduled you for {new}."], ["Rescheduling notice\nNew day and time: {new}"], ["Status: rescheduled\nStarts {new}"], ["The organiser has rescheduled.\nUpdated date: {new}"], ["Rescheduled by you: {new}"], ["RESCHEDULED\n{new}"], ["Rescheduled at our end, with apologies. New slot: {new}"], ["Your visit is rescheduled and starts {new}."], ["Rescheduled from {old} to {new}"]];
const AGAIN = ["Sending this once more in case the first one went astray.", "Here it is again for your files.", "Your copy, as you asked.", "You asked us to resend this.", "Another copy, now that you've changed your email address."];

const ABOUT = "cancel,annul,storn,avbok,odwoł,aflys,iptal,zruš,geannuleerd,reschedul,moved,appointment,booking,reservation,notice";
/** The nth of the ones that suit this kind of booking. */
const pick = (all, n, form) => { const fits = all.filter(([, only]) => !only || only === form); return (all[n % all.length][1] ?? form) === form ? all[n % all.length][0] : fits[n % fits.length][0]; };

/** What else stands on the page: [lines before everything, lines among the rest, their dates]. */
function beside(c, what, by, paid) {
  const { header, phone, price, customer, voucher } = c.plan.beside, { BESIDE } = c.w, own = c.w.SAID[c.language], top = [], rest = [], truth = [], fill = (s, k, v) => s.replace(`{${k}}`, v);
  if (header) {
    const day = c.r.int(16, 21), at = [c.r.int(7, 19), c.r.int(0, 59)], text = new Intl.DateTimeFormat(`${c.language}-${c.country}`, { timeZone: "UTC", day: "numeric", month: c.any("long", "short"), year: "numeric", hour: "2-digit", minute: "2-digit" }).format(new Date(Date.UTC(2026, 11, day, ...at))).replace(/[\u00a0\u202f]/g, " ");
    top.push(own ? `${own.from}: ${by}` : c.any(...filled(BESIDE.from, by)), own ? `${own.sent} ${text}` : c.any(...filled(BESIDE.sent, text)));
    truth.push(`d ?2026-12-${day}T${pad(at[0])}:${pad(at[1])} made,issued,past,unknown @${text}`);
  }
  if (phone) rest.push(own ? fill(own.phone, "phone", c.phone) : c.any(...filled(BESIDE.phone, c.phone)));
  if (price) { const text = paid ?? c.money(12, 90).text; rest.push(what === "cancel" ? own ? fill(own.price, "price", text) : c.any(...filled(BESIDE.back, text)) : own ? `${c.say.total}: ${text}` : c.any(...filled(BESIDE.paid, text))); }
  if (customer) rest.push(own ? fill(own.customer, "customer", c.customer) : c.any(...filled(BESIDE.customer, c.customer)));
  if (voucher) rest.push(own ? fill(own.voucher, "voucher", c.voucher) : c.any(...filled(BESIDE.voucher, c.voucher)));
  return { top, rest: c.r.shuffle(rest), truth };
}

/** One notice about one booking. `names` the booking by its title, only by what kind of thing it is, or in other words of the sender's
 *  than its page had (`w.other`: title → words); `old`: says the day it was. */
export function notice(c, what, booking, title, kind, { code = booking.booking.ref, place = c.plan.place, names = c.plan.names, old = c.plan.old, form = booking.form, plain = c.plan.said === "plainly" } = {}) {
  const { SAID, OFF, OFF_PLAIN, MOVED, MOVED_PLAIN } = c.w, own = SAID[c.language], was = dayOf(c, booking), extra = beside(c, what, booking.by, booking.booking.paid);
  let said = own ? one(c, what === "cancel" ? plain ? own.off : own.offEveryday : plain ? own.moved : own.movedEveryday) : (c.w.pick ?? pick)(what === "cancel" ? plain ? OFF_PLAIN : OFF : plain ? MOVED_PLAIN : MOVED, c.plan.n, form, topicOf(c, kind).key, old, title), w = null;
  if (what === "change") {
    // Another day than the one it was, and with its year or its weekday: a year the server fills in on the plan it moves is
    // counted as invented by the frozen marking, so a right answer would be marked wrong.
    do w = c.when(form === "stay" ? { style: "multi", far: 12 } : { style: "timed", far: 12 }); while (w.start.split("T")[0].slice(-5) === was.start.split("T")[0].slice(-5) || w.truth("starts").startsWith("d --"));
    const [a, b] = form === "stay" ? days(c, w) : [];
    w = reprint(w, a ? c.en && !/ to \{new\}/.test(said) ? `${a} to ${b}` : `${a} – ${b}` : c.en && c.r.chance(0.5) && /[a-z.]$/.test(said.split("{new}")[0].trim()) ? w.text.replace(/, (?=[^,]+$)/, " at ") : w.text);
  }
  const quoted = said.includes("{old}"), dated = old || quoted;
  said = said.replace("{old}", () => was.text).replace("{new}", () => w.text).replace(/^\p{Ll}/u, (x) => x.toUpperCase()).split("\n");
  // A day the notice names in its own words isn't given twice.
  const thing = names === "title" ? title : names === "other" ? c.w.other(title) : own ? cap(kind.type) : `Your ${kind.type}`, about = [old && !quoted ? own || names !== "kind" ? `${thing}, ${was.text}` : `${thing} on ${was.text}` : thing];
  const number = coded(c, code, place), sign = extra.top.length ? [] : [c.en ? c.any(...filled(c.w.BESIDE.sign, booking.by)) : booking.by];
  const lines = c.r.pick([() => [...about, ...said, ...number, ...extra.rest], () => [...said, ...about, ...extra.rest, ...number], () => [...number, ...about, ...said, ...extra.rest], () => [...about, ...number, ...said, ...extra.rest]])();
  return { surfaces: extra.top.length ? ["email", "web", "paper"] : ["email", "chat", "web", "paper"], lines: [...extra.top, ...lines, ...sign], booking: { ...booking.booking, ref: place === "none" ? "" : code }, ...(w ? { moved: w } : {}),
    truth: [kindOf(kind, ABOUT), ...(names === "title" ? [`f ${title}`] : []), ...(w ? [w.truth("starts")] : []), ...(dated ? [was.truth] : []), ...extra.truth, BOOKED, ...(what === "cancel" ? ["no remind,calendar"] : [])] };
}

// ── what must be kept apart ──
export const topicOf = (c, kind) => [...c.w.TOPICS, ...c.w.TONGUES.flatMap((t) => t.topics)].find((t) => t.kinds.includes(kind));
const isOf = (c, title, kind) => { const t = topicOf(c, kind); return { title, kind: { type: kind.type, ab: kind.ab, concepts: kind.concepts }, topic: { under: t.under, wide: t.wide } }; };
/** Another booking of theirs, or of somebody else: on another day than the first. */
export function another(c, first, { title, kind, by }) {
  const form = c.r.pick(kind.forms), mine = c.by, was = dayOf(c, first).start.slice(-11, -6) || "";
  let made;
  c.by = by;
  do made = c.w.FORMS[form](c, title, kind); while (dayOf(c, made).start.split("T")[0].slice(-5) === dayOf(c, first).start.split("T")[0].slice(-5) || made.booking.ref && made.booking.ref === first.booking.ref && !c.shared);
  c.by = mine;
  return { ...made, form, title, is: isOf(c, title, kind), was };
}
const elsewhere = (c, kind) => { const t = c.r.pick(c.w.TOPICS.filter((t) => t.family !== topicOf(c, kind).family)), k = c.r.pick(t.kinds); return { title: c.r.pick(k.titles), kind: k }; };
const sibling = (c, title, kind) => { const k = c.r.pick(topicOf(c, kind).kinds); return { title: c.r.pick(k.titles.filter((x) => x !== title)), kind: k }; };

/** What is said around somebody else's notice when it is passed on. "#" is their name. */
const PASSED = { on: ["# asked me to pass this on", "this one is #'s, can you tell them?"], back: ["I'll let # know", "oh no, poor #"], message: "Forwarded message" };
/** A page that speaks of cancelling and cancels nothing. */
const PAGES = [
  (c, by) => ["# How to change or cancel", "Tell us two days ahead and you pay nothing.", "Later than that, half the price is kept.", "If it is us who cancel, you get everything back.", by],
  (c, by) => [`# ${by}: news for the new year`, "Last year we cancelled only three dates, all of them for snow.", "From spring there will be a loyalty card and longer opening hours.", "Had enough of us? Unsubscribe below."],
  (c, by) => ["# Questions people ask", "Can I swap my day? Yes, once, for nothing.", "What if you reschedule? We always ring first.", "Is my money safe if something is cancelled? Yes.", `${by}, ${c.phone}`],
  (c, by) => ["# Two minutes for a survey?", "Bookings cancelled at the last moment cost small places like ours a great deal.", "Would you mind paying a deposit? Tell us what you think.", `Customer number ${c.customer}`, by],
  (c, by) => ["# Our new terms", "A cancelled booking will be paid back within a week, not a month.", "Bookings you have already made are safe and stay as they are.", `Customer number ${c.customer}`, by],
];

/** By its title, unless the plan has it in other words. */
const called = (c) => c.plan.names === "other" ? "other" : "title", titled = (c, title) => called(c) === "title" ? title : null;
export const APART = {
  // Two of theirs with one business, told apart by title and day alone: the notice belongs to the one it names.
  "one code on two bookings"(c, what, first, title, kind) {
    const other = { ...another(c, first, { ...sibling(c, title, kind), by: first.by }) }, about = c.plan.of === "second" ? other : { ...first, title, kind };
    const made = notice(c, what, about, about.title, about.is ? topicOf(c, kind).kinds.find((k) => k.type === about.is.kind.type) : kind, { code: c.shared[1], place: c.plan.place, names: called(c), old: c.plan.old, form: about.form });
    return { ...made, also: other, to: c.plan.of === "second" ? "b" : "a", own: { title: titled(c, about.title), is: about.is ?? isOf(c, title, kind) } };
  },
  "another booking, another code"(c, what, first, title, kind) {
    const like = c.plan.like, it = like === "the same title on another day" ? { title, kind, by: first.by } : like === "the same business" ? { ...sibling(c, title, kind), by: first.by } : elsewhere(c, kind), other = another(c, first, it);
    return { ...notice(c, what, other, it.title, it.kind, { names: called(c), old: true, form: other.form }), own: { title: titled(c, it.title), is: other.is, topic: topicOf(c, it.kind).key } };
  },
  "a code that matches nothing they have"(c, what, first, title, kind) {
    const near = c.plan.like === "one character apart", it = near ? { ...sibling(c, title, kind), by: first.by } : { title, kind, by: first.by }, other = another(c, first, it);
    return { ...notice(c, what, other, it.title, it.kind, { code: near ? nextTo(first.booking.ref) : other.booking.ref, form: other.form }), own: { title: near ? it.title : null, is: other.is } };
  },
  "a page that mentions cancelling"(c, what, first) {
    return { surfaces: ["email", "web", "paper"], lines: c.w.PAGES[c.plan.n](c, first.by), booking: undefined, truth: ["ab newsletter|news|terms|conditions|policy|help|question|faq|information|survey|page|cancel|update", "no remind,calendar"], own: { title: null, is: undefined } };
  },
  // Somebody else's, passed on.
  "somebody else's, forwarded"(c, what, first, title, kind) {
    const it = c.plan.like === "the same thing as theirs" ? { title, kind, by: first.by } : elsewhere(c, kind), other = another(c, first, it), { PASSED } = c.w, name = c.first(), made = notice(c, what, other, it.title, it.kind, { names: called(c), old: true, form: other.form }), chat = c.plan.like === "in a chat";
    return { ...made, surfaces: chat ? ["chat"] : ["email"], lines: chat ? [`> ${c.any(...filled(PASSED.on, name))}`, ...made.lines.map((x) => `> ${x.replace(/\n/g, "\n")}`), `< ${c.any(...filled(PASSED.back, name))}`] : [PASSED.message, `To: {name:${name} ${c.person().split(" ").slice(1).join(" ")}}`, ...made.lines], own: { title: titled(c, it.title), is: other.is, topic: topicOf(c, it.kind).key } };
  },
};

/** A booking of before, as a later page speaks of it, or doesn't. Every row comes here as a change; its plan says what it is. */
export function later(c, _, first, title, kind) {
  const p = c.plan;
  if (p.apart) return (c.w.APART ?? APART)[p.apart](c, p.what, first, title, kind);
  if (p.what !== "repeat") return notice(c, p.what, first, title, kind);
  // Sent again in other words, with everything it said.
  const [day] = first.truth.filter((t) => /^d /.test(t)), extra = beside(c, "change", first.by, first.booking.paid), when = day.slice(day.indexOf("@") + 1), other = p.names === "other";
  return { surfaces: ["email", "web", "paper"], lines: [...extra.top, ...(c.en ? [c.w.AGAIN[p.n % c.w.AGAIN.length]] : [c.w.SAID[c.language].again]), ...(other ? [c.w.other(title)] : [title, typed(kind)]), when, ...coded(c, first.booking.ref, p.place), ...extra.rest, ...(extra.top.length ? [] : [first.by])], booking: first.booking, truth: [kindOf(kind, "appointment,booking,ticket,stay"), ...(other ? [] : [`f ${title}`]), day, ...extra.truth, BOOKED] };
}

export const FOURTH = {
  TOPICS, TONGUES, EVERYDAY, OPAQUE, FORMS, later, SAID, POOL, FORMATS, LABELS, ODD, INSIDE, BESIDE, OFF, OFF_PLAIN, MOVED, MOVED_PLAIN, AGAIN, PAGES, PASSED, letter: "q", rare: 0, apart: ["museum", "comedy", "tailor", "vanhire", "tattoo", "languages"], busy: ["Corner shop", "This week"],
  oddHomes: ["Loose ends", "Inside pocket", "Mondays", "Tamar's hook", "The tray", "Left-hand cupboard", "Twice a year", "Green notebook", "Before bed", "Next to the kettle", "Bits of house", "Grey folder"],
  people: ["Ana", "Bertie", "Cy", "Dodi", "Esme", "Frankie", "Goran", "Hetty", "Ivy", "Jools", "Kezia", "Len"], fillers: ["Spare", "Stack", "Rough", "Term", "Plan"], groups: ["Indoors", "People", "Just us", "After summer"], said: ["one more", "check with Nell", "…", "several", "whenever", "fine"],
  oddThings: ["Radiator key: top drawer", "Thank Wendell", "Fuses", "Grey scarf"], oddAbroad: ["Nell", "2030", "Jar 12", "S–V", "Ute"], fresh: ["Fresh page", "Volume two", "Another go", "2030"], freshAbroad: "2030", once: "Umbrella stand", onceAbroad: "Eh", renamed: ["Moved here", "On the shelf", "Yellow crate"],
  near: (r, k) => r.pick(["bookings", "slots"]), twin: {}, trip: null,
};

// ── what each is about ──
/** Seventy that belong to the booking before them. Each choice is dealt by itself, so none goes with another. */
function linked(r) {
  const what = times([["cancel", 30], ["change", 30], ["repeat", 10]]), dealt = (n, parts) => r.shuffle(times(parts)).slice(0, n), sixty = (parts) => [...dealt(30, parts), ...dealt(30, parts)];
  const said = sixty([["plainly", 10], ["in everyday words", 20]]), place = r.shuffle(times([["none", 8], ...PLACES.map((x) => [x, 13])])), again = r.shuffle(times([["the same picture", 2], ["the same page, captured again", 3], ["sent again in other words", 5]]));
  const yes = (n) => dealt(70, [[true, n], [false, 70 - n]]), [header, phone, price, customer, voucher, named, old, before] = [28, 18, 18, 18, 18, 56, 26, 35].map(yes), first = dealt(70, [[PLACES[0], 34], [PLACES[1], 12], [PLACES[2], 12], [PLACES[3], 12]]);
  // Twelve in the other languages: five called off, five moved, two said again.
  const tongues = r.shuffle([...TONGUES.map((t) => t.language), r.pick(TONGUES).language]), abroad = { cancel: 5, change: 5, repeat: 2 }, count = {};
  return what.map((w, i) => {
    const n = count[w] = (count[w] ?? -1) + 1, language = n < abroad[w] ? tongues.pop() : null, where = w === "repeat" ? r.pick(PLACES) : place[i], none = where === "none";
    return { what: w, n: w === "repeat" ? n : n - 5, said: w === "repeat" ? language && again[n] === "sent again in other words" ? "the same page, captured again" : again[n] : said[i], place: where, earlier: first[i], beside: { header: header[i], phone: phone[i], price: price[i], customer: customer[i], voucher: voucher[i] }, names: none || named[i] ? "title" : "kind", old: none || old[i], customerBefore: before[i], language };
  });
}
/** Thirty that mustn't be tied to the booking before them, or only to the right one of two. */
function apart(r) {
  const plans = [
    ...Array.from({ length: 8 }, (_, i) => ({ apart: "one code on two bookings", shared: ["a customer number", "a venue code", "a voucher code"][i % 3], shareOnly: i % 2 === 0, of: i % 4 < 2 ? "first" : "second", place: "after a usual label" })),
    ...["the same business", "the same business", "the same title on another day", "the same title on another day", "somebody new", "the same business", "the same title on another day"].map((like, i) => ({ apart: "another booking, another code", like, language: i > 4 ? r.pick(["fr", "de", "es", "pl", "sv"]) : null, sameLabel: true })),
    ...["one character apart", "one character apart", "one character apart", "nothing else to go by", "nothing else to go by", "nothing else to go by"].map((like) => ({ apart: "a code that matches nothing they have", like, sameLabel: true, place: PLACES[0], earlier: PLACES[0], ...(like === "one character apart" ? {} : { names: "kind", old: false }) })),
    ...PAGES.map((_, n) => ({ apart: "a page that mentions cancelling", n, said: "nothing is called off or moved", place: "none", beside: [{}, {}, { phone: true }, { customer: true }, { customer: true }][n] })),
    ...["in a chat", "in a chat", "in a message", "in a message"].map((like) => ({ apart: "somebody else's, forwarded", like })),
  ], what = r.shuffle(times([["cancel", 15], ["change", 15]])), said = r.shuffle(times([["plainly", 10], ["in everyday words", 20]])), yes = (n) => r.shuffle(times([[true, n], [false, 30 - n]])), [header, phone, price, customer, voucher] = [10, 7, 7, 5, 5].map(yes);
  return plans.map((p, i) => ({ what: what[i], n: i * 3 + 1, said: said[i], place: r.pick(PLACES), earlier: r.pick(PLACES), names: "title", old: true, customerBefore: false, beside: { header: header[i] && p.apart !== "somebody else's, forwarded", phone: phone[i], price: price[i], customer: customer[i] && !p.shared, voucher: voucher[i] && p.shared !== "a voucher code" }, language: null, ...p }));
}

const EXTRAS = { header: "a header with its sent date", phone: "a phone number", price: "a price", customer: "a customer number", voucher: "a voucher code" };
/** A plan as the scenario keeps it, to break the figures down by. A page captured twice has what its first picture had. */
function aimOf(p) {
  const same = p.said.startsWith("the same p"), place = same ? p.earlier : p.place, page = p.apart === "a page that mentions cancelling", has = same ? { customer: p.beside.customer && p.customerBefore } : p.beside;
  return { what: page ? "nothing" : { cancel: "called off", change: "moved", repeat: "said again" }[p.what], said: p.said, code: place, looks: place === "none" ? "none" : p.looks ?? p.format, beside: Object.entries(EXTRAS).filter(([k]) => has[k]).map(([, v]) => v), names: page ? "nothing" : p.names === "other" ? "in other words than its page" : p.names === "kind" && p.what !== "repeat" ? "only what kind of thing it is" : "its title", day: false, before: p.earlier,
    ...(p.apart ? { apart: p.apart, ...(p.like ? { like: p.like } : {}), ...(p.shared ? { shared: p.shared, own: p.shareOnly ? "no code of its own" : "a code of its own too", of: p.of } : {}) } : {}), ...(p.broken ? { broken: p.broken } : {}) };
}

/** Spoiling these pictures hid the very code, or the title and day, that says which booking it is, so no one could have given
 *  the right answer: they are drawn clear. Settled from the drawings alone, before the stand-in or an AI had read any of them. */
const HIDDEN = { "thousand-4": ["q0021", "q0030", "q0033", "q0077"] };

/** What each row is to be, by the set's own plans (`plans`: r → one a row) and how its pictures are spoiled. A plan may bring its own
 *  look of code, break and quality. */
const deal = ({ FORMATS, plans, spoiled, broken = () => null }) => (rows, r) => {
  const formats = r.shuffle(times(Object.entries(FORMATS).map(([k, [n]]) => [k, n]))), quality = r.shuffle(times(spoiled));
  return plans(r).map((plan, i) => {
    const row = rows[i], p = { ...plan, format: plan.format ?? formats[i], broken: plan.broken === undefined ? broken(plan, formats[i], r) : plan.broken }, person = p.language ? "foreign" : ["many", "trip", "near", "samename", "foreign", "viewonly"].includes(row.person) ? "few" : row.person;
    return { ...row, kind: "change", habit: row.habit === "split" ? "steady" : row.habit, person, quality: plan.quality ?? quality[i], dates: "timed", with: { plan: p }, aim: aimOf(p), ...(p.language ? { tongues: [p.language] } : {}) };
  });
};

/** What make.mjs composed as a change, as what it is. */
function settled(s) {
  const n = Number(s.id.slice(1)), a = s.aim, what = { "called off": "cancel", moved: "change", "said again": "repeat" }[a.what], [made] = s.items, { also, to, own, ...item } = made, page = a.apart === "a page that mentions cancelling", tied = !a.apart || Boolean(to);
  // An even number makes the second picture the very same file as the first (images/make.mjs).
  const id = `s${n * 2 + (a.said === "the same picture" ? 0 : 1)}`, story = (relation) => ({ id, relation, newList: null }), same = a.said.startsWith("the same p");
  const main = { ...(same ? s.earlier : item), id: s.id, form: page ? "news" : what, ...(own ?? {}), story: story(tied ? `${what === "repeat" ? "same" : what}:${s.id}${to ?? "a"}` : "new") };
  if (!main.booking) delete main.booking;
  const { was: _, ...second } = also ?? {};
  return {
    ...s, aim: { ...a, day: what === "repeat" || main.truth.some((t) => /^d \?\S+ starts,past,unknown/.test(t)) ? "says the day it was" : "doesn't say the day it was" }, kind: tied ? what : "apart", ...(tied || page ? {} : { says: what }), items: [main], earlier: { ...s.earlier, story: story("new") },
    ...(also ? { more: [{ id: `${s.id}b`, language: item.language, country: item.country, topic: item.topic, genre: item.genre, origin: item.origin, ...second, story: story("new") }] } : {}),
    ...(tied ? {} : { answer: null, why: "which list isn't asked: this one is about what it is tied to", thing: null }), half: a.apart ? "apart" : "linked",
  };
}

/** A whole set of `count` like this one, of what `w` is about and says. `hidden`: the ones drawn clear. fifth.mjs is another. */
export const follow = (seed, count, w, hidden = []) => scenarios(seed, count, { ...w, pen: penOf(w) }, deal(w)).map(settled).map((s) => hidden.includes(s.id) ? { ...s, quality: "clear" } : s);
export const fourth = (seed = "thousand-4") => follow(seed, 100, { ...FOURTH, plans: (r) => [...linked(r), ...apart(r)], spoiled: [["clear", 60], ["blurred", 10], ["tiny", 10], ["dark", 10], ["damaged", 10]] }, HIDDEN[seed]);
export const FOURTH_KINDS = [...TOPICS, ...TONGUES.flatMap((t) => t.topics)];
export const WORDING = { LABELS, ODD, INSIDE, OFF, OFF_PLAIN, MOVED, MOVED_PLAIN, AGAIN, BOOKED_AS, POOL };

/** `<file> --to <folder> [--seed x]`: writes the set there, and prints how many there are of each kind. */
export function write(make, seed) {
  const argv = process.argv.slice(2), to = flag(argv, "to");
  if (!to) { console.error("--to <folder>"); process.exit(2); }
  const all = make(flag(argv, "seed", seed)), dir = resolve(to);
  mkdirSync(dir, { recursive: true });
  writeFileSync(join(dir, "scenarios.jsonl"), all.map((s) => JSON.stringify(s)).join("\n") + "\n");
  for (const half of ["linked", "apart"]) {
    const some = all.filter((s) => s.half === half), tally = (f) => Object.entries(Object.groupBy(some.flatMap((s) => [f(s)].flat().map((v) => ({ v }))), (x) => String(x.v))).map(([k, v]) => `${k} ${v.length}`).sort().join(", ");
    console.log(`\n${half}: ${some.length}`);
    for (const [name, f] of Object.entries({ apart: (s) => s.aim.apart ?? [], what: (s) => s.aim.what, said: (s) => s.aim.said, code: (s) => s.aim.code, looks: (s) => s.aim.looks, "broken over a line": (s) => s.aim.broken ?? [], beside: (s) => s.aim.beside.length ? s.aim.beside : "nothing else", names: (s) => s.aim.names, day: (s) => s.aim.day, language: (s) => s.language, form: (s) => s.earlier.form, habit: (s) => s.habit ?? "none", person: (s) => s.who, quality: (s) => s.quality })) console.log(`${name}: ${tally(f)}`);
  }
}
if (process.argv[1]?.endsWith("thousand/fourth.mjs")) write(fourth, "thousand-4");
