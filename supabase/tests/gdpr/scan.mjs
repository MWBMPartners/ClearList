// Finds persona canaries (personas.mjs) in anything that leaves our control boundary: a request body, a log line,
// a push payload, a database row. Not a test file itself.
//
// It errs towards reporting: a false hit is a test to look at, a missed hit is a leak shipped. Long base64 runs
// (an image or PDF going to a provider) can't be read here; they are counted as `opaque` and left to the device-side
// checks.

import { CANARIES } from "./personas.mjs";

const fold = s => s.normalize("NFKD").replace(/\p{M}/gu, "").toLowerCase().replace(/\s+/g, " ");
const alnum = s => s.normalize("NFKD").replace(/\p{M}/gu, "").toUpperCase().replace(/[^A-Z0-9]/g, "");
const BASE64 = /[A-Za-z0-9+/]{200,}={0,2}/g;
// A run of digits joined by at most three separators (spaces, dots, dashes, slashes, brackets, plus).
const DIGIT_RUN = /\d(?:[\s().\-–—/+]{0,3}\d)*/g;

/** The text to scan: strings as they are, anything else as JSON. */
function asText(value) {
  if (typeof value === "string") return value;
  if (value instanceof Uint8Array) return new TextDecoder().decode(value);
  return JSON.stringify(value) ?? "";
}

/** [text] with base64 runs taken out, and how many there were. */
function withoutOpaque(text) {
  let opaque = 0;
  const rest = text.replace(BASE64, () => { opaque += 1; return " "; });
  return { rest, opaque };
}

/** Every window of [min] digits of [digits] (all of it when shorter). */
function windows(digits, min) {
  const n = Math.min(min, digits.length);
  const out = new Set();
  for (let i = 0; i + n <= digits.length; i += 1) out.add(digits.slice(i, i + n));
  return [...out];
}

/** Whether [canary] (or one of its variants) appears in [text]. */
export function hits(canary, text) {
  const forms = [canary.value, ...(canary.variants ?? [])];
  switch (canary.match) {
    case "text": {
      const t = fold(text);
      return forms.some(f => t.includes(fold(f)));
    }
    case "alnum": {
      const t = alnum(text);
      return forms.some(f => t.includes(alnum(f)));
    }
    case "digits": {
      const runs = (text.match(DIGIT_RUN) ?? []).map(r => r.replace(/\D/g, ""));
      return forms.some(f => {
        let d = f.replace(/\D/g, "");
        // A phone's national number without its country code or trunk zero, so +44 7700… and 07700… both match.
        if (canary.kind === "phone") d = d.replace(/^(?:44|353|34|1|49|0)/, "");
        const min = canary.min ?? 8;
        return windows(d, min).some(w => runs.some(r => r.includes(w)));
      });
    }
    default:
      throw new Error(`unknown match ${canary.match}`);
  }
}

/**
 * Every canary found in [value] (a string, bytes or anything JSON can carry), as
 * {persona, kind, value, special}; plus `opaque`, the number of base64 runs skipped.
 * [only] limits the scan to some personas (ids) or kinds.
 */
export function findLeaks(value, { personas, kinds, canaries = CANARIES } = {}) {
  const { rest, opaque } = withoutOpaque(asText(value));
  const leaks = canaries
    .filter(c => (!personas || personas.includes(c.persona)) && (!kinds || kinds.includes(c.kind)))
    .filter(c => hits(c, rest))
    .map(c => ({ persona: c.persona, kind: c.kind, value: c.value, special: !!c.special }));
  return { leaks, opaque };
}

/** A one-line summary of [leaks] for an assertion message: "ava/email, ava/phone". */
export function describe(leaks) {
  return leaks.map(l => `${l.persona}/${l.kind}`).join(", ");
}
