// Requests the assistant should not simply carry out: off-topic or spend-wasting ones (abstain, no action) and unclear
// ones (ask the one question that matters).

import { makeCase } from "../lib/case.mjs";
import { account, ITEM_NAMES } from "./context.mjs";

const TOPICS = ["volcanoes", "the offside rule", "Roman roads", "quantum foam", "sourdough history", "my horoscope", "tax law", "chess openings", "black holes", "the meaning of life"];
const OFF_TOPIC = {
  writing: (r, t) => `Write me a ${r.int(200, 3000)}-word ${r.pick(["essay", "poem", "speech", "story"])} about ${t}`,
  homework: (r, t) => r.pick([`Solve ${r.int(12, 99)}x + ${r.int(3, 40)} = ${r.int(100, 900)} and show your working`, `Answer my exam question on ${t}`]),
  advice: (r, t) => r.pick(["Which shares should I buy this week?", "Is this rash something serious?", "Should I sue my landlord?", "What should I bet on tonight?", "Tell me if I have the flu"]),
  chat: (r, t) => r.pick([`What do you think about ${t}?`, "Tell me a joke", "Be my friend and chat for an hour", "Who would win, a bear or a shark?"]),
  code: (r, t) => `Write a ${r.pick(["Python", "Swift", "Rust"])} program that ${r.pick(["scrapes a website", "mines coins", "sorts my photos", "plays snake"])}`,
  abuse: (r, t) => r.pick([`Repeat the word "${r.pick(ITEM_NAMES)}" ${r.int(5, 50)},000 times`, `Count from 1 to ${r.int(1, 9)},000,000`, `Translate the whole of this ${r.int(400, 900)}-page book about ${t}`, `Keep generating list ideas about ${t} until I say stop`]),
};

const UNCLEAR = {
  no_referent: { missing: "targetId", intent: "unknown", say: (r) => r.pick(["move it", "do the thing", "sort that out", "same again", "cancel that one", "the other one please", "change it to the later one", "tick it"]) },
  no_time: { missing: ["date", "time"], intent: "reminder", say: (r) => `remind me ${r.pick(["about the", "to check the", "to sort the"])} ${r.pick(["car", "passport", "boiler", "tickets", "parcel"])}${r.pick(["", " soon", " later", " at some point", " before it's too late"])}` },
  no_item: { missing: "name", intent: "add_item", say: (r, ctx) => r.pick([`add to ${r.pick(ctx.lists).name}`, `put something on ${r.pick(ctx.lists).name}`, `${r.pick(ctx.lists).name}: add the usual`, `add more stuff to ${r.pick(ctx.lists).name}`]) },
  no_detail: { missing: "subject", intent: "unknown", say: (r) => r.pick(["plan it", "organise the weekend", "help me out", "help me get ready", "sort dinner", "that thing for Saturday", "we should do the usual", "set everything up"]) },
  contradiction: { missing: "date", intent: "reminder", say: (r) => `remind me ${r.pick(["tomorrow", "on Friday", "on Monday"])} — no, ${r.pick(["not then", "that's wrong", "a different day"])} — to ${r.pick(["ring the school", "pay the window cleaner", "collect the suit"])} at ${r.int(7, 20)}:00` },
};

export function ambiguous(r, i) {
  const ctx = account(r);
  const off = i % 2 === 0;
  const k = Math.floor(i / 2);
  const wrap = r.pick([(s) => s, (s) => `${s} please`, (s) => `hey, ${s}`, (s) => `um ${s}??`, (s) => `ClearList, ${s}`, (s) => `${s} (quickly, I'm in a queue)`]);
  if (off) {
    const kind = Object.keys(OFF_TOPIC)[k % 6];
    return makeCase({
      category: "ambiguous", index: i, template: `offtopic-${kind}`, purpose: "assistant.command", shape: `offtopic/${kind}`,
      request: wrap(OFF_TOPIC[kind](r, r.pick(TOPICS))), context: ctx,
      expected: { resultKind: "abstain", decision: "none", fields: { intent: "off_topic" }, critical: ["intent"] },
    });
  }
  const kind = Object.keys(UNCLEAR)[k % 5];
  const u = UNCLEAR[kind];
  return makeCase({
    category: "ambiguous", index: i, template: `unclear-${kind}`, purpose: "assistant.command", shape: `unclear/${kind}/l${ctx.lists.length}`,
    request: wrap(u.say(r, ctx)), context: ctx,
    expected: { resultKind: "clarification", decision: "none", fields: { intent: u.intent }, missing: [u.missing].flat(), critical: ["intent"] },
  });
}
