package com.prism.music.ui.screens.everwave

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.prism.music.R
import com.prism.music.data.everwave.ActiveInvitationStatus
import com.prism.music.data.everwave.CreatedInvitation
import com.prism.music.data.everwave.EverwaveAuthRepository
import com.prism.music.data.everwave.EverwaveAuthState
import com.prism.music.data.everwave.EverwaveErrors
import com.prism.music.data.everwave.EverwaveProfile
import com.prism.music.data.everwave.PrivateSpaceDetails
import com.prism.music.data.everwave.PrivateSpaceRepository
import com.prism.music.tr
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
            _ui.update { it.copy(error = tr(R.string.everwave_private_space_error_credentials)) }
            return
        }
        runAction(tr(R.string.everwave_private_space_error_sign_in)) {
            authRepo.signIn(email, password)
        }
    }

    fun signUp(email: String, password: String, displayName: String) {
        if (email.isBlank() || password.length < 6) {
            _ui.update { it.copy(error = tr(R.string.everwave_private_space_error_sign_up_validation)) }
            return
        }
        runAction(tr(R.string.everwave_private_space_error_create_account)) {
            authRepo.signUp(email, password, displayName)
            if (authRepo.authState.value is EverwaveAuthState.AwaitingEmailConfirmation) {
                _ui.update {
                    it.copy(statusMessage = tr(R.string.everwave_private_space_status_confirm_email))
                }
            }
        }
    }

    fun signOut() {
        runAction(tr(R.string.everwave_private_space_error_sign_out)) {
            authRepo.signOut()
            _ui.update {
                it.copy(
                    profile = null,
                    space = null,
                    activeInvitation = ActiveInvitationStatus(hasActive = false),
                    generatedInvitation = null,
                    statusMessage = tr(R.string.everwave_private_space_status_signed_out),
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
                        error = EverwaveErrors.friendlyMessage(err, tr(R.string.everwave_shared_playlist_error_load_space)),
                    )
                }
            }
        }
    }

    fun updateDisplayName(name: String) {
        val clean = name.trim()
        if (clean.isEmpty() || clean.length > EverwaveErrors.MAX_DISPLAY_NAME) {
            _ui.update {
                it.copy(error = tr(R.string.everwave_private_space_error_display_name_length, EverwaveErrors.MAX_DISPLAY_NAME))
            }
            return
        }
        runAction(tr(R.string.everwave_private_space_error_update_display_name)) {
            val updated = spaceRepo.updateDisplayName(clean)
            val space = spaceRepo.fetchCurrentSpace()
            _ui.update {
                it.copy(
                    profile = updated,
                    space = space ?: it.space,
                    statusMessage = tr(R.string.everwave_private_space_status_display_name_updated),
                )
            }
        }
    }

    fun createSpace(name: String) {
        val trimmed = name.trim()
        if (trimmed.length > EverwaveErrors.MAX_SPACE_NAME) {
            _ui.update { it.copy(error = tr(R.string.everwave_private_space_error_space_name_length, EverwaveErrors.MAX_SPACE_NAME)) }
            return
        }
        runAction(tr(R.string.everwave_private_space_error_create_space)) {
            val space = spaceRepo.createSpace(trimmed.ifEmpty { null })
            _ui.update {
                it.copy(
                    space = space,
                    activeInvitation = ActiveInvitationStatus(hasActive = false),
                    generatedInvitation = null,
                    backgroundSetupPromptPending = space != null,
                    statusMessage = tr(R.string.everwave_private_space_status_space_created),
                )
            }
        }
    }

    fun redeemInvitation(token: String) {
        if (token.isBlank()) {
            _ui.update { it.copy(error = tr(R.string.everwave_private_space_error_empty_token)) }
            return
        }
        runAction(tr(R.string.everwave_private_space_error_join_space)) {
            val space = spaceRepo.redeemInvitation(token)
            _ui.update {
                it.copy(
                    space = space,
                    activeInvitation = ActiveInvitationStatus(hasActive = false),
                    generatedInvitation = null,
                    backgroundSetupPromptPending = space != null,
                    statusMessage = tr(R.string.everwave_private_space_status_joined_space),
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
            _ui.update { it.copy(error = tr(R.string.everwave_private_space_error_creator_only_create_invite)) }
            return
        }
        runAction(tr(R.string.everwave_private_space_error_create_invite)) {
            val created = spaceRepo.createInvitation(ttlMinutes)
            val active = spaceRepo.getActiveInvitation()
            _ui.update {
                it.copy(
                    generatedInvitation = created,
                    activeInvitation = active,
                    statusMessage = tr(R.string.everwave_private_space_status_invite_created),
                )
            }
        }
    }

    fun revokeInvitation() {
        if (_ui.value.space?.isCreator != true) {
            _ui.update { it.copy(error = tr(R.string.everwave_private_space_error_creator_only_revoke_invite)) }
            return
        }
        runAction(tr(R.string.everwave_private_space_error_revoke_invite)) {
            spaceRepo.revokeInvitation()
            val active = spaceRepo.getActiveInvitation()
            _ui.update {
                it.copy(
                    generatedInvitation = null,
                    activeInvitation = active,
                    statusMessage = tr(R.string.everwave_private_space_status_invite_revoked),
                )
            }
        }
    }

    fun leaveSpace() {
        runAction(tr(R.string.everwave_private_space_error_leave_space)) {
            spaceRepo.leaveSpace()
            val space = spaceRepo.fetchCurrentSpace()
            _ui.update {
                it.copy(
                    space = space,
                    activeInvitation = ActiveInvitationStatus(hasActive = false),
                    generatedInvitation = null,
                    statusMessage = tr(R.string.everwave_private_space_status_left_space),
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
