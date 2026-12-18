// A simulated device for image redaction (docs/gdpr/IMAGE_REDACTION.md). Not a test file itself.
//
// A test can't render or read pixels, so a "photo" here is its printed lines as text, and "painting" a plan replaces
// each span's characters with what the device draws there: the label for a `draw: "label"` run, a run of █ for a
// `draw: "fill"` run. The fake JPEG carries those painted lines (a JPEG start marker, then UTF-8), so the server takes
// it as a JPEG and a stubbed model can "look at" the photo it was sent. What this proves: the plan covers every value
// the detector finds, its UTF-16 ranges land on the right characters of the right lines, and a label "drawn on the
// photo" comes back through the scan's restore. What it can't: the device's box geometry, OCR misses, and rendering.

const MARK = [0xff, 0xd8, 0xff, 0xfe]; // SOI, then a COM marker: base64 "/9j/"

/** [lines] with every span of [spans] painted as the device would. */
export function paint(lines, spans) {
  const out = [...lines];
  // Right to left within a line, so earlier ranges keep their indices.
  const ordered = [...spans].sort((a, b) => a.line - b.line || b.start - a.start);
  for (const s of ordered) {
    const line = out[s.line];
    const ink = s.draw === "label" ? s.label : "█".repeat(s.end - s.start);
    out[s.line] = line.slice(0, s.start) + ink + line.slice(s.end);
  }
  return out;
}

/** A base64 "JPEG" whose pixels are [text]. */
export function fakeJpeg(text) {
  return Buffer.concat([Buffer.from(MARK), Buffer.from(text, "utf8")]).toString("base64");
}

/** The pixels of a fake JPEG (its painted text), or null for anything else. */
export function pixelsOf(base64) {
  const bytes = Buffer.from(base64, "base64");
  if (bytes.length < MARK.length || MARK.some((b, i) => bytes[i] !== b)) return null;
  return bytes.subarray(MARK.length).toString("utf8");
}

/** The image block's data in a Messages request body, or null. */
export const imageOf = body => body?.messages?.[0]?.content?.find?.(b => b?.type === "image")?.source?.data ?? null;

/** What a recorded request looks like with its image replaced by the stub that stands for the device's painted photo. */
export const REDACTED_IMAGE = "‹redacted image›";
export function stubImage(body) {
  const copy = structuredClone(body);
  for (const block of copy.messages?.[0]?.content ?? []) if (block?.type === "image") block.source.data = REDACTED_IMAGE;
  return copy;
}

/**
 * The device's steps for one photo of [lines] through [h] (a receipt harness): plan, paint, encode. Returns the plan,
 * the painted lines and the scan body to send (`extra` adds the mode's own fields).
 */
export async function redactedScan(h, lines, extra = {}) {
  const res = await h.handler(h.request({ mode: "redact-plan", version: 1, lines }));
  if (res.status !== 200) throw new Error(`plan answered ${res.status}`);
  const plan = await res.json();
  const painted = paint(lines, plan.spans);
  const body = { ...extra, imageBase64: fakeJpeg(painted.join("\n")), ocrText: lines.join("\n"), redaction: { version: 1, digest: plan.digest } };
  return { plan, painted, body };
}
