/** Text going to and coming from the model stage (design §5; AI trips plan B4). Trip text is untrusted: before it is
 *  sent it is stripped of control and invisible characters, every personal value the shared detector finds (names,
 *  addresses, contact details, references, ids, health phrases: `_shared/pii`) and every link and long number are
 *  blanked out, and it is cut short. Nothing is restored: the reply proposes new places and never needs a value from
 *  the trip, so no map is kept (docs/gdpr/PII_LAYER.md). Model text is untrusted too: it must be plain text, so a value
 *  holding a link, an e-mail address, a phone or card number, an id or markup is refused (its activity dropped), and
 *  what is kept is cleaned and cut. */

import { cleanText, cutCodePoints } from "../_shared/notice-text.ts";
import { blank } from "../_shared/pii/tokenise.ts";

// Default-ignorable code points cleanText keeps (a payload can ride on them), as parse-receipt's booking validation.
// VS16 (U+FE0F) stays: emoji need it.
const HIDDEN = /[͏឴឵᠋-᠍᠏︀-︎\u{1BCA0}-\u{1BCA3}\u{1D173}-\u{1D17A}\u{E0100}-\u{E01EF}]/gu;

// What never belongs in trip text sent to a provider or in a model's display text. Each is global, for blanking out.
const EMAIL = /[^\s@<>()[\]{}"',;:]+@[^\s@<>()[\]{}"',;:]+\.[^\s@<>()[\]{}"',;:]{2,}/gu;
// A scheme URL, a www. host, a script-like scheme, a host with a path, or a bare host on a common top-level domain.
const LINK = new RegExp(String.raw`\b[a-z][a-z0-9+.-]*:\/\/\S*|\bwww\.\S*|\b(?:javascript|vbscript|data|tel|sms|mailto|file):\S*`
  + String.raw`|\b[a-z0-9-]+(?:\.[a-z0-9-]+)+\/\S*`
  + String.raw`|\b[a-z0-9-]{2,}(?:\.[a-z0-9-]+)*\.(?:com|net|org|info|biz|io|co|app|dev|xyz|link|site|online|top|ly|me|gl|gg|to|tk|ru|cn|uk|eu|it|fr|de|es)\b`,
  "giu");
// An international number, or ten or more digits in groups joined by one space, dot or dash (phones, cards, accounts).
const PHONE = /\+\d[\d ().\-‐-―]{6,}\d/gu;
const DIGITS = /\d(?: ?[.\-‐-―]? ?\d)*/gu;
// An id: a UUID, hyphenated or not.
const ID = /\b[0-9a-f]{8}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{12}\b/giu;
// Markup: an HTML tag or comment, an HTML entity, or a Markdown link or image.
const MARKUP = /<\s*[a-z!/?][^>]*>|&(?:[a-z][a-z0-9]*|#\d+|#x[0-9a-f]+);|\]\(/iu;

const BLANK = "…";

// A person's needs or circumstances: accessibility, children, diet, health. A draft's reason is read by every member of
// the trip, viewers included, so it must never carry them, whoever they were meant for (F1 review L3; design §4: shared
// output need not disclose why a sensitive preference was selected).
const PERSONAL = new RegExp(String.raw`\b(?:step[\s-]*free|wheel[\s-]*chairs?|accessib(?:le|ility)|mobility|disab(?:led|ility|ilities)`
  + String.raw`|impair(?:ed|ments?)|kids?|child(?:ren)?|toddlers?|bab(?:y|ies)|infants?|prams?|pushchairs?|strollers?|buggy|buggies`
  + String.raw`|families|family[\s-]*friendly|vegetarians?|vegans?|gluten|coeliacs?|celiacs?|lactose|halal|kosher|allerg(?:y|ies|ic|ens?)`
  + String.raw`|diet(?:s|ary)?|pregnan(?:t|cy)|elderly|seniors?|your\s+needs|your\s+preferences)\b`, "iu");

/** [text] with every e-mail address, link, phone or card number and id replaced by an ellipsis. */
function blankOut(text: string): string {
  // Ids go first. Run later, the digit rule ate a run of ten or more digits inside an id, and what was left of it no
  // longer matched ID and went out.
  return text.replace(ID, BLANK).replace(EMAIL, BLANK).replace(LINK, BLANK).replace(PHONE, BLANK)
    .replace(DIGITS, run => run.replace(/\D/g, "").length >= 10 ? BLANK : run);
}

/** Cleaned: NFC, hidden and control characters removed (bidi overrides, zero-width characters, line breaks as spaces),
 *  whitespace collapsed, trimmed. */
function clean(raw: string): string {
  return cleanText(raw.normalize("NFC").replace(HIDDEN, ""));
}

/** Trip text for the model: cleaned, personal values (the shared detector), contact details, links and ids blanked
 *  out, at most [max] code points (cut at a grapheme boundary). Never empty-handed: a value that isn't a string is "". */
export function outgoing(raw: unknown, max: number): string {
  if (typeof raw !== "string") return "";
  // Bounded before any pattern runs (a 1000-scalar plan name at most), so no pattern sees long input. The shared
  // detector runs first, on the whole value (it knows a name by its context); the older rules then catch what it
  // leaves (a bare host, a long number).
  const text = blankOut(blank(clean(cutCodePoints(raw, max * 2 + 64)), {}, BLANK));
  return cutCodePoints(text, max).trim();
}

/** [raw] cleaned (as `plain`), its links blanked out and cut to at most [max] code points: the inbox classifier's
 *  excerpt, whose personal values are already placeholders. */
export function withoutLinks(raw: string, max: number): string {
  return cutCodePoints(clean(cutCodePoints(raw, max * 2 + 64)).replace(LINK, BLANK), max).trim();
}

// Links that carry no host worth reading: script-like and contact schemes (an address or number in one is already a placeholder).
const OPAQUE_LINK = /\b(?:javascript|vbscript|data|tel|sms|mailto|file):\S*/giu;

/** [raw] cleaned (as `plain`) and cut to at most [max] code points, for text whose personal values are already
 *  placeholders: a link keeps its scheme, host and path (the query and fragment are `⟦QUERY_n⟧` by then), so a merchant's
 *  domain stays readable, as on the extract path. Only script-like and contact schemes are blanked. */
export function withHosts(raw: string, max: number): string {
  return cutCodePoints(clean(cutCodePoints(raw, max * 2 + 64)).replace(OPAQUE_LINK, BLANK), max).trim();
}

/** Whether model text holds anything that isn't plain display text: a link, an e-mail address, a phone or card
 *  number, an id, or markup. Folded with NFKC first, so fullwidth or compatibility forms can't hide one. */
export function unsafe(text: string): boolean {
  const folded = text.normalize("NFKC").replace(HIDDEN, "").replace(/️/g, "");
  return MARKUP.test(folded) || blankOut(folded) !== folded;
}

/** Model text for display: cleaned and cut to at most [max] code points; null when it isn't a string, is shorter than
 *  [min] after cleaning, or isn't plain text (checked up to 64 code points past the cut, so a cut can't split a link
 *  into something that passes). */
export function incoming(raw: unknown, min: number, max: number): string | null {
  if (typeof raw !== "string") return null;
  const full = clean(cutCodePoints(raw, max * 2 + 64));
  if (unsafe(cutCodePoints(full, max + 64))) return null;
  const text = cutCodePoints(full, max).trim();
  return Array.from(text).length >= min ? text : null;
}

/** Apple's text (a place's name or address) as plain data: cleaned as above (no control, bidi or zero-width
 *  characters; whitespace collapsed) and cut to at most [max] code points; null when nothing is left or it isn't a
 *  string. Nothing is blanked out or refused: it is stored and shown as plain text, and never sent to the model. */
export function plain(raw: unknown, max: number): string | null {
  if (typeof raw !== "string") return null;
  const text = cutCodePoints(clean(cutCodePoints(raw, max * 2 + 64)), max).trim();
  return text === "" ? null : text;
}

/** Whether [text] (model text, already cleaned) mentions a person's needs or circumstances: accessibility, children,
 *  diet or health. Folded with NFKC first, as `unsafe`. */
export function personal(text: string): boolean {
  return PERSONAL.test(text.normalize("NFKC").replace(HIDDEN, ""));
}
