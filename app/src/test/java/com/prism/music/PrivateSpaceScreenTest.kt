package com.prism.music

import android.content.ClipboardManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.everwave.ActiveInvitationStatus
import com.prism.music.data.everwave.CreatedInvitation
import com.prism.music.data.everwave.EverwaveAuthRepository
import com.prism.music.data.everwave.EverwaveAuthState
import com.prism.music.data.everwave.EverwaveProfile
import com.prism.music.data.everwave.PrivateSpaceDetails
import com.prism.music.data.everwave.PrivateSpaceRepository
import com.prism.music.data.everwave.SpaceMemberDetails
import com.prism.music.data.everwave.SpaceRole
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.screens.everwave.EverwaveOnboardingScreen
import com.prism.music.ui.screens.everwave.PrivateSpaceContent
import com.prism.music.ui.screens.everwave.PrivateSpaceViewModel
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h1400dp-xxhdpi")
class PrivateSpaceScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private class FakeAuth(initial: EverwaveAuthState) : EverwaveAuthRepository {
        private val _state = MutableStateFlow(initial)
        override val authState: StateFlow<EverwaveAuthState> = _state
        override suspend fun signUp(email: String, password: String, displayName: String?) = Unit
        override suspend fun signIn(email: String, password: String) = Unit
        override suspend fun signOut() { _state.value = EverwaveAuthState.SignedOut }
        override suspend fun refreshSession() = Unit
    }

    private class FakeSpaceRepo(
        var space: PrivateSpaceDetails? = null,
    ) : PrivateSpaceRepository {
        override suspend fun fetchProfile() = EverwaveProfile("u1", "Alex")
        override suspend fun updateDisplayName(displayName: String) = EverwaveProfile("u1", displayName)
        override suspend fun fetchCurrentSpace() = space
        override suspend fun createSpace(name: String?) = space
        override suspend fun redeemInvitation(token: String) = space
        override suspend fun createInvitation(ttlMinutes: Int) = CreatedInvitation("0123456789abcdef0123456789abcdef", "2026-12-21T19:00:00Z")
        override suspend fun getActiveInvitation() = ActiveInvitationStatus(false, null)
        override suspend fun revokeInvitation() = true
        override suspend fun leaveSpace() { space = null }
    }

    private fun renderSpace(vm: PrivateSpaceViewModel) {
        compose.setContent {
            val nav = Navigator(rememberNavController(), openPlayer = {})
            PrismTheme(AppSettings(), artworkColor = null) {
                CompositionLocalProvider(LocalAppSettings provides AppSettings(), LocalNavigator provides nav) {
                    PrivateSpaceContent(vm = vm, bottomPadding = 0.dp)
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun signedOutShowsActualAuthControls() {
        val vm = PrivateSpaceViewModel(FakeAuth(EverwaveAuthState.SignedOut), FakeSpaceRepo())
        renderSpace(vm)
        compose.onNode(hasTestTag("everwave:auth")).assertIsDisplayed()
        compose.onNode(hasText("Sign in to Everwave")).assertIsDisplayed()
        compose.onNode(hasText("Email")).assertIsDisplayed()
        compose.onNode(hasText("Password")).assertIsDisplayed()
    }

    @Test
    fun signedInWithoutSpaceShowsAccountAndCreateOrJoinControls() {
        val vm = PrivateSpaceViewModel(
            FakeAuth(EverwaveAuthState.SignedIn("u1", "alex@example.com")),
            FakeSpaceRepo(space = null),
        )
        renderSpace(vm)
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("everwave:no_space")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasTestTag("everwave:account")).assertIsDisplayed()
        compose.onNode(hasText("alex@example.com")).assertIsDisplayed()
        compose.onNode(hasText("Create Private Space")).assertIsDisplayed()
        compose.onNode(hasText("Join Private Space")).assertIsDisplayed()
    }

    @Test
    fun signedInCreatorSeesSpaceDetailsAndInvitationControls() {
        val space = PrivateSpaceDetails(
            id = "s1",
            name = "Our Space",
            members = listOf(SpaceMemberDetails("u1", "Alex", null, SpaceRole.CREATOR, true)),
            currentUserRole = SpaceRole.CREATOR,
        )
        val vm = PrivateSpaceViewModel(
            FakeAuth(EverwaveAuthState.SignedIn("u1", "alex@example.com")),
            FakeSpaceRepo(space = space),
        )
        renderSpace(vm)
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("everwave:space")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Our Space")).assertIsDisplayed()
        compose.onNode(hasText("Generate invitation")).assertIsDisplayed()
        // Copy action must not be available before a token is generated
        assertEquals(0, compose.onAllNodes(hasText("Copy invitation code")).fetchSemanticsNodes().size)

        // Generate token and verify direct copy copies ONLY the raw 32-char token + shows confirmation
        compose.onNode(hasText("Generate invitation")).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Copy invitation code")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("0123456789abcdef0123456789abcdef")).assertIsDisplayed()
        compose.onNode(hasText("Share invitation token")).assertIsDisplayed()
        compose.onNode(hasText("Copy invitation code")).performClick()
        compose.waitForIdle()

        val clipboard = ApplicationProvider.getApplicationContext<android.app.Application>()
            .getSystemService(ClipboardManager::class.java)
        assertEquals("0123456789abcdef0123456789abcdef", clipboard?.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals("Invitation code copied", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun signedInMemberSeesSpaceDetailsWithoutInvitationControls() {
        val space = PrivateSpaceDetails(
            id = "s1",
            name = "Partner Space",
            members = listOf(
                SpaceMemberDetails("u2", "Sam", null, SpaceRole.CREATOR, false),
                SpaceMemberDetails("u1", "Alex", null, SpaceRole.MEMBER, true),
            ),
            currentUserRole = SpaceRole.MEMBER,
        )
        val vm = PrivateSpaceViewModel(
            FakeAuth(EverwaveAuthState.SignedIn("u1", "alex@example.com")),
            FakeSpaceRepo(space = space),
        )
        renderSpace(vm)
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("everwave:space")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Partner Space")).assertIsDisplayed()
        assertEquals(0, compose.onAllNodes(hasTestTag("everwave:invitations")).fetchSemanticsNodes().size)
    }

    @Test
    fun onboardingScreenExposesCreateSignInAndSkipActions() {
        var clicked = ""
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                EverwaveOnboardingScreen(
                    onCreateAccount = { clicked = "create" },
                    onSignIn = { clicked = "signin" },
                    onSkip = { clicked = "skip" },
                )
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("Everwave Private Spaces")).assertIsDisplayed()
        compose.onNode(hasText("Create Everwave account")).performClick()
        assertEquals("create", clicked)
        compose.onNode(hasText("Sign in")).performClick()
        assertEquals("signin", clicked)
        compose.onNode(hasText("Skip for now")).performClick()
        assertEquals("skip", clicked)
    }
}
