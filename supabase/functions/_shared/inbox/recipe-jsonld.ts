// The schema.org Recipe JSON-LD reader, a port of ios/Clearlist/ServicesRecipeImportService.swift
// (`parseRecipeFromJSONLD`, `extractRecipe`, `parseInstructions`, `formatISODuration`). iOS and the server must agree, so
// supabase/tests/recipe-jsonld-vectors.json holds shared vectors both read. Pure: no network, no logs.
//
// Swift's `as? [String]` fails when any element isn't a string, and `as? [[String: Any]]` when any isn't an object;
// the helpers below keep those all-or-nothing casts.

export type ParsedRecipe = {
  name: string; imageURL: string | null; servings: string | null; prepTime: string | null; cookTime: string | null;
  ingredients: string[]; instructions: string[]; sourceURL: string;
};

type Dict = Record<string, unknown>;
const isDict = (v: unknown): v is Dict => v !== null && typeof v === "object" && !Array.isArray(v);
const strings = (v: unknown): string[] | null => Array.isArray(v) && v.every((x) => typeof x === "string") ? v as string[] : null;
const dicts = (v: unknown): Dict[] | null => Array.isArray(v) && v.every(isDict) ? v as Dict[] : null;

function isRecipeType(type: unknown): boolean {
  if (typeof type === "string") return type === "Recipe";
  const list = strings(type);
  return list !== null && list.includes("Recipe");
}

function instructionsOf(value: unknown): string[] {
  const list = strings(value);
  if (list) return list;
  if (typeof value === "string") return [value];
  const steps = dicts(value);
  if (steps) return steps.flatMap((s) => typeof s.text === "string" ? [s.text] : typeof s.name === "string" ? [s.name] : []);
  return [];
}

function imageOf(value: unknown): string | null {
  if (typeof value === "string") return value;
  if (isDict(value)) return typeof value.url === "string" ? value.url : null;
  if (Array.isArray(value) && value.length > 0) {
    const first = value[0];
    if (typeof first === "string") return first;
    if (isDict(first)) return typeof first.url === "string" ? first.url : null;
  }
  return null;
}

function servingsOf(value: unknown): string | null {
  if (typeof value === "string") return value;
  const list = strings(value);
  if (list) return list[0] ?? null;
  if (typeof value === "number" && Number.isInteger(value)) return String(value);
  return null;
}

/** The digits just before the first `unit` letter that has any, as `/(\d+)H/` read them, in linear time (S2-18, P1-H2:
 *  the unanchored regex rescanned every digit run, so 256,000 digits took minutes). 0 when there are none, and when the
 *  run is too long to be a duration (the old code printed "1e+21h"; iOS gives nil). */
function unitValue(rest: string, unit: "H" | "M"): number {
  for (let at = rest.indexOf(unit); at >= 0; at = rest.indexOf(unit, at + 1)) {
    let start = at;
    while (start > 0 && rest.charCodeAt(start - 1) >= 48 && rest.charCodeAt(start - 1) <= 57) start--;
    if (start < at) return at - start > 15 ? 0 : Number(rest.slice(start, at));
  }
  return 0;
}

/** "PT1H15M" is "1h 15m", "PT30M" is "30m", "PT2H" is "2h"; "PT45S" has neither and is null; anything not starting
 *  with "PT" comes back unchanged; null stays null. */
export function formatISODuration(iso: string | null | undefined): string | null {
  if (typeof iso !== "string") return null;
  if (!iso.startsWith("PT")) return iso;
  const rest = iso.slice(2);
  const hours = unitValue(rest, "H"), minutes = unitValue(rest, "M");
  if (hours > 0 && minutes > 0) return `${hours}h ${minutes}m`;
  if (hours > 0) return `${hours}h`;
  if (minutes > 0) return `${minutes}m`;
  return null;
}

function extractRecipe(dict: Dict, sourceURL: string): ParsedRecipe | null {
  if (!isRecipeType(dict["@type"])) return null;
  if (typeof dict.name !== "string") return null;
  const ingredients = strings(dict.recipeIngredient) ?? [];
  if (ingredients.length === 0) return null;
  return {
    name: dict.name, imageURL: imageOf(dict.image), servings: servingsOf(dict.recipeYield),
    prepTime: formatISODuration(typeof dict.prepTime === "string" ? dict.prepTime : null),
    cookTime: formatISODuration(typeof dict.cookTime === "string" ? dict.cookTime : null),
    ingredients, instructions: instructionsOf(dict.recipeInstructions), sourceURL,
  };
}

/** The first Recipe in one parsed JSON-LD block: a Recipe object, an array of objects, or either with the Recipe
 *  nested in `@graph`. */
export function parseRecipeFromJsonLdValue(json: unknown, sourceURL: string): ParsedRecipe | null {
  const objects = dicts(json) ?? (isDict(json) ? [json] : []);
  for (const object of objects) {
    const graph = dicts(object["@graph"]) ?? [];
    for (const candidate of [object, ...graph]) {
      const recipe = extractRecipe(candidate, sourceURL);
      if (recipe) return recipe;
    }
  }
  return null;
}

/** The first Recipe across JSON-LD blocks, each already parsed. */
export function parseRecipeFromBlocks(blocks: unknown[], sourceURL: string): ParsedRecipe | null {
  for (const block of blocks) {
    const recipe = parseRecipeFromJsonLdValue(block, sourceURL);
    if (recipe) return recipe;
  }
  return null;
}

/** As iOS: one block's JSON text; null when it isn't JSON or holds no Recipe. */
export function parseRecipeFromJsonLd(jsonString: string, sourceURL: string): ParsedRecipe | null {
  let json: unknown;
  try { json = JSON.parse(jsonString); } catch { return null; }
  return parseRecipeFromJsonLdValue(json, sourceURL);
}
