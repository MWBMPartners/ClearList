// Reads the individually written items in content/*.txt into the same shape compose.mjs returns.
import { readFileSync, readdirSync } from "node:fs";

export function written() {
  const dir = new URL("./content/", import.meta.url);
  const items = [];
  for (const file of readdirSync(dir).filter((f) => f.endsWith(".txt")).sort()) {
    for (const block of readFileSync(new URL(file, dir), "utf8").split(/^=== /m).filter(Boolean)) {
      const [head, ...body] = block.replace(/\n+$/, "").split("\n");
      const [id, language, country, topic, surfaces, ...rest] = head.split(" ");
      const story = /story=(\w+):([\w:]+)/.exec(rest.join(" "));
      const newList = /newlist=([^=]+)$/.exec(rest.join(" "));
      items.push({
        id, language, country, topic, surfaces: surfaces.split(","), genre: "written", origin: "written",
        lines: body.filter((l) => !l.startsWith("+")), truth: body.filter((l) => l.startsWith("+")).map((l) => l.slice(1)),
        story: story ? { id: story[1], relation: story[2], newList: newList ? newList[1].trim().split("|") : null } : null,
      });
    }
  }
  return items;
}
