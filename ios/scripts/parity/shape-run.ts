// The server's booking shape over the same inputs as the apps', one answer a line; then each input again with a few
// fields swapped for the wrong type, which must not throw. Usage: shape-run.ts <inputs.jsonl> <seed>.
import { readFileSync } from "node:fs";
import { classifyBooking } from "../../../supabase/functions/_shared/inbox/shape.ts";

const [file, seed] = process.argv.slice(2);
let state = BigInt(seed) + 7n;
const random = (below: number) => {
  state = BigInt.asUintN(64, state * 6364136223846793005n + 1442695040888963407n);
  return Number((state >> 33n) % BigInt(below));
};
const junk = [null, 0, -1, 1e308, true, "", "x", [], {}, [null], { date: 5 }, [{ id: 1 }], "2027-01-01"];
const spoil = (value: unknown): unknown => {
  if (random(8) === 0) return junk[random(junk.length)];
  if (Array.isArray(value)) return value.map(spoil);
  if (value && typeof value === "object") return Object.fromEntries(Object.entries(value).map(([k, v]) => [k, spoil(v)]));
  return value;
};
let spoiled = 0;
for (const text of readFileSync(file, "utf8").split("\n").filter(Boolean)) {
  const input = JSON.parse(text);
  console.log(JSON.stringify(classifyBooking(input)));
  classifyBooking(spoil(input));
  spoiled++;
}
console.error(`shape: ${spoiled} wrong-typed inputs, none threw`);
