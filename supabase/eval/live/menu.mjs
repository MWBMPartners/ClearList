// Arm A of the menu test (eval/thousand/MENU.md): the same single reading, but Haiku also sees a short menu of the person's lists and
// says which one each thing would go on. A test-bench variant only: the server's own code builds, checks and reads the request as
// today, and this puts the menu in on the way out and takes the choice off the reply on the way back (ways.mjs `dress`), so
// what the server keeps is read by today's rules. The menu is data: one document of its own, one line a list, never an instruction.
import { createHash } from "node:crypto";
import { mayRead } from "../../functions/_shared/ai/lists.ts";
import { placeholderParts } from "../../functions/_shared/ai/egress.ts";
import { CONTENT } from "../../functions/_shared/ai/purposes.ts";
import { MAX_OUTPUT_TOKENS, SYSTEM_PROMPTS } from "../../functions/_shared/inbox/prompts.ts";
import { SCHEMAS } from "../../functions/_shared/inbox/schemas.ts";
import { PLACEHOLDER } from "../../functions/_shared/pii/tokenise.ts";
import { plain } from "../../functions/trip-ai/sanitize.ts";
import { CHOICE_SCHEMA, MENU_FIELD, MENU_RULES } from "./menu-prompt.mjs";

export const MENU_LIMITS = { lists: 40, name: 60, words: 6, word: 24, also: 2 };

const [before, after] = SYSTEM_PROMPTS.understand.split("\n\nRules for every answer:");
export const MENU_SYSTEM = `${before}\n\n${MENU_RULES}\n\nRules for every answer:${after}\n${MENU_FIELD}`;
const base = SCHEMAS.understand, subject = base.properties.subjects.items;
export const MENU_SCHEMA = { ...base, properties: { ...base.properties, subjects: { ...base.properties.subjects, items: {
  ...subject, required: [...subject.required, "choice"],
  properties: { ...subject.properties, choice: CHOICE_SCHEMA },
} } } };
const hash = (s) => createHash("sha256").update(s).digest("hex");
/** What the relay's list needs beside today's prompts. */
export const menuPrompt = () => ({ system: hash(MENU_SYSTEM), schema: hash(JSON.stringify(MENU_SCHEMA)), maxTokens: MAX_OUTPUT_TOKENS.understand });

/** One line of plain text with no personal detail in it: what one stood for is "…", never a placeholder the content has too. */
const tidy = (text, max) => {
  const line = plain(text, 120);
  return line && Array.from(placeholderParts([line]).texts[0].replace(PLACEHOLDER, "…").replace(/\s+/gu, " ").trim()).slice(0, max).join("");
};

/** The menu of `lists` ([{ key, name, kind, words }], the likeliest to be wanted first): { text, keys }, `keys` being the list
 *  behind each code. A list the inbox's own sensitive check holds is left out, as is one whose name says nothing. `words`: whether to give them. */
export function menuOf(lists, { words = false } = {}) {
  const keys = [], lines = [];
  for (const l of lists) {
    if (keys.length === MENU_LIMITS.lists) break;
    const name = tidy(l.name, MENU_LIMITS.name);
    if (!name || !mayRead({ name: l.name, kind: l.kind, items: [l.purpose ?? "", ...(l.words ?? []), ...(l.items ?? [])] })) continue;
    const said = words ? [...new Set((l.words ?? []).map((w) => tidy(w, MENU_LIMITS.word)).filter((w) => w && w !== "…"))].slice(0, MENU_LIMITS.words) : [];
    keys.push(l.key);
    // The name in quotes, so that a colon or a code inside it isn't taken for ours.
    lines.push(`L${keys.length} (${l.kind}) ${JSON.stringify(name)}${said.length ? `: ${said.join(", ")}` : ""}`);
  }
  return { text: lines.join("\n"), keys };
}

/** A request of today's general reading with the menu after the capture, or null for any other request or an empty menu. */
export function dress(body, menu) {
  if (body.system !== SYSTEM_PROMPTS.understand || !menu?.keys.length) return null;
  const { title, context } = CONTENT.own_lists, [turn] = body.messages;
  return {
    ...body, system: MENU_SYSTEM, output_config: { ...body.output_config, format: { type: "json_schema", schema: MENU_SCHEMA } },
    messages: [{ ...turn, content: [...turn.content.slice(0, -1), { type: "document", source: { type: "text", media_type: "text/plain", data: menu.text }, title, context }, turn.content.at(-1)] }],
  };
}

/** The reply as the server's own code may read it: without the choices. Anything that isn't such a reply is left as it is. */
export function undress(text) {
  try {
    const reply = JSON.parse(text);
    return JSON.stringify({ ...reply, content: reply.content.map((b) => {
      if (b.type !== "text") return b;
      const said = JSON.parse(b.text);
      return { ...b, text: JSON.stringify({ ...said, subjects: said.subjects.map(({ choice: _, ...s }) => s) }) };
    }) });
  } catch { return text; }
}

/** One subject's choice as the phone may use it: codes that aren't on the menu, or are given twice, count for nothing. */
export function choiceOf(choice, keys) {
  const key = (code) => { const m = /^L([1-9]\d?)$/.exec(typeof code === "string" ? code.trim() : ""); return m ? keys[m[1] - 1] ?? null : null; };
  const list = key(choice?.list), fit = list && ["well", "loosely"].includes(choice?.fit) ? choice.fit : "none";
  if (fit === "none") return { list: null, fit, also: [] };
  return { list, fit, also: [...new Set((Array.isArray(choice.also) ? choice.also : []).map(key))].filter((k) => k && k !== list).slice(0, MENU_LIMITS.also) };
}

/** The stand-in's choices: a shared word, nothing more. They prove the way there and back and say nothing of how well Haiku chooses. */
export function standIn(reply, menu) {
  // Asked without a menu, it has no choice to give.
  if (!menu.keys.length) return reply;
  const words = (s) => new Set(String(s).toLowerCase().match(/\p{L}{4,}/gu) ?? []), lines = menu.text.split("\n").map((l) => words(l.slice(l.indexOf(")"))));
  return { ...reply, subjects: (reply.subjects ?? []).map((s) => {
    const mine = words([...(s.belongs ?? []), s.type].join(" ")), fits = lines.flatMap((l, i) => [...l].some((w) => mine.has(w)) ? [`L${i + 1}`] : []);
    return { ...s, choice: { list: fits[0] ?? "none", fit: fits.length ? "well" : "none", also: fits.slice(1, 3) } };
  }) };
}
