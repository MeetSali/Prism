package com.prism.music.ui.screens.everwave

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.prism.music.R
import com.prism.music.data.everwave.EverwaveAuthRepository
import com.prism.music.data.everwave.EverwaveAuthState
import com.prism.music.data.everwave.EverwaveErrors
import com.prism.music.data.everwave.PrivateSpaceDetails
import com.prism.music.data.everwave.PrivateSpaceRepository
import com.prism.music.data.everwave.SharedPlaylist
import com.prism.music.data.everwave.SharedPlaylistImportBatchItem
import com.prism.music.data.everwave.SharedPlaylistImportProgress
import com.prism.music.data.everwave.SharedPlaylistImportStatus
import com.prism.music.data.everwave.SharedPlaylistLoadDiagnostic
import com.prism.music.data.everwave.SharedPlaylistRepository
import com.prism.music.data.everwave.SharedPlaylistRpcArgs
import com.prism.music.data.everwave.SharedPlaylistTrack
import com.prism.music.data.everwave.SharedPlaylistTrackInput
import com.prism.music.data.everwave.SharedTrackAlbumInput
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SharedPlaylistsUiState(
    val authState: EverwaveAuthState = EverwaveAuthState.Loading,
    val space: PrivateSpaceDetails? = null,
    val playlists: List<SharedPlaylist> = emptyList(),
    val tracksByPlaylist: Map<String, List<SharedPlaylistTrack>> = emptyMap(),
    val loadingSpace: Boolean = false,
    val loadingPlaylists: Boolean = false,
    val loadingTracks: Boolean = false,
    val busy: Boolean = false,
    val importProgress: SharedPlaylistImportProgress? = null,
    val importingPlaylistName: String? = null,
    val diagnostic: SharedPlaylistLoadDiagnostic? = null,
    val error: String? = null,
    val statusMessage: String? = null,
)

class SharedPlaylistsViewModel(
    private val authRepo: EverwaveAuthRepository,
    private val spaceRepo: PrivateSpaceRepository,
    private val playlistRepo: SharedPlaylistRepository,
) : ViewModel() {

    private val _ui = MutableStateFlow(
        SharedPlaylistsUiState(
            authState = authRepo.authState.value,
            loadingSpace = authRepo.authState.value is EverwaveAuthState.SignedIn,
        ),
    )
    val ui: StateFlow<SharedPlaylistsUiState> = _ui.asStateFlow()

    private var activeDetailPlaylistId: String? = null
    private var loadTracksJob: Job? = null
    private var trackLoadGeneration = 0L
    private var activeImportItems: List<SharedPlaylistImportBatchItem> = emptyList()

    init {
        viewModelScope.launch {
            authRepo.authState.collect { auth ->
                when (auth) {
                    is EverwaveAuthState.SignedIn -> {
                        _ui.update { it.copy(authState = auth) }
                        refreshSpaceAndPlaylists()
                    }
                    is EverwaveAuthState.Loading -> {
                        _ui.update { it.copy(authState = auth) }
                    }
                    is EverwaveAuthState.SignedOut,
                    is EverwaveAuthState.AwaitingEmailConfirmation,
                    -> {
                        playlistRepo.clear()
                        activeDetailPlaylistId = null
                        _ui.update {
                            it.copy(
                                authState = auth,
                                space = null,
                                playlists = emptyList(),
                                tracksByPlaylist = emptyMap(),
                                loadingSpace = false,
                                loadingPlaylists = false,
                                loadingTracks = false,
                            )
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            playlistRepo.playlists.collect { lists ->
                _ui.update { state ->
                    if (state.space == null) state.copy(playlists = emptyList())
                    else state.copy(playlists = lists)
                }
            }
        }
        viewModelScope.launch {
            playlistRepo.tracksByPlaylist.collect { map ->
                _ui.update { state ->
                    if (state.space == null) state.copy(tracksByPlaylist = emptyMap())
                    else state.copy(tracksByPlaylist = map)
                }
            }
        }
        viewModelScope.launch {
            playlistRepo.lastTrackLoadDiagnostic.collect { diag ->
                _ui.update { state ->
                    if (diag == null || (activeDetailPlaylistId != null && diag.requestedPlaylistId != activeDetailPlaylistId)) {
                        state
                    } else {
                        val userId = (state.authState as? EverwaveAuthState.SignedIn)?.userId
                        state.copy(
                            diagnostic = diag.copy(
                                hasSession = diag.hasSession ?: (state.authState is EverwaveAuthState.SignedIn),
                                spaceLoaded = state.space != null,
                                spaceId = state.space?.id,
                                isSpaceMember = state.space?.let { sp -> userId != null && sp.members.any { it.userId == userId } },
                            ),
                        )
                    }
                }
            }
        }
    }

    fun clearMessages() {
        _ui.update { it.copy(error = null, statusMessage = null) }
    }

    fun refreshSpaceAndPlaylists() {
        if (authRepo.authState.value !is EverwaveAuthState.SignedIn) return
        _ui.update { it.copy(loadingSpace = true, error = null) }
        viewModelScope.launch {
            runCatching { spaceRepo.fetchCurrentSpace() }
                .onSuccess { space ->
                    val previousSpaceId = _ui.value.space?.id
                    if (space == null) {
                        playlistRepo.clear()
                        activeDetailPlaylistId = null
                        _ui.update {
                            it.copy(
                                space = null,
                                playlists = emptyList(),
                                tracksByPlaylist = emptyMap(),
                                loadingSpace = false,
                                loadingPlaylists = false,
                                loadingTracks = false,
                            )
                        }
                    } else {
                        if (previousSpaceId != null && previousSpaceId != space.id) {
                            playlistRepo.clear()
                        }
                        _ui.update {
                            it.copy(
                                space = space,
                                playlists = playlistRepo.playlists.value,
                                tracksByPlaylist = playlistRepo.tracksByPlaylist.value,
                                loadingSpace = false,
                            )
                        }
                        playlistRepo.startRealtime(space.id)
                        loadPlaylists(space.id)
                        activeDetailPlaylistId?.let { detailId ->
                            loadTracks(detailId)
                        }
                    }
                }
                .onFailure { t ->
                    _ui.update {
                        it.copy(
                            loadingSpace = false,
                            loadingTracks = false,
                            error = EverwaveErrors.friendlyMessage(t, tr(R.string.everwave_shared_playlist_error_load_space)),
                        )
                    }
                }
        }
    }

    fun loadPlaylists(spaceId: String? = _ui.value.space?.id) {
        val targetSpaceId = spaceId ?: return
        viewModelScope.launch {
            _ui.update { it.copy(loadingPlaylists = true, error = null) }
            runCatching { playlistRepo.fetchPlaylists(targetSpaceId) }
                .onSuccess { loaded ->
                    _ui.update { it.copy(playlists = loaded, loadingPlaylists = false) }
                }
                .onFailure { t ->
                    _ui.update {
                        it.copy(
                            loadingPlaylists = false,
                            error = EverwaveErrors.friendlyMessage(t, tr(R.string.everwave_shared_playlist_error_load_list)),
                        )
                    }
                }
        }
    }

    fun loadTracks(playlistId: String) {
        val switchingPlaylist = activeDetailPlaylistId != null && activeDetailPlaylistId != playlistId
        activeDetailPlaylistId = playlistId
        if (switchingPlaylist || _ui.value.diagnostic?.requestedPlaylistId != playlistId) {
            val userId = (authRepo.authState.value as? EverwaveAuthState.SignedIn)?.userId
            _ui.update { state ->
                state.copy(
                    diagnostic = SharedPlaylistLoadDiagnostic(
                        requestedPlaylistId = playlistId,
                        hasSession = authRepo.authState.value is EverwaveAuthState.SignedIn,
                        spaceLoaded = state.space != null,
                        spaceId = state.space?.id,
                        isSpaceMember = state.space?.let { sp -> userId != null && sp.members.any { it.userId == userId } },
                    ),
                )
            }
        }
        when (authRepo.authState.value) {
            is EverwaveAuthState.Loading -> {
                _ui.update { it.copy(loadingTracks = true, error = null) }
                return
            }
            is EverwaveAuthState.SignedOut,
            is EverwaveAuthState.AwaitingEmailConfirmation,
            -> {
                loadTracksJob?.cancel()
                _ui.update {
                    it.copy(
                        loadingTracks = false,
                        error = tr(R.string.everwave_shared_playlist_error_sign_in),
                    )
                }
                return
            }
            is EverwaveAuthState.SignedIn -> Unit
        }
        if (_ui.value.space == null) {
            if (_ui.value.loadingSpace) {
                _ui.update { it.copy(loadingTracks = true, error = null) }
            } else {
                _ui.update {
                    it.copy(
                        loadingTracks = false,
                        error = it.error ?: tr(R.string.everwave_shared_playlist_error_no_space),
                    )
                }
            }
            return
        }
        loadTracksJob?.cancel()
        val requestGen = ++trackLoadGeneration
        loadTracksJob = viewModelScope.launch {
            val userId = (authRepo.authState.value as? EverwaveAuthState.SignedIn)?.userId
            val spaceId = _ui.value.space?.id
            _ui.update { it.copy(loadingTracks = true, error = null) }
            try {
                val loaded = playlistRepo.fetchTracks(playlistId)
                if (requestGen == trackLoadGeneration && activeDetailPlaylistId == playlistId) {
                    _ui.update { state ->
                        if (state.space == null) state
                        else state.copy(tracksByPlaylist = state.tracksByPlaylist + (playlistId to loaded))
                    }
                }
                runCatching { android.util.Log.i("EverwaveTracks", "vm.loadTracks ok: userId=$userId spaceId=$spaceId playlistId=$playlistId count=${loaded.size} stateCount=${_ui.value.tracksByPlaylist[playlistId]?.size}") }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                runCatching { android.util.Log.w("EverwaveTracks", "vm.loadTracks err: userId=$userId spaceId=$spaceId playlistId=$playlistId error=${t.javaClass.simpleName}: ${t.message}") }
                if (requestGen == trackLoadGeneration && activeDetailPlaylistId == playlistId) {
                    _ui.update {
                        it.copy(error = EverwaveErrors.friendlyMessage(t, tr(R.string.everwave_shared_playlist_error_load_tracks)))
                    }
                }
            } finally {
                if (requestGen == trackLoadGeneration && activeDetailPlaylistId == playlistId) {
                    _ui.update { it.copy(loadingTracks = false) }
                }
            }
        }
    }

    fun startSnapshotImport(
        name: String,
        snapshot: PreparedPlaylistSnapshot,
        onComplete: ((String) -> Unit)? = null,
    ) {
        val spaceId = _ui.value.space?.id ?: return
        if (_ui.value.busy) return
        val cleanName = name.trim().take(SharedPlaylistRpcArgs.MAX_PLAYLIST_NAME)
        if (cleanName.isEmpty() || snapshot.items.isEmpty()) return

        activeImportItems = snapshot.items
        viewModelScope.launch {
            _ui.update {
                it.copy(
                    busy = true,
                    error = null,
                    statusMessage = null,
                    importingPlaylistName = cleanName,
                    importProgress = null,
                )
            }
            val createdId = runCatching {
                playlistRepo.createPlaylist(
                    spaceId = spaceId,
                    name = cleanName,
                    description = "",
                    importStatus = SharedPlaylistImportStatus.IMPORTING,
                )
            }.getOrElse { t ->
                _ui.update {
                    it.copy(
                        busy = false,
                        importingPlaylistName = null,
                        error = EverwaveErrors.friendlyMessage(t, tr(R.string.everwave_shared_playlist_error_create)),
                    )
                }
                return@launch
            }

            val finalProgress = runCatching {
                playlistRepo.importPreparedBatches(
                    playlistId = createdId,
                    items = snapshot.items,
                    startingBatchIndex = 0,
                    priorProgress = null,
                ) { p ->
                    _ui.update { it.copy(importProgress = p) }
                }
            }.getOrElse { t ->
                _ui.update {
                    it.copy(
                        busy = false,
                        error = EverwaveErrors.friendlyMessage(t, tr(R.string.everwave_shared_playlist_error_import)),
                    )
                }
                return@launch
            }

            _ui.update { it.copy(busy = false, importProgress = finalProgress) }
            if (finalProgress.isComplete) {
                onComplete?.invoke(createdId)
            }
        }
    }

    fun retryFailedImport(onComplete: ((String) -> Unit)? = null) {
        val current = _ui.value.importProgress ?: return
        val failedIdx = current.failedBatchIndex ?: return
        if (_ui.value.busy || activeImportItems.isEmpty()) return

        viewModelScope.launch {
            _ui.update { it.copy(busy = true, error = null) }
            val resumed = runCatching {
                playlistRepo.importPreparedBatches(
                    playlistId = current.playlistId,
                    items = activeImportItems,
                    startingBatchIndex = failedIdx,
                    priorProgress = current,
                ) { p ->
                    _ui.update { it.copy(importProgress = p) }
                }
            }.getOrElse { t ->
                _ui.update {
                    it.copy(
                        busy = false,
                        error = EverwaveErrors.friendlyMessage(t, tr(R.string.everwave_shared_playlist_error_retry_import)),
                    )
                }
                return@launch
            }
            _ui.update { it.copy(busy = false, importProgress = resumed) }
            if (resumed.isComplete) {
                onComplete?.invoke(current.playlistId)
            }
        }
    }

    fun clearImportState() {
        activeImportItems = emptyList()
        _ui.update { it.copy(importProgress = null, importingPlaylistName = null, error = null) }
    }

    fun createPlaylist(name: String, description: String = "", onCreated: ((String) -> Unit)? = null) {
        val spaceId = _ui.value.space?.id ?: return
        runMutation(tr(R.string.everwave_shared_playlist_error_create)) {
            val id = playlistRepo.createPlaylist(spaceId, name, description, SharedPlaylistImportStatus.READY)
            _ui.update { it.copy(statusMessage = tr(R.string.everwave_shared_playlist_status_created)) }
            onCreated?.invoke(id)
        }
    }

    fun renamePlaylist(playlistId: String, name: String, description: String? = null) {
        runMutation(tr(R.string.everwave_shared_playlist_error_rename)) {
            playlistRepo.renamePlaylist(playlistId, name, description)
            _ui.update { it.copy(statusMessage = tr(R.string.everwave_shared_playlist_status_updated)) }
        }
    }

    fun deletePlaylist(playlistId: String, onDeleted: (() -> Unit)? = null) {
        runMutation(tr(R.string.everwave_shared_playlist_error_delete)) {
            playlistRepo.deletePlaylist(playlistId)
            _ui.update { it.copy(statusMessage = tr(R.string.everwave_shared_playlist_status_deleted)) }
            onDeleted?.invoke()
        }
    }

    fun finalizePartialImport(playlistId: String) {
        runMutation(tr(R.string.everwave_shared_playlist_error_finalize)) {
            playlistRepo.finalizeImport(playlistId, SharedPlaylistImportStatus.READY)
            _ui.update { it.copy(statusMessage = tr(R.string.everwave_shared_playlist_status_ready)) }
        }
    }

    fun addSong(playlistId: String, song: Song, onResult: ((Boolean) -> Unit)? = null) {
        val input = song.toSharedTrackInputOrNull()
        if (input == null) {
            _ui.update { it.copy(error = tr(R.string.everwave_shared_playlist_error_youtube_only)) }
            onResult?.invoke(false)
            return
        }
        if (_ui.value.busy) {
            onResult?.invoke(false)
            return
        }
        viewModelScope.launch {
            _ui.update { it.copy(busy = true, error = null, statusMessage = null) }
            val result = runCatching {
                playlistRepo.addTrack(playlistId, input)
                _ui.update { it.copy(statusMessage = tr(R.string.everwave_shared_playlist_status_added_track, song.title)) }
            }
            result.onFailure { t ->
                _ui.update { it.copy(error = EverwaveErrors.friendlyMessage(t, tr(R.string.everwave_shared_playlist_error_add_track))) }
            }
            _ui.update { it.copy(busy = false) }
            onResult?.invoke(result.isSuccess)
        }
    }

    fun removeTrack(playlistId: String, trackRowId: String) {
        runMutation(tr(R.string.everwave_shared_playlist_error_remove_track)) {
            playlistRepo.removeTrack(playlistId, trackRowId)
            _ui.update { it.copy(statusMessage = tr(R.string.everwave_shared_playlist_status_removed_track)) }
        }
    }

    fun reorderTracks(playlistId: String, newOrder: List<SharedPlaylistTrack>) {
        val current = _ui.value.tracksByPlaylist[playlistId].orEmpty()
        if (current.size != newOrder.size || current.map { it.id } == newOrder.map { it.id }) return

        // Find the moved row by comparing against the previous order.
        val movedIndex = newOrder.indices.firstOrNull { idx ->
            val candidate = newOrder[idx]
            val oldIdx = current.indexOfFirst { it.id == candidate.id }
            oldIdx >= 0 && oldIdx != idx && (
                // Moved earlier or later relative to neighbors
                newOrder.filterNot { it.id == candidate.id }.map { it.id } ==
                    current.filterNot { it.id == candidate.id }.map { it.id }
                )
        } ?: return

        val moved = newOrder[movedIndex]
        val afterId = newOrder.getOrNull(movedIndex - 1)?.id

        // Optimistic update while RPC runs; fetchTracks in repo or failure reverts cleanly.
        _ui.update { it.copy(tracksByPlaylist = it.tracksByPlaylist + (playlistId to newOrder), error = null) }
        viewModelScope.launch {
            runCatching { playlistRepo.moveTrack(playlistId, moved.id, afterId) }
                .onFailure { t ->
                    _ui.update {
                        it.copy(
                            tracksByPlaylist = it.tracksByPlaylist + (playlistId to current),
                            error = EverwaveErrors.friendlyMessage(t, tr(R.string.everwave_shared_playlist_error_reorder)),
                        )
                    }
                }
        }
    }

    private fun runMutation(fallbackError: String, block: suspend () -> Unit) {
        if (_ui.value.busy) return
        viewModelScope.launch {
            _ui.update { it.copy(busy = true, error = null, statusMessage = null) }
            runCatching { block() }
                .onFailure { t ->
                    _ui.update { it.copy(error = EverwaveErrors.friendlyMessage(t, fallbackError)) }
                }
            _ui.update { it.copy(busy = false) }
        }
    }

    companion object {
        fun factory(
            authRepo: EverwaveAuthRepository,
            spaceRepo: PrivateSpaceRepository,
            playlistRepo: SharedPlaylistRepository,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SharedPlaylistsViewModel(authRepo, spaceRepo, playlistRepo) as T
            }
        }
    }
}

private val YOUTUBE_VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
private const val STALE_IMPORT_MS = 5 * 60 * 1000L

/**
 * Matches backend import ownership rules: while `import_status == IMPORTING`, only the creator (`createdBy`)
 * may cancel/delete or finalize, unless `updatedAt` is at least 5 minutes stale (or `createdBy` is null).
 */
internal fun canManageImportingPlaylist(
    playlist: SharedPlaylist,
    currentUserId: String?,
    nowMs: Long = System.currentTimeMillis(),
): Boolean {
    if (playlist.importStatus != SharedPlaylistImportStatus.IMPORTING) return true
    if (playlist.createdBy == null || playlist.createdBy == currentUserId) return true
    val updatedMs = playlist.updatedAt?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }
        ?: return false
    return (nowMs - updatedMs) >= STALE_IMPORT_MS
}

/**
 * Prepared snapshot of a source playlist, preserving original 1-based `sourceIndex` positions.
 */
data class PreparedPlaylistSnapshot(
    val totalSourceTracks: Int,
    val items: List<SharedPlaylistImportBatchItem>,
    val unsupportedCount: Int,
    val duplicateCount: Int,
    val truncatedCount: Int,
) {
    val supportedCount: Int get() = items.size
}

/**
 * Extracts supported YouTube Music tracks from [sourceSongs] while preserving each track's
 * original 1-based position (`sourceIndex = index + 1`) up to [SharedPlaylistRpcArgs.MAX_SOURCE_INDEX]
 * and capping imported items at [SharedPlaylistRpcArgs.MAX_PLAYLIST_TRACKS].
 */
fun preparePlaylistSnapshot(sourceSongs: List<Song>): PreparedPlaylistSnapshot {
    val seenTrackIds = HashSet<String>()
    val items = ArrayList<SharedPlaylistImportBatchItem>()
    var unsupported = 0
    var duplicates = 0
    var truncated = 0

    sourceSongs.forEachIndexed { index, song ->
        val sourceIndex = index + 1
        val input = song.toSharedTrackInputOrNull()
        if (input == null || sourceIndex > SharedPlaylistRpcArgs.MAX_SOURCE_INDEX) {
            unsupported++
            return@forEachIndexed
        }
        if (!seenTrackIds.add(input.trackId)) {
            duplicates++
            return@forEachIndexed
        }
        if (items.size >= SharedPlaylistRpcArgs.MAX_PLAYLIST_TRACKS) {
            truncated++
            return@forEachIndexed
        }
        items += SharedPlaylistImportBatchItem(
            sourceIndex = sourceIndex,
            trackId = input.trackId,
            title = input.title,
            artists = input.artists,
            album = input.album,
            durationSec = input.durationSec,
            thumbnailUrl = input.thumbnailUrl,
            isVideo = input.isVideo,
            explicit = input.explicit,
        )
    }

    return PreparedPlaylistSnapshot(
        totalSourceTracks = sourceSongs.size,
        items = items,
        unsupportedCount = unsupported,
        duplicateCount = duplicates,
        truncatedCount = truncated,
    )
}

/** Converts a playable YouTube Music [Song] into a [SharedPlaylistTrackInput], or null if unsupported. */
fun Song.toSharedTrackInputOrNull(): SharedPlaylistTrackInput? {
    if (isLocal || isRss || isUpload || isLive || unavailable) return null
    if (!YOUTUBE_VIDEO_ID_REGEX.matches(id)) return null
    val artistNames = artists.map { it.name.trim() }.filter { it.isNotEmpty() }.take(10)
        .ifEmpty { listOf(tr(R.string.everwave_partner_unknown_artist)) }
    val albumInput = album?.title?.trim()?.takeIf { it.isNotEmpty() }?.let { albumName ->
        SharedTrackAlbumInput(name = albumName.take(300), artists = artistNames)
    }
    return SharedPlaylistTrackInput(
        trackId = id,
        title = title.trim().ifEmpty { tr(R.string.everwave_shared_playlist_untitled_track) }.take(300),
        artists = artistNames,
        album = albumInput,
        durationSec = durationSec.coerceAtLeast(0),
        thumbnailUrl = thumbnail?.takeIf { it.startsWith("https://") },
        isVideo = isVideo,
        explicit = explicit,
    )
}

/** Converts a stored [SharedPlaylistTrack] into a Prism [Song] for [SongRow] and playback. */
fun SharedPlaylistTrack.toPrismSong(): Song {
    val artistRefs = artists.map { ArtistRef(name = it.name, id = it.id) }
    val albumRef = album?.let { a ->
        val name = (a.name ?: a.title).orEmpty()
        if (name.isNotBlank()) AlbumRef(title = name, id = a.id) else null
    }
    return Song(
        id = trackId,
        title = title,
        artists = artistRefs,
        album = albumRef,
        durationSec = durationSec,
        thumbnail = thumbnailUrl,
        isVideo = isVideo,
        explicit = explicit,
    )
}
