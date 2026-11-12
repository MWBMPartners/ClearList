/** ISO 4217 minor-unit maths shared by link-preview and parse-receipt (bill mode). */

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

/** "int.frac" decimal digits to minor units at exponent [e], rounding half up beyond it. */
export function decimalToMinor(text: string, e: number): bigint {
  const [whole, fraction = ""] = text.split(".");
  let amount = BigInt(whole + fraction.slice(0, e).padEnd(e, "0"));
  if (fraction.length > e && fraction[e] >= "5") amount += 1n;
  return amount;
}
