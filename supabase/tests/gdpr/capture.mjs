// Helpers for the GDPR log and third-party tests: console capture, a canary-laden string, a secret detector, and the
// ratchet assertion. Not a test file itself.
import assert from "node:assert/strict";
import { PERSONAS } from "./personas.mjs";
import { describe, findLeaks } from "./scan.mjs";

/** Every value of [personaIDs] (default all), joined: any of it showing up in output is a leak. */
export const everything = (personaIDs) => PERSONAS.filter(p => !personaIDs || personaIDs.includes(p.id))
  .flatMap(p => p.canaries.map(c => c.value)).join(" ; ");
export const ava = PERSONAS[0];
export const AVA_NAME = ava.displayName;
export const AVA_EMAIL = ava.canaries.find(c => c.kind === "email").value;
export const AVA_ALL = everything(["ava"]);

/** Console output of [fn] ([log, error, warn, info, debug]), one string per call, and what [fn] returned. */
export async function captureConsole(fn) {
  const lines = [];
  const names = ["log", "error", "warn", "info", "debug"];
  const real = names.map(n => [n, console[n]]);
  for (const n of names) console[n] = (...a) => { lines.push(a.map(x => typeof x === "string" ? x : x instanceof Error ? `${x.name}: ${x.message}\n${x.stack}` : JSON.stringify(x)).join(" ")); };
  try { return { result: await fn(), lines }; } finally { for (const [n, f] of real) console[n] = f; }
}

/** Shapes of credentials that must never be printed or sent where they are not needed. */
export const SECRET_SHAPES = [
  [/eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{4,}/, "a JWT"],
  [/\bBearer\s+\S{6,}/i, "a bearer credential"],
  [/sk-ant-[A-Za-z0-9_-]+/, "an Anthropic key"],
  [/-----BEGIN [A-Z ]*PRIVATE KEY/, "a private key"],
  [/\b[0-9a-f]{64}\b/, "a 64-hex push token or secret"],
  [/\bAIza[0-9A-Za-z_-]{20,}/, "a Google API key"],
];

/** Two devices' end-to-end push keys (docs/gdpr/PUSH_E2E.md: standard base64 of 32 bytes), fixed so a scan can find them. */
export const PUSH_TEST_KEYS = ["Pu5hK3yT3st0nlyAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", "Pu5hK3yT3st0nlyBBBBBBBBBBBBBBBBBBBBBBBBBBBA="];

/** The credentials the drivers hand the handlers; none may appear in any log line. */
export const KNOWN_SECRETS = ["test-only", "bob-session", "s3cret", "capture-key-secret", "test-cache-key-secret", "fcm-token", ...PUSH_TEST_KEYS,
  // The keys' distinctive stem, so a key cut or re-encoded in part is caught too.
  "Pu5hK3yT3st0nly"];

/** What [text] leaks: canary pairs ("ava/email"), secret shapes and known secret values. */
export function leaksIn(text, { secretShapes = true } = {}) {
  const out = findLeaks(text).leaks.map(l => `${l.persona}/${l.kind}`);
  if (secretShapes) {
    for (const [re, what] of SECRET_SHAPES) if (re.test(text)) out.push(`secret:${what}`);
    for (const s of KNOWN_SECRETS) if (text.includes(s)) out.push(`secret:${s}`);
  }
  return out;
}

/**
 * The ratchet: [found] (a Set of "where: what") against [known]. A new entry fails; a listed entry that is no longer
 * found fails with a note to remove it.
 */
export function ratchet(found, known, label) {
  const f = new Set(found), k = new Set(known);
  const added = [...f].filter(x => !k.has(x)).sort();
  const fixed = [...k].filter(x => !f.has(x)).sort();
  assert.deepEqual(added, [], `${label}: new leaks (fix them, or add to KNOWN_LEAKS with a finding):\n  ${added.join("\n  ")}`);
  assert.deepEqual(fixed, [], `${label}: fixed, remove from KNOWN_LEAKS:\n  ${fixed.join("\n  ")}`);
}

export { describe, findLeaks };
