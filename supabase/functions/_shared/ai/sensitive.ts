// Whether a list starts locked because of what it is called (docs/clearlist-v2/AI_LISTS.md, A13; API_CONTRACT §20.4). A list's
// name and its few general words are short, so one sign is enough: a medicine, a treatment, a condition, an identity paper, a
// money or a legal matter. The inbox's own gate (classify.ts) wants two weak signs, because a page may mention a clinic once;
// it stays as it is, and it is asked here too. Holding one too many costs a tap: the person opens the list. It is a check of
// words in the languages below and can't know what a list is about from a name that doesn't say ("Dad", "Tuesdays", a slang
// word, a misspelling): nobody may be told that it finds every one. Pure: no logs.

import { scanSensitive, sensitiveGate } from "../inbox/classify.ts";
import { norm } from "../inbox/prompts.ts";
import { placeholderParts } from "./egress.ts";

// Kinds of words, matched whole on `norm`ed text (lower case, no accents). Medicines, conditions and needs by name are the
// personal-value detector's (pii/lexicon.ts HEALTH, DRUG_SUFFIXES); what is here is what people call the matter itself.
const MATTERS: readonly string[] = [
  // Health, in English, then German, French, Spanish, Italian, Portuguese and Dutch.
  "prescriptions?", "medicines?", "medications?", "meds", "tablets? to take", "pills?", "dosages?", "doses?", "symptoms?", "diagnos[ie]s", "side effects?",
  "(?:chemo|radio|physio|psycho|hormone|speech|group|couples|marriage) ?therapy", "(?<!retail )therapy", "therapists?", "counsell?(?:ing|ors?)", "trauma", "gambling", "anxiety", "panic attacks?", "grief", "bereavement", "baby loss", "stillbirth", "fertility", "smear tests?", "dental", "orthodontics?", "allerg\\p{L}+", "chronic (?:pain|illness|fatigue)", "terapias?", "terapie", "cancer",
  // A specialist or their field, by its stem.
  "(?:psychiatr|psycholog|oncolog|cardiolog|dermatolog|gyna?ecolog|urolog|neurolog|radiolog|ha?ematolog|endocrinolog|rheumatolog|gastroenterolog|ophthalmolog|obstetr|paediatric|pediatric|geriatric|orthopa?edic|ortho?dont|chiropract|osteopath|podiatr|audiolog|dietic|dietitian)\\p{L}*", "opticians?", "eye tests?",
  "antibiotics?", "statins?", "beta[- ]?blockers?", "antihistamines?", "blood thinners?", "sleeping (?:pills|tablets)", "contact lens prescription", "repeat scripts?", "steroids?", "painkillers?", "injections?", "jabs?", "inhalers?", "creams? for \\p{L}+", "psoriasis", "eczema", "care homes?", "nursing homes?", "scan (?:dates?|appointments?)", "ultrasounds?", "mri", "autism assessment", "incontinence",
  "(?:hip|knee|heart|eye|back|brain|jaw|gastric|cosmetic|day|pre|post|after|before|my|her|his)[ -]?(?:surgery|operation|op)", "surgery (?:date|recovery|prep|questions)", "transplants?", "transfusions?",
  "hospitals?", "clinics?", "hospice", "gp", "doctors?(?:'s?)?(?! (?:who|strange))", "dr'?s? appointments?", "dentists?", "midwi(?:fe|ves)", "consultants? (?:letters?|appointments?)",
  "(?:medical|health|patient|care) (?:records?|history|notes?|appointments?|tests?|checks?|plans?|bills?|insurance|issues?|problems?|stuff|things|papers)", "medical", "blood (?:tests?|pressure|sugar|results?)",
  "(?:smear|scan|biopsy|mri|x-?ray|test) results?", "biops(?:y|ies)", "vaccina\\w+", "vaccines?", "fertility (?:treatment|clinic|tests?)", "contracepti\\w+", "abortion", "menopause", "period tracker", "sexual health", "sti tests?", "addiction", "rehab", "sobriety", "suicid\\w+", "self[- ]harm",
  "medikamente?", "arzneimittel", "arzt\\w*", "krankenhaus", "klinik", "therapie\\p{L}*", "\\p{L}*(?:behandlung|krankheit|krankheiten)", "krankenkasse", "rezepte vom arzt", "medicaments?", "ordonnances?", "medecins?", "hopital", "traitement medical", "medicamentos?", "medicinas?", "recetas? medicas?", "medic[oa]s?", "hospital(?:es|is)?",
  "farmaci", "medicinali", "ospedale", "remedios", "medicijnen", "ziekenhuis", "huisarts",
  // Identity papers.
  "passports? (?:numbers?|nos?|renewals?|applications?|details|scans?|copies)", "(?:renew|renewing|apply for|replace) (?:my |the |our |kids'? )?passports?", "(?:id|identity|identification) (?:cards?|papers?|documents?|numbers?|theft)", "national insurance", "social security", "nhs (?:numbers?|no)",
  "driving licen[cs]es?", "driver'?s licen[cs]es?", "(?:birth|death|marriage|adoption|naturali[sz]ation) certificates?", "visas? (?:applications?|status|documents?|papers|renewals?)", "residence permits?", "citizenship", "immigration", "asylum", "right to work", "settled status", "naturali[sz]ation", "passwords?", "pin (?:codes?|numbers?)", "logins?", "recovery codes?", "(?:my|bank|card|phone) pins?", "biometric\\p{L}* (?:permit|card|residence)",
  "personalausweis", "reisepass\\w*", "geburtsurkunde", "aufenthaltstitel", "carte d'identite", "carte de resident", "acte de naissance", "documento de identidad", "certificado de nacimiento", "permiso de residencia", "dni", "pasaportes?", "passeports?", "carta d'identita", "permesso di soggiorno", "codice fiscale", "bilhete de identidade", "identiteitskaart", "paspoort\\w*",
  // Money.
  "bank (?:accounts?|details|statements?|cards?|loans?|letters?)", "(?:credit|debit) (?:cards?|scores?|reports?)", "savings accounts?", "account numbers?", "sort codes?", "ibans?", "overdrafts?", "debts?", "debt collectors?", "(?:payday|personal|student|car|bank) loans?", "loan (?:repayments?|applications?)", "mortgages?", "bankruptcy", "insolvency", "bailiffs?", "arrears",
  "salar(?:y|ies)", "pay ?slips?", "wages?(?: slips?)?", "tax(?:es)?", "hmrc", "irs", "pip claims?", "disability (?:allowance|benefits?|claims?)", "isas?", "payday", "repayments?", "pensions?", "inheritance", "investments?", "benefits? (?:claims?|appeals?|applications?)", "universal credit", "child (?:maintenance|support)", "alimony",
  "schulden", "steuer(?:erklarung|bescheid|en)?", "kontoauszuge?", "gehalt", "dettes", "impots", "salaire", "releves? bancaires?", "deudas", "impuestos", "hipoteca", "nomina", "debiti", "mutuo", "stipendio", "dividas", "impostos", "belastingaangifte", "hypotheek",
  // Legal matters.
  "legal (?:papers|documents?|advice|fees|stuff|case|matters?|aid)", "legal", "affidavits?", "loan sharks?", "solicitors?", "lawyers?", "attorneys?", "barristers?", "divorces?", "separation (?:agreement|papers)", "custody", "probate", "(?:last|living|my|our|mum's|dad's|mom's) wills?(?: and testament)?", "will and testament", "wills?(?= (?:and|&) (?:probate|trusts?|estate))", "court (?:dates?|hearings?|orders?|cases?|papers|fees|bundle)", "(?:small claims|family|county|crown|high|magistrates'?) court",
  "tribunals?", "lawsuits?", "litigation", "suing", "child arrangements?", "fine appeals?", "(?:legal|court|parking|benefits?|school) appeals?", "evictions?", "restraining orders?", "criminal records?", "probation", "(?:on|police) bail", "bail (?:hearings?|conditions?)", "police (?:reports?|statements?|interviews?|case)", "witness statements?", "settlement agreements?", "grievances?", "disciplinary", "redundancy", "domestic (?:abuse|violence)", "safeguarding", "adoption (?:papers|process|hearing)",
  "anwalt\\w*", "scheidung\\w*", "gericht\\w*", "testament(?! of)", "avocats?", "divorce", "tribunal", "abogad[oa]s?", "divorcio", "juicio", "testamento", "avvocat[oi]", "divorzio", "advogad[oa]s?", "advocaat", "echtscheiding",
];
const MATTER = new RegExp(`(?<![\\p{L}\\p{N}])(?:${MATTERS.join("|")})(?![\\p{L}\\p{N}])`, "u");

/** Whether `name` with `words` is of a health, identity, money or legal matter. Read together, as sent. */
export function listMatter(name: string, words: readonly string[] = [], knownNames: readonly string[] = []): boolean {
  const text = [name, ...words].join("\n"), held = placeholderParts([text], { knownNames }).texts[0];
  // The detector finds a health matter by its name alone, in the original spelling.
  return held.includes("⟦HEALTH_") || scanSensitive(text) !== null || sensitiveGate(text, held) !== null || [name, ...words].some((t) => MATTER.test(norm(t)));
}
