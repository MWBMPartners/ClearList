import { useState } from "react";
import { sessionStorageKey } from "./lib/config";

// Browser sign-in and editing are withdrawn. A legacy browser session can
// still be signed out. Nothing touches the network on page load: the button
// appears only when a stored session exists, and supabase-js loads on click.
function hasStoredSession(): boolean {
  try { return localStorage.getItem(sessionStorageKey) !== null; } catch { return false; }
}

export function useLegacySession() {
  const [signedIn, setSignedIn] = useState(hasStoredSession);
  return {
    signedIn,
    async signOut() {
      const { supabase } = await import("./lib/supabase");
      const { error } = await supabase.auth.signOut({ scope: "local" });
      if (error && hasStoredSession()) throw error;
      localStorage.removeItem("clearlist.displayName");
      sessionStorage.removeItem("clearlist.pendingInvite");
      setSignedIn(false);
    },
  };
}
