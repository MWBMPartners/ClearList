import { spawnSync } from "node:child_process";
import { cpSync, readFileSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { ownerInBrackets } from "./check-no-drafts.mjs";

const web = join(dirname(fileURLToPath(import.meta.url)), "..");
const placeholder = "[POSTAL ADDRESS — owner to supply]";

/** Copy web/ to a temp dir, inject the placeholder, and run the real build there. */
export function draftCheckFailsOnRealBuild() {
  const root = join(tmpdir(), `clearlist-draft-${process.pid}-${Date.now()}`);
  const env = { ...process.env };
  delete env.VITE_SHOW_DRAFT_POLICY;
  try {
    cpSync(web, root, {
      recursive: true,
      filter: (src) => {
        const rel = src.slice(web.length);
        return rel !== "/node_modules" && !rel.startsWith("/node_modules/") && rel !== "/dist" && !rel.startsWith("/dist/");
      },
    });
    symlinkSync(join(web, "node_modules"), join(root, "node_modules"), "dir");
    const entry = join(root, "src/main.tsx");
    writeFileSync(entry, `${readFileSync(entry, "utf8")}\ndocument.documentElement.dataset.clearlistDraftProbe = ${JSON.stringify(placeholder)};\n`);
    const build = spawnSync("npm", ["run", "build"], { cwd: root, env, encoding: "utf8" });
    const output = `${build.stdout ?? ""}\n${build.stderr ?? ""}`;
    return { status: build.status, detected: output.includes("Draft policy wording is in the build output"), output };
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
}

export function placeholderShape() {
  return {
    matches: ownerInBrackets.test(placeholder),
    ignoresMinifiedAccess: ownerInBrackets.test("return[t.owner,e]") || ownerInBrackets.test("n[e.owner]"),
  };
}
