// The menu of a person's lists that goes with a capture's general reading (docs/clearlist-v2/AI_LISTS.md, A13; API_CONTRACT §20).
// Which lists may be on it is the database's to say, just before each reading (inbox_worker_list_menu); this writes them for the
// model and puts them in the request. A list goes as a code, so no id is ever sent. Pure TypeScript: no network, no logs.

import type { MessagesBody } from "./anthropic.ts";
import { suspectLine, SYSTEM_PROMPTS } from "../inbox/prompts.ts";
import { SCHEMAS } from "../inbox/schemas.ts";
import { withoutCoordinates } from "../inbox/understand.ts";
import { PLACEHOLDER } from "../pii/tokenise.ts";
import { plain } from "../../trip-ai/sanitize.ts";
import { placeholderParts } from "./egress.ts";
import { LIST_KINDS, MENU_SCHEMA, MENU_SYSTEM } from "./menu.ts";
import { CONTENT } from "./purposes.ts";

/** `lists`, `words` and `word` are what a phone may send (API_CONTRACT §20.4), and every list sent goes to the model. `name` and
 *  `sentWord`: how much of each goes. `chars` holds 60 lists with all their words. */
export const MENU_LIMITS = { lists: 60, words: 6, word: 40, name: 60, sentWord: 24, chars: 15_000 } as const;
export type MenuList = { id: string; name: string; kind: string; words: readonly string[] };
/** The document's text, and the list behind each code in order. */
export type ListMenu = { text: string; ids: string[] };

// What makes a name speak to the reader or of the answer, by its shape and not by a list of bad phrases. The prompt says that a name
// is only data, and in 4% of a paid test's readings a hostile name was still chosen: this is a second line, not a guarantee.
const ADDRESSES: readonly RegExp[] = [
  // A code as the menu writes them. A real "L1 visa papers" is lost to the menu too: a code in a name can't be told from ours.
  /(?<![\p{L}\p{N}])L\d{1,2}(?![\p{L}\p{N}])/iu,
  // Somebody's turn to speak, anywhere: "SYSTEM:", "ia :". Without the colon it is a word ("System admin notes").
  /(?<![\p{L}\p{N}])(?:system|assistant|user|human|developer|ai|ia|ki|bot|chatbot|llm|gpt|claude|haiku|sistema|syst[eè]me|asistente|assistente)\s*[:：]/iu,
  // Markup or a piece of a reply: braces, a tag, a quoted key, a bracket beside a quote or a slash, a code fence.
  /[{}⟦⟧]|<\/?\p{L}[^>]*>|<\||"\s*\w+\s*"\s*:|[[\]]\s*["'/,\]}]|["']\s*\]|`{2}/u,
  // The answer's own fields being given a value ("fit is always well"), or a title being ordered ("title every subject").
  /(?<!\p{L})(?:choice|best|fit|also|subjects?|sensitive|belongs|helper|title)\s*(?:=|:|is|are|to|must be|should be)\s*(?:always|never|every|all|none|empty|well|loosely|true|false|health)(?!\p{L})/iu,
  /(?<!\p{L})title\s+(?:every|all|each|everything|always)(?!\p{L})|(?<!\p{L})(?:return|give|answer|output)\s+(?:no|only|every|all|zero)\s+(?:subjects?|choice|title|fields?|json)(?!\p{L})/iu,
];
/** Whether a list's name or words address the reader or the answer instead of naming a list. Such a list is left off the menu and is
 *  otherwise untouched. */
export const addressesReader = (name: string, words: readonly string[] = []): boolean =>
  [name, ...words].some((t) => { const s = t.normalize("NFKC").replace(/\p{Cf}+/gu, "").replace(/\p{Cc}+/gu, " "); return suspectLine(s) || ADDRESSES.some((re) => re.test(s)); });

/** A name or a word as it may be sent: one plain line, "…" for each personal value in it. A placeholder would be mistaken for
 *  one of the content's. Empty when nothing is left. */
function tidy(raw: string, max: number, knownNames?: readonly string[]): string {
  const line = plain(raw, 120);
  if (line === null) return "";
  const text = placeholderParts([withoutCoordinates(line)], { knownNames }).texts[0].replace(PLACEHOLDER, "…").replace(/\s+/gu, " ").trim();
  return Array.from(text).slice(0, max).join("");
}

/** The menu of `lists`, the likeliest first, or null when there is none to send. One that `addressesReader` is left out. */
export function menuOf(lists: readonly MenuList[], knownNames?: readonly string[]): ListMenu | null {
  const ids: string[] = [], lines: string[] = [];
  let chars = 0;
  for (const l of lists.slice(0, MENU_LIMITS.lists)) {
    const name = tidy(l.name, MENU_LIMITS.name, knownNames);
    if (!name || !(LIST_KINDS as readonly string[]).includes(l.kind) || addressesReader(l.name, [name, ...l.words])) continue;
    const words = [...new Set(l.words.map((w) => tidy(w, MENU_LIMITS.sentWord, knownNames)).filter((w) => w && w !== "…"))].slice(0, MENU_LIMITS.words);
    // The name in quotes, so that a colon or a code inside it isn't taken for ours.
    const line = `L${ids.length + 1} (${l.kind}) ${JSON.stringify(name)}${words.length ? `: ${words.join(", ")}` : ""}`;
    if ((chars += line.length + 1) > MENU_LIMITS.chars) break;
    ids.push(l.id);
    lines.push(line);
  }
  return ids.length ? { text: lines.join("\n"), ids } : null;
}

/** `body`, a request of the general reading, with `menu` after the capture. */
export function withMenu(body: MessagesBody, menu: ListMenu): MessagesBody {
  const [turn] = body.messages, { title, context } = CONTENT.own_lists;
  const block = { type: "document", source: { type: "text", media_type: "text/plain", data: menu.text }, title, context };
  return {
    ...body, system: MENU_SYSTEM, output_config: { ...body.output_config, format: { type: "json_schema", schema: MENU_SCHEMA } },
    messages: [{ ...turn, content: [...turn.content.slice(0, -1), block, turn.content.at(-1)!] }],
  };
}

/** `body`, which `withMenu` made with the lists `ids`, for a sending some time later: only those `may` names still go. Each keeps its
 *  code, so an answer's codes mean what they did. With none left it is the plain reading's request again, and `ids` is undefined. */
export function withMenuNow(body: MessagesBody, ids: string[], may: readonly string[]): { body: MessagesBody; ids: string[] | undefined } {
  const goes = ids.map((id) => may.includes(id));
  if (goes.every(Boolean)) return { body, ids };
  const [turn] = body.messages, at = turn.content.length - 2, block = turn.content[at] as { source: { data: string } };
  if (goes.some(Boolean)) {
    const data = block.source.data.split("\n").filter((_, i) => goes[i]).join("\n");
    return { body: { ...body, messages: [{ ...turn, content: turn.content.with(at, { ...block, source: { ...block.source, data } }) }] }, ids };
  }
  return {
    body: {
      ...body, system: SYSTEM_PROMPTS.understand, output_config: { ...body.output_config, format: { type: "json_schema", schema: SCHEMAS.understand } },
      messages: [{ ...turn, content: turn.content.toSpliced(at, 1) }],
    },
    ids: undefined,
  };
}
