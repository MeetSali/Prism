package com.prism.music.data.everwave

import android.content.Context
import com.prism.music.BuildConfig
import com.russhwolf.settings.SharedPreferencesSettings
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.SettingsCodeVerifierCache
import io.github.jan.supabase.auth.SettingsSessionManager
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.realtime.Realtime
import io.ktor.client.engine.okhttp.OkHttp

/**
 * Dedicated, lazily initialized Supabase client for Everwave's own optional account and future
 * online features. Completely independent of YouTube Music authentication and [com.prism.music.data.PrismAccount].
 */
class EverwaveSupabase(
    context: Context,
    supabaseUrl: String = BuildConfig.SUPABASE_URL,
    supabasePublishableKey: String = BuildConfig.SUPABASE_PUBLISHABLE_KEY,
) {
    init {
        require(supabaseUrl.isNotBlank()) { "Missing SUPABASE_URL configuration in local.properties." }
        require(supabasePublishableKey.isNotBlank()) { "Missing SUPABASE_PUBLISHABLE_KEY configuration in local.properties." }
    }

    private val appContext = context.applicationContext
    private val normalizedUrl = normalizeBaseUrl(supabaseUrl)

    val client: SupabaseClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val settings = SharedPreferencesSettings(prefs)
        createSupabaseClient(
            supabaseUrl = normalizedUrl,
            supabaseKey = supabasePublishableKey,
        ) {
            httpEngine = OkHttp.create()
            install(Auth) {
                sessionManager = SettingsSessionManager(settings)
                codeVerifierCache = SettingsCodeVerifierCache(settings)
            }
            install(Postgrest)
            install(Realtime)
        }
    }

    companion object {
        internal const val PREFS_NAME = "everwave_supabase_auth"

        internal fun normalizeBaseUrl(raw: String): String {
            val trimmed = raw.trim()
            val uri = runCatching { java.net.URI(trimmed) }.getOrNull()
            val scheme = uri?.scheme?.takeIf { it.isNotBlank() }
            val authority = uri?.authority?.takeIf { it.isNotBlank() }
            require(scheme != null && authority != null) { "Invalid SUPABASE_URL configuration in local.properties." }
            return "$scheme://$authority"
        }
    }
}
