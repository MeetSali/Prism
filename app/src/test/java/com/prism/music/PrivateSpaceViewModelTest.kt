package com.prism.music

import com.prism.music.data.everwave.ActiveInvitationStatus
import com.prism.music.data.everwave.CreatedInvitation
import com.prism.music.data.everwave.EverwaveAuthRepository
import com.prism.music.data.everwave.EverwaveAuthState
import com.prism.music.data.everwave.EverwaveErrors
import com.prism.music.data.everwave.EverwaveProfile
import com.prism.music.data.everwave.PrivateSpaceDetails
import com.prism.music.data.everwave.PrivateSpaceRepository
import com.prism.music.data.everwave.SpaceMemberDetails
import com.prism.music.data.everwave.SpaceRole
import com.prism.music.ui.screens.everwave.PrivateSpaceViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PrivateSpaceViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeAuthRepo(initial: EverwaveAuthState = EverwaveAuthState.SignedOut) : EverwaveAuthRepository {
        private val _state = MutableStateFlow(initial)
        override val authState: StateFlow<EverwaveAuthState> = _state
        var signInError: Throwable? = null
        var signUpRequiresConfirm = false

        override suspend fun signUp(email: String, password: String, displayName: String?) {
            if (signUpRequiresConfirm) {
                _state.value = EverwaveAuthState.AwaitingEmailConfirmation(email)
            } else {
                _state.value = EverwaveAuthState.SignedIn("user-1", email)
            }
        }

        override suspend fun signIn(email: String, password: String) {
            signInError?.let { throw it }
            _state.value = EverwaveAuthState.SignedIn("user-1", email)
        }

        override suspend fun signOut() {
            _state.value = EverwaveAuthState.SignedOut
        }

        override suspend fun refreshSession() = Unit
    }

    private class FakeSpaceRepo : PrivateSpaceRepository {
        override val currentSpace get() = kotlinx.coroutines.flow.MutableStateFlow(space)
        var profile: EverwaveProfile? = EverwaveProfile("user-1", "Alex")
        var space: PrivateSpaceDetails? = null
        var activeInvite = ActiveInvitationStatus(false, null)
        var redeemError: Throwable? = null
        var lastTtl: Int? = null
        var revokedCalled = false
        var leftCalled = false

        override suspend fun fetchProfile(): EverwaveProfile? = profile

        override suspend fun updateDisplayName(displayName: String): EverwaveProfile {
            val updated = (profile ?: EverwaveProfile("user-1", displayName)).copy(displayName = displayName.trim())
            profile = updated
            return updated
        }

        override suspend fun fetchCurrentSpace(): PrivateSpaceDetails? = space

        override suspend fun createSpace(name: String?): PrivateSpaceDetails? {
            val created = PrivateSpaceDetails(
                id = "space-1",
                name = name ?: "Private Space",
                members = listOf(SpaceMemberDetails("user-1", profile?.displayName ?: "Alex", null, SpaceRole.CREATOR, true)),
                currentUserRole = SpaceRole.CREATOR,
            )
            space = created
            return created
        }

        override suspend fun redeemInvitation(token: String): PrivateSpaceDetails? {
            redeemError?.let { throw it }
            val joined = PrivateSpaceDetails(
                id = "space-2",
                name = "Partner Space",
                members = listOf(
                    SpaceMemberDetails("user-2", "Sam", null, SpaceRole.CREATOR, false),
                    SpaceMemberDetails("user-1", profile?.displayName ?: "Alex", null, SpaceRole.MEMBER, true),
                ),
                currentUserRole = SpaceRole.MEMBER,
            )
            space = joined
            return joined
        }

        override suspend fun createInvitation(ttlMinutes: Int): CreatedInvitation {
            lastTtl = ttlMinutes
            activeInvite = ActiveInvitationStatus(true, "2026-12-21T18:00:00Z")
            return CreatedInvitation("secret-token-once", "2026-12-21T18:00:00Z")
        }

        override suspend fun getActiveInvitation(): ActiveInvitationStatus = activeInvite

        override suspend fun revokeInvitation(): Boolean {
            revokedCalled = true
            activeInvite = ActiveInvitationStatus(false, null)
            return true
        }

        override suspend fun leaveSpace() {
            leftCalled = true
            space = null
            activeInvite = ActiveInvitationStatus(false, null)
        }
    }

    @Test
    fun standaloneSignedOutUserHasNoSpaceAndNoErrors() = runTest {
        val vm = PrivateSpaceViewModel(FakeAuthRepo(EverwaveAuthState.SignedOut), FakeSpaceRepo())
        advanceUntilIdle()
        assertEquals(EverwaveAuthState.SignedOut, vm.ui.value.authState)
        assertNull(vm.ui.value.profile)
        assertNull(vm.ui.value.space)
        assertNull(vm.ui.value.error)
    }

    @Test
    fun signUpRequiringEmailConfirmationUpdatesStateAndMessage() = runTest {
        val auth = FakeAuthRepo().apply { signUpRequiresConfirm = true }
        val vm = PrivateSpaceViewModel(auth, FakeSpaceRepo())
        vm.signUp("alex@example.com", "secret123", "Alex")
        advanceUntilIdle()
        assertEquals(EverwaveAuthState.AwaitingEmailConfirmation("alex@example.com"), vm.ui.value.authState)
        assertTrue(vm.ui.value.statusMessage.orEmpty().contains("confirm", ignoreCase = true))
    }

    @Test
    fun signInErrorSurfacesFriendlyMessage() = runTest {
        val auth = FakeAuthRepo().apply { signInError = IllegalStateException("Invalid login credentials") }
        val vm = PrivateSpaceViewModel(auth, FakeSpaceRepo())
        vm.signIn("alex@example.com", "wrongpass")
        advanceUntilIdle()
        assertEquals("Incorrect email or password.", vm.ui.value.error)
    }

    @Test
    fun profileDisplayNameRejectsOver40CharsAndUpdatesValidName() = runTest {
        val vm = PrivateSpaceViewModel(FakeAuthRepo(EverwaveAuthState.SignedIn("user-1", "alex@example.com")), FakeSpaceRepo())
        advanceUntilIdle()

        vm.updateDisplayName("A".repeat(41))
        advanceUntilIdle()
        assertTrue(vm.ui.value.error.orEmpty().contains("40"))

        vm.updateDisplayName("  Alex M  ")
        advanceUntilIdle()
        assertNull(vm.ui.value.error)
        assertEquals("Alex M", vm.ui.value.profile?.displayName)
    }

    @Test
    fun createSpaceAndGenerateAndRevokeInvitationForCreator() = runTest {
        val spaceRepo = FakeSpaceRepo()
        val vm = PrivateSpaceViewModel(FakeAuthRepo(EverwaveAuthState.SignedIn("user-1", "alex@example.com")), spaceRepo)
        advanceUntilIdle()

        vm.createSpace("Our Space")
        advanceUntilIdle()
        assertEquals("Our Space", vm.ui.value.space?.name)
        assertTrue(vm.ui.value.space?.isCreator == true)

        vm.createInvitation(30)
        advanceUntilIdle()
        assertEquals(30, spaceRepo.lastTtl)
        assertEquals("secret-token-once", vm.ui.value.generatedInvitation?.token)
        assertTrue(vm.ui.value.activeInvitation.hasActive)

        vm.revokeInvitation()
        advanceUntilIdle()
        assertTrue(spaceRepo.revokedCalled)
        assertNull(vm.ui.value.generatedInvitation)
        assertFalse(vm.ui.value.activeInvitation.hasActive)
    }

    @Test
    fun nonCreatorCannotGenerateOrRevokeInvitations() = runTest {
        val spaceRepo = FakeSpaceRepo()
        val vm = PrivateSpaceViewModel(FakeAuthRepo(EverwaveAuthState.SignedIn("user-1", "alex@example.com")), spaceRepo)
        advanceUntilIdle()

        vm.redeemInvitation("valid-token")
        advanceUntilIdle()
        assertEquals(SpaceRole.MEMBER, vm.ui.value.space?.currentUserRole)
        assertFalse(vm.ui.value.space?.isCreator == true)

        vm.createInvitation(15)
        advanceUntilIdle()
        assertTrue(vm.ui.value.error.orEmpty().contains("creator", ignoreCase = true))
        assertNull(spaceRepo.lastTtl)

        vm.revokeInvitation()
        advanceUntilIdle()
        assertFalse(spaceRepo.revokedCalled)
    }

    @Test
    fun joinErrorsMapCleanlyAndLeaveClearsSpaceState() = runTest {
        val spaceRepo = FakeSpaceRepo().apply { redeemError = IllegalStateException("invitation_expired") }
        val vm = PrivateSpaceViewModel(FakeAuthRepo(EverwaveAuthState.SignedIn("user-1", "alex@example.com")), spaceRepo)
        advanceUntilIdle()

        vm.redeemInvitation("expired-tok")
        advanceUntilIdle()
        assertEquals("That invitation has expired. Ask your partner for a new one.", vm.ui.value.error)

        spaceRepo.redeemError = null
        vm.redeemInvitation("good-tok")
        advanceUntilIdle()
        assertEquals("Partner Space", vm.ui.value.space?.name)

        vm.leaveSpace()
        advanceUntilIdle()
        assertTrue(spaceRepo.leftCalled)
        assertNull(vm.ui.value.space)
    }

    @Test
    fun errorMapperHandlesAllInvitationAndAuthErrors() {
        assertEquals("That invitation token is invalid.", EverwaveErrors.friendlyMessage(RuntimeException("invalid_invitation"), "x"))
        assertEquals("That invitation was revoked by the space creator.", EverwaveErrors.friendlyMessage(RuntimeException("invitation_revoked"), "x"))
        assertEquals("That invitation has already been used.", EverwaveErrors.friendlyMessage(RuntimeException("invitation_already_used"), "x"))
        assertEquals("This Private Space already has two members.", EverwaveErrors.friendlyMessage(RuntimeException("private_space_full"), "x"))
        assertEquals("You already belong to a Private Space.", EverwaveErrors.friendlyMessage(RuntimeException("already_in_space"), "x"))
        assertEquals("Please confirm your email address before signing in.", EverwaveErrors.friendlyMessage(RuntimeException("Email not confirmed"), "x"))
    }
}
