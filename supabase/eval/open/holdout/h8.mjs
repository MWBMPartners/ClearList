// More captures where naming anything would be making it up.
import { K } from "../format.mjs";

export default [
  K("h303", "p en GB", "SIDE B ▸", { u: true, not: ["cassette", "record"] }),
  K("h304", "n es ES", "lo de ayer", { u: true }),
  K("h305", "p en GB", "Qx  7\n    Qx\n 7", { u: true, acc: "h-ozan", list: "-" }),
  K("h306", "s en GB", "Attachment (1)\nimage001.dat", { u: true }),
  K("h307", "p en GB", "NO. 6 ONLY", { u: true, not: ["parking", "bus"], no: ["remind"] }),
  K("h308", "p pt PT", "atr\n  ás", { u: true, acc: "h-mateus", list: "-" }),
  K("h309", "p en GB", "", { u: true, img: ["fabric"], acc: "h-ingrid", list: "-", not: ["yarn", "jumper"] }),
  K("h310", "v en GB", "no, hang on, forget it", { u: true, no: ["remind", "delete"] }),
];
