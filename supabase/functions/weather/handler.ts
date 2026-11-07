import { authenticate } from "../_shared/auth.ts";
import { json, postHandler } from "../_shared/http.ts";
import {
  type AppleStore, fail, invalid, MemoryCache, quotaRemaining, readObject, requestLanguage, reserveCall, retryAfterSeconds,
  round, unavailable,
} from "../_shared/apple.ts";
import { addDays, isDate, isTimeZone, localDate, timeZoneAt } from "../_shared/timezone.ts";
import {
  type Attribution, FALLBACK_ATTRIBUTION, fetchAttribution, fetchForecast, fetchHistory, type Forecast, type HistoryDay,
  WeatherError, type WeatherConfig,
} from "./weatherkit.ts";
import { sampleDates, type Sample, typicalDay, windows } from "./typical.ts";

export const DEFAULT_WEATHER_OPTIONS = {
  deadlineMs: 10000, callTimeoutMs: 6000, historyConcurrency: 3, typical: true, now: () => Date.now(),
};
export type WeatherOptions = typeof DEFAULT_WEATHER_OPTIONS;

const QUOTA_KEY = "weather:v1:quota";
const FORECAST_TTL = 3 * 3600;
const DAY_TTL = 30 * 86400;
const ATTRIBUTION_TTL = 7 * 86400;

type Entry = { key: string; value: unknown; ttl: number };

/** A cached forecast, or null when its shape is wrong (treated as a miss). */
function storedForecast(v: unknown): Forecast | null {
  if (v === null || typeof v !== "object") return null;
  const f = v as Record<string, unknown>;
  return typeof f.fetchedAt === "number" && Array.isArray(f.days) && Array.isArray(f.hours) ? f as unknown as Forecast : null;
}

function storedDay(v: unknown): HistoryDay | null {
  if (v === null || typeof v !== "object") return null;
  const d = v as Record<string, unknown>;
  return typeof d.hi === "number" && typeof d.lo === "number" && typeof d.mm === "number" && typeof d.c === "string"
    ? d as unknown as HistoryDay : null;
}

function storedAttribution(v: unknown): Attribution | null {
  if (v === null || typeof v !== "object") return null;
  const a = v as Record<string, unknown>;
  return ["serviceName", "logoLight", "logoDark", "legalURL"].every(k => typeof a[k] === "string") ? a as unknown as Attribution : null;
}

const isoSecond = (seconds: number) => new Date(seconds * 1000).toISOString().slice(0, 19) + "Z";

export function createWeatherHandler(store: AppleStore, fetcher: typeof fetch, config: WeatherConfig | null,
  options: WeatherOptions = DEFAULT_WEATHER_OPTIONS) {
  const l1 = new MemoryCache();

  /** Cached values for [keys]: L1 first, then one table read for the rest (a failed read counts as a miss). */
  async function lookup(keys: string[], now: number): Promise<Map<string, unknown>> {
    const found = new Map<string, unknown>();
    const missing: string[] = [];
    for (const key of keys) {
      const v = l1.get(key, now);
      if (v === undefined) missing.push(key); else found.set(key, v);
    }
    if (missing.length) {
      try {
        const stored = await store.cacheGet(missing);
        for (const key of missing) if (Object.hasOwn(stored, key)) found.set(key, stored[key]);
      } catch {
        console.error("Weather cache read failed");
      }
    }
    return found;
  }

  async function remember(entries: Entry[], now: number) {
    if (!entries.length) return;
    for (const e of entries) l1.set(e.key, e.value, e.ttl, now);
    for (let i = 0; i < entries.length; i += 200) {
      await store.cachePut(entries.slice(i, i + 200)).catch(() => console.error("Weather cache write failed"));
    }
  }

  return postHandler(async req => {
    const user = await authenticate(req, jwt => store.user(jwt));
    if (user instanceof Response) return user;

    // Without Apple's secrets nothing is read, reserved or fetched.
    if (config === null) {
      return unavailable("weather_unconfigured", "Weather isn't available yet.", 21600);
    }

    const body = await readObject(req, 2048);
    if (body instanceof Response) return body;
    const now = options.now();

    // ── Validation (no reservation) ──
    const op = body.op === undefined ? "days" : body.op;
    if (op !== "days" && op !== "hours") return invalid();
    const { lat: rawLat, lng: rawLng } = body;
    if (typeof rawLat !== "number" || typeof rawLng !== "number" || !Number.isFinite(rawLat) || !Number.isFinite(rawLng) ||
        rawLat < -90 || rawLat > 90 || rawLng < -180 || rawLng > 180) return invalid();
    // Rounded to about 1 km before anything else: the Apple request, the cache keys and the reply.
    const lat = round(rawLat, 2), lng = round(rawLng, 2);
    const tz = isTimeZone(body.tz) ? body.tz : timeZoneAt(lat, lng);
    const lang = requestLanguage(body.lang);
    const today = localDate(now, tz);

    let dates: string[] = [];
    if (op === "days") {
      const { from, to } = body;
      if (!isDate(from) || !isDate(to) || to < from || to > addDays(from, 30)) return invalid();
      if (from > addDays(today, 400)) return fail(422, "out_of_range", "That date is too far ahead.");
      for (let d = from < today ? today : from; d <= to; d = addDays(d, 1)) dates.push(d);
      if (!dates.length) return json({ tz, days: [], attribution: FALLBACK_ATTRIBUTION, expiresIn: FORECAST_TTL });
    } else {
      if (!isDate(body.date)) return invalid();
      if (body.date > addDays(today, 400)) return fail(422, "out_of_range", "That date is too far ahead.");
      dates = [body.date];
    }

    const limited = await reserveCall(store, user.id, "weather");
    if (limited) return limited;

    const place = `${lat},${lng}`;
    const forecastKey = `weather:v1:forecast:${place}:${tz}`;
    const attributionKey = `weather:v1:attribution:${lang}`;
    const signal = AbortSignal.timeout(options.deadlineMs);
    const puts: Entry[] = [];

    try {
      const first = await lookup([forecastKey, QUOTA_KEY, attributionKey], now);
      if (first.has(QUOTA_KEY)) {
        return unavailable("weather_unavailable", "Weather is busy. Try again later.", quotaRemaining(first.get(QUOTA_KEY), now));
      }
      let forecast = storedForecast(first.get(forecastKey));
      let attribution = storedAttribution(first.get(attributionKey));

      // The forecast is needed for hours, and for any day within its 10-day reach.
      const needsForecast = op === "hours" || dates.some(d => d <= addDays(today, 9));
      if (!forecast && needsForecast) {
        try {
          forecast = await fetchForecast(fetcher, config, lat, lng, tz, now, signal, retryAfterSeconds);
          puts.push({ key: forecastKey, value: forecast, ttl: FORECAST_TTL });
        } catch (error) {
          if (error instanceof WeatherError) {
            if (error.kind === "quota") {
              const value = { until: now + error.retryAfter * 1000 };
              await remember([{ key: QUOTA_KEY, value, ttl: error.retryAfter }], now);
              return unavailable("weather_unavailable", "Weather is busy. Try again later.", error.retryAfter);
            }
            if (error.kind === "refused") return unavailable("weather_unconfigured", "Weather isn't available yet.", 3600);
          }
          if (signal.aborted) return fail(504, "timeout", "Weather took too long.");
          console.error("Weather upstream failed");
          return fail(502, "upstream_failed", "Weather failed.");
        }
      }

      if (!attribution) {
        attribution = await fetchAttribution(fetcher, lang, signal);
        if (attribution) puts.push({ key: attributionKey, value: attribution, ttl: ATTRIBUTION_TTL });
      }
      const shown = attribution ?? FALLBACK_ATTRIBUTION;

      if (op === "hours") {
        const date = dates[0];
        const hours = (forecast?.hours ?? [])
          .filter(h => localDate(h.t * 1000, tz) === date)
          .map(h => ({ time: isoSecond(h.t), condition: h.c, tempC: h.te, precipChance: h.p, night: h.n }));
        await remember(puts, now);
        return json({ tz, date, hours, attribution: shown });
      }

      // ── Days: forecast where the forecast has the date, typical otherwise ──
      const forecastDays = new Map((forecast?.days ?? []).map(d => [d.d, d]));
      const withHours = new Set((forecast?.hours ?? []).map(h => localDate(h.t * 1000, tz)));
      const days: Record<string, unknown>[] = [];
      const candidates: string[] = [];
      for (const date of dates) {
        const f = forecastDays.get(date);
        if (f) {
          days.push({
            date, kind: "forecast", condition: f.c, highC: f.hi, lowC: f.lo, precipChance: f.p, hours: withHours.has(date),
          });
        } else {
          candidates.push(date);
        }
      }

      if (options.typical && candidates.length) {
        const samplesOf = new Map(candidates.map(date => [date, sampleDates(date, today)]));
        const sampleDay = (date: string) => `weather:v1:day:${place}:${tz}:${date}`;
        const wanted = [...new Set([...samplesOf.values()].flat())];
        const cached = wanted.length ? await lookup(wanted.map(sampleDay), now) : new Map<string, unknown>();
        const known = new Map<string, HistoryDay | null>();
        const missing: string[] = [];
        for (const date of wanted) {
          const key = sampleDay(date);
          if (cached.has(key)) known.set(date, storedDay(cached.get(key)));
          else missing.push(date);
        }

        // Missing sample dates in runs of at most 10 days, 3 calls at a time. A failed run leaves its days out
        // and isn't cached; a run that answers without a date caches that date as a negative entry.
        const runs = windows(missing);
        let next = 0;
        const worker = async () => {
          while (next < runs.length) {
            const run = runs[next++];
            try {
              const callSignal = AbortSignal.any([signal, AbortSignal.timeout(options.callTimeoutMs)]);
              const got = await fetchHistory(fetcher, config, lat, lng, tz, run.first, run.last, now, callSignal, retryAfterSeconds);
              for (let d = run.first; d <= run.last; d = addDays(d, 1)) {
                if (!missing.includes(d)) continue;
                const day = got.get(d) ?? null;
                known.set(d, day);
                puts.push({ key: sampleDay(d), value: day, ttl: DAY_TTL });
              }
            } catch {
              console.error("Weather history window failed");
            }
          }
        };
        await Promise.all(Array.from({ length: Math.min(options.historyConcurrency, runs.length) }, worker));

        for (const date of candidates) {
          const samples: Sample[] = [];
          for (const d of samplesOf.get(date) ?? []) {
            const day = known.get(d);
            if (day) samples.push({ date: d, hi: day.hi, lo: day.lo, mm: day.mm, condition: day.c });
          }
          const typical = typicalDay(samples);
          if (typical) days.push({ date, kind: "typical", ...typical });
        }
      }

      days.sort((a, b) => (a.date as string) < (b.date as string) ? -1 : 1);
      await remember(puts, now);
      const age = forecast && needsForecast ? Math.floor((now - forecast.fetchedAt) / 1000) : 0;
      return json({ tz, days, attribution: shown, expiresIn: Math.max(60, FORECAST_TTL - age) });
    } catch (error) {
      if (signal.aborted) return fail(504, "timeout", "Weather took too long.");
      throw error;
    }
  });
}
