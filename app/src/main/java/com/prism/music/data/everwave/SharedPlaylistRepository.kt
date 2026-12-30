package com.prism.music.data.everwave

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.query.filter.FilterOperator
import io.github.jan.supabase.realtime.PostgresAction
import io.github.jan.supabase.realtime.Realtime
import io.github.jan.supabase.realtime.RealtimeChannel
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.postgresChangeFlow
import io.github.jan.supabase.realtime.realtime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

interface SharedPlaylistRepository {
    val playlists: StateFlow<List<SharedPlaylist>>
    val tracksByPlaylist: StateFlow<Map<String, List<SharedPlaylistTrack>>>
    val isSyncing: StateFlow<Boolean>
    val lastError: StateFlow<String?>
    val lastTrackLoadDiagnostic: StateFlow<SharedPlaylistLoadDiagnostic?>
        get() = MutableStateFlow(null)

    suspend fun fetchPlaylists(spaceId: String): List<SharedPlaylist>
    suspend fun fetchTracks(playlistId: String, setAsActive: Boolean = true): List<SharedPlaylistTrack>
    suspend fun createPlaylist(
        spaceId: String,
        name: String,
        description: String = "",
        importStatus: SharedPlaylistImportStatus = SharedPlaylistImportStatus.READY,
    ): String

    suspend fun importTracksBatch(
        playlistId: String,
        tracks: List<SharedPlaylistImportBatchItem>,
        finalize: Boolean = false,
    ): SharedPlaylistImportResult

    suspend fun importTracksInBatches(
        playlistId: String,
        tracks: List<SharedPlaylistTrackInput>,
        startingBatchIndex: Int = 0,
        priorProgress: SharedPlaylistImportProgress? = null,
        onProgress: (SharedPlaylistImportProgress) -> Unit = {},
    ): SharedPlaylistImportProgress

    suspend fun importPreparedBatches(
        playlistId: String,
        items: List<SharedPlaylistImportBatchItem>,
        startingBatchIndex: Int = 0,
        priorProgress: SharedPlaylistImportProgress? = null,
        onProgress: (SharedPlaylistImportProgress) -> Unit = {},
    ): SharedPlaylistImportProgress

    suspend fun finalizeImport(
        playlistId: String,
        status: SharedPlaylistImportStatus = SharedPlaylistImportStatus.READY,
    )

    suspend fun renamePlaylist(playlistId: String, name: String, description: String? = null)
    suspend fun deletePlaylist(playlistId: String): Boolean
    suspend fun addTrack(playlistId: String, track: SharedPlaylistTrackInput): String
    suspend fun removeTrack(playlistId: String, trackRowId: String): Boolean
    suspend fun moveTrack(playlistId: String, trackRowId: String, afterTrackRowId: String?): Double

    fun startRealtime(spaceId: String)
    fun stopRealtime()
    fun onAppForeground()
    fun clear()
}

/** Pure RPC argument builders for shared playlist mutations, kept separate for deterministic unit testing. */
object SharedPlaylistRpcArgs {
    const val MAX_PLAYLIST_NAME = 100
    const val MAX_PLAYLIST_DESCRIPTION = 500
    const val IMPORT_BATCH_SIZE = 100
    const val MAX_RPC_BATCH_SIZE = 200
    const val MAX_PLAYLIST_TRACKS = 1_000
    const val MAX_SOURCE_INDEX = 10_000
    const val REALTIME_DEBOUNCE_MS = 250L

    private val json = Json { encodeDefaults = true; explicitNulls = false }

    fun importStatusWire(status: SharedPlaylistImportStatus): String = when (status) {
        SharedPlaylistImportStatus.IMPORTING -> "importing"
        SharedPlaylistImportStatus.READY -> "ready"
        SharedPlaylistImportStatus.FAILED -> "failed"
    }

    fun createPlaylist(
        spaceId: String,
        name: String,
        description: String,
        importStatus: SharedPlaylistImportStatus,
    ): JsonObject {
        val cleanSpaceId = spaceId.trim()
        require(cleanSpaceId.isNotEmpty()) { "not_in_space" }
        val cleanName = name.trim()
        require(cleanName.isNotEmpty() && cleanName.length <= MAX_PLAYLIST_NAME) { "invalid_playlist_name" }
        val cleanDesc = description.trim().take(MAX_PLAYLIST_DESCRIPTION)
        return buildJsonObject {
            put("p_space_id", cleanSpaceId)
            put("p_name", cleanName)
            put("p_description", cleanDesc)
            put("p_import_status", importStatusWire(importStatus))
        }
    }

    fun importTracksBatch(
        playlistId: String,
        tracks: List<SharedPlaylistImportBatchItem>,
        finalize: Boolean,
    ): JsonObject {
        require(tracks.size <= MAX_RPC_BATCH_SIZE) { "Batch exceeds maximum RPC size of $MAX_RPC_BATCH_SIZE." }
        val array = json.encodeToJsonElement(tracks) as JsonArray
        return buildJsonObject {
            put("p_playlist_id", playlistId)
            put("p_tracks", array)
            put("p_finalize", finalize)
        }
    }

    fun finalizeImport(playlistId: String, status: SharedPlaylistImportStatus): JsonObject {
        require(status == SharedPlaylistImportStatus.READY || status == SharedPlaylistImportStatus.FAILED) {
            "Finalization status must be READY or FAILED."
        }
        return buildJsonObject {
            put("p_playlist_id", playlistId)
            put("p_status", importStatusWire(status))
        }
    }

    fun renamePlaylist(playlistId: String, name: String, description: String?): JsonObject {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty() && cleanName.length <= MAX_PLAYLIST_NAME) { "invalid_playlist_name" }
        return buildJsonObject {
            put("p_playlist_id", playlistId)
            put("p_name", cleanName)
            if (description != null) {
                put("p_description", description.trim().take(MAX_PLAYLIST_DESCRIPTION))
            } else {
                put("p_description", JsonNull)
            }
        }
    }

    fun deletePlaylist(playlistId: String): JsonObject = buildJsonObject {
        put("p_playlist_id", playlistId)
    }

    fun addTrack(playlistId: String, track: SharedPlaylistTrackInput): JsonObject {
        val trackObj = json.encodeToJsonElement(
            track.copy(durationSec = track.durationSec.coerceAtLeast(0)),
        ) as JsonObject
        return buildJsonObject {
            put("p_playlist_id", playlistId)
            put("p_track", trackObj)
        }
    }

    fun removeTrack(playlistId: String, trackRowId: String): JsonObject = buildJsonObject {
        put("p_playlist_id", playlistId)
        put("p_track_row_id", trackRowId)
    }

    fun moveTrack(playlistId: String, trackRowId: String, afterTrackRowId: String?): JsonObject = buildJsonObject {
        put("p_playlist_id", playlistId)
        put("p_track_row_id", trackRowId)
        if (afterTrackRowId != null) {
            put("p_after_track_row_id", afterTrackRowId)
        } else {
            put("p_after_track_row_id", JsonNull)
        }
    }

    /** Chunks up to [MAX_PLAYLIST_TRACKS] tracks into [IMPORT_BATCH_SIZE] batches with 1-based `sourceIndex`. */
    fun buildImportBatches(tracks: List<SharedPlaylistTrackInput>): List<List<SharedPlaylistImportBatchItem>> {
        if (tracks.isEmpty()) return emptyList()
        val capped = tracks.take(MAX_PLAYLIST_TRACKS)
        return capped.mapIndexed { index, track ->
            val sourceIndex = (index + 1).coerceAtMost(MAX_SOURCE_INDEX)
            SharedPlaylistImportBatchItem(
                sourceIndex = sourceIndex,
                trackId = track.trackId,
                title = track.title,
                artists = track.artists,
                album = track.album,
                durationSec = track.durationSec,
                thumbnailUrl = track.thumbnailUrl,
                isVideo = track.isVideo,
                explicit = track.explicit,
            )
        }.chunked(IMPORT_BATCH_SIZE)
    }
}

/** Remote data source abstraction for testability without a live Supabase instance. */
interface SharedPlaylistRemote {
    suspend fun fetchPlaylists(spaceId: String): List<SharedPlaylist>
    suspend fun fetchTracks(playlistId: String): List<SharedPlaylistTrack>
    suspend fun createPlaylist(args: JsonObject): String
    suspend fun importTracksBatch(args: JsonObject): SharedPlaylistImportResult
    suspend fun finalizeImport(args: JsonObject)
    suspend fun renamePlaylist(args: JsonObject)
    suspend fun deletePlaylist(args: JsonObject): Boolean
    suspend fun addTrack(args: JsonObject): String
    suspend fun removeTrack(args: JsonObject): Boolean
    suspend fun moveTrack(args: JsonObject): Double
}

/** Realtime invalidation abstraction for testability without live WebSockets. */
interface SharedPlaylistRealtimeSource {
    /** Emits invalidation ticks for [spaceId] from `shared_playlists` INSERT/UPDATE and `private_spaces` UPDATE. */
    fun invalidations(spaceId: String): Flow<Unit>
    /** Emits when the Realtime transport transitions back to connected. */
    fun reconnects(): Flow<Unit>
    suspend fun disconnect()
}

class SupabaseSharedPlaylistRemote(
    private val client: SupabaseClient,
) : SharedPlaylistRemote {
    val lastDiagnostic = MutableStateFlow<SharedPlaylistLoadDiagnostic?>(null)
    private fun onDiagnostic(diag: SharedPlaylistLoadDiagnostic) {
        lastDiagnostic.value = diag
    }

    private fun requireAuthenticated() {
        if (client.auth.currentUserOrNull() == null) {
            throw IllegalStateException("not_authenticated")
        }
    }

    override suspend fun fetchPlaylists(spaceId: String): List<SharedPlaylist> {
        requireAuthenticated()
        return client.postgrest.from("shared_playlists")
            .select {
                filter { eq("space_id", spaceId) }
                order("updated_at", Order.DESCENDING)
            }
            .decodeList<SharedPlaylist>()
    }

    override suspend fun fetchTracks(playlistId: String): List<SharedPlaylistTrack> {
        val startMs = System.currentTimeMillis()
        val userId = client.auth.currentUserOrNull()?.id
        val hasSession = client.auth.currentSessionOrNull() != null
        onDiagnostic(
            SharedPlaylistLoadDiagnostic(
                requestedPlaylistId = playlistId,
                hasSession = hasSession,
                requestStarted = true,
            ),
        )
        var rawCount: Int? = null
        return try {
            requireAuthenticated()
            val result = client.postgrest.from("shared_playlist_tracks")
                .select {
                    filter { eq("playlist_id", playlistId) }
                    order("position", Order.ASCENDING)
                    order("id", Order.ASCENDING)
                }
            rawCount = runCatching {
                Json.parseToJsonElement(result.data).let { el -> (el as? JsonArray)?.size ?: -1 }
            }.getOrDefault(-1).takeIf { it >= 0 }
            val tracks = result.decodeList<SharedPlaylistTrack>()
            val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            val returnedPlaylistIds = tracks.mapTo(LinkedHashSet()) { it.playlistId }
            val allMatch = if (tracks.isEmpty()) null else returnedPlaylistIds.all { it == playlistId }
            val rejected = rawCount?.let { (it - tracks.size).coerceAtLeast(0) }
            onDiagnostic(
                SharedPlaylistLoadDiagnostic(
                    requestedPlaylistId = playlistId,
                    hasSession = hasSession,
                    requestStarted = true,
                    requestCompleted = true,
                    durationMs = durationMs,
                    cancelled = false,
                    errorDetail = null,
                    rawRowCount = rawCount,
                    mappedRowCount = tracks.size,
                    rejectedOrSkippedCount = rejected,
                    allRowsMatchPlaylistId = allMatch,
                ),
            )
            runCatching {
                android.util.Log.i(
                    "EverwaveTracks",
                    "fetchTracks ok: userId=$userId hasSession=$hasSession playlistId=$playlistId rawRows=$rawCount mapped=${tracks.size} returnedPlaylistIds=$returnedPlaylistIds",
                )
            }
            tracks
        } catch (e: CancellationException) {
            val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            onDiagnostic(
                SharedPlaylistLoadDiagnostic(
                    requestedPlaylistId = playlistId,
                    hasSession = hasSession,
                    requestStarted = true,
                    requestCompleted = false,
                    durationMs = durationMs,
                    cancelled = true,
                    rawRowCount = rawCount,
                ),
            )
            throw e
        } catch (t: Throwable) {
            val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            val safeMsg = SharedPlaylistLoadDiagnostic.sanitizeDiagnosticError(t.message)
            val detail = listOfNotNull(t.javaClass.simpleName, safeMsg).joinToString(": ")
            onDiagnostic(
                SharedPlaylistLoadDiagnostic(
                    requestedPlaylistId = playlistId,
                    hasSession = hasSession,
                    requestStarted = true,
                    requestCompleted = false,
                    durationMs = durationMs,
                    cancelled = false,
                    errorDetail = detail,
                    rawRowCount = rawCount,
                    mappedRowCount = if (rawCount != null) 0 else null,
                    rejectedOrSkippedCount = rawCount,
                ),
            )
            runCatching {
                android.util.Log.w(
                    "EverwaveTracks",
                    "fetchTracks failed: userId=$userId hasSession=$hasSession playlistId=$playlistId error=$detail",
                )
            }
            throw t
        }
    }

    override suspend fun createPlaylist(args: JsonObject): String {
        requireAuthenticated()
        return client.postgrest.rpc("create_shared_playlist", args).decodeAs<String>()
    }

    override suspend fun importTracksBatch(args: JsonObject): SharedPlaylistImportResult {
        requireAuthenticated()
        return client.postgrest.rpc("import_shared_playlist_tracks", args)
            .decodeAs<SharedPlaylistImportResult>()
    }

    override suspend fun finalizeImport(args: JsonObject) {
        requireAuthenticated()
        client.postgrest.rpc("finalize_shared_playlist_import", args)
    }

    override suspend fun renamePlaylist(args: JsonObject) {
        requireAuthenticated()
        client.postgrest.rpc("rename_shared_playlist", args)
    }

    override suspend fun deletePlaylist(args: JsonObject): Boolean {
        requireAuthenticated()
        return client.postgrest.rpc("delete_shared_playlist", args).decodeAs<Boolean>()
    }

    override suspend fun addTrack(args: JsonObject): String {
        requireAuthenticated()
        return client.postgrest.rpc("add_shared_playlist_track", args).decodeAs<String>()
    }

    override suspend fun removeTrack(args: JsonObject): Boolean {
        requireAuthenticated()
        return client.postgrest.rpc("remove_shared_playlist_track", args).decodeAs<Boolean>()
    }

    override suspend fun moveTrack(args: JsonObject): Double {
        requireAuthenticated()
        return client.postgrest.rpc("move_shared_playlist_track", args).decodeAs<Double>()
    }
}

class SupabaseSharedPlaylistRealtimeSource(
    private val client: SupabaseClient,
) : SharedPlaylistRealtimeSource {

    @Volatile
    private var activeChannel: RealtimeChannel? = null

    override fun invalidations(spaceId: String): Flow<Unit> = kotlinx.coroutines.flow.flow {
        disconnect()
        val channel = client.realtime.channel("shared-playlists-$spaceId")
        activeChannel = channel
        try {
            val playlistInserts = channel.postgresChangeFlow<PostgresAction.Insert>(schema = "public") {
                table = "shared_playlists"
                filter("space_id", FilterOperator.EQ, spaceId)
            }
            val playlistUpdates = channel.postgresChangeFlow<PostgresAction.Update>(schema = "public") {
                table = "shared_playlists"
                filter("space_id", FilterOperator.EQ, spaceId)
            }
            val spaceUpdates = channel.postgresChangeFlow<PostgresAction.Update>(schema = "public") {
                table = "private_spaces"
                filter("id", FilterOperator.EQ, spaceId)
            }
            channel.subscribe()
            merge(playlistInserts, playlistUpdates, spaceUpdates).collect {
                emit(Unit)
            }
        } finally {
            if (activeChannel === channel) activeChannel = null
            runCatching { client.realtime.removeChannel(channel) }
        }
    }

    override fun reconnects(): Flow<Unit> = kotlinx.coroutines.flow.flow {
        var wasDisconnected = false
        client.realtime.status.collect { status ->
            when (status) {
                Realtime.Status.DISCONNECTED -> wasDisconnected = true
                Realtime.Status.CONNECTED -> {
                    if (wasDisconnected) {
                        wasDisconnected = false
                        emit(Unit)
                    }
                }
                else -> Unit
            }
        }
    }

    override suspend fun disconnect() {
        val channel = activeChannel ?: return
        activeChannel = null
        runCatching { client.realtime.removeChannel(channel) }
    }
}

class SupabaseSharedPlaylistRepository(
    private val remote: SharedPlaylistRemote,
    private val realtimeSource: SharedPlaylistRealtimeSource,
    private val scope: CoroutineScope,
    private val debounceMs: Long = SharedPlaylistRpcArgs.REALTIME_DEBOUNCE_MS,
) : SharedPlaylistRepository {

    constructor(
        client: SupabaseClient,
        scope: CoroutineScope,
    ) : this(
        remote = SupabaseSharedPlaylistRemote(client),
        realtimeSource = SupabaseSharedPlaylistRealtimeSource(client),
        scope = scope,
    )

    private val _lastTrackLoadDiagnostic = MutableStateFlow<SharedPlaylistLoadDiagnostic?>(null)
    override val lastTrackLoadDiagnostic: StateFlow<SharedPlaylistLoadDiagnostic?> = _lastTrackLoadDiagnostic.asStateFlow()

    private val _playlists = MutableStateFlow<List<SharedPlaylist>>(emptyList())
    override val playlists: StateFlow<List<SharedPlaylist>> = _playlists.asStateFlow()

    private val _tracksByPlaylist = MutableStateFlow<Map<String, List<SharedPlaylistTrack>>>(emptyMap())
    override val tracksByPlaylist: StateFlow<Map<String, List<SharedPlaylistTrack>>> = _tracksByPlaylist.asStateFlow()

    private val _isSyncing = MutableStateFlow(false)
    override val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private var activeSpaceId: String? = null
    private var openPlaylistId: String? = null
    private var realtimeJob: Job? = null
    private var reconnectJob: Job? = null
    private var debounceJob: Job? = null
    private var disconnectJob: Job? = null

    override suspend fun fetchPlaylists(spaceId: String): List<SharedPlaylist> {
        _isSyncing.value = true
        return try {
            val loaded = remote.fetchPlaylists(spaceId)
            val currentActive = activeSpaceId
            if (currentActive == null || currentActive == spaceId) {
                _playlists.value = loaded
                val validIds = loaded.mapTo(HashSet()) { it.id }
                _tracksByPlaylist.value = _tracksByPlaylist.value.filterKeys { it in validIds }
                _lastError.value = null
            }
            loaded
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            _lastError.value = EverwaveErrors.friendlyMessage(t, "Couldn't load shared playlists.")
            throw t
        } finally {
            _isSyncing.value = false
        }
    }

    override suspend fun fetchTracks(playlistId: String, setAsActive: Boolean): List<SharedPlaylistTrack> {
        if (setAsActive) {
            openPlaylistId = playlistId
        }
        _isSyncing.value = true
        val startMs = System.currentTimeMillis()
        _lastTrackLoadDiagnostic.value = SharedPlaylistLoadDiagnostic(
            requestedPlaylistId = playlistId,
            requestStarted = true,
        )
        return try {
            val loaded = remote.fetchTracks(playlistId)
            val remoteDiag = (remote as? SupabaseSharedPlaylistRemote)?.lastDiagnostic?.value
            val durationMs = remoteDiag?.durationMs ?: (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            val allMatch = if (loaded.isEmpty()) null else loaded.all { it.playlistId == playlistId }
            _lastTrackLoadDiagnostic.value = remoteDiag ?: SharedPlaylistLoadDiagnostic(
                requestedPlaylistId = playlistId,
                requestStarted = true,
                requestCompleted = true,
                durationMs = durationMs,
                cancelled = false,
                errorDetail = null,
                rawRowCount = loaded.size,
                mappedRowCount = loaded.size,
                rejectedOrSkippedCount = 0,
                allRowsMatchPlaylistId = allMatch,
            )
            _tracksByPlaylist.value = _tracksByPlaylist.value + (playlistId to loaded)
            _lastError.value = null
            loaded
        } catch (e: CancellationException) {
            val remoteDiag = (remote as? SupabaseSharedPlaylistRemote)?.lastDiagnostic?.value
            val durationMs = remoteDiag?.durationMs ?: (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            _lastTrackLoadDiagnostic.value = remoteDiag ?: SharedPlaylistLoadDiagnostic(
                requestedPlaylistId = playlistId,
                requestStarted = true,
                requestCompleted = false,
                durationMs = durationMs,
                cancelled = true,
            )
            throw e
        } catch (t: Throwable) {
            val remoteDiag = (remote as? SupabaseSharedPlaylistRemote)?.lastDiagnostic?.value
            val durationMs = remoteDiag?.durationMs ?: (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            val safeMsg = SharedPlaylistLoadDiagnostic.sanitizeDiagnosticError(t.message)
            _lastTrackLoadDiagnostic.value = remoteDiag ?: SharedPlaylistLoadDiagnostic(
                requestedPlaylistId = playlistId,
                requestStarted = true,
                requestCompleted = false,
                durationMs = durationMs,
                cancelled = false,
                errorDetail = listOfNotNull(t.javaClass.simpleName, safeMsg).joinToString(": "),
            )
            _lastError.value = EverwaveErrors.friendlyMessage(t, "Couldn't load playlist tracks.")
            throw t
        } finally {
            _isSyncing.value = false
        }
    }

    override suspend fun createPlaylist(
        spaceId: String,
        name: String,
        description: String,
        importStatus: SharedPlaylistImportStatus,
    ): String {
        val args = SharedPlaylistRpcArgs.createPlaylist(spaceId, name, description, importStatus)
        val playlistId = remote.createPlaylist(args)
        runCatching { fetchPlaylists(spaceId) }
        return playlistId
    }

    override suspend fun importTracksBatch(
        playlistId: String,
        tracks: List<SharedPlaylistImportBatchItem>,
        finalize: Boolean,
    ): SharedPlaylistImportResult {
        val args = SharedPlaylistRpcArgs.importTracksBatch(playlistId, tracks, finalize)
        val result = remote.importTracksBatch(args)
        if (finalize) {
            activeSpaceId?.let { runCatching { fetchPlaylists(it) } }
        }
        return result
    }

    override suspend fun importTracksInBatches(
        playlistId: String,
        tracks: List<SharedPlaylistTrackInput>,
        startingBatchIndex: Int,
        priorProgress: SharedPlaylistImportProgress?,
        onProgress: (SharedPlaylistImportProgress) -> Unit,
    ): SharedPlaylistImportProgress {
        val items = tracks.take(SharedPlaylistRpcArgs.MAX_PLAYLIST_TRACKS).mapIndexed { index, track ->
            SharedPlaylistImportBatchItem(
                sourceIndex = (index + 1).coerceAtMost(SharedPlaylistRpcArgs.MAX_SOURCE_INDEX),
                trackId = track.trackId,
                title = track.title,
                artists = track.artists,
                album = track.album,
                durationSec = track.durationSec,
                thumbnailUrl = track.thumbnailUrl,
                isVideo = track.isVideo,
                explicit = track.explicit,
            )
        }
        return importPreparedBatches(playlistId, items, startingBatchIndex, priorProgress, onProgress)
    }

    override suspend fun importPreparedBatches(
        playlistId: String,
        items: List<SharedPlaylistImportBatchItem>,
        startingBatchIndex: Int,
        priorProgress: SharedPlaylistImportProgress?,
        onProgress: (SharedPlaylistImportProgress) -> Unit,
    ): SharedPlaylistImportProgress {
        val batches = items
            .filter { it.sourceIndex in 1..SharedPlaylistRpcArgs.MAX_SOURCE_INDEX }
            .take(SharedPlaylistRpcArgs.MAX_PLAYLIST_TRACKS)
            .chunked(SharedPlaylistRpcArgs.IMPORT_BATCH_SIZE)
        val totalCandidates = items.size
        val extraTruncated = (totalCandidates - SharedPlaylistRpcArgs.MAX_PLAYLIST_TRACKS).coerceAtLeast(0)

        if (batches.isEmpty()) {
            finalizeImport(playlistId, SharedPlaylistImportStatus.READY)
            val done = SharedPlaylistImportProgress(
                playlistId = playlistId,
                totalCandidates = totalCandidates,
                completedBatches = 0,
                totalBatches = 0,
                status = SharedPlaylistImportStatus.READY,
            )
            onProgress(done)
            return done
        }

        var progress = (priorProgress ?: SharedPlaylistImportProgress(
            playlistId = playlistId,
            totalCandidates = totalCandidates,
            completedBatches = startingBatchIndex.coerceIn(0, batches.size),
            totalBatches = batches.size,
            truncatedCount = extraTruncated,
        )).copy(failedBatchIndex = null, lastError = null, status = SharedPlaylistImportStatus.IMPORTING)
        onProgress(progress)

        for (batchIndex in startingBatchIndex.coerceAtLeast(0) until batches.size) {
            val isLast = batchIndex == batches.lastIndex
            try {
                val result = importTracksBatch(
                    playlistId = playlistId,
                    tracks = batches[batchIndex],
                    finalize = isLast,
                )
                progress = progress.copy(
                    completedBatches = batchIndex + 1,
                    importedCount = progress.importedCount + result.imported,
                    skippedCount = progress.skippedCount + result.skipped,
                    rejectedCount = progress.rejectedCount + result.rejected,
                    truncatedCount = progress.truncatedCount + result.truncated,
                    totalTracksInPlaylist = result.totalTracks,
                    status = result.importStatus,
                    failedBatchIndex = null,
                    lastError = null,
                )
                onProgress(progress)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                val failed = progress.copy(
                    status = SharedPlaylistImportStatus.FAILED,
                    failedBatchIndex = batchIndex,
                    lastError = EverwaveErrors.friendlyMessage(t, "Import failed on batch ${batchIndex + 1}."),
                )
                onProgress(failed)
                return failed
            }
        }
        return progress
    }

    override suspend fun finalizeImport(playlistId: String, status: SharedPlaylistImportStatus) {
        remote.finalizeImport(SharedPlaylistRpcArgs.finalizeImport(playlistId, status))
        activeSpaceId?.let { runCatching { fetchPlaylists(it) } }
    }

    override suspend fun renamePlaylist(playlistId: String, name: String, description: String?) {
        remote.renamePlaylist(SharedPlaylistRpcArgs.renamePlaylist(playlistId, name, description))
        activeSpaceId?.let { runCatching { fetchPlaylists(it) } }
    }

    override suspend fun deletePlaylist(playlistId: String): Boolean {
        val deleted = remote.deletePlaylist(SharedPlaylistRpcArgs.deletePlaylist(playlistId))
        if (deleted) {
            if (openPlaylistId == playlistId) openPlaylistId = null
            _playlists.value = _playlists.value.filterNot { it.id == playlistId }
            _tracksByPlaylist.value = _tracksByPlaylist.value - playlistId
        }
        return deleted
    }

    override suspend fun addTrack(playlistId: String, track: SharedPlaylistTrackInput): String {
        val trackRowId = remote.addTrack(SharedPlaylistRpcArgs.addTrack(playlistId, track))
        runCatching { fetchTracks(playlistId) }
        return trackRowId
    }

    override suspend fun removeTrack(playlistId: String, trackRowId: String): Boolean {
        val removed = remote.removeTrack(SharedPlaylistRpcArgs.removeTrack(playlistId, trackRowId))
        if (removed) {
            runCatching { fetchTracks(playlistId) }
        }
        return removed
    }

    override suspend fun moveTrack(
        playlistId: String,
        trackRowId: String,
        afterTrackRowId: String?,
    ): Double {
        val newPos = remote.moveTrack(SharedPlaylistRpcArgs.moveTrack(playlistId, trackRowId, afterTrackRowId))
        runCatching { fetchTracks(playlistId) }
        return newPos
    }

    override fun startRealtime(spaceId: String) {
        if (activeSpaceId == spaceId && realtimeJob?.isActive == true) return
        val switchingSpace = activeSpaceId != null && activeSpaceId != spaceId
        stopRealtime()
        if (switchingSpace) {
            openPlaylistId = null
            _playlists.value = emptyList()
            _tracksByPlaylist.value = emptyMap()
            _lastError.value = null
        }
        activeSpaceId = spaceId
        val pendingDisconnect = disconnectJob
        realtimeJob = scope.launch {
            pendingDisconnect?.join()
            if (activeSpaceId != spaceId) return@launch
            runCatching {
                realtimeSource.invalidations(spaceId).collect {
                    scheduleDebouncedRefresh(spaceId)
                }
            }
        }
        reconnectJob = scope.launch {
            pendingDisconnect?.join()
            if (activeSpaceId != spaceId) return@launch
            runCatching {
                realtimeSource.reconnects().collect {
                    scheduleDebouncedRefresh(spaceId, immediate = true)
                }
            }
        }
    }

    override fun stopRealtime() {
        val oldRealtime = realtimeJob
        val oldReconnect = reconnectJob
        realtimeJob = null
        reconnectJob = null
        debounceJob?.cancel()
        debounceJob = null
        oldRealtime?.cancel()
        oldReconnect?.cancel()
        val prevDisconnect = disconnectJob
        disconnectJob = scope.launch {
            prevDisconnect?.join()
            oldRealtime?.join()
            oldReconnect?.join()
            realtimeSource.disconnect()
        }
    }

    override fun onAppForeground() {
        val spaceId = activeSpaceId ?: return
        scheduleDebouncedRefresh(spaceId, immediate = true)
    }

    override fun clear() {
        activeSpaceId = null
        openPlaylistId = null
        stopRealtime()
        _playlists.value = emptyList()
        _tracksByPlaylist.value = emptyMap()
        _isSyncing.value = false
        _lastError.value = null
        _lastTrackLoadDiagnostic.value = null
    }

    private fun scheduleDebouncedRefresh(spaceId: String, immediate: Boolean = false) {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            if (!immediate && debounceMs > 0) delay(debounceMs)
            if (activeSpaceId != spaceId) return@launch
            val refreshedPlaylists = runCatching { fetchPlaylists(spaceId) }.getOrNull()
            val currentPlaylist = openPlaylistId ?: return@launch
            val stillExists = refreshedPlaylists?.any { it.id == currentPlaylist }
                ?: _playlists.value.any { it.id == currentPlaylist }
            if (stillExists) {
                runCatching { fetchTracks(currentPlaylist) }
            }
        }
    }
}
