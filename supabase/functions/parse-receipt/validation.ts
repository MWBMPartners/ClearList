import { BodyError, readJson } from "../_shared/http.ts";
import { validateBookingBody, type BookingBody } from "./booking-validation.ts";

export interface GroceryBody { mode?: undefined; imageBase64?: string; ocrText?: string }
export interface BillBody { mode: "bill"; imageBase64?: string; ocrText?: string; currencyHint?: string }
export type RequestBody = GroceryBody | BillBody | BookingBody;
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
const MAX_OCR_CHARS = 20_000;
// Includes JSON overhead and worst-case escaped OCR. The stream is the
// authority: callers cannot bypass this limit by omitting Content-Length.
export const MAX_BODY_BYTES = MAX_IMAGE_CHARS + MAX_OCR_CHARS * 6 + 1_024;

function object(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === "object" && !Array.isArray(value);
}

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
  if (!object(body)) throw new RequestValidationError(400, "Expected a JSON object");
  // Absent means grocery. Anything but "bill" or "booking" (null included) is refused before any reservation.
  const billMode = Object.hasOwn(body, "mode");
  if (billMode && body.mode !== "bill" && body.mode !== "booking") throw new RequestValidationError(422, "Unsupported mode");
  if (body.mode === "booking") return validateBookingBody(body);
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
  if (imageBase64 && (!imageBase64.startsWith("/9j/") || imageBase64.length % 4 !== 0 || !/^[A-Za-z0-9+/]+={0,2}$/.test(imageBase64))) {
    throw new RequestValidationError(422, "Receipt photo must be a base64-encoded JPEG.");
  }
  if (!billMode) return { imageBase64, ocrText };
  const hint = typeof body.currencyHint === "string" && /^[A-Z]{3}$/.test(body.currencyHint) ? body.currencyHint : undefined;
  return { mode: "bill", imageBase64, ocrText, ...(hint ? { currencyHint: hint } : {}) };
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
  if (typeof raw !== "string" || raw.length > 100_000) throw new Error("Invalid receipt response");
  const dict: unknown = JSON.parse(raw.trim().replace(/^```(?:json)?\s*/i, "").replace(/\s*```$/, ""));
  if (!object(dict) || !Array.isArray(dict.items) || dict.items.length < 1 || dict.items.length > 300) throw new Error("Invalid receipt items");
  const items: ReceiptItem[] = dict.items.map((item: unknown) => {
    if (!object(item)) throw new Error("Invalid receipt item");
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
    if (typeof dict.date !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(dict.date)) throw new Error("Invalid receipt date");
    const parsed = new Date(`${dict.date}T00:00:00Z`);
    if (!Number.isFinite(parsed.getTime()) || parsed.toISOString().slice(0, 10) !== dict.date) throw new Error("Invalid receipt date");
    date = dict.date;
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
