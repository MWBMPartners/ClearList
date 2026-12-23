#!/usr/bin/env node
// A fifth set like the fourth: notices that follow a booking, and things that mustn't be tied to one. fourth.mjs puts the pages
// together; here are its own senders, wording, codes and layouts (topics5.mjs, ../images/pages5.mjs) and what each is to try.
//   node supabase/eval/thousand/fifth.mjs --to <folder>
// r0001–r0080 (`half: "linked"`) and r0081–r0120 (`half: "apart"`). Written from how such senders write to people; the server's
// code that ties a notice to a booking, its tests and every run's results were left closed while this was written.
import { APART, another, codes, follow, l, later, LETTERS, notice, PLACES, some, times, topicOf, write } from "./fourth.mjs";
import { BOOKED, cap, kindOf } from "./forms.mjs";
import { EVERYDAY, OPAQUE, SAID, TONGUES, TOPICS } from "./topics5.mjs";

const POOL = {
  words: {
    first: l("Anneke|Bartholomew|Calliope|Dashiell|Emrys|Fabrizio|Gwendolen|Hyacinth|Ignatia|Joaquin|Kerensa|Lazlo|Mehmet|Nnamdi|Ophira|Peregrine|Quilla|Roswitha|Solveig|Tobias|Ulrika|Wilhelmina|Yevgenia|Zelda"),
    last: l("Ashworthy|Butterworth|Cholmondeley|Drinkwater|Eastgate|Featherstone|Gathercole|Honeyman|Ironside|Jolliffe|Kettleby|Longbottom|Mossop|Netherwood|Oyelaran|Pennyfeather|Rainbird|Sorensen"),
    town: l("Wexcombe|Netherby|Saltreach|Tarnside|Upper Quill|Marlpit|Cold Ashwell|Birdlip Green|Hexworthy|Long Tansley|Pebmarsh|Skipness|Thornyhold|Ravensmoor"),
    hall: l("Brass Gallery|Corn Exchange|Dye Works|Engine House|Fern Room|Grain Loft|Long Room|Old Tram Shed|Quayside Building|Rotunda|Station Annexe|Tower Room"),
    brand: l("Pelican Air"), street: l("Tanner's Yard|Quarry Bank|Bellfounders Row|Saffron Hill End|Mercer Steps|Plumtree Rise"),
  },
  local: {
    fr: ["Halle aux Draps|Salle Bleue", "Ailes du Ponant|Relais Marmotte|Aux Quatre Roues", "rue du Tonnelier|quai des Tilleuls", "Saint-Orin|Vaulmont"], de: ["Kornhalle|Blauer Saal", "Nordwind Reisen|Haus Murmeltier|Vier Räder", "Böttchergasse|Lindenkai", "Sankt Orin|Wolmberg"],
    es: ["Lonja del Grano|Sala Azul", "Alas de Poniente|Casa Marmota|Cuatro Ruedas", "calle del Tonelero|muelle de los Tilos", "San Orín|Vallemonte"], it: ["Loggia del Grano|Sala Azzurra", "Ali di Ponente|Casa Marmotta|Quattro Ruote e Via", "via del Bottaio|lungofiume dei Tigli", "Sant'Orino|Valmonte Basso"],
    nl: ["Korenbeurs|Blauwe Zaal", "Westenwind Reizen|Huize Marmot|Vier Wielen", "Kuiperssteeg|Lindekade", "Sint-Orijn|Wolmerberg"], pl: ["Hala Zbożowa|Sala Błękitna", "Zachodni Wiatr|Dom Świstaka|Cztery Koła", "ulica Bednarska|bulwar Lipowy", "Święty Oryn|Wolmierz"],
    sv: ["Spannmålshallen|Blå Salen", "Västanvind Resor|Villa Murmeldjur|Fyra Hjul", "Tunnbindargränd|Lindkajen", "Sankt Orin|Volmsberg"],
  },
  english: { price: "Fare", total: "In all", due: "Settle by", ref: "Your ref", booked: "", moved: "", now: "", cancelled: "", from: "Dropping off", until: "picking up", tickets: "Fare" }, codes: ["ZG"],
};

// ── codes ──
const n = (r, k) => some(r, "0123456789", k).replace(/^0/, "3"), up = (r, k) => some(r, LETTERS, k);
/** How such senders print their codes: [what it looks like, how many of a hundred and twenty, one of them]. The ones like a telephone
 *  number are of the ranges kept for made-up ones. */
const FORMATS = {
  "five digits": [8, (r) => n(r, 5)], "eight to ten digits": [12, (r) => n(r, r.int(8, 10))], "six letters and digits": [16, (r) => `${up(r, 1)}${r.int(2, 9)}${up(r, 2)}${r.int(2, 9)}${up(r, 1)}`],
  "small letters": [12, (r) => r.pick([() => `${r.pick(l("wren|otter|plum|tin|moss|kite"))}-${r.pick(l("lane|jam|bell|sock|drum|leaf"))}-${r.int(11, 98)}`, () => `${some(r, "bcdfghjkmnpqrstvwxz", 2)}${r.int(20, 98)}${some(r, "bcdfghjkmnpqrstvwxz", 3)}`])()],
  "spaced groups": [14, (r) => r.pick([() => `${n(r, 4)} ${n(r, 4)} ${n(r, 2)}`, () => `${up(r, 2)} ${n(r, 3)} ${n(r, 3)}`])()], "three or four characters": [9, (r) => r.pick([() => `${up(r, 1)}${r.int(11, 98)}`, () => `${up(r, 1)}-${r.int(11, 98)}`, () => `${r.int(2, 9)}${up(r, 1)}${r.int(2, 9)}`])()],
  "like a phone number": [8, (r) => r.pick([`01632 960${r.int(100, 999)}`, `01632960${r.int(100, 999)}`, `07700 900${r.int(100, 999)}`])], "like a date": [9, (r) => r.pick([`${r.int(10, 28)}1226/0${r.int(1, 9)}`, `${r.int(10, 28)}.11.26-${r.int(1, 9)}`, `2026${r.int(10, 12)}${r.int(10, 28)}`])],
  "letters, then digits": [11, (r) => `${r.pick(l("PCN|WXB|JOB|TKT|SRV"))}${n(r, 7)}`], "dots or underscores": [8, (r) => r.pick([() => `${up(r, 2)}.${n(r, 4)}.${up(r, 1)}`, () => `ref_${n(r, 5)}`])()],
  "a number sign": [7, (r) => `#${n(r, r.int(4, 6))}`], "long, as on a parcel": [6, (r) => `JJD01${n(r, 11)}`],
};
const LONG = ["eight to ten digits", "small letters", "spaced groups", "letters, then digits", "long, as on a parcel"];
/** A code as it is printed: broken over two lines where the plan says so, at a space or a hyphen if it has one. */
export function printed(c, code, first) {
  if (c.plan.broken !== (first ? "on the booking" : "on the notice")) return code;
  const at = code.search(/[ -](?!.*[ -])/), k = Math.ceil(code.length / 2);
  return at < 0 ? `${code.slice(0, k)}\n${code.slice(k)}` : code[at] === " " ? `${code.slice(0, at)}\n${code.slice(at + 1)}` : `${code.slice(0, at + 1)}\n${code.slice(at + 1)}`;
}
const ODD = ["Read this out to us:", "The desk will ask you for", "Written on your card as", "In our diary under", "Tap this in at the kiosk:", "Chalked up as", "Match this against your letter:", "Our end:", "Keep this safe:", "Show this when you arrive:", "Old system no.", "Jot this down:"];
const INSIDE = ["If you need us, say it's # you're calling about.", "You're under # on the door list.", "Please have # to hand when we speak.", "The file with your name on it is #.", "Pop # into the box on our website to see it.", "Reply with # and nothing else to reach a human.", "# is all they need to look you up."];
/** What the sender calls its number; the same on all its pages where the plan asks for that. */
const labels = (c) => { const all = c.en ? topicOf(c, c.kind).labels : null; return c.plan.sameLabel ? c.kept ??= [c.r.pick(all)] : all; };

// ── the pen ──
function extras(c, r, p) {
  const customer = c.any(`C-${r.int(10000, 99999)}`, String(r.int(100000, 999999)), `${r.int(100, 999)}/${r.int(11, 98)}`);
  return {
    customer, phone: { US: `(212) 555-01${r.int(10, 99)}`, CA: `(613) 555-01${r.int(10, 99)}`, FR: `04 65 71 ${r.int(10, 99)} ${r.int(10, 99)}`, DE: `089 99998 ${r.int(100, 999)}`, GB: `01632 960 ${r.int(100, 999)}` }[c.country] ?? `+44 1632 960 ${r.int(100, 999)}`,
    voucher: c.any(`THANKYOU${r.pick([5, 10])}`, `HELLO-${r.int(100, 999)}`, `V${r.int(2, 9)}-${up(r, 2)}-${r.int(20, 50)}`),
    shared: p.shared ? { "a customer number": ["Your customer no.", customer], "a membership card": ["Membership card", `${n(r, 4)}-${r.int(1, 9)}`], "a branch code": ["Branch", `${up(r, 3)}-${r.int(10, 60)}`], "a discount code": ["Discount code", `FRIENDS${r.int(10, 30)}`] }[p.shared] : null,
  };
}

// ── the bookings ──
const BOOKED_AS = ["You're in the diary", "Thank you, that's booked", "We've got you down", "It's a date", "All agreed on our side", "Thanks, we'll be expecting you"], MORE = ["Ring the bell twice", "Please clear the drive", "Mind the step at the door", "Coffee machine is in the lobby", "Bring this page with you"];
const sender = (c, kind) => { c.kind = kind; return c.by ?? c.any(...c.en ? topicOf(c, kind).senders : [l(POOL.local[c.language][1])[{ ticket: 0, stay: 1, appt: 2 }[kind.forms[0]]]]); };
const refOf = (c) => c.shared && c.plan.shareOnly ? c.shared[1] : c.plan.earlier === "none" ? "" : c.code();
const FLIGHTS = new Set(["flight", "return flight", "vol", "Flug", "vuelo", "volo", "vlucht", "lot", "flyg"]);
const FORMS = {
  ticket(c, title, kind) {
    const by = sender(c, kind), flies = FLIGHTS.has(kind.type), hall = c.hall(), w = c.when({ style: "timed" }), m = c.money(12, 140), ref = refOf(c);
    const where = flies ? `${by.split(" ").map((x) => x[0]).join("").slice(0, 2).toUpperCase()} ${c.r.int(200, 9800)}` : hall, seat = !c.en ? [] : flies ? [`Seat ${c.r.int(4, 32)}${c.any("A", "C", "F")}, one cabin bag`] : [topicOf(c, kind).key === "opera" ? `Stalls ${c.any("B", "F", "K")}${c.r.int(3, 28)}` : c.any("Nothing to bring", "Report to the front desk", "Bring a pen and this page")];
    return { by, surfaces: ["ticket", "email", "web"], lines: [`# ${title}`, cap(kind.type), w.text, where, ...seat, m.text, ...codes(c, ref), by], booking: { kind: flies ? "flight" : "event", ref, paid: m.text }, truth: [kindOf(kind, "ticket,booking"), `f ${title}`, ...(flies ? [] : [`p event:${hall}`]), w.truth("starts"), m.truth, BOOKED] };
  },
  appt(c, title, kind) {
    const by = sender(c, kind), w = c.when({ style: "timed" }), ref = refOf(c), more = c.en && c.r.chance(0.5) ? [c.any(...MORE)] : [];
    return { by, surfaces: ["email", "chat", "web", "paper"], lines: [by, c.en ? c.any(...BOOKED_AS) : c.say.booked, title, cap(kind.type), w.text, ...codes(c, ref), ...more], booking: { kind: "event", ref }, truth: [kindOf(kind, "appointment,booking"), `f ${title}`, `f ${by}`, w.truth("starts"), BOOKED] };
  },
  stay(c, title, kind) {
    const by = sender(c, kind), w = c.when({ style: "multi" }), m = c.money(60, 240), ref = refOf(c);
    return { by, surfaces: ["email", "web", "paper"], lines: [`# ${title}`, cap(kind.type), w.text, c.town, `${c.say.total} ${m.text}`, ...codes(c, ref), by], booking: { kind: "hotel", ref, paid: m.text }, truth: [kindOf(kind, "stay,booking,reservation"), `f ${title}`, m.truth, w.truth("starts"), BOOKED] };
  },
};

// ── what the notices say: [the words, which kinds of booking or topics they suit when not all] ──
const OFF = [["Sorry, we can't go ahead with this after all."], ["There's no need to turn up."], ["Your place has gone back into the pot."], ["We've taken it out of the diary for you."], ["This one is off. We know it's a nuisance."], ["You asked us to drop it, so we have."], ["It won't be happening, and we're refunding the lot."], ["Nothing more will come of this, and you owe us nothing."],
  ["Please don't make the journey: the doors will stay shut."], ["As you couldn't make it, we have let it go."], ["This one is scrapped, I'm afraid."], ["A water main has burst outside, so that's that until the road is mended."], ["This will not operate. You can ask for your fare back online.", "flights"], ["We're short of crew, so your aircraft is staying on the ground.", "flights"], ["The dentist has gone down with flu and we have no cover.", "teeth"],
  ["Our ramp has failed its own test, so we can't take your car.", "tyres"], ["The depot has flooded, so please hold on to your rubbish.", "tipping"], ["The registrar is unable to see you as planned.", "registry"], ["The heating has packed up, so school will be shut and nobody will be there to meet you.", "schooldays"], ["The sender has called the parcel back, so there's nothing to wait in for.", "parcels"],
  ["The curtain will not go up on this one. Your card will be credited.", "opera"], ["Our barber is off with a bad back, so the chair will be empty.", "barber"], ["This visit isn't needed any longer: the landlord has sold the place.", "letting"], ["We've had kennel cough in, so we're not taking any guests.", "petstay"], ["The roof is leaking and nobody can play.", "squash"], ["We didn't get enough names for this one, so it won't run.", "certs"],
  ["Our optician has been called away and we can't see anyone.", "eyes"], ["The boiler is out and the water is eleven degrees, so nobody is getting in.", "pool"], ["The centre has lost its licence and will not be seating anyone.", "exams"], ["The projector has died and the dome stays dark.", "dome"], ["The council wouldn't let us put it on the road, so no lorry is coming.", "skips"]];
const OFF_PLAIN = [["Cancelled: nothing for you to do"], ["We've cancelled this for you."], ["Confirming the cancellation"], ["This stands cancelled."], ["Cancelled as of today"], ["We are cancelling this with regret."], ["You asked us to cancel, and we have."], ["CANCELLED BY US"]];
const MOVED = [["Change of plan: it's now {new}."], ["Come on {new} rather than when we said."], ["Things have moved about a bit. Yours is {new}."], ["Bin the old card. You're on it for {new}."], ["It has slipped, so pencil in {new}."], ["The time we gave you was wrong. It should say {new}."], ["Forget {old}. We're doing it on {new}."], ["You've been swapped to {new}, as you asked."], ["{old} won't work for us after all, so we'll see you on {new}."],
  ["Please be there on {new}, not on the day in our last letter."], ["From today your slot reads {new}."], ["We can't manage the day you have. You now have {new}."], ["All stays as it was but the date: {new}."], ["That day has gone, but {new} is all yours."], ["Your flight has been retimed and now leaves on {new}.", "flights"], ["The part is late. Bring the car in on {new}.", "tyres"], ["Our lorry will come on {new} this time.", "skips"], ["The depot is full that week, so it's {new} for you.", "tipping"],
  ["The driver couldn't get to you. We'll knock on {new}.", "parcels"], ["The leading lady has twisted an ankle. The curtain now goes up on {new}.", "opera"], ["Snow has shut the school. We'll hold it on {new}.", "schooldays"], ["The trainer's diary has changed, so this now runs on {new}.", "certs"], ["The engineer can only get to you on {new}.", "letting"], ["We're full for those nights but can have them for {new}.", "petstay"],
  ["The league needs the space, so you're on {new}.", "squash"], ["Your examiner is away. Sit it on {new}.", "exams"], ["Our test chair is away for repair. Try {new}.", "eyes"], ["The speaker's train is cancelled, so it's {new}.", "dome"]];
const MOVED_PLAIN = [["Date changed: {new}"], ["Your new date is {new}"], ["Moved to {new}"], ["We've rearranged this for {new}."], ["Postponed. It will now take place on {new}."], ["New date confirmed:\n{new}"], ["Rebooked for {new}"], ["This has changed from {old} to {new}."], ["Amended: now {new}"], ["Postponed to {new}"]];
const AGAIN = ["Here's what you've got with us, one more time.", "You've lost the first one, so here's a fresh one.", "Duplicate, at your request", "Nothing has changed, this is the same booking.", "Our mail was down last week, so everyone gets theirs twice."];
/** The nth that suits this booking, and gives the old day only if the notice may; every other time one only such a sender would write. */
function pick(all, k, form, key, old) {
  const on = all.filter(([says, only]) => (old || !says.includes("{old}")) && !(form === "stay" ? / reads |leaves on/ : /nights/).test(says) && (!only || only.split(" ").includes(key))), own = on.filter(([, only]) => only), from = own.length && k % 2 ? own : on;
  return from[(k >> (from === own ? 1 : 0)) % from.length][0];
}
const BESIDE = {
  from: ["From  #", "# <no-reply>", "Message from #"], sent: ["Written #", "Sent on #", "#"], phone: ["Stuck? Ring us: #", "Call # between nine and five", "Phone #"], back: ["We're refunding #", "# will be back on your card this week"], paid: ["You've paid #, and that still counts", "Paid so far: #"],
  customer: ["Your customer no. #", "Account #", "Customer: #"], voucher: ["# gets you a hot drink on us", "Next time, use # for a little off", "Sorry! Here's a code: #"], sign: ["#", "Yours, #", "The people at #"],
};
const PASSED = { on: ["got this for #, wrong number I think", "# hasn't got email so it came to me"], back: ["# will be gutted", "ta, telling # now"], message: "Fwd: for you, not me" };
const PAGES = [
  (c, by) => ["# Cancelling with us", "Up to the day before: no charge.", "On the day: the full price.", "Members may move a booking twice a year.", by],
  (c, by) => [`# ${by}: the winter round-up`, "The carol evening was cancelled at the last minute, so we sang in the car park.", "A new timetable is on its way.", `Phone ${c.phone}`],
  (c, by) => ["# If things go wrong", "Should we ever cancel on you, ask at the desk and you'll be paid back there and then.", "Postponed by a day or more? Lunch is on us.", `Account ${c.customer}`, by],
  (c, by) => ["# A change to our late fee", "Cancelling at short notice will cost a little more from the spring.", "Whatever you have booked already keeps the old terms.", by],
];

/** Two of theirs with one sender, both of one kind, and a notice that says neither which nor when: nobody could tell. */
const either = (c, what, first, title, kind) => {
  const other = another(c, first, { title: c.r.pick(kind.titles.filter((x) => x !== title)), kind, by: first.by });
  return { ...notice(c, what, first, title, kind, { names: "kind", old: false, place: "none" }), also: other, own: { title: null, is: other.is } };
};

// ── what each is to try ──
const EXTRAS = ["header", "phone", "price", "customer", "voucher"];
/** Everything about a notice that is dealt by itself, for `count` of them. */
function dealt(r, count, shares) {
  const yes = (k) => r.shuffle(times([[true, k], [false, count - k]])), all = Object.fromEntries(EXTRAS.map((k, i) => [k, yes(shares[i])]));
  return (i) => Object.fromEntries(EXTRAS.map((k) => [k, all[k][i]]));
}
function linked(r) {
  const what = times([["cancel", 34], ["change", 34], ["repeat", 12]]), said = [34, 34].flatMap(() => r.shuffle(times([["plainly", 11], ["in everyday words", 23]]))), beside = dealt(r, 80, [30, 20, 20, 22, 18]);
  // Thirteen print no code: seven say the day it was, six only the title and who writes. Half of their bookings had none either.
  const place = r.shuffle([...Array.from({ length: 13 }, (_, i) => ["none", i < 7, i % 2 === 0]), ...times(PLACES.map((x, i) => [[x], i ? 14 : 13]))]), again = r.shuffle(times([["the same picture", 2], ["the same page, captured again", 3], ["sent again in other words", 7]]));
  const flip = (p) => r.chance(p), tongues = r.shuffle(times(TONGUES.map((t, i) => [t.language, i < 6 ? 3 : 2]))), abroad = { cancel: 8, change: 9, repeat: 3 }, count = {};
  return what.map((w, i) => {
    const k = count[w] = (count[w] ?? -1) + 1, language = k < abroad[w] ? tongues.pop() : null, [where, day, bare] = w === "repeat" ? [r.pick(PLACES)] : place[i], none = where === "none";
    return { what: w, n: w === "repeat" ? k : k - abroad[w], said: w === "repeat" ? again[k] : said[i], place: where, earlier: none && bare ? "none" : r.pick([PLACES[0], ...PLACES]), beside: beside(i), names: none || flip(0.8) ? "title" : "kind", old: none ? day : flip(0.45), customerBefore: flip(0.5), language };
  });
}
function apart(r) {
  const plans = [
    ...Array.from({ length: 8 }, (_, i) => ({ apart: "one code on two bookings", shared: ["a customer number", "a membership card", "a branch code", "a discount code"][i % 4], shareOnly: i < 4, looks: "a number of theirs", of: [0, 3, 5, 6].includes(i) ? "first" : "second", place: PLACES[0], old: i % 3 !== 0 })),
    ...["the same business", "the same business", "the same business", "the same business", "somebody new", "somebody new", "somebody new"].map((like, i) => ({ apart: "another booking, another code", like, sameLabel: i !== 1 && i < 4, ...(i === 1 || i === 5 ? { place: "none" } : {}), language: [2, 3].includes(i) ? "x" : null })),
    ...Array.from({ length: 7 }, (_, i) => ({ apart: "the same title on another day", like: "the same title on another day", sameLabel: true, ...(i % 2 ? { place: "none" } : {}), language: i > 2 ? "x" : null })),
    ...["one character apart", "one character apart", "one character apart", "nothing else to go by", "nothing else to go by"].map((like, i) => ({ apart: "a code that matches nothing they have", like, sameLabel: true, place: PLACES[0], earlier: PLACES[0], ...(i < 3 ? {} : { names: "kind", old: false }), language: [2, 4].includes(i) ? "x" : null })),
    ...["in a chat", "in a chat", "in a message", "in a message", "the same thing as theirs"].map((like) => ({ apart: "somebody else's, forwarded", like })),
    ...PAGES.map((_, k) => ({ apart: "a page that mentions cancelling", n: k, said: "nothing is called off or moved", place: "none", beside: [{}, { phone: true }, { customer: true }, {}][k] })),
    ...Array.from({ length: 4 }, (_, i) => ({ apart: "nobody could tell which", names: "kind", old: false, place: "none", language: i > 1 ? "x" : null })),
  ], what = r.shuffle(times([["cancel", 20], ["change", 20]])), said = r.shuffle(times([["plainly", 13], ["in everyday words", 27]])), beside = dealt(r, 40, [12, 9, 8, 8, 7]), tongues = r.shuffle([...TONGUES.map((t) => t.language), "fr", "de", "es"]);
  return plans.map((p, i) => ({ what: what[i], n: i * 3 + 1, said: said[i], place: r.pick(PLACES), earlier: r.pick(PLACES), names: "title", old: true, customerBefore: false, ...p, language: p.language ? tongues.pop() : null,
    beside: p.beside ?? { ...beside(i), ...(p.apart === "somebody else's, forwarded" ? { header: false } : {}), ...(p.shared ? { customer: false } : {}), ...(p.apart === "nobody could tell which" ? { price: false } : {}), ...(p.shared === "a discount code" ? { voucher: false } : {}) } }));
}

export const FIFTH = {
  TOPICS, TONGUES, EVERYDAY, OPAQUE, FORMS, later, SAID, POOL, FORMATS, ODD, INSIDE, BESIDE, OFF, OFF_PLAIN, MOVED, MOVED_PLAIN, AGAIN, PAGES, PASSED, pick, labels, extras, printed, letter: "r", rare: 0,
  APART: { ...APART, "the same title on another day": APART["another booking, another code"], "nobody could tell which": either },
  plans: (r) => [...linked(r), ...apart(r)],
  // A long code doesn't always fit its line.
  broken: (p, format, r) => LONG.includes(format) && p.place !== "none" && !p.shared && !p.said.startsWith("the same p") && r.chance(0.4) ? r.pick(["on the notice", "on the notice", "on the booking"]) : null,
  spoiled: [["clear", 76], ["blurred", 11], ["tiny", 11], ["dark", 11], ["damaged", 11]],
  apart: ["opera", "tyres", "squash", "exams", "skips", "teeth"], busy: ["Top-up shop", "Before Friday"],
  oddHomes: ["Crumbs", "Coat hook", "Thursdays", "Omar's shelf", "The bowl", "Right-hand drawer", "Now and then", "Purple notebook", "After lunch", "By the toaster", "Rest of it", "Blue wallet"],
  people: ["Ada", "Bram", "Cato", "Delphi", "Enzo", "Fern", "Gethin", "Hiro", "Ines", "Jory", "Kaya", "Leif"], fillers: ["Extra", "Bundle", "Scraps", "Week", "Idea"], groups: ["Upstairs", "Folks", "The pair of us", "By autumn"], said: ["another", "see Bettina", "..", "a few", "someday", "sure"],
  oddThings: ["Fuse box: behind the coats", "Thank Omar", "Candles", "Black gloves"], oddAbroad: ["Bettina", "2031", "Tin 4", "Q–R", "Bo"], fresh: ["Clean slate", "Volume 3", "New leaf", "2031"], freshAbroad: "2031", once: "Hat box", onceAbroad: "Mhm", renamed: ["Over here now", "Top shelf", "Green crate"],
  near: (r) => r.pick(["dates 2", "slots 2"]), twin: {}, trip: null,
};

/** Spoiling these hid the very code, or the title and day, that says which booking it is: they are drawn clear. Settled from the
 *  drawings alone, before the stand-in or an AI had read any of them. */
export const HIDDEN = { "thousand-5": ["r0016", "r0063", "r0103", "r0118"] };
export const fifth = (seed = "thousand-5") => follow(seed, 120, FIFTH, HIDDEN[seed]);
export const FIFTH_KINDS = [...TOPICS, ...TONGUES.flatMap((t) => t.topics)];
export const WORDING = { LABELS: TOPICS.flatMap((t) => t.labels), ODD, INSIDE, OFF, OFF_PLAIN, MOVED, MOVED_PLAIN, AGAIN, BOOKED_AS, POOL, SENDERS: TOPICS.flatMap((t) => t.senders) };

if (process.argv[1]?.endsWith("thousand/fifth.mjs")) write(fifth, "thousand-5");
