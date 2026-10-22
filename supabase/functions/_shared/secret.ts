/** Shared-secret checks for functions the database calls (pg_net). */

/** Compares secrets in time that doesn't depend on where they differ. An
 *  unset expected secret never matches. */
export function sameSecret(given: string, expected: string): boolean {
  const a = new TextEncoder().encode(given);
  const b = new TextEncoder().encode(expected);
  let difference = a.length ^ b.length;
  for (let i = 0; i < Math.max(a.length, b.length); i++) difference |= (a[i] ?? 0) ^ (b[i] ?? 0);
  return expected.length > 0 && difference === 0;
}

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** The list id from a `{ "list_id": "<uuid>" }` body, or null. */
export async function listIDFrom(req: Request): Promise<string | null> {
  try {
    const id = (await req.json())?.list_id;
    return typeof id === "string" && UUID.test(id) ? id : null;
  } catch {
    return null;
  }
}
