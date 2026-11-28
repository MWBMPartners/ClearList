import { spawnSync } from "node:child_process";
import { readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { ownerInBrackets } from "./check-no-drafts.mjs";

const web = join(dirname(fileURLToPath(import.meta.url)), "..");
const placeholder = "[POSTAL ADDRESS — owner to supply]";

/** One real `npm run build` with the placeholder in the bundle. Restores the entry file. */
export function draftCheckFailsOnRealBuild() {
  const entry = join(web, "src/main.tsx");
  const original = readFileSync(entry, "utf8");
  const env = { ...process.env };
  delete env.VITE_SHOW_DRAFT_POLICY;
  try {
    writeFileSync(entry, `${original}\ndocument.documentElement.dataset.clearlistDraftProbe = ${JSON.stringify(placeholder)};\n`);
    const build = spawnSync("npm", ["run", "build"], { cwd: web, env, encoding: "utf8" });
    const output = `${build.stdout ?? ""}\n${build.stderr ?? ""}`;
    return { status: build.status, detected: output.includes("Draft policy wording is in the build output"), output };
  } finally {
    writeFileSync(entry, original);
  }
}

export function placeholderShape() {
  return {
    matches: ownerInBrackets.test(placeholder),
    ignoresMinifiedAccess: ownerInBrackets.test("return[t.owner,e]") || ownerInBrackets.test("n[e.owner]"),
  };
}
