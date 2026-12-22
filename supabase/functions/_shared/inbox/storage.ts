// The storage adapter for retained originals (docs/universal-inbox/PLAN.md §4). Only the Edge functions touch the
// private bucket, as the service role; clients get no policy on it. The adapter is the one place that knows the
// supabase-js Storage shapes, so handlers and tests use a small interface and index.ts passes the real client.

export const INBOX_BUCKET = "inbox-private";
/** How long a signed URL for an original lives (PLAN §4). */
export const SIGNED_URL_SECONDS = 60;
/** The Cache-Control an original is stored with, and so served with through its signed URL: "max-age=0" (storage-js
 *  sends `max-age=<cacheControl>`). Without it storage-js stores max-age=3600, and a personal document could sit in an HTTP
 *  cache for an hour, past the URL's 60 seconds and past its deletion (SECURITY_REVIEW_S1.md S1-L3). */
export const ORIGINAL_CACHE_CONTROL = "0";

/** A Storage call that failed for any reason but "already there" (upload) or "not found" (signed URL). */
export class StorageUnavailable extends Error {
  constructor(op: string) { super(`Storage ${op} failed`); this.name = "StorageUnavailable"; }
}

export interface InboxStorage {
  /** Whether the object is stored. Throws StorageUnavailable when Storage can't answer. */
  exists(path: string): Promise<boolean>;
  /** Stores the bytes under [path]. An object already there counts as stored (the same path holds the same
   *  bytes: the path is made from ids the database allocated). Throws StorageUnavailable on any other failure. */
  upload(path: string, bytes: Uint8Array, contentType: string): Promise<void>;
  /** A URL that reads [path] for [expiresIn] seconds, or null when there is no such object. Never log it. */
  signedUrl(path: string, expiresIn: number): Promise<string | null>;
  /** The object's bytes, or null when there is no such object (the worker defers: the client may still be uploading).
   *  Throws StorageUnavailable when Storage can't answer. */
  download(path: string): Promise<Uint8Array | null>;
}

type StorageError = { message?: string; status?: number | string; statusCode?: number | string } | null;
const statusOf = (e: StorageError) => Number(e?.statusCode ?? e?.status ?? 0);

/** The slice of supabase-js's `client.storage.from(bucket)` this adapter uses. */
export interface BucketApi {
  upload(path: string, body: Uint8Array, options: { contentType: string; upsert: boolean; cacheControl?: string }): PromiseLike<{ data: unknown; error: StorageError }>;
  exists(path: string): PromiseLike<{ data: boolean | null; error: StorageError }>;
  createSignedUrl(path: string, expiresIn: number): PromiseLike<{ data: { signedUrl: string } | null; error: StorageError }>;
  download(path: string): PromiseLike<{ data: Blob | null; error: StorageError }>;
}
export interface StorageApi { from(bucket: string): BucketApi }

export function supabaseInboxStorage(storage: StorageApi, bucket = INBOX_BUCKET): InboxStorage {
  const api = () => storage.from(bucket);
  return {
    async exists(path) {
      const r = await api().exists(path);
      // storage-js answers false only when there is no such object. Its error comes with that answer, and its status is 400:
      // Storage gives a HEAD request for a missing object 400, not 404.
      if (r.data === false) return false;
      if (r.error) throw new StorageUnavailable("exists");
      return r.data === true;
    },
    async upload(path, bytes, contentType) {
      const r = await api().upload(path, bytes, { contentType, upsert: false, cacheControl: ORIGINAL_CACHE_CONTROL });
      if (r.error && statusOf(r.error) !== 409) throw new StorageUnavailable("upload");
    },
    async signedUrl(path, expiresIn) {
      const r = await api().createSignedUrl(path, expiresIn);
      if (r.error) { if (statusOf(r.error) === 404) return null; throw new StorageUnavailable("signedUrl"); }
      return r.data?.signedUrl ?? null;
    },
    async download(path) {
      const r = await api().download(path);
      if (r.error) { if (statusOf(r.error) === 404 || statusOf(r.error) === 400) return null; throw new StorageUnavailable("download"); }
      return r.data ? new Uint8Array(await r.data.arrayBuffer()) : null;
    },
  };
}
