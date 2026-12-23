package com.prism.music.data.everwave

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.postgrest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

interface PrivateSpaceRepository {
    val currentSpace: StateFlow<PrivateSpaceDetails?>
    suspend fun fetchProfile(): EverwaveProfile?
    suspend fun updateDisplayName(displayName: String): EverwaveProfile
    suspend fun fetchCurrentSpace(): PrivateSpaceDetails?
    suspend fun createSpace(name: String?): PrivateSpaceDetails?
    suspend fun redeemInvitation(token: String): PrivateSpaceDetails?
    suspend fun createInvitation(ttlMinutes: Int = 15): CreatedInvitation
    suspend fun getActiveInvitation(): ActiveInvitationStatus
    suspend fun revokeInvitation(): Boolean
    suspend fun leaveSpace()
    fun clearSpace() {}
}

class SupabasePrivateSpaceRepository(
    private val client: SupabaseClient,
) : PrivateSpaceRepository {

    private val _currentSpace = MutableStateFlow<PrivateSpaceDetails?>(null)
    override val currentSpace: StateFlow<PrivateSpaceDetails?> = _currentSpace.asStateFlow()

    private fun requireUserId(): String =
        client.auth.currentUserOrNull()?.id ?: throw IllegalStateException("not_authenticated")

    override suspend fun fetchProfile(): EverwaveProfile? {
        val userId = requireUserId()
        return client.postgrest.from("profiles")
            .select { filter { eq("id", userId) } }
            .decodeSingleOrNull<EverwaveProfile>()
    }

    override suspend fun updateDisplayName(displayName: String): EverwaveProfile {
        val userId = requireUserId()
        val clean = displayName.trim()
        require(clean.isNotEmpty() && clean.length <= EverwaveErrors.MAX_DISPLAY_NAME) {
            "Display name must be between 1 and ${EverwaveErrors.MAX_DISPLAY_NAME} characters."
        }
        return client.postgrest.from("profiles")
            .update({ set("display_name", clean) }) {
                filter { eq("id", userId) }
                select()
            }
            .decodeSingle<EverwaveProfile>()
    }

    override suspend fun fetchCurrentSpace(): PrivateSpaceDetails? {
        val userId = requireUserId()
        val myMembership = client.postgrest.from("space_members")
            .select { filter { eq("user_id", userId) } }
            .decodeSingleOrNull<SpaceMemberRow>()
        if (myMembership == null) {
            _currentSpace.value = null
            return null
        }

        val space = client.postgrest.from("private_spaces")
            .select { filter { eq("id", myMembership.spaceId) } }
            .decodeSingleOrNull<PrivateSpaceRow>()
        if (space == null) {
            _currentSpace.value = null
            return null
        }

        val memberRows = client.postgrest.from("space_members")
            .select { filter { eq("space_id", space.id) } }
            .decodeList<SpaceMemberRow>()

        val profilesById = if (memberRows.isEmpty()) {
            emptyMap()
        } else {
            client.postgrest.from("profiles")
                .select { filter { isIn("id", memberRows.map { it.userId }) } }
                .decodeList<EverwaveProfile>()
                .associateBy { it.id }
        }

        val members = memberRows
            .sortedWith(compareByDescending<SpaceMemberRow> { SpaceRole.parse(it.role) == SpaceRole.CREATOR }.thenBy { it.joinedAt.orEmpty() })
            .map { row ->
                val profile = profilesById[row.userId]
                SpaceMemberDetails(
                    userId = row.userId,
                    displayName = profile?.displayName ?: "Everwave Listener",
                    avatarUrl = profile?.avatarUrl,
                    role = SpaceRole.parse(row.role),
                    isCurrentUser = row.userId == userId,
                )
            }

        val details = PrivateSpaceDetails(
            id = space.id,
            name = space.name,
            members = members,
            currentUserRole = SpaceRole.parse(myMembership.role),
        )
        _currentSpace.value = details
        return details
    }

    override suspend fun createSpace(name: String?): PrivateSpaceDetails? {
        val cleanName = name?.trim()?.takeIf { it.isNotEmpty() }?.take(EverwaveErrors.MAX_SPACE_NAME) ?: "Private Space"
        client.postgrest.rpc(
            "create_private_space",
            buildJsonObject { put("p_name", cleanName) },
        )
        return fetchCurrentSpace()
    }

    override suspend fun redeemInvitation(token: String): PrivateSpaceDetails? {
        val cleanToken = token.trim()
        require(cleanToken.isNotEmpty()) { "invalid_invitation" }
        client.postgrest.rpc(
            "redeem_space_invitation",
            buildJsonObject { put("p_token", cleanToken) },
        )
        return fetchCurrentSpace()
    }

    override suspend fun createInvitation(ttlMinutes: Int): CreatedInvitation {
        val clampedTtl = ttlMinutes.coerceIn(EverwaveErrors.MIN_TTL_MINUTES, EverwaveErrors.MAX_TTL_MINUTES)
        return client.postgrest.rpc(
            "create_space_invitation",
            buildJsonObject { put("p_ttl_minutes", clampedTtl) },
        ).decodeList<CreatedInvitation>().first()
    }

    override suspend fun getActiveInvitation(): ActiveInvitationStatus {
        return client.postgrest.rpc("get_active_space_invitation")
            .decodeList<ActiveInvitationStatus>()
            .firstOrNull()
            ?: ActiveInvitationStatus(hasActive = false, expiresAt = null)
    }

    override suspend fun revokeInvitation(): Boolean {
        return client.postgrest.rpc("revoke_space_invitation").decodeAs<Boolean>()
    }

    override suspend fun leaveSpace() {
        client.postgrest.rpc("leave_private_space")
        _currentSpace.value = null
    }

    override fun clearSpace() {
        _currentSpace.value = null
    }
}
