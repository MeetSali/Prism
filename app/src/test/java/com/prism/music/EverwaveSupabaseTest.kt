package com.prism.music

import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.everwave.EverwaveSupabase
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.realtime.realtime
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EverwaveSupabaseTest {

    private val context get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Test
    fun buildConfigHasSupabaseCredentialsConfigured() {
        assertTrue("SUPABASE_URL must be configured", BuildConfig.SUPABASE_URL.isNotBlank())
        assertTrue("SUPABASE_PUBLISHABLE_KEY must be configured", BuildConfig.SUPABASE_PUBLISHABLE_KEY.isNotBlank())
    }

    @Test(expected = IllegalArgumentException::class)
    fun blankUrlFailsWithConfigurationError() {
        EverwaveSupabase(context, supabaseUrl = "  ", supabasePublishableKey = "sb_publishable_test")
    }

    @Test(expected = IllegalArgumentException::class)
    fun blankKeyFailsWithConfigurationError() {
        EverwaveSupabase(context, supabaseUrl = "https://example.supabase.co", supabasePublishableKey = "")
    }

    @Test
    fun clientInitializesOnceWithAuthInstalled() {
        val wrapper = EverwaveSupabase(
            context = context,
            supabaseUrl = "https://example.supabase.co",
            supabasePublishableKey = "sb_publishable_test",
        )
        val first = wrapper.client
        val second = wrapper.client
        assertSame(first, second)
        // Verifies Auth, Postgrest, and Realtime plugins are installed on the SupabaseClient without performing network I/O.
        first.auth
        first.postgrest
        first.realtime
    }
}
