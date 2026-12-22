// Drawn things and scenes with no words, as SVG. `names` are what a careful person might call it.
const n = (r, a, b) => Math.round(r.float(a, b));
const hsl = (r, s = [35, 80], l = [35, 70]) => `hsl(${n(r, 0, 359)} ${n(r, ...s)}% ${n(r, ...l)}%)`;
const rect = (x, y, w, h, f, rx = 0, extra = "") => `<rect x="${x}" y="${y}" width="${w}" height="${h}" rx="${rx}" fill="${f}" ${extra}/>`;
const circle = (x, y, rr, f, extra = "") => `<circle cx="${x}" cy="${y}" r="${rr}" fill="${f}" ${extra}/>`;
const ellipse = (x, y, a, b, f) => `<ellipse cx="${x}" cy="${y}" rx="${a}" ry="${b}" fill="${f}"/>`;
const path = (d, f, extra = "") => `<path d="${d}" fill="${f}" ${extra}/>`;
const line = (d, stroke, width) => `<path d="${d}" fill="none" stroke="${stroke}" stroke-width="${width}" stroke-linecap="round" stroke-linejoin="round"/>`;

// Each draws around (0,0) standing on y=100, about 200 wide.
export const OBJECTS = {
  mug: { names: "mug|cup", topic: "other", draw: (r, c) => rect(-55, -20, 110, 120, c, 14) + line("M55 5 q55 0 45 40 q-10 35 -45 25", c, 16) + ellipse(0, -18, 55, 12, "#4a2c1a") },
  teapot: { names: "teapot|pot|kettle", topic: "other", draw: (r, c) => ellipse(0, 40, 75, 60, c) + line("M70 20 q50 -10 60 -45", c, 18) + line("M-70 15 q-50 5 -30 50 q10 15 35 8", c, 14) + rect(-30, -35, 60, 16, c, 8) + circle(0, -43, 12, c) },
  chair: { names: "chair|seat", topic: "furniture", draw: (r, c) => rect(-60, 10, 120, 18, c, 5) + rect(-60, -110, 16, 125, c, 5) + rect(-60, -110, 110, 24, c, 8) + rect(-60, -60, 100, 14, c, 6) + rect(-55, 25, 14, 75, c) + rect(42, 25, 14, 75, c) },
  table: { names: "table|desk", topic: "furniture", draw: (r, c) => rect(-110, -5, 220, 20, c, 4) + rect(-95, 15, 14, 85, c) + rect(80, 15, 14, 85, c) },
  lamp: { names: "lamp|light", topic: "lighting", draw: (r, c) => path("M-55 -40 L55 -40 L35 -105 L-35 -105 Z", c) + rect(-5, -40, 10, 130, "#555") + ellipse(0, 94, 45, 9, "#555") },
  plant: { names: "plant|pot|leaves|houseplant", topic: "plant", draw: (r, c) => Array.from({ length: n(r, 6, 11) }, () => { const a = r.float(-1.2, 1.2), l = n(r, 70, 130); return path(`M0 30 Q${Math.sin(a) * l - 25} ${30 - l} ${Math.sin(a) * l * 1.2} ${30 - Math.cos(a) * l} Q${Math.sin(a) * l + 25} ${40 - l / 2} 0 30Z`, `hsl(${n(r, 90, 150)} 45% ${n(r, 25, 48)}%)`); }).join("") + path("M-45 30 L45 30 L32 100 L-32 100 Z", c) },
  bicycle: { names: "bicycle|bike|cycle", topic: "bike", draw: (r, c) => line("M-70 100 a38 38 0 1 1 0.1 0 M70 100 a38 38 0 1 1 0.1 0", "#222", 8) + line("M-70 62 L-20 62 L30 0 L-40 0 L-20 62 M-40 0 L-70 62 M30 0 L70 62 M30 0 L22 -25 L45 -28 M-40 0 L-45 -18 M-62 -18 L-30 -18", c, 9) },
  umbrella: { names: "umbrella|parasol", topic: "other", draw: (r, c) => path("M-100 -10 A100 95 0 0 1 100 -10 Q75 -35 50 -10 Q25 -35 0 -10 Q-25 -35 -50 -10 Q-75 -35 -100 -10Z", c) + line("M0 -20 L0 75 q0 25 -25 18", "#333", 9) },
  key: { names: "key", topic: "other", draw: (r, c) => line("M-60 20 a32 32 0 1 1 0.1 0 M-28 20 L90 20 L90 50 M65 20 L65 42", c, 15) },
  shoe: { names: "shoe|boot|footwear|sneaker", topic: "clothing", draw: (r, c) => path("M-90 100 L-90 20 Q-60 0 -30 25 L40 55 Q100 62 100 100 Z", c) + rect(-95, 92, 200, 14, "#eee", 7) + line("M-38 32 l22 -10 M-20 40 l22 -10 M-2 48 l22 -10", "#fff", 5) },
  fish: { names: "fish", topic: "pet", draw: (r, c) => ellipse(-10, 30, 75, 45, c) + path("M55 30 L110 -10 L105 75 Z", c) + circle(-52, 18, 9, "#fff") + circle(-54, 18, 4, "#111") },
  cat: { names: "cat|kitten", topic: "pet", draw: (r, c) => ellipse(0, 55, 55, 48, c) + circle(0, -15, 42, c) + path("M-38 -35 L-42 -85 L-8 -55Z M38 -35 L42 -85 L8 -55Z", c) + circle(-15, -20, 6, "#111") + circle(15, -20, 6, "#111") + line("M50 75 q55 10 45 -45", c, 14) + line("M-8 0 l-45 -4 M-8 6 l-45 10 M8 0 l45 -4 M8 6 l45 10", "#333", 2) },
  house: { names: "house|home|cottage|building", topic: "property", draw: (r, c) => rect(-80, -10, 160, 110, c) + path("M-100 -5 L0 -95 L100 -5 Z", "#8a3b2a") + rect(-18, 45, 36, 55, "#5a3d25") + rect(-65, 15, 32, 30, "#bfe3f5") + rect(33, 15, 32, 30, "#bfe3f5") + rect(40, -80, 20, 40, "#8a3b2a") },
  boat: { names: "boat|yacht|sailing|ship", topic: "other", draw: (r, c) => path("M-100 50 L100 50 L65 95 L-65 95 Z", c) + rect(-4, -100, 8, 150, "#444") + path("M6 -95 L80 35 L6 35 Z", "#fafafa") + path("M-6 -70 L-60 35 L-6 35 Z", hsl(r)) },
  guitar: { names: "guitar|instrument", topic: "gig", draw: (r, c) => circle(0, 55, 48, c) + circle(0, 0, 33, c) + circle(0, 40, 17, "#2b1d12") + rect(-8, -110, 16, 110, "#6b4a2b") + rect(-14, -132, 28, 28, "#2b1d12", 5) },
  books: { names: "book|books", topic: "book", draw: (r) => Array.from({ length: n(r, 4, 8) }, (_, i) => rect(-90 + n(r, -15, 15), 75 - i * 27, n(r, 140, 185), 25, hsl(r), 3)).join("") },
  cake: { names: "cake|dessert", topic: "party", draw: (r, c) => rect(-80, 20, 160, 80, c, 10) + path("M-80 30 q20 30 40 0 q20 30 40 0 q20 30 40 0 q20 30 40 0 L80 20 L-80 20Z", "#fff6e8") + [-40, 0, 40].map((x) => rect(x - 4, -25, 8, 45, hsl(r)) + ellipse(x, -34, 6, 11, "#ffb020")).join("") },
  apple: { names: "apple|fruit", topic: "groceries", draw: (r) => path("M0 -10 C70 -55 100 40 45 90 Q20 112 0 92 Q-20 112 -45 90 C-100 40 -70 -55 0 -10Z", `hsl(${r.pick([0, 8, 95, 45])} 70% 45%)`) + line("M0 -10 q0 -35 15 -48", "#5a3d25", 7) + ellipse(30, -40, 22, 10, "#3f8f3f") },
  bulb: { names: "light bulb|bulb|lamp", topic: "lighting", draw: () => circle(0, -20, 62, "#ffe680") + path("M-32 30 L32 30 L26 62 L-26 62Z", "#ffe680") + rect(-28, 62, 56, 38, "#9a9a9a", 6) + line("M-18 30 L-8 -15 L8 10 L18 30", "#c28a00", 4) },
  hammer: { names: "hammer|tool", topic: "diy", draw: (r, c) => rect(-12, -40, 24, 140, "#a9743f", 8) + path("M-70 -90 L55 -90 Q95 -80 100 -45 Q70 -65 45 -55 L-70 -55Z", c) },
  wateringcan: { names: "watering can|can", topic: "garden", draw: (r, c) => rect(-55, 0, 110, 100, c, 14) + line("M55 60 L120 -5", c, 18) + ellipse(125, -10, 10, 20, c) + line("M-55 20 q-55 10 0 65", c, 12) + line("M-30 0 q30 -55 60 0", c, 12) },
  sofa: { names: "sofa|couch|settee", topic: "furniture", draw: (r, c) => rect(-120, -30, 240, 80, c, 24) + rect(-135, 10, 45, 75, c, 18) + rect(90, 10, 45, 75, c, 18) + rect(-95, 30, 190, 50, c, 12, 'stroke="#0003" stroke-width="3"') + rect(-115, 84, 12, 16, "#333") + rect(103, 84, 12, 16, "#333") },
  clock: { names: "clock|watch", topic: "other", draw: (r, c) => circle(0, 0, 95, c) + circle(0, 0, 80, "#fafafa") + line(`M0 0 L0 -58 M0 0 L${n(r, -45, 45)} ${n(r, 5, 40)}`, "#222", 8) + Array.from({ length: 12 }, (_, i) => circle(Math.sin((i * Math.PI) / 6) * 68, -Math.cos((i * Math.PI) / 6) * 68, 3.5, "#222")).join("") },
  backpack: { names: "backpack|rucksack|bag", topic: "packing", draw: (r, c) => rect(-68, -70, 136, 170, c, 45) + rect(-45, 20, 90, 60, c, 15, 'stroke="#0005" stroke-width="4"') + line("M-28 -68 q28 -45 56 0", "#333", 10) },
  yarn: { names: "yarn|wool|ball", topic: "craft", draw: (r, c) => circle(0, 30, 70, c) + Array.from({ length: 9 }, () => line(`M${n(r, -60, -30)} ${n(r, -5, 70)} Q0 ${n(r, -50, 110)} ${n(r, 30, 60)} ${n(r, -5, 70)}`, "#fff6", 4)).join("") + line("M60 70 q50 20 60 30", c, 5) },
  car: { names: "car|vehicle", topic: "car", draw: (r, c) => path("M-120 75 L-120 35 L-75 25 L-40 -15 L55 -15 L90 25 L120 35 L120 75Z", c) + path("M-55 22 L-32 -5 L5 -5 L5 22Z M17 22 L17 -5 L48 -5 L72 22Z", "#cfeaff") + circle(-65, 78, 25, "#222") + circle(65, 78, 25, "#222") },
  balloon: { names: "balloon", topic: "party", draw: (r) => [-55, 0, 55].map((x) => { const y = n(r, -70, -30), c = hsl(r); return ellipse(x, y, 34, 42, c) + line(`M${x} ${y + 42} Q${x + 15} 40 0 98`, "#777", 2); }).join("") },
  tree: { names: "tree", topic: "garden", draw: (r) => rect(-14, 10, 28, 90, "#6b4a2b") + Array.from({ length: n(r, 5, 9) }, () => circle(n(r, -55, 55), n(r, -75, 5), n(r, 30, 52), `hsl(${n(r, 80, 140)} 45% ${n(r, 25, 45)}%)`)).join("") },
};

/** The same things in quite different pictures: a room, outdoors, a plain product shot, a pen sketch, a shelf, a cloth seen
 *  from above, and a flat poster shape. */
export const STYLES = ["room", "outdoors", "studio", "sketch", "shelf", "cloth", "sticker"];

export function scene(r, keys) {
  const w = r.pick([800, 1000, 900, 1200]), h = r.pick([800, 1000, 1200, 700]), style = r.pick(STYLES);
  let s = "", horizon = h * r.float(0.55, 0.78), shadow = true;
  if (style === "room") {
    s += rect(0, 0, w, h, hsl(r, [8, 45], [70, 93])) + rect(0, horizon, w, h - horizon, hsl(r, [15, 45], [30, 65]));
    if (r.chance(0.6)) s += rect(n(r, 40, w * 0.7), n(r, 40, 160), n(r, 120, 260), n(r, 100, 220), hsl(r, [30, 60], [70, 85]), 4, 'stroke="#fff" stroke-width="12"');
  } else if (style === "outdoors") {
    s += rect(0, 0, w, h, `hsl(${n(r, 195, 220)} 65% ${n(r, 70, 88)}%)`) + circle(n(r, 80, w - 80), n(r, 70, 200), n(r, 30, 65), "#ffd94a");
    s += Array.from({ length: n(r, 2, 5) }, () => { const x = n(r, 0, w), y = n(r, 60, 240); return ellipse(x, y, n(r, 60, 120), n(r, 22, 40), "#fff") + ellipse(x + 40, y - 18, n(r, 35, 70), n(r, 20, 34), "#fff"); }).join("");
    s += path(`M0 ${horizon} Q${w * 0.3} ${horizon - n(r, 60, 220)} ${w * 0.6} ${horizon} T${w} ${horizon - n(r, 0, 90)} L${w} ${h} L0 ${h}Z`, `hsl(${n(r, 75, 130)} 40% ${n(r, 35, 55)}%)`) + rect(0, horizon + 40, w, h, `hsl(${n(r, 70, 120)} 35% ${n(r, 28, 45)}%)`);
  } else if (style === "studio") s += rect(0, 0, w, h, r.pick(["#ffffff", "#f4f4f4", "#ececec", "#222428"]));
  else if (style === "sketch") { s += rect(0, 0, w, h, r.pick(["#fbfaf4", "#f2ecd9", "#fff"])); shadow = false; }
  else if (style === "shelf") {
    s += rect(0, 0, w, h, hsl(r, [5, 30], [75, 92]));
    for (let y = horizon - h * 0.42; y < h; y += h * 0.42) s += rect(0, y + 100, w, 26, "#8b6a48") + rect(0, y + 126, w, 10, "#0003");
    horizon -= 20;
  } else if (style === "cloth") {
    const a = hsl(r, [30, 60], [55, 75]), step = n(r, 50, 110);
    s += rect(0, 0, w, h, hsl(r, [20, 40], [80, 92]));
    for (let x = 0; x < w; x += step * 2) s += rect(x, 0, step, h, a, 0, 'opacity="0.35"');
    for (let y = 0; y < h; y += step * 2) s += rect(0, y, w, step, a, 0, 'opacity="0.35"');
  } else s += rect(0, 0, w, h, hsl(r, [55, 85], [45, 70])) + circle(w / 2, h / 2, Math.min(w, h) * 0.4, "#fff");
  const standing = ["room", "outdoors", "studio", "sketch", "shelf"].includes(style);
  keys.forEach((key, i) => {
    const scale = (Math.min(w, h) / 420) * r.float(style === "shelf" ? 0.6 : 0.65, style === "studio" ? 1.45 : 1.15) / (keys.length > 1 ? 1.5 : 1);
    const x = keys.length > 1 ? (w * (i + 0.6)) / (keys.length + 0.2) : w * r.float(0.3, 0.7);
    const y = standing ? horizon + (style === "shelf" ? 0 : r.float(10, 60)) - 100 * scale : h * r.float(0.45, 0.55);
    const tilt = style === "cloth" ? n(r, -60, 60) : 0;
    let art = OBJECTS[key].draw(r, hsl(r));
    if (style === "sketch") art = art.replace(/fill="(?!none)[^"]*"/g, 'fill="none" stroke="#2a2a2a" stroke-width="3"').replace(/stroke="(?!#2a2a2a)[^"]*"/g, 'stroke="#2a2a2a"');
    s += `<g transform="translate(${x} ${y}) rotate(${tilt}) scale(${r.chance(0.5) ? -scale : scale} ${scale})">${shadow && standing ? ellipse(0, 102, 100, 10, "#0002") : ""}${art}</g>`;
  });
  return { svg: `<svg xmlns="http://www.w3.org/2000/svg" width="${w}" height="${h}" viewBox="0 0 ${w} ${h}">${s}</svg>`, w, h, style };
}
