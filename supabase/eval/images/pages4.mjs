// A fourth set of page layouts, for messages, tickets and letters only: what a booking and the notice about it come as. It shares none
// with render.mjs, pages.mjs or pages3.mjs, nor the words around the subject. Those words name no other business, day or price: whose
// notice it is, and of when, is for the subject alone to say.
import { HAND, MONO, SANS, SERIF, town } from "./render.mjs";

const w = (s) => s.split("|");
export const WORDS = {
  ADJ: w("Blithe|Bumbling|Cosy|Dozy|Earnest|Fizzy|Gleaming|Hearty|Itinerant|Jumbled|Kindly|Limber|Muddy|Nifty|Oblong|Prickly|Quaint|Rowdy|Spry|Toasted|Unlikely|Vast|Whiskered|Yawning"),
  NOUN: w("Abacus|Bucket|Crumpet|Dumpling|Egret|Funnel|Gosling|Hatbox|Ibis|Jamjar|Kestrel|Lobster|Mandolin|Noodle|Otterhound|Pippin|Quiver|Rhubarb|Scone|Trellis|Ukulele|Walnut|Xylophone|Zeppelin"),
  PLACE_A: w("Amber|Blen|Cran|Dod|Egre|Fram|Glen|Hun|Ing|Jes|Kel|Lang|Mars|Nor|Ot|Pock|Rams|Skel|Tad|Wen"), PLACE_B: w("aby|barrow|cot|ditch|end|fleet|gill|head|keld|land|mere|nal|pike|reach|scar|toft|wath|wray"),
  CHROME: w("Overview|My account|Sign out|Help centre|Inbox zero|Plans|Family|Payments|Passes|Wallet|Security|Language|Feedback|Look around|Today's picks|Older ones|Junk|Drafts|Labels|Snoozed|Your details|Get in touch|Home page|Shortcuts"),
  CLUTTER: w("You're up to date|Tap to reveal|Automatic updates are on|Try dark mode|Sync finished|Backup complete|Your storage is nearly full|New sign-in on this device|Two photos added to the shared album|Rain expected this afternoon|You walked further than usual|Update ready to install|Printer is out of paper|Low battery on your earphones|A new voice note|Someone liked your photo"),
  BANTER: ["have you fed the fish", "I can't find the good scissors", "the kettle's making that noise again", "who left the ladder out", "it's perishing out here", "I saw your cousin at the baths", "bring a brolly", "my knee knew it would rain", "that programme was rubbish", "did you ever finish the jigsaw", "I'm by the big tree", "the bus went without me"],
};
const TINTS = ["#f1ece2", "#e9f0ee", "#eee9f3", "#f5eae6", "#e8eef6"];
export const bars = (r, n, height, colour) => `<div style="display:flex;gap:2px;height:${height}px">${Array.from({ length: n }, () => `<span style="width:${r.pick([2, 2, 3, 5])}px;background:${r.chance(0.72) ? colour : "transparent"}"></span>`).join("")}</div>`;

/** The lines as paragraphs of one text. `big`: how much larger a heading is. */
export const text = (h, size, { gap = 9, big = 1.45, only = h.all, strong = "" } = {}) => only.map((i) => h.L(i, "div", `white-space:pre-line;overflow-wrap:break-word;margin:0 0 ${gap}px;${h.kind(i) === "h" ? `font-size:${Math.round(size * big)}px;line-height:1.18;font-weight:700;${strong}` : `font-size:${size}px`}`)).join("");

export const ROOM = { chat: 60, email: 60, web: 60, ticket: 40 };

export const SCREENS = {
  // One long grey text from a number nobody saved, or the message as a card among the phone's other notifications.
  chat(h, t, r) {
    const mine = h.all.filter((i) => h.kind(i) === "me"), theirs = h.all.filter((i) => h.kind(i) !== "me"), size = r.int(15, 18);
    if (!mine.length && r.chance(0.45)) {
      const hue = r.int(0, 359), other = () => `<div style="background:#ffffffd9;color:#3a3a40;border-radius:20px;padding:12px 16px;margin-top:10px;font-size:14px;display:flex;gap:10px"><span style="flex:none;width:22px;height:22px;border-radius:6px;background:hsl(${r.int(0, 359)} 50% 52%)"></span>${h.X(r.pick(WORDS.CLUTTER))}</div>`;
      return `<div style="min-height:900px;padding:26px 12px;background:radial-gradient(circle at 30% 10%,hsl(${hue} 45% 55%),hsl(${(hue + 50) % 360} 40% 26%))"><div style="max-width:520px;margin:auto">${r.chance(0.5) ? other() : ""}<div style="background:#fffffff2;color:#17171a;border-radius:20px;padding:14px 16px;margin-top:10px"><div style="display:flex;gap:9px;align-items:center;margin-bottom:10px"><span style="width:26px;height:26px;border-radius:7px;background:#35b558"></span>${h.X("TEXT MESSAGE", "span", "font-size:12px;letter-spacing:.6px;color:#66666c")}</div>${text(h, size, { gap: 6, big: 1.1 })}</div>${other()}${other()}</div></div>`;
    }
    const block = (is, own) => is.length ? `<div style="display:flex;justify-content:${own ? "flex-end" : "flex-start"};margin:12px 14px"><div style="max-width:${r.int(76, 88)}%;padding:13px 16px;border-radius:20px;background:${own ? t.accent : `${t.dim}2e`};color:${own ? t.onAccent : t.fg}">${text(h, size, { gap: 7, big: 1.1, only: is })}</div></div>` : "";
    return `<div style="text-align:center;padding:14px 12px;border-bottom:1px solid ${t.dim}33"><span style="display:inline-block;width:46px;height:46px;border-radius:50%;background:${t.dim}66"></span>${h.X(r.pick(["Not in your contacts", "Unknown sender", "Text messages"]), "div", `font-size:12px;color:${t.dim};margin-top:5px`)}</div>${r.chance(0.4) && mine.length ? block([], false) : ""}${block(theirs, false)}${block(mine, true)}${mine.length ? "" : h.X(r.pick(["The sender doesn't take replies", "Report as unwanted", "Add to contacts?"]), "div", `text-align:center;font-size:12px;color:${t.dim};margin-top:16px`)}`;
  },
  // A letterhead with everything centred under a coloured field, or bare fixed-width text with its buttons along the bottom.
  email(h, t, r) {
    if (r.chance(0.5)) return `<div style="background:${r.pick(TINTS)};color:#202126;min-height:900px;padding:22px 14px"><div style="max-width:${r.int(400, 560)}px;margin:auto;background:#fff;text-align:center"><div style="background:${t.accent};height:${r.int(58, 104)}px;clip-path:polygon(0 0,100% 0,100% 70%,50% 100%,0 70%)"></div><div style="padding:20px 26px 26px">${text(h, r.int(15, 17), { gap: 12, big: 1.6 })}</div><div style="border-top:1px solid #ddd;padding:14px;font-size:11px;color:#77777d">${["View in your browser", "Privacy", "Unsubscribe"].map((x) => h.X(x, "span", "margin:0 9px")).join("")}</div></div></div>`;
    return `<div style="padding:12px 16px;display:flex;justify-content:space-between;color:${t.accent};font-size:14px">${h.X(`← ${r.pick(["Every message", "Messages, 3 new", "Unread first"])}`)}${h.X(r.pick(["Aa", "↑ ↓"]))}</div><div style="padding:14px 18px 30px;font-family:'${r.pick(MONO)}';max-width:${r.int(430, 660)}px;line-height:1.5">${text(h, r.int(14, 15), { gap: 14, big: 1.15 })}</div><div style="display:flex;justify-content:space-around;border-top:1px solid ${t.dim}44;padding:14px;font-size:13px;color:${t.dim};max-width:660px">${["Bin", "File", "Reply all", "More…"].map((x) => h.X(x)).join("")}</div>`;
  },
  // An account page with every line in a row of its own, or a box over a page that has gone grey.
  web(h, t, r, d) {
    const phone = d.form === "phone";
    if (r.chance(0.5)) {
      const nav = r.some(WORDS.CHROME, phone ? 3 : 6).map((x, i) => h.X(x, "div", `padding:${phone ? "6px 12px" : "11px 16px"};border-radius:${phone ? 16 : 0}px;font-size:13px;${i ? `color:${t.dim}` : `background:${t.accent};color:${t.onAccent}`}`)).join(""), rows = h.all.map((i) => `<div style="padding:12px 16px;border-top:${i ? 1 : 0}px solid ${t.dim}33">${h.L(i, "div", `white-space:pre-line;${h.kind(i) === "h" ? "font-size:20px;font-weight:700" : "font-size:16px"}`)}</div>`).join("");
      return `<div style="${phone ? "" : "display:flex;"}padding:16px"><div style="${phone ? "display:flex;gap:8px;margin-bottom:14px" : "width:180px;margin-right:22px"}">${nav}</div><div style="flex:1;max-width:560px;border:1px solid ${t.dim}55;border-left:6px solid ${t.accent};background:${t.card}">${rows}</div></div>`;
    }
    const grey = Array.from({ length: 9 }, () => `<div style="height:${r.pick([14, 14, 70])}px;width:${r.int(40, 96)}%;background:${t.dim}44;margin:14px 0;border-radius:4px"></div>`).join("");
    return `<div style="position:relative;min-height:860px;padding:18px">${grey}<div style="position:absolute;inset:0;background:#0006"></div><div style="position:absolute;left:50%;top:${phone ? 46 : 60}px;transform:translateX(-50%);width:${phone ? "88%" : "440px"};background:${t.card};color:${t.fg};border-radius:${r.pick([4, 24])}px;padding:22px 24px">${text(h, 16, { gap: 10, big: 1.35, strong: `color:${t.accent};` })}<div style="display:flex;justify-content:flex-end;gap:20px;margin-top:16px;font-size:14px;color:${t.accent}">${h.X(r.pick(["Ask us something", "Print this"]))}${h.X(r.pick(["OK, got it", "Fine by me"]), "b")}</div></div></div>`;
  },
  // A long pass with a torn stub on its side, or one whose fields stand two by two.
  ticket(h, t, r, d) {
    const [first, ...rest] = h.all, ink = `hsl(${r.int(0, 359)} 50% 26%)`;
    if (r.chance(0.5)) return `<div style="padding:30px 12px"><div style="display:flex;max-width:600px;margin:auto;background:#fff;color:#1c1c20;border:1px solid ${ink}"><div style="flex:1;padding:20px 18px;min-width:0">${h.L(first, "div", `white-space:pre-line;font-size:22px;font-weight:800;line-height:1.15;color:${ink};margin-bottom:14px`)}${text(h, 16, { gap: 9, only: rest })}</div><div style="width:${d.form === "phone" ? 62 : 120}px;flex:none;border-left:3px dotted ${ink};background:${ink};display:flex;align-items:center;justify-content:center"><div style="transform:rotate(90deg);background:#fff;padding:8px">${bars(r, 34, 34, "#111")}</div></div></div>${h.X(r.pick(["Keep this side", "Turn your phone sideways to scan", "Brightness up, please"]), "div", `text-align:center;color:${t.dim};font-size:12px;margin-top:16px`)}</div>`;
    return `<div style="padding:22px 16px"><div style="max-width:400px;margin:auto;border-radius:12px;overflow:hidden;color:#fff;background:${ink}"><div style="height:44px;background:repeating-linear-gradient(135deg,#ffffff26 0 12px,transparent 12px 24px)"></div><div style="padding:18px 18px 8px">${h.L(first, "div", "white-space:pre-line;font-size:25px;font-weight:700;line-height:1.15")}</div><div style="display:flex;flex-wrap:wrap;padding:0 18px 14px">${rest.map((i) => h.L(i, "div", `white-space:pre-line;width:${h.all.length > 4 && rest.indexOf(i) < 4 ? 50 : 100}%;padding:9px 8px 9px 0;font-size:16px`)).join("")}</div><div style="background:#fff;display:flex;justify-content:center;padding:16px">${bars(r, 60, 62, "#111")}</div></div></div>`;
  },
};

export const PAPERS = {
  // A letter whose address stands at the right, with the marks where it was folded; or a small slip to be cut off.
  paper(h, r) {
    if (r.chance(0.55)) {
      const fold = `<div style="position:absolute;left:0;width:16px;border-top:1px solid #8b8b86`, font = r.pick([...SERIF, ...SANS]);
      return { width: r.int(500, 660), html: `<div style="position:relative;background:${r.pick(["#fdfdf9", "#f7f3ea", "#eef1ee"])};color:#1f2024;font-family:'${font}';padding:${r.int(40, 64)}px ${r.int(44, 70)}px;min-height:${r.int(560, 860)}px">${fold};top:33%"></div>${fold};top:66%"></div><div style="text-align:right;font-size:12px;line-height:1.6;margin-bottom:${r.int(26, 50)}px">${[`${r.int(2, 80)} ${r.pick(["Mill Rise", "Beacon Terrace", "Chapel Drove"])}`, town(r), r.pick(["By post", "By hand", "Second copy"])].map((x) => h.X(x, "div")).join("")}</div>${text(h, r.pick([16, 17, 18]), { gap: 13, big: 1.3 })}<div style="width:90px;border-bottom:2px solid #333;margin-top:34px"></div></div>` };
    }
    const cut = h.X("✂ – – – – – – – – – – – – – – –", "div", "white-space:nowrap;overflow:hidden;color:#77736a;font-size:14px");
    return { width: r.int(360, 470), html: `<div style="background:${r.pick(["#fff9d9", "#e6f2f7", "#fbe9e4", "#ffffff"])};color:#22221f;font-family:'${r.pick(["American Typewriter", "Rockwell", "PT Sans", "Seravek"])}';padding:14px 24px">${cut}<div style="border:1px solid #55534c;margin:14px 0;padding:18px 18px 10px">${text(h, r.pick([17, 18]), { gap: 10, big: 1.25 })}</div>${h.X(r.pick(["Office use only: ☐ ☐ ☐", "Tick when seen ☐"]), "div", `font:14px '${r.pick(HAND)}';margin-bottom:10px`)}${cut}</div>` };
  },
};
