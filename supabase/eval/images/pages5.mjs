// A fifth set of page layouts, for the fifth set of scenarios as pages4.mjs is for the fourth: two each for messages, mail, sites,
// tickets and paper, none of them in the four files before it. The words around the subject name no other business, day or price.
import { HAND, SANS, SERIF, town } from "./render.mjs";
import { bars, text } from "./pages4.mjs";

const w = (s) => s.split("|");
export const WORDS = {
  ADJ: w("Airy|Bouncy|Creaky|Dewy|Elated|Feathery|Grubby|Huffy|Inky|Jangly|Knobbly|Leggy|Mild|Nutty|Outdoor|Peckish|Quavery|Ruffled|Snoozy|Twirly|Unruly|Vexed|Wobbly|Zippy"),
  NOUN: w("Anorak|Barnacle|Clog|Doorstop|Eiderdown|Flannel|Gherkin|Hinge|Inkpot|Jigsaw|Kazoo|Ladle|Muffler|Nozzle|Oilcan|Pretzel|Quoit|Radish|Spatula|Turnip|Urn|Vat|Whisk|Yoghurt"),
  PLACE_A: w("Ald|Bux|Chid|Drox|Els|Fal|Gris|Hax|Ips|Jarr|Knap|Lod|Mun|Nes|Ol|Pev|Quarn|Rud|Swaf|Thax"), PLACE_B: w("dle|hithe|ingham|more|sett|anger|bridge|caster|croft|holme|hope|stoke|stone|wood|burgh|wardine|ingford|strand|hampton|wyke"),
  CHROME: w("Start|My things|Leave|Ask a person|Post tray|Choices|Household|Cards|Keys and locks|Tongue|Say something|Wander|Picked for you|Last month's|Rubbish|Half-written|Tags|Asleep|About you|Where we are|Front page|Quick ways"),
  CLUTTER: w("All caught up here|Swipe to look|Installed overnight|Larger letters are on|Everything matches again|Copied to your other phone|Only a little space left|Was that you, just now?|A frame was added to the album|Bring a coat this evening|Steps: a record for you|New version waiting|The scanner can't be found|Charge the left earbud|Somebody waved|Sound is off"),
  BANTER: ["is the cat in or out", "whose turn is it for bins", "I've lost my other glove", "the tap's dripping again", "bring the good biscuits", "it smells of paint in here", "your mum rang", "I'm on the wrong platform", "that soup was a mistake", "did we ever name the plant", "sorry, thumbs", "nobody tells me anything"],
};
const pale = (colour, part) => `color-mix(in srgb, ${colour} ${part}%, transparent)`;
/** Grey stripes where other messages or words would be. */
const stripes = (r, n, colour) => Array.from({ length: n }, () => `<div style="height:9px;width:${r.int(35, 95)}%;background:${colour};margin:9px 0;border-radius:5px"></div>`).join("");

export const ROOM = { chat: 50, email: 50, web: 50, ticket: 30 };

export const SCREENS = {
  // No bubbles: who speaks stands over what they say. Or one message in very large letters, for reading at arm's length.
  chat(h, t, r) {
    const mine = h.all.filter((i) => h.kind(i) === "me"), theirs = h.all.filter((i) => h.kind(i) !== "me");
    if (!mine.length && r.chance(0.4)) return `<div style="min-height:900px;background:#101114;color:#f4f4ee;padding:60px 22px 30px">${h.X(r.pick(["One new message", "Newest first"]), "div", "color:#f0c14b;font-size:15px;margin-bottom:22px")}${text(h, r.int(21, 24), { gap: 14, big: 1.15 })}<div style="display:flex;gap:12px;margin-top:30px">${["Say it aloud", "Next"].map((x) => h.X(x, "span", "flex:1;text-align:center;border:2px solid #f0c14b;color:#f0c14b;border-radius:14px;padding:14px 6px;font-size:17px")).join("")}</div></div>`;
    const turn = (who, is, colour) => is.length ? `<div style="display:flex;gap:11px;padding:14px 16px;border-top:1px solid ${t.dim}2b"><span style="flex:none;width:36px;height:36px;border-radius:9px;background:${colour}"></span><div style="flex:1;min-width:0">${h.X(who, "div", "font-weight:700;font-size:14px;margin-bottom:5px")}${text(h, 16, { gap: 6, big: 1.1, only: is })}</div></div>` : "";
    return `<div style="padding:18px 16px;display:flex;justify-content:space-between;color:${t.dim};font-size:13px;min-height:22px">${h.X("‹ All talks")}${h.X(r.pick(["Mute", "Hide", "···"]))}</div>${turn(r.pick(["No name saved", "Somebody new"]), theirs, `${t.dim}77`)}${turn("You", mine, t.accent)}<div style="margin:22px 16px;padding:13px;border:1px solid ${t.dim}55;border-radius:6px;color:${t.dim};font-size:14px">${h.X(r.pick(["Type here", "Your turn…"]))}</div>`;
  },
  // Beside the other mail, whose lines can't be read; or light letters straight on one deep colour.
  email(h, t, r, d) {
    if (r.chance(0.5)) {
      const wide = d.form !== "phone", list = wide ? `<div style="width:210px;flex:none;border-right:1px solid ${t.dim}44;padding:12px 14px">${Array.from({ length: 7 }, (_, i) => `<div style="padding:10px 8px;border-radius:8px;${i === 1 ? `background:${pale(t.accent, 20)}` : ""}">${stripes(r, 2, `${t.dim}55`)}</div>`).join("")}</div>` : "";
      return `<div style="padding:15px 16px;background:${t.accent};color:${t.onAccent};font-size:14px;display:flex;gap:18px">${r.some(WORDS.CHROME, wide ? 4 : 2).map((x) => h.X(x)).join("")}</div><div style="display:flex">${list}<div style="flex:1;min-width:0;padding:22px 20px"><div style="width:40px;height:5px;background:${t.accent};margin-bottom:18px"></div>${text(h, r.int(15, 17), { gap: 11, big: 1.4 })}<div style="margin-top:20px;color:${t.dim};font-size:13px;display:flex;gap:18px">${["↩ Answer", "↪ Pass on"].map((x) => h.X(x)).join("")}</div></div></div>`;
    }
    const deep = `hsl(${r.int(0, 359)} 48% 21%)`;
    return `<div style="background:${deep};color:#fbfaf4;min-height:900px;padding:54px ${r.int(20, 34)}px 30px"><div style="max-width:520px">${text(h, r.int(16, 18), { gap: 15, big: 1.75, strong: "letter-spacing:-.4px;" })}<div style="border-top:1px solid #ffffff55;margin-top:30px;padding-top:14px;font-size:12px;opacity:.85">${h.X(r.pick(["Pictures not showing?", "Stop these letters"]))}</div></div></div>`;
  },
  // Three steps, all of them done, over a list with ticks; or a striped sheet with its shortcuts underneath.
  web(h, t, r) {
    if (r.chance(0.5)) {
      const steps = [0, 1, 2].map((i) => `<span style="width:26px;height:26px;border-radius:50%;background:${t.accent}"></span>${i < 2 ? `<span style="flex:1;height:3px;background:${pale(t.accent, 40)}"></span>` : ""}`).join("");
      return `<div style="padding:26px 20px;max-width:600px;margin:auto"><div style="display:flex;align-items:center;margin-bottom:26px">${steps}</div>${h.all.map((i) => h.kind(i) === "h" ? h.L(i, "div", "white-space:pre-line;font-size:25px;font-weight:700;line-height:1.2;margin-bottom:16px") : `<div style="display:flex;gap:12px;margin:0 0 13px"><span style="flex:none;width:7px;height:7px;margin-top:8px;background:${t.accent}"></span>${h.L(i, "div", "white-space:pre-line;font-size:17px;min-width:0")}</div>`).join("")}${h.X(r.pick(["Back to the start", "Done here"]), "div", `display:inline-block;margin-top:14px;padding:11px 26px;border:2px solid ${t.accent};color:${t.accent};border-radius:4px;font-size:15px`)}</div>`;
    }
    return `<div style="display:flex;gap:4px;padding:14px 14px 0">${r.some(WORDS.CHROME, 3).map((x, i) => h.X(x, "div", `padding:10px 13px;border-radius:9px 9px 0 0;font-size:13px;background:${i ? `${t.dim}22` : `${pale(t.accent, 18)}`}`)).join("")}</div><div style="margin:0 14px;max-width:640px">${h.all.map((i, n) => h.L(i, "div", `white-space:pre-line;padding:13px 16px;background:${n % 2 ? "transparent" : `${pale(t.accent, 18)}`};${h.kind(i) === "h" ? "font-size:21px;font-weight:700" : "font-size:16px"}`)).join("")}</div><div style="padding:24px 28px;color:${t.dim};font-size:13px;columns:2">${r.some(WORDS.CHROME, 6).map((x) => h.X(x, "div", "margin-bottom:9px")).join("")}</div>`;
  },
  // A tall pass bitten at both sides, everything in the middle; or a ruled admission card with a punched hole.
  ticket(h, t, r) {
    const [first, ...rest] = h.all, hue = r.int(0, 359);
    if (r.chance(0.5)) {
      const bite = (side) => `<span style="position:absolute;${side}:-13px;bottom:-13px;width:26px;height:26px;border-radius:50%;background:hsl(${hue} 22% 80%)"></span>`;
      return `<div style="min-height:900px;background:hsl(${hue} 22% 80%);padding:34px 18px"><div style="max-width:350px;margin:auto;text-align:center;color:#1d1d22"><div style="position:relative;overflow:visible;background:hsl(${hue} 55% 30%);color:#fff;border-radius:18px 18px 0 0;padding:30px 24px">${h.L(first, "div", "white-space:pre-line;font-size:25px;font-weight:700;line-height:1.2")}${bite("left")}${bite("right")}</div><div style="background:#fff;border-radius:0 0 18px 18px;padding:26px 26px 22px">${text(h, 17, { gap: 12, only: rest })}<div style="display:flex;justify-content:center;margin-top:20px">${bars(r, 46, 40, "#1d1d22")}</div></div></div></div>`;
    }
    return `<div style="padding:40px 14px"><div style="position:relative;max-width:520px;margin:auto;background:#fbf6e6;color:#25231f;border:2px solid hsl(${hue} 45% 35%);border-radius:6px;padding:22px 22px 26px 62px"><span style="position:absolute;left:18px;top:45%;width:24px;height:24px;border-radius:50%;background:${t.dim}88"></span>${h.all.map((i) => h.L(i, "div", `white-space:pre-line;border-bottom:1px solid hsl(${hue} 45% 35% / .35);padding:8px 0;${i === first ? "font-size:23px;font-weight:700;line-height:1.2" : "font-size:17px"}`)).join("")}</div>${h.X(r.pick(["Hold this up at the entrance", "No signal? It still opens"]), "div", `text-align:center;margin-top:18px;font-size:13px;color:${t.dim}`)}</div>`;
  },
};

export const PAPERS = {
  // A postcard, with its stamp and address at the right; or a sheet in a clipboard with a note in pencil under it.
  paper(h, r) {
    const font = r.pick([...SERIF, ...SANS]);
    if (r.chance(0.45)) return { width: r.int(740, 860), html: `<div style="display:flex;background:${r.pick(["#fbf8ee", "#f3f5f1", "#fffdf7"])};color:#23242a;font-family:'${font}';min-height:460px;padding:30px"><div style="flex:1;min-width:0;padding-right:26px;border-right:2px solid #9b988c">${text(h, r.pick([17, 18]), { gap: 11, big: 1.25 })}</div><div style="width:230px;flex:none;padding-left:26px"><div style="margin-left:auto;width:74px;height:90px;border:3px dotted #8d8a80;background:hsl(${r.int(0, 359)} 40% 62%)"></div><div style="margin-top:80px;font:20px '${r.pick(HAND)}'">${["The big house", town(r)].map((x) => h.X(x, "div", "border-bottom:1px solid #9b988c;padding:7px 0")).join("")}</div></div></div>` };
    return { width: r.int(480, 600), html: `<div style="background:${r.pick(["#8a6a48", "#5f6d72", "#74584a"])};padding:46px 26px 26px;position:relative"><div style="position:absolute;left:50%;top:12px;width:150px;margin-left:-75px;height:46px;background:#c9ccd0;border-radius:10px 10px 3px 3px;border-bottom:5px solid #85888c"></div><div style="background:#fff;color:#222328;font-family:'${font}';padding:52px 34px 40px;min-height:560px">${text(h, r.pick([17, 18, 19]), { gap: 14, big: 1.3 })}${h.X(r.pick(["seen, thanks", "for the fridge door"]), "div", `font:19px '${r.pick(HAND)}';color:#5a5e6b;margin-top:34px`)}</div></div>` };
  },
};
