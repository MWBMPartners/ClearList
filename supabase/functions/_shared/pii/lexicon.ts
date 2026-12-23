// Word lists for the personal-data detector (detect.ts; docs/gdpr/PII_LAYER.md). Every list is bounded and general:
// labels, street types, honorifics and an Article 9 lexicon in English, Spanish, German, French and Italian. Nothing
// here names a person or is tuned to a test document. Each list is a regex source fragment, matched case-insensitively
// unless its comment says otherwise. Pure TypeScript: no network, no logs.

const alt = (words: readonly string[]) => words.join("|");

// ---------------------------------------------------------------- names

/** Field labels whose value is a person's name. A label is followed by ":" (or "-"), or starts a line with the name. */
export const NAME_LABELS = alt([
  // EN (a longer label before its prefix: "name on account" before "name")
  "name on (?:the )?(?:booking|account|card|reservation|ticket|order|file|policy|passport|licen[cs]e)",
  "name of (?:the )?(?:guest|passenger|traveller|account holder|patient|tenant|payee|recipient)",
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
  // NL
  "naam", "volledige naam", "voornaam", "achternaam", "klant", "reiziger", "passagier", "houder", "rekeninghouder",
  // CJK: お客様 (customer), 氏名 / お名前 (name), ご宿泊者名 (staying guest), 予約者 (booker), 受取人 (recipient)
  "氏名", "ご?氏名", "お名前", "名前", "お客様(?:名)?", "ご?宿泊者(?:名|様)?", "ご?予約者(?:名|様)?", "代表者(?:名)?", "受取人", "受取人名",
  // R-03. Finance and insurance (EN, DE): the person a loan, an application, a policy or a library card is for.
  "(?:co-?)?borrower", "(?:co-?)?applicant", "policy ?holder", "insured(?: person)?", "account owner", "debtor",
  "versicherte[r]?(?: person)?", "versicherungsnehmer(?:in)?", "antragsteller(?:in)?", "kreditnehmer(?:in)?",
  "darlehensnehmer(?:in)?", "mitglied",
  // PT: guest, passenger, recipient, insured, policyholder, patient ("utente"), buyer
  "h[óo]spede", "passageir[oa]", "destinat[áa]ri[oa]", "segurad[oa]", "tomador(?: do seguro)?", "utente", "comprador(?:a)?",
  "nome do (?:cliente|h[óo]spede|passageiro|titular)",
  // TR: name and surname, customer, recipient, passenger, guest
  "ad(?:[ıi])? soyad(?:[ıi])?", "ad soyad", "isim", "m[üu][şs]teri(?: ad[ıi])?", "al[ıi]c[ıi](?: ad[ıi])?", "yolcu(?: ad[ıi])?",
  "misafir", "konuk",
  // EL: customer, name, full name, surname, passenger, guest, recipient, holder, insured, patient
  "πελ[άα]της", "όνομα|ονομα", "ονοματεπ[ώω]νυμο", "επ[ώω]νυμο", "επιβ[άα]της", "φιλοξενο[υύ]μενος", "παραλ[ήη]πτης",
  "κ[άα]τοχος", "ασφαλισμ[έε]νος", "ασθεν[ήη]ς",
  // AR: the guest, guest name, the name, the customer, the passenger, passenger name
  "النزيل", "اسم النزيل", "الضيف", "اسم الضيف", "الاسم", "العميل", "اسم العميل", "المسافر", "اسم المسافر",
]);

/** Labels whose value is a person only after a colon (they are also everyday words): roles and relations, plural lists. */
export const NAME_LABELS_COLON = alt([
  "liable person", "parent(?: ?\\/ ?guardian)?", "guardian", "pupil", "student(?: name)?", "child(?:'s name)?", "landlord",
  "landlady", "tenant", "occupier", "owner(?: name)?", "employee(?: name)?", "next of kin", "emergency contact",
  "(?:your )?(?:courier|rider|guide|instructor|tutor|teacher|waiter|waitress|vet|dentist|doctor|nurse|therapist|stylist|cleaner|nanny|photographer)",
  "guests", "attendees", "travell?ers", "passengers", "names", "people", "members", "children", "party",
  "assur[ée](?:\\(e\\)|e)?", "propri[ée]taire", "[ée]l[èe]ve", "[ée]tudiant(?:e)?", "propietari[oa]", "inquilin[oa]",
  "alumn[oa]", "eigent[üu]mer(?:in)?", "vermieter(?:in)?", "sch[üu]ler(?:in)?", "proprietari[oa]", "studente", "alunn[oa]",
  "huurder", "verhuurder", "eigenaar", "leerling",
  // R-03: the other side of a sale or an event, and roles in PT, TR and EL that are also everyday words.
  "seller", "buyer", "vendor", "purchaser", "organi[sz]er", "organizador(?:a)?", "organisateur", "veranstalter(?:in)?",
  "aluno|aluna", "encarregado de educa[çc][ãa]o", "veli", "[öo][ğg]renci(?: ad[ıi])?", "teslimat", "teslim alan",
  "[çc]al[ıi][şs]an", "personel", "[üu]ye", "μαθητ[ήη]ς", "γονέας|γονεας", "κηδεμ[όο]νας",
]);

/** Labels after which a lower-case value is still a name ("first name: haruto"), when it is a whole field of name words. */
export const LOWER_NAME_LABELS = alt([
  "full name", "name", "first name", "last name", "surname", "given names?", "guest(?: name)?", "lead guest",
  "passenger(?: name)?", "lead passenger", "lead travell?er", "customer name", "client", "card ?holder", "account holder",
  "bill(?:ed)? to", "booked by", "booking name", "contact name", "member name", "patient name",
  "nombre(?: completo)?", "apellidos?", "nom(?: complet)?", "pr[ée]nom", "nome(?: completo)?", "cognome", "vorname",
  "nachname", "naam", "voornaam", "achternaam", "employee", "member", "student", "pupil", "tenant", "landlord", "owner",
  "traveller", "attendee", "patient", "guests", "passengers", "names",
]);

/** Lower-case words that fill a name field without being a name ("name: n/a", "customer: walk in"). */
export const NOT_LOWER_NAMES = new Set([
  "none", "unknown", "tbc", "tba", "same", "see", "below", "above", "yes", "no", "me", "myself", "self", "anonymous", "walk",
  "mr", "mrs", "ms", "miss", "mx", "dr", "sir", "madam", "test", "null", "undefined", "not", "provided", "given", "required",
]);

/** Words a person introduces themselves with. "my name is" names whoever follows; "I'm" only before "your host". */
export const INTRO_STRONG = "my name is|me llamo|mi nombre es|je m['’]appelle|ich hei(?:ß|ss)e|mein name ist|mi chiamo|mijn naam is";
export const INTRO_WEAK = "i['’]m|i am|this is|it['’]s|je suis|ich bin|sono|soy|ik ben";
/** The role after a weak introduction: "I'm Ana, your host". */
export const INTRO_ROLES = "host|driver|guide|courier|landlord|landlady|agent|instructor|tutor|teacher|vet|doctor|nurse|contact|manager|cleaner|nanny|server|waiter|waitress|chef|photographer|owner|neighbour|neighbor|rider|captain|concierge";

/** Animals: a name label's value followed by one of these is a pet ("Patient: Biscuit (dog, 3y)"). */
export const SPECIES = "cat|dog|kitten|puppy|rabbit|hamster|guinea pig|horse|pony|parrot|bird|ferret|tortoise|feline|canine|chat|chien|chienne|perro|perra|gato|gata|hund|katze|kater|gatto|gatta|cane|kat";

/** Phrases a name follows in running text, with no colon: "served by", "booked under", "in the name of". */
export const NAME_PHRASES = alt([
  "served by", "you were served by", "booked (?:under|by|for)", "seen by", "treated by", "examined by", "signed by",
  "received (?:with thanks )?from", "accompanied by", "on behalf of",
  "(?:your |the )?(?:server|host|driver|guide|agent|courier|rider|instructor|therapist|stylist|cleaner|nanny|tutor|seller|buyer|vendor|organi[sz]er|landlord|landlady|contact)(?: today)? (?:is|was|will be)",
  "your (?:server|host|driver|guide|agent|courier)",
  "reserved (?:under|by|for)", "under the name(?: of)?", "in the name of", "attn\\.?", "c\\/o", "care of", "prepared by",
  "(?:bank )?transfer to", "pay(?:able|ment)? to", "paid to", "remit to", "made out to",
  "a nombre de", "reservado por", "atendido por", "le atendi[óo]", "bedient von", "es bediente sie", "gebucht von",
  "auf den namen(?: von)?", "au nom de", "r[ée]serv[ée] par", "servi par", "a nome di", "prenotato da", "servito da",
  "(?:birthday )?(?:card|gift|present|presents|gifts|flowers|cake|surprise) for", "tickets? for",
]);

/** What a business writes to its customer before "with" and its own name: "Thank you for dining with …", "Your order with
 *  …". Never "your booking with" or "your appointment with": those name a host, a hairdresser or a doctor as often. */
export const WITH_BUSINESS = alt([
  "(?:thanks|thank you|thankyou)(?: very much| so much)? for (?:booking|ordering|shopping|dining|eating|staying|flying|travell?ing|sailing|riding|banking|renting|registering|signing up|your (?:order|purchase|booking|reservation|stay|custom))",
  "your (?:order|purchase|account|policy|subscription|membership|contract|plan)",
  "gracias por (?:reservar|comprar|viajar|volar)", "(?:tu|su) (?:pedido|compra|cuenta|p[óo]liza)",
  "(?:vielen dank|danke) f[üu]r (?:ihre|deine) (?:bestellung|buchung|reservierung)", "(?:ihre|deine) bestellung",
  "merci d['’]avoir (?:r[ée]serv[ée]|command[ée]|voyag[ée])", "votre commande", "grazie per aver (?:prenotato|ordinato|viaggiato)", "il (?:tuo|suo) ordine",
]);

/** Greetings a name follows: "Dear", "Hi", "Estimado", "Sehr geehrte Frau", "Cher". */
export const GREETINGS = alt([
  "dear", "hi", "hello", "hey", "hiya", "good (?:morning|afternoon|evening)", "estimad[oa]s?", "querid[oa]s?", "hola",
  "sehr geehrte[r]?(?: (?:herr|frau))?", "liebe[r]?", "hallo", "guten tag", "ch[èe]re?", "bonjour", "bonsoir", "car[oa]",
  "gentile", "ciao", "salve", "buongiorno", "buonasera",
  // R-03: PT, TR, EL, AR
  "ol[áa]", "prezad[oa]s?", "exm[oa]\\.?(?: sr[a]?\\.?)?", "bom dia", "boa tarde", "boa noite",
  "merhaba", "say[ıi]n", "sevgili", "de[ğg]erli", "selam",
  "αγαπητ[έεήη]", "γει[άα] σας", "γει[άα] σου", "καλημ[έε]ρα", "καλησπ[έε]ρα",
  "مرحبا", "عزيزي", "عزيزتي",
]);

/**
 * Known names (a member's display name) that are also ordinary words or brands. Such a name is placeholdered only in a
 * person context (`detect.ts` `knownNames`: after a name label, a greeting or "with / from / for / ask / remind / call /
 * text / ring", before a capitalised surname, or alone on a line), so "Rose wine" and "Bill total" are read as they are.
 * Every other known name is found wherever it is capitalised. Bounded (about 60), lower case, matched on the folded word;
 * a word under four letters is never a known-name part, and a month name is also in NOT_NAMES.
 */
export const COMMON_WORD_NAMES = new Set([
  "mark", "rose", "olive", "may", "will", "grace", "amber", "jack", "bill", "art", "summer", "apple", "april", "june",
  "august", "joy", "hope", "faith", "ivy", "hazel", "holly", "daisy", "lily", "violet", "pearl", "ruby", "jade", "sky",
  "dawn", "penny", "sandy", "autumn", "crystal", "honey", "iris", "robin", "wren", "page", "grant", "drew", "rich",
  "frank", "dean", "miles", "mason", "river", "ginger", "basil", "sage", "chip", "bob", "pat", "rob", "sue", "mint",
  "cherry", "peach", "berry", "bell", "rowan", "willow", "pepper", "lark", "storm", "rusty", "chance", "major", "guy",
]);

/**
 * Well-known places (R-03). An e-mail address can spell one ("r.lisbon@…"), and a member's surname can be one ("Paris",
 * "London"): such a word is then a name only in a person context, as `COMMON_WORD_NAMES` is, so a trip called "Lisbon
 * long weekend" stays readable. Bounded (about 140), lower case, folded (no accents).
 */
export const PLACE_WORDS = new Set([
  "london", "paris", "berlin", "munich", "munchen", "hamburg", "frankfurt", "cologne", "koln", "vienna", "wien", "zurich",
  "geneva", "basel", "bern", "rome", "roma", "milan", "milano", "venice", "florence", "naples", "turin", "madrid",
  "barcelona", "seville", "valencia", "malaga", "bilbao", "lisbon", "lisboa", "porto", "faro", "dublin", "cork", "galway",
  "edinburgh", "glasgow", "manchester", "liverpool", "leeds", "bristol", "cardiff", "belfast", "oxford", "cambridge",
  "york", "bath", "brighton", "amsterdam", "rotterdam", "brussels", "bruges", "antwerp", "prague", "budapest", "warsaw",
  "krakow", "athens", "thessaloniki", "istanbul", "ankara", "izmir", "copenhagen", "stockholm", "oslo", "helsinki",
  "reykjavik", "tallinn", "riga", "vilnius", "moscow", "kyiv", "bucharest", "sofia", "belgrade", "zagreb", "split",
  "dubrovnik", "ljubljana", "valletta", "nicosia", "marseille", "lyon", "nice", "bordeaux", "toulouse", "dubai",
  "doha", "cairo", "marrakech", "tokyo", "kyoto", "osaka", "seoul", "beijing", "shanghai", "singapore", "bangkok",
  "sydney", "melbourne", "auckland", "toronto", "montreal", "vancouver", "boston", "chicago", "miami", "seattle",
  "denver", "austin", "dallas", "houston", "phoenix", "orlando", "england", "scotland", "wales", "ireland", "france",
  "germany", "spain", "portugal", "italy", "greece", "turkey", "sweden", "norway", "denmark", "finland", "canada",
  "mexico", "brazil", "india", "china", "japan", "australia", "america",
]);

/** Honorifics that start a name. Matched with their case as written (Mr, MR), so "dr" in running text is not one. */
export const HONORIFICS = alt([
  "Mr", "MR", "Mrs", "MRS", "Ms", "MS", "Miss", "MISS", "Mx", "Dr", "DR", "Prof", "Sir", "Dame", "Lady", "Lord", "Sr", "Sra", "Srta",
  "Don", "Doña", "Dña", "Herr", "Frau", "Mme", "Mlle", "Monsieur", "Madame", "Sig", "Sig\\.ra", "Signor", "Signora", "Dott", "Dott\\.ssa",
]);

/** Airline passenger titles after SURNAME/GIVEN (upper case as printed). */
export const PAX_TITLES = "MR|MRS|MS|MISS|MSTR|MX|DR|PROF|CHD|INF";

/** Lowercase particles inside a name ("de la", "van der", "ap", "ní"; "Ní" capitalised is a name word). */
export const PARTICLES = "de|del|della|dei|di|da|das|dos|do|du|des|la|le|lo|van|von|der|den|ter|ten|y|e|i|bin|binti|bint|ibn|al|el|zu|af|av|ap|ab|ferch|verch|n[íi]|nic|mac|bat|ben";
/** Particles joined to the next word by a hyphen: "al-Rashid", "el-Amin", "bin-Laden". */
export const HYPHEN_PARTICLES = "al|el|ad|an|as|ash|at|az|bin|ibn|abu|abd|ul|ud";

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
  // more businesses, services and things that follow "with", "by" or "to"
  "adventures", "clinic", "veterinary", "vets", "surgery", "dental", "kiosk", "pay", "parcel", "parcels", "studio",
  "studios", "tuition", "photography", "photographie", "sarl", "sas", "bv", "nv", "ag", "srl", "spa", "co", "gym",
  "council", "university", "college", "school", "academy", "insurance", "assurance", "energy", "motors", "agency",
  "solutions", "consulting", "logistics", "couriers", "delivery", "deliveries", "self", "hospital", "pharmacie", "farmacia",
  // family words: "Mum's birthday" names nobody
  "mum", "mom", "dad", "mother", "father", "brother", "sister", "grandma", "grandpa", "granny", "nan", "nana", "gran",
  "uncle", "aunt", "auntie", "wife", "husband", "son", "daughter", "baby", "boss", "teacher", "neighbour", "neighbor",
  // R-03: the label of an id or a contact detail printed after a name on the same line ("Employee: Ana Ruiz SIN 528 …"):
  // the name ends there, so the label stays and its value is found.
  "sin", "nif", "nie", "dni", "ssn", "tfn", "dob", "nhs", "tel", "iban", "bic", "ahv", "avs", "afm", "amka", "pps", "ppsn",
  "bsn", "mrn", "imei", "vin", "pnr", "vat", "abn", "tin", "itin", "uid", "cpf", "medicare", "personnummer", "kimlik",
  "aadhaar", "id", "check-in", "check-out", "checkin", "checkout", "arrival", "departure",
  // R-03: more business words (DE, PT, ES, FR, IT, TR, EL), folded as the lists are read (no accents)
  "mart", "universitat", "hochschule", "universidad", "universidade", "universite", "universita", "klinik", "klinikum",
  "krankenhaus", "apotheke", "praxis", "clinica", "hopital", "ospedale", "eczane", "eczanesi", "hastane", "hastanesi",
  "universitesi", "ξενοδοχειο", "φαρμακειο", "κλινικη", "νοσοκομειο",
]);

/**
 * Words that end a business's name: a name followed by one is the business's, not a person's ("Thomas Cook Travel",
 * "Wild Wales Adventures", "Apple Pay", "Cardiff Airport Terminal"). Not surnames that are also places ("Hall", "Park").
 */
export const BUSINESS_WORDS = new Set([
  "ltd", "limited", "inc", "llc", "plc", "gmbh", "sarl", "sas", "bv", "nv", "ag", "srl", "spa", "co", "company", "corp",
  "travel", "tours", "adventures", "holidays", "cruises", "ferries", "airways", "airlines", "airline", "railway", "railways",
  "rail", "hotel", "hotels", "hostel", "resort", "suites", "restaurant", "bistro", "cafe", "café", "pub", "kitchen", "grill",
  "museum", "gallery", "theatre", "theater", "cinema", "arena", "stadium", "centre", "center", "station", "airport",
  "terminal", "store", "stores", "shop", "supermarket", "pharmacy", "express", "taxi", "taxis", "hire", "rental", "rentals",
  "pay", "kiosk", "clinic", "veterinary", "vets", "surgery", "dental", "studio", "studios", "photography", "photographie",
  "tuition", "services", "service", "solutions", "consulting", "logistics", "parcel", "parcels", "couriers", "delivery",
  "energy", "council", "university", "college", "school", "academy", "insurance", "assurance", "motors", "garage", "salon",
  "bakery", "books", "gym", "fitness", "agency", "associates", "foundation", "church", "cathedral", "hospital", "medical",
  "estates", "lettings", "properties", "bank", "group",
  // R-03: a shop's word, and the same kinds of business in DE, PT, ES, FR, IT, TR and EL (folded: no accents)
  "mart", "market", "brokers", "universitat", "hochschule", "universidad", "universidade", "universite", "universita",
  "klinik", "klinikum", "krankenhaus", "apotheke", "praxis", "clinica", "farmacia", "pharmacie", "hopital", "ospedale",
  "eczane", "eczanesi", "hastane", "hastanesi", "universitesi", "ξενοδοχειο", "φαρμακειο", "κλινικη", "νοσοκομειο",
]);

/** Car makes and models: "Your driver was Toyota Prius" names a car. Not makes that are common surnames (Ford, Morgan). */
export const VEHICLES = new Set([
  "toyota", "honda", "nissan", "hyundai", "kia", "skoda", "volkswagen", "vw", "renault", "peugeot", "citroen", "fiat",
  "vauxhall", "opel", "dacia", "mazda", "subaru", "mitsubishi", "tesla", "bmw", "audi", "mercedes", "volvo", "suzuki", "lexus",
  "prius", "corolla", "yaris", "octavia", "golf", "polo", "passat", "qashqai",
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
  "item (?:number|no|id)", "tracking(?: number| no| id| code)?", "parcel(?: number| no| id| ref(?:erence)?)?",
  "shipment(?: number| no| id)?", "consignment(?: number| no)?",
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
  // NL, CJK (予約番号: booking number, 確認番号: confirmation number, 注文番号: order number)
  "boekingsnummer", "reserveringsnummer", "bestelnummer", "ご?予約番号", "予約コード", "確認番号", "受付番号", "注文番号",
  // R-03. PT (reservation number), TR (order, booking, PNR), DE (a parcel's number), EL (booking code), AR (booking
  // number, confirmation number, booking code)
  "n[úu]mero da reserva", "reserva", "sipari[şs](?: no| numaras[ıi])?", "rezervasyon(?: no| kodu| numaras[ıi])?",
  "sendungs(?:nummer|-?nr\\.?)", "paketnummer", "κωδικ[όο]ς κρ[άα]τησης", "αρ\\.? κρ[άα]τησης", "κρ[άα]τηση",
  "رقم الحجز", "رقم التأكيد", "رمز الحجز",
]);

/** Labels that name one booking, in the other languages of REF_LABELS (Smart Inbox reconcile.ts, which links a later notice by
 *  them). Never a customer's, a member's or a policy's number: those are the same on every booking a person makes. */
export const BOOKING_REF_LABELS = alt([
  "localizador", "c[óo]digo de (?:reserva|confirmaci[óo]n)", "n[úu]mero de (?:reserva|pedido|billete|confirmaci[óo]n)", "n[º°o]\\.? de (?:reserva|pedido)", "referencia",
  "buchungs(?:nummer|code|referenz)", "reservierungsnummer", "bestellnummer", "auftragsnummer", "ticketnummer", "vorgangsnummer", "best[äa]tigungsnummer", "referenz",
  "r[ée]f[ée]rence(?: de (?:la |votre )?r[ée]servation)?", "num[ée]ro de (?:r[ée]servation|dossier|commande|billet|confirmation)", "code de r[ée]servation", "n[º°o]\\.? de r[ée]servation",
  "codice (?:di )?(?:prenotazione|pnr)", "numero (?:di prenotazione|d'ordine|biglietto|di conferma)", "riferimento",
  "boekingsnummer", "reserveringsnummer", "bestelnummer", "ご?予約番号", "予約コード", "確認番号", "受付番号", "注文番号",
  "n[úu]mero da reserva", "sipari[şs] (?:no|numaras[ıi])", "rezervasyon (?:no|kodu|numaras[ıi])", "κωδικ[όο]ς κρ[άα]τησης", "αρ\\.? κρ[άα]τησης",
  "رقم الحجز", "رقم التأكيد", "رمز الحجز",
]);

/** Labels whose value a merchant issued (an order, item, parcel or tracking number): a long number after one is the
 *  merchant's, kept for the model ("Order # 204-7731850-6620913"); a short code with letters is still a reference. */
export const MERCHANT_LABEL = "order|item|parcel|tracking|shipment|consignment|package|pedido|bestellung|bestellnummer|auftragsnummer|commande|ordine|bestelnummer|注文番号|sipari[şs]";
/** A merchant's word earlier on a "ref" label's line: "your parcel from ASOS (ref 3320 8841 77)". */
export const MERCHANT_CONTEXT = "order|item|parcel|package|shipment|consignment|tracking|delivery|dispatch(?:ed)?|courier";

/** Labels whose value is a passport, identity, licence or tax number. */
export const ID_LABELS = alt([
  "passport(?: number| no)?", "travel document(?: number| no)?", "document (?:number|no)", "id (?:number|no|card)",
  "national id(?: number)?", "identity card(?: number)?", "driving licen[cs]e(?: number| no)?", "driver'?s licen[cs]e(?: number| no)?",
  "licen[cs]e (?:number|no)", "nhs(?: number| no)?", "chi(?: number| no)?", "ni(?: number| no)", "national insurance(?: number| no)?",
  "ssn", "social security(?: number| no)?", "itin", "tin", "tax (?:id|number|reference)",
  "pasaporte", "dni", "nie", "nif", "documento(?: de identidad)?", "reisepass(?:nummer)?", "pass-?nr", "personalausweis(?:nummer)?",
  "ausweis(?:nummer)?", "steuer-?id", "passeport", "carte d'identit[ée]", "cni", "passaporto", "carta d'identit[àa]",
  "codice fiscale",
  // more national and institutional numbers: Irish PPS, Dutch BSN, French INSEE / NIR, student, patient and hospital
  "ppsn?(?: no| number)?", "personal public service(?: number| no)?", "bsn", "burgerservicenummer", "sofi-?nummer",
  "insee", "nir", "n[º°o]\\.? (?:insee|de s[ée]curit[ée] sociale)", "num[ée]ro de s[ée]curit[ée] sociale", "s[ée]curit[ée] sociale",
  "student (?:id|no|number|card)", "matric(?:ulation)?(?: number| no)?", "enrol?ment (?:number|no)",
  "(?:hospital|patient|medical record|case|clinic)(?: ?\\/ ?(?:hospital|patient))? (?:no|number|id|ref)", "mrn",
  "pass (?:no|number)", "dl(?: no| number)", "driver'?s? licen[cs]e", "licen[cs]e", "patente(?: di guida)?",
  "permis(?: de conduire)?", "f[üu]hrerschein(?:nummer)?", "permiso de conducir", "carn[ée] de conducir", "rijbewijs(?:nummer)?",
  "paspoort(?:nummer)?", "identiteitsbewijs", "identiteitskaart", "id(?: checked| verified| seen| scanned)?",
  "device id", "mac(?: address)?",
  // R-03. Social insurance and tax numbers: Canadian SIN, Australian TFN and Medicare, German Steuer-ID, Swiss AHV,
  // Nordic personal numbers, Greek AFM and AMKA, Turkish TC Kimlik, Indian Aadhaar and PAN (the short ones as printed
  // in capitals: ID_LABELS_CASED).
  "social insurance(?: number| no)?", "num[ée]ro d['’]assurance sociale", "tax file(?: number| no)?",
  "medicare(?: number| no| card(?: number| no)?)?", "(?:steuerliche )?identifikationsnummer", "steuer-?identifikationsnummer",
  "steuer-?nr\\.?", "steuernummer", "ahv-?nr\\.?", "ahv-?(?:number|no)", "avs-?nr\\.?", "sozialversicherungsnummer",
  "versichertennummer", "sv-?nummer", "personnummer", "personnr", "f[øo]dselsnummer", "henkil[öo]tunnus",
  "personal identity number", "t\\.?c\\.? kimlik(?: no| numaras[ıi])?", "kimlik no", "vergi no", "aadhaar(?: no| number)?",
  "pan (?:no|number|card)", "pesel",
  // Employee, staff, student and library numbers; a card's own number (a payment card is the card rule's)
  "employee (?:no|number|id|nr)", "staff (?:no|number|id)", "personnel (?:no|number)", "payroll (?:no|number|id)",
  "personalnummer", "personal-?nr\\.?", "sicil(?: no| numaras[ıi])?", "registry (?:no|number)",
  "matrikel(?:nummer|-?nr\\.?)?", "student(?:en)?ausweis", "library card(?: no| number)?", "(?:borrower|reader) (?:no|number|id)",
  "card(?: no| number)?",
  // A prescription's number ("Rx# 7705829")
  "rx", "prescription (?:no|number)",
]);

/** Short id labels that are also words in some language ("sin" is Spanish for "without"): matched only in capitals,
 *  as a form prints them. */
export const ID_LABELS_CASED = alt([
  "SIN", "S\\.I\\.N\\.", "NAS", "TFN", "AHV", "AVS", "ΑΦΜ", "Α\\.Φ\\.Μ\\.", "ΑΜΚΑ", "Α\\.Μ\\.Κ\\.Α\\.", "PESEL", "NISS", "NSS",
  "IdNr", "PAN",
]);

/** Labels whose value is a device's own number (an IMEI is Luhn-valid, so these outrank the card rule). */
export const DEVICE_LABELS = alt(["imei(?: ?\\d)?", "meid", "serial(?: no| number)?", "s\\/n"]);

/** Labels before a vehicle identification number: the VIN is found by its shape when its check digit fails. */
export const VIN_LABELS = alt(["vin", "chassis(?: no| number)?", "ch[âa]ssis", "fahrgestell(?:nummer|-?nr\\.?)?", "telaio", "bastidor"]);

/** A company's legal form: a tax number printed right after one is the company's, not a person's (R-03). */
export const LEGAL_FORMS = alt([
  "ltd", "limited", "plc", "llc", "llp", "inc", "corp", "gmbh", "ag", "kg", "ohg", "ug", "e\\.k", "sa", "s\\.a", "sl", "s\\.l",
  "slu", "srl", "s\\.r\\.l", "spa", "s\\.p\\.a", "sas", "sarl", "eurl", "bv", "b\\.v", "nv", "n\\.v", "lda", "ld[aª]",
  "unipessoal", "oy", "oyj", "ab", "as", "a\\/s", "aps", "kft", "zrt", "a\\.?ş", "şti", "ε\\.?π\\.?ε", "α\\.?ε", "ο\\.?ε", "ike",
]);
/** Tax-number labels a business prints beside its name. */
export const BUSINESS_TAX_LABELS = alt([
  "nif", "nipc", "cif", "vat(?: no| number| reg(?:istration)?(?: no)?| id)?", "tva", "p\\.? ?iva", "partita iva",
  "ust-?id(?:nr)?\\.?", "uid", "steuer-?nr\\.?", "abn", "gst(?: no)?", "hst(?: no)?", "ein", "tin", "α\\.?φ\\.?μ\\.?",
  "vergi no", "vkn", "nip", "org\\.? ?nr", "kvk",
]);

/** Labels whose value is an entry code: a gate, door, lockbox or key safe (its digits open someone's home). */
export const ACCESS_CODE = "gate|door|front door|entry|entrance|access|key ?safe|lock ?box|key ?box|alarm|building|intercom|buzzer|garage|padlock";

/**
 * Labels whose value is a secret (R-03): a Wi-Fi or account password, a passcode, a PIN, a one-time code. The value is a
 * `SECRET` placeholder and is never restored: no reply field needs one (every schema and prompt says so).
 */
export const SECRET_LABELS = alt([
  "wi-?fi(?: (?:password|pass|key|code|pw))?", "wlan(?:-?(?:passwort|schl[üu]ssel|key|password))?", "wireless (?:password|key)",
  "network (?:password|key)", "wpa2?(?:[ -](?:key|psk))?", "(?:account |login )?password", "passwort", "kennwort", "passcode",
  "pass ?word", "pwd", "contrase[ñn]a", "clave(?: wi-?fi)?", "mot de passe", "mdp", "wachtwoord", "[şs]ifre", "senha",
  "κωδικ[όο]ς(?: wi-?fi| πρ[όο]σβασης)?", "pin(?: code| number| no)?", "one-?time (?:code|password|passcode)", "otp",
  "verification code", "security code", "2fa code",
]);
/** Of SECRET_LABELS, those whose value is a number (a PIN, a code): digit groups are its value. */
export const SECRET_NUMERIC = "pin|passcode|code|otp";

/** A sole trader's own words on an invoice: the name on that line is a person's ("From: Ana Ruiz, maths tutoring (sole
 *  trader)"). */
export const SOLE_TRADER = alt(["sole trader", "self-?employed", "freelancer?", "aut[óo]nom[oa]", "einzelunternehmer(?:in)?",
  "auto-?entrepreneur", "micro-?entrepreneur", "ditta individuale", "trabalhador independente", "zzp(?:-?er)?"]);

/** Labels for a personal website or social account: the value after one is the person's. */
export const WEBSITE_LABELS = "portfolio|website|web ?site|site|homepage|home page|blog|my site|personal site|linktree|contact";
export const SOCIAL_LABELS = "ig|insta(?:gram)?|twitter|tiktok|snap(?:chat)?|telegram|threads|bluesky|bsky|mastodon|facebook|fb|linkedin|youtube|twitch|discord|github|handle|username|user ?name";

/** Words that make a wallet-shaped string a wallet when its checksum can't be read cheaply (base58). */
export const CRYPTO_CUES = "btc|bitcoin|eth|ether|ethereum|wallet|crypto|usdt|usdc|sats|lightning|ltc|litecoin|deposit|address";

/** What an identity document calls itself, printed on a line of its own (`identity.ts`). */
export const IDENTITY_TITLES = alt([
  "(?:provisional |full )?driving licen[cs]e", "driver['’]?s?['’]? licen[cs]e", "learner(?:['’]?s)? (?:permit|licen[cs]e)", "(?:national |photo )?identity card", "identification card",
  "(?:national )?id card", "(?:permanent )?residen(?:ce|t) (?:permit|card)", "passport(?: card)?", "trwydded yrru", "cead[úu]nas tiom[áa]na", "cead[úu]nas",
  "permiso de condu(?:cir|cci[óo]n)", "licencia de condu(?:cir|cci[óo]n)", "carn[ée] de conducir", "documento (?:nacional )?de identi(?:dad|dade)", "c[ée]dula de (?:identidad|ciudadan[íi]a)",
  "tarjeta de identidad(?: de extranjero)?", "permiso de residencia", "pasaporte", "permis de conduire", "carte (?:nationale )?d['’]identit[ée]", "titre de s[ée]jour", "passeport",
  "f[üu]hrerschein", "f(?:ü|u|ue)hrerausweis", "fahrausweis", "citizen card", "personalausweis", "identit[äa]tskarte", "aufenthaltstitel", "reisepass", "patente di guida", "carta d(?:i |['’])identit[àa]", "permesso di soggiorno", "passaporto",
  "rijbewijs", "identiteitskaart", "verblijfs(?:titel|document|vergunning)", "paspoort", "carta de condu[çc][ãa]o", "cart[ãa]o de cidad[ãa]o", "bilhete de identidade", "carteira (?:nacional de habilita[çc][ãa]o|de identidade)",
  "t[íi]tulo de resid[êe]ncia", "passaporte", "s[üu]r[üu]c[üu] belgesi", "k[iİ]ml[iİ]k kart[ıiI]", "pasaport", "[άα]δεια οδ[ήη]γησης", "δ[ίι]πλωμα οδ[ήη]γησης", "(?:δελτ[ίι]ο|αστυνομικ[ήη]) ταυτ[όο]τητας?", "διαβατ[ήη]ριο",
  "رخصة (?:ال)?قيادة", "بطاقة (?:ال)?هوية", "جواز (?:ال)?سفر", "運転免許証", "在留カード", "個人番号カード", "身分証明書", "k[öo]rkort", "k[øo]rekort", "f[øo]rerkort", "id-kort", "nationellt id-kort", "pr?awo jazdy", "dow[óo]d osobisty", "ajokortti", "henkil[öo]kortti",
]);

/** The labels an identity document prints over or beside its fields. Those that stay readable are here too: they say what
 *  the page is, and where the field before them ends. */
export const IDENTITY_LABELS = {
  name: alt(["sur ?names?", "family names?", "last names?", "(?:given|first|other|full) names?", "forenames?", "names?", "noms?", "pr[ée]noms?", "nach ?name", "vor ?namen?", "familienname", "geburtsname", "cognome", "nome", "nomi", "apellidos?", "nombres?", "naam", "voor ?na(?:am|men)", "achternaam",
    "apelidos?", "nome\(s\) pr[óo]prios?", "soyad[ıi]?", "ad[ıi]", "επ[ώω]νυμο", "όνομα|ονομα", "cyfenw", "enwau?", "sloinne", "r[ée]amhainm", "efternamn", "f[öo]rnamn", "etternavn", "fornavn", "efternavn", "nazwisko", "imi(?:ę|e|ona)", "氏名", "holder(?:['’]s name)?"]),
  birth: alt(["date of birth", "birth ?date", "born", "d\.?o\.?b\.?", "geburts(?:datum|tag)", "date de naiss(?:ance|\.)", "n[ée](?:\(e\)|e)? le", "data di nascita", "(?:place and date|date and place) of birth", "luogo e data di nascita", "fecha de nac(?:imiento|\.)", "geboortedatum", "data de nascimento", "do[ğg]um tarihi", "ημερομην[ίι]α γ[έε]ννησης",
    "dyddiad geni", "d[áa]ta breithe", "f[öo]delse(?:datum|tid)", "f[øo]dselsdato", "data urodzenia", "生年月日"]),
  birthplace: alt(["place of birth", "birth ?place", "geburtsort", "lieu de naiss(?:ance|\.)", "luogo di nascita", "(?:place and date|date and place) of birth", "luogo e data di nascita", "lugar de nac(?:imiento|\.)", "geboorteplaats", "local de nascimento", "naturalidade", "do[ğg]um yeri", "τ[όο]πος γ[έε]ννησης", "man geni", "[áa]it bhreithe", "f[öo]delseort", "f[øo]dested", "miejsce urodzenia"]),
  number: alt(["(?:passport|document|card|identity|licen[cs]e|personal|national|support|id|dl)(?: card)? (?:no|nr|number|num)\.?", "passeport n[°º]", "n[°º]?\.? (?:du |de )?(?:passeport|document|carte|permis)", "num[ée]ro (?:du |de )?(?:passeport|document|carte|permis)", "(?:pass|ausweis|dokument|karten|f[üu]hrerschein)-?(?:nr\.?|nummer)",
    "(?:national |rijks)?regist(?:er|re)(?: (?:no|nr|number)|nr)\\.?", "kaart ?nummer", "(?:n[º°]|numero|n[úu]mero) (?:de |do )?documento", "numero (?:documento|carta|passaporto)", "documento n\.?", "(?:n[úu]m\.?|n[úu]mero) (?:de )?(?:soporte|documento|pasaporte)", "dni", "nie", "idesp", "document ?nummer", "paspoortnummer", "bsn", "persoonsnummer", "n[.º°]? ?(?:do )?documento", "nif", "t\.?c\.? kimlik no", "seri no", "αριθμ[όο]ς", "personnummer", "fødselsnummer", "cpr", "pesel", "numer", "第"]),
  address: alt(["(?:home |permanent |residential )?address", "residence", "anschrift", "wohnort", "adresse", "domicile", "residenza", "indirizzo(?: di residenza)?", "domicilio", "adres", "woonplaats", "morada", "cyfeiriad", "seoladh", "adress", "διε[ύυ]θυνση", "住所"]),
  nationality: alt(["nationality", "citizenship", "staatsangeh[öo]rigkeit", "nationalit[ée]", "cittadinanza", "nacionalidad", "nationaliteit", "nacionalidade", "uyru[ğg]u", "υπηκο[όο]τητα", "cenedligrwydd", "n[áa]isi[úu]ntacht", "nationalitet", "obywatelstwo", "国籍"]),
  issue: alt(["(?:date of )?issue(?:d(?: on| by)?)?(?: date)?", "issuing", "ausstellungsdatum", "ausgestellt am", "date de d[ée]liv(?:rance|r\.)", "d[ée]livr[ée]e? (?:le|par)", "(?:data di )?(?:rilascio|emissione)", "(?:fecha de )?(?:expedici[óo]n|emisi[óo]n)", "(?:datum van )?afgifte", "data de emiss[ãa]o", "verili[şs] tarihi", "utf[äa]rdad", "data wydania", "交付"]),
  expiry: alt(["(?:date of )?exp(?:iry|iration|ires)?\.?(?: date)?", "valid (?:until|thru|to)", "(?:licen[cs]e )?expiry", "g[üu]ltig bis", "date d['’]expir(?:ation|\.)", "expire le", "(?:data di )?scadenza", "validez", "v[áa]lido hasta", "(?:fecha de )?caducidad", "geldig tot", "(?:data de )?validade", "v[áa]lido at[ée]", "son ge[çc]erlilik(?: tarihi)?", "ge[çc]erlilik", "giltigt? (?:till|t\.o\.m\.)", "gyldig til", "termin wa[żz]no[śs]ci", "有効期限"]),
  other: alt(["sex", "sexe", "sexo", "sesso", "geschlecht", "geslacht", "gender", "cinsiyeti?", "rhyw", "height", "gr[öo](?:ß|ss)e", "taille", "statura", "estatura", "altura", "lengte", "eye ?s?(?: colou?r)?", "augenfarbe", "type", "typ", "code", "country code", "authority", "beh[öo]rde", "autorit[ée]", "autorit[àa]", "autoridad", "autoriteit", "class(?:es)?", "licen[cs]e type", "signature(?: of (?:holder|bearer))?", "unterschrift", "firma", "handtekening"]),
} as const;

/** Countries as identity documents print them, beside `PLACE_WORDS`: never the holder's name. */
export const COUNTRY_WORDS = new Set(["united", "kingdom", "uk", "gb", "great", "britain", "northern", "deutschland", "osterreich", "schweiz", "suisse", "svizzera", "francaise", "france", "italia", "italiana", "espana", "nederland", "nederlanden", "belgie",
  "belgique", "polska", "sverige", "danmark", "norge", "suomi", "turkiye", "eire", "usa", "states", "of", "and", "the", "der", "de", "zealand", "new"]);

/** Labels whose value is a date of birth. */
export const DOB_LABELS = alt([
  "date of birth", "birth ?date", "d\\.? ?o\\.? ?b\\.?", "born(?: on)?", "birthday", "geburtsdatum", "geb\\.", "geboren(?: am)?",
  "fecha de nacimiento", "f\\. ?nac\\.?", "nacid[oa] el", "date de naissance", "n[ée]e? le", "data di nascita", "nat[oa] il",
  // R-03: PT, TR, EL, SV, DA/NO
  "data de nascimento", "nascid[oa] (?:em|a)", "do[ğg]um tarihi", "ημερομην[ίι]α γ[έε]ννησης", "f[öo]delsedatum", "f[øo]dselsdato",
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
  "portable", "cellulare", "cell", "telefoon", "mobiel", "電話(?:番号)?", "お電話", "携帯(?:電話)?", "連絡先",
  // R-03: PT, TR, EL, AR
  "telem[óo]vel", "telefone", "cep(?: telefonu)?", "gsm", "τηλ(?:[έε]φωνο)?", "κινητ[όο]", "الهاتف", "هاتف", "الجوال", "جوال",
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
  "(?:customer |utility |energy |water |gas )?account(?: number| no| ref(?:erence)?)?", "acct(?: no)?", "acc\\.?", "a\\/c(?: no)?",
  "kontonummer", "konto", "n[úu]mero de cuenta", "cuenta", "num[ée]ro de compte", "compte", "numero di conto", "conto",
  "rekeningnummer", "klantnummer", "meter point(?: \\(mpan\\))?", "mpan", "mprn", "meter (?:number|no|serial)",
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
  "rua", "travessa", "pra[çc]a", "estrada", "alameda", "carrer", "rambla", "pasaje",
  // Welsh, Irish, Scots, more English
  "ffordd", "stryd", "heol", "l[ôo]n", "rhodfa", "cilgant", "teras", "clos", "sr[áa]id", "b[óo]thar", "ascaill", "brae",
  "vennel", "approach", "chase", "croft", "mount", "circus",
  // R-03: Scottish Gaelic, Greek (in Latin and Greek script), Turkish, Polish
  "rathad", "odos", "οδ[όο]ς", "λεωφ[όο]ρος", "sokak", "soka[ğg][ıi]", "sok\\.", "caddesi", "cadde", "cad\\.", "bulvar[ıi]", "bulvar",
  "ulica", "ul\\.",
]);

/** Street types that come before the street's name ("Calle Mayor", "Via Roma 12", "Stryd y Castell", "rue des Lilas"),
 *  so names after them belong to the street. An English type ("Lane", "Green") ends its name: "Green Fields Festival"
 *  is not a street. "via" only with its number after ("Via Roma 12"), as "£68.85 via PayPal" is a payment. */
export const FIRST_TYPES = alt([
  "calle", "c\\/", "avenida", "avda", "av", "paseo", "camino", "carrera", "ronda", "traves[íi]a", "glorieta", "callej[óo]n",
  "carrer", "rambla", "pasaje", "plaza", "rua", "travessa", "pra[çc]a", "estrada", "alameda", "largo", "viale", "piazza",
  "corso", "vicolo", "lungomare", "strada", "rue", "bd", "boulevard", "blvd", "avenue", "all[ée]e", "chemin", "impasse",
  "quai", "cours", "route", "passage", "place", "ffordd", "stryd", "heol", "l[ôo]n", "rhodfa", "cilgant", "teras", "clos",
  "sr[áa]id", "b[óo]thar", "ascaill", "rathad", "odos", "οδ[όο]ς", "λεωφ[όο]ρος", "ulica", "ul\\.",
]);

/** Compound German and Dutch street names end in a street type: "Hauptstraße", "Prinsengracht". */
export const STREET_SUFFIXES = "stra(?:ß|ss)e|weg|allee|platz|gasse|ring|damm|ufer|straat|laan|gracht|plein|kade|singel|dijk|gatan|vägen|gränd|gade|vej|veien|vegen";

/** Flat or unit designators: a street line with one is a home, not a business. */
export const UNITS = alt([
  "apt\\.?", "apartment", "flat", "unit", "piso", "pta\\.?", "puerta", "esc\\.?", "escalera", "bajo", "wohnung", "whg\\.?",
  "etage", "app\\.?", "appartement", "b[âa]t\\.?", "b[âa]timent", "interno", "int\\.", "scala", "fflat", "árasán",
  // R-03: Turkish (flat), Greek (flat), Portuguese (flat)
  "daire", "διαμ[έε]ρισμα", "apartamento", "fra[çc][ãa]o",
]);

/** Labels whose value is the person's own address. A plain "Address:" counts: privacy comes first. */
export const ADDRESS_LABELS = alt([
  "(?:home|billing|delivery|shipping|postal|mailing|correspondence|residential|permanent|your|my|our) address",
  "address", "addr\\.?", "deliver(?:ed|y)? to", "ship(?:ped)? to", "send to", "post to", "bill to", "lives at", "live at",
  "address is", "anschrift", "wohnort", "wohnadresse", "lieferadresse", "rechnungsadresse", "adresse", "domicile",
  "direcci[óo]n", "domicilio", "indirizzo", "residenza", "adres", "morada", "home(?=[ \\t]{0,2}[:：])",
  // R-03: PT, TR, EL, AR, SV
  "endere[çc]o", "teslimat adresi", "ev adresi", "adresi", "διε[ύυ]θυνση", "العنوان", "عنوان", "adress", "bostadsadress",
  // CJK: 住所 (address), お届け先 / 届け先 / 送付先 / 配送先 (deliver to)
  "ご?住所", "お届け先", "届け先", "送付先", "配送先", "お住まい",
]);

/** A postcode's label. Alone on its line, the code under it is a person's, not a letterhead's. */
export const POSTCODE_LABELS = "post ?code|zip(?: ?code)?|eircode|c[óo]digo postal|code postal|postleitzahl|plz|codice postale";

/** A business address label: its street is kept ("Hotel address:", "Venue:"). */
export const BUSINESS_ADDRESS = "(?:hotel|venue|restaurant|store|shop|office|branch|museum|meeting point|station|airport|location|clinic|pharmacy)";

/**
 * Words right before an unlabelled street that say it is a place someone visits, not a home: "meeting point 1 Castle
 * Street", "museum at 1 Cathedral Road", "Dinner at 34 Elm Road", "the flat is at Rua das Flores 88" (a rental). Not
 * after "my", "our", "home" or a person's possessive (lexicon BUSINESS_LEAD_NOT).
 */
export const BUSINESS_LEAD = alt([
  "meeting point", "meeting place", "venue", "museum", "gallery", "restaurant", "h[ôo]tel", "hostel", "hostal", "auberge",
  "albergo", "b&b", "guest ?house", "the (?:flat|apartment|house|property|villa|cottage|cabin|room|studio|rental|place)",
  "branch", "office", "clinic", "surgery", "practice", "theatre", "theater", "cinema", "church", "cathedral", "stadium",
  "arena", "shop", "store", "bar", "pub", "caf[ée]", "dinner", "lunch", "breakfast", "brunch", "drinks", "concert", "gig",
  "show", "class", "tour (?:starts|leaves|departs)", "exhibition", "market",
  // R-03: a shop's collection point ("Pick up by Jan 9 at 12 Market Street"; "pick up Ana at …" is not one)
  "(?:pick ?up|collect(?:ion)?)(?: (?:by|before|until) [\\p{L}\\p{N} ]{1,16}?| (?:point|location|desk|counter))",
]);
export const BUSINESS_LEAD_NOT = "my|our|his|her|their|home|mum['’]?s|mom['’]?s|dad['’]?s|nan['’]?s|gran['’]?s|friend['’]?s|parents['’]?";

/** Places a postcode or street on the same line belongs to, not a home: "Cardiff Airport, Rhoose, CF62 3BD". */
export const VENUE_WORDS = new Set([
  "airport", "station", "terminal", "hotel", "hostel", "hospital", "university", "college", "museum", "stadium", "arena",
  "theatre", "theater", "cinema", "gallery", "cathedral", "church", "campus", "centre", "center", "marina", "castle",
]);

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
    "(?:type [12] )?diabet(?:es|ic)", "epilep(?:sy|tic)", "asthma(?:tic)?", "HIV(?: positive)?", "cancer", "chemo(?:therapy)?", "dialysis",
    "dementia", "alzheimer'?s", "parkinson'?s", "multiple sclerosis", "autis(?:m|tic)", "ADHD", "bipolar", "schizophreni(?:a|c)",
    "depression", "anxiety disorder", "PTSD", "heart condition", "cardiac condition", "pacemaker", "stoma", "colostomy",
    "insulin", "seizures?", "hepatitis", "tuberculosis", "COPD", "mental health", "psychiatric", "antidepressants?", "methadone",
    "IVF", "miscarriage", "diab[ée]tic[oa]|diabetiker(?:in)?|diab[ée]tique", "epilepsi[ae]|epilessia", "asma|asthme",
    "c[áa]ncer|krebs|cancro",
    // R-02: conditions a record, a booking note or a form names
    "sickle[ -]cell(?: (?:trait|disease|an(?:a)?emia))?", "thalass(?:a)?emia", "ha?emophilia", "cystic fibrosis", "crohn['’]?s",
    "(?:ulcerative )?colitis", "lupus", "(?:rheumatoid |psoriatic )?arthritis", "fibromyalgia", "endometriosis", "PCOS",
    "migraines?", "glaucoma", "macular degeneration", "(?:chronic )?kidney disease", "liver disease", "cirrhosis",
    "heart (?:failure|disease|attack)", "angina", "hypertension", "high blood pressure", "eating disorder", "anorexia",
    "bulimia", "OCD", "dyslexi[ac]", "dyspraxia", "down['’]?s syndrome", "cerebral palsy", "spina bifida", "tourette['’]?s",
    "slipped dis[ck]", "herniated dis[ck]", "sciatica", "(?:chronic|lower) back pain", "learning disabilit(?:y|ies)",
    "sichelzell(?:an[äa]mie|krankheit)", "dr[ée]panocytose", "drepanocitosi", "anemia falciforme",
  ],
  // R-02: named medicines whose name alone says a person takes them (prescription-only, unambiguous words). Common
  // over-the-counter ones (paracetamol, ibuprofen, omeprazole, cetirizine) are not here: a receipt prints them.
  medication: [
    "warfarin", "coumadin", "metformin", "insulin(?: (?:pump|pen|injections?))?", "levothyroxine", "methotrexate", "tamoxifen",
    "letrozole", "anastrozole", "clopidogrel", "apixaban", "rivaroxaban", "dabigatran", "edoxaban", "heparin", "enoxaparin",
    "digoxin", "amiodarone", "prednisolone", "prednisone", "hydroxychloroquine", "sertraline", "fluoxetine", "citalopram",
    "escitalopram", "mirtazapine", "venlafaxine", "duloxetine", "amitriptyline", "nortriptyline", "quetiapine", "olanzapine",
    "risperidone", "aripiprazole", "clozapine", "lithium carbonate", "lamotrigine", "levetiracetam", "sodium valproate",
    "carbamazepine", "phenytoin", "gabapentin", "pregabalin", "tramadol", "morphine", "oxycodone", "buprenorphine",
    "naloxone", "salbutamol", "ventolin", "symbicort", "seretide", "montelukast", "atorvastatin", "simvastatin", "ramipril",
    "lisinopril", "amlodipine", "bisoprolol", "furosemide", "antiretrovirals?", "truvada", "HRT", "sildenafil",
    // R-03: ADHD medicines (stimulants and the rest), by generic and brand name
    "methylphenidate", "concerta", "ritalin", "medikinet", "equasym", "elvanse", "vyvanse", "lisdexamfetamine",
    "dexamfetamine", "dextroamphetamine", "adderall", "atomoxetine", "strattera", "guanfacine", "intuniv",
    "(?:on|takes?|taking) (?:blood thinners|anticoagulants|steroids|chemo)",
  ],
  // R-02: devices and needs that say someone has a condition
  need: [
    "latex[ -]free", "nitrile (?:gloves )?only", "inhaler", "CPAP(?: machine)?", "oxygen (?:tank|cylinder|concentrator)",
    "catheter", "insulin pump", "glucose monitor", "hearing aids?", "prosthe(?:sis|tic)", "colostomy bag", "feeding tube",
  ],
};

/** Body parts and states for "my back is bad", "a bad knee", "her hip is sore": a cheap, bounded rule for the most common
 *  free-text health complaint. Anything else in free text ("I've been unwell") is residue (PII_LAYER.md, "Limits"). */
export const BODY_PARTS = "back|knee|knees|hip|hips|shoulder|neck|ankle|wrist|elbow|leg|foot|feet|spine|heart|chest|lungs?";
export const BODY_STATES = "bad|injured|broken|sore|hurt|hurting|weak|dodgy|playing up|fractured|sprained|damaged|painful|in pain";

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
/** Prescription cues that also mean "recipe" (SV, NL, DA, NO, PT, TR, EL): the word after one is a medication only with a
 *  dose after it ("Recept: Ritalin 10 mg"; "Recept: pannenkoeken" is a recipe). */
export const RX_CUES_DOSED = alt(["recept", "resept", "receita", "re[çc]ete", "συνταγ[ήη]"]);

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
