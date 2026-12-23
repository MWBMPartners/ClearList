// What the phone's own model makes of the made-up people's lists, and what that does for filing. Free, and nothing leaves this Mac:
//   node supabase/eval/live/describe.mjs --images <folder> --out <run folder> [--words <file>]
// It needs macOS 26 with Apple Intelligence turned on, and says so if it isn't. The people are the ones the rules are tuned on: the
// run's own, i-second, i-third and others.json's. Never aside.json's or a held-out one.
// It writes `<run folder>/described.json` (what was kept) and `described.jsonl` (all of it), then files the run again without and with
// those words (refile.mjs). --words <file>: puts words that are already there, such as about-words.json, through the check on the
// model's answers instead, which needs no model.
import { spawnSync } from "node:child_process";
import { readFile, writeFile } from "node:fs/promises";
import { join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { ACCOUNTS } from "../images/accounts.mjs";
import { accountsOf } from "./from-bank.mjs";
import { flag } from "./server.mjs";

const TUNING = ["i-second", "i-third"];
const argv = process.argv.slice(2), images = resolve(flag(argv, "images")), out = resolve(flag(argv, "out"));
const json = async (path) => JSON.parse(await readFile(path, "utf8")), given = flag(argv, "words") ? await json(flag(argv, "words")) : null;
const tool = (args, input = "") => {
  const r = spawnSync("bash", [fileURLToPath(new URL("../../../ios/scripts/describe-lists.sh", import.meta.url)), ...args], { input, encoding: "utf8", maxBuffer: 1 << 28, stdio: ["pipe", "pipe", "inherit"] });
  if (r.status !== 0) throw new Error("the Swift tool didn't build or run");
  return r.stdout.trim();
};

const state = given ? "ready" : tool(["--state"]);
if (state !== "ready") {
  console.error(`The on-device model can't run here: ${state}. ${state === "switchedOff" ? "Turn on Apple Intelligence in System Settings, wait for it to download, and run this again." : ""}`);
  process.exit(1);
}
const people = [(await json(join(images, "accounts.json"))).people[0], ...TUNING.map((id) => accountsOf(ACCOUNTS.find((a) => a.id === id)).people[0]),
  ...(await json(new URL("others.json", import.meta.url))).people.map((p) => ({ locale: p.language, ...p }))];
const rows = people.flatMap((p) => p.lists.filter((l) => !l.archived && !["group", "template"].includes(l.kind)).map((l) => ({
  key: `${p.key}/${l.key}`, name: l.name, kind: l.type ?? "general", locale: p.locale ?? "en_GB",
  items: (l.items ?? []).filter((i) => !i.is_checked).map((i) => typeof i === "string" ? i : i.name), words: given?.[`${p.key}/${l.key}`],
}))).filter((r) => !given || r.words);
const answers = tool([], rows.map((r) => JSON.stringify(r)).join("\n") + "\n").split("\n").map((l) => JSON.parse(l));
await writeFile(join(out, "described.jsonl"), answers.map((a) => JSON.stringify(a)).join("\n") + "\n");
await writeFile(join(out, "described.json"), JSON.stringify(Object.fromEntries(answers.filter((a) => a.words).map((a) => [a.key, a.words])), null, 1));
const why = {}, asked = answers.filter((a) => a.said), times = asked.map((a) => a.ms).sort((a, b) => a - b);
for (const a of answers) why[a.skipped ?? "described"] = (why[a.skipped ?? "described"] ?? 0) + 1;
console.log(`lists ${answers.length}: ${Object.entries(why).map(([k, n]) => `${k} ${n}`).join(", ")}; words said ${asked.reduce((n, a) => n + a.said.length, 0)}, kept ${asked.reduce((n, a) => n + (a.words?.length ?? 0), 0)}; lines kept ${answers.filter((a) => a.line).length}${given ? "" : `; middle time ${times[times.length >> 1] ?? 0} ms, longest ${times.at(-1) ?? 0} ms`}`);
for (const [label, more] of [["without", []], ["with", ["--about", join(out, "described.json")]]]) {
  console.log(`\n${label}:`);
  spawnSync(process.execPath, [fileURLToPath(new URL("refile.mjs", import.meta.url)), "--images", images, "--out", out, "--account", TUNING.join(","), "--others", "--translate", ...more], { stdio: "inherit" });
}
