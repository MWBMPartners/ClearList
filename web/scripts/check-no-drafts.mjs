// Fails the production build if unpublished policy wording was emitted.
// Draft copy is wrapped in DraftPolicy and omitted unless VITE_SHOW_DRAFT_POLICY=true.
import { readdir, readFile } from "node:fs/promises";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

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

// Placeholders such as "[POSTAL ADDRESS — owner to supply]". Minified JS
// also uses square brackets, so require the placeholder shape.
const ownerInBrackets = /\[[A-Z][^\]{"]*owner[^\]{"]*\]/;
const hits = [];
for (const path of await files(dist)) {
  const text = await readFile(path, "utf8");
  if (ownerInBrackets.test(text) || text.includes("to confirm")) hits.push(path);
}
if (hits.length) {
  console.error("Draft policy wording is in the build output:\n" + hits.join("\n"));
  process.exit(1);
}
