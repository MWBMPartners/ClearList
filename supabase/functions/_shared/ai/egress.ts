// The one egress check (docs/clearlist-v2/SECURITY_PRIVACY.md): every request to a provider passes it, on the body about to be
// sent, each time it is sent (anthropic.ts `guarded`). It allows only what the purpose declares (purposes.ts): the model,
// effort and output budget, a fixed prompt with its schema, a fixed instruction, and content of the declared classes and
// sizes. Then it reads the outgoing text once more with the personal-value detector (`_shared/pii`), in case a caller
// forgot to placeholder it. It also holds the placeholdering the gateway applies (`placeholderParts`). It answers with a
// reason, never with the text. Pure TypeScript: no network, no logs.

import { MODEL_CATALOG } from "../inbox/cost.ts";
import { detect, IBAN_LENGTHS, type PiiContext, type PiiKind, type Span } from "../pii/detect.ts";
import { keyOf, LABELS, maskCard, neutralise, PiiMap, restore } from "../pii/tokenise.ts";
import { CONTENT, type ContentClass, purposeOf, type PurposePolicy } from "./purposes.ts";

export type OutgoingPart = { kind: "text" | "file" | "image"; media: string; data: string; title: string | null; context: string | null };
/** A provider request, read back from its wire body by the provider's own adapter. */
export type Outgoing = {
  model: string; effort: unknown; maxTokens: unknown; fallback: boolean; system: string; schema: unknown; parts: OutgoingPart[]; instruction: string;
};

export type EgressReason =
  | "egress_shape" | "egress_purpose" | "egress_model" | "egress_budget" | "egress_prompt" | "egress_content" | "egress_size" | "egress_identifier";

// ---------------------------------------------------------------- personal values

/** The kinds a strict purpose never sends. The rest (a name, an address, a reference...) are placeholdered too, but a
 *  second reading of placeholdered text finds them by context alone, too often wrongly to refuse on. */
const HARD: ReadonlySet<PiiKind> = new Set(["email", "phone", "card", "iban", "bank", "id", "dob", "ip"]);

/** A span that can't be a false reading: the detector checked a card's or an IBAN's digits (and the country is one it
 *  knows), and an e-mail address has its "@". */
const certain = (s: Span): boolean =>
  s.kind === "card" || (s.kind === "email" && s.value.includes("@")) || (s.kind === "iban" && Object.hasOwn(IBAN_LENGTHS, s.value.slice(0, 2).toUpperCase()));

const residual = (text: string, mode: PurposePolicy["residual"]): boolean =>
  detect(text).some((s) => mode === "strict" ? HARD.has(s.kind) : certain(s));

const PASSES = 4;

/** `texts` with every personal value a placeholder, numbered across all of them, and the one map that restores a reply.
 *  Placeholdering can bring two pieces of text together that then read as a value, so each text is read again until no
 *  hard kind is left; the egress check refuses what a few passes can't clear. */
export function placeholderParts(texts: readonly string[], ctx: PiiContext = {}): { texts: string[]; map: PiiMap } {
  const map = new PiiMap(), seen = new Map<string, string>(), counts = new Map<string, number>();
  const place = (s: Span): string => {
    if (s.kind === "card") return maskCard(s.value);
    const key = keyOf(s.kind, s.value);
    let placeholder = seen.get(key);
    if (!placeholder) {
      const label = LABELS[s.kind], n = (counts.get(label) ?? 0) + 1;
      counts.set(label, n);
      placeholder = `⟦${label}_${n}⟧`;
      seen.set(key, placeholder);
      // A later pass can take in an earlier placeholder: its own value is put back first. A secret is never restored.
      if (s.kind !== "secret") map.set(placeholder, restore(s.value, map));
    }
    return placeholder;
  };
  const replaced = (text: string, spans: readonly Span[]): string => {
    let out = "", at = 0;
    for (const s of spans) { out += text.slice(at, s.start) + place(s); at = s.end; }
    return out + text.slice(at);
  };
  return {
    texts: texts.map((raw) => {
      let text = neutralise(raw);
      text = replaced(text, detect(text, ctx));
      for (let i = 1; i < PASSES; i++) {
        const left = detect(text, ctx).filter((s) => HARD.has(s.kind));
        if (left.length === 0) break;
        text = replaced(text, left);
      }
      return text;
    }),
    map,
  };
}

// ---------------------------------------------------------------- the check

const classOf = (part: OutgoingPart): ContentClass | null =>
  (Object.keys(CONTENT) as ContentClass[]).find((c) => {
    const d = CONTENT[c];
    return d.kind === part.kind && d.title === part.title && d.context === part.context && (d.media as readonly string[]).includes(part.media);
  }) ?? null;

const SCHEMA_JSON = new WeakMap<object, string>();
const jsonOf = (schema: unknown): string => {
  if (schema === null || typeof schema !== "object") return JSON.stringify(schema) ?? "";
  let json = SCHEMA_JSON.get(schema);
  if (json === undefined) SCHEMA_JSON.set(schema, json = JSON.stringify(schema));
  return json;
};

/** Why `out` may not be sent for `purpose`, or null when it may. `out` is null when the adapter couldn't read its own body. */
export function checkEgress(purpose: unknown, out: Outgoing | null): EgressReason | null {
  const policy = purposeOf(purpose);
  if (!policy) return "egress_purpose";
  if (!out) return "egress_shape";
  if (!policy.models.includes(out.model) || !Object.hasOwn(MODEL_CATALOG, out.model)) return "egress_model";
  if (out.effort !== policy.effort || (out.fallback && !policy.fallback)
    || typeof out.maxTokens !== "number" || !Number.isSafeInteger(out.maxTokens) || out.maxTokens < 1 || out.maxTokens > policy.maxOutputTokens) return "egress_budget";
  if (!policy.prompts.some((p) => p.system === out.system && (p.schema === out.schema || jsonOf(p.schema) === JSON.stringify(out.schema)))) return "egress_prompt";
  if (!policy.instruction.test(out.instruction)) return "egress_prompt";
  if (out.parts.length === 0) return "egress_content";
  const used = new Map<ContentClass, { parts: number; chars: number }>();
  for (const part of out.parts) {
    const c = classOf(part), limit = c && policy.content[c];
    if (!c || !limit) return "egress_content";
    const u = used.get(c) ?? { parts: 0, chars: 0 };
    u.parts++;
    u.chars += part.data.length;
    used.set(c, u);
    if (u.parts > limit.parts || u.chars > limit.chars) return "egress_size";
    if (part.kind !== "text" && !/^[A-Za-z0-9+/]*={0,2}$/.test(part.data)) return "egress_content";
  }
  for (const part of out.parts) if (part.kind === "text" && residual(part.data, policy.residual)) return "egress_identifier";
  return null;
}
