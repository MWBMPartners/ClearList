// Fails the production build if unpublished policy wording was emitted.
// Draft copy is wrapped in DraftPolicy and omitted unless VITE_SHOW_DRAFT_POLICY=true.
import { readdir, readFile } from "node:fs/promises";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

if (process.env.VITE_SHOW_DRAFT_POLICY === "true") {
  console.log("check-no-drafts: skipped because VITE_SHOW_DRAFT_POLICY=true; draft wording is meant to be in this build.");
  process.exit(0);
}

const dist = fileURLToPath(new URL("../dist/", import.meta.url));

async function files(dir) {
  const found = [];
  for (const entry of await readdir(dir, { withFileTypes: true })) {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) found.push(...await files(path));
    else found.push(path);
  }
  return found;
}

// Placeholders such as "[POSTAL ADDRESS — owner to supply]", in either case.
// Minified JS also uses square brackets, so require the placeholder shape:
// no quotes or braces between the brackets.
const ownerInBrackets = /\[[a-z][^\]{"]*\bowner\b[^\]{"]*\]/i;

// Vite emits @supabase/supabase-js as its own chunk, assets/supabase-<hash>.js.
// That is the only vendor chunk this build produces. "to confirm" and DRAFT
// are checked on the app output (HTML, CSS, release-config.js, assets/index-*).
// The placeholder check still covers every file.
function isVendorChunk(path) {
  return /[/\\]supabase-[^/\\]+\.js$/.test(path);
}

const hits = [];
for (const path of await files(dist)) {
  const text = await readFile(path, "utf8");
  const vendor = isVendorChunk(path);
  if (ownerInBrackets.test(text) || (!vendor && (text.includes("to confirm") || /\bDRAFT\b/.test(text)))) hits.push(path);
}
if (hits.length) {
  console.error("Draft policy wording is in the build output:\n" + hits.join("\n"));
  process.exit(1);
}
