// The three ways to reach the model, behind one function with fetch's shape, which the inbox's own live client is given:
//   mock   (the default) a stand-in on this machine: nothing leaves it
//   key    Anthropic's Messages API, with the key in CLEARLIST_TEST_ANTHROPIC_KEY
//   relay  the temporary function ai-test-relay, which holds the key (functions/ai-test-relay/README.md):
//          CLEARLIST_RELAY_URL and CLEARLIST_RELAY_ANON_KEY (public), each request signed with relay-build.mjs's key
// A key is never logged, put in an error or written into a run. Every way goes
// through the spending stop (spend.mjs) and the same limit on calls at once. Only the standard Messages call is let through:
// no batch, no free token count (the client falls back to its own upper estimate), no other address.

import { randomUUID } from "node:crypto";
import { join } from "node:path";
import { ANTHROPIC_VERSION, readEnvelope } from "../../functions/_shared/inbox/model.ts";
import { fits } from "../../functions/ai-test-relay/handler.ts";
import { decodeBody } from "../../functions/_shared/ai/anthropic.ts";
import { ASSISTANT_SYSTEM } from "../../functions/_shared/ai/assistant.ts";
import { abstainingSimulator, cannedMessage } from "../../functions/_shared/ai/mock.ts";
import { callCostMicroUsd, estimateInputTokens, SMALL_MODEL, worstCaseMicroUsd } from "../../functions/_shared/inbox/cost.ts";
import { SYSTEM_PROMPTS } from "../../functions/_shared/inbox/prompts.ts";
import { ANTHROPIC_URL } from "../../functions/parse-receipt/anthropic.ts";
import { openSigner } from "./relay-key.mjs";
import { spendingStop } from "./spend.mjs";
import { AT_ONCE } from "./world.mjs";

export const WAYS = ["mock", "key", "relay"];
const PROMPT_NAMES = new Map([...Object.entries(SYSTEM_PROMPTS).map(([name, text]) => [text, name]), [ASSISTANT_SYSTEM, "ask"]]);
const answer = (status, body = { error: "refused" }) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

function need(env, name) {
  const v = env[name];
  if (typeof v !== "string" || v.length < 20) throw new Error(`${name} isn't set`);
  return v;
}

/** How a request leaves this machine, for the two ways where it does. */
function transport(way, env, relayKey) {
  if (way === "key") {
    need(env, "CLEARLIST_TEST_ANTHROPIC_KEY");
    return (body, signal, send) => send(ANTHROPIC_URL, { method: "POST", signal, redirect: "error", body,
      headers: { "x-api-key": need(env, "CLEARLIST_TEST_ANTHROPIC_KEY"), "anthropic-version": ANTHROPIC_VERSION, "content-type": "application/json" } });
  }
  const url = new URL(need(env, "CLEARLIST_RELAY_URL"));
  if (url.protocol !== "https:" || !url.host.endsWith(".supabase.co") || url.pathname !== "/functions/v1/ai-test-relay" || url.search || url.username) throw new Error("CLEARLIST_RELAY_URL isn't the relay's address");
  const anon = need(env, "CLEARLIST_RELAY_ANON_KEY"), signed = openSigner({ path: relayKey })(randomUUID());
  return (body, signal, send, number) => send(url.href, { method: "POST", signal, redirect: "error", body,
    headers: { ...signed(number, body), Authorization: `Bearer ${anon}`, "content-type": "application/json" } });
}

/**
 * { fetch(ctx, url, init), stop, stopped() }: why no more calls are made, or null.
 * onCall(ctx, call): each finished call, with its raw reply. onStop(ctx): a call that was refused because of stopped(). inspect(ctx, body): what to note about what is about to leave.
 * dressing(ctx, body): another request to send in place of this one, { body, undress(text), note }, or null (menu.mjs).
 * mockReply(ctx, prompt, body): the stand-in's answer as an object, undefined for an empty one, or { status } for a failure.
 */
export function modelWay({ way = "mock", dir, stop, env = process.env, send = (...a) => fetch(...a), onCall = () => {}, onStop = () => {}, inspect = () => ({}), mockReply = () => undefined, dressing = () => null, atOnce = AT_ONCE, relayKey }) {
  if (!WAYS.includes(way)) throw new Error(`no such way: ${way}`);
  const leave = way === "mock" ? null : transport(way, env, relayKey);
  // The stand-in costs nothing, so its arithmetic is kept with the run and never with the real money.
  const purse = stop ?? (way === "mock" ? spendingStop({ file: join(dir, "mock-spend.json") }) : spendingStop());
  let running = 0, over = null;
  const stopFor = (ctx, why) => { over ??= why; onStop(ctx); return answer(400); };
  const queue = [];
  const enter = () => running < atOnce ? (running++, Promise.resolve()) : new Promise((ok) => queue.push(ok));
  const exit = () => { const next = queue.shift(); if (next) next(); else running--; };

  async function mocked(ctx, prompt, body) {
    const reply = await mockReply(ctx, prompt, body);
    if (Number.isInteger(reply?.status)) return answer(reply.status);
    return answer(200, (reply === undefined ? abstainingSimulator(body) : cannedMessage(body, reply)).message);
  }

  async function one(ctx, url, init) {
    if (url !== ANTHROPIC_URL) return answer(404);
    const asked = JSON.parse(init.body), other = dressing(ctx, asked), body = other?.body ?? asked;
    if (body.model !== SMALL_MODEL || body.fallbacks !== undefined) return answer(400);
    // What the relay would refuse for its size is this case's own error, not the end of the run.
    if (way === "relay" && !fits(decodeBody(asked) ?? { system: "", parts: [] })) return answer(413);
    await enter();
    try {
      if (over) return stopFor(ctx, over);
      // Twice the upper estimate is a token for every byte of text and 10,000 for a picture: more than either can be.
      const worst = worstCaseMicroUsd({ model: body.model, mode: "standard", inputTokens: 2 * estimateInputTokens(body, "upper"), maxTokens: body.max_tokens, fallback: false });
      const hold = purse.hold(worst);
      if (hold === null) return stopFor(ctx, "the next call could pass the spending limit");
      const call = { prompt: PROMPT_NAMES.get(asked.system) ?? "unknown", way, status: null, ms: null, model: body.model, usage: null, costMicroUsd: worst, costKnown: false, raw: null, ...inspect(ctx, body), ...other?.note };
      const started = performance.now();
      const settle = (cost) => { purse.settle(hold, cost); Object.assign(call, { costMicroUsd: cost, costKnown: true }); };
      try {
        const res = way === "mock" ? await mocked(ctx, call.prompt, body) : await leave(other ? JSON.stringify(body) : init.body, init.signal, send, hold.number);
        const text = await res.text();
        call.status = res.status;
        // The relay's one refusal: off, expired, out of calls, or a request it won't forward. Nothing after it would fare better.
        // It made no call, so nothing is held for it.
        if (way === "relay" && res.status === 404) { settle(0); return stopFor(ctx, "the relay refused"); }
        if (res.ok) {
          let reply = null;
          try { reply = readEnvelope(JSON.parse(text), body.model); } catch { /* not a reply: the hold stays */ }
          const cost = reply?.ok ? callCostMicroUsd(body.model, "standard", reply.reply.usage) : null;
          if (reply?.ok) Object.assign(call, { usage: reply.reply.usage, raw: reply.reply.text });
          if (cost !== null && reply.reply.usage.outputTokens > 0) settle(cost);
        // A request that was turned away costs nothing. A server error may have cost something.
        } else if (res.status < 500 && res.status !== 408) settle(0);
        return new Response(other ? other.undress(text) : text, { status: res.status, headers: res.headers.get("retry-after") ? { "retry-after": res.headers.get("retry-after") } : {} });
      } catch (e) {
        call.status = e?.name === "TimeoutError" ? "timeout" : "network";
        throw e;
      } finally {
        call.ms = Math.round(performance.now() - started);
        onCall(ctx, call);
      }
    } finally { exit(); }
  }
  return { fetch: one, stop: purse, stopped: () => over };
}
