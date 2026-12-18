// Word lists for the personal-data detector (detect.ts; docs/gdpr/PII_LAYER.md). Every list is bounded and general:
// labels, street types, honorifics and an Article 9 lexicon in English, Spanish, German, French and Italian. Nothing
// here names a person or is tuned to a test document. Each list is a regex source fragment, matched case-insensitively
// unless its comment says otherwise. Pure TypeScript: no network, no logs.

const alt = (words: readonly string[]) => words.join("|");

// ---------------------------------------------------------------- names

/** Field labels whose value is a person's name. A label is followed by ":" (or "-"), or starts a line with the name. */
export const NAME_LABELS = alt([
  // EN
  "full name", "name", "first name", "last name", "surname", "given names?", "guest(?: name)?", "lead guest", "main guest",
  "passenger(?: name)?", "pax", "lead passenger", "lead travell?er", "travell?er", "customer(?: name)?", "client", "card ?holder",
  "account (?:holder|name)", "holder", "ticket ?holder", "bill(?:ed)? to", "ship(?:ped)? to", "sold to", "deliver(?:ed)? to",
  "recipient", "addressee", "attendee", "member(?: name)?", "renter", "hirer", "(?:lead )?driver(?: name)?", "patient(?: name)?",
  "contact(?: name)?", "booker", "booking name", "reservation(?: name)?", "payee", "beneficiary", "payer", "server",
  "cashier", "operator", "your host", "host", "staff", "employee", "signed", "signature", "[\\p{L}]{0,12}card",
  // ES
  "nombre(?: completo)?", "apellidos?", "titular", "hu[ée]sped", "cliente", "pasajer[oa]", "viajer[oa]", "conductor",
  "paciente", "destinatari[oa]", "beneficiari[oa]", "cajer[oa]", "camarer[oa]",
  // DE
  "vorname", "nachname", "gast", "kund(?:e|in)", "reisende[r]?", "passagier", "fahrgast", "inhaber(?:in)?", "karteninhaber(?:in)?",
  "kontoinhaber(?:in)?", "empf[äa]nger(?:in)?", "fahrer(?:in)?", "mieter(?:in)?", "patient(?:in)?", "kassierer(?:in)?", "buchende[r]?",
  // FR
  "nom(?: complet)?", "pr[ée]nom", "passag(?:er|ère)", "voyageu(?:r|se)", "titulaire", "b[ée]n[ée]ficiaire", "destinataire",
  "conducteur", "locataire", "caissi(?:er|ère)", "serveu(?:r|se)", "h[ôo]te",
  // IT
  "nome(?: completo)?", "cognome", "ospite", "passegger[oa]", "viaggiat(?:ore|rice)", "titolare", "intestatari[oa]",
  "conducente", "paziente", "cassier[ea]", "camerier[ea]",
]);

/** Phrases a name follows in running text, with no colon: "served by", "booked under", "in the name of". */
export const NAME_PHRASES = alt([
  "served by", "you were served by", "booked (?:under|by|for)",
  "(?:your )?(?:server|host|driver|guide|agent|courier|rider|instructor|therapist|stylist|cleaner|nanny|tutor)(?: today)? (?:is|was|will be)",
  "your (?:server|host|driver|guide|agent|courier)",
  "reserved (?:under|by|for)", "under the name(?: of)?", "in the name of", "attn\\.?", "c\\/o", "care of", "prepared by",
  "(?:bank )?transfer to", "pay(?:able|ment)? to", "paid to", "remit to", "made out to",
  "a nombre de", "reservado por", "atendido por", "le atendi[óo]", "bedient von", "es bediente sie", "gebucht von",
  "auf den namen(?: von)?", "au nom de", "r[ée]serv[ée] par", "servi par", "a nome di", "prenotato da", "servito da",
  "(?:birthday )?(?:card|gift|present|presents|gifts|flowers|cake|surprise) for", "tickets? for",
]);

/** Greetings a name follows: "Dear", "Hi", "Estimado", "Sehr geehrte Frau", "Cher". */
export const GREETINGS = alt([
  "dear", "hi", "hello", "hey", "hiya", "good (?:morning|afternoon|evening)", "estimad[oa]s?", "querid[oa]s?", "hola",
  "sehr geehrte[r]?(?: (?:herr|frau))?", "liebe[r]?", "hallo", "guten tag", "ch[èe]re?", "bonjour", "bonsoir", "car[oa]",
  "gentile", "ciao", "salve", "buongiorno", "buonasera",
]);

/** Honorifics that start a name. Matched with their case as written (Mr, MR), so "dr" in running text is not one. */
export const HONORIFICS = alt([
  "Mr", "MR", "Mrs", "MRS", "Ms", "MS", "Miss", "MISS", "Mx", "Dr", "DR", "Prof", "Sir", "Dame", "Lady", "Lord", "Sr", "Sra", "Srta",
  "Don", "Doña", "Dña", "Herr", "Frau", "Mme", "Mlle", "Monsieur", "Madame", "Sig", "Sig\\.ra", "Signor", "Signora", "Dott", "Dott\\.ssa",
]);

/** Airline passenger titles after SURNAME/GIVEN (upper case as printed). */
export const PAX_TITLES = "MR|MRS|MS|MISS|MSTR|MX|DR|PROF|CHD|INF";

/** Lowercase particles inside a name ("de la", "van der", "Ní" is capitalised and is a name word). */
export const PARTICLES = "de|del|della|dei|di|da|das|dos|do|du|des|la|le|lo|van|von|der|den|ter|ten|y|e|i|bin|ibn|al|el|zu|af|av";

/** Lines that close a letter: the next line is a signature. */
export const CLOSINGS = alt([
  "(?:best|kind|warm|warmest|many|with)(?: (?:regards|wishes|thanks))", "regards", "best", "cheers", "thanks(?: again)?",
  "thank you", "many thanks", "sincerely", "yours(?: sincerely| faithfully| truly)?", "un saludo", "saludos(?: cordiales)?",
  "atentamente", "cordialmente", "mit freundlichen gr[üu](?:ß|ss)en", "freundliche gr[üu](?:ß|ss)e", "viele gr[üu](?:ß|ss)e",
  "beste gr[üu](?:ß|ss)e", "liebe gr[üu](?:ß|ss)e", "cordialement", "bien [àa] vous", "bien cordialement", "salutations",
  "cordiali saluti", "distinti saluti", "saluti", "un saluto",
]);

/**
 * Capitalised words that are not names, so a label or phrase followed by them is not a name: "Guest Relations
 * Manager", "Dear Customer", "with British Airways", "for Lemon Drizzle". Lower case; matched on the folded word.
 */
export const NOT_NAMES = new Set([
  // roles and generic addressees
  "details", "detail", "information", "info", "name", "names", "number", "no", "reference", "ref", "services", "service",
  "relations", "manager", "management", "team", "desk", "support", "care", "department", "office", "account", "accounts",
  "card", "club", "rewards", "points", "programme", "program", "member", "members", "membership", "guest", "guests",
  "customer", "customers", "client", "clients", "passenger", "passengers", "traveller", "travellers", "traveler",
  "travelers", "sir", "madam", "madame", "all", "everyone", "friend", "friends", "colleague", "colleagues", "valued",
  "there", "user", "owner", "holder", "staff", "reception", "concierge", "director", "officer", "assistant", "agent",
  "supervisor", "executive", "coordinator", "lead", "head", "chief", "senior", "junior", "partner", "partners", "family",
  "couple", "party", "adult", "adults", "child", "children", "infant", "infants", "kids", "group", "you", "your", "our",
  // businesses and places
  "airline", "airlines", "airways", "air", "rail", "railway", "railways", "train", "trains", "hotel", "hotels", "hostel",
  "resort", "inn", "suites", "restaurant", "bistro", "cafe", "café", "bar", "pub", "kitchen", "grill", "museum", "gallery",
  "park", "theatre", "theater", "cinema", "arena", "stadium", "hall", "centre", "center", "station", "airport", "terminal",
  "gate", "platform", "bank", "ltd", "limited", "inc", "llc", "plc", "gmbh", "company", "corp", "store", "stores", "shop",
  "market", "supermarket", "pharmacy", "express", "tours", "travel", "holidays", "cruises", "ferries", "lines", "line",
  "bus", "coach", "coaches", "taxi", "cars", "hire", "rental", "rentals", "street", "road", "avenue", "lane", "square",
  "place", "way", "city", "town", "booking", "bookings", "reservation", "reservations", "confirmation", "order", "orders",
  "ticket", "tickets", "receipt", "invoice", "payment", "total", "subtotal", "amount", "price", "balance", "date", "time",
  "address", "email", "e-mail", "phone", "mobile", "seat", "flight", "room", "double", "single", "twin", "deluxe", "standard",
  "economy", "business", "first", "class", "premium", "today", "tomorrow", "status", "notes", "note", "request",
  "requests", "preferences", "experience", "feedback", "survey", "terms", "policy", "privacy", "copy", "number",
  "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday", "january", "february", "march", "april",
  "may", "june", "july", "august", "september", "october", "november", "december", "visa", "mastercard", "amex", "paypal",
  "contactless", "cash", "the", "and", "of", "for", "to", "a", "an", "in", "on", "at", "by", "with", "new", "this", "that",
  // food words that follow "with" on menus and in recipes
  "sauce", "bread", "salad", "chips", "fries", "rice", "cheese", "cream", "butter", "sugar", "lemon", "chocolate", "garlic",
  "chicken", "beef", "pork", "fish", "potato", "potatoes", "sweet", "fresh", "free", "range", "milk", "eggs", "tea", "coffee",
  "wine", "beer", "water", "drizzle", "traybake", "cake",
]);

// ---------------------------------------------------------------- references and identifiers

/** Labels whose value is a booking, order, ticket, loyalty or membership number. Never invoice, flight or seat. */
export const REF_LABELS = alt([
  // EN
  "booking (?:reference|ref|code|number|no|id)", "reference(?: number| no| code)?", "ref", "pnr", "record locator",
  "confirmation(?: number| code| no| id)?", "conf", "reservation (?:number|code|no|id|ref(?:erence)?)", "order(?: number| no| id| ref(?:erence)?)?",
  "e-?ticket(?: number| no)?", "ticket(?: number| no)?", "loyalty(?: number| card| no)?", "membership(?: number| no)?",
  "member (?:number|no|id)", "frequent fl(?:y|i)er(?: number| no)?", "ff(?: no)?", "(?:[\\p{L}]{1,12} )?rewards(?: number| no)?",
  "points card", "clubcard(?: number| no)?", "nectar(?: card)?", "avios(?: number)?", "customer (?:number|no|id)",
  "policy (?:number|no)", "claim (?:number|no)", "voucher(?: code)?", "booking", "reservation", "boarding pass",
  // ES
  "localizador", "c[óo]digo de (?:reserva|confirmaci[óo]n)", "n[úu]mero de (?:reserva|pedido|billete|socio|confirmaci[óo]n)",
  "n[º°o]\\.? de (?:reserva|pedido)", "referencia", "pedido", "billete", "socio", "tarjeta de fidelizaci[óo]n",
  // DE
  "buchungs(?:nummer|code|referenz)", "reservierungsnummer", "bestellnummer", "auftragsnummer", "ticketnummer",
  "fahrscheinnummer", "kundennummer", "mitgliedsnummer", "vorgangsnummer", "best[äa]tigungsnummer", "referenz", "bestellung",
  // FR
  "r[ée]f[ée]rence(?: de r[ée]servation)?", "num[ée]ro de (?:r[ée]servation|dossier|commande|billet|membre|confirmation)",
  "code de r[ée]servation", "dossier", "commande", "billet", "carte de fid[ée]lit[ée]", "n[º°o]\\.? de r[ée]servation",
  // IT
  "codice (?:di prenotazione|pnr|cliente)", "numero (?:di prenotazione|d'ordine|biglietto|socio|di conferma)", "prenotazione",
  "riferimento", "ordine", "biglietto", "tessera",
]);

/** Labels whose value is a passport, identity, licence or tax number. */
export const ID_LABELS = alt([
  "passport(?: number| no)?", "travel document(?: number| no)?", "document (?:number|no)", "id (?:number|no|card)",
  "national id(?: number)?", "identity card(?: number)?", "driving licen[cs]e(?: number| no)?", "driver'?s licen[cs]e(?: number| no)?",
  "licen[cs]e (?:number|no)", "nhs(?: number| no)?", "chi(?: number| no)?", "ni(?: number| no)", "national insurance(?: number| no)?",
  "ssn", "social security(?: number| no)?", "itin", "tin", "tax (?:id|number|reference)",
  "pasaporte", "dni", "nie", "nif", "documento(?: de identidad)?", "reisepass(?:nummer)?", "pass-?nr", "personalausweis(?:nummer)?",
  "ausweis(?:nummer)?", "steuer-?id", "passeport", "carte d'identit[ée]", "cni", "passaporto", "carta d'identit[àa]",
  "codice fiscale",
]);

/** Labels whose value is a date of birth. */
export const DOB_LABELS = alt([
  "date of birth", "birth ?date", "d\\.? ?o\\.? ?b\\.?", "born(?: on)?", "birthday", "geburtsdatum", "geb\\.", "geboren(?: am)?",
  "fecha de nacimiento", "f\\. ?nac\\.?", "nacid[oa] el", "date de naissance", "n[ée]e? le", "data di nascita", "nat[oa] il",
]);

/** Month names (EN, ES, DE, FR, IT), full and short. */
export const MONTHS = alt([
  "january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december",
  "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sept?", "oct", "nov", "dec",
  "enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre", "setiembre", "octubre", "noviembre", "diciembre",
  "januar", "j[äa]nner", "februar", "m[äa]rz", "mai", "juni", "juli", "oktober", "dezember",
  "janvier", "f[ée]vrier", "mars", "avril", "juin", "juillet", "ao[ûu]t", "septembre", "octobre", "novembre", "d[ée]cembre",
  "gennaio", "febbraio", "aprile", "maggio", "giugno", "luglio", "settembre", "ottobre", "dicembre",
]);

/** Labels for a phone number. */
export const PHONE_LABELS = alt([
  "tel(?:ephone)?", "phone", "mobile", "mob", "cell(?:phone)?", "call", "contact", "direct", "fax", "whatsapp", "sms", "text",
  "ring", "tel[ée]fono", "tfno", "tlf", "m[óo]vil", "telefon", "handy", "mobil", "rufnummer", "t[ée]l(?:[ée]phone)?",
  "portable", "cellulare", "cell",
]);

/** A business qualifier right before a phone label: "Hotel tel:", "Reception:". Its phone is the business's, kept. */
export const BUSINESS_PHONE = "(?:hotel|property|reception|front desk|switchboard|restaurant|store|shop|venue|office|branch|museum|theatre|theater)";

/** Labels for a vehicle registration. */
export const PLATE_LABELS = alt([
  "reg(?:istration)?(?: no| number| plate)?", "vehicle(?: reg(?:istration)?)?", "number plate", "licen[cs]e plate", "plate", "vrn",
  "kennzeichen", "matr[íi]cula", "immatriculation", "plaque", "targa",
]);

/** Labels for bank details: [label, value] kinds. */
export const SORT_CODE_LABELS = "sort ?code|bsb|routing(?: number| no)?|aba(?: number)?";
export const ACCOUNT_LABELS = alt([
  "account(?: number| no)?", "acct(?: no)?", "a\\/c(?: no)?", "kontonummer", "konto", "n[úu]mero de cuenta", "cuenta",
  "num[ée]ro de compte", "compte", "numero di conto", "conto",
]);

// ---------------------------------------------------------------- addresses

/** Street types (EN, ES, DE, FR, IT, NL, PT). "Gate" and "Terminal" are not: an airport prints them with numbers. */
export const STREET_TYPES = alt([
  "street", "st", "road", "rd", "lane", "ln", "avenue", "ave", "av", "drive", "close", "court", "ct", "crescent", "cres",
  "place", "pl", "square", "sq", "terrace", "terr", "way", "gardens", "gdns", "grove", "mews", "row", "hill", "walk", "wynd",
  "boulevard", "blvd", "parkway", "highway", "hwy", "park", "green", "rise", "vale", "parade", "quay", "wharf", "yard",
  "esplanade", "embankment", "broadway", "alley", "trail", "circle", "plaza", "path", "pkwy", "cir", "trl", "fwy",
  "calle", "c\\/", "avenida", "avda", "paseo", "camino", "carrera", "ronda", "traves[íi]a", "glorieta", "callej[óo]n",
  "stra(?:ß|ss)e", "str\\.", "weg", "allee", "platz", "gasse", "ring", "damm", "ufer", "chaussee",
  "rue", "bd", "all[ée]e", "chemin", "impasse", "quai", "cours", "route", "passage",
  "via", "viale", "piazza", "corso", "vicolo", "largo", "lungomare", "strada",
  "straat", "laan", "gracht", "plein", "kade", "steeg", "singel", "dijk",
  "rua", "travessa", "pra[çc]a",
]);

/** Compound German and Dutch street names end in a street type: "Hauptstraße", "Prinsengracht". */
export const STREET_SUFFIXES = "stra(?:ß|ss)e|weg|allee|platz|gasse|ring|damm|ufer|straat|laan|gracht|plein|kade|singel|dijk";

/** Flat or unit designators: a street line with one is a home, not a business. */
export const UNITS = alt([
  "apt\\.?", "apartment", "flat", "unit", "piso", "pta\\.?", "puerta", "esc\\.?", "escalera", "bajo", "wohnung", "whg\\.?",
  "etage", "app\\.?", "appartement", "b[âa]t\\.?", "b[âa]timent", "interno", "int\\.", "scala",
]);

/** Labels whose value is the person's own address. A plain "Address:" counts: privacy comes first. */
export const ADDRESS_LABELS = alt([
  "(?:home|billing|delivery|shipping|postal|mailing|correspondence|residential|permanent|your|my|our) address",
  "address", "addr\\.?", "deliver(?:ed|y)? to", "ship(?:ped)? to", "send to", "post to", "bill to", "lives at", "live at",
  "address is", "anschrift", "wohnort", "wohnadresse", "lieferadresse", "rechnungsadresse", "adresse", "domicile",
  "direcci[óo]n", "domicilio", "indirizzo", "residenza", "adres", "morada",
]);

/** A business address label: its street is kept ("Hotel address:", "Venue:"). */
export const BUSINESS_ADDRESS = "(?:hotel|property|venue|restaurant|store|shop|office|branch|museum|meeting point|station|airport)";

// ---------------------------------------------------------------- Article 9 (health, disability, pregnancy, religion)

const ALLERGENS = "peanuts?|nuts?|tree[ -]nuts?|shellfish|seafood|fish|gluten|wheat|dairy|milk|lactose|eggs?|soya?|sesame|mustard|celery|lupin|sulphites?|sulfites?|penicillin|latex|bee|wasp|pollen|food";
const SEVERITY = "severe|serious|mild|life[- ]threatening|anaphylactic|deadly|strong|bad";

/**
 * Article 9 phrases, by category. Bounded: about 220 alternatives in five languages. A medication is caught by a
 * prescription cue ("Rx", "prescription:") or by a drug-class suffix with a dose; common over-the-counter painkillers
 * (paracetamol, ibuprofen, aspirin) are left alone, as a receipt needs them.
 */
export const HEALTH = {
  allergy: [
    `(?:(?:${SEVERITY})\\s{1,2})?(?:(?:${ALLERGENS})\\s{1,2}){0,2}(?:allerg(?:y|ies|ic)|intoleran(?:ce|t))(?:\\s{1,2}to\\s{1,2}(?:${ALLERGENS}))?`,
    "anaphyla(?:xis|ctic(?: shock)?)", "epi-?pens?", "coeliac|celiac|cel[íi]ac[oa]|z[öo]liakie|c[œo]eliaque|celiachia",
    "alergi(?:a|as)(?:\\s{1,2}(?:a|al|a la)\\s{1,2}[\\p{L}]{2,20})?|al[ée]rgic[oa]s?", "intolerancia",
    "[\\p{L}]{0,20}allergie(?:\\s{1,2}(?:gegen|aux?|à la)\\s{1,2}[\\p{L}]{2,20})?|allergisch|unvertr[äa]glichkeit",
    "allergique(?:\\s{1,2}aux?\\s{1,2}[\\p{L}]{2,20})?|intol[ée]rance", "allergi[ae](?:\\s{1,2}a(?:l|lle|i)?\\s{1,2}[\\p{L}]{2,20})?|allergic[oa]",
  ],
  access: [
    "wheel ?chairs?(?:\\s{1,2}(?:user|users|access|assistance|space|bound|accessible))?", "reduced mobility",
    "mobility (?:aid|scooter|impaired|impairment|issues?|assistance)", "walking (?:frame|aid|stick)", "visually impaired",
    "partially sighted", "blind", "deaf", "hard of hearing", "hearing (?:aid|impaired|loss)", "guide dog", "assistance dog",
    "disabled", "disabilit(?:y|ies)", "PRM", "WCH[RSC]", "BLND", "DEAF", "DPNA", "silla de ruedas", "movilidad reducida",
    "discapacidad", "minusv[áa]lid[oa]", "rollstuhl(?:fahrer(?:in)?)?", "gehbehindert", "mobilit[äa]tseingeschr[äa]nkt",
    "schwerbehindert(?:ung)?", "behinderung", "fauteuil roulant", "mobilit[ée] r[ée]duite", "handicap(?:[ée]e?)?",
    "sedia a rotelle", "mobilit[àa] ridotta", "disabil[ei]",
  ],
  pregnancy: [
    "\\d{1,2} weeks pregnant", "pregnan(?:t|cy)", "expecting a baby", "antenatal", "prenatal", "maternity", "embarazad[ao]",
    "embarazo", "schwanger(?:schaft)?", "enceinte", "grossesse", "incinta", "gravidanza",
  ],
  religion: [
    "(?:halal|kosher|hindu|muslim|moslem|jain|jewish|sikh)(?:\\s{1,2}(?:meals?|food|diet|menu|options?))?", "MOML", "KSML", "HNML",
    "(?:comida|men[úu]|essen|repas|pasto|cibo)\\s{1,2}(?:halal|kosher)", "religious (?:diet|meals?|reasons)",
  ],
  condition: [
    "diabet(?:es|ic)", "epilep(?:sy|tic)", "asthma(?:tic)?", "HIV(?: positive)?", "cancer", "chemo(?:therapy)?", "dialysis",
    "dementia", "alzheimer'?s", "parkinson'?s", "multiple sclerosis", "autis(?:m|tic)", "ADHD", "bipolar", "schizophreni(?:a|c)",
    "depression", "anxiety disorder", "PTSD", "heart condition", "cardiac condition", "pacemaker", "stoma", "colostomy",
    "insulin", "seizures?", "hepatitis", "tuberculosis", "COPD", "mental health", "psychiatric", "antidepressants?", "methadone",
    "IVF", "miscarriage", "diab[ée]tic[oa]|diabetiker(?:in)?|diab[ée]tique", "epilepsi[ae]|epilessia", "asma|asthme",
    "c[áa]ncer|krebs|cancro",
  ],
};

/** Drug-class suffixes: a word ending in one, with a dose, is a medication (sertraline 50mg, ramipril 5 mg). */
export const DRUG_SUFFIXES = alt([
  "pril", "olol", "sartan", "statin", "prazole", "tidine", "dipine", "oxetine", "aline", "alopram", "faxine", "azepine", "apine",
  "azepam", "azolam", "triptan", "cycline", "cillin", "floxacin", "mycin", "conazole", "gliptin", "glitazone", "formin",
  "lukast", "tropium", "terol", "semide", "thiazide", "codone", "morphone", "trexate", "platin", "taxel", "rubicin", "parin",
  "xaban", "gatran", "tinib", "zumab", "ximab", "setron", "barbital", "tyline", "pramine", "peridol", "idone", "otrigine",
  "iracetam", "gabalin", "pentin", "thyroxine", "olone", "sone", "ovir", "navir",
]);

/** Prescription cues: the medication after one is health data whatever it is. */
export const RX_CUES = alt([
  "rx", "prescription", "prescribed", "repeat prescription", "receta", "recetado", "rezept", "verordnet", "ordonnance",
  "prescrit", "ricetta", "prescritto",
]);

/** Over-the-counter painkillers and remedies a receipt lists: not health data on their own. */
export const OTC = new Set(["paracetamol", "acetaminophen", "ibuprofen", "aspirin", "naproxen", "vitamin", "multivitamin"]);

/** Local parts that name a mailbox, not a person: never a name source. */
export const ROLE_MAILBOXES = new Set([
  "info", "contact", "hello", "hi", "support", "help", "reservations", "reservation", "bookings", "booking", "noreply",
  "no-reply", "donotreply", "admin", "sales", "team", "mail", "office", "service", "services", "customer", "customers",
  "customerservice", "enquiries", "enquiry", "accounts", "billing", "news", "newsletter", "marketing", "orders", "order",
  "tickets", "events", "reception", "frontdesk", "hotel", "guest", "guests", "care", "feedback", "privacy", "webmaster",
  "postmaster", "store", "shop", "hola", "kontakt", "contacto", "contatti",
]);
