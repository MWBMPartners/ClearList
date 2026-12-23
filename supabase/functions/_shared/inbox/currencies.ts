// How amounts are written where a currency is used, beside its code, its sign and its full names, which the runtime knows (Intl;
// printed.ts). Only what is printed right beside a number is ever looked for here. Pure data.

/** The short forms of each currency. One that several share is under each of them, and is settled as every shared sign is: by
 *  the one printed beside it, else by the country (printed.ts `currencyIn`), else left open. One in capitals only counts in
 *  capitals, since in small letters it is a word or a unit somewhere. Left out on purpose: forms that are everyday words or
 *  units beside numbers ("din", "den", "man", "esc", "le", "nu", "ks" for pieces), and units that aren't in ISO 4217 (the toman, which is
 *  ten rials). A lone letter ("R", "P", "K", "B", "L") is known only from the runtime, and never settles anything by itself. */
export const SHORT_FORMS: Readonly<Record<string, readonly string[]>> = {
  // Europe
  BAM: ["KM", "КМ"], BGN: ["лв", "lv"], BYN: ["Br", "руб", "бел. руб"], CHF: ["SFr", "SFr.", "Fr", "Frs", "Fr.", "sFr"], CZK: ["Kč", "Kčs"],
  DKK: ["kr", "dkr"], EUR: ["€", "euro", "euros"], GEL: ["₾", "ლ"], HUF: ["Ft"], ISK: ["kr", "ikr"], MDL: ["lei", "leu"], MKD: ["ден"], NOK: ["kr", "nkr"], PLN: ["zł", "zl", "zlotych", "złotych"],
  RON: ["lei", "leu"], RSD: ["дин"], RUB: ["₽", "руб", "р."], SEK: ["kr", "skr"], TRY: ["₺", "TL", "tl"], UAH: ["₴", "грн", "hrn"], GBP: ["£", "GB£", "UK£"], ALL: ["lekë"],
  // The Middle East and North Africa
  AED: ["Dhs", "Dh", "DHS", "د.إ", "درهم"], BHD: ["BD", "د.ب"], DZD: ["DA", "د.ج"], EGP: ["LE", "L.E", "L.E.", "E£", "ج.م", "جنيه"], ILS: ["₪", "NIS", "ש\"ח", "ש״ח", "שח"], IQD: ["د.ع"],
  IRR: ["﷼", "ریال", "Rls"], JOD: ["JD", "د.أ"], KWD: ["KD", "د.ك"], LBP: ["L£", "LL", "L.L.", "ل.ل"], LYD: ["LD", "د.ل"], MAD: ["Dh", "Dhs", "د.م", "د.م.", "درهم"],
  OMR: ["﷼", "R.O.", "ر.ع", "ر.ع.", "ريال"], QAR: ["﷼", "QR", "ر.ق", "ريال"], SAR: ["﷼", "SR", "S.R.", "ر.س", "ريال"], SDG: ["ج.س", "جنيه"], SYP: ["£S", "ل.س"], TND: ["DT", "د.ت"], YER: ["﷼", "ر.ي", "ريال"],
  // Africa south of the Sahara
  AOA: ["Kz"], BIF: ["FBu"], CDF: ["FC"], DJF: ["Fdj"], ETB: ["Br", "Birr", "ብር"], GHS: ["GH₵", "GHC", "GH¢", "₵"], GNF: ["FG"], KES: ["KSh", "KShs", "K.Sh", "Sh", "Shs"], KMF: ["CF", "FC"],
  MGA: ["Ar"], MUR: ["Rs"], MWK: ["MK"], MZN: ["MT", "MTn"], NGN: ["₦"], RWF: ["FRw", "RF"], SCR: ["Rs"], SOS: ["SoSh", "Sh", "Shs"], TZS: ["TSh", "TShs", "Sh", "Shs"], UGX: ["USh", "UShs", "Sh", "Shs"],
  XAF: ["FCFA", "F CFA", "CFA", "F.CFA", "Fr", "Frs"], XOF: ["FCFA", "F CFA", "CFA", "F.CFA", "Fr", "Frs"], ZMW: ["ZK"],
  // Asia and the Pacific
  AFN: ["Af", "Afs"], AMD: ["դր"], AZN: ["₼"], BDT: ["৳", "Tk", "টাকা"], BTN: ["Nu."], CNY: ["¥", "￥", "RMB", "CN¥", "元", "圆"], HKD: ["HK$", "元"], IDR: ["Rp"], INR: ["₹", "Rs", "रु", "रू", "ரூ", "రూ"], JPY: ["¥", "￥", "JP¥", "円"],
  KGS: ["сом"], KHR: ["៛"], KRW: ["₩", "원"], KZT: ["₸", "тг", "тнг"], LAK: ["₭"], LKR: ["Rs", "රු", "ரூ"], MMK: ["Kyat", "ကျပ်"], MNT: ["₮", "төг"], MVR: ["Rf", "MRf"], MYR: ["RM"], NPR: ["Rs", "रु", "रू"], PHP: ["₱"], PKR: ["Rs", "روپے"],
  SGD: ["S$"], THB: ["฿", "บาท"], TJS: ["сом", "смн"], TWD: ["NT$", "NTD", "元", "圓"], UZS: ["сум", "soʻm", "so'm"], VND: ["₫", "đ", "đồng", "VNĐ"], XPF: ["CFPF", "F CFP", "Fr", "Frs"],
  AUD: ["A$", "AU$"], FJD: ["FJ$"], NZD: ["NZ$"], SBD: ["SI$"], TOP: ["T$"], WST: ["WS$"], VUV: ["VT"], BND: ["B$"],
  // The Americas
  ARS: ["AR$"], AWG: ["Afl", "Afl.", "ƒ"], BBD: ["Bds$", "BBD$"], BMD: ["BD$"], BOB: ["Bs", "Bs."], BRL: ["R$"], BSD: ["B$"], BZD: ["BZ$"], CAD: ["C$", "CA$", "CAN$", "CDN$"], CLP: ["CL$", "CLP$"], COP: ["COL$", "COP$"], CRC: ["₡"], CUP: ["CU$"],
  DOP: ["RD$"], GTQ: ["Q"], GYD: ["G$", "GY$"], HNL: ["Lps", "Lps."], HTG: ["Gde", "Gdes"], JMD: ["J$", "JA$"], KYD: ["CI$", "KY$"], MXN: ["MX$", "Mex$", "MXN$"], NIO: ["C$"], PAB: ["B/.", "B/"], PEN: ["S/", "S/."], PYG: ["₲", "Gs", "Gs."],
  SRD: ["Sr$"], TTD: ["TT$"], USD: ["US$", "U$S", "USD$", "$US"], UYU: ["$U", "UY$"], VES: ["Bs", "Bs.", "Bs.S", "Bs.D"], XCD: ["EC$"], XCG: ["Cg", "Cg."], LRD: ["LD$", "L$"], NAD: ["N$"],
};
/** Which of several currencies the whole world reads a form as, unless the content says it is from another's country. */
export const USUAL: Readonly<Record<string, string>> = { lei: "RON", leu: "RON", "руб": "RUB" };
/** The countries of a currency whose code doesn't begin with theirs. */
export const USED_IN: Readonly<Record<string, readonly string[]>> = {
  AUD: ["KI", "NR", "TV"], CHF: ["LI"], DKK: ["FO", "GL"], ILS: ["PS"], MAD: ["EH"], NOK: ["SJ"], NZD: ["CK", "NU", "TK"], XCD: ["AG", "AI", "DM", "GD", "KN", "LC", "MS", "VC"], XCG: ["CW", "SX"],
  XAF: ["CF", "CG", "CM", "GA", "GQ", "TD"], XOF: ["BF", "BJ", "CI", "GW", "ML", "NE", "SN", "TG"], XPF: ["NC", "PF", "WF"],
};
/** In ISO 4217, and not yet in every runtime's list. */
export const NEWER = ["SLE", "VED", "XCG", "ZWG"];
