#!/usr/bin/env node
// A sixth set, to be read beside the fifth: the same rows in the same shares, with nothing else in common. Its own senders, wording,
// codes and layouts (topics6.mjs, ../images/pages6.mjs); fourth.mjs puts the pages together.
//   node supabase/eval/thousand/sixth.mjs --to <folder>
// u0001–u0080 (`half: "linked"`) and u0081–u0120 (`half: "apart"`). What is new is that many senders don't call a thing what its
// first page called it when they write again ("Skis and poles, 160 cm" is "Your winter kit" later). How many do was settled before a
// line was written, and not touched since: see OTHERS. Written from how such senders write to people; the server's code that ties a
// notice to a booking, its tests and every run's results were left closed while this was written.
import { codes, follow, l, later, LETTERS, some, times, topicOf, write } from "./fourth.mjs";
import { FIFTH, HIDDEN as CLEAR_IN_FIFTH, printed } from "./fifth.mjs";
import { BOOKED, cap, kindOf } from "./forms.mjs";
import { EVERYDAY, OPAQUE, OTHER, SAID, SORT, TONGUES, TOPICS } from "./topics6.mjs";

const POOL = {
  words: {
    first: l("Alaric|Birgitta|Caspian|Dorothea|Eamon|Finola|Griselda|Henrietta|Isidore|Jolyon|Kirsten|Leocadia|Magnus|Nerys|Octavia|Perpetua|Imelda|Rafferty|Septimus|Tamsin|Theodora|Verity|Wolfram|Yolanda"),
    last: l("Arkwright|Bracegirdle|Clutterbuck|Duckworth|Etherington|Frobisher|Gotobed|Hardcastle|Illingworth|Jessop|Kerslake|Lillywhite|Micklethwait|Oglethorpe|Ormerod|Postlethwaite|Quick|Rowbotham"),
    town: l("Cropley Down|Little Haddle|Aldermoor|Stony Wick|Fernhithe|Kelby St Mary|Oxlode|Upper Slaughterford|Tidebrook|Winnerstoke|Great Yelling|Mossford Bridge|Penhallow|Brackley Nook"),
    hall: l("Stable Block|Timber Yard|Old Laundry|Cider Barn|Lantern Room|North Lodge|Coach House|Wagon Shed|Upper Gallery|Potting Shed|Clock Court|Saddle Room"),
    brand: l("Teasel & Thorn"), street: l("Gasworks Lane|Pound Hill|Cutler's Passage|Weir Side|Old Drovers' Way|Saltpan Road"),
  },
  local: {
    fr: ["Cour des Ateliers|Vieux Pressoir", "Les Trois Noyers", "rue de la Forge|impasse du Lavoir", "Montorge|Vieilleville-sur-Dure"], de: ["Remise am Hof|Alte Wäscherei", "Haus Strandhafer", "Schmiedestieg|Am Waschplatz", "Hohenbruck|Altweiler"],
    es: ["Patio de los Talleres|Antiguo Lagar", "Casa Mullida", "calle de la Fragua|callejón del Lavadero", "Monteorzo|Villarrobla"], it: ["Corte delle Botteghe|Vecchio Frantoio", "Podere Lumacone", "via della Fucina|vicolo del Lavatoio", "Montorzo|Villavecchia"],
    nl: ["Werkplaatshof|Oude Wasserij", "Hoeve Klaverzicht", "Smidsstraatje|Bleekveld", "Hoogbroek|Oudewijk"], pl: ["Dziedziniec Warsztatów|Stara Pralnia", "Dachy Kalenica", "ulica Kuźnicza|zaułek Praczek", "Wysokie Brody|Starowieś"],
    sv: ["Verkstadsgården|Gamla Tvätteriet", "Nattljus Logi", "Smedjegränden|Tvättarebacken", "Högbro|Gammelby"],
  },
  english: { price: "Cost", total: "Altogether", due: "Pay before", ref: "Our mark", booked: "", moved: "", now: "", cancelled: "", from: "In on", until: "out on", tickets: "Cost" }, codes: ["HD"],
};

// ── codes ──
const n = (r, k) => some(r, "0123456789", k).replace(/^0/, "7"), up = (r, k) => some(r, LETTERS, k), low = (r, k) => some(r, "bcdfghjkmnpqrstvwxz", k), one = (r, ...ways) => r.pick(ways)();
/** The fifth set's twelve looks, each in other shapes. The ones like a telephone number are of the ranges kept for made-up ones. */
const FORMATS = {
  "five digits": (r) => one(r, () => `${n(r, 1)}-${n(r, 4)}`, () => `${n(r, 2)}-${n(r, 3)}`), "eight to ten digits": (r) => one(r, () => `${n(r, 3)}-${n(r, 3)}-${n(r, 3)}`, () => `${n(r, 4)}-${n(r, 4)}`, () => `${n(r, 3)}-${n(r, 4)}-${n(r, 3)}`),
  "six letters and digits": (r) => one(r, () => `${r.int(2, 9)}${up(r, 2)}${r.int(22, 99)}${up(r, 1)}`, () => `${up(r, 2)}${r.int(22, 99)}${up(r, 2)}`), "small letters": (r) => one(r, () => `${r.pick(l("fern|toad|mint|pike|bolt|rook"))}${r.int(21, 98)}${r.pick(l("gate|hill|cork|loaf|mast|yarn"))}`, () => `${low(r, 1)}${r.int(2, 9)}-${low(r, 3)}${r.int(2, 9)}`),
  "spaced groups": (r) => one(r, () => `${r.int(32, 98)} ${r.int(11, 98)} ${r.int(11, 98)}`, () => `${up(r, 3)} ${n(r, 3)} ${up(r, 2)}`), "three or four characters": (r) => one(r, () => `${up(r, 2)}${r.int(2, 9)}`, () => `${r.int(2, 9)}${up(r, 2)}`, () => `${up(r, 1)}${r.int(2, 9)}${up(r, 1)}${r.int(2, 9)}`),
  "like a phone number": (r) => r.pick([`020 7946 0${n(r, 3)}`, `08081 570 ${n(r, 3)}`, `03069-990${n(r, 3)}`]), "like a date": (r) => r.pick([`${r.int(10, 28)}${r.pick(["NOV", "DEC"])}26-${r.int(1, 9)}`, `26/${r.int(10, 12)}/${r.int(10, 28)}-${up(r, 1)}`, `${r.int(10, 28)}${r.int(10, 12)}-26`]),
  "letters, then digits": (r) => one(r, () => `${r.pick(l("RENT|MEND|SOLD|SEAT|CALL"))}${n(r, 6)}`, () => `${up(r, 2)}${n(r, 8)}`), "dots or underscores": (r) => one(r, () => `${up(r, 2)}_${n(r, 4)}_${r.int(1, 9)}`, () => `${r.int(11, 98)}.${up(r, 3)}.${r.int(11, 98)}`),
  "a number sign": (r) => one(r, () => `#${up(r, 1)}${n(r, 3)}`, () => `#${r.int(11, 98)}-${r.int(11, 98)}`), "long, as on a parcel": (r) => `${up(r, 2)}${n(r, 9)}${up(r, 2)}`,
};
const ODD = ["Quote when paying:", "Filed as", "On the whiteboard as", "Our pencil mark:", "For whoever is at the till:", "Your magic number:", "Scrawled on the tag:", "Punch in at the gate:", "If asked, say", "Listed under", "Ledger line", "Mark on the box:"];
const INSIDE = ["If anything's unclear, mention # and we'll look.", "We've filed you under #.", "Scribble # on the envelope if you post anything to us.", "With # both of us can find this again.", "The computer calls this one #.", "On the phone, start with #: it saves time.", "Just give us # and your surname."];
/** What the sender calls its number; the same on all its pages where the plan asks for that. */
const labels = (c) => { const all = c.en ? topicOf(c, c.kind).labels : null; return c.plan.sameLabel ? c.kept ??= [c.r.pick(all)] : all; };

// ── the pen ──
function extras(c, r, p) {
  const customer = c.any(`M-${n(r, 4)}-${up(r, 1)}`, `${n(r, 3)}-${n(r, 3)}`, `${n(r, 4)} ${up(r, 1)}`);
  return {
    customer, phone: { US: `(415) 555-01${r.int(10, 99)}`, CA: `(416) 555-01${r.int(10, 99)}`, FR: `02 61 91 ${r.int(10, 99)} ${r.int(10, 99)}`, DE: `040 66969 ${r.int(100, 999)}`, GB: `${r.pick(["0113", "0131", "0151"])} 496 0${r.int(100, 999)}` }[c.country] ?? `+44 151 496 0${r.int(100, 999)}`,
    voucher: c.any(`WARM${r.pick([10, 15])}`, `${r.pick([5, 8])}OFF-${r.int(11, 98)}`, `CUPPA ${r.int(11, 98)}`),
    shared: p.shared ? { "a customer number": ["Customer ID", customer], "a membership card": ["Club card", `${n(r, 5)}-${r.int(11, 98)}`], "a branch code": ["Shop", `${up(r, 2)}-${r.int(2, 9)}${up(r, 1)}`], "a discount code": ["Offer code", `PALS${r.int(10, 30)}`] }[p.shared] : null,
  };
}

// ── the bookings ──
const BOOKED_AS = ["Right, that's in the book", "You're all set with us", "Yes, that's yours", "Good news: there was room", "Done and dusted on our end", "It'll be good to see you"], MORE = ["Knock loudly, the bell is broken", "Park round the back", "The dog is friendly", "We take cards and cash", "Come as you are"], COMING = ["We'll ring half an hour before", "Please move anything breakable", "We take cards and cash"];
/** What comes to the house, or is fetched from it. */
const AT_HOME = new Set(["roof", "curtains", "whitegoods", "sofas"]);
const sender = (c, kind) => { c.kind = kind; return c.by ?? c.any(...topicOf(c, kind).senders); };
const refOf = (c) => c.shared && c.plan.shareOnly ? c.shared[1] : c.plan.earlier === "none" ? "" : c.code();
const FORMS = {
  ticket(c, title, kind) {
    const by = sender(c, kind), hall = c.hall(), w = c.when({ style: "timed" }), m = c.money(14, 95), ref = refOf(c), more = c.en ? [c.any("Bring this with you, on paper or not", "Doors open a quarter of an hour before", "Sturdy shoes, please")] : [];
    return { by, surfaces: ["ticket", "email", "web"], lines: [`# ${title}`, by, cap(kind.type), hall, w.text, ...codes(c, ref), m.text, ...more], booking: { kind: "event", ref, paid: m.text }, truth: [kindOf(kind, "ticket,booking"), `f ${title}`, `p event:${hall}`, w.truth("starts"), m.truth, BOOKED] };
  },
  appt(c, title, kind) {
    const by = sender(c, kind), w = c.when({ style: "timed" }), ref = refOf(c), more = c.en && c.r.chance(0.5) ? [c.any(...AT_HOME.has(topicOf(c, kind).key) ? COMING : MORE)] : [];
    return { by, surfaces: ["email", "chat", "web", "paper"], lines: [c.en ? c.any(...BOOKED_AS) : c.say.booked, `${cap(kind.type)}: ${title}`, w.text, ...more, ...codes(c, ref), by], booking: { kind: "event", ref }, truth: [kindOf(kind, "appointment,booking"), `f ${title}`, `f ${by}`, w.truth("starts"), BOOKED] };
  },
  stay(c, title, kind) {
    const by = sender(c, kind), w = c.when({ style: "multi" }), m = c.money(70, 290), ref = refOf(c);
    return { by, surfaces: ["email", "web", "paper"], lines: [`# ${title}`, `${by}, ${c.town}`, cap(kind.type), ...codes(c, ref), w.text, `${c.say.total} ${m.text}`], booking: { kind: "hotel", ref, paid: m.text }, truth: [kindOf(kind, "stay,booking,reservation"), `f ${title}`, m.truth, w.truth("starts"), BOOKED] };
  },
};

// ── what the notices say: [the words, and which topics, sorts of thing, or sorts within a topic, they suit when not all] ──
const OFF = [["We're sorry, but we have to let you down on this one."], ["Plans have changed and this won't go ahead."], ["Per your message, we've let this go."], ["Please don't come: there will be nobody here to meet you.", "stay class outing hire vineyard/visit lighthouse/visit farmdays/visit"], ["You've pulled out, and that's all right with us."], ["We can no longer offer you this."], ["A run of bad luck here: we have to call it off."], ["Thanks for telling us you won't manage it. It costs you nothing."],
  ["We've had to strike this from the book."], ["This one is dead in the water, sadly."], ["We're closing early for the season, so yours falls away."], ["It's a no from us after all."], ["Your request to drop this has gone through."], ["The whole team is down with a bug, so count us out."], ["Nobody is expecting you any more, as you wished.", "stay class outing hire vineyard/visit lighthouse/visit farmdays/visit"], ["The electricity has been cut off here, so we're out, I'm afraid."],
  ["We've had to give the keys back to the landlord, so you can't stay with us.", "stay"], ["The road in is washed away and no guest can reach us.", "stay"], ["Our teacher has broken a wrist, so there's no class.", "class"], ["Too few hands went up, so we won't be running it.", "class"], ["We can't get the part any more, so come and fetch it as it is.", "phonefix luggage drums/repair lenses/repair"], ["We've stopped doing repairs of this sort, so we'll have to pass.", "repair"],
  ["What you wanted came back broken, so we have nothing to lend you.", "hire"], ["The last person never brought it back, so we can't hire it out to you.", "hire"], ["The maker has gone bust, so this will never reach you.", "sale"], ["You thought better of it in time, so it stays in the shop.", "sale"], ["Nobody will call at the house: our van has been stolen.", "roof curtains/visit whitegoods/visit"], ["Your neighbour's scaffolding is in the way, so we can't get up there.", "roof"], ["Frost has had the vines and we're shut to visitors.", "vineyard/visit"], ["Something has chewed through the fence, so the park stays shut.", "outing"],
  ["Our chimney failed its inspection, so nobody can light a fire.", "forge/class"], ["The neighbours have won, and we can't make a noise here any more.", "drums/class"], ["Our cold room broke down and all the meat had to be thrown out.", "butcher"]];
const OFF_PLAIN = [["Your booking now stands as cancelled."], ["Cancellation complete"], ["We've been forced to cancel this."], ["You cancelled this"], ["Your cancellation has gone through."], ["We're writing to cancel this."], ["Cancelled, with our apologies"], ["This has now been cancelled and will not take place."]];
const MOVED = [["We've made it {new}."], ["We'd like you here on {new} now.", "class outing hire vineyard/visit lighthouse/visit farmdays/visit"], ["{new} is when we'll see you."], ["The date has shifted. Look for us on {new}.", "roof curtains/visit whitegoods sale"], ["You rang to change it, and {new} is free, so that's yours."], ["Scrub {old}: you're with us on {new}."], ["Sorry for the muddle. The day is {new}."], ["There's been a hitch here, so we've put you on {new}."],
  ["You now have {new}, and everything else is as it was."], ["Not {old} any more but {new}."], ["We've found you a better day: {new}."], ["Keep your papers, only the day is new: {new}."], ["We got the hours wrong. Yours begins on {new}.", "class outing"], ["Because of the bank holiday you're on {new}."], ["Since you can't do the other day, we have given you {new}."], ["Our calendar was upside down. It's {new}."],
  ["The floors are being sanded, so your nights with us are {new}.", "stay"], ["We've shuffled the guests about. You're now here {new}.", "stay"], ["The teacher is away at a fair. Class meets on {new}.", "class"], ["Your class has a new day, {new}.", "class"], ["The part has its own ideas about when to arrive. Pick yours up on {new}.", "phonefix luggage drums/repair lenses/repair"], ["Our engineer is double-booked and will ring your bell on {new}.", "whitegoods/repair"], ["The workshop has a new rota. It'll be your turn on {new}.", "repair"],
  ["Somebody else has it that day. Collect yours on {new}.", "hire"], ["It'll be at the cleaner's, so come for it on {new}.", "costume/hire"], ["The lorry is full. We'll bring yours on {new}.", "sofas"], ["The farm is bringing it on another day. Your order is ready on {new}.", "butcher/sale"], ["That's a bad day for ladders, so we'll climb up on {new}.", "roof"], ["Our fitter has a new round and comes by on {new}.", "curtains"], ["We'll be picking that day, so come and see us on {new}.", "vineyard/visit"], ["The animals are moving house. Your ticket now opens the gate on {new}.", "outing"]];
const MOVED_PLAIN = [["This booking has moved. It is now {new}."], ["Date change\nNew: {new}"], ["We've changed your booking to {new}."], ["We've needed to move this to {new}."], ["Earlier plan: {old}\nNew plan: {new}"], ["Updated: {new}"], ["Shifted to {new}"], ["This now takes place on {new}."], ["Time and date changed. Now {new}"], ["Booking changed\n{new}"]];
const AGAIN = ["In case you never saw this: the details of your booking.", "You rang to say you'd deleted this, so here it is.", "Same booking, same day. We only wanted to be sure it reached you.", "As promised, the details a second time.", "For your folder: what we agreed."];
/** The kth that suits this booking, and gives the old day only if the notice may; every other time one only such a sender would write. */
function pick(all, k, form, key, old, title) {
  const sort = SORT.get(title), fits = (only) => only.split(" ").some((x) => x === key || x === sort || x === `${key}/${sort}`), on = all.filter(([says, only]) => (old || !says.includes("{old}")) && !(form === "stay" && / on \{new\}/.test(says)) && (!only || fits(only))), own = on.filter(([, only]) => only), from = own.length && k % 2 ? own : on;
  return from[(k >> (from === own ? 1 : 0)) % from.length][0];
}
const BESIDE = {
  from: ["From the desk of #", "Sent by #", "# writes:"], sent: ["Posted #", "Dated #", "Out of the door #"], phone: ["Not clear? #", "Our line: #", "Ring # and ask for the desk"], back: ["# goes back to your account", "You'll get # back"], paid: ["The # you paid stays with the booking", "Received from you: #"],
  customer: ["Cust. ID #", "You are customer #", "On file as client #"], voucher: ["Type # at the till for a small thank-you", "For your trouble: #", "# takes the edge off your next bill"], sign: ["#", "Regards from #", "# (all of us)"],
};
const PASSED = { on: ["this came to me but it's for #", "# is on holiday, can you let them know?"], back: ["right, I'll ring #", "# won't like that"], message: "Passing this along" };
const PAGES = [
  (c, by) => ["# Need to cancel?", "Two days' notice and it costs you nothing.", "With less than that we keep a third.", "Vouchers can't be paid out in cash.", by],
  (c, by) => [`# ${by}: what's new this winter`, "The open day was cancelled when the snow came, so we'll try again at Easter.", "The shop has new shelves and a kettle.", `Our line: ${c.phone}`],
  (c, by) => ["# Our promise to you", "If we ever have to cancel, your money is back within three days.", "If we need to give you another day, you choose which.", `You are customer ${c.customer}`, by],
  (c, by) => ["# Small print, now a little smaller", "From February, cancelled bookings are refunded as credit.", "This only counts for what you book after that.", by],
];

// ── what each is to try ──
/** The fifth set's rows as they came out: what each is, says, prints and breaks, its look of code, language and picture. */
function rows() {
  const all = [], made = follow("thousand-5", 120, { ...FIFTH, broken: (p, format, r) => { const broken = FIFTH.broken(p, format, r); all.push({ ...p, format, broken }); return broken; } }, CLEAR_IN_FIFTH["thousand-5"]);
  return all.map((p, i) => ({ ...p, quality: made[i].quality }));
}
/** How many later pages call the thing something else than its first page did: twenty of the 68 that call off or move (never one with
 *  neither code nor day, which nobody could place), two of the seven sent again in other words; and of those to be kept apart two of the
 *  eight with one code on two bookings, two of the seven about the same thing on another day, and one of the five forwarded. */
const OTHERS = [[20, (p) => !p.apart && p.what !== "repeat" && (p.place !== "none" || p.old)], [2, (p) => !p.apart && p.said === "sent again in other words"], [2, (p) => p.shared && p.old], [2, (p) => p.apart === "the same title on another day"], [1, (p) => p.apart === "somebody else's, forwarded"]];
function plans(r) {
  const all = rows(), mine = [...r.shuffle(all.filter((p) => !p.apart)), ...all.filter((p) => p.apart)], count = {};
  for (const [many, fit] of OTHERS) for (const p of r.shuffle(mine.filter(fit)).slice(0, many)) p.names = "other";
  // Each way of saying it in turn, so that none comes twice before all have come once.
  return mine.map((p) => { if (p.apart === "a page that mentions cancelling" || p.language) return p; const kind = `${p.what}, ${p.said}`; return { ...p, n: count[kind] = (count[kind] ?? -1) + 1 }; });
}

export const SIXTH = {
  TOPICS, TONGUES, EVERYDAY, OPAQUE, FORMS, later, SAID, POOL, ODD, INSIDE, BESIDE, OFF, OFF_PLAIN, MOVED, MOVED_PLAIN, AGAIN, PAGES, PASSED, pick, labels, extras, printed, plans, letter: "u", rare: 0, other: (title) => OTHER.get(title),
  FORMATS: Object.fromEntries(Object.entries(FORMATS).map(([k, make]) => [k, [FIFTH.FORMATS[k][0], make]])), spoiled: FIFTH.spoiled, APART: FIFTH.APART,
  apart: ["lighthouse", "forge", "luggage", "skis", "sofas", "roof"], busy: ["Market run", "While it's quiet"],
  oddHomes: ["Lint", "Door hook", "Sundays", "Omri's corner", "The jug", "Middle shelf", "Once in a while", "Orange notebook", "Before tea", "Behind the bread bin", "All the others", "Red purse"],
  people: ["Abner", "Bea", "Cosmo", "Dilys", "Ewan", "Flora", "Grier", "Hana", "Idris", "Juno", "Kofi", "Lorna"], fillers: ["Odds", "Heap", "Notes", "Month", "Maybe"], groups: ["Downstairs", "Everybody", "Me and you", "By spring"], said: ["and one", "ask Ola", "!!", "lots", "eventually", "ok then"],
  oddThings: ["Stopcock: under the sink", "Thank the Lindqvists", "Matches", "Brown scarf"], oddAbroad: ["Ola", "2032", "Box 9", "K–L", "Io"], fresh: ["Blank page", "Volume four", "From scratch", "2032"], freshAbroad: "2032", once: "Shoe trees", onceAbroad: "Hum", renamed: ["Now over there", "Bottom shelf", "Blue crate"],
  near: (r) => r.pick(["days", "days out"]), twin: {}, trip: null,
};

export const SIXTH_KINDS = [...TOPICS, ...TONGUES.flatMap((t) => t.topics)];
/** What sort of thing a scenario's page is about, by its kind. */
const SORTS = new Map(SIXTH_KINDS.flatMap((t) => t.kinds.map((k) => [k.type, SORT.get(k.titles[0])]))), about = (s) => SORTS.get((s.half === "apart" && s.items[0].is || s.earlier.is).kind.type);
/** The set. No spoiled picture hid the code, or the title and day, that says which booking it is, so none is drawn clear as four of the
 *  fifth set's are. */
export const sixth = (seed = "thousand-6") => follow(seed, 120, SIXTH).map((s) => ({ ...s, aim: { ...s.aim, sort: `a ${about(s)}`.replace("a outing", "an outing") } }));
export const WORDING = { LABELS: TOPICS.flatMap((t) => t.labels), ODD, INSIDE, OFF, OFF_PLAIN, MOVED, MOVED_PLAIN, AGAIN, BOOKED_AS, POOL, SENDERS: TOPICS.flatMap((t) => t.senders), OTHER: [...OTHER.values()] };

if (process.argv[1]?.endsWith("thousand/sixth.mjs")) write(sixth, "thousand-6");
