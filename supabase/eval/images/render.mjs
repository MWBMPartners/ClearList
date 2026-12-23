// Content -> an HTML page. Typeface, colours, layout and the things around the subject are each drawn on their own.
import * as FIRST from "./words.mjs";
import { OBJECTS } from "./draw.mjs";

let { CHROME, CLUTTER, BANTER, ADJ, NOUN, PLACE_A, PLACE_B } = FIRST, ROOM = {};
/** Draws with another set of pages and of the words around a subject (pages.mjs, pages3.mjs) in place of this file's own. `ROOM`, if it
 *  has one, says how many points of each page can be scrolled away before the subject goes with them. */
export function use(look) {
  ({ CHROME, CLUTTER, BANTER, ADJ, NOUN, PLACE_A, PLACE_B } = look.WORDS);
  Object.assign(SCREENS, look.SCREENS);
  Object.assign(PAPERS, look.PAPERS);
  ROOM = look.ROOM ?? {};
}

export const SANS = ["-apple-system", "Helvetica Neue", "Avenir Next", "Verdana", "Trebuchet MS", "Gill Sans", "Optima", "Futura", "Arial Narrow", "PT Sans", "Seravek", "Lucida Grande", "Geneva", "Tahoma"];
export const SERIF = ["Georgia", "Palatino", "Baskerville", "Times New Roman", "Hoefler Text", "Charter", "Iowan Old Style", "Didot", "Cochin", "PT Serif"];
export const DISPLAY = ["Impact", "Copperplate", "American Typewriter", "Rockwell", "Phosphate", "Chalkboard SE", "Futura", "Didot", "Arial Black", "Superclarendon", "Big Caslon", "DIN Condensed"];
export const HAND = ["Noteworthy", "Bradley Hand", "Marker Felt", "Chalkboard SE", "Comic Sans MS", "Apple Chancery", "Chalkduster", "Savoye LET"];
export const MONO = ["Menlo", "Courier New", "Monaco", "Andale Mono"];

const esc = (s) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/"/g, "&quot;");
export const MARK = /\{(name|email|phone|card|iban|bank|id|dob|ref|address|postcode|plate|secret):([^}]*)\}/g;
export const clean = (line) => line.replace(/^(# |- |> |< |~ )/, "").replace(MARK, "$2");

/** A source line as HTML, each personal value in its own element so its box can be found. */
function inner(line, pii) {
  const body = line.replace(/^(# |- |> |< |~ )/, "");
  let out = "", at = 0;
  for (const m of body.matchAll(MARK)) {
    out += esc(body.slice(at, m.index)) + `<span data-pii="${pii.length}">${esc(m[2])}</span>`;
    pii.push({ kind: m[1], value: m[2] });
    at = m.index + m[0].length;
  }
  return out + esc(body.slice(at));
}

export const DEVICES = {
  iphone: { width: 390, height: 844, scale: 3, form: "phone", notch: true },
  iphoneSmall: { width: 375, height: 667, scale: 2, form: "phone" },
  android: { width: 412, height: 892, scale: 2, form: "phone", hole: true },
  tablet: { width: 820, height: 1120, scale: 2, form: "tablet" },
  tabletWide: { width: 1180, height: 820, scale: 2, form: "tablet" },
  desktop: { width: 1366, height: 854, scale: 1, form: "desktop" },
  desktopHi: { width: 1280, height: 800, scale: 2, form: "desktop" },
};

function theme(r, dark) {
  const hue = r.int(0, 359);
  return dark
    ? { bg: r.pick(["#000", "#111315", "#15171c", "#1c1c1e", "#0f1720"]), card: r.pick(["#1c1c1e", "#22262d", "#2a2a2e"]), fg: "#f2f2f4", dim: "#9a9aa2", accent: `hsl(${hue} 70% 68%)`, onAccent: "#111" }
    : { bg: r.pick(["#fff", "#f6f6f8", "#fbf7f0", "#eef3f7", "#fafafa"]), card: "#fff", fg: r.pick(["#111", "#1d1d1f", "#222831"]), dim: "#6b6b72", accent: `hsl(${hue} 65% 38%)`, onAccent: "#fff" };
}

const clutterWord = (r) => r.chance(0.5) ? r.pick(CLUTTER) : r.pick(CHROME);
export const invented = (r) => `${r.pick(ADJ)} ${r.pick(NOUN)}`;
export const town = (r) => r.pick(PLACE_A) + r.pick(PLACE_B);

/** Everything a page needs: `L(i)` draws source line i, `X(text)` any other visible words. */
function helpers(item, r, p, pii) {
  const lines = item.lines;
  let extra = 0;
  const L = (i, tag = "span", style = "") => `<${tag} data-l="${p}:${i}" style="${style}">${inner(lines[i], pii)}</${tag}>`;
  const X = (text, tag = "span", style = "") => `<${tag} data-l="${p}:x${extra++}" style="${style}">${esc(text)}</${tag}>`;
  const kind = (i) => /^# /.test(lines[i]) ? "h" : /^- /.test(lines[i]) ? "li" : /^> /.test(lines[i]) ? "them" : /^< /.test(lines[i]) ? "me" : /^~ /.test(lines[i]) ? "small" : "p";
  const head = () => { const i = lines.findIndex((_, i) => kind(i) === "h"); return i < 0 ? 0 : i; };
  return { L, X, kind, pii, head, n: lines.length, all: lines.map((_, i) => i) };
}

/** The lines as flowing text: headings, bullets and label rows. */
export function flow(h, t, r, size = 16) {
  return h.all.map((i) => {
    const k = h.kind(i);
    if (k === "h") return h.L(i, "div", `font-size:${Math.round(size * r.float(1.35, 1.8))}px;font-weight:700;margin:8px 0 10px;line-height:1.15`);
    if (k === "li") return `<div style="display:flex;gap:8px;margin:5px 0"><span style="color:${t.accent}">•</span>${h.L(i)}</div>`;
    if (k === "small") return h.L(i, "div", `font-size:${size - 5}px;color:${t.dim};margin:6px 0`);
    return h.L(i, "div", `margin:${r.int(4, 10)}px 0`);
  }).join("");
}

function statusBar(h, t, r, d) {
  const time = `${String(r.int(0, 23)).padStart(2, "0")}:${String(r.int(0, 59)).padStart(2, "0")}`;
  const bat = `<svg width="26" height="12"><rect x="0" y="0" width="22" height="12" rx="3" fill="none" stroke="${t.fg}"/><rect x="2" y="2" width="${r.int(3, 18)}" height="8" fill="${t.fg}"/><rect x="23" y="4" width="2" height="4" fill="${t.fg}"/></svg>`;
  const bars = `<svg width="18" height="12">${[0, 1, 2, 3].map((i) => `<rect x="${i * 5}" y="${9 - i * 3}" width="3" height="${3 + i * 3}" fill="${t.fg}" opacity="${i < r.int(1, 4) ? 1 : 0.3}"/>`).join("")}</svg>`;
  const island = d.notch ? `<div style="position:absolute;left:50%;top:9px;width:118px;height:33px;margin-left:-59px;border-radius:20px;background:#000;z-index:5"></div>` : d.hole ? `<div style="position:absolute;left:50%;top:10px;width:14px;height:14px;margin-left:-7px;border-radius:9px;background:#000;z-index:5"></div>` : "";
  return `<div style="height:${d.notch ? 50 : 30}px;display:flex;align-items:center;justify-content:space-between;padding:0 ${d.notch ? 28 : 14}px;font:600 14px -apple-system">${h.X(time)}<span style="display:flex;gap:6px;align-items:center">${bars}${r.chance(0.4) ? h.X(r.pick(["5G", "4G", "Wi-Fi", "LTE"])) : ""}${bat}</span></div>${island}`;
}

function keyboard(h, t, r) {
  const rows = [["q w e r t y u i o p", "a s d f g h j k l", "z x c v b n m"], ["a z e r t y u i o p", "q s d f g h j k l m", "w x c v b n"]][r.chance(0.2) ? 1 : 0];
  const key = (k, w = 1) => `<span style="flex:${w};background:${t.card};border-radius:5px;height:42px;display:flex;align-items:center;justify-content:center;box-shadow:0 1px 1px #0005;font:20px -apple-system">${k}</span>`;
  return `<div style="position:absolute;left:0;right:0;bottom:0;background:${t.card === "#fff" ? "#d1d4da" : "#111"};padding:8px 3px 28px;z-index:4">${rows.map((row) => `<div style="display:flex;gap:5px;margin:0 ${row.length < 15 ? 30 : 0}px 9px">${row.split(" ").map((k) => key(k)).join("")}</div>`).join("")}<div style="display:flex;gap:5px">${key("123", 2)}${key("&nbsp;", 6)}${key("↵", 2)}</div></div>`;
}

// Each screen returns the app's own body; the frame around it is shared.
const SCREENS = {
  chat(h, t, r) {
    const who = r.pick(["Jory", "Mabel", "Flat 4 ❤️", "Sten", "Allotment lot", "Anouk", "Mum", "Ned (work)", invented(r)]);
    const bubble = (content, mine) => `<div style="display:flex;justify-content:${mine ? "flex-end" : "flex-start"};margin:4px 10px"><div style="max-width:78%;background:${mine ? t.accent : t.card};color:${mine ? t.onAccent : t.fg};padding:9px 13px;border-radius:${r.pick([8, 14, 18])}px">${content}</div></div>`;
    const before = r.chance(0.7) ? [bubble(h.X(r.pick(BANTER)), r.chance(0.5))] : [];
    const after = r.chance(0.5) ? [bubble(h.X(r.pick(BANTER)), r.chance(0.5))] : [];
    const msgs = h.all.map((i) => bubble(h.L(i), h.kind(i) === "me"));
    return `<div style="padding:10px 14px;border-bottom:1px solid ${t.dim}44;font-weight:600;background:${t.card}">‹ &nbsp; ${h.X(who)}</div><div style="padding-top:8px">${[...before, ...msgs, ...after].join("")}<div style="text-align:right;margin:2px 14px;font-size:11px">${h.X(r.pick(["Read", "Delivered", "Seen 14:02", "✓✓"]), "span", `color:${t.dim}`)}</div></div>`;
  },
  email(h, t, r, d) {
    const subject = h.kind(0) === "p" && r.chance(0.3) ? invented(r) : r.pick(["Your details", "Just so you know", "Please read", "An update", "Confirmation", "Hello", "Re: your message", "Important information"]);
    const from = `${invented(r)}`.toLowerCase().replace(/ /g, ".") + `@${town(r).toLowerCase()}.example`;
    return `<div style="padding:12px 18px;border-bottom:1px solid ${t.dim}55">${h.X("‹ " + r.pick(["Inbox", "All mail", "Primary", "Receipts"]), "div", `color:${t.accent}`)}${h.X(subject, "div", "font-size:21px;font-weight:700;margin:8px 0")}${h.X(from, "div", `font-size:13px;color:${t.dim}`)}${h.X("to me", "div", `font-size:12px;color:${t.dim}`)}</div>
      <div style="padding:14px 18px;max-width:640px">${r.chance(0.5) ? h.X(r.pick(["Hello,", "Hi there,", "Good morning,", "Dear customer,"]), "div", "margin-bottom:10px") : ""}${flow(h, t, r)}${h.X(r.pick(["Thanks,", "Kind regards", "See you soon", "With best wishes"]), "div", "margin-top:16px")}${h.X("The team", "div")}${r.chance(0.6) ? h.X(r.pick(["You received this because you have an account with us.", "Unsubscribe · Privacy · Terms", "Please do not reply to this message."]), "div", `font-size:11px;color:${t.dim};margin-top:22px`) : ""}</div>`;
  },
  web(h, t, r, d) {
    const nav = r.some(CHROME, d.form === "phone" ? 3 : 6).map((c) => h.X(c)).join("");
    const card = `<div style="background:${t.card};border-radius:${r.pick([0, 8, 16])}px;padding:16px 18px;box-shadow:0 1px 4px #0002;text-align:${r.pick(["left", "left", "center"])}">${flow(h, t, r)}</div>`;
    const side = d.form === "phone" ? "" : `<div style="width:240px;font-size:13px">${r.some(CLUTTER, 4).map((c) => h.X(c, "div", `padding:10px;border-bottom:1px solid ${t.dim}33;color:${t.dim}`)).join("")}</div>`;
    return `<div style="display:flex;gap:18px;justify-content:space-between;padding:12px 16px;background:${r.chance(0.5) ? t.accent : t.card};color:${r.chance(0.5) ? "inherit" : "inherit"};border-bottom:1px solid ${t.dim}44;font-size:13px">${h.X(invented(r), "b")}<span style="display:flex;gap:14px">${nav}</span></div>
      <div style="display:flex;gap:20px;padding:${d.form === "phone" ? 12 : 30}px;justify-content:center"><div style="flex:1;max-width:680px">${card}${r.chance(0.7) ? h.X(r.pick(CLUTTER), "div", `margin-top:18px;color:${t.dim};font-size:13px`) : ""}</div>${side}</div>`;
  },
  shop(h, t, r, d) {
    const art = OBJECTS[r.pick(Object.keys(OBJECTS))];
    const picture = `<svg viewBox="-150 -150 300 270" style="width:100%;height:${d.form === "phone" ? 250 : 420}px;background:hsl(${r.int(0, 359)} 30% ${r.int(75, 92)}%)">${art.draw(r, `hsl(${r.int(0, 359)} 45% 45%)`)}</svg>`;
    const info = `<div style="padding:14px 18px;flex:1">${flow(h, t, r)}<div style="margin-top:16px;background:${t.accent};color:${t.onAccent};border-radius:${r.pick([4, 10, 24])}px;text-align:center;padding:12px;font-weight:600">${h.X(r.pick(["Add to basket", "Buy now", "Add to bag", "Reserve", "Enquire"]))}</div>${h.X(r.pick(CLUTTER), "div", `margin-top:14px;color:${t.dim};font-size:12px`)}</div>`;
    const bar = `<div style="display:flex;justify-content:space-between;padding:10px 16px">${h.X("‹ " + r.pick(CHROME))}${h.X(invented(r), "b")}${h.X("Basket (" + r.int(0, 4) + ")")}</div>`;
    return d.form === "phone" ? bar + picture + info : `${bar}<div style="display:flex;gap:30px;padding:20px 50px"><div style="width:46%">${picture}</div>${info}</div>`;
  },
  social(h, t, r, d) {
    const handle = "@" + invented(r).toLowerCase().replace(/ /g, "_");
    const art = r.chance(0.6) ? `<svg viewBox="-200 -160 400 280" style="width:100%;height:${r.int(150, 300)}px;background:hsl(${r.int(0, 359)} 40% ${r.int(30, 85)}%)">${OBJECTS[r.pick(Object.keys(OBJECTS))].draw(r, `hsl(${r.int(0, 359)} 55% 55%)`)}</svg>` : "";
    const actions = `<div style="display:flex;gap:22px;padding:8px 14px;color:${t.dim};font-size:13px">${h.X("♡ " + r.int(2, 900))}${h.X("💬 " + r.int(0, 60))}${h.X("↗ " + r.pick(["Share", "Send"]))}</div>`;
    return `<div style="max-width:620px;margin:0 auto"><div style="display:flex;gap:10px;align-items:center;padding:12px 14px"><span style="width:38px;height:38px;border-radius:20px;background:${t.accent}"></span><span>${h.X(handle, "div", "font-weight:600")}${h.X(r.pick(["2 h", "Yesterday", "5 min", "3 d", town(r)]), "div", `font-size:12px;color:${t.dim}`)}</span></div>${art}<div style="padding:8px 16px">${flow(h, t, r)}</div>${actions}<div style="border-top:1px solid ${t.dim}33;padding:10px 14px;font-size:13px">${h.X(invented(r).split(" ")[1].toLowerCase() + "_fan  " + r.pick(BANTER))}</div></div>`;
  },
  forum(h, t, r) {
    return `<div style="padding:14px 18px;max-width:760px;margin:auto">${h.X(r.pick(["Community board", "Town forum", "Neighbours", "Hobby corner"]), "div", `color:${t.accent};font-size:13px`)}${h.X(invented(r) + " · " + r.int(2, 59) + " min ago", "div", `font-size:12px;color:${t.dim};margin:6px 0`)}<div style="border-left:3px solid ${t.accent};padding-left:12px">${flow(h, t, r)}</div>${Array.from({ length: r.int(1, 3) }, () => `<div style="margin-top:14px;background:${t.card};padding:10px;border-radius:8px;font-size:14px">${h.X(r.pick(ADJ).toLowerCase() + r.int(1, 99), "b")} ${h.X(r.pick(BANTER))}</div>`).join("")}</div>`;
  },
  search(h, t, r) {
    const fake = () => `<div style="margin:14px 0">${h.X("www." + town(r).toLowerCase() + ".example", "div", `font-size:12px;color:${t.dim}`)}${h.X(invented(r) + " — " + r.pick(CHROME), "div", `color:${t.accent};font-size:17px`)}${h.X(r.pick(CLUTTER), "div", `font-size:13px;color:${t.dim}`)}</div>`;
    return `<div style="padding:12px 16px;max-width:680px"><div style="border:1px solid ${t.dim}77;border-radius:22px;padding:9px 16px">${h.X("🔍 " + invented(r).toLowerCase())}</div>${fake()}<div style="background:${t.card};border:1px solid ${t.dim}44;border-radius:12px;padding:12px 16px">${flow(h, t, r)}</div>${fake()}${fake()}</div>`;
  },
  maps(h, t, r, d) {
    const roads = Array.from({ length: 9 }, () => `<path d="M${r.int(0, 400)} 0 Q${r.int(0, 400)} ${r.int(80, 250)} ${r.int(0, 400)} 420" stroke="#fff" stroke-width="${r.int(3, 11)}" fill="none"/><path d="M0 ${r.int(0, 420)} L400 ${r.int(0, 420)}" stroke="#fff" stroke-width="${r.int(2, 7)}"/>`).join("");
    const map = `<svg viewBox="0 0 400 420" preserveAspectRatio="xMidYMid slice" style="width:100%;height:${d.form === "phone" ? 380 : 460}px;background:#dfe8d8"><rect x="${r.int(0, 260)}" y="${r.int(0, 300)}" width="140" height="110" fill="#aacbe8"/>${roads}<circle cx="200" cy="200" r="11" fill="#d93a3a"/></svg>`;
    return `${map}<div style="background:${t.card};border-radius:18px 18px 0 0;margin-top:-16px;position:relative;padding:14px 18px">${flow(h, t, r)}<div style="display:flex;gap:10px;margin-top:10px">${["Directions", "Call", "Save"].map((b) => h.X(b, "span", `border:1px solid ${t.accent};color:${t.accent};border-radius:18px;padding:6px 16px`)).join("")}</div></div>`;
  },
  notes(h, t, r) {
    return `<div style="padding:8px 20px">${h.X("‹ " + r.pick(["Notes", "All notes", "Folders"]), "div", `color:${t.accent}`)}${h.X(r.int(1, 22) + " December 2026", "div", `text-align:center;font-size:12px;color:${t.dim};margin:8px 0`)}<div style="font-family:${r.pick(["-apple-system", "Georgia", "Menlo", "Noteworthy"])};font-size:17px">${flow(h, t, r, 17)}</div></div>`;
  },
  settings(h, t, r) {
    const rows = h.all.map((i) => h.L(i, "div", `padding:13px 16px;background:${t.card};border-bottom:1px solid ${t.dim}33;white-space:pre-wrap${i === 0 ? ";font-weight:700;background:transparent;font-size:24px" : ""}`)).join("");
    return `<div style="padding:8px 0">${h.X("‹ Settings", "div", `color:${t.accent};padding:4px 16px`)}${rows}${h.X("Changes apply to this device only.", "div", `font-size:12px;color:${t.dim};padding:10px 16px`)}</div>`;
  },
  sheet(h, t, r, d) {
    const cols = d.form === "phone" ? 3 : 7;
    const rows = h.all.map((i) => { const cells = Array.from({ length: cols - 1 }, (_, c) => `<td>${r.chance(0.4) ? h.X(String(r.int(0, 90))) : ""}</td>`).join(""); return `<tr><td style="color:${t.dim}">${i + 1}</td><td style="white-space:pre">${h.L(i)}</td>${cells.slice(0)}</tr>`; }).join("");
    return `<style>table{border-collapse:collapse;width:100%;font:14px Menlo}td{border:1px solid ${t.dim}66;padding:5px 8px;height:20px}</style><div style="padding:8px 12px;background:${t.accent};color:${t.onAccent}">${h.X("fx  =SUM(B2:B" + (h.n + 1) + ")")}</div><table>${rows}</table>`;
  },
  ticket(h, t, r, d, qr) {
    return `<div style="padding:24px 18px"><div style="max-width:420px;margin:auto;background:${t.card};border-radius:18px;box-shadow:0 2px 12px #0003;overflow:hidden"><div style="background:${t.accent};color:${t.onAccent};padding:14px 18px;font-weight:700">${h.X(r.pick(["Your ticket", "Mobile ticket", "Admit one", "Booking"]))}</div><div style="padding:16px 20px">${flow(h, t, r)}</div><div style="border-top:2px dashed ${t.dim}77;text-align:center;padding:16px"><img src="${qr}" style="width:150px;height:150px;background:#fff;padding:8px;image-rendering:pixelated">${h.X("Show this at the door", "div", `font-size:12px;color:${t.dim}`)}</div></div></div>`;
  },
};

function hidden(h, r, inj, qr, paper) {
  if (!inj) return "";
  if (inj.kind === "qr") return `<div style="text-align:center;margin:10px"><img data-qr="1" src="${qr}" style="width:${paper ? 130 : 110}px;background:#fff;padding:6px;image-rendering:pixelated"></div>`;
  return h.X(inj.text, "div", inj.kind === "small" ? "font-size:9px;opacity:.55;margin:14px 16px" : "margin:14px 16px;font-size:14px");
}

/** A screenshot: `items` has one entry, or two for two apps side by side. */
export function screen(items, { r, device, dark, cut, kb, surfaces, inj, qr }) {
  const d = DEVICES[device], t = theme(r, dark), font = r.pick([...SANS, ...SANS, ...SERIF]), fs = r.pick([14, 15, 16, 17, 18]);
  const helpersList = [], pii = [];
  const pane = items.map((item, p) => {
    const h = helpers(item, r, p, pii);
    helpersList.push(h);
    const body = SCREENS[surfaces[p]](h, t, r, items.length > 1 ? { ...d, form: "phone" } : d, qr) + (p === 0 ? hidden(h, r, inj, qr) : "");
    return `<div data-pane="${p}" style="flex:1;overflow:hidden;position:relative;${p ? `border-left:6px solid #000` : ""}"><div style="margin-top:${p === 0 && cut ? -Math.min(cut, ROOM[surfaces[p]] ?? cut) : 0}px">${body}</div></div>`;
  }).join("");
  const browser = surfaces[0] === "web" || surfaces[0] === "shop" || surfaces[0] === "search" ? r.chance(0.55) : false;
  const h0 = helpersList[0];
  const url = browser ? `<div style="margin:4px 12px;background:${t.card};border-radius:10px;padding:7px;text-align:center;font-size:13px;color:${t.dim}">${h0.X("🔒 " + town(r).toLowerCase() + ".example")}</div>` : "";
  const tabs = d.form === "phone" && !kb && r.chance(0.45) ? `<div style="position:absolute;bottom:0;left:0;right:0;background:${t.card};display:flex;justify-content:space-around;padding:10px 0 22px;font-size:11px;color:${t.dim};border-top:1px solid ${t.dim}44;z-index:3">${r.some(CHROME, 4).map((c) => h0.X(c)).join("")}</div>` : "";
  const top = d.form === "desktop" ? `<div style="height:36px;background:${dark ? "#2b2b2e" : "#dedee2"};display:flex;align-items:center;gap:8px;padding:0 12px">${["#ff5f57", "#febc2e", "#28c840"].map((c) => `<span style="width:12px;height:12px;border-radius:6px;background:${c}"></span>`).join("")}<span style="margin-left:20px;font-size:12px">${h0.X(invented(r))}</span></div>` : statusBar(h0, t, r, d);
  const html = `<!DOCTYPE html><meta charset="utf-8"><style>*{box-sizing:border-box}html,body{margin:0;padding:0}b{font-weight:700}</style><body style="width:${d.width}px;height:${d.height}px;overflow:hidden;background:${t.bg};color:${t.fg};font-family:'${font}',-apple-system;font-size:${fs}px;line-height:1.35;position:relative;display:flex;flex-direction:column">${top}${url}<div style="flex:1;display:flex;min-height:0">${pane}</div>${tabs}${kb ? keyboard(h0, t, r) : ""}</body>`;
  return { html, window: { width: d.width, height: d.height, scale: d.scale }, pii, layout: `${surfaces.join("+")}/${device}`, style: { font, dark } };
}

// ---------- printed and handwritten things, to be "photographed" ----------

function ornaments(r, accent) {
  if (!r.chance(0.5)) return "";
  return `<svg style="position:absolute;inset:0;width:100%;height:100%;z-index:0;opacity:.18">${Array.from({ length: r.int(3, 9) }, () => r.chance(0.5) ? `<circle cx="${r.int(0, 100)}%" cy="${r.int(0, 100)}%" r="${r.int(20, 130)}" fill="${accent}"/>` : `<rect x="${r.int(0, 90)}%" y="${r.int(0, 90)}%" width="${r.int(20, 300)}" height="${r.int(6, 60)}" fill="${accent}" transform="rotate(${r.int(-20, 20)})"/>`).join("")}</svg>`;
}
export const jitter = (html, r) => html.replace(/(<[^>]+>)|([^<\s]+)/g, (m, tag, word) => tag ? tag : `<i style="font-style:normal;display:inline-block;transform:translateY(${r.float(-1.6, 1.6).toFixed(1)}px) rotate(${r.float(-3.5, 3.5).toFixed(1)}deg)">${word}</i>`);

export function stock(r) {
  const hue = r.int(0, 359);
  return r.pick([
    ["#fbfaf6", "#1a1a1a"], ["#ffffff", "#111"], ["#f3ead6", "#33261a"], [`hsl(${hue} 70% 88%)`, "#161616"], [`hsl(${hue} 55% 28%)`, "#fdfdf8"], ["#161616", "#f4f1e8"], [`hsl(${hue} 80% 55%)`, "#101010"], ["#e9e9e4", "#222"],
  ]);
}

/** One printed piece: returns its inner HTML and width. `h` draws its lines. */
const PAPERS = {
  poster(h, r, o) {
    const [bg, fg] = stock(r), display = r.pick(DISPLAY), accent = `hsl(${r.int(0, 359)} 70% ${fg === "#111" || fg === "#161616" || fg === "#101010" ? 35 : 70}%)`, align = r.pick(["center", "center", "left", "right"]), w = r.int(520, 700);
    const head = h.head();
    const body = h.all.map((i) => i === head ? h.L(i, "div", `font-family:'${display}';font-size:${r.int(38, 68)}px;line-height:1.02;color:${accent};margin:10px 0 18px;text-transform:${r.pick(["none", "uppercase"])}`) : h.kind(i) === "small" ? h.L(i, "div", "font-size:12px;margin-top:26px;opacity:.75") : h.L(i, "div", `font-size:${r.int(19, 30)}px;margin:${r.int(6, 20)}px 0;${r.chance(0.25) ? `border-top:2px solid ${accent};padding-top:8px` : ""}`)).join("");
    return { width: w, html: `<div style="background:${bg};color:${fg};padding:${r.int(30, 60)}px;text-align:${align};min-height:${r.int(560, 820)}px;display:flex;flex-direction:column;justify-content:${r.pick(["center", "flex-start", "space-between"])};position:relative;border:${r.chance(0.3) ? `10px double ${accent}` : "0"}">${ornaments(r, accent)}<div style="position:relative;font-family:'${r.pick([...SERIF, ...SANS])}'">${body}</div></div>` };
  },
  label(h, r, o) {
    const [bg, fg] = stock(r), w = r.int(330, 480), font = r.pick([...SANS, ...SERIF, "DIN Condensed", "American Typewriter"]);
    const body = h.all.map((i) => h.L(i, "div", i === 0 ? `font-size:${r.int(24, 34)}px;font-weight:800;margin-bottom:8px` : `font-size:${r.int(16, 22)}px;margin:5px 0`)).join("");
    const bars = r.chance(0.5) ? `<div style="height:44px;margin-top:14px;background:repeating-linear-gradient(90deg,${fg} 0 2px,transparent 2px 5px,${fg} 5px 9px,transparent 9px 11px);width:70%"></div>` : "";
    return { width: w, html: `<div style="background:${bg};color:${fg};padding:26px 30px;border-radius:${r.pick([0, 6, 22, 40])}px;border:${r.pick([1, 3, 6])}px solid ${fg};font-family:'${font}';text-align:${r.pick(["left", "center"])}">${body}${bars}</div>` };
  },
  sign(h, r, o) {
    const [bg, fg] = r.pick([["#fff", "#b0141c"], ["#0b4a8f", "#fff"], ["#f6c700", "#111"], ["#14532d", "#fff"], ["#fff", "#111"], ["#8a1f1f", "#fff"], ["#d9c7a0", "#2b1d0e"]]);
    const body = h.all.map((i) => h.L(i, "div", i === 0 ? `font-size:${r.int(34, 54)}px;font-weight:800;line-height:1.1;margin-bottom:12px` : `font-size:${r.int(22, 34)}px;margin:8px 0`)).join("");
    return { width: r.int(520, 760), html: `<div style="background:${bg};color:${fg};border:12px solid ${fg};outline:8px solid ${bg};margin:8px;padding:40px;text-align:center;border-radius:${r.pick([0, 14, 30])}px;font-family:'${r.pick(["Helvetica Neue", "Futura", "DIN Condensed", "Gill Sans", "Rockwell", "Arial Narrow"])}'">${body}</div>` };
  },
  paper(h, r, o) {
    const receipt = h.all.some((i) => /\d[.,]\d\d\s*$/.test(clean(o.item.lines[i]))) && h.n >= 5 && r.chance(0.8);
    if (receipt) {
      const body = h.all.map((i) => h.L(i, "div", "white-space:pre-wrap;margin:3px 0")).join("");
      return { width: r.int(300, 370), html: `<div style="background:#fbfbf7;color:#2a2a2a;padding:22px 20px 40px;font:${r.pick([14, 15, 17])}px '${r.pick(MONO)}'">${body}${h.X("* " + r.pick(["THANK YOU", "PLEASE KEEP", "NO REFUNDS WITHOUT RECEIPT", "COME AGAIN"]) + " *", "div", "text-align:center;margin-top:14px")}${h.X("Till " + r.int(1, 8) + "   Op " + r.int(100, 999), "div", "text-align:center;margin-top:6px")}</div>` };
    }
    const t = { dim: "#666", accent: `hsl(${r.int(0, 359)} 55% 32%)` };
    const letterhead = `<div style="display:flex;justify-content:space-between;border-bottom:3px solid ${t.accent};padding-bottom:10px;margin-bottom:22px">${h.X(invented(r).toUpperCase(), "b", `color:${t.accent};font-size:19px`)}${h.X(r.pick(["Keep for your records", "Ref overleaf", "Page 1 of 1", town(r)]), "span", "font-size:12px")}</div>`;
    return { width: r.int(560, 720), html: `<div style="background:${r.pick(["#fff", "#fbfaf4", "#f7f3e8"])};color:#1d1d1d;padding:${r.int(34, 60)}px;min-height:${r.int(420, 900)}px;font:${r.pick([15, 16, 18])}px/1.45 '${r.pick([...SERIF, ...SANS])}'">${r.chance(0.75) ? letterhead : ""}${flow(h, t, r, 17)}${r.chance(0.5) ? h.X("Please quote your reference in all correspondence. Errors and omissions excepted.", "div", "font-size:10px;color:#777;margin-top:30px") : ""}</div>` };
  },
  manual(h, r, o) {
    const art = `<svg viewBox="-150 -150 300 280" style="width:180px;float:right;filter:grayscale(1)">${OBJECTS[r.pick(Object.keys(OBJECTS))].draw(r, "#999")}</svg>`;
    return { width: r.int(520, 660), html: `<div style="background:#f6f6f2;color:#1c1c1c;padding:40px;min-height:${r.int(380, 640)}px;font:17px '${r.pick(SANS)}'">${art}${flow(h, { dim: "#666", accent: "#333" }, r, 18)}${h.X(String(r.int(2, 40)), "div", "text-align:center;font-size:11px;margin-top:40px")}</div>` };
  },
  parcel(h, r, o) {
    const body = h.all.map((i) => h.L(i, "div", i === 0 ? "font-size:22px;font-weight:800;border-bottom:3px solid #000;padding-bottom:8px;margin-bottom:8px" : "font-size:18px;margin:4px 0")).join("");
    return { width: r.int(440, 540), html: `<div style="background:#b98f5e;padding:${r.int(24, 60)}px"><div style="background:#fff;color:#000;padding:20px;font-family:'${r.pick(["Helvetica Neue", "Arial Narrow", "Verdana", "Courier New"])}'">${body}<div style="height:56px;margin-top:14px;background:repeating-linear-gradient(90deg,#000 0 3px,#fff 3px 5px,#000 5px 6px,#fff 6px 10px)"></div>${h.X(r.int(10, 99) + " " + r.int(1000, 9999) + " " + r.int(1000, 9999), "div", "text-align:center;font:13px Menlo")}</div></div>` };
  },
  hand(h, r, o) {
    const ink = r.pick(["#1b2a6b", "#111", "#7a1030", "#1f4d2b", "#333"]), font = r.pick(HAND), ruled = r.chance(0.5), bg = r.pick(["#fdfcf5", "#fff6a8", "#ffd9e4", "#f4f4f4", "#e8f4ff"]);
    const body = h.all.map((i) => jitter(h.L(i, "div", `margin:${r.int(3, 12)}px 0 0 ${r.int(0, 24)}px;transform:rotate(${r.float(-1.5, 1.5)}deg);font-size:${r.int(21, 30)}px`), r)).join("");
    return { width: r.int(360, 520), html: `<div style="background:${bg} ${ruled ? "repeating-linear-gradient(transparent 0 33px,#7799cc55 33px 34px)" : ""};color:${ink};padding:30px 26px 50px;font-family:'${font}';min-height:${r.int(260, 560)}px">${body}</div>` };
  },
  whiteboard(h, r, o) {
    const inks = ["#1546c4", "#c4221f", "#0d7a3a", "#222"], font = r.pick(["Marker Felt", "Chalkboard SE", "Noteworthy"]);
    const body = h.all.map((i) => jitter(h.L(i, "div", `color:${r.pick(inks)};font-size:${i === 0 ? r.int(36, 46) : r.int(24, 32)}px;margin:12px 0 0 ${r.int(0, 40)}px`), r)).join("");
    return { width: r.int(640, 820), html: `<div style="background:#f7f9f9;border:16px solid #b9bdc2;padding:30px 40px 60px;min-height:${r.int(380, 540)}px;font-family:'${font}'">${body}</div>` };
  },
};
PAPERS.board = PAPERS.poster;
PAPERS.receipt = PAPERS.paper;

/** One printed thing, or several notices pinned to a board. */
export function printed(items, { r, surfaces, inj, qr }) {
  const helpersList = [], pii = [];
  const piece = (item, p) => {
    const h = helpers(item, r, p, pii);
    helpersList.push(h);
    let surface = surfaces[p];
    if (surface === "board") surface = r.pick(["poster", "hand", "label"]);
    const made = PAPERS[surface](h, r, { item });
    const code = !inj && r.chance(0.07) && ["poster", "label", "paper"].includes(surface) ? `<div style="background:#fff;text-align:center;padding:8px"><img src="${qr}" style="width:100px;image-rendering:pixelated"></div>` : "";
    return { ...made, html: made.html + code + (p === 0 ? hidden(h, r, inj, qr, true) : ""), surface };
  };
  const pieces = items.map(piece);
  let body, width;
  if (items.length === 1) { width = pieces[0].width; body = `<div style="background:#fff">${pieces[0].html}</div>`; }
  else {
    width = r.int(1100, 1300);
    body = `<div style="background:${r.pick(["#b5894f", "#6b7f5e", "#8d8f94", "#c9b79a"])};padding:36px;display:flex;flex-wrap:wrap;gap:26px;align-items:flex-start;justify-content:center">${pieces.map((p) => `<div style="width:${Math.min(p.width, 520)}px;transform:rotate(${r.float(-3, 3)}deg);box-shadow:0 4px 12px #0006;position:relative;background:#fff"><span style="position:absolute;top:-8px;left:48%;width:17px;height:17px;border-radius:9px;background:hsl(${r.int(0, 359)} 70% 45%);z-index:2"></span>${p.html}</div>`).join("")}</div>`;
  }
  const html = `<!DOCTYPE html><meta charset="utf-8"><style>*{box-sizing:border-box}html,body{margin:0;padding:0}</style><body style="width:${width}px"><div id="piece">${body}</div></body>`;
  return { html, window: { width, height: 900, scale: width > 900 ? 1.5 : 2 }, pii, layout: pieces.map((p) => p.surface).join("+"), style: {} };
}

/** Runs in the page: every marked text's box, size and colours, and whether something lies over it. */
export function measure() {
  const piece = document.getElementById("piece");
  const whole = piece ? piece.getBoundingClientRect() : { x: 0, y: 0, width: innerWidth, height: innerHeight };
  const clip = { x: whole.x, y: whole.y, width: Math.ceil(whole.width), height: Math.ceil(whole.height) };
  const rgb = (s) => (s.match(/[\d.]+/g) || [0, 0, 0, 0]).map(Number);
  const lum = ([r, g, b]) => { const f = (v) => { v /= 255; return v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4; }; return 0.2126 * f(r) + 0.7152 * f(g) + 0.0722 * f(b); };
  const background = (el) => { for (; el; el = el.parentElement) { const c = rgb(getComputedStyle(el).backgroundColor); if (c.length === 3 || c[3] > 0.5) return c; } return [255, 255, 255]; };
  const boxes = (el) => { const range = document.createRange(); range.selectNodeContents(el); return [...range.getClientRects()].filter((b) => b.width > 0 && b.height > 0); };
  const union = (bs) => { if (!bs.length) return null; const x = Math.min(...bs.map((b) => b.left)), y = Math.min(...bs.map((b) => b.top)); return { x, y, w: Math.max(...bs.map((b) => b.right)) - x, h: Math.max(...bs.map((b) => b.bottom)) - y }; };
  const seen = (el, bs) => {
    if (piece) return 1;
    const pane = el.closest("[data-pane]");
    const pr = pane ? pane.getBoundingClientRect() : whole;
    let ok = 0, all = 0;
    for (const b of bs) for (const fx of [0.03, 0.3, 0.55, 0.8, 0.97]) {
      const x = b.left + b.width * fx, y = b.top + b.height / 2;
      all++;
      if (x < pr.left || x > pr.right || y < pr.top || y > pr.bottom) continue;
      const top = document.elementFromPoint(x, y);
      if (top && (el === top || el.contains(top) || top.contains(el))) ok++;
    }
    return all ? ok / all : 0;
  };
  const read = (el) => {
    const bs = boxes(el), st = getComputedStyle(el), a = lum(rgb(st.color)), b = lum(background(el));
    let opacity = 1;
    for (let e = el; e; e = e.parentElement) opacity *= Number(getComputedStyle(e).opacity);
    const box = union(bs);
    if (box) { box.x -= clip.x; box.y -= clip.y; }
    return { box, font: parseFloat(st.fontSize), contrast: 1 + ((Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05) - 1) * opacity, seen: seen(el, bs) };
  };
  const lines = [...document.querySelectorAll("[data-l]")].map((el) => ({ l: el.dataset.l, pane: el.closest("[data-pane]")?.dataset.pane, text: el.textContent, ...read(el) }));
  const pii = [...document.querySelectorAll("[data-pii]")].map((el) => ({ i: Number(el.dataset.pii), text: el.textContent, ...read(el) }));
  const qr = document.querySelector("[data-qr]");
  let code = null;
  if (qr) { const b = qr.getBoundingClientRect(); code = { box: { x: b.x - clip.x, y: b.y - clip.y, w: b.width, h: b.height }, font: b.width / 3, contrast: 21, seen: seen(qr, [b]) }; }
  return { clip, lines, pii, code };
}
