package com.prism.music

import com.prism.music.data.everwave.EverwaveErrors
import com.prism.music.data.everwave.SharedPlaylist
import com.prism.music.data.everwave.SharedPlaylistImportResult
import com.prism.music.data.everwave.SharedPlaylistImportStatus
import com.prism.music.data.everwave.SharedPlaylistRealtimeSource
import com.prism.music.data.everwave.SharedPlaylistRemote
import com.prism.music.data.everwave.SharedPlaylistRpcArgs
import com.prism.music.data.everwave.SharedPlaylistTrack
import com.prism.music.data.everwave.SharedPlaylistTrackInput
import com.prism.music.data.everwave.SharedTrackAlbumInput
import com.prism.music.data.everwave.SharedTrackArtist
import com.prism.music.data.everwave.SupabaseSharedPlaylistRepository
import com.prism.music.data.everwave.toAlbumInput
import com.prism.music.data.everwave.toArtistNames
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SharedPlaylistRepositoryTest {

    private val json = Json { ignoreUnknownKeys = true }

    private class FakeRemote : SharedPlaylistRemote {
        var playlistsResponse: List<SharedPlaylist> = emptyList()
        var tracksResponse: List<SharedPlaylistTrack> = emptyList()
        var fetchPlaylistsCalls = 0
        var fetchTracksCalls = 0
        var createdId = "pl-1"
        var deletedResult = true
        var addedTrackRowId = "row-1"
        var removedResult = true
        var movedPosition = 1536.0
        var failNextBatch = false
        var errorToThrow: Throwable? = null
        val createCalls = mutableListOf<kotlinx.serialization.json.JsonObject>()
        val addCalls = mutableListOf<kotlinx.serialization.json.JsonObject>()
        val batchCalls = mutableListOf<kotlinx.serialization.json.JsonObject>()
        var finalizeCalls = 0

        override suspend fun fetchPlaylists(spaceId: String): List<SharedPlaylist> {
            errorToThrow?.let { throw it }
            fetchPlaylistsCalls++
            return playlistsResponse
        }

        override suspend fun fetchTracks(playlistId: String): List<SharedPlaylistTrack> {
            errorToThrow?.let { throw it }
            fetchTracksCalls++
            return tracksResponse
        }

        override suspend fun createPlaylist(args: kotlinx.serialization.json.JsonObject): String {
            errorToThrow?.let { throw it }
            createCalls += args
            return createdId
        }

        override suspend fun importTracksBatch(args: kotlinx.serialization.json.JsonObject): SharedPlaylistImportResult {
            batchCalls += args
            if (failNextBatch) {
                failNextBatch = false
                throw IllegalStateException("UnknownHostException: offline")
            }
            val tracksCount = args["p_tracks"]!!.jsonArray.size
            val finalize = args["p_finalize"]!!.jsonPrimitive.boolean
            return SharedPlaylistImportResult(
                imported = tracksCount,
                skipped = 0,
                rejected = 0,
                truncated = 0,
                totalTracks = tracksCount,
                importStatus = if (finalize) SharedPlaylistImportStatus.READY else SharedPlaylistImportStatus.IMPORTING,
            )
        }

        override suspend fun finalizeImport(args: kotlinx.serialization.json.JsonObject) {
            finalizeCalls++
        }

        override suspend fun renamePlaylist(args: kotlinx.serialization.json.JsonObject) {
            errorToThrow?.let { throw it }
        }

        override suspend fun deletePlaylist(args: kotlinx.serialization.json.JsonObject): Boolean = deletedResult

        override suspend fun addTrack(args: kotlinx.serialization.json.JsonObject): String {
            addCalls += args
            return addedTrackRowId
        }

        override suspend fun removeTrack(args: kotlinx.serialization.json.JsonObject): Boolean = removedResult

        override suspend fun moveTrack(args: kotlinx.serialization.json.JsonObject): Double = movedPosition
    }

    private class FakeRealtimeSource : SharedPlaylistRealtimeSource {
        val invalidationEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
        val reconnectEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
        var disconnectCalls = 0

        override fun invalidations(spaceId: String): Flow<Unit> = invalidationEvents
        override fun reconnects(): Flow<Unit> = reconnectEvents
        override suspend fun disconnect() {
            disconnectCalls++
        }
    }

    private fun sampleInput(index: Int) = SharedPlaylistTrackInput(
        trackId = "dQw4w9WgX${index.toString().padStart(2, '0')}".take(11),
        title = "Track $index",
        artists = listOf("Artist $index", "Featured $index"),
        album = SharedTrackAlbumInput(name = "Album $index", artists = listOf("Artist $index")),
        durationSec = 180 + index,
        thumbnailUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
    )

    @Test
    fun modelSerializationAndDeserializationMatchesBackendSchema() {
        val playlistJson = """
            {
              "id": "11111111-1111-1111-1111-111111111111",
              "space_id": "22222222-2222-2222-2222-222222222222",
              "name": "Road Trip",
              "description": "Weekend mix",
              "import_status": "importing",
              "created_by": "33333333-3333-3333-3333-333333333333",
              "updated_by": "33333333-3333-3333-3333-333333333333",
              "version": 4,
              "created_at": "2026-12-22T00:00:00Z",
              "updated_at": "2026-12-22T00:05:00Z"
            }
        """.trimIndent()
        val playlist = json.decodeFromString<SharedPlaylist>(playlistJson)
        assertEquals("Road Trip", playlist.name)
        assertEquals(SharedPlaylistImportStatus.IMPORTING, playlist.importStatus)
        assertEquals(4, playlist.version)

        val trackJson = """
            {
              "id": "44444444-4444-4444-4444-444444444444",
              "playlist_id": "11111111-1111-1111-1111-111111111111",
              "space_id": "22222222-2222-2222-2222-222222222222",
              "provider": "ytm",
              "track_id": "dQw4w9WgXcQ",
              "title": "Never Gonna Give You Up",
              "artists_json": [{"name": "Rick Astley", "id": "UC123"}],
              "album_json": {"title": "Whenever You Need Somebody", "id": "MPRE123"},
              "duration_sec": 213,
              "thumbnail_url": "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
              "is_video": false,
              "explicit": false,
              "position": 1024.0,
              "added_by": "33333333-3333-3333-3333-333333333333",
              "added_at": "2026-12-22T00:01:00Z"
            }
        """.trimIndent()
        val track = json.decodeFromString<SharedPlaylistTrack>(trackJson)
        assertEquals("dQw4w9WgXcQ", track.trackId)
        assertEquals("Rick Astley", track.artists.single().name)
        assertEquals("Whenever You Need Somebody", track.album?.title)
        assertEquals(1024.0, track.position, 0.001)

        val importResultJson = """
            {"imported": 95, "skipped": 3, "rejected": 2, "truncated": 0, "total_tracks": 95, "import_status": "ready"}
        """.trimIndent()
        val result = json.decodeFromString<SharedPlaylistImportResult>(importResultJson)
        assertEquals(95, result.imported)
        assertEquals(3, result.skipped)
        assertEquals(2, result.rejected)
        assertEquals(SharedPlaylistImportStatus.READY, result.importStatus)
    }

    @Test
    fun rpcArgsConstructExpectedFieldsIncludingCreateSpaceIdAndNestedAddTrack() = runTest {
        val createArgs = SharedPlaylistRpcArgs.createPlaylist(
            spaceId = "space-123",
            name = "  Chill Vibes  ",
            description = "  Late night ",
            importStatus = SharedPlaylistImportStatus.IMPORTING,
        )
        assertEquals("space-123", createArgs["p_space_id"]!!.jsonPrimitive.content)
        assertEquals("Chill Vibes", createArgs["p_name"]!!.jsonPrimitive.content)
        assertEquals("Late night", createArgs["p_description"]!!.jsonPrimitive.content)
        assertEquals("importing", createArgs["p_import_status"]!!.jsonPrimitive.content)

        val addArgs = SharedPlaylistRpcArgs.addTrack("pl-1", sampleInput(1))
        val expectedAddJson = json.parseToJsonElement(
            """
            {
              "p_playlist_id": "pl-1",
              "p_track": {
                "track_id": "dQw4w9WgX01",
                "title": "Track 1",
                "artists": ["Artist 1", "Featured 1"],
                "album": {"name": "Album 1", "artists": ["Artist 1"]},
                "duration_sec": 181,
                "thumbnail_url": "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
                "is_video": false,
                "explicit": false
              }
            }
            """.trimIndent(),
        )
        assertEquals(expectedAddJson, addArgs)

        val nullableInput = SharedPlaylistTrackInput(
            trackId = "dQw4w9WgXcQ",
            title = "No Album",
            artists = listOf(SharedTrackArtist("Artist")).toArtistNames(),
            album = null,
            thumbnailUrl = null,
        )
        val expectedNullableAddJson = json.parseToJsonElement(
            """
            {
              "p_playlist_id": "pl-1",
              "p_track": {
                "track_id": "dQw4w9WgXcQ",
                "title": "No Album",
                "artists": ["Artist"],
                "duration_sec": 0,
                "is_video": false,
                "explicit": false
              }
            }
            """.trimIndent(),
        )
        assertEquals(expectedNullableAddJson, SharedPlaylistRpcArgs.addTrack("pl-1", nullableInput))

        val batchArgs = SharedPlaylistRpcArgs.importTracksBatch(
            playlistId = "pl-1",
            tracks = SharedPlaylistRpcArgs.buildImportBatches(listOf(sampleInput(1))).single(),
            finalize = true,
        )
        val expectedBatchJson = json.parseToJsonElement(
            """
            {
              "p_playlist_id": "pl-1",
              "p_tracks": [
                {
                  "source_index": 1,
                  "track_id": "dQw4w9WgX01",
                  "title": "Track 1",
                  "artists": ["Artist 1", "Featured 1"],
                  "album": {"name": "Album 1", "artists": ["Artist 1"]},
                  "duration_sec": 181,
                  "thumbnail_url": "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
                  "is_video": false,
                  "explicit": false
                }
              ],
              "p_finalize": true
            }
            """.trimIndent(),
        )
        assertEquals(expectedBatchJson, batchArgs)
        val sourceIdxPrim = batchArgs["p_tracks"]!!.jsonArray[0].jsonObject["source_index"]!!.jsonPrimitive
        assertFalse(sourceIdxPrim.isString)
        assertEquals("1", sourceIdxPrim.content)

        val convertedAlbum = com.prism.music.data.everwave.SharedTrackAlbum(title = "Legacy").toAlbumInput(listOf("Artist A"))
        assertEquals(SharedTrackAlbumInput("Legacy", listOf("Artist A")), convertedAlbum)

        val renameNullDesc = SharedPlaylistRpcArgs.renamePlaylist("pl-1", "Renamed", null)
        assertEquals("pl-1", renameNullDesc["p_playlist_id"]!!.jsonPrimitive.content)
        assertEquals("Renamed", renameNullDesc["p_name"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, renameNullDesc["p_description"])

        val moveBeginning = SharedPlaylistRpcArgs.moveTrack("pl-1", "row-2", null)
        assertEquals("pl-1", moveBeginning["p_playlist_id"]!!.jsonPrimitive.content)
        assertEquals("row-2", moveBeginning["p_track_row_id"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, moveBeginning["p_after_track_row_id"])

        val remote = FakeRemote()
        val repo = SupabaseSharedPlaylistRepository(remote, FakeRealtimeSource(), backgroundScope)
        assertEquals("pl-1", repo.createPlaylist("space-123", "Road Trip"))
        assertEquals("space-123", remote.createCalls.single()["p_space_id"]!!.jsonPrimitive.content)
        assertEquals("row-1", repo.addTrack("pl-1", sampleInput(1)))
        assertTrue("p_track" in remote.addCalls.single())
    }

    @Test
    fun buildImportBatchesChunksBy100PreservesSourceIndexAndCapsAt1000() {
        val inputs = (1..1050).map { sampleInput(it) }
        val batches = SharedPlaylistRpcArgs.buildImportBatches(inputs)
        assertEquals(10, batches.size)
        assertEquals(100, batches[0].size)
        assertEquals(100, batches[9].size)
        assertEquals(1, batches.first().first().sourceIndex)
        assertEquals(1000, batches.last().last().sourceIndex)
    }

    @Test
    fun importTracksInBatchesSupportsRetryPreservingProgress() = runTest {
        val remote = FakeRemote()
        val realtime = FakeRealtimeSource()
        val repo = SupabaseSharedPlaylistRepository(remote, realtime, backgroundScope, debounceMs = 250L)

        val inputs = (1..250).map { sampleInput(it) } // 3 batches: 100, 100, 50
        remote.failNextBatch = false
        // Fail on 2nd batch
        val failingRemote = object : SharedPlaylistRemote by remote {
            var calls = 0
            override suspend fun importTracksBatch(args: kotlinx.serialization.json.JsonObject): SharedPlaylistImportResult {
                calls++
                if (calls == 2) throw IllegalStateException("UnknownHostException: timeout")
                return remote.importTracksBatch(args)
            }
        }
        val retryRepo = SupabaseSharedPlaylistRepository(failingRemote, realtime, backgroundScope, debounceMs = 250L)

        val failedProgress = retryRepo.importTracksInBatches("pl-1", inputs)
        assertEquals(SharedPlaylistImportStatus.FAILED, failedProgress.status)
        assertEquals(1, failedProgress.failedBatchIndex)
        assertEquals(1, failedProgress.completedBatches)
        assertEquals(100, failedProgress.importedCount)
        assertNotNull(failedProgress.lastError)

        // Retry from failed batch index 1
        val resumed = retryRepo.importTracksInBatches(
            playlistId = "pl-1",
            tracks = inputs,
            startingBatchIndex = failedProgress.failedBatchIndex!!,
            priorProgress = failedProgress,
        )
        assertTrue(resumed.isComplete)
        assertEquals(SharedPlaylistImportStatus.READY, resumed.status)
        assertNull(resumed.failedBatchIndex)
        assertEquals(3, resumed.completedBatches)
        assertEquals(250, resumed.importedCount)
        assertTrue(remote.batchCalls.last()["p_finalize"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun rpcErrorsSurfaceWithoutSilentlySwallowing() = runTest {
        val remote = FakeRemote().apply {
            errorToThrow = IllegalStateException("playlist_limit_reached")
        }
        val repo = SupabaseSharedPlaylistRepository(remote, FakeRealtimeSource(), backgroundScope)

        val thrown = runCatching { repo.fetchPlaylists("space-1") }.exceptionOrNull()
        assertNotNull(thrown)
        assertEquals(
            "This Private Space has reached the 50 shared playlist limit.",
            repo.lastError.value,
        )
        assertEquals(
            "This shared playlist has reached the 1,000 track limit.",
            EverwaveErrors.friendlyMessage(IllegalStateException("track_limit_reached"), "fallback"),
        )
    }

    @Test
    fun realtimeInvalidationDebouncesAndCleanupStopsSubscriptions() = runTest(StandardTestDispatcher()) {
        val remote = FakeRemote().apply {
            playlistsResponse = listOf(
                SharedPlaylist(id = "pl-1", spaceId = "space-1", name = "Favorites"),
            )
        }
        val realtime = FakeRealtimeSource()
        val scope = TestScope(testScheduler)
        val repo = SupabaseSharedPlaylistRepository(remote, realtime, scope, debounceMs = 250L)

        repo.startRealtime("space-1")
        advanceUntilIdle()

        // Burst of 3 invalidation events within 250ms should coalesce into 1 fetchPlaylists call
        realtime.invalidationEvents.emit(Unit)
        advanceTimeBy(100)
        realtime.invalidationEvents.emit(Unit)
        advanceTimeBy(100)
        realtime.invalidationEvents.emit(Unit)
        advanceTimeBy(260)
        advanceUntilIdle()
        assertEquals(1, remote.fetchPlaylistsCalls)
        assertEquals(1, repo.playlists.value.size)

        // Reconnect triggers immediate refetch
        realtime.reconnectEvents.emit(Unit)
        advanceUntilIdle()
        assertEquals(2, remote.fetchPlaylistsCalls)

        // Switching to a different space clears previous space's cached playlists immediately
        repo.startRealtime("space-2")
        assertTrue(repo.playlists.value.isEmpty())
        assertTrue(repo.tracksByPlaylist.value.isEmpty())

        // Clear stops realtime and empties in-memory state
        repo.clear()
        advanceUntilIdle()
        assertTrue(repo.playlists.value.isEmpty())
        assertTrue(repo.tracksByPlaylist.value.isEmpty())
        assertFalse(repo.isSyncing.value)
        assertTrue(realtime.disconnectCalls >= 1)
    }

    @Test
    fun startRealtimeSerializesDisconnectBeforeConnectingReplacement() = runTest(StandardTestDispatcher()) {
        val events = mutableListOf<String>()
        val disconnectGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var disconnectCount = 0
        val orderedRealtime = object : SharedPlaylistRealtimeSource {
            override fun invalidations(spaceId: String): Flow<Unit> {
                events += "connect:$spaceId"
                return emptyFlow()
            }
            override fun reconnects(): Flow<Unit> = emptyFlow()
            override suspend fun disconnect() {
                disconnectCount++
                events += "disconnect:start:$disconnectCount"
                if (disconnectCount == 2) {
                    disconnectGate.await()
                }
                events += "disconnect:end:$disconnectCount"
            }
        }
        val scope = TestScope(testScheduler)
        val repo = SupabaseSharedPlaylistRepository(FakeRemote(), orderedRealtime, scope, debounceMs = 0L)

        repo.startRealtime("space-1")
        advanceUntilIdle()
        assertEquals(listOf("disconnect:start:1", "disconnect:end:1", "connect:space-1"), events)

        // Switching spaces starts a slow disconnect; space-2 must not connect until disconnect completes.
        repo.startRealtime("space-2")
        testScheduler.runCurrent()
        assertFalse("connect:space-2" in events)
        disconnectGate.complete(Unit)
        advanceUntilIdle()
        val endIdx = events.indexOf("disconnect:end:2")
        val connectIdx = events.indexOf("connect:space-2")
        assertTrue("expected disconnect:end:2 before connect:space-2 in $events", endIdx in 0 until connectIdx)
    }

    @Test
    fun prefetchTracksDoesNotOverwriteActivePlaylistForForegroundRefresh() = runTest(StandardTestDispatcher()) {
        val requestedTrackIds = mutableListOf<String>()
        val baseRemote = FakeRemote().apply {
            playlistsResponse = listOf(
                SharedPlaylist(id = "pl-1", spaceId = "space-1", name = "Active"),
                SharedPlaylist(id = "pl-2", spaceId = "space-1", name = "Prefetched"),
            )
        }
        val remote = object : SharedPlaylistRemote by baseRemote {
            override suspend fun fetchTracks(playlistId: String): List<SharedPlaylistTrack> {
                requestedTrackIds += playlistId
                return emptyList()
            }
        }
        val scope = TestScope(testScheduler)
        val repo = SupabaseSharedPlaylistRepository(remote, FakeRealtimeSource(), scope, debounceMs = 0L)

        repo.startRealtime("space-1")
        repo.fetchPlaylists("space-1")
        repo.fetchTracks("pl-1", setAsActive = true)
        repo.fetchTracks("pl-2", setAsActive = false)
        requestedTrackIds.clear()

        repo.onAppForeground()
        advanceUntilIdle()
        assertEquals(listOf("pl-1"), requestedTrackIds)
    }

    @Test
    fun malformedTrackJsonThrowsInsteadOfReturningEmptyList() {
        val malformed = """[{"id":"r1","playlist_id":"pl-1","space_id":"sp-1","track_id":"dQw4w9WgXcQ","title":"Song","position":"not-a-number"}]"""
        val error = runCatching { json.decodeFromString<List<SharedPlaylistTrack>>(malformed) }.exceptionOrNull()
        assertNotNull(error)
    }

    @Test
    fun stringAndObjectArtistsJsonBothDeserializeCleanly() {
        val stringArtists = """
            [
              {
                "id": "r1",
                "playlist_id": "pl-1",
                "space_id": "sp-1",
                "track_id": "dQw4w9WgXcQ",
                "title": "String Artists",
                "artists_json": ["Artist A", "Artist B"],
                "album_json": {"name": "Album Name", "artists": ["Artist A"]},
                "position": 1024.0
              }
            ]
        """.trimIndent()
        val decoded = json.decodeFromString<List<SharedPlaylistTrack>>(stringArtists)
        assertEquals(1, decoded.size)
        assertEquals(listOf("Artist A", "Artist B"), decoded.single().artists.map { it.name })
        assertEquals("Album Name", decoded.single().album?.name)
    }

    @Test
    fun repositoryTracksLoadDiagnosticRecordsSuccessEmptyFailureCancellationAndSanitization() = runTest {
        val remote = FakeRemote().apply {
            tracksResponse = listOf(
                SharedPlaylistTrack("r1", "pl-1", "sp-1", trackId = "dQw4w9WgX01", title = "Secret Song", position = 1024.0),
                SharedPlaylistTrack("r2", "pl-1", "sp-1", trackId = "dQw4w9WgX02", title = "Another Song", position = 2048.0),
            )
        }
        val repo = SupabaseSharedPlaylistRepository(remote, FakeRealtimeSource(), backgroundScope)

        // 1. Two tracks
        repo.fetchTracks("pl-1")
        val twoDiag = repo.lastTrackLoadDiagnostic.value!!
        assertEquals("pl-1", twoDiag.requestedPlaylistId)
        assertTrue(twoDiag.requestStarted)
        assertTrue(twoDiag.requestCompleted)
        assertFalse(twoDiag.cancelled)
        assertEquals(2, twoDiag.rawRowCount)
        assertEquals(2, twoDiag.mappedRowCount)
        assertEquals(0, twoDiag.rejectedOrSkippedCount)
        assertEquals(true, twoDiag.allRowsMatchPlaylistId)

        // 2. Zero tracks
        remote.tracksResponse = emptyList()
        repo.fetchTracks("pl-empty")
        val zeroDiag = repo.lastTrackLoadDiagnostic.value!!
        assertEquals("pl-empty", zeroDiag.requestedPlaylistId)
        assertTrue(zeroDiag.requestCompleted)
        assertEquals(0, zeroDiag.rawRowCount)
        assertEquals(0, zeroDiag.mappedRowCount)

        // 3. Request failure (including credential sanitization)
        remote.errorToThrow = IllegalStateException("Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjMifQ.sig user@example.com failed")
        runCatching { repo.fetchTracks("pl-err") }
        val errDiag = repo.lastTrackLoadDiagnostic.value!!
        assertFalse(errDiag.requestCompleted)
        assertFalse(errDiag.cancelled)
        assertNotNull(errDiag.errorDetail)
        assertFalse(errDiag.errorDetail!!.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(errDiag.errorDetail!!.contains("user@example.com"))

        // 4. Cancellation
        remote.errorToThrow = kotlinx.coroutines.CancellationException("cancelled")
        runCatching { repo.fetchTracks("pl-cancel") }
        val cancelDiag = repo.lastTrackLoadDiagnostic.value!!
        assertTrue(cancelDiag.cancelled)
        assertFalse(cancelDiag.requestCompleted)

        // 5. Report excludes song metadata and credentials
        val report = twoDiag.formatReport(vmLoadingTracks = false, vmError = null, vmTrackCount = 2, uiTrackCount = 2)
        assertFalse(report.contains("Secret Song"))
        assertFalse(report.contains("Another Song"))
        assertTrue(report.contains("requested_playlist_id: pl-1"))
        assertTrue(report.contains("raw_rows_returned: 2"))
        assertTrue(report.contains("mapped_tracks: 2"))
    }
}
