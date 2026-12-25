// Every model the app calls is the newest Haiku or the newest Sonnet, named once with its price (_shared/inbox/cost.ts).
// The owner, 22 December 2026: Haiku first, Sonnet when that isn't sure enough, always the latest versions. When Anthropic
// releases a new one: change the two constants and the catalog there (the claude-api skill has ids, prices and what changed),
// the two constants in the apps, and LATEST here; re-record ai-inbox-wire.json.
import { test } from "node:test";
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { readFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { PURPOSES } from "../functions/_shared/ai/purposes.ts";
import { DEFAULT_MODEL_CONFIG, MODEL_CATALOG, SECOND_MODEL, SMALL_MODEL, STRONG_MODEL } from "../functions/_shared/inbox/cost.ts";
import { MODEL as RECEIPT_MODEL } from "../functions/parse-receipt/anthropic.ts";
import { MODEL as TRIP_MODEL } from "../functions/trip-ai/limits.ts";

const LATEST = { haiku: "claude-haiku-5-5", sonnet: "claude-sonnet-5-6" };
const root = fileURLToPath(new URL("../../", import.meta.url));

test("Haiku does every reading for now, Sonnet is the second reading waiting to be turned on, each the newest there is", () => {
  assert.deepEqual([SMALL_MODEL, STRONG_MODEL], [LATEST.haiku, LATEST.sonnet]);
  assert.deepEqual(DEFAULT_MODEL_CONFIG, { classify: SMALL_MODEL, extract: SMALL_MODEL, escalate: null });
  assert.equal(SECOND_MODEL, null);
  // What a list is for, and a recipe's pictures, are only ever read by Haiku: that is what the owner approved.
  for (const [name, p] of Object.entries(PURPOSES)) assert.deepEqual(p.models.slice(0, 2), ["lists.about", "recipe.read"].includes(name) ? [SMALL_MODEL] : [SMALL_MODEL, STRONG_MODEL], name);
  assert.ok(MODEL_CATALOG[STRONG_MODEL].rank > MODEL_CATALOG[SMALL_MODEL].rank);
  const strongest = Object.values(MODEL_CATALOG).filter((m) => m.selectable).sort((a, b) => b.rank - a.rank)[0];
  assert.equal(strongest.id, STRONG_MODEL);
  for (const p of Object.values(PURPOSES)) assert.equal(p.second, null);
  assert.deepEqual([RECEIPT_MODEL, TRIP_MODEL], [SMALL_MODEL, SMALL_MODEL]);
});

test("no shipped code names another model, or names one outside the places that hold them", async () => {
  const files = execFileSync("git", ["-C", root, "ls-files", "-z", "--", "supabase/functions", "ios", "android", "web", ":!*Tests/*", ":!*/src/test/*", ":!*/src/androidTest/*", ":!*.md"], { encoding: "utf8", maxBuffer: 1 << 26 })
    .split("\0").filter((f) => /\.(?:ts|swift|kt|kts|js|mjs|tsx|html|xcstrings|strings|xml|json|plist)$/.test(f));
  assert.ok(files.length > 500);
  const named = new Map();
  await Promise.all(files.map(async (f) => {
    const ids = (await readFile(root + f, "utf8").catch(() => "")).match(/claude-(?:haiku|sonnet|opus|fable)-\d[\w.-]*/g);
    if (ids) named.set(f, [...new Set(ids)]);
  }));
  const home = "supabase/functions/_shared/inbox/cost.ts";
  assert.ok(named.has(home));
  named.delete(home);
  // The person's own Anthropic key: the apps call the API themselves.
  const apps = ["android/core/network/src/main/kotlin/com/mwbm/clearlist/core/network/AnthropicReceipts.kt", "ios/Clearlist/ServicesClaudeReceiptService.swift"];
  for (const f of apps) assert.ok(named.has(f), f);
  for (const [f, ids] of named) {
    assert.ok(apps.includes(f), `${f} names a model: import it from cost.ts`);
    for (const id of ids) assert.ok(Object.values(LATEST).includes(id), `${f}: ${id} isn't the newest`);
  }
});
