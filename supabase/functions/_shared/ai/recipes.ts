// A recipe copied from the pictures a person took of it (docs/clearlist-v2/ARCHITECTURE.md A6; API_CONTRACT §21). Up to six
// pictures go to the model in one request, and what comes back fills the editor, where the person checks it: nothing is saved
// here. The phone has painted over the personal values it found (docs/gdpr/IMAGE_REDACTION.md). The pictures and the answer are
// not logged and not stored; the ledger keeps counts and costs.

import { conforms } from "../inbox/schemas.ts";
import { base64Of, modelJson } from "../json.ts";
import { cleanText, cutCodePoints } from "../notice-text.ts";
import { type Once, once, type OnceDeps } from "./once.ts";
import { PURPOSES } from "./purposes.ts";
import { RECIPE_ASK, RECIPE_PICTURES, RECIPE_SCHEMA, RECIPE_SYSTEM } from "./recipe-pages.ts";

/** What a recipe on the phones can hold of this (RecipeDocument), and the longest reply read. */
const MOST = { title: 300, ingredients: 200, ingredient: 500, steps: 100, step: 4_000, servings: 1000, minutes: 10_080, reply: 64_000 } as const;
export type ReadRecipe = {
  title: string;
  /** False: no picture shows the dish's name, and `title` is a suggestion. */
  title_printed: boolean;
  servings: number | null; prep_minutes: number | null; cook_minutes: number | null;
  ingredients: string[]; steps: string[];
  /** Something couldn't be read, and was left out. */
  unclear: boolean;
};

/** The pictures of a request, or why not: 1 to 6 base64 JPEGs. */
export function readPictures(v: unknown): string[] | "invalid" | "too_large" {
  if (!Array.isArray(v) || v.length === 0 || v.length > RECIPE_PICTURES.most || !v.every((p) => typeof p === "string")) return "invalid";
  const pictures = v as string[];
  if (pictures.some((p) => p.length > RECIPE_PICTURES.each) || pictures.reduce((n, p) => n + p.length, 0) > RECIPE_PICTURES.chars) return "too_large";
  return pictures.every((p) => base64Of(p, "/9j/")) ? pictures : "invalid";
}

/** The model's recipe, cleaned and held to what a phone can keep; null when the reply can't be trusted or holds no recipe. */
export function readRecipe(raw: string | null): ReadRecipe | null {
  let parsed: unknown;
  try { parsed = modelJson(raw, MOST.reply, "reply"); } catch { return null; }
  if (conforms(parsed, RECIPE_SCHEMA) !== null) return null;
  const r = parsed as ReadRecipe;
  // The label of a painted-over detail is never part of a recipe.
  const line = (text: string, most: number) => cutCodePoints(cleanText(text.replace(/⟦[^⟦⟧]{0,40}⟧/gu, " ")), most).trim();
  const lines = (all: string[], count: number, most: number) => all.map((l) => line(l, most)).filter(Boolean).slice(0, count);
  const whole = (n: number | null, most: number) => n !== null && n >= 1 && n <= most ? n : null;
  const title = line(r.title, MOST.title), ingredients = lines(r.ingredients, MOST.ingredients, MOST.ingredient), steps = lines(r.steps, MOST.steps, MOST.step);
  if (ingredients.length === 0 && steps.length === 0) return null;
  return {
    title, title_printed: r.title_printed && title !== "", servings: whole(r.servings, MOST.servings),
    prep_minutes: whole(r.prep_minutes, MOST.minutes), cook_minutes: whole(r.cook_minutes, MOST.minutes), ingredients, steps, unclear: r.unclear,
  };
}

/** The recipe in `pictures`, as `unit` of `userId`: one call, and one unit of the ledger. */
export function recipeFrom(pictures: readonly string[], unit: string, userId: string, deps: OnceDeps): Promise<Once<ReadRecipe>> {
  const purpose = "recipe.read", policy = PURPOSES[purpose];
  return once({
    purpose, model: policy.models[0], maxTokens: policy.maxOutputTokens, system: RECIPE_SYSTEM, schema: RECIPE_SCHEMA,
    parts: pictures.map((text) => ({ class: "shared_image" as const, text })), instruction: RECIPE_ASK,
  }, unit, userId, readRecipe, deps, { outcome: "recipe", count: { pictures: pictures.length } });
}
