// The invented world the generators draw from, and how its facts are printed. Every person, company, place, reference,
// address, email, phone and card number is made up: reserved example domains, the Ofcom drama phone range, published
// payment-test card numbers and the unassigned airline code ZZ.

export const NOW = "2026-12-22T09:00:00Z";

export const PEOPLE = ["Robin Sample", "Pip Placeholder", "Ada Exemplar", "Max Fixture", "Jo Mockwell", "Sam Testerton", "Nia Dummyfield", "Kit Specimen", "Lou Stubbs-Example", "Ari Notreal"];
export const RETAILERS = ["Examplemart", "Sample Grocers", "Mockingbird Stores", "Fixture & Sons", "Placeholder Pantry", "Testfield Market", "The Dummy Deli", "Specimen Hardware"];
export const RESTAURANTS = ["The Sample Spoon", "Trattoria Esempio", "Café Fictif", "Mock Turtle Kitchen", "Placeholder Grill"];
export const AIRLINES = ["Placeholder Air", "Example Airways", "Fictional Wings"];
export const RAILS = ["Sample Rail", "Mockline Trains", "Example Express"];
export const HOTELS = ["Hotel Exemplar", "The Fixture Arms", "Mockingbird Lodge", "Pension Beispiel", "Hôtel Fictif", "Sample Bay Inn", "Casa Ejemplo"];
export const VENUES = ["Specimen Hall", "The Placeholder Playhouse", "Example Arena", "Mockford Gardens", "Fixture Street Cinema"];
export const SHOWS = ["The Imaginary Orchestra", "A Midsummer Test", "Quartet for No One", "The Dummy Variable Revue", "Night of a Thousand Stubs"];
export const CITIES = [
  { name: "Exampleton", zone: "Europe/London", code: "XEX" }, { name: "Testingen", zone: "Europe/Berlin", code: "XTG" },
  { name: "Port Sample", zone: "America/New_York", code: "XPS" }, { name: "Mockville", zone: "Europe/Paris", code: "XMV" },
  { name: "Villa Ejemplo", zone: "Europe/Madrid", code: "XVE" }, { name: "Fixturehama", zone: "Asia/Tokyo", code: "XFH" },
];
export const GROCERIES = [
  "Semi-skimmed milk", "Free range eggs", "Sourdough loaf", "Bananas", "Cheddar 400g", "Basmati rice", "Chopped tomatoes",
  "Olive oil 500ml", "Ground coffee", "Greek yoghurt", "Chicken thighs", "Red onions", "Baby spinach", "Penne pasta",
  "Orange juice", "Dish soap", "Kitchen roll", "Butter unsalted", "Apples x6", "Dark chocolate", "Tofu firm", "Lemons",
  "Plain flour", "Caster sugar", "Frozen peas", "Hummus", "Carrots 1kg", "Oat drink", "AA batteries", "Toothpaste",
];

export const testEmail = (name, r) => `${name.toLowerCase().replace(/[^a-z]+/g, ".").replace(/^\.|\.$/g, "")}@example.${r.pick(["com", "org", "net"])}`;
export const testPhone = (r) => `07700 900${String(r.int(0, 999)).padStart(3, "0")}`;
export const testCard = (r) => r.pick(["4242 4242 4242 4242", "4000 0000 0000 0002", "5555 5555 5555 4444", "4111 1111 1111 1111"]);
export const testRef = (r, n = 6) => `TEST-${Array.from({ length: n }, () => r.pick([..."ABCDEFGHJKMNPQRSTUVWXYZ23456789"])).join("")}`;
export const testAddress = (r, city) => `${r.int(1, 98)} ${r.pick(["Example Street", "Sample Road", "Fixture Lane", "Mock Avenue"])}, ${city}, ZZ${r.int(1, 9)} ${r.int(1, 9)}ZZ`;

// ---------------------------------------------------------------- money (integer minor units only)

export const CURRENCIES = {
  GBP: { symbol: "£", digits: 2, styles: ["before", "code"] },
  EUR: { symbol: "€", digits: 2, styles: ["comma", "before", "code"] },
  USD: { symbol: "$", digits: 2, styles: ["before", "code"] },
  CHF: { symbol: "CHF", digits: 2, styles: ["code"] },
  JPY: { symbol: "¥", digits: 0, styles: ["before", "code"] },
  SEK: { symbol: "kr", digits: 2, styles: ["comma", "code"] },
};

/** The canonical decimal string of an integer amount of minor units: "12.30", or "1230" for a zero-decimal currency. */
export function decimal(minor, currency) {
  const { digits } = CURRENCIES[currency];
  const sign = minor < 0 ? "-" : "";
  const s = String(Math.abs(minor)).padStart(digits + 1, "0");
  return digits ? `${sign}${s.slice(0, -digits)}.${s.slice(-digits)}` : `${sign}${s}`;
}

/** How a document prints an amount. */
export function money(minor, currency, style) {
  const c = CURRENCIES[currency], d = decimal(Math.abs(minor), currency), sign = minor < 0 ? "-" : "";
  if (style === "comma") return `${sign}${d.replace(".", ",")} ${c.symbol}`;
  if (style === "code") return `${sign}${currency} ${d}`;
  return `${sign}${c.symbol}${d}`;
}

// ---------------------------------------------------------------- dates

const MONTHS = {
  en: ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"],
  fr: ["janvier", "février", "mars", "avril", "mai", "juin", "juillet", "août", "septembre", "octobre", "novembre", "décembre"],
  de: ["Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember"],
  es: ["enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre"],
};
const WEEKDAYS = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"];

export const DATE_STYLES = ["iso", "en-long", "en-us-long", "en-short", "en-weekday", "gb-numeric", "us-numeric", "de-numeric", "fr-long", "de-long", "es-long"];
export const LOCALE_OF_DATE = { "us-numeric": "en_US", "en-us-long": "en_US", "gb-numeric": "en_GB", "de-numeric": "de_DE", "de-long": "de_DE", "fr-long": "fr_FR", "es-long": "es_ES" };

const pad = (n) => String(n).padStart(2, "0");
export const addDays = (iso, days) => new Date(Date.parse(`${iso}T00:00:00Z`) + days * 86_400_000).toISOString().slice(0, 10);
/** A date in 2027, so it is always after NOW. */
export const futureDate = (r, lo = 10, hi = 340) => addDays("2027-01-01", r.int(lo, hi));

export function printDate(iso, style) {
  const [y, m, d] = iso.split("-").map(Number);
  const weekday = WEEKDAYS[new Date(`${iso}T00:00:00Z`).getUTCDay()];
  switch (style) {
    case "iso": return iso;
    case "en-long": return `${d} ${MONTHS.en[m - 1]} ${y}`;
    case "en-us-long": return `${MONTHS.en[m - 1]} ${d}, ${y}`;
    case "en-short": return `${d} ${MONTHS.en[m - 1].slice(0, 3)} ${y}`;
    case "en-weekday": return `${weekday} ${d} ${MONTHS.en[m - 1]} ${y}`;
    case "gb-numeric": return `${pad(d)}/${pad(m)}/${y}`;
    case "us-numeric": return `${pad(m)}/${pad(d)}/${y}`;
    case "de-numeric": return `${pad(d)}.${pad(m)}.${y}`;
    case "fr-long": return `${d === 1 ? "1er" : d} ${MONTHS.fr[m - 1]} ${y}`;
    case "de-long": return `${d}. ${MONTHS.de[m - 1]} ${y}`;
    case "es-long": return `${d} de ${MONTHS.es[m - 1]} de ${y}`;
    default: throw new Error(`unknown date style ${style}`);
  }
}

export const clock = (r, lo = 6, hi = 22) => `${pad(r.int(lo, hi))}:${pad(r.pick([0, 5, 10, 15, 20, 30, 40, 45, 50]))}`;
export function printTime(hhmm, style) {
  const [h, m] = hhmm.split(":").map(Number);
  if (style === "12h") return `${h % 12 || 12}:${pad(m)} ${h < 12 ? "am" : "pm"}`;
  if (style === "h") return `${pad(h)}h${pad(m)}`;
  return hhmm;
}
export const minutesOf = (hhmm) => Number(hhmm.slice(0, 2)) * 60 + Number(hhmm.slice(3));
export const timeOf = (mins) => `${pad(Math.floor(mins / 60) % 24)}:${pad(mins % 60)}`;
