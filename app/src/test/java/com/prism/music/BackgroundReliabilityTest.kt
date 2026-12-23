package com.prism.music

import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.everwave.ActiveInvitationStatus
import com.prism.music.data.everwave.BackgroundReliabilityHelper
import com.prism.music.data.everwave.BackgroundSetupStatus
import com.prism.music.data.everwave.CreatedInvitation
import com.prism.music.data.everwave.DeviceFamily
import com.prism.music.data.everwave.DeviceGuidanceInfo
import com.prism.music.data.everwave.EverwaveAuthRepository
import com.prism.music.data.everwave.EverwaveAuthState
import com.prism.music.data.everwave.EverwaveProfile
import com.prism.music.data.everwave.PrivateSpaceDetails
import com.prism.music.data.everwave.PrivateSpaceRepository
import com.prism.music.data.everwave.SpaceMemberDetails
import com.prism.music.data.everwave.SpaceRole
import com.prism.music.data.everwave.SystemReliabilityStatus
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.screens.everwave.BackgroundReliabilityContent
import com.prism.music.ui.screens.everwave.PrivateSpaceViewModel
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
@Config(qualifiers = "w400dp-h1400dp-xxhdpi")
class BackgroundReliabilityTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun deviceDetectionClassifiesXiaomiRedmiPocoSamsungAndGeneric() {
        assertEquals(DeviceFamily.XIAOMI_FAMILY, BackgroundReliabilityHelper.detectDevice("Xiaomi", "Xiaomi", "2312", 34).family)
        assertEquals(DeviceFamily.XIAOMI_FAMILY, BackgroundReliabilityHelper.detectDevice("Xiaomi", "Redmi", "Redmi Note 13", 34).family)
        assertEquals(DeviceFamily.XIAOMI_FAMILY, BackgroundReliabilityHelper.detectDevice("POCO", "POCO", "X6 Pro", 34).family)
        assertEquals(DeviceFamily.SAMSUNG, BackgroundReliabilityHelper.detectDevice("samsung", "samsung", "SM-S928B", 34).family)
        assertEquals(DeviceFamily.GENERIC_ANDROID, BackgroundReliabilityHelper.detectDevice("Google", "google", "Pixel 8", 35).family)
    }

    @Test
    fun unresolvableSettingsIntentReturnsFalseWithoutCrashing() {
        val app = ApplicationProvider.getApplicationContext<PrismApp>()
        val bogus = Intent("com.example.NON_EXISTENT_SETTINGS_ACTION")
        val launched = BackgroundReliabilityHelper.tryStartFirstResolvable(app, listOf(bogus))
        assertFalse(launched)
    }

    @Test
    fun onboardingIntroSkipAndCompleteTransitionsWorkAndShowOemGuidance() {
        val updates = mutableListOf<BackgroundSetupStatus>()
        var closed = 0
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                BackgroundReliabilityContent(
                    bottomPadding = 0.dp,
                    device = DeviceGuidanceInfo(DeviceFamily.XIAOMI_FAMILY, "Xiaomi", "Redmi", "Note 13", 34),
                    systemStatus = SystemReliabilityStatus(isIgnoringBatteryOptimizations = false, isBackgroundDataRestricted = false),
                    setupStatus = BackgroundSetupStatus.NOT_STARTED,
                    savedDeviceKey = "",
                    startInIntro = true,
                    onOpenBatterySettings = { false },
                    onOpenManufacturerSettings = { true },
                    onOpenBackgroundDataSettings = { true },
                    onUpdateStatus = { updates += it },
                    onClose = { closed++ },
                )
            }
        }

        compose.waitForIdle()
        compose.onNode(hasText("Stay connected with each other")).assertIsDisplayed()
        compose.onNode(hasText("Set up now")).performClick()
        compose.waitForIdle()

        assertEquals(listOf(BackgroundSetupStatus.IN_PROGRESS), updates)
        compose.onNode(hasTestTag("everwave:bg_oem_xiaomi")).assertIsDisplayed()
        compose.onNode(hasText("Open battery settings")).performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Could not open that settings screen automatically. Please open your device Settings manually.")).assertIsDisplayed()

        compose.onNode(hasText("Mark setup complete")).performClick()
        assertEquals(BackgroundSetupStatus.COMPLETED, updates.last())
        assertEquals(1, closed)
    }

    @Test
    fun onboardingSkipFromIntroPersistsSkippedAndCloses() {
        val updates = mutableListOf<BackgroundSetupStatus>()
        var closed = 0
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                BackgroundReliabilityContent(
                    bottomPadding = 0.dp,
                    device = DeviceGuidanceInfo(DeviceFamily.SAMSUNG, "samsung", "samsung", "S24", 34),
                    systemStatus = SystemReliabilityStatus(isIgnoringBatteryOptimizations = true, isBackgroundDataRestricted = false),
                    setupStatus = BackgroundSetupStatus.NOT_STARTED,
                    savedDeviceKey = "",
                    startInIntro = true,
                    onOpenBatterySettings = { true },
                    onOpenManufacturerSettings = { true },
                    onOpenBackgroundDataSettings = { true },
                    onUpdateStatus = { updates += it },
                    onClose = { closed++ },
                )
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("Skip for now")).performClick()
        assertEquals(listOf(BackgroundSetupStatus.SKIPPED), updates)
        assertEquals(1, closed)
    }

    @Test
    fun settingsStorePersistsBackgroundSetupStatusAndDeviceKey() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PrismApp>()
        val store = app.container.settings
        store.editNow { it.clear() }
        assertEquals(BackgroundSetupStatus.NOT_STARTED, store.flow.first().everwaveBgSetupStatus)

        store.setEverwaveBackgroundSetup(BackgroundSetupStatus.SKIPPED, "xiaomi|34")
        val skipped = store.flow.first { it.everwaveBgSetupStatus == BackgroundSetupStatus.SKIPPED }
        assertEquals("xiaomi|34", skipped.everwaveBgSetupDeviceKey)

        store.setEverwaveBackgroundSetup(BackgroundSetupStatus.COMPLETED, "samsung|35")
        val completed = store.flow.first { it.everwaveBgSetupStatus == BackgroundSetupStatus.COMPLETED }
        assertEquals("samsung|35", completed.everwaveBgSetupDeviceKey)
    }

    @Test
    fun viewModelFlagsBackgroundSetupPromptOnCreateAndJoinOnce() = runBlocking {
        val space = PrivateSpaceDetails(
            id = "s1",
            name = "Our Space",
            members = listOf(SpaceMemberDetails("u1", "Alex", null, SpaceRole.CREATOR, isCurrentUser = true)),
            currentUserRole = SpaceRole.CREATOR,
        )
        val auth = object : EverwaveAuthRepository {
            override val authState: StateFlow<EverwaveAuthState> =
                MutableStateFlow(EverwaveAuthState.SignedIn("u1", "alex@example.com"))
            override suspend fun signUp(email: String, password: String, displayName: String?) = Unit
            override suspend fun signIn(email: String, password: String) = Unit
            override suspend fun signOut() = Unit
            override suspend fun refreshSession() = Unit
        }
        val repo = object : PrivateSpaceRepository {
            private val _space = MutableStateFlow<PrivateSpaceDetails?>(null)
            override val currentSpace: StateFlow<PrivateSpaceDetails?> = _space
            override suspend fun fetchProfile() = EverwaveProfile("u1", "Alex")
            override suspend fun updateDisplayName(displayName: String) = EverwaveProfile("u1", displayName)
            override suspend fun fetchCurrentSpace() = _space.value
            override suspend fun createSpace(name: String?) = space.also { _space.value = it }
            override suspend fun redeemInvitation(token: String) = space.also { _space.value = it }
            override suspend fun createInvitation(ttlMinutes: Int) = CreatedInvitation("tok", "2026-12-31T00:00:00Z")
            override suspend fun getActiveInvitation() = ActiveInvitationStatus(false, null)
            override suspend fun revokeInvitation() = true
            override suspend fun leaveSpace() { _space.value = null }
        }
        val vm = PrivateSpaceViewModel(auth, repo)
        vm.createSpace("Our Space")
        assertTrue(vm.ui.first { it.space != null }.backgroundSetupPromptPending)
        vm.consumeBackgroundSetupPrompt()
        assertFalse(vm.ui.value.backgroundSetupPromptPending)

        vm.redeemInvitation("tok")
        assertTrue(vm.ui.first { it.backgroundSetupPromptPending }.backgroundSetupPromptPending)
    }

    @Test
    fun verifiedBatteryAndDataAutoCompleteWhileOemRemainsManualAndRefreshUpdatesState() {
        val systemStatus = androidx.compose.runtime.mutableStateOf(
            SystemReliabilityStatus(
                isIgnoringBatteryOptimizations = true,
                isBackgroundDataRestricted = false,
            )
        )
        val setupStatus = androidx.compose.runtime.mutableStateOf(BackgroundSetupStatus.NOT_STARTED)

        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                BackgroundReliabilityContent(
                    bottomPadding = 0.dp,
                    device = DeviceGuidanceInfo(DeviceFamily.XIAOMI_FAMILY, "Xiaomi", "Redmi", "Note 13", 34),
                    systemStatus = systemStatus.value,
                    setupStatus = setupStatus.value,
                    savedDeviceKey = "",
                    startInIntro = false,
                    onOpenBatterySettings = { true },
                    onOpenManufacturerSettings = { true },
                    onOpenBackgroundDataSettings = { true },
                    onUpdateStatus = { setupStatus.value = it },
                    onClose = {},
                )
            }
        }

        compose.waitForIdle()
        // Both verifiable steps auto-completed without showing Settings actions
        compose.onNode(hasText("Completed (Verified) · Battery optimization is already unrestricted.")).assertIsDisplayed()
        compose.onNode(hasText("Completed (Verified) · Background data is already allowed.")).assertIsDisplayed()
        assertEquals(0, compose.onAllNodes(hasText("Open battery settings")).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(hasText("Open data usage settings")).fetchSemanticsNodes().size)

        // OEM step still requires manual confirmation -> overall status is NOT Completed yet
        compose.onNode(hasText("Manual check needed · Manufacturer settings cannot be verified automatically.")).assertIsDisplayed()
        compose.onNode(hasText("Open background settings")).assertIsDisplayed()
        compose.onNode(hasText("Status: 2/2 verified · Confirm manufacturer step below")).assertIsDisplayed()

        // User confirms completion
        compose.onNode(hasText("Mark setup complete")).performClick()
        compose.waitForIdle()
        assertEquals(BackgroundSetupStatus.COMPLETED, setupStatus.value)
        compose.onNode(hasText("Status: Completed (2/2 verified + manual check confirmed)")).assertIsDisplayed()

        // Returning from Settings when battery optimization was re-enabled -> reflects disabled state
        systemStatus.value = SystemReliabilityStatus(
            isIgnoringBatteryOptimizations = false,
            isBackgroundDataRestricted = true,
        )
        compose.waitForIdle()
        compose.onNode(hasText("Status: Action needed · A verified setting is disabled (0/2 verified)")).assertIsDisplayed()
        compose.onNode(hasText("Open battery settings")).assertIsDisplayed()
        compose.onNode(hasText("Open data usage settings")).assertIsDisplayed()
    }
}
