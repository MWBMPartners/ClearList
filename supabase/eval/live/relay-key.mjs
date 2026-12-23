// The relay's key pair and what it signs (functions/ai-test-relay/README.md). Only this Mac has the private key.

import { createHash, createPrivateKey, generateKeyPairSync, sign } from "node:crypto";
import { readFileSync, statSync } from "node:fs";
import { join } from "node:path";
import { HEADERS, LIMITS, signedBytes } from "../../functions/ai-test-relay/handler.ts";
import { ASSISTANT_SCHEMA, ASSISTANT_SYSTEM } from "../../functions/_shared/ai/assistant.ts";
import { PURPOSES } from "../../functions/_shared/ai/purposes.ts";
import { MAX_OUTPUT_TOKENS, SYSTEM_PROMPTS } from "../../functions/_shared/inbox/prompts.ts";
import { SCHEMAS } from "../../functions/_shared/inbox/schemas.ts";
import { menuPrompt } from "./menu.mjs";
import { HOME } from "./spend.mjs";

export const KEY_FILE = join(HOME, "relay-key.json");
const hash = (s) => createHash("sha256").update(s).digest("hex");
/** A request is good for this long: less than the relay's own limit, so that the two clocks may differ a little. */
const GOOD_FOR_S = 180;

/** The prompts the inbox sends in this checkout, as hashes: another branch's prompts need another build. `menu`: with the menu
 *  test's. `ask`: Ask's one prompt and none of the inbox's. */
export const allowedPrompts = ({ menu = false, ask = false } = {}) => ask
  ? [{ system: hash(ASSISTANT_SYSTEM), schema: hash(JSON.stringify(ASSISTANT_SCHEMA)), maxTokens: PURPOSES["assistant.command"].maxOutputTokens }]
  : [...Object.keys(SYSTEM_PROMPTS).map((task) => ({
    system: hash(SYSTEM_PROMPTS[task]), schema: hash(JSON.stringify(SCHEMAS[task])), maxTokens: MAX_OUTPUT_TOKENS[task],
  })), ...(menu ? [menuPrompt()] : [])];

export const NOTHING = { key: "", until: "1970-01-01T00:00:00Z", calls: 0, prompts: [] };
export const allowedSource = ({ key, until, calls, prompts }) => `// Written by supabase/eval/live/relay-build.mjs just before a deploy, and put back after it. As committed it allows nothing.
// \`key\` is the public half of the bench's key pair: it checks a signature and can't make one.
export type Allowed = { key: string; until: string; calls: number; prompts: readonly { system: string; schema: string; maxTokens: number }[] };
export const ALLOWED: Allowed = {
  key: ${JSON.stringify(key)}, until: ${JSON.stringify(until)}, calls: ${calls},
  prompts: [${prompts.length ? `\n${prompts.map((p) => `    { system: ${JSON.stringify(p.system)}, schema: ${JSON.stringify(p.schema)}, maxTokens: ${p.maxTokens} },\n`).join("")}  ` : ""}],
};
`;

/** A new key pair: { allowed, file }, the function's list and what the bench keeps. */
export function build({ hours = 24, calls = LIMITS.calls, menu = false, ask = false, now = Date.now() } = {}) {
  const { publicKey, privateKey } = generateKeyPairSync("ed25519"), prompts = allowedPrompts({ menu, ask });
  const allowed = { key: publicKey.export({ format: "jwk" }).x, until: new Date(now + hours * 3_600_000).toISOString(), calls, prompts };
  return { allowed, file: { v: 1, privateKey: privateKey.export({ format: "pem", type: "pkcs8" }), until: allowed.until, calls, prompts: hash(JSON.stringify(prompts)) } };
}

/** signer(run) → (number, body text) → the request's headers. It refuses what the relay would refuse for its build or its number. */
export function openSigner({ path = KEY_FILE, now = () => Date.now() } = {}) {
  let text;
  try { text = readFileSync(path, "utf8"); } catch { throw new Error("there is no key for the relay: run relay-build.mjs"); }
  if (statSync(path).mode & 0o077) throw new Error("the relay's key can be read by others: chmod 600 it, or build again");
  const file = JSON.parse(text), key = createPrivateKey(file.privateKey);
  if (![{}, { menu: true }, { ask: true }].some((which) => file.prompts === hash(JSON.stringify(allowedPrompts(which))))) throw new Error("the relay was built from other prompts than this checkout's: build and deploy it again");
  if (!(now() < Date.parse(file.until))) throw new Error("the relay's end date is over: build and deploy it again");
  return (run) => (number, body) => {
    const call = `${run}.${number}.${Math.floor(now() / 1000) + GOOD_FOR_S}`;
    return { [HEADERS.call]: call, [HEADERS.signature]: sign(null, signedBytes(call, Buffer.from(body)), key).toString("base64url") };
  };
}
