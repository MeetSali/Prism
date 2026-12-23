package com.prism.music.data.everwave

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Row from `public.profiles` (RLS-protected: self or current space partner). */
@Serializable
data class EverwaveProfile(
    val id: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

/** Row from `public.private_spaces` (RLS-protected: current space members only). */
@Serializable
data class PrivateSpaceRow(
    val id: String,
    val name: String,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

/** Row from `public.space_members` (RLS-protected: current space members only). */
@Serializable
data class SpaceMemberRow(
    @SerialName("space_id") val spaceId: String,
    @SerialName("user_id") val userId: String,
    val role: String,
    @SerialName("joined_at") val joinedAt: String? = null,
)

/** Returned once by `create_space_invitation`; never persisted or logged. */
@Serializable
data class CreatedInvitation(
    val token: String,
    @SerialName("expires_at") val expiresAt: String,
)

/** Returned by `get_active_space_invitation` (creator-only metadata, never exposes token or hash). */
@Serializable
data class ActiveInvitationStatus(
    @SerialName("has_active") val hasActive: Boolean,
    @SerialName("expires_at") val expiresAt: String? = null,
)

/** Combined UI-ready member info built from `space_members` + `profiles`. */
data class SpaceMemberDetails(
    val userId: String,
    val displayName: String,
    val avatarUrl: String?,
    val role: SpaceRole,
    val isCurrentUser: Boolean,
)

enum class SpaceRole {
    CREATOR,
    MEMBER;

    companion object {
        fun parse(raw: String): SpaceRole = if (raw.equals("creator", ignoreCase = true)) CREATOR else MEMBER
    }
}

/** Combined UI-ready Private Space details for an authenticated member. */
data class PrivateSpaceDetails(
    val id: String,
    val name: String,
    val members: List<SpaceMemberDetails>,
    val currentUserRole: SpaceRole,
) {
    val isCreator: Boolean get() = currentUserRole == SpaceRole.CREATOR
}

/** Maps Supabase Auth / PostgREST errors to clear, user-facing messages. */
object EverwaveErrors {
    const val MAX_DISPLAY_NAME = 40
    const val MAX_SPACE_NAME = 50
    const val MIN_TTL_MINUTES = 5
    const val MAX_TTL_MINUTES = 60

    fun friendlyMessage(error: Throwable, fallback: String): String {
        val raw = error.message.orEmpty()
        val lower = raw.lowercase()
        return when {
            "not_authenticated" in lower || "jwt expired" in lower || "invalid jwt" in lower ->
                "Your Everwave session expired. Please sign in again."
            "invalid login credentials" in lower ->
                "Incorrect email or password."
            "email not confirmed" in lower ->
                "Please confirm your email address before signing in."
            "user already registered" in lower || "already been registered" in lower ->
                "An Everwave account with this email already exists."
            "password should be at least" in lower ->
                "Password must be at least 6 characters."
            "unable to validate email" in lower || "invalid email" in lower ->
                "Please enter a valid email address."
            "invalid_invitation" in lower ->
                "That invitation token is invalid."
            "invitation_expired" in lower ->
                "That invitation has expired. Ask your partner for a new one."
            "invitation_revoked" in lower ->
                "That invitation was revoked by the space creator."
            "invitation_already_used" in lower ->
                "That invitation has already been used."
            "private_space_full" in lower ->
                "This Private Space already has two members."
            "already_in_space" in lower ->
                "You already belong to a Private Space."
            "not_space_creator" in lower ->
                "Only the space creator can manage invitations."
            "not_in_private_space" in lower || "not_in_space" in lower ->
                "You are not currently in a Private Space."
            "invalid_space_name" in lower ->
                "Space name must be between 1 and $MAX_SPACE_NAME characters."
            "playlist_not_found" in lower ->
                "That shared playlist no longer exists."
            "playlist_limit_reached" in lower ->
                "This Private Space has reached the 50 shared playlist limit."
            "track_limit_reached" in lower ->
                "This shared playlist has reached the 1,000 track limit."
            "already_in_playlist" in lower ->
                "This track is already in the shared playlist."
            "playlist_importing" in lower ->
                "This playlist is still importing. Try again once it finishes."
            "playlist_already_ready" in lower ->
                "This playlist import has already finished."
            "not_import_owner" in lower || "import_in_progress_by_partner" in lower ->
                "Your partner is currently importing this playlist."
            "track_not_found" in lower || "target_track_not_found" in lower ->
                "That track is no longer in the playlist."
            "invalid_playlist_name" in lower ->
                "Playlist name must be between 1 and 100 characters."
            "invalid_track_id" in lower ->
                "This track isn't supported in shared playlists."
            "unknownhostexception" in lower || "connectexception" in lower || "timeout" in lower ->
                "Couldn't reach Everwave servers. Check your internet connection."
            raw.isNotBlank() && raw.length <= 140 -> raw
            else -> fallback
        }
    }
}
