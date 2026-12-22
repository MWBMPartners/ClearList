// Prepares one deployment of the temporary relay (functions/ai-test-relay/README.md):
//   node supabase/eval/live/relay-build.mjs --hours 24 [--calls 3000]    writes the list, the secrets and the counter's SQL
//   node supabase/eval/live/relay-build.mjs --off                        puts the committed, empty list back
// The secrets go to ~/.clearlist-live-test, readable by this user only, and never to the screen. Nothing is deployed.

import { randomBytes } from "node:crypto";
import { chmod, mkdir, readFile, realpath, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { hexHash } from "../../functions/ai-test-relay/handler.ts";
import { MAX_OUTPUT_TOKENS, SYSTEM_PROMPTS } from "../../functions/_shared/inbox/prompts.ts";
import { SCHEMAS } from "../../functions/_shared/inbox/schemas.ts";
import { flag } from "./server.mjs";
import { HOME } from "./spend.mjs";

const RELAY = new URL("../../functions/ai-test-relay/", import.meta.url);
/** Longer than this and the relay is no longer temporary. */
const MAX_HOURS = 72;

/** The prompts the inbox sends in this checkout, as hashes: another branch's prompts need another build. */
export const allowedPrompts = () => Promise.all(Object.keys(SYSTEM_PROMPTS).map(async (task) => ({
  system: await hexHash(SYSTEM_PROMPTS[task]), schema: await hexHash(JSON.stringify(SCHEMAS[task])), maxTokens: MAX_OUTPUT_TOKENS[task],
})));

export const allowedSource = (until, prompts) => `// Written by supabase/eval/live/relay-build.mjs just before a deploy, and put back after it. As committed it allows nothing.
export type Allowed = { until: string; prompts: readonly { system: string; schema: string; maxTokens: number }[] };
export const ALLOWED: Allowed = { until: ${JSON.stringify(until)}, prompts: [${prompts.length ? `\n${prompts.map((p) => `  { system: ${JSON.stringify(p.system)}, schema: ${JSON.stringify(p.schema)}, maxTokens: ${p.maxTokens} },\n`).join("")}` : ""}] };
`;

export const counterSql = async ({ secret, until, calls }) => (await readFile(new URL("counter.sql", RELAY), "utf8"))
  .replace("'<secret_sha256>'", `'${await hexHash(secret)}'`).replace("'<until>'", `'${until}'`).replace("<max_calls>", String(calls));

async function main(argv) {
  const list = new URL("allowed.ts", RELAY), files = { secrets: join(HOME, "relay-secrets.env"), runner: join(HOME, "relay-runner.env"), sql: join(HOME, "relay-counter.sql") };
  if (argv.includes("--off")) {
    await writeFile(list, allowedSource("1970-01-01T00:00:00Z", []));
    for (const f of Object.values(files)) await rm(f, { force: true });
    console.log("The list is empty again and the secrets are gone from this Mac.");
    return 0;
  }
  const hours = Number(flag(argv, "hours")), calls = Number(flag(argv, "calls", 3000));
  if (!(hours > 0 && hours <= MAX_HOURS) || !(Number.isInteger(calls) && calls > 0 && calls <= 10_000)) { console.error(`relay-build.mjs --hours 1-${MAX_HOURS} [--calls 1-10000] | --off`); return 2; }
  const until = new Date(Date.now() + hours * 3_600_000).toISOString(), token = randomBytes(32).toString("base64url"), secret = randomBytes(32).toString("base64url");
  await mkdir(HOME, { recursive: true, mode: 0o700 });
  const keep = async (file, text) => { await writeFile(file, text, { mode: 0o600 }); await chmod(file, 0o600); };
  await keep(files.secrets, `AI_TEST_RELAY_TOKEN=${token}\nAI_TEST_RELAY_COUNTER=${secret}\n`);
  await keep(files.runner, `CLEARLIST_RELAY_TOKEN=${token}\n`);
  await keep(files.sql, await counterSql({ secret, until, calls }));
  const prompts = await allowedPrompts();
  await writeFile(list, allowedSource(until, prompts));
  console.log(`${prompts.length} prompts, ${calls} calls, until ${until}.\nWritten: ${fileURLToPath(list)}\n${Object.values(files).join("\n")}\nNext: functions/ai-test-relay/README.md, step 2.`);
  return 0;
}

if (process.argv[1] && await realpath(process.argv[1]) === fileURLToPath(import.meta.url)) process.exitCode = await main(process.argv.slice(2));
