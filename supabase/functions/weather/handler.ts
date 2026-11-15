import { authenticate } from "../_shared/auth.ts";
import { fail, json, postHandler, readObject, requestLanguage } from "../_shared/http.ts";
import {
  AppleCache, type AppleStore, cacheKeyer, type CacheKeyer, invalid, MAX_COST, pause, pausedFor, REFUSED_TTL,
  reserveCall, retryAfterSeconds, round, unavailable,
} from "../_shared/apple.ts";
import { addDays, isDate, isTimeZone, localDate, timeZoneAt } from "../_shared/timezone.ts";
import {
  type Attribution, FALLBACK_ATTRIBUTION, fetchAttribution, fetchForecast, fetchHistory, type Forecast, type HistoryDay,
  WeatherError, type WeatherConfig,
} from "./weatherkit.ts";
import { sampleDates, type Sample, typicalDay, windows } from "./typical.ts";

/** `cacheKey` keys the shared cache; index.ts passes one keyed with the deployment's secret. This default has none,
 *  so it fails every request that reaches the cache (500) rather than key it guessably. */
export const DEFAULT_WEATHER_OPTIONS: {
  deadlineMs: number; callTimeoutMs: number; historyConcurrency: number; typical: boolean; now: () => number; cacheKey: CacheKeyer;
} = {
  deadlineMs: 10000, callTimeoutMs: 6000, historyConcurrency: 3, typical: true, now: () => Date.now(), cacheKey: cacheKeyer("", ""),
};
export type WeatherOptions = typeof DEFAULT_WEATHER_OPTIONS;

/** Apple's 429 (the breaker) and a refused key: shared entries that stop every account's Apple calls. */
const QUOTA_KEY = "weather:v1:quota";
const REFUSED_KEY = "weather:v1:refused";
const FORECAST_TTL = 3 * 3600;
const DAY_TTL = 30 * 86400;
const ATTRIBUTION_TTL = 7 * 86400;
/** The most history windows one request fetches: a 31-day range in 3 years is 4 windows a year. Windows past it
 *  are left out (their days are absent and uncached) so the reservation's cost is the calls made. */
export const MAX_HISTORY_CALLS = Math.min(12, MAX_COST);

const busy = (retryAfter: number) => unavailable("weather_unavailable", "Weather is busy. Try again later.", retryAfter);
const unconfigured = (retryAfter: number) => unavailable("weather_unconfigured", "Weather isn't available yet.", retryAfter);

type Entry = { key: string; value: unknown; ttl: number };

/** A cached forecast younger than its 3 hours, or null (a miss) when it is older or its shape is wrong. The row may
 *  outlive the 3 hours by up to 10 minutes (expiries are rounded up), so its own fetch time decides. */
function storedForecast(v: unknown, now: number): Forecast | null {
  if (v === null || typeof v !== "object") return null;
  const f = v as Record<string, unknown>;
  if (typeof f.fetchedAt !== "number" || !Array.isArray(f.days) || !Array.isArray(f.hours)) return null;
  return now - f.fetchedAt < FORECAST_TTL * 1000 ? f as unknown as Forecast : null;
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

/** A reply's Retry-After in seconds, or null. */
const retryOf = (res: Response) => {
  const n = Number(res.headers.get("Retry-After"));
  return Number.isFinite(n) && n > 0 ? n : null;
};

export function createWeatherHandler(store: AppleStore, fetcher: typeof fetch, config: WeatherConfig | null,
  options: Partial<WeatherOptions> = DEFAULT_WEATHER_OPTIONS) {
  const { deadlineMs, callTimeoutMs, historyConcurrency, typical, now: clock, cacheKey } = { ...DEFAULT_WEATHER_OPTIONS, ...options };
  const cache = new AppleCache(store, "Weather");

  /** Pauses every account's calls after Apple's 429 or refusal and gives the reply for it; null for other errors. */
  async function stopFor(error: unknown, now: number): Promise<Response | null> {
    if (!(error instanceof WeatherError)) return null;
    if (error.kind === "quota") {
      await pause(cache, QUOTA_KEY, error.retryAfter, now);
      return busy(error.retryAfter);
    }
    if (error.kind === "refused") {
      await pause(cache, REFUSED_KEY, REFUSED_TTL, now);
      return unconfigured(REFUSED_TTL);
    }
    return null;
  }

  return postHandler(async req => {
    const user = await authenticate(req, jwt => store.user(jwt));
    if (user instanceof Response) return user;

    // Without Apple's secrets nothing is read, reserved or fetched.
    if (config === null) return unconfigured(21600);

    const body = await readObject(req, 2048);
    if (body instanceof Response) return body;
    const now = clock();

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

    // ── The cache, and whether Apple may be called (checked before anything is reserved) ──
    const place = [lat, lng, tz];
    const forecastKey = await cacheKey("weather:v1:forecast:", place);
    const attributionKey = `weather:v1:attribution:${lang}`;
    const first = await cache.get([forecastKey, QUOTA_KEY, REFUSED_KEY, attributionKey], now);
    let forecast = storedForecast(first.get(forecastKey), now);
    let attribution = storedAttribution(first.get(attributionKey));
    const refused = pausedFor(first.get(REFUSED_KEY), now);
    const quota = pausedFor(first.get(QUOTA_KEY), now);
    /** While Apple is paused: the seconds left and the reply for a request it can't answer (a refusal first). */
    const pausedSeconds = refused ?? quota;
    const pausedReply = () => refused !== null ? unconfigured(refused) : busy(quota ?? 60);

    const signal = AbortSignal.timeout(deadlineMs);
    const puts: Entry[] = [];
    /** Whether this request's weather reservation is taken: before the forecast call (cost 1), or once the cache
     *  is known to answer it (cost 0). A request that ends in a pause's 503 is never charged. */
    let reserved = false;
    const reserveWeather = async (cost: number) => {
      const limited = await reserveCall(store, user.id, "weather", cost, busy);
      if (!limited) reserved = true;
      return limited;
    };

    try {
      // The forecast is needed for hours, and for any day within its 10-day reach.
      const needsForecast = op === "hours" || dates.some(d => d <= addDays(today, 9));
      if (!forecast && needsForecast) {
        if (pausedSeconds !== null) return pausedReply();
        const limited = await reserveWeather(1);
        if (limited) return limited;
        try {
          forecast = await fetchForecast(fetcher, config, lat, lng, tz, now, signal, retryAfterSeconds);
          puts.push({ key: forecastKey, value: forecast, ttl: FORECAST_TTL });
        } catch (error) {
          const stopped = await stopFor(error, now);
          if (stopped) return stopped;
          if (signal.aborted) return fail(504, "timeout", "Weather took too long.");
          console.error("Weather upstream failed");
          return fail(502, "upstream_failed", "Weather failed.");
        }
      }

      // Apple's attribution needs no token, but nothing is asked of Apple while it is paused: the built-in marks then.
      let calmed = pausedSeconds === null;
      const withAttribution = async () => {
        if (!attribution && calmed) {
          attribution = await fetchAttribution(fetcher, lang, signal);
          if (attribution) puts.push({ key: attributionKey, value: attribution, ttl: ATTRIBUTION_TTL });
        }
        return attribution ?? FALLBACK_ATTRIBUTION;
      };

      if (op === "hours") {
        if (!reserved) {
          const limited = await reserveWeather(0);
          if (limited) return limited;
        }
        const date = dates[0];
        const hours = (forecast?.hours ?? [])
          .filter(h => localDate(h.t * 1000, tz) === date)
          .map(h => ({ time: isoSecond(h.t), condition: h.c, tempC: h.te, precipChance: h.p, night: h.n }));
        const shown = await withAttribution();
        await cache.put(puts, now);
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

      /** Why typical days are missing, when they are: the reply to give if there's nothing else to show, and the
       *  seconds to shorten expiresIn to otherwise. */
      const missed: { reply: Response | null; retry: number | null } = { reply: null, retry: null };
      const block = (res: Response) => { missed.reply = res; missed.retry = retryOf(res) ?? 60; };

      if (typical && candidates.length) {
        const samplesOf = new Map(candidates.map(date => [date, sampleDates(date, today)]));
        const wanted = [...new Set([...samplesOf.values()].flat())];
        const dayKey = new Map(await Promise.all(wanted.map(async d => [d, await cacheKey("weather:v1:day:", [...place, d])] as const)));
        const cached = wanted.length ? await cache.get([...dayKey.values()], now) : new Map<string, unknown>();
        const known = new Map<string, HistoryDay | null>();
        const missing: string[] = [];
        for (const date of wanted) {
          const key = dayKey.get(date)!;
          if (cached.has(key)) known.set(date, storedDay(cached.get(key)));
          else missing.push(date);
        }

        // The plan: missing sample dates in runs of at most 10 days, at most MAX_HISTORY_CALLS of them, reserved
        // as that many calls on the account's small weather-history limit and the WeatherKit budget.
        const runs = windows(missing).slice(0, MAX_HISTORY_CALLS);
        if (runs.length && pausedSeconds !== null) {
          block(pausedReply());
        } else if (runs.length) {
          if (!reserved) {
            const limited = await reserveWeather(0);
            if (limited) return limited;
          }
          const history = await reserveCall(store, user.id, "weather-history", runs.length, busy);
          if (history) {
            block(history);
          } else {
            // 3 calls at a time. A failed run leaves its days out and isn't cached; a run that answers without a date
            // caches that date as a negative entry. Apple's 429 or a refused key stops every run: the breaker or the
            // refused entry is stored, and calls still in flight are aborted.
            const stopper = new AbortController();
            const stop: { error: unknown } = { error: null };
            let next = 0;
            const worker = async () => {
              while (!stopper.signal.aborted && next < runs.length) {
                const run = runs[next++];
                try {
                  const callSignal = AbortSignal.any([signal, stopper.signal, AbortSignal.timeout(callTimeoutMs)]);
                  const got = await fetchHistory(fetcher, config, lat, lng, tz, run.first, run.last, now, callSignal, retryAfterSeconds);
                  for (let d = run.first; d <= run.last; d = addDays(d, 1)) {
                    if (!missing.includes(d)) continue;
                    const day = got.get(d) ?? null;
                    known.set(d, day);
                    puts.push({ key: dayKey.get(d)!, value: day, ttl: DAY_TTL });
                  }
                } catch (error) {
                  if (error instanceof WeatherError && error.kind !== "failed") {
                    if (!stopper.signal.aborted) { stop.error = error; stopper.abort(); }
                  } else if (!stopper.signal.aborted) {
                    console.error("Weather history window failed");
                  }
                }
              }
            };
            await Promise.all(Array.from({ length: Math.min(historyConcurrency, runs.length) }, worker));
            if (stop.error !== null) {
              calmed = false;
              block((await stopFor(stop.error, now))!);
            }
          }
        }

        for (const date of candidates) {
          const samples: Sample[] = [];
          for (const d of samplesOf.get(date) ?? []) {
            const day = known.get(d);
            if (day) samples.push({ date: d, hi: day.hi, lo: day.lo, mm: day.mm, condition: day.c });
          }
          const typicalOne = typicalDay(samples);
          if (typicalOne) days.push({ date, kind: "typical", ...typicalOne });
        }
      }

      // Nothing to show: say why. (A pause's reply here was never charged.)
      if (!days.length && missed.reply) {
        await cache.put(puts, now);
        return missed.reply;
      }
      if (!reserved) {
        const limited = await reserveWeather(0);
        if (limited) return limited;
      }

      days.sort((a, b) => (a.date as string) < (b.date as string) ? -1 : 1);
      const shown = await withAttribution();
      await cache.put(puts, now);
      const age = forecast && needsForecast ? Math.floor((now - forecast.fetchedAt) / 1000) : 0;
      let expiresIn = Math.max(60, FORECAST_TTL - age);
      if (missed.retry !== null) expiresIn = Math.max(60, Math.min(expiresIn, missed.retry));
      return json({ tz, days, attribution: shown, expiresIn });
    } catch (error) {
      if (signal.aborted) return fail(504, "timeout", "Weather took too long.");
      throw error;
    }
  });
}
