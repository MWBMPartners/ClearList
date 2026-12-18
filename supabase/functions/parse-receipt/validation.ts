import { BodyError, readJson } from "../_shared/http.ts";
import { validateBookingBody, type BookingBody } from "./booking-validation.ts";
import { base64Of, epochDay, isObject, modelJson } from "../_shared/json.ts";

/** The redaction a device applied to the photo it sends (docs/gdpr/IMAGE_REDACTION.md): the plan's version and digest. */
export interface Redaction { version: typeof REDACTION_VERSION; digest: string }
export interface GroceryBody { mode?: undefined; imageBase64?: string; ocrText?: string; redaction?: Redaction }
export interface BillBody { mode: "bill"; imageBase64?: string; ocrText?: string; currencyHint?: string; redaction?: Redaction }
/** `mode: "redact-plan"`: the device's OCR lines, for the spans to paint over before a photo is sent. */
export interface PlanBody { mode: "redact-plan"; version: typeof REDACTION_VERSION; lines: string[] }
export type RequestBody = GroceryBody | BillBody | BookingBody | PlanBody;
export interface ReceiptItem {
  name: string; normalizedName: string; quantity: number;
  unitPrice: number; totalPrice: number; confidence: number;
}
export interface ParsedReceipt {
  storeName: string; date: string | null; paymentMethod: string | null;
  subtotal: number | null; tax: number | null; total: number | null;
  items: ReceiptItem[];
}

export class RequestValidationError extends Error {
  status: number;
  constructor(status: number, message: string) { super(message); this.status = status; }
}

const MAX_IMAGE_CHARS = 6_900_000;
export const MAX_OCR_CHARS = 20_000;
/** The redaction protocol's version: the plan's shape and the drawing rules of docs/gdpr/IMAGE_REDACTION.md. */
export const REDACTION_VERSION = 1;
export const MAX_PLAN_LINES = 1_000;
// Includes JSON overhead and worst-case escaped OCR. The stream is the
// authority: callers cannot bypass this limit by omitting Content-Length.
export const MAX_BODY_BYTES = MAX_IMAGE_CHARS + MAX_OCR_CHARS * 6 + 1_024;

export async function readRequestBody(req: Request): Promise<RequestBody> {
  const declared = req.headers.get("content-length");
  if (declared && Number(declared) > MAX_BODY_BYTES) {
    throw new RequestValidationError(413, "Receipt request is too large.");
  }
  let body: unknown;
  try { body = await readJson(req, MAX_BODY_BYTES); }
  catch (error) {
    if (!(error instanceof BodyError)) throw error;
    throw error.tooLarge ? new RequestValidationError(413, "Receipt request is too large.") : new RequestValidationError(400, "Invalid JSON body");
  }
  return validateRequestBody(body);
}

export function validateRequestBody(body: unknown): RequestBody {
  if (!isObject(body)) throw new RequestValidationError(400, "Expected a JSON object");
  // Absent means grocery. Anything but "bill", "booking" or "redact-plan" (null included) is refused before any reservation.
  const billMode = Object.hasOwn(body, "mode");
  if (billMode && body.mode !== "bill" && body.mode !== "booking" && body.mode !== "redact-plan") {
    throw new RequestValidationError(422, "Unsupported mode");
  }
  if (body.mode === "booking") return validateBookingBody(body);
  if (body.mode === "redact-plan") return validatePlanBody(body);
  for (const key of ["imageBase64", "ocrText"]) {
    if (body[key] !== undefined && typeof body[key] !== "string") {
      throw new RequestValidationError(422, `${key} must be a string`);
    }
  }
  const image = body.imageBase64 as string | undefined;
  const text = body.ocrText as string | undefined;
  if (image && image.length > MAX_IMAGE_CHARS) throw new RequestValidationError(413, "Receipt photo is too large.");
  if (text && text.length > MAX_OCR_CHARS) throw new RequestValidationError(413, "Receipt text is too long.");
  const imageBase64 = image?.trim() || undefined;
  const ocrText = text?.trim() || undefined;
  if (!imageBase64 && !ocrText) throw new RequestValidationError(422, "Missing required field: imageBase64 or ocrText");
  if (imageBase64 && !base64Of(imageBase64, "/9j/")) {
    throw new RequestValidationError(422, "Receipt photo must be a base64-encoded JPEG.");
  }
  const redaction = readRedaction(body.redaction, imageBase64, ocrText);
  const redacted = redaction ? { redaction } : {};
  if (!billMode) return { imageBase64, ocrText, ...redacted };
  const hint = typeof body.currencyHint === "string" && /^[A-Z]{3}$/.test(body.currencyHint) ? body.currencyHint : undefined;
  return { mode: "bill", imageBase64, ocrText, ...(hint ? { currencyHint: hint } : {}), ...redacted };
}

/** A scan's `redaction` (absent for every request before it, which go on as they were). It describes the photo, and
 *  the server rebuilds the photo's placeholders from the OCR text, so it needs both. */
export function readRedaction(value: unknown, image: string | undefined, text: string | undefined): Redaction | undefined {
  if (value === undefined) return undefined;
  if (!isObject(value) || typeof value.digest !== "string" || !/^[0-9a-f]{32}$/.test(value.digest)) {
    throw new RequestValidationError(422, "Invalid redaction");
  }
  if (value.version !== REDACTION_VERSION) throw new RequestValidationError(422, "Unsupported redaction version");
  if (!image || !text) throw new RequestValidationError(422, "A redaction needs imageBase64 and ocrText.");
  return { version: REDACTION_VERSION, digest: value.digest };
}

const PLAN_LINES = "lines must be a non-empty array of strings";

/** `mode: "redact-plan"`: the device's OCR lines in reading order. Joined with line feeds they are the scan's
 *  `ocrText`, so they share its cap. Nothing here is logged. */
export function validatePlanBody(body: Record<string, unknown>): PlanBody {
  if (body.version !== REDACTION_VERSION) throw new RequestValidationError(422, "Unsupported redaction version");
  const lines = body.lines;
  if (!Array.isArray(lines) || lines.length === 0) throw new RequestValidationError(422, PLAN_LINES);
  if (lines.length > MAX_PLAN_LINES) throw new RequestValidationError(413, "Too many lines.");
  let length = -1;
  for (const line of lines) {
    if (typeof line !== "string") throw new RequestValidationError(422, PLAN_LINES);
    if (/[\n\r]/.test(line)) throw new RequestValidationError(422, "A line can't hold a line break.");
    length += line.length + 1;
  }
  if (length > MAX_OCR_CHARS) throw new RequestValidationError(413, "Receipt text is too long.");
  if (!(lines as string[]).some(line => line.trim() !== "")) throw new RequestValidationError(422, PLAN_LINES);
  return { mode: "redact-plan", version: REDACTION_VERSION, lines: lines as string[] };
}

function stringField(value: unknown, name: string, max: number): string {
  if (typeof value !== "string" || !value.trim() || value.length > max) throw new Error(`Invalid ${name}`);
  return value.trim();
}

function money(value: unknown): number {
  if (typeof value !== "number" || !Number.isFinite(value) || Math.abs(value) > 9_999_999) throw new Error("Invalid receipt amount");
  return value;
}

export function parseReceiptJson(raw: string): ParsedReceipt {
  const dict = modelJson(raw, 100_000, "Invalid receipt response");
  if (!isObject(dict) || !Array.isArray(dict.items) || dict.items.length < 1 || dict.items.length > 300) throw new Error("Invalid receipt items");
  const items: ReceiptItem[] = dict.items.map((item: unknown) => {
    if (!isObject(item)) throw new Error("Invalid receipt item");
    const name = stringField(item.name, "item name", 500);
    const quantity = item.quantity ?? 1;
    if (typeof quantity !== "number" || !Number.isInteger(quantity) || quantity < 1 || quantity > 10_000) throw new Error("Invalid receipt quantity");
    const totalPrice = money(item.totalPrice);
    const unitPrice = money(item.unitPrice ?? totalPrice / quantity);
    const confidence = item.confidence ?? 0.5;
    if (typeof confidence !== "number" || !Number.isFinite(confidence) || confidence < 0 || confidence > 1) throw new Error("Invalid receipt confidence");
    // A blank generic name falls back to the printed one; the app re-keys both on-device.
    const generic = typeof item.normalizedName === "string" && !item.normalizedName.trim() ? name : item.normalizedName ?? name;
    return {
      name, normalizedName: stringField(generic, "normalized item name", 500).toLowerCase(),
      quantity, unitPrice, totalPrice, confidence,
    };
  });
  let date: string | null = null;
  if (dict.date != null) {
    if (epochDay(dict.date) === null) throw new Error("Invalid receipt date");
    date = dict.date as string;
  }
  return {
    storeName: stringField(dict.storeName ?? "Unknown Store", "store name", 200),
    date,
    paymentMethod: dict.paymentMethod == null ? null : stringField(dict.paymentMethod, "payment method", 100),
    subtotal: dict.subtotal == null ? null : money(dict.subtotal),
    tax: dict.tax == null ? null : money(dict.tax),
    total: money(dict.total ?? items.reduce((sum, item) => sum + item.totalPrice, 0)),
    items,
  };
}
