import {
  createContext,
  useContext,
  useEffect,
  useMemo,
  useState,
  type ReactNode,
} from "react";
import type { Session, User } from "@supabase/supabase-js";
import { setDisplayName } from "./lib/api";
import { supabase } from "./lib/supabase";

const NAME_KEY = "clearlist.displayName";

interface AuthValue {
  ready: boolean;
  session: Session | null;
  user: User | null;
  displayName: string;
  signIn: (email: string, password: string) => Promise<void>;
  signUp: (email: string, password: string, name: string) => Promise<"session" | "confirm">;
  signInWithApple: () => Promise<void>;
  signOut: () => Promise<void>;
  saveName: (name: string) => Promise<void>;
}

const AuthContext = createContext<AuthValue | null>(null);

function nameFromUser(user: User | null): string {
  if (!user) return "";
  const meta = user.user_metadata?.display_name ?? user.user_metadata?.full_name;
  if (typeof meta === "string" && meta.trim()) return meta.trim();
  const stored = localStorage.getItem(NAME_KEY);
  if (stored) return stored;
  return user.email?.split("@")[0] ?? "Someone";
}

export function AuthProvider({ children }: { children: ReactNode }) {
  const [session, setSession] = useState<Session | null>(null);
  const [ready, setReady] = useState(false);
  const [displayName, setName] = useState("");

  useEffect(() => {
    let active = true;
    supabase.auth.getSession().then(({ data }) => {
      if (!active) return;
      setSession(data.session);
      setName(nameFromUser(data.session?.user ?? null));
      setReady(true);
    });
    const { data } = supabase.auth.onAuthStateChange((_event, next) => {
      setSession(next);
      setName(nameFromUser(next?.user ?? null));
      setReady(true);
    });
    return () => {
      active = false;
      data.subscription.unsubscribe();
    };
  }, []);

  const value = useMemo<AuthValue>(() => ({
    ready,
    session,
    user: session?.user ?? null,
    displayName,
    async signIn(email, password) {
      const { error } = await supabase.auth.signInWithPassword({ email, password });
      if (error) throw new Error(error.message);
    },
    async signUp(email, password, name) {
      const redirect = `${window.location.origin}/auth/callback`;
      const { data, error } = await supabase.auth.signUp({
        email,
        password,
        options: {
          data: { display_name: name },
          emailRedirectTo: redirect,
        },
      });
      if (error) throw new Error(error.message);
      if (name.trim()) localStorage.setItem(NAME_KEY, name.trim());
      if (data.session && data.user) {
        try { await setDisplayName(name.trim()); } catch { /* profile row may lag the trigger */ }
        setName(name.trim());
        return "session";
      }
      return "confirm";
    },
    async signInWithApple() {
      const { error } = await supabase.auth.signInWithOAuth({
        provider: "apple",
        options: { redirectTo: `${window.location.origin}/auth/callback` },
      });
      if (error) throw new Error(error.message);
    },
    async signOut() {
      await supabase.auth.signOut();
    },
    async saveName(name) {
      const trimmed = name.trim();
      await setDisplayName(trimmed);
      localStorage.setItem(NAME_KEY, trimmed);
      setName(trimmed);
    },
  }), [ready, session, displayName]);

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthValue {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error("useAuth must be used inside AuthProvider");
  return ctx;
}
