// The recipe adapter: a recipe becomes a `recipe.create` action plus suggested shopping items (docs/universal-inbox/
// PLAN.md §7, §8). Deterministic first: schema.org Recipe JSON-LD from the safe fetcher (recipe-jsonld.ts, a port of the
// iOS importer, shared vectors). A text or a screenshot is the model's. Suggested items are suggestions only: the server
// can't see the user's lists, so every one is `not_on_list` and the device re-marks those it finds on a list. There is
// no "in the pantry" status. Pure: no network, no model, no logs.

import type { DomainAdapter, ProposedAction, RecipeDraft } from "../adapter.ts";
import { decodeEntities } from "../../../link-preview/parse.ts";
import { parseRecipeFromBlocks } from "../recipe-jsonld.ts";
import { stripTags } from "./jsonld.ts";

// Linear (S2-18, P1-H2): `stripTags` gives what `/<[^>]*>/g` gave without rescanning from every unclosed `<`.
const clean = (s: string) => decodeEntities(stripTags(s)).replace(/\s+/g, " ").trim();

/** The first integer of a servings text, only when it has exactly one ("4", "Serves 4", "4 servings"); "4-6" has two. */
function servingsOf(printed: string): number | null {
  const n = printed.match(/\d+/g);
  return n && n.length === 1 && Number(n[0]) >= 1 && Number(n[0]) <= 1000 ? Number(n[0]) : null;
}

function validHttp(url: string | null): url is string {
  if (!url) return false;
  try { return ["http:", "https:"].includes(new URL(url).protocol); } catch { return false; }
}

export function suggestedItems(ingredients: string[]): { name: string; status: "not_on_list" }[] {
  const seen = new Set<string>();
  const out: { name: string; status: "not_on_list" }[] = [];
  for (const line of ingredients) {
    const name = line.trim().slice(0, 200);
    const key = name.toLowerCase();
    if (!name || seen.has(key)) continue;
    seen.add(key);
    out.push({ name, status: "not_on_list" });
    if (out.length >= 200) break;
  }
  return out;
}

export const recipeAdapter: DomainAdapter<"recipe"> = {
  domain: "recipe",
  actionKind: "recipe.create",
  deterministic(input) {
    const parsed = parseRecipeFromBlocks(input.structured?.jsonLd ?? [], input.url ?? "");
    if (!parsed) return null;
    const name = clean(parsed.name);
    const ingredients = parsed.ingredients.map(clean).filter(Boolean);
    const steps = parsed.instructions.map(clean).filter(Boolean);
    if (!name || ingredients.length === 0) return null;
    const printed = parsed.servings ? clean(parsed.servings) : "";
    const value = printed ? servingsOf(printed) : null;
    const lines = [`Recipe: ${name}`, ...(printed ? [`Servings: ${printed}`] : []), ...ingredients, ...steps];
    return {
      raw: { title: name, servings: { value, quote: value === null ? "" : `Servings: ${printed}` }, ingredients, steps },
      evidence: lines.join("\n"),
    };
  },
  propose(draft: RecipeDraft, input): ProposedAction | null {
    if (!draft.title) return null;
    const payload: ProposedAction & { kind: "recipe.create" } = {
      kind: "recipe.create", newIds: {},
      payload: { title: draft.title, ingredients: draft.ingredients, steps: draft.steps },
    };
    if (validHttp(input.url)) payload.payload.source_url = input.url;
    if (draft.servings !== null) payload.payload.servings = draft.servings;
    const suggested = suggestedItems(draft.ingredients);
    if (suggested.length) payload.payload.suggested_items = suggested;
    return payload;
  },
};
