// Written by supabase/eval/live/relay-build.mjs just before a deploy, and put back after it. As committed it allows nothing.
// `key` is the public half of the bench's key pair: it checks a signature and can't make one.
export type Allowed = { key: string; until: string; calls: number; prompts: readonly { system: string; schema: string; maxTokens: number }[] };
export const ALLOWED: Allowed = {
  key: "", until: "1970-01-01T00:00:00Z", calls: 0,
  prompts: [],
};
