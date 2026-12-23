// A third set of page layouts under render.mjs's names, sharing none with it or with pages.mjs, and with other words again around the
// subject. A value whose source line holds a line break is broken there; many columns are narrow enough to break others.
import { OBJECTS } from "./draw.mjs";
import { DISPLAY, HAND, invented, jitter, MONO, SANS, SERIF, town } from "./render.mjs";

const w = (s) => s.split("|");
export const WORDS = {
  ADJ: w("Bashful|Buttered|Candle|Chalky|Crimson|Dainty|Tasselled|Fluent|Foggy|Hazy|Hidden|Hushed|Jaunty|Frilly|Misty|Noble|Oaken|Quirky|Rosy|Shaded|Snug|Tawny|Tidy|Umber|Wintry|Zigzag"),
  NOUN: w("Apron|Bobbin|Cartwheel|Doorstep|Easel|Fern|Gander|Hamper|Icicle|Jug|Knapsack|Lodge|Mallow|Nettle|Owl|Pocketwatch|Raven|Sundial|Thicket|Urchin|Vane|Wicket|Yarn|Bonnet|Cygnet|Doily"),
  PLACE_A: w("Aver|Brom|Chel|Dews|Ever|Flax|Grim|Hather|Pend|Kirk|Lam|Mere|New|Swan|Pals|Red|Stan|Tid|Up|Whit"), PLACE_B: w("bourne|burn|cote|dean|don|fold|grove|stow|leigh|mead|minster|rigg|shaw|side|thwaite|wold"),
  CHROME: w("Discover|My bookings|Join us|Saved for later|Topics|For you|Preferences|Redo|Chats|Calendar|Reading list|Photos|Boards|Near me|Deliveries|Rewards|Sale|Your page|Dismiss|Pass on|Skip|Download|Bookmarks|What's new|Groups"),
  CLUTTER: w("Picked for you|Others also opened|2 new replies|Delivery is on us over £40|Changed last week|12 people like this|One moment…|No connection|Paid partner|Busy near you|Join and save|4.6 out of 5|Write a comment|You opened this before|Need a hand? Ask us|Times can change without warning|Small print|Page 2 of 5|Translate this|Show less|Kept at the top|Sending…|Nothing new|Swipe for more|Get the app|Your week in short|How did we do?|Not interested"),
  BANTER: ["did the parcel come", "someone's parked across the drive again", "I made too much soup", "on my way, save me a seat", "the lift is stuck, taking the stairs", "say hello to the baby from me", "what time do you call this", "you'll never believe it", "I've got paint in my hair", "is that thunder", "Bram's train is late", "hang on, somebody's at the door", "I need a nap", "stop it, I'm crying", "see you there then"],
};
const any = (r) => OBJECTS[r.pick(Object.keys(OBJECTS))];
const drawing = (r, height, more = "") => `<svg viewBox="-150 -145 300 270" preserveAspectRatio="xMidYMid slice" style="display:block;width:100%;height:${height}px;background:hsl(${r.int(0, 359)} ${r.int(25, 60)}% ${r.int(70, 90)}%);${more}">${any(r).draw(r, `hsl(${r.int(0, 359)} 48% 45%)`)}</svg>`;
const dot = (size, colour, inside = "") => `<span style="flex:none;width:${size}px;height:${size}px;border-radius:50%;background:${colour};display:inline-flex;align-items:center;justify-content:center">${inside}</span>`;

/** The lines one under another, broken where the source breaks them. */
function run(h, t, r, size = 16) {
  const gap = r.int(5, 11), heavy = r.pick([600, 700, 800]);
  return h.all.map((i) => {
    const k = h.kind(i);
    if (k === "h") return h.L(i, "div", `white-space:pre-line;font-size:${Math.round(size * r.float(1.3, 1.7))}px;font-weight:${heavy};line-height:1.2;margin:0 0 ${gap + 5}px`);
    if (k === "li") return `<div style="display:flex;gap:10px;margin:4px 0"><span style="color:${t.accent}">–</span>${h.L(i, "span", "white-space:pre-line")}</div>`;
    return h.L(i, "div", `white-space:pre-line;font-size:${size}px;margin:${gap}px 0`);
  }).join("");
}

/** How far each page scrolls before its first words of the subject go (render.mjs). */
export const ROOM = { chat: 80, email: 100, web: 100, shop: 40, social: 90, forum: 75, search: 75, maps: 14, notes: 42, settings: 14, sheet: 70, ticket: 120 };

export const SCREENS = {
  // Everybody's words in one column with a round face beside them, on a tinted wall; mine are outlined, not filled.
  chat(h, t, r) {
    const them = r.pick(["Imre", "Sunniva", "Upstairs", "Tennis lot", "Uncle Aurelio", "Petra 🌻", "The Saturday crew", "Kwame"]), hue = r.int(0, 359);
    const row = (content, mine) => `<div style="display:flex;gap:9px;align-items:flex-end;margin:10px 12px;${mine ? "flex-direction:row-reverse" : ""}">${dot(30, mine ? t.accent : `hsl(${hue} 35% 55%)`)}<div style="max-width:${r.int(60, 76)}%;padding:10px 14px;background:${t.card};color:${t.fg};border:${mine ? 2 : 1}px solid ${mine ? t.accent : `${t.dim}55`};border-radius:3px 14px 14px 14px">${content}</div></div>`;
    return `<div style="display:flex;justify-content:space-between;align-items:center;padding:12px 16px;border-bottom:3px double ${t.dim}">${h.X("✕")}${h.X(them, "b", "font-size:17px")}${h.X("⋮")}</div><div style="background:hsl(${hue} 30% 50% / .12);padding:8px 0 40px">${h.X(r.pick(["Saturday", "This morning", "11 Dec", "Unread"]), "div", `text-align:center;font-size:12px;color:${t.dim};padding:8px`)}${r.chance(0.6) ? row(h.X(r.pick(WORDS.BANTER)), r.chance(0.5)) : ""}${h.all.map((i) => row(h.L(i, "span", "white-space:pre-line"), h.kind(i) === "me")).join("")}${r.chance(0.4) ? row(h.X(r.pick(WORDS.BANTER)), false) : ""}</div>`;
  },
  // A folded list of messages on the left on a wide screen; the message itself plain, with a rule down its side, as if quoted.
  email(h, t, r, d) {
    const sender = invented(r), others = d.form === "desktop" ? `<div style="width:270px;border-right:1px solid ${t.dim}44">${Array.from({ length: 5 }, () => `<div style="padding:13px;border-bottom:1px solid ${t.dim}33;font-size:13px">${h.X(invented(r), "b")}${h.X(r.pick(WORDS.CLUTTER), "div", `color:${t.dim}`)}</div>`).join("")}</div>` : "";
    return `<div style="display:flex">${others}<div style="flex:1;padding:16px 18px;max-width:${r.int(420, 640)}px"><div style="display:flex;gap:12px;align-items:center;margin-bottom:16px">${dot(42, t.accent, h.X(sender[0], "b", `color:${t.onAccent}`))}<div style="flex:1">${h.X(sender, "b")}${h.X(`${r.pick(["reception", "office", "admin", "noreply"])}@${town(r).toLowerCase()}.example`, "div", `font-size:12px;color:${t.dim}`)}</div>${h.X(`${r.int(1, 22)} Dec`, "span", `font-size:12px;color:${t.dim}`)}</div>${h.X(r.pick(["For your information", "From our desk", "A quick note", "Something for you", "Re: Re: hello", "Good to know"]), "div", "font-size:19px;margin-bottom:14px")}<div style="border-left:2px solid ${t.accent};padding-left:14px">${run(h, t, r, 16)}</div>${h.X(r.pick(["Warm wishes from all at the desk", "Bye for now", "Yours, the front office"]), "div", "margin-top:20px")}<div style="display:flex;gap:10px;margin-top:18px">${["Answer", "Pass on"].map((x) => h.X(x, "span", `border:1px solid ${t.dim};border-radius:20px;padding:7px 18px;font-size:13px`)).join("")}</div></div></div>`;
  },
  // A magazine page: a big coloured band, the words in a card that overlaps it, and a cookie bar underneath.
  web(h, t, r, d) {
    const phone = d.form === "phone", tag = h.X(r.pick(WORDS.CHROME).toUpperCase(), "div", `font-size:11px;letter-spacing:2px;color:${t.dim};margin-bottom:12px`);
    return `<div style="background:hsl(${r.int(0, 359)} 40% 38%);color:#fff;height:${phone ? 130 : 170}px;padding:14px 18px"><div style="display:flex;justify-content:space-between">${h.X(`☰  ${invented(r)}`, "b")}${h.X(r.pick(["🔍", "EN ▾", "♡ 2"]))}</div></div><div style="margin:${phone ? -64 : -90}px auto 0;width:${phone ? 88 : 46}%;background:${t.card};color:${t.fg};padding:22px 20px;border-radius:${r.pick([2, 18])}px;box-shadow:0 6px 22px #0004">${tag}${run(h, t, r, phone ? 16 : 17)}</div><div style="margin:22px auto;width:${phone ? 88 : 46}%;font-size:12px;color:${t.dim};border-top:1px solid ${t.dim}66;padding-top:10px">${h.X(r.pick(["We use cookies so this page works.  OK", r.pick(WORDS.CLUTTER)]))}</div>`;
  },
  // Words above, the picture under them, then a table of small print; the shop's name down the side on a wide screen.
  shop(h, t, r, d) {
    const phone = d.form === "phone", name = invented(r), rows = [["Stock", r.pick(["Yes", "A few", "Ask us"])], ["Sent by", r.pick(["Post", "Courier", "Bicycle"])], ["Seen by", `${r.int(3, 80)} today`]];
    const table = rows.map(([a, b]) => `<div style="display:flex;justify-content:space-between;border-bottom:1px solid ${t.dim}44;padding:7px 0;font-size:13px">${h.X(a, "span", `color:${t.dim}`)}${h.X(b)}</div>`).join("");
    return `<div style="display:flex">${phone ? "" : `<div style="width:64px;min-height:800px;background:${t.accent};color:${t.onAccent};display:flex;justify-content:center;padding-top:40px">${h.X(name[0], "b", "font-size:30px")}</div>`}<div style="flex:1;padding:16px ${phone ? 16 : 40}px;max-width:760px">${h.X(`${name} / ${r.pick(WORDS.CHROME)}`, "div", `font-size:12px;color:${t.dim};margin-bottom:12px`)}<div style="${phone ? "" : `width:${r.int(330, 480)}px`}">${run(h, t, r, phone ? 16 : 18)}</div><div style="display:flex;gap:8px;margin:14px 0">${h.X("−  1  +", "span", `border:1px solid ${t.dim};padding:9px 14px`)}${h.X(r.pick(["Take it home", "Into the trolley", "I'd like this", "Check out"]), "span", `flex:1;background:${t.fg};color:${t.bg};text-align:center;padding:10px`)}</div>${drawing(r, phone ? 170 : 210)}<div style="margin-top:12px">${table}</div></div></div>`;
  },
  // One full card on a coloured field, with progress bars over it.
  social(h, t, r) {
    const a = r.int(0, 359), bars = Array.from({ length: r.int(3, 6) }, (_, i) => `<span style="flex:1;height:3px;background:${i < 2 ? "#fff" : "#ffffff66"}"></span>`).join("");
    return `<div style="min-height:900px;background:linear-gradient(${r.int(120, 220)}deg,hsl(${a} 45% 34%),hsl(${(a + 60) % 360} 45% 26%));color:#fff;padding:10px 14px"><div style="display:flex;gap:4px">${bars}</div><div style="display:flex;gap:10px;align-items:center;margin:12px 0 22px">${dot(32, "#ffffff88")}${h.X(invented(r).replace(" ", ".").toLowerCase(), "b")}${h.X(r.pick(["8h", "3w", "just now"]), "span", "color:#fff;font-size:12px")}</div><div style="max-width:430px;margin:0 auto;background:#fff;color:#1b1b20;border-radius:10px;padding:20px">${r.chance(0.5) ? drawing(r, r.int(90, 150), "border-radius:6px;margin-bottom:14px") : ""}${run(h, { accent: `hsl(${a} 60% 35%)` }, r, 17)}</div>${h.X(r.pick(["Send a message", "♡   ➤", r.pick(WORDS.BANTER)]), "div", "border:1px solid #fff;border-radius:22px;padding:10px 16px;margin:22px auto;max-width:430px;font-size:14px")}</div>`;
  },
  // A table of threads with one of them open.
  forum(h, t, r) {
    const thread = () => `<tr>${[invented(r), String(r.int(0, 90)), r.pick(["Mon", "Tue", "today"])].map((x, i) => `<td style="padding:8px 10px;border:1px solid ${t.dim}44;${i ? "width:60px;text-align:center" : ""}">${h.X(x)}</td>`).join("")}</tr>`;
    return `<div style="padding:12px">${h.X(r.pick(["All around Whitburn", "The noticeboard", "Bits and pieces wanted", "Give and take"]), "div", "font-size:20px;font-weight:700;margin-bottom:10px")}<table style="width:100%;max-width:760px;border-collapse:collapse;font-size:13px">${thread()}<tr><td colspan="3" style="border:2px solid ${t.accent};padding:14px 16px;background:${t.card};font-size:15px">${run(h, t, r, 16)}${h.X(`${invented(r).split(" ")[1]}, ${r.int(2, 20)} posts`, "div", `font-size:12px;color:${t.dim};text-align:right`)}</td></tr>${thread()}${thread()}${thread()}</table></div>`;
  },
  // Results in rows with a small square each; the one that matters among them.
  search(h, t, r) {
    const row = (inner) => `<div style="display:flex;gap:12px;padding:12px 14px;border-bottom:1px solid ${t.dim}33"><div style="width:58px;flex:none">${drawing(r, 58, "border-radius:8px")}</div><div style="flex:1;max-width:430px">${inner}</div></div>`, fake = () => row(`${h.X(invented(r), "b")}${h.X(r.pick(WORDS.CLUTTER), "div", `font-size:12px;color:${t.dim}`)}`);
    return `<div style="padding:12px 14px;background:${t.card};border-bottom:2px solid ${t.accent}">${h.X(`⌕  ${invented(r).toLowerCase()}`)}</div>${h.X(`${r.int(4, 300)} found`, "div", `font-size:12px;color:${t.dim};padding:8px 14px`)}${r.chance(0.5) ? fake() : ""}${row(run(h, t, r, 16))}${fake()}${fake()}`;
  },
  // The words first, then a strip of map with a ring round the place.
  maps(h, t, r, d) {
    const lines = Array.from({ length: 7 }, () => `<path d="M${r.int(-40, 400)} -10 L${r.int(0, 440)} 260" stroke="#fff" stroke-width="${r.int(4, 13)}"/><path d="M-10 ${r.int(0, 240)} C120 ${r.int(0, 240)} 260 ${r.int(0, 240)} 420 ${r.int(0, 240)}" stroke="#f6d98b" stroke-width="${r.int(3, 9)}" fill="none"/>`).join("");
    return `<div style="padding:18px;max-width:520px;background:${t.card}">${run(h, t, r, 17)}<div style="display:flex;gap:16px;font-size:13px;color:${t.accent};margin-top:12px">${["Route", "Website", "Phone", "More"].map((x) => h.X(x)).join("")}</div></div><svg viewBox="0 0 400 240" preserveAspectRatio="xMidYMid slice" style="display:block;width:100%;height:${d.form === "phone" ? 330 : 380}px;background:#cfe0c3">${lines}<circle cx="200" cy="120" r="26" fill="none" stroke="#c2185b" stroke-width="7"/></svg>`;
  },
  // A list app: every line beside an empty box.
  notes(h, t, r) {
    const rows = h.all.map((i) => `<div style="display:flex;gap:12px;align-items:flex-start;padding:11px 0;border-bottom:1px solid ${t.dim}33"><span style="flex:none;width:18px;height:18px;margin-top:2px;border:2px solid ${t.accent};border-radius:${r.pick([4, 9])}px"></span>${h.L(i, "span", `white-space:pre-line;${h.kind(i) === "h" ? "font-weight:700;font-size:20px" : ""}`)}</div>`).join("");
    return `<div style="padding:20px 22px">${h.X(r.pick(["Untitled page", "Quick list", "Thoughts"]), "div", `font-size:13px;color:${t.dim};margin-bottom:8px`)}<div style="font-family:'${r.pick([...SANS, ...SERIF])}';font-size:18px;max-width:${r.int(290, 460)}px">${rows}</div>${h.X("+ Add a line", "div", `color:${t.accent};margin-top:14px`)}</div>`;
  },
  settings(h, t, r) {
    const cells = h.all.slice(1).map((i) => `<div style="width:46%;background:${t.card};border-radius:16px;padding:18px 14px;min-height:92px">${dot(20, t.accent)}${h.L(i, "div", "white-space:pre-wrap;margin-top:12px;font-size:15px")}</div>`).join("");
    return `<div style="padding:18px"><div style="border-bottom:2px solid ${t.accent};padding-bottom:10px;margin-bottom:16px">${h.L(0, "div", "font-size:22px")}</div><div style="display:flex;flex-wrap:wrap;gap:14px">${cells}</div>${h.X("Need help with this page?", "div", `color:${t.dim};font-size:13px;margin-top:20px`)}</div>`;
  },
  // The words down the second column of a striped table.
  sheet(h, t, r) {
    const rows = h.all.map((i) => `<tr style="background:${i % 2 ? `${t.accent}00` : `${t.dim}1c`}"><td style="width:44px;text-align:right;color:${t.dim}">${h.X(String(i + 2))}</td><td style="white-space:pre-line">${h.L(i)}</td><td style="width:70px;text-align:right">${r.chance(0.3) ? h.X(String(r.int(1, 40))) : ""}</td></tr>`).join("");
    return `<style>table{border-collapse:collapse;width:100%;font:16px 'Helvetica Neue'}td{padding:9px 12px}</style><div style="background:#1e6b46;color:#fff;padding:12px 16px">${h.X(r.pick(["Workbook  ▾", "Home   Insert   Data", "✓ Saved"]))}</div><table><tr style="border-bottom:2px solid #1e6b46"><td></td><td>${h.X(r.pick(["Name", "Item", "What"]), "b")}</td><td>${h.X("Qty", "b")}</td></tr>${rows}</table>`;
  },
  // A tall pass: the code first, the words in a narrow column under it, notches at the fold.
  ticket(h, t, r, d, qr) {
    const width = r.int(250, 310), notch = (side) => `<span style="position:absolute;top:-11px;${side}:-11px;width:22px;height:22px;border-radius:50%;background:${t.bg}"></span>`;
    return `<div style="padding:34px 0"><div style="width:${width}px;margin:auto;background:${t.card};box-shadow:0 0 0 1px ${t.dim}66;border-radius:14px"><div style="text-align:center;padding:16px">${h.X(r.pick(["SCAN HERE", "PASS", "ONE ENTRY"]), "div", `font-size:12px;letter-spacing:4px;color:${t.dim};margin-bottom:8px`)}<img src="${qr}" style="width:112px;background:#fff;padding:6px;image-rendering:pixelated"></div><div style="position:relative;border-top:2px dotted ${t.dim};padding:18px 20px">${notch("left")}${notch("right")}${run(h, t, r, 16)}</div></div>${h.X(r.pick(["Works without a signal", "Swipe for the next one", "Please have this open"]), "div", `text-align:center;font-size:12px;color:${t.dim};margin-top:14px`)}</div>`;
  },
};

/** Each line as its own block, the heading (or the first line) set apart. */
const lines = (h, top, rest) => h.all.map((i) => h.L(i, "div", `white-space:pre-line;${i === h.head() ? top : rest}`)).join("");

export const PAPERS = {
  // A plain frame, the name between two rules, everything centred on it.
  poster(h, r) {
    const [bg, fg] = r.pick([["#fdf6e3", "#2b2118"], ["#1d2b3a", "#f5efe0"], ["#f4d35e", "#1c1a10"], ["#e8eef2", "#16323f"], ["#5a1f3d", "#fff3ea"], ["#ffffff", "#20252b"]]);
    return { width: r.int(430, 600), html: `<div style="background:${bg};color:${fg};padding:18px"><div style="border:3px solid ${fg};padding:34px 26px;min-height:${r.int(460, 720)}px;text-align:center;font-family:'${r.pick(SERIF)}'">${dot(r.int(40, 90), fg)}<div style="margin-top:22px">${lines(h, `font-family:'${r.pick(DISPLAY)}';font-size:${r.int(32, 48)}px;line-height:1.1;border-top:2px solid ${fg};border-bottom:2px solid ${fg};padding:12px 0;margin-bottom:22px`, `font-size:${r.int(19, 24)}px;margin:10px 0`)}</div></div></div>` };
  },
  // A tag with a hole and a string.
  label(h, r) {
    return { width: r.int(280, 380), html: `<div style="background:#8d8478;padding:16px"><div style="background:${r.pick(["#f6efdd", "#ffffff", "#e6efe9", "#f3e4ea"])};color:#22201c;border-radius:34px 34px 4px 4px;padding:18px 24px 26px;font-family:'${r.pick([...MONO, "Seravek", "Optima"])}'"><div style="text-align:center;margin-bottom:12px"><span style="display:inline-block;width:20px;height:20px;border-radius:50%;background:#8d8478;border:3px solid #b9ad99"></span></div>${lines(h, `font-size:${r.int(20, 25)}px;font-weight:700;line-height:1.2;margin-bottom:10px`, `font-size:${r.int(15, 18)}px;margin-top:6px;overflow-wrap:anywhere`)}</div></div>` };
  },
  // A hanging board: a strip of colour above, the text below it.
  sign(h, r) {
    const hue = r.int(0, 359);
    return { width: r.int(440, 620), html: `<div style="background:#d8d3c8;padding:0 26px 30px"><div style="display:flex;justify-content:space-around">${'<span style="width:5px;height:34px;background:#55504a"></span>'.repeat(2)}</div><div style="border-radius:10px;overflow:hidden;box-shadow:0 5px 12px #0005"><div style="height:${r.int(22, 60)}px;background:hsl(${hue} 50% 32%)"></div><div style="background:#fbfaf6;color:#1d2126;padding:26px 28px;font-family:'${r.pick(["Avenir Next", "Trebuchet MS", "Gill Sans", "Rockwell", "PT Sans"])}'">${lines(h, `font-size:${r.int(28, 40)}px;font-weight:800;line-height:1.15;color:hsl(${hue} 55% 26%);margin-bottom:14px`, `font-size:${r.int(19, 25)}px;margin:9px 0`)}</div></div></div>` };
  },
  // The sender in a thin column of its own; the words in what is left.
  paper(h, r) {
    const side = `<div style="width:112px;flex:none;border-right:1px solid #999;padding-right:12px;font-size:12px;line-height:1.7">${h.X(invented(r), "b")}${[town(r), `Tel. 01632 960${r.int(100, 999)}`, r.pick(["Est. 1987", "Office copy", "Sheet 1"])].map((x) => h.X(x, "div")).join("")}</div>`;
    return { width: r.int(460, 640), html: `<div style="background:${r.pick(["#fcfcfa", "#f9f4ea", "#f0f3f1"])};color:#1e2024;padding:${r.int(28, 48)}px ${r.int(22, 36)}px;min-height:${r.int(400, 800)}px;display:flex;gap:20px;font-family:'${r.pick([...SERIF, ...SANS])}'">${side}<div style="flex:1;line-height:1.45">${run(h, { accent: "#444" }, r, r.pick([16, 17, 18]))}${r.chance(0.4) ? h.X(r.pick(["Folded twice, please flatten before copying.", "Our door is open on weekday mornings."]), "div", "font-size:11px;margin-top:34px;color:#555") : ""}</div></div>` };
  },
  // Names and amounts at either end of a dotted line.
  receipt(h, r) {
    const rows = h.all.map((i) => h.L(i, "div", `white-space:pre-wrap;padding:5px 0;${i === 0 ? "text-align:center;font-weight:700;font-size:19px;margin-bottom:8px" : "border-bottom:1px dashed #a5a29a"}`)).join("");
    return { width: r.int(290, 370), html: `<div style="background:#fffefa;color:#24262b;padding:24px 20px 40px;font:${r.pick([15, 16])}px '${r.pick(["Courier New", "Andale Mono", "Seravek", "Arial Narrow"])}'"><div style="text-align:center;letter-spacing:6px">${h.X("••••••")}</div>${rows}${h.X(`#${r.int(1000, 99999)}  ${r.pick(["CIAO", "TILL 3", "COPY"])}`, "div", "text-align:right;margin-top:14px;font-size:13px")}</div>` };
  },
  // A page of a bound book: a tab, a running head, the words, the drawing after them.
  manual(h, r) {
    const hue = r.int(0, 359);
    return { width: r.int(440, 600), html: `<div style="display:flex;background:#fdfdfb;color:#1a1c20;font:17px '${r.pick(SANS)}'"><div style="flex:1;padding:30px 28px">${h.X(`${invented(r)} ${r.int(2, 90)}`, "div", "font-size:12px;border-bottom:1px solid #888;padding-bottom:6px;margin-bottom:20px")}${run(h, { accent: "#333" }, r, 18)}<div style="width:55%;margin:24px auto 0">${drawing(r, 130)}</div></div><div style="width:26px;padding-top:80px"><div style="height:90px;background:hsl(${hue} 45% 45%)"></div></div></div>` };
  },
  // Squared paper torn from a ring book.
  hand(h, r) {
    const holes = Array.from({ length: 9 }, () => dot(13, "#7d7a74")).join(""), body = h.all.map((i) => jitter(h.L(i, "div", `white-space:pre-line;font-size:${r.int(22, 29)}px;margin:${r.int(5, 13)}px 0 0 ${r.int(0, 18)}px`), r)).join("");
    return { width: r.int(340, 480), html: `<div style="background-color:${r.pick(["#fbfbf4", "#f2f6fb", "#fdf3e7"])};background-image:linear-gradient(#5f7fa81f 1px,transparent 1px),linear-gradient(90deg,#5f7fa81f 1px,transparent 1px);background-size:20px 20px;color:${r.pick(["#1d2f6f", "#262626", "#37453a"])};min-height:${r.int(280, 520)}px"><div style="display:flex;justify-content:space-around;padding:10px 6px">${holes}</div><div style="padding:14px 28px 40px;font-family:'${r.pick(HAND)}'">${body}</div></div>` };
  },
  // Brown card with thick pen.
  whiteboard(h, r) {
    const body = h.all.map((i) => jitter(h.L(i, "div", `white-space:pre-line;font-size:${i === 0 ? r.int(34, 42) : r.int(25, 31)}px;margin:14px 0;${i === 0 ? "text-decoration:underline;" : ""}`), r)).join("");
    return { width: r.int(500, 720), html: `<div style="background:${r.pick(["#d9b98a", "#e9e4d8", "#cfd8c8"])};color:#1b1712;padding:34px 38px 60px;min-height:${r.int(330, 520)}px;border-bottom:10px solid #6e5a3f;font-family:'${r.pick(["Marker Felt", "Chalkboard SE", "Noteworthy"])}'">${body}</div>` };
  },
};
PAPERS.board = PAPERS.poster;
