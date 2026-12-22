// Written by supabase/eval/live/relay-build.mjs just before a deploy, and put back after it. As committed it allows nothing.
export type Allowed = { until: string; prompts: readonly { system: string; schema: string; maxTokens: number }[] };
export const ALLOWED: Allowed = { until: "1970-01-01T00:00:00Z", prompts: [] };
