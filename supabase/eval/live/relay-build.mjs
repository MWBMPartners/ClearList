// Prepares one deployment of the temporary relay (functions/ai-test-relay/README.md):
//   node supabase/eval/live/relay-build.mjs [--hours 24] [--calls 3000] [--menu | --ask]   makes a key pair, and writes the list for the function (--ask: Ask's prompt alone)
//   node supabase/eval/live/relay-build.mjs --off                         puts the committed, empty list back, deletes the key
// The private key goes to ~/.clearlist-live-test/relay-key.json, readable by this user only, and never to the screen, the
// function or the repository. The function gets the public key, the end date and the prompts. Nothing is deployed.

import { chmod, mkdir, realpath, rm, writeFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { LIMITS } from "../../functions/ai-test-relay/handler.ts";
import { allowedSource, build, KEY_FILE, NOTHING } from "./relay-key.mjs";
import { flag } from "./server.mjs";
import { HOME } from "./spend.mjs";

const LIST = new URL("../../functions/ai-test-relay/allowed.ts", import.meta.url);
/** Longer than this and the relay is no longer temporary. */
const MAX_HOURS = 72;
async function main(argv) {
  if (argv.includes("--off")) {
    await writeFile(LIST, allowedSource(NOTHING));
    await rm(KEY_FILE, { force: true });
    console.log("The list is empty again and the private key is gone from this Mac.");
    return 0;
  }
  const hours = Number(flag(argv, "hours", 24)), calls = Number(flag(argv, "calls", LIMITS.calls));
  if (!(hours > 0 && hours <= MAX_HOURS) || !(Number.isInteger(calls) && calls > 0 && calls <= LIMITS.calls)) { console.error(`relay-build.mjs [--hours 1-${MAX_HOURS}] [--calls 1-${LIMITS.calls}] [--menu | --ask] | --off`); return 2; }
  const { allowed, file } = build({ hours, calls, menu: argv.includes("--menu"), ask: argv.includes("--ask") });
  await mkdir(HOME, { recursive: true, mode: 0o700 });
  // Removed first, so that it is made anew with its own permissions.
  await rm(KEY_FILE, { force: true });
  await writeFile(KEY_FILE, JSON.stringify(file), { mode: 0o600, flag: "wx" });
  await chmod(KEY_FILE, 0o600);
  await writeFile(LIST, allowedSource(allowed));
  console.log(`${allowed.prompts.length} prompts, ${calls} calls, until ${allowed.until}.\nFor the function: ${fileURLToPath(LIST)}\nThe private key, for the bench only: ${KEY_FILE}\nNext: functions/ai-test-relay/README.md, step 2.`);
  return 0;
}

if (process.argv[1] && await realpath(process.argv[1]) === fileURLToPath(import.meta.url)) process.exitCode = await main(process.argv.slice(2));
