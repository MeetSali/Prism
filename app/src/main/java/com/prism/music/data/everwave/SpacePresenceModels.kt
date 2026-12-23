package com.prism.music.data.everwave

import com.prism.music.playback.PlaybackActivitySnapshot
import com.prism.music.playback.PlaybackStatus
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI

@Serializable
data class SpacePresencePayload(
    @SerialName("user_id") val userId: String,
    @SerialName("app_state") val appState: String = APP_STATE_FOREGROUND,
    @SerialName("sharing_listening") val sharingListening: Boolean = false,
) {
    companion object {
        const val APP_STATE_FOREGROUND = "foreground"
        const val APP_STATE_BACKGROUND = "background"
    }
}

@Serializable
data class ListeningActivityBroadcastPayload(
    @SerialName("user_id") val userId: String,
    @SerialName("status") val status: String,
    @SerialName("video_id") val videoId: String? = null,
    @SerialName("title") val title: String? = null,
    @SerialName("artists") val artists: List<String> = emptyList(),
    @SerialName("thumbnail_url") val thumbnailUrl: String? = null,
    @SerialName("duration_ms") val durationMs: Long = 0L,
    @SerialName("position_ms") val positionMs: Long = 0L,
    @SerialName("sent_at_ms") val sentAtMs: Long = 0L,
    @SerialName("sequence") val sequence: Long = 0L,
)

data class PartnerListeningActivity(
    val status: PlaybackStatus,
    val videoId: String?,
    val title: String?,
    val artists: List<String>,
    val thumbnailUrl: String?,
    val durationMs: Long,
    val positionMs: Long,
    val sentAtMs: Long,
    val sequence: Long,
)

data class PartnerPresenceState(
    val userId: String,
    val isOnline: Boolean,
    val appState: String? = null,
    val sharingListening: Boolean = false,
    val listening: PartnerListeningActivity? = null,
)

data class SpacePresenceUiState(
    val activeSpaceId: String? = null,
    val onlinePresenceEnabled: Boolean = true,
    val listeningActivityEnabled: Boolean = true,
    val isConnected: Boolean = false,
    val partner: PartnerPresenceState? = null,
)

object SpacePresenceSanitizer {
    private val videoIdRegex = Regex("^[A-Za-z0-9_-]{11}$")
    private val approvedThumbnailSuffixes = listOf(".googleusercontent.com", ".ggpht.com", ".ytimg.com")

    const val MAX_TITLE_LENGTH = 200
    const val MAX_ARTIST_LENGTH = 100
    const val MAX_ARTISTS = 5

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun isValidVideoId(id: String?): Boolean = !id.isNullOrBlank() && videoIdRegex.matches(id)

    fun sanitizeThumbnailUrl(url: String?): String? {
        val raw = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        val host = uri.host?.lowercase() ?: return null
        return if (approvedThumbnailSuffixes.any { host.endsWith(it) }) raw else null
    }

    fun buildOutboundBroadcast(
        userId: String,
        snapshot: PlaybackActivitySnapshot,
        sentAtMs: Long,
        sequence: Long,
    ): ListeningActivityBroadcastPayload {
        val song = snapshot.song
        if (
            snapshot.status == PlaybackStatus.STOPPED ||
            song == null ||
            song.isLocal ||
            !isValidVideoId(song.id)
        ) {
            return clearedBroadcast(userId = userId, sentAtMs = sentAtMs, sequence = sequence)
        }

        val cleanTitle = song.title.trim().take(MAX_TITLE_LENGTH)
        if (cleanTitle.isEmpty()) {
            return clearedBroadcast(userId = userId, sentAtMs = sentAtMs, sequence = sequence)
        }

        val cleanArtists = song.artists
            .mapNotNull { it.name.trim().takeIf { n -> n.isNotEmpty() }?.take(MAX_ARTIST_LENGTH) }
            .take(MAX_ARTISTS)
        val cleanDuration = snapshot.durationMs.coerceAtLeast(0L)
        val cleanPosition = if (cleanDuration > 0L) {
            snapshot.positionMs.coerceIn(0L, cleanDuration)
        } else {
            0L
        }

        return ListeningActivityBroadcastPayload(
            userId = userId,
            status = when (snapshot.status) {
                PlaybackStatus.PLAYING -> "playing"
                PlaybackStatus.PAUSED -> "paused"
                PlaybackStatus.STOPPED -> "stopped"
            },
            videoId = song.id,
            title = cleanTitle,
            artists = cleanArtists,
            thumbnailUrl = sanitizeThumbnailUrl(song.thumbnail),
            durationMs = cleanDuration,
            positionMs = cleanPosition,
            sentAtMs = sentAtMs.coerceAtLeast(0L),
            sequence = sequence,
        )
    }

    fun clearedBroadcast(
        userId: String,
        sentAtMs: Long,
        sequence: Long,
    ): ListeningActivityBroadcastPayload = ListeningActivityBroadcastPayload(
        userId = userId,
        status = "stopped",
        videoId = null,
        title = null,
        artists = emptyList(),
        thumbnailUrl = null,
        durationMs = 0L,
        positionMs = 0L,
        sentAtMs = sentAtMs.coerceAtLeast(0L),
        sequence = sequence,
    )

    fun sanitizeInboundBroadcast(
        payload: ListeningActivityBroadcastPayload,
        expectedPartnerIds: Set<String>,
        currentUserId: String,
    ): PartnerListeningActivity? {
        val senderId = payload.userId.trim()
        if (senderId.isEmpty() || senderId == currentUserId || senderId !in expectedPartnerIds) {
            return null
        }
        if (payload.sequence <= 0L || payload.sentAtMs < 0L) {
            return null
        }

        val status = when (payload.status.lowercase()) {
            "playing" -> PlaybackStatus.PLAYING
            "paused" -> PlaybackStatus.PAUSED
            "stopped" -> PlaybackStatus.STOPPED
            else -> return null
        }

        if (status == PlaybackStatus.STOPPED) {
            return PartnerListeningActivity(
                status = PlaybackStatus.STOPPED,
                videoId = null,
                title = null,
                artists = emptyList(),
                thumbnailUrl = null,
                durationMs = 0L,
                positionMs = 0L,
                sentAtMs = payload.sentAtMs,
                sequence = payload.sequence,
            )
        }

        val videoId = payload.videoId?.trim()
        if (!isValidVideoId(videoId)) return null
        val title = payload.title?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_TITLE_LENGTH) ?: return null
        if (payload.durationMs < 0L || payload.positionMs < 0L) return null
        if (payload.durationMs > 0L && payload.positionMs > payload.durationMs) return null
        if (payload.durationMs == 0L && payload.positionMs != 0L) return null

        val artists = payload.artists
            .mapNotNull { it.trim().takeIf { a -> a.isNotEmpty() }?.take(MAX_ARTIST_LENGTH) }
            .take(MAX_ARTISTS)

        return PartnerListeningActivity(
            status = status,
            videoId = videoId,
            title = title,
            artists = artists,
            thumbnailUrl = sanitizeThumbnailUrl(payload.thumbnailUrl),
            durationMs = payload.durationMs,
            positionMs = payload.positionMs,
            sentAtMs = payload.sentAtMs,
            sequence = payload.sequence,
        )
    }

    fun sanitizePresence(
        payload: SpacePresencePayload,
        expectedPartnerIds: Set<String>,
        currentUserId: String,
    ): SpacePresencePayload? {
        val uid = payload.userId.trim()
        if (uid.isEmpty() || uid == currentUserId || uid !in expectedPartnerIds) return null
        val cleanAppState = when (payload.appState.lowercase()) {
            SpacePresencePayload.APP_STATE_FOREGROUND -> SpacePresencePayload.APP_STATE_FOREGROUND
            SpacePresencePayload.APP_STATE_BACKGROUND -> SpacePresencePayload.APP_STATE_BACKGROUND
            else -> SpacePresencePayload.APP_STATE_FOREGROUND
        }
        return SpacePresencePayload(
            userId = uid,
            appState = cleanAppState,
            sharingListening = payload.sharingListening,
        )
    }
}
