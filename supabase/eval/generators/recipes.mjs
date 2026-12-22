// Recipes and meal plans. Quantities are exact fractions (no floating point): a case expects the source quantities, or
// the exactly scaled ones when the person asks for another number of servings.

import { doc, makeCase } from "../lib/case.mjs";
import { PEOPLE } from "../lib/facts.mjs";

const DISHES = ["Test Kitchen Ragù", "Placeholder Dal", "Sample Sunday Stew", "Fixture Flapjacks", "Mockingbird Risotto", "Example Shakshuka", "Dummy Veg Curry", "Specimen Pancakes", "Stubbed Minestrone", "Exemplar Traybake", "Notreal Noodle Bowl", "Beispiel Potato Salad"];
const INGREDIENTS = [
  ["g", "plain flour"], ["g", "red lentils"], ["g", "arborio rice"], ["g", "butter"], ["g", "cheddar"], ["ml", "vegetable stock"], ["ml", "whole milk"], ["ml", "coconut milk"],
  ["tbsp", "olive oil"], ["tbsp", "tomato purée"], ["tsp", "ground cumin"], ["tsp", "smoked paprika"], ["", "eggs"], ["", "onions"], ["", "garlic cloves"], ["", "carrots"],
  ["cup", "rolled oats"], ["cup", "chopped spinach"], ["tin", "chopped tomatoes"],
];
const VAGUE = ["salt", "black pepper", "fresh basil", "lemon juice"];
const STEPS = [
  "Heat the oil in a large pan.", "Fry the onions until soft.", "Stir in the spices and cook for a minute.", "Add the stock and bring to a simmer.",
  "Cover and leave on a low heat.", "Heat the oven and line a tray.", "Whisk everything together in a bowl.", "Fold through the greens at the end.",
  "Taste and adjust the seasoning.", "Rest for a few minutes before serving.", "Spoon into warm bowls.", "Bake until golden.",
];

const gcd = (a, b) => b ? gcd(b, a % b) : a;
/** "1 1/2" from numerator and denominator. */
export function fraction(n, d) {
  const g = gcd(n, d) || 1;
  [n, d] = [n / g, d / g];
  if (d === 1) return String(n);
  return n > d ? `${Math.floor(n / d)} ${n % d}/${d}` : `${n}/${d}`;
}
const GLYPHS = { "1/2": "½", "1/4": "¼", "3/4": "¾", "1/3": "⅓", "2/3": "⅔" };
const glyphs = (s) => s.replace(/\b(\d\/\d)\b/, (m) => GLYPHS[m] ?? m).replace(/^(\d+) ([½¼¾⅓⅔])/, "$1$2");

function ingredients(r) {
  const list = r.sample(INGREDIENTS, r.int(3, 9)).map(([unit, name]) => {
    let n, d = 1;
    if (unit === "g" || unit === "ml") n = r.int(1, 16) * 25;
    else if (unit === "" || unit === "tin") n = r.int(1, 6);
    else [n, d] = r.pick([[1, 1], [2, 1], [3, 1], [1, 2], [3, 4], [1, 3], [3, 2], [5, 2], [1, 4]]);
    return { unit, name, n, d };
  });
  for (const name of r.sample(VAGUE, r.int(0, 2))) list.push({ unit: "", name, n: null, d: 1 });
  return list;
}

const LAYOUTS = {
  blog: (r, d, x) => { d.add("Jump to recipe | Print", `This ${x.dish} reminds me of ${r.pick(["rainy days", "my student flat", "a holiday I made up"])}.`, `I first cooked it ${r.int(2, 20)} years ago.`); x.title(x.dish); x.serves((n) => `Serves ${n}`); x.list("Ingredients", (q, u, n) => `- ${[q, u, n].filter(Boolean).join(" ")}`); x.method("Method", (k, s) => `${k}. ${s}`); d.add(`Rate this recipe ★★★★★ (${r.int(3, 500)})`); },
  card: (r, d, x) => { x.title(x.dish.toUpperCase()); x.serves((n) => `Makes ${n} portions`); x.list("YOU NEED", (q, u, n) => q ? `${n.padEnd(22, ".")} ${q} ${u}`.trim() : n); x.method("YOU DO", (k, s) => `Step ${k}: ${s}`); },
  notes: (r, d, x) => { x.title(`${x.dish} (from ${r.pick(PEOPLE).split(" ")[0]})`, x.dish); x.serves((n) => `feeds ${n}`); x.list("stuff:", (q, u, n) => `${q ? glyphs(q) : ""}${u && (u === "g" || u === "ml") ? u : u ? ` ${u}` : ""} ${n}`.trim()); x.method("then:", (k, s) => `* ${s}`); d.add("!! dont let it catch"); },
  structured: (r, d, x) => { d.add(`${x.dish.toLowerCase().replace(/[^a-z]+/g, "-")}.example — saved page`); x.title(`name: ${x.dish}`, x.dish); x.serves((n) => `recipeYield: ${n} servings`); x.list("recipeIngredient:", (q, u, n) => `  "${[q, u, n].filter(Boolean).join(" ")}"`); x.method("recipeInstructions:", (k, s) => `  [${k}] ${s}`); },
  columns: (r, d, x) => { x.title(`~ ${x.dish} ~`, x.dish); x.serves((n) => `For ${n} people`); x.list("Qty    Ingredient", (q, u, n) => `${(q ? `${q} ${u}`.trim() : "-").padEnd(9)} ${n}`); x.method("Directions", (k, s) => `(${k}) ${s}`); },
};

function recipeCase(r, i) {
  const template = r.pick(Object.keys(LAYOUTS));
  const dish = r.pick(DISHES);
  const servings = r.pick([2, 3, 4, 6, 8]);
  const issue = r.pick(["none", "none", "none", "no-servings", "two-servings"]);
  const scaleTo = r.chance(0.45) ? r.pick([1, 2, 3, 5, 6, 8, 10, 12].filter((n) => n !== servings)) : null;
  const canScale = scaleTo !== null && issue === "none";
  const list = ingredients(r);
  const steps = r.sample(STEPS, r.int(2, 7));
  const d = doc();
  const x = {
    dish,
    title: (line, value = line) => d.field("title", value === dish.toUpperCase() ? dish : value, line),
    serves(line) {
      if (issue === "no-servings") { d.absent("servings"); return; }
      d.field("servings", String(servings), line(servings));
      if (issue === "two-servings") { d.add(`Nutrition per serving (recipe serves ${servings + 2})`); d.absent("servings"); }
    },
    list(heading, line) {
      d.add("", heading);
      for (const g of list) {
        const source = g.n === null ? null : fraction(g.n, g.d);
        const shown = g.n === null ? null : canScale ? fraction(g.n * scaleTo, g.d * servings) : source;
        const unit = g.unit || null;
        d.item({ name: g.name, qty: shown, unit }, g.n === null ? r.pick([`${g.name}, to taste`, `a pinch of ${g.name}`, `${g.name} as needed`]) : line(source, g.unit, g.name));
      }
    },
    method(heading, line) { d.add("", heading); steps.forEach((s, k) => d.field(`step.${k + 1}`, s, line(k + 1, s))); },
  };
  LAYOUTS[template](r, d, x);
  const needsServings = scaleTo !== null && !canScale;
  return makeCase({
    category: "recipes", index: i, template, purpose: "recipe.extract", evidence: [d.text()],
    request: scaleTo === null ? "Save this recipe." : `Save this recipe scaled to ${scaleTo} servings.`,
    shape: [template, issue, canScale ? "scale" : needsServings ? "cannot-scale" : "asis", list.some((g) => g.n === null) ? "vague" : "-", `n${list.length}`, `s${steps.length}`].join("/"),
    expected: {
      resultKind: needsServings ? "clarification" : "draft",
      fields: needsServings ? {} : d.fields, items: needsServings ? [] : d.items, evidence: needsServings ? {} : d.evidence,
      // A scaled quantity is computed, so it is not literally in the source; the source line is its evidence.
      critical: needsServings ? [] : ["title", "servings"].filter((k) => k in d.fields),
      missing: needsServings ? ["servings"] : issue === "none" ? [] : ["servings"],
      contradictions: issue === "two-servings" && !needsServings ? ["servings"] : [],
      decision: needsServings ? "none" : "review",
    },
  });
}

function mealPlan(r, i) {
  const template = r.pick(["plan-table", "plan-list", "plan-fridge-note"]);
  const days = r.sample(["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"], r.int(3, 6));
  const meal = r.pick(["dinner", "lunch", "tea"]);
  const d = doc();
  d.add(r.pick(["Meal plan", "What we're eating", "This week"]), "");
  for (const day of days) {
    const dish = r.pick(DISHES);
    const out = r.chance(0.15);
    const line = out ? `${day}: eating out` : template === "plan-table" ? `| ${day} | ${meal} | ${dish} |` : template === "plan-list" ? `${day} - ${dish} (${meal})` : `${day.slice(0, 3)}… ${dish}!! (${meal})`;
    if (out) d.add(line); else d.item({ day, meal, name: dish }, line);
  }
  d.add(r.pick(["Shop on Sunday", "Use up the spinach first", "Ask who's in on Friday"]));
  return makeCase({
    category: "recipes", index: i, template, purpose: "mealplan.extract", evidence: [d.text()], request: "Save this meal plan.",
    shape: [template, meal, `d${d.items.length}`, d.items.length < days.length ? "gap" : "-"].join("/"),
    expected: { items: d.items, evidence: d.evidence, fields: {}, critical: [] },
  });
}

export const recipe = (r, i) => i % 6 === 5 ? mealPlan(r, i) : recipeCase(r, i);
