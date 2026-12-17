/** The AI trip planner with Apple (design §6, AI trips plan B5b): `resolve` looks for each candidate's place near its
 *  stop and asks for the routes the scheduler may use, within the run's Apple allowance; `schedule` is schedule.ts's.
 *
 *  A generated name is a search term, not proof that a place exists: a candidate gets a place only when Apple finds one
 *  within SEARCH_RADIUS_KM of its stop whose name shares a distinctive word with the candidate's name or query (not the
 *  town's own name, not a venue word such as "museum"), and no other result as good is somewhere else (a chain, or two
 *  namesakes: ambiguous). Otherwise it stays an Idea that needs checking. Routes are asked in `routePairs` order (each
 *  candidate with its stop's base, then with the nearest few of its stop's timed plans on the scope's days, then with
 *  the others; at most ROUTE_PAIRS_MAX pairs), for the modes the chosen transport can use, until the run's cap
 *  (APPLE_CALLS_PER_RUN), the `trip-ai` budget, a breaker or the stage's deadline (APPLE_STAGE_MS) stops them; the
 *  scheduler falls back for the rest and marks those rows as needing checking. The work is linear in the trip's plans
 *  and bounded by what the run's Apple calls can carry (F1 review M2), so a large upload can't hold the worker's CPU.
 *  Nothing from Apple goes back to the model: the model stage ran before, and a reschedule reuses these results
 *  without it. */

import type { Candidate, Planner } from "./generate.ts";
import type { TripAIMaps } from "./apple.ts";
import { AMBIGUOUS_METRES, APPLE_CALLS_PER_RUN, APPLE_STAGE_MS, SEARCH_RADIUS_KM } from "./limits.ts";
import { type LatLng, metres, normalizeName, type Resolved, routePairs, schedule } from "./schedule.ts";
import type { DraftPlace, SnapshotNode, Transport, TravelMode } from "./types.ts";

/** Words that say what kind of place it is, not which one: sharing only these is no match. Articles too. */
const GENERIC = new Set(("museum museo musee museu muzeum gallery galleria galerie galeria restaurant ristorante restaurante trattoria "
  + "osteria taverna pizzeria cafe caffe coffee bar pub bistro brasserie bakery park parc parco parque garden gardens jardin jardins "
  + "giardino giardini church chiesa eglise iglesia igreja chapel castle castello chateau castillo palace palazzo palais palacio "
  + "square piazza place plaza platz market mercato marche mercado markt street via rue calle strasse beach spiaggia plage playa "
  + "tower torre tour bridge ponte pont puente hotel shop store centre center city town old new historic national royal the and "
  + "des del della delle dei degli las los der die das von van und san santa santo saint sainte").split(" "));

/** The distinctive words of [s]: normalised, three or more letters or digits, no venue words. */
const words = (s: string) => normalizeName(s).split(" ").filter(w => [...w].length >= 3 && !GENERIC.has(w));

/** [listId]'s node and its ancestors, nearest first. */
function lineage(nodes: Map<string, SnapshotNode>, listId: string): SnapshotNode[] {
  const out: SnapshotNode[] = [];
  for (let n = nodes.get(listId); n && out.length < 4; n = n.parentId ? nodes.get(n.parentId) : undefined) out.push(n);
  return out;
}

/** Where to search for a stop's activities: its place, else its nearest ancestor's. */
export function anchorOf(nodes: Map<string, SnapshotNode>, listId: string): LatLng | null {
  const p = lineage(nodes, listId).find(n => n.place)?.place;
  return p ? { lat: p.lat, lng: p.lng } : null;
}

/** The model's search text as Apple gets it: trimmed, spaces folded, 2-100 code points; else null. */
export function searchQuery(q: string): string | null {
  const s = q.trim().replace(/\s+/g, " ");
  const n = [...s].length;
  return n >= 2 && n <= 100 ? s : null;
}

/** The place for [c] among [found] (Apple's order), searched near [anchor] on a stop whose own and ancestors' names
 *  and place names are [town]; null when none is close enough and plausible, or the best is ambiguous. */
export function choosePlace(c: Candidate, found: DraftPlace[], anchor: LatLng, town: string[]): DraftPlace | null {
  // The town's words never count, so the town itself (or its namesakes) never matches.
  const townWords = new Set(town.flatMap(words));
  const wanted = new Set([...words(c.name), ...words(c.query)].filter(w => !townWords.has(w)));
  if (wanted.size === 0) return null;
  const exactName = normalizeName(c.name);
  const scored = found.flatMap((p, i) => {
    const name = normalizeName(p.name);
    if (metres(anchor, p) > SEARCH_RADIUS_KM * 1000) return [];
    const shared = new Set(words(p.name).filter(w => wanted.has(w))).size;
    return shared > 0 ? [{ p, i, exact: name === exactName, shared }] : [];
  });
  if (scored.length === 0) return null;
  scored.sort((a, b) => Number(b.exact) - Number(a.exact) || b.shared - a.shared || a.i - b.i);
  const [best] = scored;
  const rival = scored.some(s => s !== best && s.exact === best.exact && s.shared === best.shared && metres(s.p, best.p) > AMBIGUOUS_METRES);
  return rival ? null : best.p;
}

/** The modes the scheduler can use with [transport] (schedule.ts `leg`): a car drives every leg; else walking,
 *  transit and (for a taxi) driving, in that order. */
export function modesFor(transport: readonly Transport[]): TravelMode[] {
  if (transport.includes("car")) return ["drive"];
  return [...(transport.includes("walk") ? ["walk" as const] : []), ...(transport.includes("transit") ? ["transit" as const] : []),
    ...(transport.includes("taxi") ? ["drive" as const] : [])];
}

const iso = (ms: number) => new Date(Math.floor(ms / 1000) * 1000).toISOString().replace(/\.\d{3}Z$/, "Z");

/** The planner a generation uses: Apple's places and routes (at most [cap] calls, for at most [stageMs]), then the
 *  scheduler. */
export function applePlanner(maps: TripAIMaps, { cap = APPLE_CALLS_PER_RUN, stageMs = APPLE_STAGE_MS } = {}): Planner<Resolved> {
  return {
    async resolve(input, candidates, signal) {
      const session = maps.session(input.actor, cap, signal, stageMs);
      try {
        const nodes = new Map(input.snapshot.nodes.map(n => [n.id, n]));
        const anchors = candidates.map(c => anchorOf(nodes, c.listId));
        const found = await session.search(candidates.map((c, i) => {
          const query = searchQuery(c.query);
          const near = anchors[i];
          return query && near ? { query, near } : null;
        }));
        const places = candidates.map((c, i) => {
          const list = found[i];
          const near = anchors[i];
          if (!list || !near) return null;
          const town = lineage(nodes, c.listId).flatMap(n => [n.name, ...(n.place ? [n.place.name] : [])]);
          return choosePlace(c, list, near, town);
        });
        const modes = modesFor(input.preferences.transport);
        const legs = routePairs(input, { candidates, places }).flatMap(p => modes.map(mode => ({ mode, from: p.from, to: p.to })));
        const routes = legs.length ? await session.routes(legs) : {};
        const checkedAt = Object.values(routes).some(v => typeof v === "number") ? iso(maps.now()) : null;
        return { resolved: { candidates, places, routes, checkedAt }, appleCalls: session.calls };
      } finally {
        session.close();
      }
    },
    schedule,
  };
}
