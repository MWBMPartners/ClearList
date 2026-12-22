// Composes pictures' content from the pools in words.mjs: the subject, the language, the date and money style, the
// wording and the optional lines are each drawn on their own. A new seed gives a new set nobody has seen.
import * as W from "./words.mjs";
import { rng } from "./lib.mjs";

const LOCALES = {
  en: [["GB", "GBP"], ["GB", "GBP"], ["US", "USD"], ["IE", "EUR"], ["AU", "AUD"], ["NZ", "NZD"], ["CA", "CAD"]],
  fr: [["FR", "EUR"], ["BE", "EUR"], ["CH", "CHF"]], de: [["DE", "EUR"], ["AT", "EUR"]], es: [["ES", "EUR"], ["MX", "MXN"]],
  it: [["IT", "EUR"]], nl: [["NL", "EUR"]], pt: [["PT", "EUR"], ["BR", "BRL"]], sv: [["SE", "SEK"]], pl: [["PL", "PLN"]], da: [["DK", "DKK"]],
};
const LANGS = ["en", "en", "en", "en", "en", "en", "en", "en", "en", "en", "fr", "de", "es", "it", "nl", "pt", "sv", "pl", "da"];
// Labels in order: price, date, from, until, tickets, free entry, opens, total, due, ref, size, material, new, today.
const SAY = {
  en: "Price|Date|From|Until|Tickets|Free entry|Open|Total|Due|Ref|Size|Material|New|Today",
  fr: "Prix|Date|À partir du|Jusqu'au|Billets|Entrée libre|Ouvert|Total|À payer avant le|Réf|Taille|Matière|Nouveau|Aujourd'hui",
  de: "Preis|Datum|Ab|Bis|Karten|Eintritt frei|Geöffnet|Summe|Fällig am|Nr.|Größe|Material|Neu|Heute",
  es: "Precio|Fecha|Desde|Hasta|Entradas|Entrada libre|Abierto|Total|Vence el|Ref.|Talla|Material|Nuevo|Hoy",
  it: "Prezzo|Data|Dal|Fino al|Biglietti|Ingresso libero|Aperto|Totale|Scadenza|Rif.|Misura|Materiale|Novità|Oggi",
  nl: "Prijs|Datum|Vanaf|Tot|Kaarten|Gratis toegang|Open|Totaal|Vervalt op|Ref|Maat|Materiaal|Nieuw|Vandaag",
  pt: "Preço|Data|A partir de|Até|Bilhetes|Entrada livre|Aberto|Total|Vence em|Ref.|Tamanho|Material|Novo|Hoje",
  sv: "Pris|Datum|Från|Till|Biljetter|Fri entré|Öppet|Summa|Förfaller|Ref|Storlek|Material|Nyhet|Idag",
  pl: "Cena|Data|Od|Do|Bilety|Wstęp wolny|Otwarte|Razem|Termin|Nr|Rozmiar|Materiał|Nowość|Dzisiaj",
  da: "Pris|Dato|Fra|Indtil|Billetter|Gratis adgang|Åbent|I alt|Forfalder|Ref|Størrelse|Materiale|Nyhed|I dag",
};

const pad = (n) => String(n).padStart(2, "0");
const cap = (s) => s[0].toUpperCase() + s.slice(1);

function ctx(r) {
  const language = r.pick(LANGS);
  const [country, currency] = r.pick(LOCALES[language]);
  const locale = `${language}-${country}`;
  const [price, date, from, until, tickets, free, open, total, due, ref, size, material, fresh, today] = SAY[language].split("|");
  const say = { price, date, from, until, tickets, free, open, total, due, ref, size, material, fresh, today };
  const person = () => `${r.pick(W.FIRST)} ${r.pick(W.LAST)}`;
  const town = () => r.pick(W.PLACE_A) + r.pick(W.PLACE_B);
  const venue = () => r.chance(0.5) ? `The ${r.pick(W.ADJ)} ${r.pick(W.NOUN)}` : `${r.pick([town(), r.pick(W.ADJ), r.pick(W.LAST)])} ${r.pick(W.PLACE_KIND)}`;
  const brand = () => r.pick([`${r.pick(W.NOUN)} & ${r.pick(W.NOUN)}`, `${r.pick(W.ADJ)} ${r.pick(W.NOUN)}`, `${r.pick(W.LAST)}'s`, `${town()} ${r.pick(["Supply Co", "Goods", "Workshop", "Store", "& Daughters", "Collective"])}`]);
  const code = () => `${r.pick("ABCDEFGHJKLMNPQRSTUVWXYZ")}${r.pick("ABCDEFGHJKLMNPQRSTUVWXYZ")}${r.pick(["-", "", "/", " "])}${r.int(1000, 999999)}`;

  /** A price: what is printed, and the truth line for it. */
  const money = (lo = 2, hi = 180) => {
    const whole = ["SEK", "PLN", "DKK", "MXN"].includes(currency) ? r.int(lo, hi) * 10 : r.int(lo, hi);
    const minor = whole * 100 + (r.chance(0.45) ? 0 : r.pick([50, 99, 95, 25, 75, 49]));
    const style = r.int(0, 4);
    const opts = { style: "currency", currency, currencyDisplay: style === 3 ? "code" : "narrowSymbol" };
    if (minor % 100 === 0 && style < 2) opts.maximumFractionDigits = opts.minimumFractionDigits = 0;
    const text = new Intl.NumberFormat(locale, opts).format(minor / 100).replace(/[\u00a0\u202f]/g, " ");
    return { text, truth: `f $${currency}:${minor} @${text}` };
  };

  /** A date after 22 December 2026, printed in one of many ways. `d` is the truth's date text. */
  const when = ({ time = r.chance(0.5), year = r.chance(0.7), near = false } = {}) => {
    const day = new Date(Date.UTC(2026, 11, 23 + r.int(0, near ? 60 : 260)));
    const [y, m, d] = [day.getUTCFullYear(), day.getUTCMonth() + 1, day.getUTCDate()];
    const h = r.int(8, 21), min = r.pick([0, 0, 15, 30, 45]);
    const style = r.pick(year ? ["long", "medium", "numeric", "weekday", "iso"] : ["short", "weekdayShort"]);
    const fmt = (o) => new Intl.DateTimeFormat(locale, { timeZone: "UTC", ...o }).format(day);
    const printed = {
      long: () => fmt({ day: "numeric", month: "long", year: "numeric" }), medium: () => fmt({ day: "numeric", month: "short", year: "numeric" }),
      numeric: () => fmt({ day: "2-digit", month: "2-digit", year: "numeric" }), weekday: () => fmt({ weekday: "long", day: "numeric", month: "long", year: "numeric" }),
      iso: () => `${y}-${pad(m)}-${pad(d)}`, short: () => fmt({ day: "numeric", month: "long" }), weekdayShort: () => fmt({ weekday: "short", day: "numeric", month: "short" }),
    }[style]();
    let text = printed, iso = year ? `${y}-${pad(m)}-${pad(d)}` : `--${pad(m)}-${pad(d)}`;
    if (time) {
      const clock = country === "US" && r.chance(0.7) ? `${((h + 11) % 12) + 1}:${pad(min)} ${h < 12 ? "AM" : "PM"}` : `${pad(h)}:${pad(min)}`;
      text = `${printed}${r.pick([", ", " · ", "  ", " | "])}${clock}`;
      iso += `T${pad(h)}:${pad(min)}`;
    }
    const kind = `${style}${time ? "+time" : ""}${year ? "" : " no year"}`;
    return { text, iso, d: (roles, remind = true) => `d ${iso} ${roles}${remind ? " R" : ""} @${text}`, kind };
  };
  return { r, language, country, currency, say, person, town, venue, brand, code, money, when };
}

const ab = (words) => `ab ${words.replaceAll(",", "|")}`;
const things = Object.fromEntries(Object.entries(W.THINGS).map(([topic, s]) => [topic, s.split(";").map((x) => x.split("|"))]));
const pickThing = (c, topics = Object.keys(things)) => { const topic = c.r.pick(topics); const [name, words] = c.r.pick(things[topic]); return { topic, name, words }; };
const optional = (c, p, line) => c.r.chance(p) ? [line] : [];

// Each genre: [weight, surfaces, make(c) -> {topic, lines, truth}].
const GENRES = {
  event: [9, ["poster", "social", "web", "email", "board"], (c) => {
    const topic = c.r.pick(Object.keys(W.EVENTS)); const [kind, words] = c.r.pick(W.EVENTS[topic]).split("|");
    const act = c.r.pick([`${c.r.pick(W.ADJ)} ${c.r.pick(W.NOUN)}s`, c.person(), `The ${c.r.pick(W.NOUN)} ${c.r.pick(["Sessions", "Project", "Society", "Affair", "Hours"])}`, `${c.town()} ${cap(kind.replace(/^a /, ""))}`]);
    const venue = c.venue(), when = c.when(), m = c.money(2, 40), free = c.r.chance(0.2);
    const head = c.r.chance(0.5) ? act.toUpperCase() : act;
    const body = c.r.shuffle([`${venue}${c.r.chance(0.4) ? `, ${c.town()}` : ""}`, when.text, free ? c.say.free : `${c.say.tickets} ${m.text}`]);
    return { topic, lines: [`# ${head}`, ...optional(c, 0.7, cap(kind)), ...body, ...optional(c, 0.3, `${c.r.pick(["All ages", "18+", "Bring a cushion", "Bar open", "Limited places", "Dogs welcome", "Step-free access"])}`), ...optional(c, 0.2, `~ ${c.brand()}`)],
      truth: [ab(`${words},event`), `f ${act}|${head}`, `f ${venue}`, ...(free ? [] : [m.truth]), when.d("starts"), `p event:${venue}`] };
  }],
  appointment: [6, ["email", "chat", "web", "notes", "screenphoto"], (c) => {
    const topic = c.r.pick(Object.keys(W.APPOINTMENTS)); const [kind, words] = c.r.pick(W.APPOINTMENTS[topic]).split("|");
    const who = c.brand(), when = c.when({ time: true, near: true }), ref = c.code();
    const lines = [c.r.pick([`${who}`, `From: ${who}`, `${who} — ${cap(kind)}`]), c.r.pick([`Your ${kind} is booked`, `${cap(kind)} confirmed`, `See you for your ${kind}`, `Reminder: ${kind}`]), when.text,
      ...optional(c, 0.5, `${c.say.ref} {ref:${ref}}`), ...optional(c, 0.4, c.r.pick(["Please arrive 10 minutes early", "24 hours notice to cancel", "Reply C to cancel", "Parking is behind the building", "Bring your paperwork"]))];
    return { topic, lines, truth: [ab(`${words},booking,appointment`), `f ${who}`, when.d("starts"), "st confirmed"] };
  }],
  table: [3, ["email", "web", "chat"], (c) => {
    const who = c.venue(), when = c.when({ time: true, near: true }), n = c.r.int(2, 9);
    return { topic: "restaurant", lines: [who, c.r.pick(["Table confirmed", "Booking confirmed", "We've saved your table", "Your reservation"]), when.text, c.r.pick([`Party of ${n}`, `${n} guests`, `Table for ${n}`]), ...optional(c, 0.4, `Name: {name:${c.person()}}`)],
      truth: [ab("restaurant,table,booking,reservation,dinner"), `f ${who}`, `f ${n}`, when.d("starts"), "st confirmed"] };
  }],
  stay: [3, ["email", "web"], (c) => {
    const who = `${c.r.pick(W.ADJ)} ${c.r.pick(W.NOUN)} ${c.r.pick(["Inn", "Lodge", "Guesthouse", "Rooms", "Hotel", "Cabins"])}`, m = c.money(60, 500);
    const a = c.when({ time: false, year: true }), ref = c.code();
    const end = new Date(Date.parse(`${a.iso}T00:00:00Z`) + c.r.int(1, 7) * 864e5);
    const out = new Intl.DateTimeFormat(`${c.language}-${c.country}`, { timeZone: "UTC", day: "numeric", month: "long", year: "numeric" }).format(end);
    return { topic: "travel-other", lines: [who, c.r.pick(["Your stay is confirmed", "Booking confirmation", "We look forward to seeing you"]), `Check-in: ${a.text}`, `Check-out: ${out}`, `${c.say.total} ${m.text}`, `${c.say.ref} {ref:${ref}}`],
      truth: [ab("hotel,room,stay,booking,accommodation,inn,lodge,cabin"), `f ${who}`, m.truth, `d ${a.iso}..${end.toISOString().slice(0, 10)} starts,ends R @Check-in: ${a.text}`, "st confirmed"] };
  }],
  travel: [3, ["ticket", "email", "web"], (c) => {
    const mode = c.r.pick([["Coach", "coach,bus"], ["Rail ticket", "train,rail"], ["Ferry crossing", "ferry,boat"], ["Flight", "flight"]]);
    const from = c.town(), to = c.town(), when = c.when({ time: true, year: true }), m = c.money(8, 160);
    return { topic: "travel-other", lines: [`${c.r.pick(W.ADJ)} ${c.r.pick(["Lines", "Air", "Rail", "Ferries"])} — ${mode[0]}`, `${from} → ${to}`, when.text, `${c.r.pick(["Seat", "Coach B seat", "Deck", "Gate"])} ${c.r.int(2, 60)}`, m.text, `${c.say.ref} {ref:${c.code()}}`, ...optional(c, 0.4, `Passenger: {name:${c.person()}}`)],
      truth: [ab(`${mode[1]},ticket,journey,booking`), `f ${to}`, m.truth, when.d("starts"), "st confirmed"] };
  }],
  product: [16, ["shop", "shop", "web", "label", "social", "search"], (c) => {
    const t = pickThing(c), material = c.r.pick(W.MATERIAL), colour = c.r.pick(W.COLOUR), m = c.money(3, 220), was = c.money(221, 400);
    const size = `${c.r.int(12, 180)} ${c.r.pick(["cm", "cm", "mm"])}`;
    const title = c.r.pick([`${cap(colour)} ${t.name}`, `${c.r.pick(W.ADJ)} ${t.name}`, `The ${c.town()} ${t.name}`, `${cap(material)} ${t.name}`, `${cap(t.name)}, ${colour}`]);
    const extra = c.r.some([`${c.say.material}: ${material}`, `${c.say.size}: ${size}`, `${cap(c.r.pick(["In stock", "Only 2 left", "Made to order", "Back soon", "Click & collect"]))}`, `${c.r.pick(["Delivery", "Ships"])} ${c.r.int(2, 9)}–${c.r.int(10, 20)} days`, `${c.r.pick(["Wipe clean", "Hand made", "2 year guarantee", "Flat packed", "Recycled packaging", "Small batch"])}`, c.brand(), `${c.say.ref} ${c.code()}`], c.r.int(1, 4));
    return { topic: t.topic, lines: [`# ${title}`, c.r.chance(0.2) ? `${c.say.price}: ${m.text} (was ${was.text})` : m.text, ...extra],
      truth: [ab(t.words), `f ${title}|${t.name}`, m.truth, ...extra.filter((e) => e.includes(size)).map(() => `f ${size}|${size.replace(" ", "")}`)] };
  }],
  wish: [6, ["chat", "social", "notes", "hand"], (c) => {
    const t = pickThing(c), m = c.money(5, 90), shop = c.brand();
    const lines = c.r.pick([
      [`> ${shop} has the ${t.name} I mentioned`, `> ${m.text}!`, "< ooh"], [`> look at this ${t.name}`, `> from ${shop}, ${m.text}`],
      [`${t.name} — try ${shop}`, `about ${m.text}`, c.r.pick(["ask first", "maybe for the spring", "check measurements", "not the big one"])], [`< remind me: ${t.name}`, `< ${shop} do one for ${m.text}`],
    ]);
    return { topic: t.topic, lines, truth: [ab(t.words), `f ${t.name}`, `f ${shop}`, m.truth] };
  }],
  recipe: [7, ["web", "notes", "hand", "paper", "social", "screenphoto"], (c) => {
    const main = c.r.pick(W.FOOD), dish = c.r.pick(W.DISH), title = c.r.pick([`${cap(main)} ${dish}`, `${c.r.pick(["Burnt butter", "Smoky", "Lemony", "Sticky", "Herby", "Midweek"])} ${main} ${dish}`, `${c.r.pick(W.FIRST)}'s ${main} ${dish}`]);
    const items = c.r.some(W.EXTRA_FOOD, c.r.int(3, 7)).map((x) => `- ${c.r.pick(["1", "2", "3", "200 g", "50 ml", "1 tbsp", "2 tsp", "a handful of"])} ${x}`);
    const serves = c.r.int(2, 8), mins = c.r.int(3, 18) * 5;
    return { topic: "recipe", lines: [`# ${title}`, ...optional(c, 0.7, `Serves ${serves}`), `- ${c.r.int(1, 6)} x ${main}`, ...items, `${c.r.pick(["Bake", "Simmer", "Roast", "Cook"])} ${mins} ${c.r.pick(["minutes", "min", "mins"])}`],
      truth: [ab(`recipe,${main},${dish}`), `f ${main}`] };
  }],
  shopping: [4, ["notes", "hand", "chat", "whiteboard"], (c) => {
    const items = c.r.some([...W.EXTRA_FOOD, ...W.FOOD, "foil", "bin bags", "washing tabs", "batteries", "candles", "nappies", "compost"], c.r.int(3, 8));
    const lines = c.r.chance(0.3) ? [`> can you pick up ${items.slice(0, -1).join(", ")} and ${items.at(-1)}?`] : [c.r.pick(["to get", "SHOPPING", "from the big shop", "list for sat", "don't forget"]), ...items.map((x) => `- ${x}`)];
    return { topic: "groceries", lines, truth: [ab("shopping,grocery,list,errand,food"), `f ${items[0]}`, `f ${items[1]}`, `f ${items[2]}`] };
  }],
  bill: [5, ["email", "web", "paper", "screenphoto"], (c) => {
    const kind = c.r.pick([["water", "water"], ["electricity", "electric,energy"], ["broadband", "broadband,internet"], ["gas", "gas,energy"], ["phone", "phone,mobile"], ["service charge", "service charge,management"], ["nursery fees", "nursery,fee"], ["membership", "membership,subscription"]]);
    const who = c.brand(), m = c.money(9, 260), when = c.when({ time: false, year: true, near: true });
    return { topic: "bill", lines: [`${who}`, `${cap(kind[0])} ${c.r.pick(["bill", "invoice", "statement"])}`, `${c.say.total}: ${m.text}`, `${c.say.due}: ${when.text}`, `${c.say.ref} {ref:${c.code()}}`, ...optional(c, 0.3, `{name:${c.person()}}`)],
      truth: [ab(`bill,invoice,statement,payment,${kind[1]}`), `f ${who}`, m.truth, when.d("expires,bookBy"), "no share"] };
  }],
  renewal: [4, ["email", "web"], (c) => {
    const kind = c.r.pick([["home insurance", "insurance"], ["gym membership", "gym,membership"], ["allotment rent", "allotment,rent"], ["museum pass", "pass,museum"], ["software licence", "licen,software"], ["boat mooring permit", "mooring,permit"], ["magazine subscription", "subscription,magazine"]]);
    const who = c.brand(), m = c.money(5, 200), when = c.when({ time: false, year: true });
    return { topic: "renewal", lines: [who, c.r.pick([`Your ${kind[0]} renews soon`, `${cap(kind[0])} renewal`, `Time to renew your ${kind[0]}`]), `${c.r.pick(["Renews on", "Expires", "Valid until"])} ${when.text}`, `${c.say.price}: ${m.text}`, ...optional(c, 0.5, `${c.say.ref} {ref:${c.code()}}`)],
      truth: [ab(`renewal,renew,${kind[1]}`), `f ${who}`, m.truth, when.d("renews,expires")] };
  }],
  delivery: [4, ["email", "web", "chat"], (c) => {
    const who = c.brand(), t = pickThing(c), when = c.when({ time: false, year: false, near: true }), ref = c.code();
    return { topic: "delivery", lines: [who, c.r.pick(["Your order is on its way", "Dispatched!", "Order confirmed", "Out for delivery soon"]), `1 × ${t.name}`, `${c.r.pick(["Expected", "Arriving", "Delivery"])} ${when.text}`, `Order {ref:${ref}}`, ...optional(c, 0.4, `{address:${c.r.int(1, 90)} ${c.r.pick(W.ADJ)} ${c.r.pick(W.STREET)}}, {postcode:WE${c.r.int(1, 9)} ${c.r.int(1, 9)}${c.r.pick("ABDEFGHJ")}${c.r.pick("LNPQRSTU")}}`)],
      truth: [ab(`delivery,order,parcel,${t.words}`), `f ${t.name}`, when.d("delivery")] };
  }],
  warranty: [3, ["paper", "email", "label"], (c) => {
    const t = pickThing(c, ["appliance", "gadget"]), model = `${c.r.pick("KTVXBN")}${c.r.pick("ADMRS")}-${c.r.int(10, 999)}`, when = c.when({ time: false, year: true }), who = c.brand();
    return { topic: "warranty", lines: [`${who} ${t.name}`, c.r.pick(["Guarantee card", "Warranty registered", "Keep this for your records"]), `Model ${model}`, `Serial {ref:${c.code()}}`, `${c.r.pick(["Covered until", "Guarantee ends"])} ${when.text}`],
      truth: [ab(`warranty,guarantee,${t.words}`), `f ${model}`, when.d("expires")] };
  }],
  equipment: [4, ["label", "label", "paper"], (c) => {
    const t = pickThing(c, ["appliance", "gadget", "diy", "garden"]), model = `${c.r.pick("KTVXBNRPG")}${c.r.pick("ADMRSEL")}${c.r.int(100, 9999)}`;
    const spec = c.r.some([`${c.r.pick([12, 18, 36, 230])}V`, `${c.r.int(3, 24) * 100}W`, `${c.r.int(1, 30)} L`, `IP${c.r.pick([20, 44, 54, 65])}`, `${c.r.int(1, 40)} kg`], c.r.int(2, 4));
    return { topic: "gadget", lines: [`# ${t.name.toUpperCase()}`, `MODEL ${model}`, ...spec, ...optional(c, 0.5, c.r.pick(["Do not immerse", "Indoor use only", "Clean filter monthly", "Store dry"]))],
      truth: [ab(`${t.words},label,plate,equipment,appliance`), `f ${model}`, `f ${spec[0]}|${spec[0].replace(" ", "")}`, "no calendar"] };
  }],
  plant: [4, ["label", "shop", "social"], (c) => {
    const [name, words] = c.r.pick(things.plant), variety = `'${c.r.pick(W.ADJ)} ${c.r.pick(W.NOUN)}'`, height = `${c.r.int(2, 25) * 10} cm`;
    return { topic: "plant", lines: [`# ${cap(name)} ${variety}`, c.r.pick(["Full sun", "Part shade", "Shade", "Sun or part shade"]), `Height ${height}`, ...optional(c, 0.6, c.r.pick(["Water sparingly", "Hardy", "Protect from frost", "Feed in spring", "Good for bees"])), ...optional(c, 0.5, c.money(2, 30).text)],
      truth: [ab(words), `f ${variety.slice(1, -1)}`, `f ${height}|${height.replace(" ", "")}`] };
  }],
  media: [6, ["social", "chat", "web", "notes"], (c) => {
    const kind = c.r.pick([["book", "book,novel,read", "by"], ["record", "record,album,music,vinyl", "from"], ["tv", "series,show,film,watch,documentary", "on"]]);
    const title = `The ${c.r.pick(W.BOOKS)} ${c.r.pick(["of", "and", "at"])} ${c.r.pick(W.NOUN)}s`, by = kind[0] === "tv" ? c.brand() : c.person();
    const lines = c.r.pick([[title, `${kind[2]} ${by}`, c.r.pick(["★★★★☆", "out now", "a quiet marvel", "couldn't stop"])], [`> you'd love "${title}"`, `> ${kind[2]} ${by}`], [`add: ${title}`, `(${by})`]]);
    return { topic: kind[0], lines, truth: [ab(kind[1]), `f ${title}`, `f ${by}`] };
  }],
  venue: [5, ["social", "web", "maps", "chat", "sign", "search"], (c) => {
    const topic = c.r.pick(["restaurant", "cafe", "visit"]), who = c.venue(), street = `${c.r.int(1, 90)} ${c.r.pick(W.ADJ)} ${c.r.pick(W.STREET)}`, town = c.town();
    const what = { restaurant: ["Kitchen & bar|restaurant,food,dining", "Noodle house|restaurant,noodle,food", "Supper club|restaurant,supper,food"], cafe: ["Coffee & cake|café,cafe,coffee", "Tea room|tea,café,cafe"], visit: ["Museum|museum", "Gardens|garden", "Gallery|gallery,art"] }[topic];
    const [label, words] = c.r.pick(what).split("|");
    return { topic, lines: [`# ${who}`, label, `${street}, ${town}`, `${c.say.open} ${c.r.pick(["Mo–Fr", "Tue–Sun", "daily", "Sat & Sun"])} ${c.r.int(7, 11)}:00–${c.r.int(15, 23)}:00`, ...optional(c, 0.5, `★ ${c.r.int(3, 4)}.${c.r.int(0, 9)} (${c.r.int(8, 900)})`)],
      truth: [ab(words), `f ${who}`, `p shows,event:${who}|${street}|${town}`] };
  }],
  library: [2, ["email", "web"], (c) => {
    const title = `The ${c.r.pick(W.BOOKS)}'s ${c.r.pick(W.NOUN)}`, when = c.when({ time: false, year: true, near: true }), who = `${c.town()} Library`;
    return { topic: "library", lines: [who, c.r.pick(["Items due soon", "Ready for collection", "Loan reminder"]), title, `${c.r.pick(["Due", "Return by", "Collect by"])} ${when.text}`], truth: [ab("library,loan,book,due,hold"), `f ${title}`, when.d("expires,bookBy")] };
  }],
  sign: [5, ["sign", "board"], (c) => {
    const pick = c.r.pick([
      () => ["parking", [`${c.r.pick(["NO PARKING", "PERMIT HOLDERS", "LOADING ONLY", "PAY AT METER"])}`, `${c.r.int(6, 10)}am – ${c.r.int(4, 8)}pm`, `Zone ${c.r.pick("ABDEFGHJKLM")}`], "parking,sign,permit,loading"],
      () => ["sign", [c.r.pick(["WET PAINT", "PRIVATE PATH", "BEWARE OF THE GEESE", "LIFT OUT OF ORDER", "NO CAMPING", "DEEP WATER"]), c.r.pick(["Please use the stairs", "Sorry for any trouble", "Keep to the track", "By order of the parish", "Thank you"])], "sign,notice,warning"],
      () => ["sign", [c.venue(), c.r.pick(["Back in 10 minutes", "Closed for stocktaking", "Please ring the bell", "Cash and card welcome", "Queue this side"])], "sign,notice,shop"],
    ])();
    return { topic: pick[0], lines: pick[1], truth: [ab(pick[2]), `f ${pick[1][1]}`, "no remind,calendar"] };
  }],
  timetable: [2, ["sign", "web", "paper"], (c) => {
    const route = c.r.int(2, 98), to = c.town(), times = Array.from({ length: c.r.int(4, 8) }, (_, i) => `${pad(6 + i * 2 + c.r.int(0, 1))}:${pad(c.r.int(0, 11) * 5)}`);
    return { topic: "timetable", lines: [`${c.r.pick(["Bus", "Tram", "Shuttle"])} ${route} → ${to}`, c.r.pick(["Monday to Friday", "Saturdays", "Daily", "Winter service"]), times.slice(0, 4).join("  "), times.slice(4).join("  ")].filter(Boolean),
      truth: [ab("timetable,bus,tram,shuttle"), `f ${to}`, "no remind"] };
  }],
  property: [2, ["web", "social", "board"], (c) => {
    const street = `${c.r.pick(W.ADJ)} ${c.r.pick(W.STREET)}`, m = c.money(400, 1900), beds = c.r.int(1, 4);
    return { topic: "property", lines: [c.r.pick(["TO LET", "To rent", "Now letting"]), `${beds} bed ${c.r.pick(["flat", "house", "cottage", "studio"])}, ${street}, ${c.town()}`, `${m.text} pcm`, `Viewings {phone:01632 960${pad(c.r.int(0, 99))}${c.r.int(0, 9)}}`],
      truth: [ab("flat,house,cottage,studio,rent,property,let"), `f ${street}`, m.truth] };
  }],
  job: [2, ["web", "board", "social"], (c) => {
    const role = c.r.pick(["gardener", "bar staff", "bike mechanic", "library assistant", "cleaner", "delivery rider", "market stall help", "kitchen porter"]), who = c.brand(), m = c.money(10, 19), when = c.when({ time: false, year: true, near: true });
    return { topic: "job", lines: [`${c.r.pick(["Wanted", "Now hiring", "Join us"])}: ${role}`, who, `${m.text} ${c.r.pick(["an hour", "per hour", "p/h"])}`, `Apply by ${when.text}`], truth: [ab(`job,vacancy,hiring,work,${role}`), `f ${role}`, m.truth, when.d("expires,bookBy")] };
  }],
  todo: [4, ["notes", "hand", "whiteboard", "chat"], (c) => {
    const jobs = c.r.some(["ring the roofer", "post the form", "fix the latch", "return the drill", "water the tomatoes", "book the sweep", "email the tutor", "sort the loft box", "buy stamps", "clean the filter", "charge the lights", "find the deed", "measure the window", "cancel the trial", "label the jars"], c.r.int(3, 7));
    return { topic: "note", lines: [c.r.pick(["TODO", "this week", "before Friday!", "jobs", "brain dump"]), ...jobs.map((j) => `- ${j}`)], truth: [ab("list,note,to-do,todo,task,job,reminder"), `f ${jobs[0]}`, `f ${jobs[1]}`, "no calendar", "list main=- second=- third=-"] };
  }],
  banter: [4, ["chat", "social", "forum"], (c) => {
    const lines = c.r.some(W.BANTER, c.r.int(3, 6)).map((b, i) => `${i % 2 ? "<" : ">"} ${b}`);
    return { topic: "other", lines, truth: [ab("chat,message,conversation,joke,note,post"), "no remind,calendar"] };
  }],
  screen: [4, ["settings", "sheet", "forum", "search"], (c) => {
    const kind = c.r.pick(["settings", "sheet", "weather"]);
    if (kind === "settings") return { topic: "other", surfaces: ["settings"], lines: [c.r.pick(["Display", "Privacy", "Storage", "Sound", "Language"]), ...c.r.some(["Dark mode", "Auto-lock", "Location", "Vibrate", "Large text", "Backup", "Captions", "Night shift"], c.r.int(4, 7)).map((s) => `${s}  ${c.r.pick(["On", "Off", "Ask", "2 min", "›"])}`)], truth: [ab("settings,screen,options"), "no remind,calendar"] };
    if (kind === "sheet") { const rows = c.r.some(["Heating", "Snacks", "Printing", "Travel", "Raffle", "Hire", "Tools", "Stamps", "Flowers", "Rent"], c.r.int(4, 8)).map((x) => `${x}  ${c.r.int(3, 400)}.${pad(c.r.int(0, 99))}`); return { topic: "other", surfaces: ["sheet"], lines: [`${c.town()} ${c.r.pick(["club accounts", "budget", "tally", "stock sheet"])}`, ...rows], truth: [ab("spreadsheet,sheet,budget,table,accounts,stock,tally"), "no remind,calendar"] }; }
    return { topic: "other", surfaces: ["web", "search"], lines: [`Weather · ${c.town()}`, ...["Today", "Thu", "Fri", "Sat"].map((d) => `${d} ${c.r.int(-3, 18)}° ${c.r.pick(["Rain", "Cloudy", "Sunny", "Fog", "Windy", "Sleet"])}`)], truth: [ab("weather,forecast"), "no remind,calendar"] };
  }],
};

const BAG = Object.entries(GENRES).flatMap(([name, [weight]]) => Array(weight).fill(name));

/** One composed item, the same for the same key. */
export function compose(key, id) {
  const r = rng(`compose/${key}`);
  const genre = r.pick(BAG);
  const c = ctx(r);
  const [, surfaces, make] = GENRES[genre];
  const out = make(c);
  // Pictures in other languages keep their own words for prices and dates; the English phrases around them are a
  // mixed-language page, which real screens often are.
  return { id, language: c.language, country: c.country, topic: out.topic, surfaces: out.surfaces ?? surfaces, genre, lines: out.lines, truth: out.truth, story: null, origin: "composed" };
}
export const GENRE_NAMES = Object.keys(GENRES);
