/** The assistant handler (Ask ClearList; API_CONTRACT §17). A signed-in person only; what they may see and change is
 *  decided by the database as them. SDK-free like the other handlers. Logs codes, counts and times only. */

import { authenticate, jwtUserWithNames, type ServiceClient } from "../_shared/auth.ts";
import { fail, json, postHandler, readObject } from "../_shared/http.ts";
import { isObject } from "../_shared/json.ts";
import { cleanText } from "../_shared/notice-text.ts";
import { readRequest, type Scope } from "../_shared/ai/contract.ts";
import { ask, type GatewayDeps, type GatewayError, oversized } from "../_shared/ai/gateway.ts";
import { ledgerOver } from "../_shared/ai/ledger.ts";
import { approvalToken, boundsOf, checkApproval, idempotencyKey, MAX_PROPOSALS, only, type Proposal, readProposal, readUndo, rebound, type Step, type Undo, undoToken } from "../_shared/ai/proposals.ts";
import { aboutLists, LIST_KINDS, LIST_LIMITS, type ListToRead, mayRead, readMenu } from "../_shared/ai/lists.ts";
import { PURPOSES } from "../_shared/ai/purposes.ts";
import { RECIPE_PICTURES } from "../_shared/ai/recipe-pages.ts";
import { readPictures, recipeFrom } from "../_shared/ai/recipes.ts";
import { current, isUuid, namesIn, type PersonRpc, resolve } from "./records.ts";

/** The most a request may be, and the most one with a recipe's pictures may be. */
export const MAX_BODY_BYTES = 262_144, MAX_PICTURES_BYTES = RECIPE_PICTURES.chars + 1_024;
const FEATURE = "assistant", LISTS = "lists", RECIPES = "recipes", PURPOSE = "assistant.command";
/** The feature an op's status and consent are for. */
const STATUS_OF: Readonly<Record<string, string>> = { status: FEATURE, lists_status: LISTS, recipe_status: RECIPES };
const CONSENT_TO: Readonly<Record<string, string>> = { consent: FEATURE, lists_consent: LISTS, recipe_consent: RECIPES };
/** The notice that covers the menu (API_CONTRACT §20); version 1 covers `lists` alone. */
const MENU_NOTICE = 2, MAX_LOCKS_SET = 200;

export interface AssistantDeps {
  /** The service role's client: who a session belongs to, the switch, consent and the ledger. */
  client: ServiceClient;
  /** The database as the person whose session this is: row-level security and the list rules apply. */
  person(jwt: string): Pick<ServiceClient, "rpc">;
  /** Null until the provider's key is set. */
  providers: GatewayDeps["providers"] | null;
  /** As GatewayDeps.second. */
  second?: string | null;
  /** Signs approvals and undos; at least 32 characters. */
  approvalKey: string;
  now(): number;
  sleep?: GatewayDeps["sleep"];
}

type Lock = { id: string; state: "private" | "open" };
type ListsState = { agreed: number | null; menu: boolean; private: Lock[] };
type Status = { available: boolean; consent: boolean; consent_version: number; rate_limited: boolean };
/** The actions the server carries out itself on a shared list. Anything else, once approved, is the app's to do. */
const CARRIED: ReadonlySet<string> = new Set(["item.add", "item.mark", "assignment.propose", "trip.change"]);
const OUTCOMES: ReadonlySet<string> = new Set(["done", "pending", "already", "changed", "not_found", "read_only", "refused", "dates", "needs_app"]);

// ---------------------------------------------------------------- answers

const invalid = () => fail(422, "invalid_request", "Invalid request");
const unavailable = () => fail(403, "ask_unavailable", "Ask isn't available");
const notFound = () => fail(404, "not_found", "Not found");

const FAILURES: Readonly<Record<GatewayError, [number, string, string]>> = {
  invalid_request: [422, "invalid_request", "Invalid request"], unknown_purpose: [422, "invalid_request", "Invalid request"],
  not_found: [404, "not_found", "Not found"],
  too_large: [413, "too_large", "That is too much to ask about at once"], egress_refused: [422, "cannot_send", "This can't be asked"],
  provider_not_implemented: [403, "ask_unavailable", "Ask isn't available"], disabled: [403, "ask_unavailable", "Ask isn't available"],
  consent_required: [403, "consent_required", "Consent is needed first"],
  limit_reached: [429, "limit_reached", "No questions left this month"],
  busy: [429, "rate_limited", "Too many questions at once"], rate_limited: [429, "rate_limited", "Too many questions at once"],
  paused: [503, "paused", "Ask is resting. Try again later"],
  in_progress: [409, "in_progress", "Still working on it"], already_answered: [409, "already_answered", "Already answered"],
  unavailable: [503, "try_again", "Couldn't answer. Try again"], timeout: [504, "try_again", "Couldn't answer. Try again"],
  model_refused: [422, "no_answer", "No answer to that"], invalid_output: [502, "no_answer", "No answer to that"],
};

function refused(error: GatewayError, retryAfterS: number | null): Response {
  const [status, code, message] = FAILURES[error];
  const res = fail(status, code, message, retryAfterS === null ? {} : { retryAfter: retryAfterS });
  if (retryAfterS !== null) res.headers.set("Retry-After", String(retryAfterS));
  return res;
}

/** The lists a person's phone asks about, strictly. `own`: the words of a list only they can reach, which the phone knows best;
 *  null for a shared one, which the server reads itself. */
function readLists(v: unknown): { id: string; own: ListToRead | null }[] | null {
  if (!Array.isArray(v) || v.length === 0 || v.length > LIST_LIMITS.lists) return null;
  const text = (t: unknown): t is string => typeof t === "string" && t.length <= LIST_LIMITS.name;
  const out = v.map((l) => {
    if (!only(l, ["id", "own"]) || !isUuid(l.id)) return null;
    if (l.own === null) return { id: l.id.toLowerCase(), own: null };
    const o = l.own;
    if (!only(o, ["name", "kind", "items"]) || !text(o.name) || !(LIST_KINDS as readonly unknown[]).includes(o.kind)
      || !Array.isArray(o.items) || o.items.length > LIST_LIMITS.items || !o.items.every(text)) return null;
    return { id: l.id.toLowerCase(), own: o as ListToRead };
  });
  return out.includes(null) || new Set(out.map((l) => l!.id)).size !== out.length ? null : out as { id: string; own: ListToRead | null }[];
}

/** The locks a phone sets (API_CONTRACT §20.3), strictly. */
function readLocks(v: unknown): { id: string; state: string }[] | null {
  if (!Array.isArray(v) || v.length > MAX_LOCKS_SET) return null;
  const out = v.map((l) => only(l, ["id", "state"]) && isUuid(l.id) && ["private", "open", "auto"].includes(l.state as string) ? { id: l.id.toLowerCase(), state: l.state as string } : null);
  return out.includes(null) || new Set(out.map((l) => l!.id)).size !== out.length ? null : out as { id: string; state: string }[];
}

// ---------------------------------------------------------------- the database

/** `rpc` that gives the function's result or throws the database's refusal. */
const over = (client: Pick<ServiceClient, "rpc">): PersonRpc => async (fn, args) => {
  const { data, error } = await client.rpc(fn, args);
  if (error) throw Object.assign(new Error(`${fn} failed`), { refusal: isObject(error) ? { code: error.code, hint: error.hint } : {} });
  return data;
};
/** A refusal the caller can be told of; anything else is thrown on, and is a 500. */
function known(e: unknown): Response {
  const refusal = isObject(e) && isObject((e as { refusal?: unknown }).refusal) ? (e as { refusal: { code?: unknown; hint?: unknown } }).refusal : null;
  if (refusal?.hint === "account_unavailable") return fail(403, "account_unavailable", "Account unavailable");
  if (refusal?.hint === "ask_unavailable") return unavailable();
  if (refusal?.hint === "consent_required") return fail(403, "consent_required", "Consent is needed first", { consent_version: MENU_NOTICE });
  if (refusal?.hint === "too_large") return refused("too_large", null);
  // 22023 is ours, or an unknown time zone.
  if (refusal?.code === "22023") return invalid();
  throw e;
}

// ---------------------------------------------------------------- the handler

export function createAssistantHandler(deps: AssistantDeps): (req: Request) => Promise<Response> {
  const service = over(deps.client);
  const configured = deps.providers !== null && deps.approvalKey.length >= 32;
  const nowS = () => deps.now() / 1000;

  /** A count of what was done with a proposal, for the operator's figures: no person, and it never fails the request. */
  const count = async (event: "edited" | "approved" | "undone") => {
    try {
      await ledgerOver(service).measure({ purpose: PURPOSE, model: PURPOSES[PURPOSE].models[0], event });
    } catch { /* the figures never fail a request */ }
  };

  async function statusOf(user: string, feature: string): Promise<Status> {
    const s = await service("clearlist_ai_feature_status", { p_user: user, p_feature: feature });
    if (!isObject(s) || typeof s.available !== "boolean" || typeof s.consent !== "boolean" || typeof s.consent_version !== "number" || typeof s.rate_limited !== "boolean") throw new Error("Invalid status");
    return { available: (feature === FEATURE ? configured : deps.providers !== null) && s.available, consent: s.consent, consent_version: s.consent_version, rate_limited: s.rate_limited };
  }
  /** Asking and approving need Ask to be on and the person's consent, and asking a place in the minute: looked at each time,
   *  before anything is read. Null when they hold. The ledger checks all of it again before a call. */
  async function closed(user: string, asking: boolean, feature = FEATURE): Promise<Response | null> {
    const s = await statusOf(user, feature);
    if (!s.available) return unavailable();
    if (!s.consent) return fail(403, "consent_required", "Consent is needed first", { consent_version: s.consent_version });
    return asking && s.rate_limited ? refused("rate_limited", 60) : null;
  }
  async function status(user: string, feature: string): Promise<Response> {
    if (feature === LISTS) return await listsStatus(user);
    const { available, consent, consent_version } = await statusOf(user, feature);
    return json({ v: 1, available, consent, consent_version });
  }
  /** What the server keeps of the person's lists for the AI: which notice they agreed to and their locks. */
  async function listsState(user: string): Promise<ListsState> {
    const s = await service("clearlist_ai_lists_state", { p_user: user });
    if (!isObject(s) || typeof s.menu !== "boolean" || !Array.isArray(s.private)) throw new Error("Invalid lists state");
    return s as ListsState;
  }
  async function listsStatus(user: string): Promise<Response> {
    const [s, l] = await Promise.all([statusOf(user, LISTS), listsState(user)]);
    return json({ v: 1, available: s.available, consent: s.consent, consent_version: s.consent_version, agreed: l.agreed, menu: s.available && l.menu, private: l.private });
  }
  /** Locks, which need no agreement and no switch: they only keep something back. */
  async function setLocks(user: string, body: Record<string, unknown>): Promise<Response> {
    const set = readLocks(body.set);
    return set ? json({ v: 1, private: await service("clearlist_ai_set_list_locks", { p_user: user, p_set: set }) }) : invalid();
  }
  /** The menu the person's captures are read with. The database holds back what is locked, whatever was sent. */
  async function setMenu(user: string, body: Record<string, unknown>): Promise<Response> {
    const lists = readMenu(body.lists);
    if (!lists) return invalid();
    if (lists.length > 0 && !(await statusOf(user, LISTS)).available) return unavailable();
    const r = await service("clearlist_ai_set_list_menu", { p_user: user, p_lists: lists });
    if (!isObject(r)) throw new Error("Invalid menu");
    return typeof r.retry_after === "number" ? refused("rate_limited", r.retry_after) : json({ v: 1, kept: r.kept, left_out: r.left_out });
  }
  /** Where a proposal was shown: signed into its approval, so it is good for that place only. */
  const stepOf = (user: string, { requestId, index }: Record<string, unknown>): Step | null =>
    isUuid(requestId) && Number.isInteger(index) && index as number >= 0 && index as number < MAX_PROPOSALS ? { user, requestId, index: index as number } : null;

  async function answer(user: Scope & { names: string[] }, person: PersonRpc, body: Record<string, unknown>): Promise<Response> {
    const request = readRequest(body.request);
    if (!request || request.purpose !== PURPOSE || !Array.isArray(body.picked) || body.picked.length > 30 || !body.picked.every(isUuid)) return invalid();
    if (oversized(request, PURPOSES[PURPOSE])) return refused("too_large", null);
    const records = await resolve(person, request.context, body.picked, request.timeZone);
    if (!records.ok) return records.error === "not_found" ? notFound() : fail(422, "list_not_picked", "Choose the shared list first");
    const known = await service("clearlist_assistant_names", { p_user: user.userId });
    const knownNames = namesIn([...user.names, ...known as string[]], records.context, [request.command, ...request.evidence.map((e) => e.text)]);
    if (knownNames === null) return refused("too_large", null);
    const outcome = await ask(body.request, { userId: user.userId, knownNames }, {
      ledger: ledgerOver(service), providers: deps.providers!, lookUp: () => Promise.resolve(records.context), now: deps.now, sleep: deps.sleep, second: deps.second,
      log: (line) => console.log(JSON.stringify({ fn: "assistant", ...line })),
    });
    if (!outcome.ok) return refused(outcome.error, outcome.retryAfterS);
    // One token for each proposal that needs a yes, in the proposals' order.
    const approvals = await Promise.all(outcome.result.proposals.map((p, index) =>
      p.needsApproval ? approvalToken(p, { user: user.userId, requestId: request.requestId, index }, nowS(), deps.approvalKey) : null));
    return json({ v: 1, ...outcome.result, approvals });
  }

  /** What each of the person's lists is for (API_CONTRACT §17.9). The phone names the lists; whose they are, and what of a
   *  shared one may be read, is the database's to say, as the person. A list that can't be read is answered with why. */
  async function lists(user: Scope & { names: string[] }, person: PersonRpc, body: Record<string, unknown>): Promise<Response> {
    const asked = readLists(body.lists);
    if (!asked || !isUuid(body.unit) || typeof body.locale !== "string" || !/^[A-Za-z]{2,3}(?:[_-][A-Za-z0-9]{2,8}){0,3}$/.test(body.locale)) return invalid();
    const held = await person("clearlist_lists_to_read", { p_lists: asked.map((l) => l.id) });
    if (!Array.isArray(held) || held.length !== asked.length) throw new Error("Invalid lists");
    const [known, { agreed, private: locks }] = await Promise.all([service("clearlist_assistant_names", { p_user: user.userId }), listsState(user.userId)]);
    const names = [...user.names, ...known as string[]], lock = new Map(locks.map((l) => [l.id, l.state]));
    const read: { id: string; list: ListToRead }[] = [], skipped = new Map<string, string>();
    asked.forEach(({ id, own }, i) => {
      const h = held[i] as { personal: boolean; name: string; type: string; items: string[]; unknown: boolean } | null;
      // Not theirs, or only on their phone; or the phone took it for private and it is shared, or the other way round.
      if (h === null || h.personal !== (own !== null)) return skipped.set(id, "not_found");
      // Locked by the person; or shared, which starts locked for whoever agreed to the notice that says so.
      if (lock.get(id) === "private" || ((agreed ?? 0) >= MENU_NOTICE && own === null && lock.get(id) !== "open")) return skipped.set(id, "private");
      const list = own ?? { name: h.name, kind: h.type, items: h.items };
      if (own === null && h.items.length === 0 && h.unknown) return skipped.set(id, "unknown");
      if (cleanText(list.name) === "") return skipped.set(id, "empty");
      const there = namesIn(names, [], [list.name, ...list.items]);
      if (there === null) return skipped.set(id, "unknown");
      if (!mayRead(list, there)) return skipped.set(id, "sensitive");
      read.push({ id, list });
    });
    const words = new Map<string, string[]>();
    if (read.length > 0) {
      const knownNames = namesIn(names, [], read.flatMap(({ list }) => [list.name, ...list.items]));
      if (knownNames === null) return refused("too_large", null);
      const outcome = await aboutLists(read.map((r) => r.list), body.unit, body.locale, { userId: user.userId, knownNames },
        { ledger: ledgerOver(service), providers: deps.providers!, now: deps.now, log: (line) => console.log(JSON.stringify({ fn: "assistant", ...line })) });
      if (!outcome.ok) return refused(outcome.error, outcome.retryAfterS);
      read.forEach(({ id }, i) => words.set(id, outcome.value[i]));
    }
    return json({ v: 1, lists: asked.map(({ id }) => words.has(id) ? { id, words: words.get(id) } : { id, skipped: skipped.get(id) }) });
  }

  /** The recipe in the person's pictures (API_CONTRACT §21), for them to check: nothing is saved here. */
  async function recipe(user: string, body: Record<string, unknown>): Promise<Response> {
    const pictures = readPictures(body.pictures);
    if (pictures === "too_large") return refused("too_large", null);
    if (pictures === "invalid" || !isUuid(body.unit)) return invalid();
    const outcome = await recipeFrom(pictures, body.unit, user,
      { ledger: ledgerOver(service), providers: deps.providers!, now: deps.now, log: (line) => console.log(JSON.stringify({ fn: "assistant", ...line })) });
    return outcome.ok ? json({ v: 1, recipe: outcome.value }) : refused(outcome.error, outcome.retryAfterS);
  }

  /** The proposal with the records it names as they are now, or null when one can't be seen. */
  async function asItStands(person: PersonRpc, p: Proposal, zone: string): Promise<Proposal | null> {
    const bounds = boundsOf(p), now = await current(person, bounds, zone);
    return now.includes(null) ? null : rebound(p, (b) => now[bounds.findIndex((x) => x.type === b.type && x.id === b.id)]!);
  }

  /** An edited proposal, checked again and with a token of its own. */
  async function revise(user: string, person: PersonRpc, body: Record<string, unknown>): Promise<Response> {
    const sent = readProposal(body.proposal), step = stepOf(user, body);
    if (!sent || !sent.needsApproval || !step || typeof body.timeZone !== "string") return invalid();
    const proposal = await asItStands(person, sent, body.timeZone);
    if (!proposal) return notFound();
    await count("edited");
    return json({ v: 1, proposal, approval: await approvalToken(proposal, step, nowS(), deps.approvalKey) });
  }

  /** What `body.token` approves, carried out once if it still stands. */
  async function approve(user: string, person: PersonRpc, body: Record<string, unknown>): Promise<Response> {
    const p = readProposal(body.proposal), step = stepOf(user, body);
    if (!p || !p.needsApproval || !step || typeof body.timeZone !== "string") return invalid();
    const token = await checkApproval(body.token, p, step, nowS(), deps.approvalKey);
    if (token !== "ok") return fail(409, token === "expired" ? "approval_expired" : "approval_invalid", "Look at it again and approve it again");
    // The token covers the request and the place the key is made from, so one approval is carried out once, however often it is sent.
    const key = await idempotencyKey(user, step.requestId, step.index, p);
    if (p.target?.shared && CARRIED.has(p.action) && !(p.action === "trip.change" && (p.params.field === "destination" || p.params.field === "note"))) {
      // The database reads the target again as the person, in the transaction that changes it, and compares its revision.
      const params = p.action === "assignment.propose" ? { assignee: (p.params.assignee as { id: string }).id } : p.params;
      const r = await person("clearlist_assistant_apply", { p_action: p.action, p_target: p.target.id, p_revision: p.target.revision, p_params: params, p_key: key, p_zone: body.timeZone });
      if (!isObject(r) || !OUTCOMES.has(r.state as string)) throw new Error("Invalid outcome");
      const undo = r.undo === null ? null : await undoToken({ action: p.action, target: p.target.id, undo: r.undo } as Undo, user, nowS(), deps.approvalKey);
      if (r.state === "done") await count("approved");
      return json({ v: 1, state: r.state, undo, key });
    }
    // The app's to do. Every shared record it names must still be there, at the revision shown, and nothing sent as private
    // may have become shared.
    const bounds = boundsOf(p), now = await current(person, bounds, body.timeZone);
    const state = now.includes(null) ? "not_found" : now.some((b, i) => b!.revision !== bounds[i].revision || b!.shared !== bounds[i].shared) ? "changed" : "device";
    if (state === "device") await count("approved");
    return json({ v: 1, state, undo: null, key });
  }

  async function undo(user: string, person: PersonRpc, body: Record<string, unknown>): Promise<Response> {
    if (!configured) return unavailable();
    const u = await readUndo(body.undo, user, nowS(), deps.approvalKey);
    if (typeof u === "string") return fail(409, u === "expired" ? "undo_expired" : "undo_invalid", "This can't be undone here any more");
    const r = await person("clearlist_assistant_undo", { p_action: u.action, p_target: u.target, p_undo: u.undo });
    if (!isObject(r) || typeof r.state !== "string") throw new Error("Invalid outcome");
    if (r.state === "undone" || r.state === "partly") await count("undone");
    return json({ v: 1, state: r.state, kept: r.kept });
  }

  return postHandler(async (req) => {
    let jwt = "";
    const user = await authenticate(req, (token) => { jwt = token; return jwtUserWithNames(deps.client, token); });
    if (user instanceof Response) return user;
    const body = await readObject(req, MAX_PICTURES_BYTES);
    if (body instanceof Response) return body;
    // Only a recipe's pictures are that long.
    if (body.op !== "recipe" && new TextEncoder().encode(JSON.stringify(body)).length > MAX_BODY_BYTES) return fail(413, "body_too_large", "Request body too large");
    let own: ReturnType<AssistantDeps["person"]> | undefined;
    const person = over({ rpc: (fn, args) => (own ??= deps.person(jwt)).rpc(fn, args) });
    try {
      const op = typeof body.op === "string" ? body.op : "";
      if (Object.hasOwn(STATUS_OF, op) && only(body, ["op"])) return await status(user.id, STATUS_OF[op]);
      if (Object.hasOwn(CONSENT_TO, op) && only(body, ["op", "version"]) && (body.version === null || Number.isSafeInteger(body.version))) {
        const feature = CONSENT_TO[op];
        // Agreeing needs the feature to be there. Taking it back never does.
        if (body.version !== null && !(await statusOf(user.id, feature)).available) return unavailable();
        await service("clearlist_ai_set_consent", { p_user: user.id, p_feature: feature, p_version: body.version });
        return await status(user.id, feature);
      }
      if (body.op === "undo" && only(body, ["op", "undo"])) return await undo(user.id, person, body);
      if (body.op === "lists_private" && only(body, ["op", "set"])) return await setLocks(user.id, body);
      if (body.op === "lists_menu" && only(body, ["op", "lists"])) return await setMenu(user.id, body);
      if (body.op === "lists" && only(body, ["op", "unit", "locale", "lists"])) {
        return await closed(user.id, true, LISTS) ?? await lists({ userId: user.id, names: user.knownNames }, person, body);
      }
      if (op === "recipe" && only(body, ["op", "unit", "pictures"])) return await closed(user.id, true, RECIPES) ?? await recipe(user.id, body);
      const run = body.op === "ask" && only(body, ["op", "request", "picked"]) ? () => answer({ userId: user.id, names: user.knownNames }, person, body)
        : body.op === "revise" && only(body, ["op", "requestId", "index", "proposal", "timeZone"]) ? () => revise(user.id, person, body)
        : body.op === "approve" && only(body, ["op", "requestId", "index", "proposal", "token", "timeZone"]) ? () => approve(user.id, person, body) : null;
      return run ? await closed(user.id, body.op === "ask") ?? await run() : invalid();
    } catch (e) {
      return known(e);
    }
  });
}
