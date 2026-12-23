// Are the "rare" kinds of topics.mjs really in no other test set and in none of the apps' or the server's code?
//   node supabase/eval/thousand/check.mjs
// It never opens the held-out cases, the picture bank's own content or its answer sheets (they hold the `final` half): for the
// held-out bank it compares hashes, as that bank's guard does, and prints only whether a word is there.
import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { sha256 } from "../lib/util.mjs";
import { guardedFiles, ROOT, words } from "../open/guard.mjs";
import { TOPICS as FIRST } from "./topics.mjs";
import { TOPICS as SECOND } from "./topics2.mjs";
import { TOPICS as THIRD } from "./topics3.mjs";

const TOPICS = [...FIRST, ...SECOND, ...THIRD];

/** What gives each away. */
const STEMS = {
  bells: "bell ring|bellring", canal: "narrowboat|lock closure", ferment: "kombucha|sauerkraut|scoby", stars: "telescope|meteor|stargaz", walling: "stone walling|drystone|walling course", fossils: "fossil|ammonite", radio: "amateur radio|ham radio|antenna", letterpress: "letterpress|typeset", cheese: "rennet|cheese ?making",
  ceilidh: "ceilidh|morris danc", pinball: "pinball", muster: "re-?enact|gambeson", bonsai: "bonsai", gecko: "geckos|vivarium|reptile", boulder: "bouldering|climbing wall", dip: "wild swim|cold water swim", roots: "genealog|parish register|ancestr(?!al)", kites: "\\bkites?\\b", upholstery: "upholster", coins: "numismat|coin collect|coin fair",
  solar: "\\binverter|solar panel", quilts: "quilt|patchwork", rockets: "model rocket|rocketry", litter: "litter ?pick", clocks: "horolog|clock repair|mainspring", aquarium: "aquarium|fish tank|\\btetras?\\b", archery: "archery|recurve", signing: "sign language|fingerspell", baskets: "basket weav|basketry|osier", hives: "beekeep|\\bhives?\\b|apiary",
  pottery: "pottery|ceramics class|throwing wheel", choir: "\\bchoir|choral", railway: "model railway|model train", darkroom: "darkroom|photographic paper|film photography", foraging: "forag", fencing: "fencing club|fencing lesson|\\bsabre\\b", typewriters: "typewriter(?!\")", turning: "woodturn|\\blathe", chickens: "chicken coop|\\bhens\\b|poultry", glass: "stained glass|leaded window",
  falconry: "falconr|birds of prey", rollers: "roller ?skat|roller derby", curling: "\\bcurling\\b(?! tongs)", puppets: "puppet|marionette",
  mosaic: "\\bmosaics?\\b|tesserae", lace: "bobbin lace|lacemak", detecting: "metal detect", geocache: "geocach", calligraphy: "calligraph|copperplate", soap: "soap ?mak|homemade soap", juggling: "juggl|unicycl|circus skill", cacti: "\\bcactus\\b|\\bcacti\\b|succulent", gliding: "gliding|\\bglider\\b", croquet: "croquet",
};
const SKIP = /\/(node_modules|holdout|content|thousand|accounts|out)(\/|$)|truth\.jsonl|read\.jsonl|manifest\.json|reading\.json|photos\.json/;
const walk = (dir) => readdirSync(dir, { withFileTypes: true }).flatMap((e) => { const p = join(dir, e.name); return SKIP.test(p) ? [] : e.isDirectory() ? walk(p) : /\.(mjs|json|jsonl|txt|ts)$/.test(p) ? [p] : []; });
const files = [...walk(join(ROOT, "supabase/eval")), ...walk(join(ROOT, "supabase/tests")).filter((f) => /eval|inbox|open|understand/.test(f)), ...guardedFiles(), join(ROOT, "ios/ClearlistTests/FilingLearningScenarios.json"), join(ROOT, "ios/ClearlistTests/ListPurposeVectors.json")];
const texts = files.map((f) => [f.slice(ROOT.length), readFileSync(f, "utf8").toLowerCase()]);
const versions = JSON.parse(readFileSync(join(ROOT, "supabase/eval/open/holdout.lock.json"), "utf8")).versions, guard = versions[Object.keys(versions).at(-1)].guard;
let wrong = 0;
for (const t of TOPICS.filter((t) => STEMS[t.key])) {
  const re = new RegExp(STEMS[t.key]), found = texts.filter(([, s]) => re.test(s)).map(([f]) => f);
  const held = [...words(STEMS[t.key].replace(/\\b|[?|()!]/g, " "))].some((w) => w.length >= 6 && guard[sha256(`open-guard:${w}`)]);
  if (found.length || held) { if (t.rare) wrong++; console.log(`${t.key}${t.rare ? " (called rare!)" : ""} is known: ${held ? "a word of the held-out bank's; " : ""}${found.slice(0, 4).join(", ")}${found.length > 4 ? ` and ${found.length - 4} more` : ""}`); }
}
console.log(`${TOPICS.filter((t) => t.rare).length} topics are called rare, ${wrong} of them wrongly`);
process.exitCode = wrong ? 1 : 0;
