package com.prism.music.ui.screens.everwave

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.prism.music.data.everwave.ActiveInvitationStatus
import com.prism.music.data.everwave.CreatedInvitation
import com.prism.music.data.everwave.EverwaveAuthRepository
import com.prism.music.data.everwave.EverwaveAuthState
import com.prism.music.data.everwave.EverwaveErrors
import com.prism.music.data.everwave.EverwaveProfile
import com.prism.music.data.everwave.PrivateSpaceDetails
import com.prism.music.data.everwave.PrivateSpaceRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PrivateSpaceUiState(
    val authState: EverwaveAuthState = EverwaveAuthState.Loading,
    val profile: EverwaveProfile? = null,
    val space: PrivateSpaceDetails? = null,
    val activeInvitation: ActiveInvitationStatus = ActiveInvitationStatus(hasActive = false),
    /** Held in memory only for immediate one-time display & sharing; never persisted or logged. */
    val generatedInvitation: CreatedInvitation? = null,
    val busy: Boolean = false,
    val loadingSpace: Boolean = false,
    val backgroundSetupPromptPending: Boolean = false,
    val error: String? = null,
    val statusMessage: String? = null,
)

class PrivateSpaceViewModel(
    private val authRepo: EverwaveAuthRepository,
    private val spaceRepo: PrivateSpaceRepository,
) : ViewModel() {

    private val _ui = MutableStateFlow(PrivateSpaceUiState(authState = authRepo.authState.value))
    val ui: StateFlow<PrivateSpaceUiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            authRepo.authState.collect { auth ->
                _ui.update { state ->
                    if (auth is EverwaveAuthState.SignedIn) {
                        state.copy(authState = auth)
                    } else {
                        state.copy(
                            authState = auth,
                            profile = null,
                            space = null,
                            activeInvitation = ActiveInvitationStatus(hasActive = false),
                            generatedInvitation = null,
                            loadingSpace = false,
                        )
                    }
                }
                if (auth is EverwaveAuthState.SignedIn) {
                    refreshSignedInData()
                }
            }
        }
    }

    fun clearMessages() {
        _ui.update { it.copy(error = null, statusMessage = null) }
    }

    fun signIn(email: String, password: String) {
        if (email.isBlank() || password.isEmpty()) {
            _ui.update { it.copy(error = "Please enter both email and password.") }
            return
        }
        runAction("Could not sign in.") {
            authRepo.signIn(email, password)
        }
    }

    fun signUp(email: String, password: String, displayName: String) {
        if (email.isBlank() || password.length < 6) {
            _ui.update { it.copy(error = "Enter a valid email and a password of at least 6 characters.") }
            return
        }
        runAction("Could not create your Everwave account.") {
            authRepo.signUp(email, password, displayName)
            if (authRepo.authState.value is EverwaveAuthState.AwaitingEmailConfirmation) {
                _ui.update {
                    it.copy(statusMessage = "Check your email to confirm your Everwave account, then sign in.")
                }
            }
        }
    }

    fun signOut() {
        runAction("Could not sign out.") {
            authRepo.signOut()
            _ui.update {
                it.copy(
                    profile = null,
                    space = null,
                    activeInvitation = ActiveInvitationStatus(hasActive = false),
                    generatedInvitation = null,
                    statusMessage = "Signed out of Everwave.",
                )
            }
        }
    }

    fun refreshSignedInData() {
        if (_ui.value.authState !is EverwaveAuthState.SignedIn) return
        viewModelScope.launch {
            _ui.update { it.copy(loadingSpace = true, error = null) }
            runCatching {
                val profile = spaceRepo.fetchProfile()
                val space = spaceRepo.fetchCurrentSpace()
                val active = if (space?.isCreator == true && space.members.size < 2) {
                    spaceRepo.getActiveInvitation()
                } else {
                    ActiveInvitationStatus(hasActive = false)
                }
                Triple(profile, space, active)
            }.onSuccess { (profile, space, active) ->
                _ui.update {
                    it.copy(
                        profile = profile,
                        space = space,
                        activeInvitation = active,
                        loadingSpace = false,
                    )
                }
            }.onFailure { err ->
                _ui.update {
                    it.copy(
                        loadingSpace = false,
                        error = EverwaveErrors.friendlyMessage(err, "Couldn't load your Private Space."),
                    )
                }
            }
        }
    }

    fun updateDisplayName(name: String) {
        val clean = name.trim()
        if (clean.isEmpty() || clean.length > EverwaveErrors.MAX_DISPLAY_NAME) {
            _ui.update {
                it.copy(error = "Display name must be between 1 and ${EverwaveErrors.MAX_DISPLAY_NAME} characters.")
            }
            return
        }
        runAction("Couldn't update display name.") {
            val updated = spaceRepo.updateDisplayName(clean)
            val space = spaceRepo.fetchCurrentSpace()
            _ui.update {
                it.copy(
                    profile = updated,
                    space = space ?: it.space,
                    statusMessage = "Display name updated.",
                )
            }
        }
    }

    fun createSpace(name: String) {
        val trimmed = name.trim()
        if (trimmed.length > EverwaveErrors.MAX_SPACE_NAME) {
            _ui.update { it.copy(error = "Space name must be at most ${EverwaveErrors.MAX_SPACE_NAME} characters.") }
            return
        }
        runAction("Couldn't create Private Space.") {
            val space = spaceRepo.createSpace(trimmed.ifEmpty { null })
            _ui.update {
                it.copy(
                    space = space,
                    activeInvitation = ActiveInvitationStatus(hasActive = false),
                    generatedInvitation = null,
                    backgroundSetupPromptPending = space != null,
                    statusMessage = "Private Space created.",
                )
            }
        }
    }

    fun redeemInvitation(token: String) {
        if (token.isBlank()) {
            _ui.update { it.copy(error = "Paste an invitation token to join a Private Space.") }
            return
        }
        runAction("Couldn't join Private Space.") {
            val space = spaceRepo.redeemInvitation(token)
            _ui.update {
                it.copy(
                    space = space,
                    activeInvitation = ActiveInvitationStatus(hasActive = false),
                    generatedInvitation = null,
                    backgroundSetupPromptPending = space != null,
                    statusMessage = "Joined Private Space.",
                )
            }
        }
    }

    fun consumeBackgroundSetupPrompt() {
        _ui.update { it.copy(backgroundSetupPromptPending = false) }
    }

    fun createInvitation(ttlMinutes: Int) {
        val current = _ui.value.space
        if (current?.isCreator != true) {
            _ui.update { it.copy(error = "Only the space creator can generate invitations.") }
            return
        }
        runAction("Couldn't create invitation.") {
            val created = spaceRepo.createInvitation(ttlMinutes)
            val active = spaceRepo.getActiveInvitation()
            _ui.update {
                it.copy(
                    generatedInvitation = created,
                    activeInvitation = active,
                    statusMessage = "Invitation created. Share it now — it is only shown once.",
                )
            }
        }
    }

    fun revokeInvitation() {
        if (_ui.value.space?.isCreator != true) {
            _ui.update { it.copy(error = "Only the space creator can revoke invitations.") }
            return
        }
        runAction("Couldn't revoke invitation.") {
            spaceRepo.revokeInvitation()
            val active = spaceRepo.getActiveInvitation()
            _ui.update {
                it.copy(
                    generatedInvitation = null,
                    activeInvitation = active,
                    statusMessage = "Active invitation revoked.",
                )
            }
        }
    }

    fun leaveSpace() {
        runAction("Couldn't leave Private Space.") {
            spaceRepo.leaveSpace()
            val space = spaceRepo.fetchCurrentSpace()
            _ui.update {
                it.copy(
                    space = space,
                    activeInvitation = ActiveInvitationStatus(hasActive = false),
                    generatedInvitation = null,
                    statusMessage = "You left the Private Space.",
                )
            }
        }
    }

    private fun runAction(fallbackError: String, block: suspend () -> Unit) {
        if (_ui.value.busy) return
        viewModelScope.launch {
            _ui.update { it.copy(busy = true, error = null, statusMessage = null) }
            runCatching { block() }
                .onFailure { err ->
                    _ui.update { it.copy(error = EverwaveErrors.friendlyMessage(err, fallbackError)) }
                }
            _ui.update { it.copy(busy = false) }
        }
    }

    companion object {
        fun factory(
            authRepo: EverwaveAuthRepository,
            spaceRepo: PrivateSpaceRepository,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                PrivateSpaceViewModel(authRepo, spaceRepo) as T
        }
    }
}
