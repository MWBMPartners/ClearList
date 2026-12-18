/** Log hygiene: a value that came from a provider or the database is printed only when it is a short code. */

const CODE = /^[A-Za-z0-9_.:-]{1,40}$/;

/** [value] when it is a short code (a PostgREST hint, an APNs reason, an FCM error status), else "unknown": never free text. */
export function logCode(value: unknown): string {
  return typeof value === "string" && CODE.test(value) ? value : "unknown";
}
