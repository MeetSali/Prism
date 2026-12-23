package com.prism.music.data.everwave

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.auth.status.SessionStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

sealed interface EverwaveAuthState {
    data object Loading : EverwaveAuthState
    data object SignedOut : EverwaveAuthState
    data class AwaitingEmailConfirmation(val email: String) : EverwaveAuthState
    data class SignedIn(val userId: String, val email: String?) : EverwaveAuthState
}

interface EverwaveAuthRepository {
    val authState: StateFlow<EverwaveAuthState>
    suspend fun signUp(email: String, password: String, displayName: String? = null)
    suspend fun signIn(email: String, password: String)
    suspend fun signOut()
    suspend fun refreshSession()
}

class SupabaseEverwaveAuthRepository(
    private val client: SupabaseClient,
    scope: CoroutineScope,
) : EverwaveAuthRepository {

    private val _authState = MutableStateFlow<EverwaveAuthState>(EverwaveAuthState.Loading)
    override val authState: StateFlow<EverwaveAuthState> = _authState.asStateFlow()

    @Volatile
    private var pendingConfirmationEmail: String? = null

    init {
        scope.launch {
            client.auth.sessionStatus.collect { status ->
                _authState.value = when (status) {
                    is SessionStatus.Initializing -> EverwaveAuthState.Loading
                    is SessionStatus.Authenticated -> {
                        pendingConfirmationEmail = null
                        val user = status.session.user
                        EverwaveAuthState.SignedIn(
                            userId = user?.id.orEmpty(),
                            email = user?.email,
                        )
                    }
                    is SessionStatus.NotAuthenticated,
                    is SessionStatus.RefreshFailure,
                    -> {
                        val pending = pendingConfirmationEmail
                        if (pending != null) EverwaveAuthState.AwaitingEmailConfirmation(pending)
                        else EverwaveAuthState.SignedOut
                    }
                }
            }
        }
    }

    override suspend fun signUp(email: String, password: String, displayName: String?) {
        val cleanEmail = email.trim()
        val cleanName = displayName?.trim()?.take(EverwaveErrors.MAX_DISPLAY_NAME).orEmpty()
        client.auth.signUpWith(Email) {
            this.email = cleanEmail
            this.password = password
            if (cleanName.isNotEmpty()) {
                data = buildJsonObject { put("display_name", cleanName) }
            }
        }
        val session = client.auth.currentSessionOrNull()
        if (session == null) {
            pendingConfirmationEmail = cleanEmail
            _authState.value = EverwaveAuthState.AwaitingEmailConfirmation(cleanEmail)
        } else {
            pendingConfirmationEmail = null
            _authState.value = EverwaveAuthState.SignedIn(
                userId = session.user?.id.orEmpty(),
                email = session.user?.email ?: cleanEmail,
            )
        }
    }

    override suspend fun signIn(email: String, password: String) {
        pendingConfirmationEmail = null
        client.auth.signInWith(Email) {
            this.email = email.trim()
            this.password = password
        }
    }

    override suspend fun signOut() {
        pendingConfirmationEmail = null
        runCatching { client.auth.signOut() }
        _authState.value = EverwaveAuthState.SignedOut
    }

    override suspend fun refreshSession() {
        client.auth.refreshCurrentSession()
    }
}
