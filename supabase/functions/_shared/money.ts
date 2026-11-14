/** ISO 4217 minor-unit maths shared by link-preview, parse-receipt (bill mode) and list-notify (settlement alerts). */

export const NO_MINOR_UNIT = new Set("XAG XAU XBA XBB XBC XBD XDR XPD XPT XSU XTS XUA XXX".split(" "));
const EXPONENTS: Record<string, number> = {};
for (const c of "BIF CLP DJF GNF ISK JPY KMF KRW PYG RWF UGX UYI VND VUV XAF XOF XPF".split(" ")) EXPONENTS[c] = 0;
for (const c of "BHD IQD JOD KWD LYD OMR TND".split(" ")) EXPONENTS[c] = 3;
for (const c of "CLF UYW".split(" ")) EXPONENTS[c] = 4;

/** ISO 4217 minor-unit exponent (not CLDR's digits). */
export function exponent(currency: string): number {
  return Object.hasOwn(EXPONENTS, currency) ? EXPONENTS[currency] : 2;
}

let supported: Set<string> | null = null;
export function knownCurrency(code: string): boolean {
  supported ??= new Set((Intl as unknown as { supportedValuesOf(key: string): string[] }).supportedValuesOf("currency"));
  return supported.has(code);
}

/**
 * [minor] minor units of [currency] as an alert shows them, with ISO 4217's exponent (not CLDR's digits) in British
 * English, as the apps' MinorUnits.text reads in en_GB: "£23.40", "€10.00", "US$5.00", "JP¥4,953", "KWD 1.234". A code
 * Intl refuses, or one whose sign is the generic "¤" (XXX), is written before the number with a no-break space, as
 * Intl writes every other code without a sign: "XXX 0.01", like "ISK 1". [minor] is at most 2 × 10¹⁰ (20 rows of
 * 10⁹), so the division is exact to the digits shown.
 */
export function moneyText(minor: number, currency: string): string {
  const e = exponent(currency);
  const digits = { minimumFractionDigits: e, maximumFractionDigits: e };
  const value = minor / 10 ** e;
  try {
    const text = new Intl.NumberFormat("en-GB", { style: "currency", currency, ...digits }).format(value);
    if (!text.includes("¤")) return text;
  } catch {
    // A code Intl refuses: written as the code, below.
  }
  return `${currency} ${new Intl.NumberFormat("en-GB", digits).format(value)}`;
}

/** "int.frac" decimal digits to minor units at exponent [e], rounding half up beyond it. */
export function decimalToMinor(text: string, e: number): bigint {
  const [whole, fraction = ""] = text.split(".");
  let amount = BigInt(whole + fraction.slice(0, e).padEnd(e, "0"));
  if (fraction.length > e && fraction[e] >= "5") amount += 1n;
  return amount;
}

/** An uppercased 3-letter ISO 4217 code with a minor unit that Intl knows, else null (bill and booking replies). */
export function validCurrency(value: unknown): string | null {
  if (typeof value !== "string") return null;
  const code = value.trim().toUpperCase();
  return /^[A-Z]{3}$/.test(code) && !NO_MINOR_UNIT.has(code) && knownCurrency(code) ? code : null;
}
