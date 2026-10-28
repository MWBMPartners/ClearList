package com.mwbm.clearlist.core.network

/** Where the shared backend lives (API_CONTRACT §0). [anonKey] is public; access is enforced by RLS. */
public data class SupabaseConfig(
    val url: String,
    val anonKey: String,
) {
    val restUrl: String get() = "$url/rest/v1"
    val authUrl: String get() = "$url/auth/v1"
    val functionsUrl: String get() = "$url/functions/v1"

    public companion object {
        /** The production project the iOS app uses (`ServicesSupabaseManager.swift:41-42`). */
        public val PRODUCTION: SupabaseConfig =
            SupabaseConfig(
                url = "https://awflqeelefizohkgcopn.supabase.co",
                // gitleaks:allow -- public Supabase anon key; authorization enforced by RLS
                anonKey =
                    "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9." +
                        "eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImF3ZmxxZWVsZWZpem9oa2djb3BuIiwicm9sZSI6ImFub24i" +
                        "LCJpYXQiOjE3NzQ1NTYxMTAsImV4cCI6MjA5MDEzMjExMH0.HcuCph7ASp6ct330gjTTiL5qgTDcHUNJLToOzJfJQ5M",
            )
    }
}
