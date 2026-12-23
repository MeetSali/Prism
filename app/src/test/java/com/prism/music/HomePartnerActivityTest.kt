package com.prism.music

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.everwave.PartnerListeningActivity
import com.prism.music.data.everwave.PartnerPresenceState
import com.prism.music.data.everwave.PrivateSpaceDetails
import com.prism.music.data.everwave.SpaceMemberDetails
import com.prism.music.data.everwave.SpacePresenceUiState
import com.prism.music.data.everwave.SpaceRole
import com.prism.music.data.prefs.AppSettings
import com.prism.music.playback.PlaybackStatus
import com.prism.music.ui.screens.HomePartnerActivityCard
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w320dp-h640dp-mdpi")
class HomePartnerActivityTest {

    @get:Rule
    val compose = createComposeRule()

    private val space = PrivateSpaceDetails(
        id = "s1",
        name = "Our Space",
        members = listOf(
            SpaceMemberDetails("u1", "Alex", null, SpaceRole.CREATOR, isCurrentUser = true),
            SpaceMemberDetails("u2", "Sam", null, SpaceRole.MEMBER, isCurrentUser = false),
        ),
        currentUserRole = SpaceRole.CREATOR,
    )

    @Test
    fun partnerHeaderButtonRendersOnlinePlayingPausedOfflineAndNavigatesOnTap() {
        val state = mutableStateOf(
            SpacePresenceUiState(
                activeSpaceId = "s1",
                isConnected = true,
                partner = PartnerPresenceState(
                    userId = "u2",
                    isOnline = true,
                    sharingListening = true,
                    listening = PartnerListeningActivity(
                        status = PlaybackStatus.PLAYING,
                        videoId = "dQw4w9WgXcQ",
                        title = "Midnight City",
                        artists = listOf("M83"),
                        thumbnailUrl = null,
                        durationMs = 240_000L,
                        positionMs = 30_000L,
                        sentAtMs = 1_700_000_000_000L,
                        sequence = 1L,
                    ),
                ),
            )
        )
        var clicked = 0

        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides AppSettings()) {
                PrismTheme(AppSettings(), artworkColor = null) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Good morning")
                            Text("Alex")
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("P")
                                Spacer(Modifier.width(8.dp))
                                Text("C")
                                Spacer(Modifier.width(8.dp))
                                Text("A")
                            }
                            Spacer(Modifier.height(10.dp))
                            HomePartnerActivityCard(
                                space = space,
                                presenceState = state.value,
                                onClick = { clicked++ },
                            )
                        }
                    }
                }
            }
        }

        compose.waitForIdle()
        compose.onNode(hasTestTag("home:partner_presence")).assertIsDisplayed()
        compose.onNode(hasTestTag("home:partner_online"), useUnmergedTree = true).assertIsDisplayed()
        compose.onNode(hasTestTag("home:partner_playing"), useUnmergedTree = true).assertIsDisplayed()
        compose.onNode(hasText("Midnight City"), useUnmergedTree = true).assertIsDisplayed()
        compose.onNode(hasText("M83"), useUnmergedTree = true).assertIsDisplayed()
        compose.onNode(hasContentDescription("Sam · Playing · Midnight City")).assertIsDisplayed()

        compose.onNode(hasTestTag("home:partner_presence")).performClick()
        assertEquals(1, clicked)

        // Paused -> artwork, title, artist, online dot remain; playing bars disappear
        state.value = state.value.copy(
            partner = state.value.partner?.copy(
                listening = state.value.partner?.listening?.copy(status = PlaybackStatus.PAUSED),
            ),
        )
        compose.waitForIdle()
        compose.onNode(hasTestTag("home:partner_online"), useUnmergedTree = true).assertIsDisplayed()
        compose.onNode(hasText("Midnight City"), useUnmergedTree = true).assertIsDisplayed()
        compose.onNode(hasText("M83"), useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, compose.onAllNodes(hasTestTag("home:partner_playing"), useUnmergedTree = true).fetchSemanticsNodes().size)
        compose.onNode(hasContentDescription("Sam · Paused · Midnight City")).assertIsDisplayed()

        // Missing artist metadata falls back cleanly
        state.value = state.value.copy(
            partner = state.value.partner?.copy(
                listening = state.value.partner?.listening?.copy(
                    title = "A Very Long Song Title That Should Truncate Gracefully",
                    artists = emptyList(),
                ),
            ),
        )
        compose.waitForIdle()
        compose.onNode(hasText("Unknown artist"), useUnmergedTree = true).assertIsDisplayed()

        // Online, not sharing -> compact circular avatar with green online dot and no text
        state.value = state.value.copy(
            partner = state.value.partner?.copy(
                sharingListening = false,
                listening = null,
            ),
        )
        compose.waitForIdle()
        compose.onNode(hasTestTag("home:partner_presence")).assertIsDisplayed()
        compose.onNode(hasTestTag("home:partner_online"), useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, compose.onAllNodes(hasTestTag("home:partner_playing"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(hasText("Listening activity is not shared.")).fetchSemanticsNodes().size)
        compose.onNode(hasContentDescription("Sam · Online")).assertIsDisplayed()

        // Offline -> entire card is hidden
        state.value = state.value.copy(
            partner = state.value.partner?.copy(isOnline = false),
        )
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodes(hasTestTag("home:partner_presence")).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(hasTestTag("home:partner_online"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(hasTestTag("home:partner_playing"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(hasText("Offline")).fetchSemanticsNodes().size)
    }

    @Test
    fun settingsStorePreservesExplicitlySavedFalsePreferences() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PrismApp>()
        val store = app.container.settings
        store.editNow { it.clear() }
        val defaults = store.flow.first()
        assertTrue(defaults.everwaveOnlinePresence)
        assertTrue(defaults.everwaveListeningActivity)

        store.setEverwaveListeningActivity(false)
        val afterListeningOff = store.flow.first { !it.everwaveListeningActivity }
        assertTrue(afterListeningOff.everwaveOnlinePresence)
        assertFalse(afterListeningOff.everwaveListeningActivity)

        store.setEverwaveOnlinePresence(false)
        val afterOnlineOff = store.flow.first { !it.everwaveOnlinePresence }
        assertFalse(afterOnlineOff.everwaveOnlinePresence)
        assertFalse(afterOnlineOff.everwaveListeningActivity)
    }
}
