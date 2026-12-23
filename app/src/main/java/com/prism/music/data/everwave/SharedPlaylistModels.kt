package com.prism.music.data.everwave

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Lifecycle state of a shared playlist snapshot import. */
@Serializable
enum class SharedPlaylistImportStatus {
    @SerialName("importing")
    IMPORTING,

    @SerialName("ready")
    READY,

    @SerialName("failed")
    FAILED,
}

/** Artist entry stored inside `shared_playlist_tracks.artists_json` (supports string or object elements). */
@Serializable(with = SharedTrackArtistSerializer::class)
data class SharedTrackArtist(
    val name: String,
    val id: String? = null,
)

object SharedTrackArtistSerializer : KSerializer<SharedTrackArtist> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("SharedTrackArtist")

    override fun deserialize(decoder: Decoder): SharedTrackArtist {
        val jsonDecoder = decoder as? JsonDecoder
            ?: return SharedTrackArtist(name = decoder.decodeString())
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonPrimitive -> SharedTrackArtist(name = element.content)
            is JsonObject -> SharedTrackArtist(
                name = element["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                id = element["id"]?.jsonPrimitive?.contentOrNull,
            )
            else -> SharedTrackArtist(name = "")
        }
    }

    override fun serialize(encoder: Encoder, value: SharedTrackArtist) {
        if (value.id == null) {
            encoder.encodeString(value.name)
        } else {
            val jsonEncoder = encoder as? kotlinx.serialization.json.JsonEncoder
            if (jsonEncoder != null) {
                jsonEncoder.encodeJsonElement(
                    kotlinx.serialization.json.buildJsonObject {
                        put("name", JsonPrimitive(value.name))
                        put("id", JsonPrimitive(value.id))
                    },
                )
            } else {
                encoder.encodeString(value.name)
            }
        }
    }
}

/** Album entry stored inside `shared_playlist_tracks.album_json`. */
@Serializable
data class SharedTrackAlbum(
    val title: String? = null,
    val name: String? = null,
    val id: String? = null,
    val artists: List<String> = emptyList(),
)

/** Album metadata structure expected by `_sanitize_shared_track_metadata` (`{"name": ..., "artists": [...]}`). */
@Serializable
data class SharedTrackAlbumInput(
    val name: String,
    val artists: List<String> = emptyList(),
)

fun List<SharedTrackArtist>.toArtistNames(): List<String> = map { it.name }

fun SharedTrackAlbum.toAlbumInput(fallbackArtists: List<String> = emptyList()): SharedTrackAlbumInput? {
    val albumName = (name ?: title)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return SharedTrackAlbumInput(
        name = albumName,
        artists = artists.ifEmpty { fallbackArtists },
    )
}

/** Row from `public.shared_playlists` (RLS-protected: current space members only). */
@Serializable
data class SharedPlaylist(
    val id: String,
    @SerialName("space_id") val spaceId: String,
    val name: String,
    val description: String = "",
    @SerialName("import_status") val importStatus: SharedPlaylistImportStatus = SharedPlaylistImportStatus.READY,
    @SerialName("created_by") val createdBy: String? = null,
    @SerialName("updated_by") val updatedBy: String? = null,
    val version: Int = 1,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

/** Row from `public.shared_playlist_tracks` (RLS-protected: current space members only). */
@Serializable
data class SharedPlaylistTrack(
    val id: String,
    @SerialName("playlist_id") val playlistId: String,
    @SerialName("space_id") val spaceId: String,
    val provider: String = "ytm",
    @SerialName("track_id") val trackId: String,
    val title: String,
    @SerialName("artists_json") val artists: List<SharedTrackArtist> = emptyList(),
    @SerialName("album_json") val album: SharedTrackAlbum? = null,
    @SerialName("duration_sec") val durationSec: Int = 0,
    @SerialName("thumbnail_url") val thumbnailUrl: String? = null,
    @SerialName("is_video") val isVideo: Boolean = false,
    val explicit: Boolean = false,
    val position: Double,
    @SerialName("added_by") val addedBy: String? = null,
    @SerialName("added_at") val addedAt: String? = null,
)

/** Client-side track metadata prepared for `add_shared_playlist_track` (`p_track`). */
@Serializable
data class SharedPlaylistTrackInput(
    @SerialName("track_id") val trackId: String,
    val title: String,
    val artists: List<String>,
    val album: SharedTrackAlbumInput? = null,
    @SerialName("duration_sec") val durationSec: Int = 0,
    @SerialName("thumbnail_url") val thumbnailUrl: String? = null,
    @SerialName("is_video") val isVideo: Boolean = false,
    val explicit: Boolean = false,
)

/** Single track payload item sent in `p_tracks` to `import_shared_playlist_tracks`. */
@Serializable
data class SharedPlaylistImportBatchItem(
    @SerialName("source_index") val sourceIndex: Int,
    @SerialName("track_id") val trackId: String,
    val title: String,
    val artists: List<String>,
    val album: SharedTrackAlbumInput? = null,
    @SerialName("duration_sec") val durationSec: Int = 0,
    @SerialName("thumbnail_url") val thumbnailUrl: String? = null,
    @SerialName("is_video") val isVideo: Boolean = false,
    val explicit: Boolean = false,
)

/** JSON result returned by `import_shared_playlist_tracks`. */
@Serializable
data class SharedPlaylistImportResult(
    val imported: Int = 0,
    val skipped: Int = 0,
    val rejected: Int = 0,
    val truncated: Int = 0,
    @SerialName("total_tracks") val totalTracks: Int = 0,
    @SerialName("import_status") val importStatus: SharedPlaylistImportStatus = SharedPlaylistImportStatus.READY,
)

/** In-memory progress and retry state for chunked shared-playlist imports. */
data class SharedPlaylistImportProgress(
    val playlistId: String,
    val totalCandidates: Int,
    val completedBatches: Int,
    val totalBatches: Int,
    val importedCount: Int = 0,
    val skippedCount: Int = 0,
    val rejectedCount: Int = 0,
    val truncatedCount: Int = 0,
    val totalTracksInPlaylist: Int = 0,
    val status: SharedPlaylistImportStatus = SharedPlaylistImportStatus.IMPORTING,
    val failedBatchIndex: Int? = null,
    val lastError: String? = null,
) {
    val isComplete: Boolean get() = status == SharedPlaylistImportStatus.READY && failedBatchIndex == null
}
