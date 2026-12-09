import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { spawnSync } from "node:child_process";

export function hostKey(name) {
  const dir = mkdtempSync(join(tmpdir(), "clearlist-hostkey-"));
  try {
    const file = join(dir, "key");
    const generated = spawnSync("ssh-keygen", ["-t", "ed25519", "-f", file, "-N", "", "-q"]);
    if (generated.status !== 0) throw new Error("ssh-keygen could not create a test host key.");
    const pub = readFileSync(`${file}.pub`, "utf8").trim().split(" ").slice(0, 2).join(" ");
    return { line: `${name} ${pub}`, priv: readFileSync(file, "utf8") };
  } finally { rmSync(dir, { recursive: true, force: true }); }
}

export function outputDir(files) {
  const entries = files === undefined ? { "index.html": "<div id=\"root\"></div>", "404.html": "missing" } : files;
  const dir = mkdtempSync(join(tmpdir(), "clearlist-dist-"));
  for (const [name, body] of Object.entries(entries)) writeFileSync(join(dir, name), body);
  return dir;
}

export function removeDir(dir) {
  rmSync(dir, { recursive: true, force: true });
}
