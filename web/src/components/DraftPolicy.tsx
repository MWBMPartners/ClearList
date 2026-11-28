import type { ReactNode } from "react";

/** Unpublished policy wording. Shown only when VITE_SHOW_DRAFT_POLICY is "true". */
export function DraftPolicy({ children }: { children: ReactNode }) {
  if (import.meta.env.VITE_SHOW_DRAFT_POLICY === "true") return children;
  return null;
}
