// Other page layouts than render.mjs's own, under the same names, with other words around the subject: for a set that must share
// no page with the ones made before it. Many are narrow, or set the subject in a narrow column, so that values wrap.
import { OBJECTS } from "./draw.mjs";
import { DISPLAY, flow, HAND, invented, jitter, MONO, SANS, SERIF, stock, town } from "./render.mjs";

const w = (s) => s.split("|");
export const WORDS = {
  ADJ: w("Brass|Curious|Dappled|Eastern|Fabled|Gentle|Humble|Ivory|Jolly|Knitted|Lucky|Mellow|Nimble|Opal|Plucky|Rambling|Sunday|Tangled|Upper|Violet|Waxed|Yonder|Zesty|Coral|Dusty|Speckled"),
  NOUN: w("Almanac|Bellows|Cricket|Dovecote|Ember|Fiddle|Gooseberry|Hollyhock|Inkwell|Jackdaw|Kite|Lemon|Marigold|Nutmeg|Osprey|Parasol|Quince|Rook|Satchel|Turnstile|Umbrella|Vole|Whistle|Yew|Zinnia|Mitten"),
  PLACE_A: w("Alder|Birch|Copse|Dell|Every|Fair|Green|Hart|Ivy|Kings|Long|Mill|North|Oak|Pine|Rush|Stone|Tarn|Wey|Win"), PLACE_B: w("beck|brook|cliffe|dale|ey|field|gate|ham|hurst|low|moor|ness|port|sall|ton|worth"),
  CHROME: w("Browse|Your bag|Account|Wishlist|Departments|Latest|Settings|Undo|Messages|Alerts|Library|Library (2)|Collections|Find a store|Track|Gift cards|Offers|My stuff|Close|Next|Previous|Print|Notes|Favourites|Community"),
  CLUTTER: w("Because you looked at this|People near you like|1 unread message|Spend £25 for free postage|Edited yesterday|7 replies|Loading more…|Low signal|Ad|Popular this week|Get 10% off your first go|Rated 4 out of 5|Add a note|Seen recently|Have a question? Chat with us|Hours may differ on holidays|T&Cs|3 / 9|Show original|View more|Kept|Saving…|All caught up|Scroll up|Open in app|Monthly round-up|Tell us what you think|Hide"),
  BANTER: ["is it bin day", "I left my umbrella at yours", "just seen a heron on the roof", "ok ok I'm coming", "traffic is awful", "happy birthday to your mum!", "have you eaten", "guess who I bumped into", "wifi's gone again", "I can hear the ice cream van", "tell Gus I said hi", "one sec", "my phone's on 4%", "that's hilarious", "sleep well"],
};
const any = (r) => OBJECTS[r.pick(Object.keys(OBJECTS))];
const picture = (r, height) => `<svg viewBox="-160 -150 320 280" preserveAspectRatio="xMidYMid slice" style="display:block;width:100%;height:${height}px;background:linear-gradient(${r.int(0, 180)}deg,hsl(${r.int(0, 359)} 45% ${r.int(60, 85)}%),hsl(${r.int(0, 359)} 40% ${r.int(45, 75)}%))">${any(r).draw(r, `hsl(${r.int(0, 359)} 50% 48%)`)}</svg>`;

export const SCREENS = {
  // Square blocks with the sender's name over each, and a box to write in.
  chat(h, t, r) {
    const them = r.pick(["Theo", "Aunt Biddy", "Choir lot 🎶", "Lev", "House of chaos", "Noor", "Dad", "Orla upstairs"]), wide = r.int(52, 72);
    const block = (content, mine, name) => `<div style="margin:12px;${mine ? "margin-left:auto;" : ""}width:${wide}%;border-${mine ? "right" : "left"}:4px solid ${mine ? t.accent : t.dim};background:${t.card};padding:8px 12px">${name ? h.X(name, "div", `font-size:12px;font-weight:700;color:${mine ? t.accent : t.dim}`) : ""}${content}</div>`;
    return `<div style="text-align:center;padding:12px;background:${t.accent};color:${t.onAccent}">${h.X(them, "b")}${h.X(r.pick(["online", "last seen today", "4 people", "typing"]), "div", "font-size:11px")}</div>${r.chance(0.6) ? block(h.X(r.pick(WORDS.BANTER)), false, them) : ""}${h.all.map((i) => block(h.L(i), h.kind(i) === "me", r.chance(0.6) ? h.kind(i) === "me" ? "You" : them : "")).join("")}<div style="margin:16px 12px;border:1px solid ${t.dim}66;border-radius:4px;padding:10px">${h.X(r.pick(["Write something…", "Say hi", "Text"]), "span", `color:${t.dim}`)}</div>`;
  },
  // A coloured banner, the sender in a table, and the message in a narrow framed column.
  email(h, t, r) {
    const from = `${r.pick(["hello", "bookings", "team", "desk"])}@${town(r).toLowerCase()}.example`, cell = (a, b) => `<div style="display:flex;gap:10px;font-size:13px;padding:3px 0">${h.X(a, "span", `width:56px;color:${t.dim}`)}${h.X(b)}</div>`;
    return `<div style="padding:10px 14px;border-bottom:2px solid ${t.accent}">${cell("From", from)}${cell("Date", `${r.int(1, 22)} Dec`)}${cell("Subject", r.pick(["Thank you", "Some news", "Information for you", "One more thing", "From all of us", "Fwd: this"]))}</div>
      <div style="max-width:${r.int(300, 460)}px;margin:18px auto;border:1px solid ${t.dim}55;background:${t.card}"><div style="background:${t.accent};color:${t.onAccent};padding:16px;text-align:center;font-weight:700">${h.X(invented(r).toUpperCase())}</div><div style="padding:16px 22px;line-height:1.55">${flow(h, t, r, 15)}</div><div style="padding:12px 22px;background:${t.dim}22;font-size:11px">${h.X(r.pick(["Sent with care from our little office", "You can change what we send you at any time", "Follow us for more"]))}</div></div>`;
  },
  // A picture across the top, a trail of links, and the words in one of two columns.
  web(h, t, r, d) {
    const phone = d.form === "phone", trail = `<div style="font-size:12px;color:${t.dim};padding:10px 16px">${h.X(`${r.pick(WORDS.CHROME)} › ${r.pick(WORDS.CHROME)} › ${invented(r)}`)}</div>`;
    const words = `<div style="flex:1;max-width:${r.int(320, 520)}px;border-top:5px solid ${t.accent};padding-top:12px">${flow(h, t, r, 16)}</div>`, more = `<div style="width:${phone ? 92 : 260}px;font-size:${phone ? 11 : 13}px;color:${t.dim}">${r.some(WORDS.CLUTTER, 4).map((x) => h.X(x, "div", `border:1px dashed ${t.dim}66;padding:8px;margin-bottom:8px`)).join("")}</div>`;
    return `<div style="text-align:center;padding:14px;font-size:20px;letter-spacing:3px">${h.X(invented(r).toUpperCase())}</div>${r.chance(0.6) ? picture(r, phone ? 110 : 150) : ""}${trail}<div style="display:flex;gap:18px;padding:0 16px;${r.chance(0.5) ? "flex-direction:row-reverse;" : ""}justify-content:center">${words}${!phone || r.chance(0.5) ? more : ""}</div>`;
  },
  // The picture small beside the words, stars, a coloured price strip and other things in a row below.
  shop(h, t, r, d) {
    const phone = d.form === "phone", row = `<div style="display:flex;gap:10px;margin-top:20px">${Array.from({ length: phone ? 3 : 5 }, () => `<div style="flex:1;font-size:12px;background:${t.card};padding:6px">${picture(r, 70)}${h.X(invented(r))}</div>`).join("")}</div>`;
    return `<div style="background:${t.fg};color:${t.bg};padding:9px 14px;display:flex;justify-content:space-between;font-size:13px">${h.X(invented(r).toLowerCase(), "b")}${r.some(WORDS.CHROME, 2).map((x) => h.X(x)).join("")}</div><div style="padding:16px;max-width:820px;margin:auto"><div style="display:flex;gap:16px;align-items:flex-start"><div style="width:${phone ? 38 : 42}%">${picture(r, phone ? 190 : 340)}${h.X("★★★★☆ " + r.int(3, 240), "div", `font-size:12px;color:${t.dim};margin-top:6px`)}</div><div style="flex:1">${flow(h, t, r, phone ? 15 : 18)}${h.X(r.pick(["Choose a size", "Put it in my bag", "Order", "Ask the seller", "Keep for later"]), "div", `border:2px solid ${t.accent};color:${t.accent};text-align:center;padding:9px;margin-top:12px`)}</div></div>${h.X(r.pick(WORDS.CLUTTER), "div", `margin-top:18px;font-weight:600`)}${row}</div>`;
  },
  // Words first, then the picture, with the numbers down the side.
  social(h, t, r) {
    const name = invented(r);
    return `<div style="display:flex;max-width:560px;margin:14px auto;gap:12px;padding:0 12px"><div style="width:44px;text-align:center;font-size:12px;color:${t.dim}"><div style="width:44px;height:44px;border-radius:8px;background:${t.accent};margin-bottom:14px"></div>${["▲ " + r.int(1, 99), "↩ " + r.int(0, 30), "⚑"].map((x) => h.X(x, "div", "margin:12px 0")).join("")}</div><div style="flex:1">${h.X(name, "b")} ${h.X(`· ${r.pick(["now", "11 h", "last week", "Mon"])}`, "span", `color:${t.dim};font-size:12px`)}<div style="margin:6px 0 12px">${flow(h, t, r, 16)}</div>${r.chance(0.6) ? picture(r, r.int(120, 220)) : ""}<div style="margin-top:14px;padding:10px;background:${t.card};font-size:13px">${h.X(`${invented(r).replace(" ", "")}: ${r.pick(WORDS.BANTER)}`)}</div></div></div>`;
  },
  forum(h, t, r) {
    const head = h.X(r.pick(["Swap shop", "Village notices", "The Exchange", "Lost, found, free"]), "div", `background:${t.accent};color:${t.onAccent};padding:10px 16px;font-weight:700`);
    return `${head}<div style="display:flex;margin:14px;border:1px solid ${t.dim}66"><div style="width:96px;background:${t.card};padding:10px;font-size:12px">${h.X(invented(r).replace(" ", ""), "b")}${h.X(`${r.int(2, 900)} posts`, "div", `color:${t.dim}`)}</div><div style="flex:1;padding:12px 14px">${h.X(`#${r.int(100, 9999)}`, "div", `text-align:right;font-size:11px;color:${t.dim}`)}${flow(h, t, r, 15)}</div></div>${h.X(r.pick(WORDS.BANTER), "div", `margin:0 14px 0 110px;border:1px solid ${t.dim}44;padding:10px;font-size:14px`)}`;
  },
  search(h, t, r) {
    const tile = (inner) => `<div style="border-radius:14px;background:${t.card};border:1px solid ${t.dim}33;padding:12px;width:47%">${inner}</div>`, fake = () => tile(`${picture(r, 60)}${h.X(invented(r), "b")}${h.X(r.pick(WORDS.CLUTTER), "div", `font-size:12px;color:${t.dim}`)}`);
    return `<div style="padding:14px"><div style="background:${t.dim}22;padding:11px 14px;border-radius:6px;margin-bottom:14px">${h.X(`${invented(r).toLowerCase()} ✕`)}</div><div style="display:flex;flex-wrap:wrap;gap:12px;max-width:640px">${fake()}${tile(flow(h, t, r, 15))}${fake()}${fake()}</div></div>`;
  },
  maps(h, t, r, d) {
    const block = () => `<rect x="${r.int(0, 380)}" y="${r.int(0, 380)}" width="${r.int(20, 80)}" height="${r.int(20, 70)}" fill="#d8d2c4"/>`, streets = Array.from({ length: 6 }, (_, i) => `<path d="M0 ${i * 70 + 20} H400 M${i * 70 + 30} 0 V420" stroke="#fdfdfb" stroke-width="12"/>`).join("");
    return `<div style="position:relative;height:${d.form === "phone" ? 700 : 600}px"><svg viewBox="0 0 400 420" preserveAspectRatio="xMidYMid slice" style="width:100%;height:100%;background:#ece7db">${Array.from({ length: 16 }, block).join("")}${streets}<path d="M200 190 l-14 -30 a16 16 0 1 1 28 0z" fill="#2455b5"/></svg><div style="position:absolute;left:14px;top:14px;width:${d.form === "phone" ? 235 : 330}px;background:${t.card};color:${t.fg};padding:14px;border-radius:6px;box-shadow:0 3px 14px #0005">${flow(h, t, r, 15)}${h.X(`${r.int(3, 40)} min on foot`, "div", `color:${t.accent};border-top:1px solid ${t.dim}44;padding-top:8px`)}</div></div>`;
  },
  notes(h, t, r) {
    return `<div style="display:flex;justify-content:space-between;padding:10px 16px;font-size:14px;color:${t.accent}">${h.X("✕")}${h.X(r.pick(["Done", "Save", "Edited 2 min ago"]))}</div><div style="margin:8px 16px;padding:18px;border-radius:12px;background:${r.pick(["#fff3b0", "#d9f2e3", "#e4e1ff", "#ffe3d6"])};color:#222;max-width:${r.int(260, 420)}px;font-family:'${r.pick([...SANS, ...HAND])}'">${flow(h, { ...t, accent: "#555", dim: "#666" }, r, 17)}</div>`;
  },
  settings(h, t, r) {
    const rows = h.all.map((i) => i === 0 ? h.L(i, "div", "text-align:center;font-weight:700;padding:14px") : `<div style="margin:8px 14px;padding:14px;border:1px solid ${t.dim}55;border-radius:12px">${h.L(i, "div", "white-space:pre-wrap")}</div>`).join("");
    return `${rows}${h.X("Reset to how it was", "div", `text-align:center;color:${t.accent};padding:12px`)}`;
  },
  sheet(h, t, r) {
    const letters = `<tr>${["", "A", "B", "C"].map((x) => `<th style="background:${t.dim}33">${x}</th>`).join("")}</tr>`, rows = h.all.map((i) => `<tr><th style="background:${t.dim}33">${i + 1}</th><td>${h.L(i)}</td><td></td><td></td></tr>`).join("");
    return `<style>table{border-collapse:collapse;margin:10px;font:15px Avenir Next}td,th{border:1px solid ${t.dim}77;padding:8px 10px;min-width:54px;max-width:220px}</style><div style="padding:10px;border-bottom:1px solid ${t.dim}55">${h.X(r.pick(["File  Edit  View", "Σ  ƒ  A1", "Share  •  Saved"]))}</div><table>${letters}${rows}</table>`;
  },
  // A wide stub: the words on the left, the code on the right.
  ticket(h, t, r, d, qr) {
    return `<div style="padding:60px 12px"><div style="display:flex;max-width:480px;margin:auto;border:2px solid ${t.accent};border-radius:6px;background:${t.card}"><div style="flex:1;padding:14px 16px">${h.X(r.pick(["ENTRY PASS", "E-TICKET", "ADMISSION"]), "div", `font-size:11px;letter-spacing:2px;color:${t.accent}`)}${flow(h, t, r, 15)}</div><div style="width:104px;border-left:2px dashed ${t.accent};display:flex;align-items:center;justify-content:center"><img src="${qr}" style="width:88px;background:#fff;padding:4px;image-rendering:pixelated"></div></div>${h.X(r.pick(["Turn your brightness up", "Add to wallet", "Valid once"]), "div", `text-align:center;color:${t.dim};margin-top:14px`)}</div>`;
  },
};

/** Each line as its own block, the heading (or the first line) set apart. */
const lines = (h, top, rest) => h.all.map((i) => h.L(i, "div", i === h.head() ? top : rest)).join("");

export const PAPERS = {
  // A band of colour down the side.
  poster(h, r) {
    const [bg, fg] = stock(r), hue = r.int(0, 359);
    return { width: r.int(420, 560), html: `<div style="display:flex;background:${bg};color:${fg};min-height:${r.int(500, 760)}px"><div style="width:${r.int(26, 70)}px;background:repeating-linear-gradient(${r.int(20, 160)}deg,hsl(${hue} 60% 45%) 0 18px,hsl(${hue} 60% 62%) 18px 36px)"></div><div style="flex:1;padding:36px 28px;font-family:'${r.pick(SANS)}'">${lines(h, `font-family:'${r.pick(DISPLAY)}';font-size:${r.int(34, 54)}px;line-height:1.05;margin-bottom:${r.int(20, 60)}px`, `font-size:${r.int(20, 26)}px;margin:${r.int(8, 18)}px 0`)}</div></div>` };
  },
  label(h, r) {
    return { width: r.int(270, 370), html: `<div style="background:${r.pick(["#efe3c8", "#fdfdfb", "#dfe9e0", "#f7d9d2"])};color:#1f1b16;padding:20px 22px 26px;border-top:${r.int(14, 30)}px solid hsl(${r.int(0, 359)} 45% 40%);font-family:'${r.pick(SERIF)}'">${lines(h, `font-size:${r.int(22, 28)}px;font-weight:700;border-bottom:1px solid #1f1b16;padding-bottom:8px`, `font-size:${r.int(15, 19)}px;margin-top:7px`)}</div>` };
  },
  sign(h, r) {
    const [bg, fg] = r.pick([["#24333f", "#f2efe6"], ["#efe9db", "#24333f"], ["#7b2d43", "#fff7ef"], ["#2f5d50", "#fdf7e3"], ["#ffffff", "#0a3b8c"]]);
    return { width: r.int(420, 600), html: `<div style="background:#b7b1a6;padding:22px"><div style="background:${bg};color:${fg};padding:30px;text-align:left;border-radius:6px;box-shadow:0 0 0 3px ${fg} inset;font-family:'${r.pick(["Avenir Next", "Verdana", "Optima", "Georgia", "Charter"])}'">${lines(h, `font-size:${r.int(30, 42)}px;font-weight:700;margin-bottom:14px`, `font-size:${r.int(19, 26)}px;margin:9px 0`)}</div></div>` };
  },
  // A sheet folded to a narrow column with a coloured heading box.
  paper(h, r) {
    const hue = r.int(0, 359);
    return { width: r.int(400, 540), html: `<div style="background:${r.pick(["#fefefe", "#f5f1e6", "#eef2f4"])};color:#20232a;padding:${r.int(26, 44)}px;min-height:${r.int(420, 760)}px;font:${r.pick([16, 17, 18])}px/1.5 '${r.pick([...SERIF, ...SANS])}'"><div style="background:hsl(${hue} 40% 90%);border-left:8px solid hsl(${hue} 45% 40%);padding:10px 14px;margin-bottom:24px">${h.X(invented(r), "b")}${h.X(`${town(r)} · ${r.pick(["page 1", "copy", "by post", "for the file"])}`, "div", "font-size:12px")}</div>${flow(h, { dim: "#666", accent: `hsl(${hue} 45% 35%)` }, r, 17)}${r.chance(0.4) ? h.X(r.pick(["Printed on recycled paper.", "We are closed between the holidays."]), "div", "font-size:11px;margin-top:36px;color:#666") : ""}</div>` };
  },
  receipt(h, r) {
    const rows = h.all.map((i) => h.L(i, "div", `white-space:pre-wrap;padding:4px 0;${i % 2 ? "border-bottom:1px dotted #888" : ""}`)).join("");
    return { width: r.int(280, 350), html: `<div style="background:#f3f1ea;color:#26262c;padding:26px 18px 34px;font:${r.pick([15, 16])}px '${r.pick([...MONO, "PT Sans"])}'">${h.X("- - - - - - - -", "div", "text-align:center")}${rows}${h.X(r.pick(["SEE YOU AGAIN", "KEEP THIS SLIP", "HAVE A LOVELY DAY"]), "div", "text-align:center;margin-top:18px")}</div>` };
  },
  manual(h, r) {
    return { width: r.int(430, 560), html: `<div style="background:#fff;color:#111;padding:30px;font:16px '${r.pick(SERIF)}'">${h.X(`Section ${r.int(1, 9)}`, "div", "text-transform:uppercase;font-size:12px;letter-spacing:2px;border-bottom:1px solid #111")}${flow(h, { dim: "#555", accent: "#111" }, r, 17)}<div style="border:1px solid #111;padding:12px;margin-top:18px">${picture(r, 120)}${h.X(`Fig. ${r.int(1, 30)}`, "div", "font-size:12px")}</div></div>` };
  },
  hand(h, r) {
    const body = h.all.map((i) => jitter(h.L(i, "div", `font-size:${r.int(22, 28)}px;margin:${r.int(6, 14)}px 0`), r)).join("");
    return { width: r.int(320, 440), html: `<div style="background:linear-gradient(90deg,transparent 38px,#d9707055 38px 40px,transparent 40px) ${r.pick(["#fffdf2", "#eaf3ea", "#f3e9f7"])};color:${r.pick(["#23408e", "#2b2b2b", "#5b2a86"])};padding:44px 20px 40px 54px;font-family:'${r.pick(HAND)}';min-height:${r.int(280, 480)}px">${body}</div>` };
  },
  whiteboard(h, r) {
    const body = h.all.map((i) => jitter(h.L(i, "div", `font-size:${i === 0 ? 38 : r.int(25, 31)}px;margin:14px 0`), r)).join("");
    return { width: r.int(520, 700), html: `<div style="background:${r.pick(["#20352c", "#26282b"])};color:${r.pick(["#f5f3e7", "#f6e58d"])};border:14px solid #8a6238;padding:26px 32px 50px;min-height:${r.int(340, 500)}px;font-family:'Chalkduster'">${body}</div>` };
  },
};
PAPERS.board = PAPERS.poster;
