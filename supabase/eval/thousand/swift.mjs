// The phone's own filing rules built into a tool for combined.mjs, curve.mjs and real.mjs, once for each content of its sources.
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { HOME } from "../live/spend.mjs";

const here = (p) => fileURLToPath(new URL(p, import.meta.url));

/** The program `<prefix>-<digest>`: check-filing-learning.sh's files and Filing.swift. With `own`, a Swift file beside this one
 *  that has the `main`, Filing.swift goes in as it is but for its own. */
export function swiftProgram(prefix, own) {
  const root = here("../../../ios/"), files = [...readFileSync(join(root, "scripts/check-filing-learning.sh"), "utf8").matchAll(/"\$ios_root\/(Clearlist\/\w+\.swift)"/g)].map((m) => join(root, m[1]));
  const filing = own ? readFileSync(here("Filing.swift"), "utf8").replace("@main\n", "") : "", digest = createHash("sha256").update(filing);
  const beside = here(own ?? "Filing.swift");
  for (const f of [...files, beside]) digest.update(readFileSync(f));
  const dir = join(HOME, "rules"), name = `${prefix}-${digest.digest("hex").slice(0, 16)}`, out = join(dir, name), copy = join(dir, `${name}.swift`);
  mkdirSync(dir, { recursive: true });
  if (!existsSync(out)) {
    if (own) writeFileSync(copy, filing);
    execFileSync("xcrun", ["swiftc", "-parse-as-library", "-swift-version", "5", "-default-isolation", "MainActor", "-O", "-module-cache-path", join(dir, "ModuleCache"), ...files, ...(own ? [copy] : []), beside, "-o", out], { stdio: ["ignore", "ignore", "inherit"] });
  }
  return out;
}
