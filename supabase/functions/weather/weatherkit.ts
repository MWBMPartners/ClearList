/** WeatherKit REST: developer token, calls, and reductions of Apple's days and hours to ours. */

import { signES256 } from "../_shared/jwt.ts";
import { BREAKER_DEFAULT, round } from "../_shared/apple.ts";
import { addDays, localDate, startOfLocalDay } from "../_shared/timezone.ts";

export interface WeatherConfig {
  teamID: string;
  serviceID: string;
  keyID: string;
  /** The .p8 key's PEM, with real or literal "\n" line breaks. */
  privateKey: string;
}

export const WEATHER_HOST = "https://weatherkit.apple.com";

/** Why a WeatherKit call failed. */
export class WeatherError extends Error {
  kind: "refused" | "quota" | "failed";
  retryAfter: number;
  constructor(kind: "refused" | "quota" | "failed", retryAfter = BREAKER_DEFAULT) {
    super(`WeatherKit ${kind}`);
    this.kind = kind;
    this.retryAfter = retryAfter;
  }
}

let cached: { key: string; issuedAt: number; jwt: string } | null = null;

/** The developer token (header and claims exactly as Apple lists them), reused for 50 minutes of its hour. */
export async function weatherToken(config: WeatherConfig, now = Math.floor(Date.now() / 1000)): Promise<string> {
  const key = `${config.teamID}:${config.keyID}:${config.serviceID}`;
  if (cached && cached.key === key && now - cached.issuedAt < 50 * 60) return cached.jwt;
  const jwt = await signES256(
    { alg: "ES256", kid: config.keyID, id: `${config.teamID}.${config.serviceID}` },
    { iss: config.teamID, iat: now, exp: now + 3600, sub: config.serviceID },
    config.privateKey,
  );
  cached = { key, issuedAt: now, jwt };
  return jwt;
}

/** Tests only: forget the cached developer token. */
export function resetWeatherToken(): void {
  cached = null;
}

/** GET [url] with the developer token. A 401/403 drops the token, re-signs and retries once; a second refusal throws
 *  "refused". 429 throws "quota" with [retryAfter]'s seconds. Returns the parsed JSON. Nothing is sent once [signal]
 *  has aborted (a sibling history window that hit the quota or a refusal aborts it). */
async function weatherJson(fetcher: typeof fetch, config: WeatherConfig, url: string, nowMs: number, signal: AbortSignal,
  retryAfter: (res: Response) => number): Promise<unknown> {
  for (let attempt = 0; attempt < 2; attempt++) {
    signal.throwIfAborted();
    const token = await weatherToken(config, Math.floor(nowMs / 1000));
    const res = await fetcher(url, { headers: { Authorization: `Bearer ${token}` }, signal });
    if (res.status === 401 || res.status === 403) {
      await res.body?.cancel();
      // Unless another call has already re-signed it.
      if (cached?.jwt === token) cached = null;
      continue;
    }
    if (res.status === 429) {
      const seconds = retryAfter(res);
      await res.body?.cancel();
      throw new WeatherError("quota", seconds);
    }
    if (!res.ok) {
      await res.body?.cancel();
      throw new WeatherError("failed");
    }
    try {
      return await res.json();
    } catch {
      throw new WeatherError("failed");
    }
  }
  console.error("WeatherKit refused the key");
  throw new WeatherError("refused");
}

const isObject = (v: unknown): v is Record<string, unknown> => v !== null && typeof v === "object" && !Array.isArray(v);
const finite = (v: unknown): v is number => typeof v === "number" && Number.isFinite(v);
const CODE = /^[A-Za-z]{1,40}$/;
const code = (v: unknown) => typeof v === "string" && CODE.test(v) ? v : "Unknown";
const instant = (v: unknown) => typeof v === "string" ? Date.parse(v) : NaN;

export interface ForecastDay { d: string; c: string; hi: number; lo: number; p: number; mm: number }
export interface ForecastHour { t: number; c: string; te: number; p: number; n: boolean }
export interface Forecast { fetchedAt: number; days: ForecastDay[]; hours: ForecastHour[] }

/** One DayWeatherConditions as a forecast day, or null when a number is missing. SMOKE TEST: that the daily
 *  precipitationChance is on the same 0-1 scale as the hourly one. */
export function reduceDay(day: unknown, tz: string): ForecastDay | null {
  if (!isObject(day)) return null;
  const start = instant(day.forecastStart);
  const { temperatureMax: hi, temperatureMin: lo, precipitationChance: p, precipitationAmount: mm } = day;
  if (!Number.isFinite(start) || !finite(hi) || !finite(lo) || !finite(p)) return null;
  return {
    d: localDate(start, tz), c: code(day.conditionCode), hi: round(hi, 1), lo: round(lo, 1),
    p: Math.round(Math.min(1, Math.max(0, p)) * 100), mm: finite(mm) && mm >= 0 ? mm : 0,
  };
}

/** One HourWeatherConditions, or null when a number is missing. */
export function reduceHour(hour: unknown): ForecastHour | null {
  if (!isObject(hour)) return null;
  const start = instant(hour.forecastStart);
  const { temperature: te, precipitationChance: p } = hour;
  if (!Number.isFinite(start) || !finite(te) || !finite(p)) return null;
  return {
    t: Math.floor(start / 1000), c: code(hour.conditionCode), te: round(te, 1),
    p: Math.round(Math.min(1, Math.max(0, p)) * 100), n: hour.daylight === false,
  };
}

const zoneParam = (tz: string) => encodeURIComponent(tz).replaceAll("%2F", "/");

/** The place's forecast. SMOKE TEST: that omitting dailyStart/hourlyStart gives 10 days and about 240 hours. */
export async function fetchForecast(fetcher: typeof fetch, config: WeatherConfig, lat: number, lng: number, tz: string,
  nowMs: number, signal: AbortSignal, retryAfter: (res: Response) => number): Promise<Forecast> {
  const url = `${WEATHER_HOST}/api/v1/weather/en/${lat}/${lng}?dataSets=forecastDaily,forecastHourly&timezone=${zoneParam(tz)}`;
  const body = await weatherJson(fetcher, config, url, nowMs, signal, retryAfter);
  const daily = isObject(body) && isObject(body.forecastDaily) && Array.isArray(body.forecastDaily.days) ? body.forecastDaily.days : [];
  const hourly = isObject(body) && isObject(body.forecastHourly) && Array.isArray(body.forecastHourly.hours) ? body.forecastHourly.hours : [];
  const seen = new Set<string>();
  const days: ForecastDay[] = [];
  for (const raw of daily) {
    const day = reduceDay(raw, tz);
    if (day && !seen.has(day.d)) { seen.add(day.d); days.push(day); }
  }
  const hours = hourly.map(reduceHour).filter((h): h is ForecastHour => h !== null).slice(0, 240);
  return { fetchedAt: nowMs, days, hours };
}

export interface HistoryDay { hi: number; lo: number; mm: number; c: string }

const iso = (d: Date) => d.toISOString().slice(0, 19) + "Z";

/** Daily conditions for the local dates [first]..[last] (past days), keyed by local date. SMOKE TEST: that
 *  dailyStart/dailyEnd in the past return recorded days at all. */
export async function fetchHistory(fetcher: typeof fetch, config: WeatherConfig, lat: number, lng: number, tz: string,
  first: string, last: string, nowMs: number, signal: AbortSignal, retryAfter: (res: Response) => number):
  Promise<Map<string, HistoryDay>> {
  const start = iso(startOfLocalDay(first, tz));
  const end = iso(startOfLocalDay(addDays(last, 1), tz));
  const url = `${WEATHER_HOST}/api/v1/weather/en/${lat}/${lng}?dataSets=forecastDaily&timezone=${zoneParam(tz)}` +
    `&dailyStart=${start}&dailyEnd=${end}`;
  const body = await weatherJson(fetcher, config, url, nowMs, signal, retryAfter);
  const daily = isObject(body) && isObject(body.forecastDaily) && Array.isArray(body.forecastDaily.days) ? body.forecastDaily.days : [];
  const out = new Map<string, HistoryDay>();
  for (const raw of daily) {
    // The daily chance may be absent in history; only the numbers the average uses are required.
    if (!isObject(raw)) continue;
    const at = instant(raw.forecastStart);
    const { temperatureMax: hi, temperatureMin: lo, precipitationAmount: mm } = raw;
    if (!Number.isFinite(at) || !finite(hi) || !finite(lo) || !finite(mm) || mm < 0) continue;
    const d = localDate(at, tz);
    if (d >= first && d <= last && !out.has(d)) out.set(d, { hi, lo, mm, c: code(raw.conditionCode) });
  }
  return out;
}

export interface Attribution {
  serviceName: string;
  logoLight: string;
  logoDark: string;
  legalURL: string;
}

export const LEGAL_URL = "https://weatherkit.apple.com/legal-attribution.html";

/** What a reply carries when Apple's attribution can't be fetched: the `en` paths seen on 7 November 2026. */
export const FALLBACK_ATTRIBUTION: Attribution = {
  serviceName: "Apple Weather",
  logoLight: `${WEATHER_HOST}/assets/branding/en/Apple_Weather_blk_en_3X_090122.png`,
  logoDark: `${WEATHER_HOST}/assets/branding/en/Apple_Weather_wht_en_3X_090122.png`,
  legalURL: LEGAL_URL,
};

const BRANDING_PATH = /^\/assets\/branding\/[!-~]+\.png$/;

function attributionFrom(body: unknown): Attribution | null {
  if (!isObject(body)) return null;
  const light = body["logoLight@3x"], dark = body["logoDark@3x"];
  if (typeof light !== "string" || typeof dark !== "string" || !BRANDING_PATH.test(light) || !BRANDING_PATH.test(dark)) return null;
  const name = typeof body.serviceName === "string" && body.serviceName.trim() ? Array.from(body.serviceName.trim()).slice(0, 60).join("") : "Apple Weather";
  return { serviceName: name, logoLight: WEATHER_HOST + light, logoDark: WEATHER_HOST + dark, legalURL: LEGAL_URL };
}

/** Apple's attribution in [lang], else in English; null when both fail. Needs no token. */
export async function fetchAttribution(fetcher: typeof fetch, lang: string, signal: AbortSignal): Promise<Attribution | null> {
  for (const tag of lang === "en" ? ["en"] : [lang, "en"]) {
    try {
      const res = await fetcher(`${WEATHER_HOST}/attribution/${encodeURIComponent(tag)}`, { signal });
      if (!res.ok) { await res.body?.cancel(); continue; }
      const found = attributionFrom(await res.json());
      if (found) return found;
    } catch { /* try the next language */ }
  }
  return null;
}
