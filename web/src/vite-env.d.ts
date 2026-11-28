/// <reference types="vite/client" />

interface ImportMetaEnv {
  readonly VITE_SUPABASE_URL?: string;
  readonly VITE_SUPABASE_ANON_KEY?: string;
  readonly VITE_RELEASE_URL?: string;
  readonly VITE_SHOW_DRAFT_POLICY?: string;
}

interface ImportMeta {
  readonly env: ImportMetaEnv;
}
