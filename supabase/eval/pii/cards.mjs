// How much of an identity document stays readable, and whether pages that only look a little like one are left alone
// (docs/gdpr/PII_LAYER.md, "Identity documents"). It makes up licences, identity cards and passports in several countries'
// layouts, prints each as a phone's reader gives it (row by row, field numbers apart from their values, two fields on a
// line, one character misread, the title lost), and reads the pages with the detector the server uses.
//
//   node supabase/eval/pii/cards.mjs                     the first set of layouts
//   node supabase/eval/pii/cards.mjs --set second        other countries and other ways a reader gives them, for proving a fix
//   node supabase/eval/pii/cards.mjs --set third         and others again
//   node supabase/eval/pii/cards.mjs --seed 7 --each 3   other values; more of each
//   node supabase/eval/pii/cards.mjs --detector <path>   another copy of detect.ts (the one before a fix)
//   node supabase/eval/pii/cards.mjs --misses 20         some of what stayed readable, and some of what was masked wrongly
//
// Every value is made up here. No model, no network, nothing real.
import { pathToFileURL } from "node:url";
import { resolve } from "node:path";

const arg = (name, or) => { const i = process.argv.indexOf(`--${name}`); return i < 0 ? or : process.argv[i + 1]; };
const set = arg("set", "first"), second = set === "second", third = set === "third", each = Number(arg("each", 6)), misses = Number(arg("misses", 0));
const seed = Number(arg("seed", second ? 6_151 : third ? 40_427 : 97));
const here = new URL("../../functions/_shared/pii/detect.ts", import.meta.url);
const { detect } = await import(arg("detector", null) ? pathToFileURL(resolve(arg("detector"))).href : here.href);

let state = seed >>> 0;
const random = () => { state = (state + 0x6d2b79f5) >>> 0; let t = state; t = Math.imul(t ^ (t >>> 15), t | 1); t ^= t + Math.imul(t ^ (t >>> 7), t | 61); return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
const int = (a, b) => a + Math.floor(random() * (b - a + 1));
const pick = (list) => list[int(0, list.length - 1)];
const from = (set, n) => Array.from({ length: n }, () => pick([...set])).join("");
const N = "0123456789", A = "ABCDEFGHJKLMNPRSTVWXYZ", pad = (n) => String(n).padStart(2, "0");
const MON = ["JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC"];

// ---------------------------------------------------------------- made-up people and layouts

/** A person and their card. Private values are wrapped in «kind|value», so a page knows what must be hidden. */
const v = (kind, value) => `«${kind}|${value}»`;
function person([first, last, places, streets]) {
  const y = int(1948, 2004), m = int(1, 12), d = int(1, 28), issued = int(2017, 2025), im = int(1, 12), id = int(1, 28);
  const dmy = (sep, yy = y, mm = m, dd = d) => [pad(dd), pad(mm), yy].join(sep);
  return {
    last: pick(last), first: pick(first), place: pick(places), street: pick(streets), y, m, d,
    birth: (sep) => dmy(sep), issue: (sep) => dmy(sep, issued, im, id), expiry: (sep) => dmy(sep, issued + 10, im, Math.max(1, id - 1)),
    text: (sep = " ") => [pad(d), MON[m - 1], y].join(sep), issueText: [pad(id), MON[im - 1], issued].join(" "), expiryText: [pad(id), MON[im - 1], issued + 10].join(" "),
  };
}
const UP = (s) => s.toUpperCase();
/** Each layout: rows of fields. A field is [its number or label, its value]; a string is printed as it is. */
const FIRST = {
  "licence, UK": () => {
    const p = person([["Una Maeve", "Desmond", "Priya"], ["Corrigan", "Okonjo", "Featherstone"], ["UNITED KINGDOM", "LEEDS", "KENYA"], ["14 MILL ROW, THORNMERE, TH3 9QP", "FLAT 2, 80 COPPERBEECH ROAD, WEXCOMBE, WX1 4AB"]]);
    const no = `${UP(p.last).slice(0, 5).padEnd(5, "9")}${String(p.y)[2]}${pad(p.m)}${pad(p.d)}${String(p.y)[3]}${from(A, 2)}${int(2, 9)}${from(A, 2)}`;
    return ["DRIVING LICENCE", ["1.", v("name", UP(p.last))], ["2.", v("name", `${pick(["MR", "MS", "MRS"])} ${UP(p.first)}`)], ["3.", `${v("birth date", p.birth("."))} ${v("birth place", p.place)}`],
      [["4a.", p.issue(".")], ["4c.", "DVLA"]], ["4b.", p.expiry(".")], ["5.", v("number", no) + ` ${int(10, 60)}`], ["7.", ""], ["8.", v("address", p.street)], ["9.", "AM/B/B1/f/k/l/n/p/q"]];
  },
  "licence, Germany": () => {
    const p = person([["Halvard", "Anneliese", "Jonas"], ["Lindqvist", "Brückenau", "Ostermeier"], ["Köln", "Passau", "Bad Tölz"], [""]]);
    return ["BUNDESREPUBLIK DEUTSCHLAND", "FÜHRERSCHEIN", ["1.", v("name", p.last)], ["2.", v("name", p.first)], ["3.", `${v("birth date", p.birth("."))} ${v("birth place", p.place)}`],
      [["4a.", p.issue(".")], ["4b.", p.expiry(".")]], ["4c.", "Stadt Köln"], ["5.", v("number", from(A, 1) + from(N, 3) + from(A, 1) + from(N, 2) + from(A, 3) + int(1, 9))], ["7.", ""], ["9.", "AM/B/L"]];
  },
  "licence, France": () => {
    const p = person([["Ottavia", "Maëlle Jeanne", "Bastien"], ["Marchetti", "Delorme", "Castagnier"], ["RENNES", "LYON 3E", "AJACCIO"], [""]]);
    return ["PERMIS DE CONDUIRE", "RÉPUBLIQUE FRANÇAISE", ["1.", v("name", UP(p.last))], ["2.", v("name", p.first)], ["3.", `${v("birth date", p.birth("."))} ${v("birth place", p.place)}`],
      [["4a.", p.issue(".")], ["4b.", p.expiry(".")]], ["4c.", "Préfet du Rhône"], ["4d.", v("number", from(N, 12))], ["5.", v("number", from(N, 2) + from(A, 2) + from(N, 5))], ["9.", "AM/B1/B"]];
  },
  "licence, Ireland": () => {
    const p = person([["Keziah", "Oisín", "Gráinne"], ["Vance", "Ó Dálaigh", "Mulhern"], ["Ireland", "Galway", "Letterkenny"], ["3 HARBOUR VIEW TERRACE\nLITTLE ALDBURY\nCO WEXFORD", "22 ROWAN CLOSE\nTHORNMERE\nCO MAYO"]]);
    return ["ÉIRE IRELAND", "CEADÚNAS TIOMÁNA", "DRIVING LICENCE", ["1.", v("name", UP(p.last))], ["2.", v("name", UP(p.first))], ["3.", `${v("birth date", p.birth("/"))} ${v("birth place", p.place)}`],
      [["4a.", p.issue("/")], ["4b.", p.expiry("/")]], ["4c.", "Road Safety Authority"], [["4d.", v("number", from(N, 9))], ["5.", v("number", from(N, 9))]], ["8.", v("address", p.street)], ["9.", "B,W"]];
  },
  "licence, US state": () => {
    const p = person([["DESMOND ALAN", "PRIYA", "UNA MAEVE"], ["OKONJO", "FEATHERSTONE", "VANCE"], [""], ["1420 COPPERBEECH RD APT 3\nWEXCOMBE, OH 44120", "77 MILL ROW\nTHORNMERE, PA 17101"]]);
    const mdy = (s) => s.replace(/^(\d\d)\/(\d\d)/, "$2/$1");
    return ["DRIVER LICENSE", [["4d", `DLN ${v("number", from(A, 2) + from(N, 6))}`], ["9", "CLASS D"]], [["3", `DOB ${v("birth date", mdy(p.birth("/")))}`]], [["4b", `EXP ${mdy(p.expiry("/"))}`], ["4a", `ISS ${mdy(p.issue("/"))}`]],
      ["1", v("name", p.last)], ["2", v("name", p.first)], ["8", v("address", p.street)], [["15", "SEX F"], ["18", "EYES BRO"]], ["16", "HGT 5'-09\""], ["5", `DD ${v("number", from(N, 12))}`]];
  },
  "identity card, Germany": () => {
    const p = person([["Anneliese", "Jonas", "Halvard"], ["Brückenau", "Ostermeier", "Lindqvist"], ["PASSAU", "KÖLN", "BERLIN"], [""]]);
    return ["BUNDESREPUBLIK DEUTSCHLAND", "PERSONALAUSWEIS IDENTITY CARD", v("number", from("CFGHJKLMNPRTVWXYZ", 1) + from("CFGHJK0123456789", 7) + from(N, 1)), ["Name/Surname/Nom", v("name", UP(p.last))], ["Vornamen/Given names/Prénoms", v("name", UP(p.first))],
      ["Geburtstag/Date of birth", v("birth date", p.birth("."))], ["Staatsangehörigkeit/Nationality", "DEUTSCH"], ["Geburtsort/Place of birth", v("birth place", p.place)], ["Gültig bis/Date of expiry", p.expiry(".")]];
  },
  "identity card, France": () => {
    const p = person([["Maëlle, Jeanne", "Bastien", "Ottavia"], ["Delorme", "Castagnier", "Marchetti"], ["RENNES", "AJACCIO", "LYON"], [""]]);
    return ["RÉPUBLIQUE FRANÇAISE", "CARTE NATIONALE D'IDENTITÉ / IDENTITY CARD", ["NOM / Surname", v("name", UP(p.last))], ["Prénoms / Given names", v("name", p.first)], ["SEXE / Sex", "F"], ["NATIONALITÉ / Nationality", "FRA"],
      ["DATE DE NAISS. / Date of birth", v("birth date", p.birth(" "))], ["LIEU DE NAISSANCE / Place of birth", v("birth place", p.place)], ["N° DU DOCUMENT / Document No", v("number", from(A, 1) + from(N, 1) + from(A, 1) + from(N, 2) + from(A, 1) + from(N, 3))], ["DATE D'EXPIR. / Expiry date", p.expiry(" ")]];
  },
  "passport, UK": () => {
    const p = person([["PRIYA", "UNA MAEVE", "DESMOND"], ["VANCE", "CORRIGAN", "OKONJO"], ["LEEDS", "CARDIFF", "WEXCOMBE"], [""]]);
    return ["UNITED KINGDOM OF GREAT BRITAIN AND NORTHERN IRELAND", "PASSPORT", ["Type/Type", "P"], ["Passport No./Passeport No.", v("number", from(N, 9))], ["Surname/Nom (1)", v("name", p.last)], ["Given names/Prénoms (2)", v("name", p.first)],
      ["Nationality/Nationalité (3)", "BRITISH CITIZEN"], ["Date of birth/Date de naissance (4)", v("birth date", `${pad(p.d)} ${MON[p.m - 1]} /${MON[p.m - 1]} ${String(p.y).slice(2)}`)], ["Sex/Sexe (5)", "F"], ["Place of birth/Lieu de naissance (6)", v("birth place", p.place)],
      ["Date of issue/Date de délivrance (7)", p.issueText], ["Date of expiry/Date d'expiration (9)", p.expiryText], ["Authority/Autorité (8)", "HMPO"]];
  },
  "passport, numbered fields": () => {
    const p = person([["Jonas", "Anneliese", "Halvard"], ["Ostermeier", "Brückenau", "Lindqvist"], ["Bad Tölz", "Passau", "Köln"], [""]]);
    return ["REISEPASS", "Pass-Nr.", v("number", "C" + from("FGHJKLMNP0123456789", 7) + from(N, 1)), ["1.", v("name", UP(p.last))], ["2.", v("name", UP(p.first))], ["3.", "DEUTSCH"], ["4.", v("birth date", p.birth("."))], ["5.", "M"], ["6.", v("birth place", UP(p.place))],
      ["7.", p.issue(".")], ["8.", "Stadt Passau"], ["9.", p.expiry(".")]];
  },
};
const SECOND = {
  "licence, Italy": () => {
    const p = person([["DELPHINE", "TOBIA", "INGE MARIA"], ["QUINTANAR", "ABERNETTI", "SPADAVECCHIA"], ["ROMA (RM)", "UDINE (UD)", "COMO (CO)"], [""]]);
    return ["REPUBBLICA ITALIANA", "PATENTE DI GUIDA", ["1.", v("name", p.last)], ["2.", v("name", p.first)], ["3.", `${v("birth date", p.birth("/"))} ${v("birth place", p.place)}`], [["4a.", p.issue("/")], ["4c.", "MIT-UCO"]], ["4b.", p.expiry("/")], ["5.", v("number", `U1${from(A, 1)}${from(N, 6)}${from(A, 1)}`)], ["9.", "AM B"]];
  },
  "licence, Spain": () => {
    const p = person([["MARISOL", "IÑIGO", "BEGOÑA PILAR"], ["QUINTANAR SOTO", "ECHEVERRÍA", "UGARTE LEÓN"], ["TERUEL", "LUGO", "CÁDIZ"], [""]]);
    return ["PERMISO DE CONDUCCIÓN", "REINO DE ESPAÑA", ["1.", v("name", p.last)], ["2.", v("name", p.first)], ["3.", `${v("birth date", p.birth("-"))} ${v("birth place", p.place)}`], [["4a.", p.issue("-")], ["4b.", p.expiry("-")]], ["4c.", "13/00"], ["5.", v("number", from(N, 8) + "-" + from(A, 1))], ["9.", "AM A1 B"]];
  },
  "licence, Sweden": () => {
    const p = person([["Ingeborg", "Tobiasz", "Solveig"], ["Threlkeld", "Szczepanek", "Hammarstrand"], ["SVERIGE", "POLEN", "UMEÅ"], [""]]);
    return ["KÖRKORT SVERIGE", ["1.", v("name", p.last)], ["2.", v("name", p.first)], ["3.", `${v("birth date", p.birth("."))} ${v("birth place", p.place)}`], [["4a.", p.issue(".")], ["4b.", p.expiry(".")]], ["4c.", "TRANSPORTSTYRELSEN"], ["4d.", v("number", `${p.y}${pad(p.m)}${pad(p.d)}-${from(N, 4)}`)], ["5.", v("number", from(N, 9))], ["9.", "AM/B"]];
  },
  "licence, Turkey": () => {
    const p = person([["DEFNE", "KEREM", "NAZLI"], ["YILDIZHAN", "AKSUNGUR", "KOÇYİĞİT"], ["RİZE", "MANİSA", "KARS"], [""]]);
    return ["SÜRÜCÜ BELGESİ", "TÜRKİYE CUMHURİYETİ", ["1.", v("name", p.last)], ["2.", v("name", p.first)], ["3.", `${v("birth date", p.birth("."))} ${v("birth place", p.place)}`], [["4a.", p.issue(".")], ["4b.", p.expiry(".")]], ["4c.", "RİZE"], ["4d.", v("number", from("123456789", 11))], ["5.", v("number", from(N, 6))], ["9.", "B"]];
  },
  "licence, Canadian province": () => {
    const p = person([["RHODRI", "KWABENA", "DELPHINE"], ["ABERNATHY", "MBATHA", "THRELKELD"], [""], ["9 WHEELWRIGHT AVE\nPENTREBACH, ON, K1A 0B1", "210 OLD KILN DR UNIT 6\nESKHOLME, ON, L4W 1S9"]]);
    const no = `${p.last[0]}${from(N, 4)}-${from(N, 5)}-${from(N, 5)}`, ymd = (s) => s.split("/").reverse().join("/");
    return ["DRIVER'S LICENCE", "PERMIS DE CONDUIRE", ["1,2", `NAME/NOM ${v("name", p.last)},\n${v("name", p.first)}`], ["8", v("address", p.street)], ["4d", `NUMBER/NUMÉRO ${v("number", no)}`], [["4a", `ISS/DÉL ${ymd(p.issue("/"))}`], ["4b", `EXP/EXP ${ymd(p.expiry("/"))}`]], ["5", `DD/RÉF ${v("number", from(A, 2) + from(N, 7))}`], ["3", `DOB/DDN ${v("birth date", ymd(p.birth("/")))}`], ["15", "SEX/SEXE M"]];
  },
  "licence, Australian state": () => {
    const p = person([["Rhodri James", "Delphine", "Kwabena"], ["ABERNATHY", "THRELKELD", "MBATHA"], [""], ["UNIT 4 12 SALTMARSH CRES\nESKHOLME VIC 3121", "31 UPPER TANNERY LANE\nMARKET OVERBY NSW 2480"]]);
    return ["DRIVER LICENCE", v("name", `${p.first} ${p.last}`), v("address", p.street), ["LICENCE EXPIRY", p.expiry("-")], ["DATE OF BIRTH", v("birth date", p.birth("-"))], ["LICENCE NO.", v("number", from(N, 9))], ["LICENCE TYPE", "CAR"]];
  },
  "identity card, Spain": () => {
    const p = person([["MARISOL", "IÑIGO", "BEGOÑA PILAR"], ["ECHEVERRÍA", "UGARTE", "QUINTANAR"], ["TERUEL", "LUGO", "CÁDIZ"], ["C. DEL MOLINO 14 P02 B\nTERUEL", "AVDA. DEL PUERTO 9\nLUGO"]]);
    return ["ESPAÑA", "DOCUMENTO NACIONAL DE IDENTIDAD", ["APELLIDOS / APELLIDOS", v("name", p.last)], ["NOMBRE / NOMBRE", v("name", p.first)], ["SEXO / SEXO", "F"], ["NACIONALIDAD", "ESP"], ["FECHA DE NACIMIENTO", v("birth date", p.birth(" "))], ["NÚM. SOPORTE", v("number", from(A, 3) + from(N, 6))], ["VALIDEZ", p.expiry(" ")],
      ["DNI", v("number", from(N, 8) + from(A, 1))], ["DOMICILIO", v("address", p.street)], ["LUGAR DE NACIMIENTO", v("birth place", p.place)]];
  },
  "identity card, Italy": () => {
    const p = person([["DELPHINE", "TOBIA", "INGE MARIA"], ["ABERNETTI", "SPADAVECCHIA", "QUINTANAR"], ["UDINE (UD)", "COMO (CO)", "ROMA (RM)"], ["VIA DEL FORNO, N. 8 UDINE (UD)", "PIAZZA VECCHIA, N. 21 COMO (CO)"]]);
    return ["REPUBBLICA ITALIANA", "CARTA DI IDENTITÀ / IDENTITY CARD", v("number", `CA${from(N, 5)}${from(A, 2)}`), ["COGNOME / SURNAME", v("name", p.last)], ["NOME / NAME", v("name", p.first)], ["LUOGO E DATA DI NASCITA\nPLACE AND DATE OF BIRTH", `${v("birth place", p.place)} ${v("birth date", p.birth("."))}`], ["SESSO\nSEX", "F"], ["CITTADINANZA\nNATIONALITY", "ITA"], ["EMISSIONE / ISSUING", p.issue(".")], ["SCADENZA / EXPIRY", p.expiry(".")]];
  },
  "identity card, Netherlands": () => {
    const p = person([["Ingeborg", "Tobias Jan", "Marijke"], ["Threlkeld", "van der Kilnhoven", "Zandbergen"], ["Zwolle", "Assen", "Venlo"], [""]]);
    return ["KONINKRIJK DER NEDERLANDEN", "IDENTITEITSKAART", ["Documentnummer", v("number", from(A, 2) + from("FGHKLMNP0123456789", 6) + from(N, 1))], ["Naam", v("name", p.last)], ["Voornamen", v("name", p.first)], ["Geboortedatum", v("birth date", p.text())], ["Geboorteplaats", v("birth place", p.place)], ["Nationaliteit", "Nederlandse"], ["Geldig tot", p.expiryText]];
  },
};

const THIRD = {
  "licence, Poland": () => {
    const p = person([["ZDZISŁAWA", "MIKOŁAJ", "BOGNA MARIA"], ["WIERZCHOWSKA", "PRZYBYLAK", "ŁĘCKI"], ["RADOM", "ŁOMŻA", "KIELCE"], [""]]);
    return ["PRAWO JAZDY", "RZECZPOSPOLITA POLSKA", ["1.", v("name", p.last)], ["2.", v("name", p.first)], ["3.", `${v("birth date", p.birth("."))} ${v("birth place", p.place)}`], [["4a.", p.issue(".")], ["4b.", p.expiry(".")]], ["4c.", "PREZYDENT M. RADOM"], ["4d.", v("number", from("123456789", 11))], ["5.", v("number", `${from(N, 5)}/${from("12", 2)}/${from(N, 4)}`)], ["9.", "AM/B1/B"]];
  },
  "licence, Switzerland": () => {
    const p = person([["Reto", "Seraina", "Flurina"], ["Caduff", "Zurbriggen", "Aeschlimann"], ["Chur GR", "Visp VS", "Thun BE"], [""]]);
    return ["FÜHRERAUSWEIS", "SCHWEIZERISCHE EIDGENOSSENSCHAFT", ["1.", v("name", p.last)], ["2.", v("name", p.first)], ["3.", `${v("birth date", p.birth("."))} ${v("birth place", p.place)}`], ["4a.", p.issue(".")], ["4c.", "Strassenverkehrsamt"], ["5.", v("number", from(N, 12))], ["9.", "B, BE"]];
  },
  "licence, New Zealand": () => {
    const p = person([["Mereana", "Callum", "Aroha"], ["PARATENE", "STRACHAN", "HENDERWICK"], [""], ["41 Kowhai Terrace\nOamaru 9400", "7B Pukeko Lane\nThames 3500"]]);
    return ["NEW ZEALAND DRIVER LICENCE", ["1.", v("name", p.last)], ["2.", v("name", p.first)], ["3.", v("birth date", p.birth("-"))], ["4a.", p.issue("-")], ["4b.", p.expiry("-")], ["5a.", v("number", from(A, 2) + from(N, 6))], ["5b.", from(N, 3)], ["8.", v("address", p.street)], ["9.", "1, 6"]];
  },
  "identity card, Portugal": () => {
    const p = person([["LEOCÁDIA", "TOMÉ", "GRAÇA MARIA"], ["VASCONCELHOS", "PIMENTEL REGO", "QUEIROGA"], [""], [""]]);
    return ["REPÚBLICA PORTUGUESA", "CARTÃO DE CIDADÃO / CITIZEN CARD", ["APELIDO[S] / SURNAME", v("name", p.last)], ["NOME[S] / GIVEN NAME[S]", v("name", p.first)], ["SEXO / SEX", "F"], ["ALTURA / HEIGHT", "1,68"], ["NACIONALIDADE / NATIONALITY", "PRT"], ["DATA DE NASCIMENTO / DATE OF BIRTH", v("birth date", p.birth(" "))], ["Nº DOCUMENTO / DOCUMENT No.", v("number", `${from(N, 8)} ${from(N, 1)} ${from(A, 2)}${from(N, 1)}`)], ["DATA DE VALIDADE / EXPIRY DATE", p.expiry(" ")]];
  },
  "identity card, Belgium": () => {
    const p = person([["Lieselot An", "Matthias", "Godelieve"], ["Vandecasteele", "Wauters", "Peumans"], ["Ieper", "Aalst", "Diest"], [""]]);
    return ["BELGIË BELGIQUE BELGIEN BELGIUM", "IDENTITEITSKAART CARTE D'IDENTITÉ PERSONALAUSWEIS IDENTITY CARD", ["Naam / Name", v("name", p.last)], ["Voornamen / Given names", v("name", p.first)], ["Geslacht / Nationaliteit / Geboortedatum\nSex  Nationality  Date of birth", `V/F  BEL  ${v("birth date", p.birth(" "))}`], ["Rijksregisternr. / National Register No.", v("number", `${String(p.y).slice(2)}.${pad(p.m)}.${pad(p.d)}-${from(N, 3)}.${from(N, 2)}`)], ["Kaartnummer / Card No.", v("number", `${from(N, 3)}-${from(N, 7)}-${from(N, 2)}`)], ["Vervalt op / Expires on", p.expiry(" ")]];
  },
  "residence permit, UK": () => {
    const p = person([["ZDZISŁAWA", "RETO", "MEREANA"], ["PRZYBYLAK", "CADUFF", "PARATENE"], ["RADOM", "CHUR", "OAMARU"], [""]]);
    return ["RESIDENCE PERMIT", v("number", from(A, 2) + from(N, 7)), ["NAME", v("name", `${p.last}\n${p.first}`)], ["VALID UNTIL", p.expiryText], ["PLACE AND DATE OF ISSUE", `UK ${p.issueText}`], ["TYPE OF PERMIT", "SETTLEMENT"], ["REMARKS", "NO TIME LIMIT"], ["PLACE AND DATE OF BIRTH", `${v("birth place", p.place)} ${v("birth date", p.text())}`], ["NATIONALITY", "POL"]];
  },
};

/** Pages that share a little with an identity document and are none: nothing here may be masked that wasn't before. */
const PLAIN_FIRST = [
  "Traybake\n1. Heat the oven to 180C\n2. Line a 20 x 30 cm tin\n3. Mix 200 g flour with 3 eggs\n4. Bake for 25 minutes\n5. Cool, then cut into 12",
  "AGENDA\n1. Welcome and apologies\n2. Minutes of 12.03.2026\n3. 14.04.2026 deadline for bids\n4a. Budget 2027\n4b. Staffing\n5. Any other business\n6. Next meeting 11.05.2026",
  "Documents to bring\n1. Passport\n2. Driving licence\n3. Proof of address\n4. Two photographs\nAppointment 12.01.2027 at 10:40, Counter 7",
  "THE SALT ROOM\n1 Burger 12.50\n2 Fries 7.00\n3 Lemonade 9.60\n4 Service 3.40\nTOTAL 32.50\n14.12.2026 19:42  Table 8",
  "HIRE CAR CONFIRMED\nPick-up 14.02.2027 09:00 Faro Airport\nReturn 21.02.2027 09:00\nBring your driving licence and a credit card.\nVehicle group B2 or similar\nTotal EUR 214.00",
  "Your driving licence photo expires soon\nRenew it online before 18.01.2027.\n1. Have a photo ready\n2. Pay 14 pounds\n3. Send the old card back",
  "Walking tour\n1. Lisbon\n2. Porto\n3. 14.06.2027 Coimbra\n4a. 15.06.2027 Braga\n4b. 16.06.2027 Faro\n5. TP1923 home",
  "TEAM SHEET\n1. KETTLE\n2. FINCH\n3. LANTERN\n4. MARLOW\n5. TILE\n6. SALT\n7. PEBBLE\n8. WREN\nKick-off 15:00, 09.01.2027",
];
const PLAIN_SECOND = [
  "Papiere für den Umzug\n1. Personalausweis\n2. Führerschein\n3. Mietvertrag vom 01.09.2024\n4. Rechnung 4482\n5. Zwei Fotos",
  "Museum timeline\n1. 14.03.1921 First hall opened\n2. 02.06.1954 East wing\n3. 11.09.1987 New roof\n4a. 05.05.2019 Cafe\n4b. 01.02.2027 Garden\n5. Open daily 10:00",
  "RECEIPT\n1. Passport photos x4  9.99\n2. Laminating  2.50\n3. Envelope C5  0.85\nTotal 13.34\nVAT No 442 8831 07\n12/12/2026 11:08",
  "Flight MX4471\n1 BAG 23KG\n2 SEATS 14A 14B\n3 13/02/2027 07:45\n4 GATE B22\nPassport control opens 05:30",
  "Renovation notes\n1. Tiles 14.20 per m2\n2. Grout\n3. Order 88213 arrives 04.02.2027\n4a. Upstairs\n4b. Downstairs\n8. 12 boxes in the hall\n9. A, B and C rooms",
  "Identity card renewal\nBook a slot online.\nMonday 11.01.2027 09:20\nTown hall, room 12\nFee 34.60\nBring the old card and one photo.",
  "Permis de conduire : prochaines étapes\n1. Code le 12.02.2027\n2. Conduite le 03.04.2027\n3. 45 euros par leçon\nAuto-école du Pont",
  "Workout\n1 SQUAT 5x5\n2 BENCH 5x5\n3 ROW 3x8\n4A CURL 3x12\n4B DIP 3x10\n5 PLANK 60S\nNext 07/01/2027",
];

const PLAIN_THIRD = [
  "Citizen card, resident's discount\n1. Pool 4.20\n2. Gym 6.00\n3. Library free\nValid until 31.12.2027",
  "Family tree\n1. Grandfather 1921\n2. Grandmother 1924\n3. 14.02.1951 wedding\n4. Farm sold 1968\nReunion 21.08.2027, 12:00",
  "HOMEWORK\n4a. Page 31\n4b. Page 32, sums 1-9\n5. Read chapter 12\nDue 18/01/2027",
  "Führerausweis verlängern\n1. Formular ausfüllen\n2. Foto 35x45 mm\n3. Termin 22.02.2027\n4. Gebühr CHF 45.00",
  "Ferry\nDeparture 08.05.2027 21:30\nPassport or identity card needed\n1 car, 2 adults\n3 GBP 4.50 wifi\n4 cabin 8112",
  "League table\n1 Rovers 41\n2 Albion 38\n3 Wanderers 35\n4 Harriers 35\n5 United 29\nUpdated 03.01.2027",
];

// ---------------------------------------------------------------- how a reader gives a page

/** The rows as lines: each entry of the result is one line. */
const LOOKS_THIRD = {
  "row by row": (rows) => flat(rows, " "),
  "no dots, no gaps": (rows) => flat(rows, "").map((l) => l.replace(/^(\d[abcd]?)\.(?=[^\d]|$)/, "$1 ")),
  "number over its value, blank lines": (rows) => rows.flatMap((row) => typeof row === "string" ? [row, ""] : fields(row).flatMap(([h, val]) => val ? [h, "", val, ""] : [h, ""])),
  "values above their labels' second language": (rows) => flat(rows.map((row) => typeof row === "string" ? row : fields(row).map(([h, val]) => [h.replace(/ \/ .*$/, ""), val])), " "),
  "misread": (rows) => misread(flat(rows, "  "), true),
};
const LOOKS = second ? {
  "numbers first, values after": (rows) => {
    const out = [], heads = [], values = [];
    for (const row of rows) { if (typeof row === "string") { (heads.length ? values : out).push(row); continue; } for (const [h, val] of fields(row)) if (val) { heads.push(h); values.push(val); } }
    return [...out, ...heads, ...values];
  },
  "in a message": (rows) => ["Hi, here is the scan you asked for", "", ...flat(rows, " "), "", "See you on Friday"],
  "wide gaps, blank lines": (rows) => flat(rows, "   ").flatMap((l) => [l, ""]),
  "misread": (rows) => misread(flat(rows, " "), true),
} : {
  "row by row": (rows) => flat(rows, " "),
  "number over its value": (rows) => rows.flatMap((row) => typeof row === "string" ? [row] : fields(row).flatMap(([h, val]) => val ? [h, val] : [h])),
  "title lost": (rows) => { const at = rows.findIndex((r) => typeof r !== "string"); return flat(rows.slice(at), " "); },
  "misread": (rows) => misread(flat(rows, " "), false),
};
const fields = (row) => (Array.isArray(row[0]) ? row : [row]);
const flat = (rows, gap) => rows.map((row) => typeof row === "string" ? row : fields(row).map(([h, val]) => /\d$|\.$/.test(h) || /^\d/.test(h) ? `${h}${val ? gap : ""}${val}` : `${h}\n${val}`).join("  "));
/** One character of the document's number, one digit of the birth date or one field's number is read as another. */
function misread(lines, dates) {
  const swap = { 0: "O", 1: "I", 2: "Z", 5: "S", 8: "B", 6: "G", O: "0", I: "1", S: "5", B: "8", Z: "2", G: "6" };
  const wrong = (s) => { const at = [...s].map((c, i) => (swap[c] ? i : -1)).filter((i) => i >= 0); if (!at.length) return s.slice(0, 2) + "#" + s.slice(3); const i = pick(at); return s.slice(0, i) + swap[s[i]] + s.slice(i + 1); };
  return lines.map((l) => {
    let t = l.replace(/«number\|([^»]*)»/g, (_, x) => v("number", wrong(x)));
    if (dates) t = t.replace(/«birth date\|(\d)([^»]*)»/g, (_, a, x) => v("birth date", (swap[a] ?? a) + x));
    return dates ? t.replace(/^1\./, "l.").replace(/^5\./, "S.") : t.replace(/^4a\./, "4a").replace(/^2\./, "2");
  });
}

// ---------------------------------------------------------------- the count

const LAYOUTS = second ? SECOND : third ? THIRD : FIRST, table = new Map(), looks = new Map(), left = [], lost = [], dates = [0, 0];
const add = (map, key, bad) => { const r = map.get(key) ?? [0, 0]; r[0] += bad ? 1 : 0; r[1]++; map.set(key, r); };
for (const [layout, make] of Object.entries(LAYOUTS)) for (const [look, print] of Object.entries(third ? LOOKS_THIRD : LOOKS)) for (let i = 0; i < each; i++) {
  const marked = print(make()).join("\n"), want = [];
  let text = "";
  for (let at = 0; at < marked.length;) {
    if (marked[at] !== "«") { text += marked[at++]; continue; }
    const end = marked.indexOf("»", at), [kind, value] = marked.slice(at + 1, end).split("|");
    want.push({ kind, start: text.length, end: text.length + value.length }); text += value; at = end + 1;
  }
  const masked = new Uint8Array(text.length);
  for (const s of detect(text)) masked.fill(1, s.start, s.end);
  for (const w of want) {
    let open = 0;
    for (let k = w.start; k < w.end; k++) if (/[\p{L}\p{N}]/u.test(text[k]) && !masked[k]) open++;
    // "MR" before a name says nothing about who they are.
    if (w.kind === "name" && /^(?:MR|MS|MRS) /.test(text.slice(w.start, w.end))) open = Math.max(0, open - text.slice(w.start, w.end).indexOf(" "));
    add(table, w.kind, open > 0); add(looks, `${look}`, open > 0); add(looks, layout, open > 0);
    if (open) left.push(`${layout}, ${look}: ${w.kind} ${JSON.stringify(text.slice(Math.max(0, w.start - 12), w.start))}[${text.slice(w.start, w.end).replace(/\n/g, " / ")}]`);
  }
  // The dates of issue and expiry are what a reminder is made of: they should stay.
  for (const m of text.matchAll(/(?<!\d)(?:\d{2}[./ -]\d{2}[./ -]20[23]\d|20[23]\d\/\d{2}\/\d{2}|\d{2} [A-Z]{3} 20[23]\d)(?!\d)/g)) if (!want.some((w) => m.index < w.end && m.index + m[0].length > w.start)) { dates[1]++; if (masked.subarray(m.index, m.index + m[0].length).includes(1)) { dates[0]++; lost.push(`${layout}, ${look}: ${JSON.stringify(text.slice(Math.max(0, m.index - 30), m.index + 14))}`); } }
}
const pct = ([a, b]) => `${(100 * a / b).toFixed(1)}%`.padStart(7), sum = (rows) => rows.reduce((s, r) => [s[0] + r[0], s[1] + r[1]], [0, 0]);
console.log(`${set} set, seed ${seed}: part of the value stayed readable`);
for (const [k, r] of table) console.log(`  ${k.padEnd(30)}${pct(r)}`);
console.log(`  ${"all".padEnd(30)}${pct(sum([...table.values()]))} of ${sum([...table.values()])[1]} values`);
for (const [k, r] of looks) console.log(`    ${k.padEnd(28)}${pct(r)}`);
console.log(`  ${"issue or expiry date masked".padEnd(30)}${pct(dates)} of ${dates[1]}`);
let chars = 0, hit = 0; const wrong = [];
for (const text of second ? PLAIN_SECOND : third ? PLAIN_THIRD : PLAIN_FIRST) {
  chars += text.replace(/\s/g, "").length;
  for (const s of detect(text)) { hit += s.value.replace(/\s/g, "").length; wrong.push(`${s.kind} ${JSON.stringify(s.value)} in ${JSON.stringify(text.slice(0, 40))}`); }
}
console.log(`  ${"lists, recipes, receipts".padEnd(30)}${pct([hit, chars])} of ${chars} characters masked`);
if (misses) { console.log("\nreadable:\n" + left.filter((_, i) => i % Math.max(1, Math.floor(left.length / misses)) === 0).slice(0, misses).join("\n")); console.log("\ndates masked:\n" + lost.slice(0, misses).join("\n")); console.log("\nmasked on plain pages:\n" + wrong.join("\n")); }
