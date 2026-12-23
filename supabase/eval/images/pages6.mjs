// A sixth set of page layouts, for the sixth set of scenarios as pages5.mjs is for the fifth: two each for messages, mail, sites,
// tickets and paper, none of them in the five files before it. The words around the subject name no other business, day or price.
import { HAND, SANS, SERIF, town } from "./render.mjs";
import { bars, text } from "./pages4.mjs";

const w = (s) => s.split("|");
export const WORDS = {
  ADJ: w("Ambling|Balmy|Clammy|Dapper|Easygoing|Flimsy|Gawky|Haughty|Itchy|Jittery|Knotty|Limp|Murky|Nippy|Offbeat|Plump|Quilted|Rumpled|Droopy|Tangy|Uneven|Velvety|Wispy|Yapping"),
  NOUN: w("Armband|Banister|Cufflink|Dustpan|Earwig|Footbath|Gasket|Hammock|Igloo|Jampot|Kipper|Lozenge|Marble|Napkin|Oboe|Pulley|Quilt|Rosette|Sprocket|Tambourine|Undercoat|Vest|Colander|Zither"),
  PLACE_A: w("Ax|Bram|Cot|Drif|Eas|Frant|Gos|Hal|Ick|Kes|Lym|Marn|Noth|Orl|Pil|Rus|Stav|Tut|Ux|Yar"), PLACE_B: w("hatch|clere|sham|slade|wade|carr|crag|lade|lea|nesse|mond|nor|ock|grave|shott|sey|firth|mire|wich|worthing"),
  CHROME: w("Tour|What's kept|Sign out here|Talk to us|Bell|Your corner|Looks|Shelf|Two-step|Words|Reply box|Nearby|Because you looked|Older|Bin it|Not sent yet|Ribbons|Put off|Who we are|Find the shop|Up top|Short cuts"),
  CLUTTER: w("Nothing else today|Pull down to refresh|Restart when you're ready|Night colours are on|Saved on this phone|Seen on your tablet|Tidy up some photos?|A new sign-in, if it was you|Your week in pictures|Frost by the morning|You stood up nine times|Tap to finish setting up|Speaker disconnected|Watch at eleven percent|Two missed waves|Do not disturb until seven"),
  BANTER: ["who's got the good scissors", "I'm outside, it's raining", "did the plumber leave a hat", "no idea, ask your brother", "that was the wrong chat", "the baby ate a crayon", "tell me when you're home", "I've eaten your sandwich", "the lift is stuck again", "is it bins or bottles", "ha, typical", "my phone thinks I'm in Peru"],
};
const pale = (colour, part) => `color-mix(in srgb, ${colour} ${part}%, transparent)`;
/** One line by itself, as big as asked. */
const line = (h, i, size, style = "") => h.L(i, "div", `white-space:pre-line;overflow-wrap:break-word;font-size:${h.kind(i) === "h" ? Math.round(size * 1.4) : size}px;${h.kind(i) === "h" ? "font-weight:700;line-height:1.2;" : ""}${style}`);

export const ROOM = { chat: 50, email: 50, web: 50, ticket: 30 };

export const SCREENS = {
  // A spoken message written out under its sound wave; or everything hanging from one thread down the side.
  chat(h, t, r) {
    const mine = h.all.filter((i) => h.kind(i) === "me"), theirs = h.all.filter((i) => h.kind(i) !== "me");
    if (!mine.length && r.chance(0.4)) {
      const wave = Array.from({ length: 44 }, () => `<span style="flex:1;height:${r.int(6, 46)}px;background:${t.accent};border-radius:3px"></span>`).join("");
      return `<div style="padding:24px 18px 0">${h.X(r.pick(["Spoken message, written out", "What was said"]), "div", `font-size:13px;color:${t.dim};margin-bottom:14px`)}<div style="display:flex;align-items:center;gap:14px;padding:14px 16px;border-radius:14px;background:${pale(t.accent, 14)}"><span style="width:0;height:0;border-left:20px solid ${t.accent};border-top:12px solid transparent;border-bottom:12px solid transparent"></span><div style="flex:1;display:flex;gap:2px;align-items:center;height:48px">${wave}</div></div><div style="padding:20px 6px;border-bottom:1px solid ${t.dim}33">${text(h, r.int(17, 19), { gap: 8, big: 1.2 })}</div>${h.X(r.pick(["Listen again", "Ring back"]), "div", `color:${t.accent};font-size:15px;padding:16px 6px`)}</div>`;
    }
    const bead = (i, own) => `<div style="position:relative;padding:0 0 14px 30px"><span style="position:absolute;left:1px;top:6px;width:11px;height:11px;border-radius:50%;border:3px solid ${own ? t.accent : t.dim};background:${own ? t.accent : "transparent"}"></span>${line(h, i, 16)}</div>`;
    return `<div style="background:${pale(t.dim, 18)};padding:16px;display:flex;gap:10px;font-size:14px">${h.X(r.pick(["Thread", "One conversation"]), "span", "font-weight:700;flex:1")}${h.X(r.pick(["Pin", "Leave"]))}</div><div style="margin:24px 16px 6px;border-left:0;position:relative"><span style="position:absolute;left:8px;top:8px;bottom:20px;width:2px;background:${t.dim}55"></span>${theirs.map((i) => bead(i, false)).join("")}${mine.map((i) => bead(i, true)).join("")}</div><div style="margin:8px 16px;color:${t.dim};font-size:13px">${h.X(r.pick(WORDS.CLUTTER))}</div>`;
  },
  // The first lines on a dark half and the rest on a light one; or a framed card with a square of colour for a crest.
  email(h, t, r, d) {
    if (r.chance(0.5)) {
      const k = Math.min(3, Math.ceil(h.all.length / 3)), hue = r.int(0, 359);
      return `<div style="background:hsl(${hue} 32% 17%);color:#f7f5ee;padding:40px 24px 30px">${h.X(r.pick(["Open this in a browser", "Letters too small?"]), "div", "font-size:12px;opacity:.7;margin-bottom:26px")}${text(h, 18, { gap: 10, big: 1.6, only: h.all.slice(0, k) })}</div><div style="background:hsl(${hue} 30% 96%);color:#23242a;padding:26px 24px 34px;min-height:420px">${text(h, 17, { gap: 14, big: 1.3, only: h.all.slice(k) })}<div style="display:flex;gap:10px;margin-top:26px">${[1, 2, 3].map(() => `<span style="width:26px;height:26px;border-radius:7px;background:hsl(${hue} 24% 76%)"></span>`).join("")}</div>${h.X(r.pick(["You get this because you left us your address.", "Please don't print this if you needn't."]), "div", "font-size:12px;color:#6d6e76;margin-top:12px")}</div>`;
    }
    const wide = d.form !== "phone";
    return `<div style="padding:12px 16px;display:flex;gap:22px;font-size:14px;color:${t.dim}">${["✕", "Archive", "Later", ...(wide ? ["Move"] : [])].map((x) => h.X(x)).join("")}</div><div style="margin:14px;border:1px solid ${t.dim}66;outline:5px solid ${pale(t.accent, 14)};padding:26px 22px;max-width:580px;font-family:'${r.pick(SERIF)}'"><div style="width:58px;height:58px;background:${t.accent};margin-bottom:22px;transform:rotate(45deg) scale(.7)"></div>${text(h, r.int(17, 19), { gap: 12, big: 1.35 })}</div>`;
  },
  // A page in a window with its menu on the left; or a line to a drawer, all of them pulled open.
  web(h, t, r, d) {
    if (r.chance(0.5)) {
      const wide = d.form !== "phone", menu = r.some(WORDS.CHROME, wide ? 6 : 3), items = menu.map((x, i) => h.X(x, "div", `padding:10px 12px;font-size:14px;${i === 1 ? `border-left:4px solid ${t.accent};font-weight:700` : `border-left:4px solid transparent;color:${t.dim}`}`)).join("");
      return `<div style="display:flex;align-items:center;gap:8px;padding:11px 14px;background:${t.dim}22">${["#e0665c", "#e3b341", "#5fb35a"].map((c) => `<span style="width:11px;height:11px;border-radius:50%;background:${c}"></span>`).join("")}<span style="flex:1;height:22px;margin-left:12px;border-radius:11px;background:${t.dim}33"></span></div><div style="display:flex;${wide ? "" : "flex-direction:column;"}"><div style="${wide ? "width:170px;padding-top:24px" : "display:flex;padding:8px 0"};flex:none">${items}</div><div style="flex:1;min-width:0;padding:24px 20px;max-width:560px">${text(h, 17, { gap: 13, big: 1.5 })}</div></div>`;
    }
    return `<div style="padding:20px 16px;max-width:620px;margin:auto">${h.all.map((i) => h.kind(i) === "h" ? line(h, i, 18, "margin:0 0 18px") : `<div style="display:flex;gap:10px;align-items:flex-start;border:1px solid ${t.dim}55;border-radius:9px;padding:12px 14px;margin-bottom:8px"><div style="flex:1;min-width:0">${line(h, i, 17)}</div><span style="flex:none;width:9px;height:9px;margin-top:7px;border-right:2px solid ${t.dim};border-bottom:2px solid ${t.dim};transform:rotate(-135deg)"></span></div>`).join("")}<div style="display:flex;justify-content:space-between;margin-top:18px;font-size:13px;color:${t.dim}">${r.some(WORDS.CHROME, 3).map((x) => h.X(x)).join("")}</div></div><div style="position:absolute;right:16px;bottom:22px;width:46px;height:46px;border-radius:50%;background:${t.accent};color:${t.onAccent};text-align:center;line-height:46px;font-size:20px">${h.X("?")}</div>`;
  },
  // The front one of a pile of passes; or a slip with a striped edge, as on an airmail envelope.
  ticket(h, t, r) {
    const hue = r.int(0, 359);
    if (r.chance(0.5)) {
      const behind = [2, 1].map((n) => `<div style="height:16px;margin:0 ${n * 13}px;border-radius:16px 16px 0 0;background:hsl(${(hue + n * 60) % 360} 42% ${48 + n * 8}%)"></div>`).join("");
      return `<div style="min-height:900px;background:#17181c;padding:46px 16px"><div style="max-width:420px;margin:auto">${behind}<div style="background:hsl(${hue} 45% 90%);color:#1b1c22;border-radius:18px;padding:26px 24px 24px">${text(h, 18, { gap: 13, big: 1.4 })}<div style="border-top:2px dotted #1b1c2266;margin-top:18px;padding-top:18px">${bars(r, 58, 34, "#1b1c22")}</div></div>${h.X(r.pick(["Two more behind this one", "Swipe up for the rest"]), "div", "color:#a9abb3;font-size:13px;text-align:center;margin-top:16px")}</div></div>`;
    }
    const stripe = `repeating-linear-gradient(135deg,hsl(${hue} 60% 46%) 0 14px,#fdfcf7 14px 28px,hsl(${(hue + 150) % 360} 45% 38%) 28px 42px,#fdfcf7 42px 56px)`;
    return `<div style="padding:34px 14px"><div style="max-width:500px;margin:auto;padding:13px;background:${stripe}"><div style="background:#fdfcf7;color:#24252b;padding:24px 22px;font-family:'${r.pick(SANS)}'">${text(h, r.int(16, 18), { gap: 12, big: 1.45 })}</div></div>${h.X(r.pick(["Turn the brightness up for the reader", "One screen lets in one group"]), "div", `text-align:center;margin-top:18px;font-size:13px;color:${t.dim}`)}</div>`;
  },
};

export const PAPERS = {
  // A small card with a dotted band and round corners, on a dark table; or a ruled form with a round stamp in its corner.
  paper(h, r) {
    const font = r.pick([...SERIF, ...SANS]), hue = r.int(0, 359);
    if (r.chance(0.45)) return { width: r.int(560, 660), html: `<div style="background:${r.pick(["#3a3330", "#2d3438", "#41382c"])};padding:44px 40px"><div style="background:#fffefa;color:#22232a;border-radius:20px;overflow:hidden;font-family:'${font}'"><div style="height:44px;background:radial-gradient(circle,#ffffffcc 3px,transparent 4px) 0 0/18px 18px,hsl(${hue} 42% 44%)"></div><div style="padding:28px 30px 30px">${text(h, r.pick([18, 19]), { gap: 12, big: 1.25 })}${h.X(r.pick(["on the pinboard please", "both of us know"]), "div", `font:19px '${r.pick(HAND)}';color:#4b5570;margin-top:22px`)}</div></div></div>` };
    const stamp = `<div style="position:absolute;right:26px;top:22px;width:104px;height:104px;border-radius:50%;border:4px double hsl(${hue} 50% 45%);color:hsl(${hue} 50% 45%);display:flex;align-items:center;justify-content:center;transform:rotate(-14deg);opacity:.75;font-size:14px;text-align:center">${h.X(town(r))}</div>`;
    return { width: r.int(620, 740), html: `<div style="position:relative;background:${r.pick(["#fdfdf9", "#f6f4ea", "#f1f5f8"])};color:#23242b;font-family:'${font}';padding:150px 34px 40px;min-height:600px">${stamp}<div style="border:2px solid #55575f">${h.all.map((i, n) => `<div style="padding:11px 14px;${n ? "border-top:1px solid #8b8d95" : ""}">${line(h, i, 18)}</div>`).join("")}</div>${h.X(r.pick(["Form 7, side one", "White copy"]), "div", "font-size:12px;color:#7b7d86;margin-top:14px")}</div>` };
  },
};
