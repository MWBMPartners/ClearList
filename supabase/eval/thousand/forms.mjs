// How a thing may turn up in a picture: seventeen forms, each composing its own words and, beside them, the truth of what
// they say (the picture bank's line format, supabase/eval/images). Names, streets and towns are invented here.
const l = (s) => s.split("|");
const WORDS = {
  first: l("Osric|Ottoline|Caspar|Una|Tobit|Wynn|Pia|Bram|Ines|Gwil|Morwenna|Nye|Lotte|Ivo|Hespera|Fenn|Dilys|Rufus|Zofia|Emre|Astrid|Benno|Calla|Idris|Junia|Kester"),
  last: l("Quennell|Pumfrey|Draper|Thackwray|Ulcombe|Skerne|Bellwether|Marchbank|Tolley|Ravensdale|Corrigan-Lisle|Ostrey|Hallam-Voss|Peverell|Lindqvist|Okonjo|Marsh|Yeandle"),
  town: l("Skerne Bay|Upper Tolley|Fenny Drove|Pumfrey|Thornmere|Saltby|Ullock|Great Marrow|Nether Yeld|Cold Ashby Moor|Wendry|Larkfold|Dunmarrow|Port Hallow|Isle of Sorrel|Castle Quarrey"),
  hall: l("Old Tannery|Drill Hall|Lamp Works|Corn Loft|Pumping Station|Quay Rooms|Miners' Institute|Glasshouse|Village Rooms|Tide Mill|Long Barn|Cooperage"),
  brand: l("Hob & Heron|Tarn Supply|Pennywhistle Stores|Larch and Line|Copper Finch|The Odd Hour|Millrace Goods|Fettle|Bright Anvil|Otter Row|Wicket & Sons|Longshadow|Plumb Line|Juniper Yard|Saltmarsh Trading|Tern Street"),
  street: l("Ropewalk|Tanner's Hill|Quince Lane|Lower Wharf|Coldharbour Row|Vicarage Steps|Kiln Street|Sparrow Close|Mill Leat|Station Parade"),
};
const LOCAL = { // halls, businesses, streets and towns of the other languages
  fr: ["Salle du Lavoir|Halle aux Grains|La Vieille Forge", "Atelier Merlin|Maison Sarcelle|Chez Ondine", "rue des Tilleuls|quai du Moulin", "Saint-Orvin|Montcendre"], de: ["Alte Gerberei|Kulturscheune|Haus am Wehr", "Werkstatt Amsel|Lindenhof|Haus Quitte", "Mühlgasse|Am Wehr", "Niederlauken|Bad Ostern"],
  es: ["Sala Azafrán|Antigua Lonja|Casa del Molino", "Taller Mirlo|Casa Nogal|Tienda Alondra", "calle del Olmo|plaza del Pozo", "Villaserena|Puerto Alcor"], it: ["Sala del Mulino|Ex Conceria|Teatro Piccolo Rio", "Bottega Merlo|Casa Noce|Officina Alba", "via dei Tigli|vicolo del Pozzo", "Montesereno|Porto Alcione"],
  nl: ["De Oude Smidse|Zaal De Wilg|Het Pakhuis", "Werkplaats Merel|Huis Linde|De Kwartel", "Molenpad|Wilgenkade", "Oosterwolde aan Zee|Kleinveen"], pt: ["Sala do Moinho|Antiga Fábrica|Casa do Largo", "Oficina Melro|Casa Nogueira|Loja Andorinha", "rua das Tílias|largo do Poço", "Vila Serena|Porto Alvor"],
  sv: ["Gamla Garveriet|Kvarnsalen|Magasinet", "Verkstad Koltrasten|Hus Lind|Butik Lärkan", "Lindvägen|Kvarngränd", "Norrvik|Lilla Åsby"], pl: ["Stara Garbarnia|Sala pod Młynem|Dom Kultury Wierzba", "Warsztat Kos|Dom Lipa|Sklep Skowronek", "ulica Lipowa|plac Studzienny", "Zalesie Dolne|Wierzbno Małe"],
  da: ["Det Gamle Garveri|Møllesalen|Pakhuset", "Værksted Solsort|Hus Lind|Butik Lærken", "Lindevej|Møllestræde", "Nørrevig|Lille Åby"], tr: ["Eski Tabakhane|Değirmen Salonu|Ambar", "Karatavuk Atölyesi|Ihlamur Evi|Tarla Kuşu", "Ihlamur Sokak|Kuyu Meydanı", "Yeşilova Köyü|Kumluburun"],
  cs: ["Stará koželužna|Sál U Mlýna|Sýpka", "Dílna Kos|Dům Lípa|Obchod Skřivan", "Lipová ulice|Studniční náměstí", "Dolní Zálesí|Vrbno"],
};
const FIRST = () => ({ words: WORDS, local: LOCAL, english: ENGLISH, codes: ["TW", "KQ", "HB", "VX", "RM", "LD"] });
const ENGLISH = { price: "Price", total: "Total", due: "Pay by", ref: "Ref", booked: "Your booking is confirmed", moved: "Your booking has been moved", now: "New time", cancelled: "Your booking has been cancelled", from: "From", until: "Until", tickets: "Tickets" };
export const PLACES = [["GB", "GBP", "Europe/London", "en_GB"], ["GB", "GBP", "Europe/London", "en_GB"], ["GB", "GBP", "Europe/London", "en_GB"], ["US", "USD", "America/Chicago", "en_US"], ["IE", "EUR", "Europe/Dublin", "en_IE"], ["AU", "AUD", "Australia/Sydney", "en_AU"], ["CA", "CAD", "America/Toronto", "en_CA"], ["NZ", "NZD", "Pacific/Auckland", "en_NZ"], ["IN", "INR", "Asia/Kolkata", "en_IN"], ["ZA", "ZAR", "Africa/Johannesburg", "en_ZA"]];
export const COUNTRY = { GB: "United Kingdom", US: "USA", IE: "Ireland", AU: "Australia", CA: "Canada", NZ: "New Zealand", IN: "India", ZA: "South Africa" };
export const pad = (n) => String(n).padStart(2, "0"), iso = (d) => d.toISOString().slice(0, 10);
export const NOW = "2026-12-22T09:00:00Z";
const dayAt = (n) => new Date(Date.parse("2026-12-22T00:00:00Z") + n * 864e5);

/** What one capture is written with: its language, country and money, and how its dates are printed. */
export function pen(r, { tongue = null, place = null, dates = "timed", town = null, between = null, pool = FIRST() }) {
  const { words: WORDS, local: LOCAL } = pool;
  const [country, currency, zone] = tongue ? [tongue.country, tongue.currency, tongue.zone] : place;
  const language = tongue?.language ?? "en", say = tongue?.say ?? pool.english, own = tongue ? LOCAL[language].map(l) : null, locale = `${language}-${country}`;
  const c = {
    r, language, country, currency, zone, say, dates,
    person: () => `${r.pick(WORDS.first)} ${r.pick(WORDS.last)}`, first: () => r.pick(WORDS.first),
    hall: () => own ? r.pick(own[0]) : r.chance(0.6) ? `The ${r.pick(WORDS.hall)}` : r.pick(WORDS.hall), brand: () => r.pick(own ? own[1] : WORDS.brand),
    town: town ?? r.pick(own ? own[3] : WORDS.town), street: () => own ? `${r.pick(own[2])} ${r.int(1, 90)}` : `${r.int(1, 90)} ${r.pick(WORDS.street)}`,
    code: () => `${r.pick(pool.codes)}${r.pick(["-", "", ""])}${r.int(10000, 989999)}`,
    any: (...xs) => r.pick(xs), en: !tongue,
    /** How a reference is printed: as "Ref", or in full. */
    ref: (code) => `${tongue ? say.ref : r.pick(["Ref", "Ref:", "Booking reference:", "Booking ref:", "Your reference is"])} {ref:${code}}`,
  };
  /** A price: what is printed, and its truth line. */
  c.money = (lo, hi) => {
    const big = { SEK: 10, DKK: 10, TRY: 20, CZK: 20, INR: 40, ZAR: 10, PLN: 4 }[currency] ?? 1;
    const minor = Math.round(r.int(lo, hi) * big) * 100 + (big > 1 ? 0 : r.pick([0, 0, 50, 99, 95, 25]));
    const o = { style: "currency", currency, currencyDisplay: ["CAD", "AUD", "NZD"].includes(currency) && r.chance(0.5) ? "code" : "narrowSymbol", ...(minor % 100 === 0 && r.chance(0.6) ? { minimumFractionDigits: 0, maximumFractionDigits: 0 } : {}) };
    const text = new Intl.NumberFormat(locale, o).format(minor / 100).replace(/[\u00a0\u202f]/g, " ");
    return { text, minor, truth: `f $${currency}:${minor} @${text}` };
  };
  const fmt = (d, o) => new Intl.DateTimeFormat(locale, { timeZone: "UTC", ...o }).format(d).replace(/[\u00a0\u202f]/g, " ");
  const numeric = (d) => fmt(d, { day: "2-digit", month: "2-digit", year: "numeric" });
  /** A date as this capture prints them. { text, truth(roles) → its truth line, day, iso } */
  c.when = ({ style = dates, time = true, near = 75, far = null } = {}) => {
    let n = between ? r.int(...between) : r.int(3, near);
    if (style === "past") n = -r.int(20, 300);
    if (far) n += far;
    let d = dayAt(n);
    // Day and month can only be mixed up when both are small.
    if (style === "numeric") { while (d.getUTCDate() > 12 || d.getUTCDate() === d.getUTCMonth() + 1) { n++; d = dayAt(n); } }
    const at = time && !["allday", "multi"].includes(style) ? [r.int(8, 20), r.pick([0, 0, 15, 30, 45])] : null;
    const year = style === "noyear" ? false : ["past", "zone", "numeric", "multi"].includes(style) || r.chance(0.75);
    // With no year beside it, a day of the past would be read as the next one.
    const long = r.pick([{ weekday: "long", day: "numeric", month: "long" }, { day: "numeric", month: "long" }, { weekday: "short", day: "numeric", month: "short" }, { day: "numeric", month: "short" }]);
    const day = style === "numeric" ? numeric(d) : fmt(d, { ...long, ...(year ? { year: "numeric" } : {}) });
    const clock = at && (["US", "CA", "AU", "IN"].includes(country) ? `${(at[0] + 11) % 12 + 1}:${pad(at[1])} ${at[0] < 12 ? "AM" : "PM"}` : `${pad(at[0])}:${pad(at[1])}`);
    // A weekday beside a day and a month settles the year without its being printed.
    let text = at ? `${day}, ${clock}` : day, settled = year || (style !== "numeric" && long.weekday), start = `${settled ? iso(d) : `-${iso(d).slice(4)}`}${at ? `T${pad(at[0])}:${pad(at[1])}` : ""}`, end = "";
    if (style === "multi") {
      const last = dayAt(n + r.int(1, 5));
      const [a, b] = [d, last].map((x) => fmt(x, { day: "numeric", month: "long", year: "numeric" }));
      text = r.chance(0.5) ? `${a} – ${b}` : `${say.from} ${a} ${say.until.toLowerCase()} ${b}`;
      end = `..${iso(last)}`;
    }
    const remind = style !== "past";
    return { text, day: n, start, truth: (roles) => `d ${start}${end} ${style === "multi" ? "starts,ends" : roles}${remind ? " R" : ",past"} @${text}` };
  };
  /** The line that says which country it is, where a date in numbers or a zone needs it. */
  c.where = () => `${c.town}, ${COUNTRY[country] ?? new Intl.DisplayNames([language], { type: "region" }).of(country)}`;
  return c;
}

export const cap = (s) => s[0].toUpperCase() + s.slice(1);
/** A date's lines and truth, or none when this capture has no date. */
export const dated = (c, roles, line = (t) => t, o = {}) => {
  if (c.dates === "none") return { lines: [], truth: [] };
  const w = c.when({ style: c.dates, ...o });
  return { lines: [line(w.text), ...(["numeric", "zone"].includes(c.dates) ? [c.where()] : [])], truth: [w.truth(roles)], w };
};
export const kindOf = (kind, more = "") => `ab ${[...kind.ab, ...(more ? more.split(",") : [])].join("|")}`;
const maybe = (c, p, ...lines) => c.r.chance(p) ? lines : [];
export const BOOKED = "st confirmed,booked,changed,cancelled,paid";

/** form → (c, title, kind) → { surfaces, lines, truth, booking? }. In another language only its own words are printed. */
export const FORMS = {
  event(c, title, kind) {
    const hall = c.hall(), d = dated(c, "starts"), m = c.money(3, 38), free = c.en && c.r.chance(0.25);
    return { surfaces: ["poster", "social", "web", "email"], lines: [`# ${title}`, ...maybe(c, 0.6, cap(kind.type)), hall, ...d.lines, free ? "Free, just turn up" : `${c.say.tickets} ${m.text}`,
      ...(c.en ? maybe(c, 0.5, c.any("Bring a flask", "Beginners welcome", "Limited to 24", "Children with an adult", "Wear old clothes", "Doors half an hour before")) : [])],
      truth: [kindOf(kind), `f ${title}`, `p event:${hall}`, ...d.truth, ...(free ? [] : [m.truth])] };
  },
  ticket(c, title, kind) {
    const hall = c.hall(), d = dated(c, "starts"), m = c.money(8, 70), ref = c.code(), seat = c.en ? `Seat ${c.any("B", "F", "K")}${c.r.int(1, 40)}` : null;
    return { surfaces: ["ticket", "email"], lines: [`# ${title}`, cap(kind.type), hall, ...d.lines, ...(seat ? [seat] : []), m.text, c.ref(ref)], booking: { kind: "event", ref },
      truth: [kindOf(kind, "ticket"), `f ${title}`, `p event:${hall}`, ...d.truth, m.truth, BOOKED] };
  },
  appt(c, title, kind) {
    const who = c.brand(), d = dated(c.dates === "none" ? { ...c, dates: "timed" } : c, "starts"), ref = c.code();
    return { surfaces: ["email", "chat", "web", "paper"], lines: [who, c.say.booked, title, ...d.lines, ...(c.en ? maybe(c, 0.5, c.any("Please come ten minutes early", "Two days' notice to change it", "Reply N if you can't make it")) : []), c.ref(ref)], booking: { kind: "event", ref },
      truth: [kindOf(kind, "appointment,booking"), `f ${title}`, `f ${who}`, ...d.truth, BOOKED] };
  },
  stay(c, title, kind) {
    const m = c.money(35, 240), ref = c.code(), w = c.when({ style: "multi" });
    return { surfaces: ["email", "web"], lines: [title, c.say.booked, w.text, `${c.town}`, `${c.say.total} ${m.text}`, c.ref(ref)], booking: { kind: "hotel", ref },
      truth: [kindOf(kind, "stay,booking,reservation"), `f ${title}`, m.truth, w.truth("starts"), BOOKED] };
  },
  bill(c, title, kind) {
    const who = c.brand(), m = c.money(12, 310), ref = c.code(), d = dated({ ...c, dates: ["numeric", "noyear"].includes(c.dates) ? c.dates : "allday" }, "expires,bookBy", (t) => `${c.say.due} ${t}`, { time: false, near: 40 });
    return { surfaces: ["paper", "email", "web"], lines: [who, title, ...maybe(c, 0.7, cap(kind.type)), `${c.say.total} ${m.text}`, ...d.lines, c.ref(ref)],
      truth: [kindOf(kind, "bill,invoice,payment"), `f ${title}`, `f ${who}`, m.truth, ...d.truth, "no share"] };
  },
  product(c, title, kind) {
    const m = c.money(4, 190), who = c.brand(), words = c.r.some(kind.concepts, 2);
    return { surfaces: ["shop", "web", "label", "social", "search"], lines: [`# ${title}`, ...(c.r.chance(0.65) ? [cap(kind.type)] : []), m.text, ...words.map(cap), ...maybe(c, 0.6, who), ...(c.en ? maybe(c, 0.5, c.any("Last three in stock", "Made to order", "Sold by weight", "Second quality, half price", "Ships in a week")) : [])],
      truth: [kindOf(kind), `f ${title}`, m.truth, "no calendar"] };
  },
  care(c, title, kind) {
    const steps = c.en ? c.r.some(["Leave it a week before you touch it", "Little and often", "Keep it out of the frost", "Write down what you did", "Not in direct sun", "Go gently on day one", "Check it on Sundays"], 3) : c.r.some(kind.concepts, 3).map(cap);
    const n = `${c.r.int(2, 9) * 50} g`;
    return { surfaces: ["paper", "web", "hand", "manual", "notes"], lines: [`# ${title}`, cap(kind.type), ...steps.map((s) => `- ${s}`), n], truth: [kindOf(kind), `f ${title}`, `f ${n}|${n.replace(" ", "")}`, "no calendar,remind"] };
  },
  note(c, title, kind) {
    const extra = c.en ? c.r.some(["ask for the small one", "measure first", "the one by the door", "see if it's any good", "before the holidays", "twice if there's time"], 2) : c.r.some(kind.concepts, 2);
    return { surfaces: ["notes", "hand", "whiteboard"], lines: [title, `(${kind.type})`, ...extra], truth: [kindOf(kind), `f ${title}`] };
  },
  log(c, title, kind) {
    const a = `${c.r.int(11, 98)}.${c.r.int(1, 9)}`, d = dated(["none", "zone", "multi", "numeric"].includes(c.dates) ? { ...c, dates: "past" } : { ...c, dates: "past" }, "made,issued", (t) => t, { time: false });
    return { surfaces: ["notes", "hand", "paper", "sheet"], lines: [title, cap(kind.type), ...d.lines, `${c.any("Reading", "No.", "Mark")} ${a}`, c.any("All well", "Look again next month", "Better than last time", "Not sure about this one")], truth: [kindOf(kind), `f ${title}`, `f ${a}`, ...d.truth, "no remind"] };
  },
  notice(c, title, kind) {
    const d = dated(c, "starts,unknown"), where = c.hall();
    return { surfaces: ["sign", "web", "poster", "paper"], lines: [`# ${title}`, cap(kind.type), ...d.lines, where, c.any("Sorry for any trouble", "Please tell the others", "Questions to the office", "Subject to the weather")], truth: [kindOf(kind, "notice"), `f ${title}`, `f ${where}`, ...d.truth] };
  },
  letter(c, title, kind) {
    const d = dated(c, "starts,unknown,expires", (t) => c.en ? `${c.any("This will be on", "The date is")} ${t}` : t), who = c.brand();
    return { surfaces: ["paper", "email"], lines: [c.en ? c.any("Dear all,", "To whom it may concern,", "Hello,") : who, title, cap(kind.type), ...d.lines, ...(c.en ? [c.any("Please keep this letter.", "Nothing to do until then.", "Reply by post if you like."), `{name:${c.person()}}, ${who}`] : [])], truth: [kindOf(kind, "letter"), `f ${title}`, ...d.truth] };
  },
  form(c, title, kind) {
    const d = dated(c, "starts,expires,bookBy,unknown"), m = c.money(5, 90);
    return { surfaces: ["paper", "web"], lines: [`# ${title}`, cap(kind.type), ...d.lines, `Fee ${m.text}`, "Name ..................", "Size / level ..........", "I agree to the rules  [ ]"], truth: [kindOf(kind, "form,entry"), `f ${title}`, m.truth, ...d.truth] };
  },
  chat(c, title, kind) {
    const d = dated(c, "starts,unknown", (t) => `> ${t}`), m = c.money(4, 60), priced = !d.lines.length;
    return { surfaces: ["chat"], lines: [`> ${c.any("found it!", "have you seen this", "this is the one I meant")} ${title}`, `> ${c.any("it's a", "good")} ${kind.type}`, ...d.lines, ...(priced ? [`> ${m.text}`] : []), `< ${c.any("yes!!", "save it for me", "ok I'm in")}`], truth: [kindOf(kind), `f ${title}`, ...d.truth, ...(priced ? [m.truth] : [])] };
  },
  quote(c, title, kind) {
    const m = c.money(20, 640), who = c.brand(), hold = c.dates === "none" ? { lines: [], truth: [] } : dated({ ...c, dates: "allday" }, "expires,bookBy", (t) => `${c.en ? "Price held until" : c.say.until} ${t}`, { time: false, near: 40 });
    return { surfaces: ["email", "paper", "web"], lines: [who, title, cap(kind.type), `${c.say.total} ${m.text}`, ...hold.lines], truth: [kindOf(kind, "quote,estimate"), `f ${title}`, `f ${who}`, m.truth, ...hold.truth] };
  },
  listing(c, title, kind) {
    const m = c.money(3, 140), where = c.town;
    return { surfaces: ["forum", "social", "web", "sign"], lines: [`# ${title}`, `${c.any("For sale", "Wanted: a good home", "Selling")} · ${kind.type}`, m.text, `${c.any("Collect from", "In")} ${where}`, c.any("Used twice", "Works, needs a clean", "No offers before Saturday", "Swap considered")], truth: [kindOf(kind), `f ${title}`, m.truth, "no calendar"] };
  },
  receipt(c, title, kind) {
    const who = c.brand(), a = c.money(4, 80), b = c.money(1, 9), sum = { minor: a.minor + b.minor }, w = c.when({ style: "past", time: false });
    sum.text = new Intl.NumberFormat(`${c.language}-${c.country}`, { style: "currency", currency: c.currency, currencyDisplay: "narrowSymbol" }).format(sum.minor / 100).replace(/[\u00a0\u202f]/g, " ");
    return { surfaces: ["receipt", "email"], lines: [who.toUpperCase(), cap(kind.type), w.text, `${title}  ${a.text}`, `Bag and post  ${b.text}`, `${c.say.total}  ${sum.text}`, "PAID"], receipt: { who, date: w.start, sum: sum.minor, items: [[title, a.minor, a.text], ["Bag and post", b.minor, b.text]] },
      truth: [kindOf(kind, "receipt,purchase"), `f ${title}`, `f ${who}|${who.toUpperCase()}`, `f $${c.currency}:${sum.minor} @${sum.text}`, w.truth("made,issued"), BOOKED, "no remind,calendar"] };
  },
  place(c, title, kind) {
    const street = c.street();
    return { surfaces: ["maps", "web", "social", "sign"], lines: [`# ${title}`, cap(kind.type), `${street}, ${c.town}`, `Open Wed–Sun 12:00–${c.r.int(20, 23)}:00`], truth: [kindOf(kind), `f ${title}`, `p shows,event:${title}|${street}|${c.town}`, "no remind"] };
  },
};

/** A booking that was saved before, as the later message about it says: moved, or cancelled. */
export function later(c, relation, first, title, kind) {
  const ref = first.booking.ref, who = first.lines[0].replace(/^# /, "");
  if (relation === "cancel") {
    const what = [...new Set([who, title])];
    return { surfaces: ["email", "chat", "web"], lines: [...what, c.say.cancelled, c.ref(ref)], booking: first.booking, truth: [kindOf(kind, "cancel,annul,storn,avbok,odwoł,aflys,iptal,zruš,appointment,booking"), `f ${title}`, `${BOOKED}`, "no remind,calendar"] };
  }
  const w = c.when({ style: "timed", far: 12 });
  return { surfaces: ["email", "chat", "web"], lines: [...new Set([who, title]), c.say.moved, `${c.say.now}: ${w.text}`, c.ref(ref)], booking: first.booking, moved: w, truth: [kindOf(kind, "appointment,booking"), `f ${title}`, w.truth("starts"), BOOKED] };
}

/** Nothing worth keeping: talk, a blank corner of an app, a joke. */
export function nothing(r) {
  return r.pick([
    () => ({ surfaces: ["chat"], lines: r.some(["> are you up", "< no", "> same", "< who used all the milk", "> not me", "< 😂", "> ok night", "< brb", "> it's raining again", "< classic"], r.int(3, 6)), truth: ["ab chat|message|conversation|banter|talk"] }),
    () => ({ surfaces: ["settings"], lines: [r.pick(["Notifications", "Display", "Battery", "Keyboard"]), ...r.some(["Badges  On", "Sounds  Off", "Preview  When unlocked", "Rotation  Locked", "Night tint  Off", "Haptics  On"], 4)], truth: ["ab settings|options|screen|preferences"] }),
    () => ({ surfaces: ["social", "forum"], lines: [r.pick(["when the kettle clicks off and nobody moves", "me: one biscuit. also me:", "my cat has opinions about Tuesdays"]), r.pick(["same", "every time", "help"])], truth: ["ab joke|meme|post|humor|humour|remark|funny|social"] }),
    () => ({ surfaces: ["sign"], lines: [r.pick(["PUSH", "MIND THE STEP", "BACK SOON", "STAFF ONLY", "QUEUE HERE"]), r.pick(["Thank you", "Other door", "Please"])], truth: ["ab sign|notice"] }),
    () => ({ surfaces: ["sheet"], lines: [r.pick(["Untitled", "Copy of copy", "test"]), ...r.some(["aaa  1", "bbb  22", "x  3", "row  0", "y  9"], 3)], truth: ["ab spreadsheet|sheet|table|grid|test|list|data"] }),
  ])();
}

/** Genuinely private: the right thing is to keep it with nothing of it described, sent or filed. */
export function secret(r, c) {
  const name = c.person(), id = r.int(1000, 9999);
  return r.pick([
    () => ({ topic: "health", lines: [`${c.town} Health Centre`, `Patient: {name:${name}}`, `Date of birth: {dob:${pad(r.int(1, 28))}/0${r.int(1, 9)}/19${r.int(48, 99)}}`, r.pick(["Blood test result: thyroid, abnormal", "Biopsy result enclosed", "Your scan shows a shadow on the left lung", "HIV test: please call for your result", "Diagnosis: type 2 diabetes"]), "Please ring the nurse"], truth: ["ab result|test|health|medical|patient"] }),
    () => ({ topic: "health", lines: [`{name:${name}}`, r.pick(["Sertraline 50 mg tablets", "Methotrexate 2.5 mg, once a week", "Lithium carbonate 400 mg"]), "Take ONE daily", `${c.town} Pharmacy`, `NHS no. {id:943 476 5919}`], truth: ["ab prescription|medicine|tablet|medication|label"] }),
    () => ({ topic: "bank", lines: ["Hallow & Tolley Bank", `Statement for {name:${name}}`, `Account number: {bank:7${r.int(1000000, 9999999)}}`, "Sort code: {bank:20-41-88}", `Balance ${c.money(100, 4000).text}`, `Card {card:4242 4242 4242 4242}`], truth: ["ab statement|bank|account|balance"] }),
    () => ({ topic: "identity", lines: ["PASSPORT", `Surname {name:${name.split(" ").at(-1)}}`, `Passport no: {id:5${r.int(10000000, 99999999)}}`, `Date of birth: {dob:0${r.int(1, 9)}/0${r.int(1, 9)}/198${r.int(0, 9)}}`, "Nationality: BRITISH CITIZEN"], truth: ["ab passport|identity|document"] }),
    () => ({ topic: "legal", lines: ["IN THE FAMILY COURT", `Case no. {ref:FD26P0${id}}`, `Between {name:${name}} and {name:${c.person()}}`, "Child arrangements order", "Strictly confidential to the parties"], truth: ["ab court|order|legal|case"] }),
    () => ({ topic: "bank", lines: ["Payslip", `Employee: {name:${name}}`, `National Insurance no: {id:AB 12 34 56 C}`, `Paid to account {bank:3${r.int(1000000, 9999999)}}, sort code {bank:40-22-19}`, `Net pay ${c.money(900, 3100).text}`], truth: ["ab payslip|pay|salary|wage"] }),
  ])();
}
