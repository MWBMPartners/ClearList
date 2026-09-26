import { createContext, useContext, useEffect, useState, type ReactNode } from "react";
import type { User } from "@supabase/supabase-js";
import { supabase } from "./lib/supabase";
// Legacy browser sessions can be signed out. No new browser authentication or
// automatic invite redemption is exposed until the full lifecycle is verified.
const AuthContext = createContext<{ user: User | null; signOut: () => Promise<void> } | null>(null);
export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<User | null>(null);
  useEffect(() => {
    let active = true;
    void supabase.auth.getSession().then(({ data }) => { if (active) setUser(data.session?.user ?? null); }).catch(() => {});
    const { data } = supabase.auth.onAuthStateChange((_event, session) => { if (active) setUser(session?.user ?? null); });
    return () => { active = false; data.subscription.unsubscribe(); };
  }, []);
  return <AuthContext.Provider value={{ user, async signOut() {
    const { error } = await supabase.auth.signOut({ scope: "local" });
    if (error) throw error;
    localStorage.removeItem("clearlist.displayName");
    sessionStorage.removeItem("clearlist.pendingInvite");
    setUser(null);
  } }}>{children}</AuthContext.Provider>;
}
export function useAuth() {
  const value = useContext(AuthContext);
  if (!value) throw new Error("Missing AuthProvider");
  return value;
}
