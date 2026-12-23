//
//  UtilitiesListMatter.swift
//  Clearlist
//
//  Whether a list starts private because of what it is called (ClearList V2 A13; API_CONTRACT §20.4): the server's rule
//  (supabase/functions/_shared/ai/sensitive.ts) on the phone. A name and its few words are short, so one sign is enough: a medicine,
//  a treatment, a condition, an identity paper, a money or a legal matter. The captures' own check (`SensitiveWords`) wants two
//  weak signs and is asked here too. Both are held to supabase/tests/list-matter-vectors.json, so change them together. It is a
//  check of words and can't know what a list is about from a name that doesn't say. Pure, and nothing is logged.
//
//  The word lists are the server's: `MATTERS` in sensitive.ts, and `HEALTH`, the prescription cues and the drug endings in
//  pii/lexicon.ts.
//

import Foundation

nonisolated enum ListMatter {
    private static let matters = [
        #"prescriptions?"#, #"medicines?"#, #"medications?"#, #"meds"#, #"tablets? to take"#, #"pills?"#, #"dosages?"#,
        #"doses?"#, #"symptoms?"#, #"diagnos[ie]s"#, #"side effects?"#,
        #"(?:chemo|radio|physio|psycho|hormone|speech|group|couples|marriage) ?therapy"#, #"(?<!retail )therapy"#,
        #"therapists?"#, #"counsell?(?:ing|ors?)"#, #"trauma"#, #"gambling"#, #"anxiety"#, #"panic attacks?"#, #"grief"#,
        #"bereavement"#, #"baby loss"#, #"stillbirth"#, #"fertility"#, #"smear tests?"#, #"dental"#, #"orthodontics?"#,
        #"allerg\p{L}+"#, #"chronic (?:pain|illness|fatigue)"#, #"terapias?"#, #"terapie"#, #"cancer"#,
        #"(?:psychiatr|psycholog|oncolog|cardiolog|dermatolog|gyna?ecolog|urolog|neurolog|radiolog|ha?ematolog|endocrinolog|rheumatolog|gastroenterolog|ophthalmolog|obstetr|paediatric|pediatric|geriatric|orthopa?edic|ortho?dont|chiropract|osteopath|podiatr|audiolog|dietic|dietitian)\p{L}*"#,
        #"opticians?"#, #"eye tests?"#, #"antibiotics?"#, #"statins?"#, #"beta[- ]?blockers?"#, #"antihistamines?"#,
        #"blood thinners?"#, #"sleeping (?:pills|tablets)"#, #"contact lens prescription"#, #"repeat scripts?"#, #"steroids?"#,
        #"painkillers?"#, #"injections?"#, #"jabs?"#, #"inhalers?"#, #"creams? for \p{L}+"#, #"psoriasis"#, #"eczema"#,
        #"care homes?"#, #"nursing homes?"#, #"scan (?:dates?|appointments?)"#, #"ultrasounds?"#, #"mri"#, #"autism assessment"#,
        #"incontinence"#,
        #"(?:hip|knee|heart|eye|back|brain|jaw|gastric|cosmetic|day|pre|post|after|before|my|her|his)[ -]?(?:surgery|operation|op)"#,
        #"surgery (?:date|recovery|prep|questions)"#, #"transplants?"#, #"transfusions?"#, #"hospitals?"#, #"clinics?"#,
        #"hospice"#, #"gp"#, #"doctors?(?:'s?)?(?! (?:who|strange))"#, #"dr'?s? appointments?"#, #"dentists?"#,
        #"midwi(?:fe|ves)"#, #"consultants? (?:letters?|appointments?)"#,
        #"(?:medical|health|patient|care) (?:records?|history|notes?|appointments?|tests?|checks?|plans?|bills?|insurance|issues?|problems?|stuff|things|papers)"#,
        #"medical"#, #"blood (?:tests?|pressure|sugar|results?)"#, #"(?:smear|scan|biopsy|mri|x-?ray|test) results?"#,
        #"biops(?:y|ies)"#, #"vaccina\w+"#, #"vaccines?"#, #"fertility (?:treatment|clinic|tests?)"#, #"contracepti\w+"#, #"abortion"#,
        #"menopause"#, #"period tracker"#, #"sexual health"#, #"sti tests?"#, #"addiction"#, #"rehab"#, #"sobriety"#,
        #"suicid\w+"#, #"self[- ]harm"#, #"medikamente?"#, #"arzneimittel"#, #"arzt\w*"#, #"krankenhaus"#, #"klinik"#,
        #"therapie\p{L}*"#, #"\p{L}*(?:behandlung|krankheit|krankheiten)"#, #"krankenkasse"#, #"rezepte vom arzt"#,
        #"medicaments?"#, #"ordonnances?"#, #"medecins?"#, #"hopital"#, #"traitement medical"#, #"medicamentos?"#, #"medicinas?"#,
        #"recetas? medicas?"#, #"medic[oa]s?"#, #"hospital(?:es|is)?"#, #"farmaci"#, #"medicinali"#, #"ospedale"#, #"remedios"#,
        #"medicijnen"#, #"ziekenhuis"#, #"huisarts"#,
        #"passports? (?:numbers?|nos?|renewals?|applications?|details|scans?|copies)"#,
        #"(?:renew|renewing|apply for|replace) (?:my |the |our |kids'? )?passports?"#,
        #"(?:id|identity|identification) (?:cards?|papers?|documents?|numbers?|theft)"#, #"national insurance"#,
        #"social security"#, #"nhs (?:numbers?|no)"#, #"driving licen[cs]es?"#, #"driver'?s licen[cs]es?"#,
        #"(?:birth|death|marriage|adoption|naturali[sz]ation) certificates?"#,
        #"visas? (?:applications?|status|documents?|papers|renewals?)"#, #"residence permits?"#, #"citizenship"#, #"immigration"#,
        #"asylum"#, #"right to work"#, #"settled status"#, #"naturali[sz]ation"#, #"passwords?"#, #"pin (?:codes?|numbers?)"#,
        #"logins?"#, #"recovery codes?"#, #"(?:my|bank|card|phone) pins?"#, #"biometric\p{L}* (?:permit|card|residence)"#,
        #"personalausweis"#, #"reisepass\w*"#, #"geburtsurkunde"#, #"aufenthaltstitel"#, #"carte d'identite"#,
        #"carte de resident"#, #"acte de naissance"#, #"documento de identidad"#, #"certificado de nacimiento"#,
        #"permiso de residencia"#, #"dni"#, #"pasaportes?"#, #"passeports?"#, #"carta d'identita"#, #"permesso di soggiorno"#,
        #"codice fiscale"#, #"bilhete de identidade"#, #"identiteitskaart"#, #"paspoort\w*"#,
        #"bank (?:accounts?|details|statements?|cards?|loans?|letters?)"#, #"(?:credit|debit) (?:cards?|scores?|reports?)"#,
        #"savings accounts?"#, #"account numbers?"#, #"sort codes?"#, #"ibans?"#, #"overdrafts?"#, #"debts?"#,
        #"debt collectors?"#, #"(?:payday|personal|student|car|bank) loans?"#, #"loan (?:repayments?|applications?)"#,
        #"mortgages?"#, #"bankruptcy"#, #"insolvency"#, #"bailiffs?"#, #"arrears"#, #"salar(?:y|ies)"#, #"pay ?slips?"#,
        #"wages?(?: slips?)?"#, #"tax(?:es)?"#, #"hmrc"#, #"irs"#, #"pip claims?"#,
        #"disability (?:allowance|benefits?|claims?)"#, #"isas?"#, #"payday"#, #"repayments?"#, #"pensions?"#, #"inheritance"#,
        #"investments?"#, #"benefits? (?:claims?|appeals?|applications?)"#, #"universal credit"#,
        #"child (?:maintenance|support)"#, #"alimony"#, #"schulden"#, #"steuer(?:erklarung|bescheid|en)?"#, #"kontoauszuge?"#,
        #"gehalt"#, #"dettes"#, #"impots"#, #"salaire"#, #"releves? bancaires?"#, #"deudas"#, #"impuestos"#, #"hipoteca"#,
        #"nomina"#, #"debiti"#, #"mutuo"#, #"stipendio"#, #"dividas"#, #"impostos"#, #"belastingaangifte"#, #"hypotheek"#,
        #"legal (?:papers|documents?|advice|fees|stuff|case|matters?|aid)"#, #"legal"#, #"affidavits?"#, #"loan sharks?"#,
        #"solicitors?"#, #"lawyers?"#, #"attorneys?"#, #"barristers?"#, #"divorces?"#, #"separation (?:agreement|papers)"#,
        #"custody"#, #"probate"#, #"(?:last|living|my|our|mum's|dad's|mom's) wills?(?: and testament)?"#, #"will and testament"#,
        #"wills?(?= (?:and|&) (?:probate|trusts?|estate))"#, #"court (?:dates?|hearings?|orders?|cases?|papers|fees|bundle)"#,
        #"(?:small claims|family|county|crown|high|magistrates'?) court"#, #"tribunals?"#, #"lawsuits?"#, #"litigation"#,
        #"suing"#, #"child arrangements?"#, #"fine appeals?"#, #"(?:legal|court|parking|benefits?|school) appeals?"#,
        #"evictions?"#, #"restraining orders?"#, #"criminal records?"#, #"probation"#, #"(?:on|police) bail"#,
        #"bail (?:hearings?|conditions?)"#, #"police (?:reports?|statements?|interviews?|case)"#, #"witness statements?"#,
        #"settlement agreements?"#, #"grievances?"#, #"disciplinary"#, #"redundancy"#, #"domestic (?:abuse|violence)"#,
        #"safeguarding"#, #"adoption (?:papers|process|hearing)"#, #"anwalt\w*"#, #"scheidung\w*"#, #"gericht\w*"#,
        #"testament(?! of)"#, #"avocats?"#, #"divorce"#, #"tribunal"#, #"abogad[oa]s?"#, #"divorcio"#, #"juicio"#, #"testamento"#,
        #"avvocat[oi]"#, #"divorzio"#, #"advogad[oa]s?"#, #"advocaat"#, #"echtscheiding"#,
    ]

    private static let health = [
       
        #"(?:(?:severe|serious|mild|life[- ]threatening|anaphylactic|deadly|strong|bad)\s{1,2})?(?:(?:peanuts?|nuts?|tree[ -]nuts?|shellfish|seafood|fish|gluten|wheat|dairy|milk|lactose|eggs?|soya?|sesame|mustard|celery|lupin|sulphites?|sulfites?|penicillin|latex|bee|wasp|pollen|food)\s{1,2}){0,2}(?:allerg(?:y|ies|ic)|intoleran(?:ce|t))(?:\s{1,2}to\s{1,2}(?:peanuts?|nuts?|tree[ -]nuts?|shellfish|seafood|fish|gluten|wheat|dairy|milk|lactose|eggs?|soya?|sesame|mustard|celery|lupin|sulphites?|sulfites?|penicillin|latex|bee|wasp|pollen|food))?"#,
        #"anaphyla(?:xis|ctic(?: shock)?)"#, #"epi-?pens?"#, #"coeliac|celiac|cel[íi]ac[oa]|z[öo]liakie|c[œo]eliaque|celiachia"#,
        #"alergi(?:a|as)(?:\s{1,2}(?:a|al|a la)\s{1,2}[\p{L}]{2,20})?|al[ée]rgic[oa]s?"#, #"intolerancia"#,
        #"[\p{L}]{0,20}allergie(?:\s{1,2}(?:gegen|aux?|à la)\s{1,2}[\p{L}]{2,20})?|allergisch|unvertr[äa]glichkeit"#,
        #"allergique(?:\s{1,2}aux?\s{1,2}[\p{L}]{2,20})?|intol[ée]rance"#,
        #"allergi[ae](?:\s{1,2}a(?:l|lle|i)?\s{1,2}[\p{L}]{2,20})?|allergic[oa]"#,
        #"wheel ?chairs?(?:\s{1,2}(?:user|users|access|assistance|space|bound|accessible))?"#, #"reduced mobility"#,
        #"mobility (?:aid|scooter|impaired|impairment|issues?|assistance)"#, #"walking (?:frame|aid|stick)"#,
        #"visually impaired"#, #"partially sighted"#, #"blind"#, #"deaf"#, #"hard of hearing"#, #"hearing (?:aid|impaired|loss)"#,
        #"guide dog"#, #"assistance dog"#, #"disabled"#, #"disabilit(?:y|ies)"#, #"PRM"#, #"WCH[RSC]"#, #"BLND"#, #"DEAF"#,
        #"DPNA"#, #"silla de ruedas"#, #"movilidad reducida"#, #"discapacidad"#, #"minusv[áa]lid[oa]"#,
        #"rollstuhl(?:fahrer(?:in)?)?"#, #"gehbehindert"#, #"mobilit[äa]tseingeschr[äa]nkt"#, #"schwerbehindert(?:ung)?"#,
        #"behinderung"#, #"fauteuil roulant"#, #"mobilit[ée] r[ée]duite"#, #"handicap(?:[ée]e?)?"#, #"sedia a rotelle"#,
        #"mobilit[àa] ridotta"#, #"disabil[ei]"#, #"\d{1,2} weeks pregnant"#, #"pregnan(?:t|cy)"#, #"expecting a baby"#,
        #"antenatal"#, #"prenatal"#, #"maternity"#, #"embarazad[ao]"#, #"embarazo"#, #"schwanger(?:schaft)?"#, #"enceinte"#,
        #"grossesse"#, #"incinta"#, #"gravidanza"#,
        #"(?:halal|kosher|hindu|muslim|moslem|jain|jewish|sikh)(?:\s{1,2}(?:meals?|food|diet|menu|options?))?"#, #"MOML"#,
        #"KSML"#, #"HNML"#, #"(?:comida|men[úu]|essen|repas|pasto|cibo)\s{1,2}(?:halal|kosher)"#,
        #"religious (?:diet|meals?|reasons)"#, #"diabet(?:es|ic)"#, #"epilep(?:sy|tic)"#, #"asthma(?:tic)?"#,
        #"HIV(?: positive)?"#, #"cancer"#, #"chemo(?:therapy)?"#, #"dialysis"#, #"dementia"#, #"alzheimer'?s"#, #"parkinson'?s"#,
        #"multiple sclerosis"#, #"autis(?:m|tic)"#, #"ADHD"#, #"bipolar"#, #"schizophreni(?:a|c)"#, #"depression"#,
        #"anxiety disorder"#, #"PTSD"#, #"heart condition"#, #"cardiac condition"#, #"pacemaker"#, #"stoma"#, #"colostomy"#,
        #"insulin"#, #"seizures?"#, #"hepatitis"#, #"tuberculosis"#, #"COPD"#, #"mental health"#, #"psychiatric"#,
        #"antidepressants?"#, #"methadone"#, #"IVF"#, #"miscarriage"#, #"diab[ée]tic[oa]|diabetiker(?:in)?|diab[ée]tique"#,
        #"epilepsi[ae]|epilessia"#, #"asma|asthme"#, #"c[áa]ncer|krebs|cancro"#,
        #"sickle[ -]cell(?: (?:trait|disease|an(?:a)?emia))?"#, #"thalass(?:a)?emia"#, #"ha?emophilia"#, #"cystic fibrosis"#,
        #"crohn['’]?s"#, #"(?:ulcerative )?colitis"#, #"lupus"#, #"(?:rheumatoid |psoriatic )?arthritis"#, #"fibromyalgia"#,
        #"endometriosis"#, #"PCOS"#, #"migraines?"#, #"glaucoma"#, #"macular degeneration"#, #"(?:chronic )?kidney disease"#,
        #"liver disease"#, #"cirrhosis"#, #"heart (?:failure|disease|attack)"#, #"angina"#, #"hypertension"#,
        #"high blood pressure"#, #"eating disorder"#, #"anorexia"#, #"bulimia"#, #"OCD"#, #"dyslexi[ac]"#, #"dyspraxia"#,
        #"down['’]?s syndrome"#, #"cerebral palsy"#, #"spina bifida"#, #"tourette['’]?s"#, #"slipped dis[ck]"#,
        #"herniated dis[ck]"#, #"sciatica"#, #"(?:chronic|lower) back pain"#, #"learning disabilit(?:y|ies)"#,
        #"sichelzell(?:an[äa]mie|krankheit)"#, #"dr[ée]panocytose"#, #"drepanocitosi"#, #"anemia falciforme"#, #"warfarin"#,
        #"coumadin"#, #"metformin"#, #"insulin(?: (?:pump|pen|injections?))?"#, #"levothyroxine"#, #"methotrexate"#,
        #"tamoxifen"#, #"letrozole"#, #"anastrozole"#, #"clopidogrel"#, #"apixaban"#, #"rivaroxaban"#, #"dabigatran"#,
        #"edoxaban"#, #"heparin"#, #"enoxaparin"#, #"digoxin"#, #"amiodarone"#, #"prednisolone"#, #"prednisone"#,
        #"hydroxychloroquine"#, #"sertraline"#, #"fluoxetine"#, #"citalopram"#, #"escitalopram"#, #"mirtazapine"#,
        #"venlafaxine"#, #"duloxetine"#, #"amitriptyline"#, #"nortriptyline"#, #"quetiapine"#, #"olanzapine"#, #"risperidone"#,
        #"aripiprazole"#, #"clozapine"#, #"lithium carbonate"#, #"lamotrigine"#, #"levetiracetam"#, #"sodium valproate"#,
        #"carbamazepine"#, #"phenytoin"#, #"gabapentin"#, #"pregabalin"#, #"tramadol"#, #"morphine"#, #"oxycodone"#,
        #"buprenorphine"#, #"naloxone"#, #"salbutamol"#, #"ventolin"#, #"symbicort"#, #"seretide"#, #"montelukast"#,
        #"atorvastatin"#, #"simvastatin"#, #"ramipril"#, #"lisinopril"#, #"amlodipine"#, #"bisoprolol"#, #"furosemide"#,
        #"antiretrovirals?"#, #"truvada"#, #"HRT"#, #"sildenafil"#, #"methylphenidate"#, #"concerta"#, #"ritalin"#, #"medikinet"#,
        #"equasym"#, #"elvanse"#, #"vyvanse"#, #"lisdexamfetamine"#, #"dexamfetamine"#, #"dextroamphetamine"#, #"adderall"#,
        #"atomoxetine"#, #"strattera"#, #"guanfacine"#, #"intuniv"#,
        #"(?:on|takes?|taking) (?:blood thinners|anticoagulants|steroids|chemo)"#, #"latex[ -]free"#,
        #"nitrile (?:gloves )?only"#, #"inhaler"#, #"CPAP(?: machine)?"#, #"oxygen (?:tank|cylinder|concentrator)"#, #"catheter"#,
        #"insulin pump"#, #"glucose monitor"#, #"hearing aids?"#, #"prosthe(?:sis|tic)"#, #"colostomy bag"#, #"feeding tube"#,
    ]

    private static let drugSuffixes = [
        #"pril"#, #"olol"#, #"sartan"#, #"statin"#, #"prazole"#, #"tidine"#, #"dipine"#, #"oxetine"#, #"aline"#, #"alopram"#,
        #"faxine"#, #"azepine"#, #"apine"#, #"azepam"#, #"azolam"#, #"triptan"#, #"cycline"#, #"cillin"#, #"floxacin"#, #"mycin"#,
        #"conazole"#, #"gliptin"#, #"glitazone"#, #"formin"#, #"lukast"#, #"tropium"#, #"terol"#, #"semide"#, #"thiazide"#,
        #"codone"#, #"morphone"#, #"trexate"#, #"platin"#, #"taxel"#, #"rubicin"#, #"parin"#, #"xaban"#, #"gatran"#, #"tinib"#,
        #"zumab"#, #"ximab"#, #"setron"#, #"barbital"#, #"tyline"#, #"pramine"#, #"peridol"#, #"idone"#, #"otrigine"#,
        #"iracetam"#, #"gabalin"#, #"pentin"#, #"thyroxine"#, #"olone"#, #"sone"#, #"ovir"#, #"navir"#,
    ]
    private static let cues = [
        #"rx"#, #"prescription"#, #"prescribed"#, #"repeat prescription"#, #"receta"#, #"recetado"#, #"rezept"#, #"verordnet"#,
        #"ordonnance"#, #"prescrit"#, #"ricetta"#, #"prescritto"#,
    ]
    private static let dosedCues = [
        #"recept"#, #"resept"#, #"receita"#, #"re[çc]ete"#, #"συνταγ[ήη]"#,
    ]
    private static let bodyParts = #"back|knee|knees|hip|hips|shoulder|neck|ankle|wrist|elbow|leg|foot|feet|spine|heart|chest|lungs?"#, bodyStates = #"bad|injured|broken|sore|hurt|hurting|weak|dodgy|playing up|fractured|sprained|damaged|painful|in pain"#

    /// Over-the-counter remedies a receipt lists: not a matter of health on their own.
    private static let ordinary: Set<String> = ["paracetamol", "acetaminophen", "ibuprofen", "aspirin", "naproxen", "vitamin", "multivitamin"]

    private static let start = #"(?<![\p{L}\p{N}_])"#, end = #"(?![\p{L}\p{N}_])"#
    private static let dose = #"\d{1,4}(?:[.,]\d{1,3})?[ \t]?(?:mg|mcg|µg|μg|g|ml|iu|units?|%)"#
    private static let after = #"[ \t]{0,2}[:#-]?[ \t]{0,2}"#

    private static func pattern(_ source: String) -> NSRegularExpression {
        try! NSRegularExpression(pattern: source, options: .caseInsensitive)
    }

    /// Read on folded text: no accents or capitals.
    private static let matter = pattern(#"(?<![\p{L}\p{N}])(?:"# + matters.joined(separator: "|") + #")(?![\p{L}\p{N}])"#)

    /// Read on the words as written: the server's personal-value detector for health.
    private static let written: [NSRegularExpression] = {
        let body = "(?:(?:my|his|her|their|our|your)[ \\t]{1,2}(?:\(bodyParts))[ \\t]{1,2}(?:is|are|was|has been|have been)[ \\t]{1,2}"
            + "(?:(?:really|very|quite|still|a bit)[ \\t]{1,2})?(?:\(bodyStates))"
            + "|(?:a|my|his|her|their)[ \\t]{1,2}(?:bad|dodgy|weak|injured|broken|sore|sprained|fractured)[ \\t]{1,2}(?:\(bodyParts)))"
        let cued = "(?:\(cues.joined(separator: "|")))" + end + after + #"\p{L}[\p{L}-]{2,30}"#
        let dosed = "(?:\(dosedCues.joined(separator: "|")))" + end + after + #"\p{L}[\p{L}-]{2,30}[ \t]{0,2}"# + dose + #"(?![\p{L}\p{N}])"#
        return ["(?:\(health.joined(separator: "|")))" + end, body + end, cued, dosed].map { pattern(start + $0) }
    }()

    private static let drug = pattern(start + #"(\p{L}{2,25}(?:"# + drugSuffixes.joined(separator: "|")
        + #"))[ \t]{0,2}\d{1,4}(?:[.,]\d{1,3})?[ \t]?(?:mg|mcg|µg|μg|ml|iu|units?)(?![\p{L}\p{N}])"#)

    /// `name` with `words`, read together, as they would be sent.
    static func isHeld(_ name: String, words: [String] = []) -> Bool {
        let parts = [name] + words, text = parts.joined(separator: "\n"), all = NSRange(text.startIndex..., in: text)
        if SensitiveWords.isHeld(text) || written.contains(where: { $0.firstMatch(in: text, range: all) != nil }) { return true }
        let isDrug = drug.matches(in: text, range: all).contains { match in
            Range(match.range(at: 1), in: text).map { !ordinary.contains(SensitiveWords.fold(String(text[$0]))) } ?? false
        }
        return isDrug || parts.contains { part in
            let folded = SensitiveWords.fold(part)
            return matter.firstMatch(in: folded, range: NSRange(folded.startIndex..., in: folded)) != nil
        }
    }
}
