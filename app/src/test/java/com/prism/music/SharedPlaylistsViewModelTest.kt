package com.prism.music

import com.prism.music.data.everwave.ActiveInvitationStatus
import com.prism.music.data.everwave.CreatedInvitation
import com.prism.music.data.everwave.EverwaveAuthRepository
import com.prism.music.data.everwave.EverwaveAuthState
import com.prism.music.data.everwave.EverwaveProfile
import com.prism.music.data.everwave.PrivateSpaceDetails
import com.prism.music.data.everwave.PrivateSpaceRepository
import com.prism.music.data.everwave.SharedPlaylist
import com.prism.music.data.everwave.SharedPlaylistImportBatchItem
import com.prism.music.data.everwave.SharedPlaylistImportProgress
import com.prism.music.data.everwave.SharedPlaylistImportResult
import com.prism.music.data.everwave.SharedPlaylistImportStatus
import com.prism.music.data.everwave.SharedPlaylistRepository
import com.prism.music.data.everwave.SharedPlaylistTrack
import com.prism.music.data.everwave.SharedPlaylistTrackInput
import com.prism.music.data.everwave.SharedTrackArtist
import com.prism.music.data.everwave.SpaceMemberDetails
import com.prism.music.data.everwave.SpaceRole
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.ui.screens.everwave.SharedPlaylistsViewModel
import com.prism.music.ui.screens.everwave.canManageImportingPlaylist
import com.prism.music.ui.screens.everwave.preparePlaylistSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SharedPlaylistsViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeAuthRepo(initial: EverwaveAuthState) : EverwaveAuthRepository {
        private val _state = MutableStateFlow(initial)
        override val authState: StateFlow<EverwaveAuthState> = _state
        override suspend fun signUp(email: String, password: String, displayName: String?) = Unit
        override suspend fun signIn(email: String, password: String) {
            _state.value = EverwaveAuthState.SignedIn("u1", email)
        }
        override suspend fun signOut() {
            _state.value = EverwaveAuthState.SignedOut
        }
        fun emitAuth(state: EverwaveAuthState) {
            _state.value = state
        }
        override suspend fun refreshSession() = Unit
    }

    private class FakeSpaceRepo(var currentSpaceValue: PrivateSpaceDetails? = null) : PrivateSpaceRepository {
        override val currentSpace get() = kotlinx.coroutines.flow.MutableStateFlow(currentSpaceValue)
        override suspend fun fetchProfile() = EverwaveProfile("u1", "Alex")
        override suspend fun updateDisplayName(displayName: String) = EverwaveProfile("u1", displayName)
        override suspend fun fetchCurrentSpace() = currentSpaceValue
        override suspend fun createSpace(name: String?) = currentSpaceValue
        override suspend fun redeemInvitation(token: String) = currentSpaceValue
        override suspend fun createInvitation(ttlMinutes: Int) = CreatedInvitation("tok", "2026-12-31T00:00:00Z")
        override suspend fun getActiveInvitation() = ActiveInvitationStatus(false, null)
        override suspend fun revokeInvitation() = true
        override suspend fun leaveSpace() = Unit
    }

    private class FakeSharedPlaylistRepo : SharedPlaylistRepository {
        override val playlists = MutableStateFlow<List<SharedPlaylist>>(emptyList())
        override val tracksByPlaylist = MutableStateFlow<Map<String, List<SharedPlaylistTrack>>>(emptyMap())
        override val isSyncing = MutableStateFlow(false)
        override val lastError = MutableStateFlow<String?>(null)

        var playlistsToReturn: List<SharedPlaylist> = emptyList()
        var tracksToReturn: Map<String, List<SharedPlaylistTrack>> = emptyMap()
        var fetchError: Throwable? = null
        var moveError: Throwable? = null
        var clearCalls = 0
        var lastMoveArgs: Triple<String, String, String?>? = null
        var lastRenamed: Triple<String, String, String?>? = null
        var lastDeletedId: String? = null
        var lastAddedTrack: Pair<String, SharedPlaylistTrackInput>? = null
        var lastRemovedTrack: Pair<String, String>? = null
        var lastFinalized: Pair<String, SharedPlaylistImportStatus>? = null

        override suspend fun fetchPlaylists(spaceId: String): List<SharedPlaylist> {
            fetchError?.let { throw it }
            playlists.value = playlistsToReturn
            return playlistsToReturn
        }

        override suspend fun fetchTracks(playlistId: String, setAsActive: Boolean): List<SharedPlaylistTrack> {
            fetchError?.let { throw it }
            val list = tracksToReturn[playlistId].orEmpty()
            tracksByPlaylist.value = tracksByPlaylist.value + (playlistId to list)
            return list
        }

        var createCalls = 0
        var failSecondBatch = false

        override suspend fun createPlaylist(spaceId: String, name: String, description: String, importStatus: SharedPlaylistImportStatus): String {
            createCalls++
            val created = SharedPlaylist("pl-new-$createCalls", spaceId, name, description, importStatus)
            playlists.value = listOf(created) + playlists.value
            return created.id
        }

        override suspend fun importTracksBatch(playlistId: String, tracks: List<SharedPlaylistImportBatchItem>, finalize: Boolean) =
            SharedPlaylistImportResult()

        override suspend fun importTracksInBatches(
            playlistId: String,
            tracks: List<SharedPlaylistTrackInput>,
            startingBatchIndex: Int,
            priorProgress: SharedPlaylistImportProgress?,
            onProgress: (SharedPlaylistImportProgress) -> Unit,
        ) = SharedPlaylistImportProgress(playlistId, 0, 0, 0, status = SharedPlaylistImportStatus.READY)

        override suspend fun importPreparedBatches(
            playlistId: String,
            items: List<SharedPlaylistImportBatchItem>,
            startingBatchIndex: Int,
            priorProgress: SharedPlaylistImportProgress?,
            onProgress: (SharedPlaylistImportProgress) -> Unit,
        ): SharedPlaylistImportProgress {
            val batches = items.chunked(100)
            var progress = priorProgress ?: SharedPlaylistImportProgress(
                playlistId = playlistId,
                totalCandidates = items.size,
                completedBatches = startingBatchIndex,
                totalBatches = batches.size,
            )
            for (idx in startingBatchIndex until batches.size) {
                if (failSecondBatch && idx == 1) {
                    failSecondBatch = false
                    val failed = progress.copy(
                        status = SharedPlaylistImportStatus.FAILED,
                        failedBatchIndex = idx,
                        lastError = "Network error",
                    )
                    onProgress(failed)
                    return failed
                }
                val isLast = idx == batches.lastIndex
                progress = progress.copy(
                    completedBatches = idx + 1,
                    importedCount = progress.importedCount + batches[idx].size,
                    totalTracksInPlaylist = progress.importedCount + batches[idx].size,
                    status = if (isLast) SharedPlaylistImportStatus.READY else SharedPlaylistImportStatus.IMPORTING,
                    failedBatchIndex = null,
                    lastError = null,
                )
                onProgress(progress)
            }
            return progress
        }

        override suspend fun finalizeImport(playlistId: String, status: SharedPlaylistImportStatus) {
            lastFinalized = playlistId to status
        }

        override suspend fun renamePlaylist(playlistId: String, name: String, description: String?) {
            lastRenamed = Triple(playlistId, name, description)
        }

        override suspend fun deletePlaylist(playlistId: String): Boolean {
            lastDeletedId = playlistId
            playlists.value = playlists.value.filterNot { it.id == playlistId }
            return true
        }

        override suspend fun addTrack(playlistId: String, track: SharedPlaylistTrackInput): String {
            lastAddedTrack = playlistId to track
            return "row-new"
        }

        override suspend fun removeTrack(playlistId: String, trackRowId: String): Boolean {
            lastRemovedTrack = playlistId to trackRowId
            return true
        }

        override suspend fun moveTrack(playlistId: String, trackRowId: String, afterTrackRowId: String?): Double {
            moveError?.let { throw it }
            lastMoveArgs = Triple(playlistId, trackRowId, afterTrackRowId)
            return 512.0
        }

        override fun startRealtime(spaceId: String) = Unit
        override fun stopRealtime() = Unit
        override fun onAppForeground() = Unit
        override fun clear() {
            clearCalls++
            playlists.value = emptyList()
            tracksByPlaylist.value = emptyMap()
        }
    }

    private fun space(id: String, name: String) = PrivateSpaceDetails(
        id = id,
        name = name,
        members = listOf(SpaceMemberDetails("u1", "Alex", null, SpaceRole.CREATOR, true)),
        currentUserRole = SpaceRole.CREATOR,
    )

    private fun track(id: String, pos: Double) = SharedPlaylistTrack(
        id = id,
        playlistId = "pl-1",
        spaceId = "space-1",
        trackId = "dQw4w9WgXcQ",
        title = "Track $id",
        artists = listOf(SharedTrackArtist("Artist")),
        position = pos,
    )

    @Test
    fun loadsPlaylistsTracksAndSupportsMutations() = runTest {
        val auth = FakeAuthRepo(EverwaveAuthState.SignedIn("u1", "alex@example.com"))
        val spaceRepo = FakeSpaceRepo(space("space-1", "Our Space"))
        val playlistRepo = FakeSharedPlaylistRepo().apply {
            playlistsToReturn = listOf(SharedPlaylist("pl-1", "space-1", "Road Trip"))
            tracksToReturn = mapOf("pl-1" to listOf(track("r1", 1024.0), track("r2", 2048.0)))
        }

        val vm = SharedPlaylistsViewModel(auth, spaceRepo, playlistRepo)
        advanceUntilIdle()
        assertEquals(1, vm.ui.value.playlists.size)

        vm.loadTracks("pl-1")
        advanceUntilIdle()
        assertEquals(listOf("r1", "r2"), vm.ui.value.tracksByPlaylist["pl-1"]!!.map { it.id })

        vm.renamePlaylist("pl-1", "New Name", "Desc")
        advanceUntilIdle()
        assertEquals(Triple("pl-1", "New Name", "Desc"), playlistRepo.lastRenamed)

        vm.addSong("pl-1", Song(id = "local:123", title = "Local"))
        advanceUntilIdle()
        assertNotNull(vm.ui.value.error)
        assertNull(playlistRepo.lastAddedTrack)

        var addResult: Boolean? = null
        vm.addSong("pl-1", Song(id = "dQw4w9WgXcQ", title = "Valid", artists = listOf(ArtistRef("Artist")))) {
            addResult = it
        }
        advanceUntilIdle()
        assertEquals(true, addResult)
        assertEquals("dQw4w9WgXcQ", playlistRepo.lastAddedTrack?.second?.trackId)

        vm.reorderTracks("pl-1", listOf(track("r2", 2048.0), track("r1", 1024.0)))
        advanceUntilIdle()
        assertEquals(Triple("pl-1", "r2", null), playlistRepo.lastMoveArgs)

        vm.removeTrack("pl-1", "r1")
        advanceUntilIdle()
        assertEquals("pl-1" to "r1", playlistRepo.lastRemovedTrack)

        vm.finalizePartialImport("pl-1")
        advanceUntilIdle()
        assertEquals("pl-1" to SharedPlaylistImportStatus.READY, playlistRepo.lastFinalized)

        vm.deletePlaylist("pl-1")
        advanceUntilIdle()
        assertEquals("pl-1", playlistRepo.lastDeletedId)
        assertTrue(vm.ui.value.playlists.isEmpty())
    }

    @Test
    fun reorderRevertsOnFailureAndSpaceSwitchClearsStaleState() = runTest {
        val auth = FakeAuthRepo(EverwaveAuthState.SignedIn("u1", "alex@example.com"))
        val spaceRepo = FakeSpaceRepo(space("space-1", "Space 1"))
        val playlistRepo = FakeSharedPlaylistRepo().apply {
            playlistsToReturn = listOf(SharedPlaylist("pl-1", "space-1", "First"))
            tracksToReturn = mapOf("pl-1" to listOf(track("r1", 1024.0), track("r2", 2048.0)))
            moveError = IllegalStateException("track_not_found")
        }

        val vm = SharedPlaylistsViewModel(auth, spaceRepo, playlistRepo)
        advanceUntilIdle()
        vm.loadTracks("pl-1")
        advanceUntilIdle()

        vm.reorderTracks("pl-1", listOf(track("r2", 2048.0), track("r1", 1024.0)))
        advanceUntilIdle()
        assertEquals(listOf("r1", "r2"), vm.ui.value.tracksByPlaylist["pl-1"]!!.map { it.id })
        assertNotNull(vm.ui.value.error)

        // Switching space clears old space's cached state
        spaceRepo.currentSpaceValue = space("space-2", "Space 2")
        playlistRepo.playlistsToReturn = listOf(SharedPlaylist("pl-2", "space-2", "Second"))
        vm.refreshSpaceAndPlaylists()
        advanceUntilIdle()
        assertTrue(playlistRepo.clearCalls >= 1)
        assertEquals(listOf("pl-2"), vm.ui.value.playlists.map { it.id })

        // Signing out clears everything
        auth.signOut()
        advanceUntilIdle()
        assertNull(vm.ui.value.space)
        assertTrue(vm.ui.value.playlists.isEmpty())
    }

    @Test
    fun importingOwnershipRespectsCreatorAndFiveMinuteStaleRule() {
        val nowMs = 1_700_000_000_000L
        val freshUpdatedAt = java.time.Instant.ofEpochMilli(nowMs - 60_000L).toString()
        val staleUpdatedAt = java.time.Instant.ofEpochMilli(nowMs - 6 * 60_000L).toString()

        val fresh = SharedPlaylist(
            id = "pl-1",
            spaceId = "space-1",
            name = "Fresh",
            importStatus = SharedPlaylistImportStatus.IMPORTING,
            createdBy = "u1",
            updatedAt = freshUpdatedAt,
        )
        assertTrue(canManageImportingPlaylist(fresh, "u1", nowMs))
        assertTrue(!canManageImportingPlaylist(fresh, "u2", nowMs))

        val stale = fresh.copy(updatedAt = staleUpdatedAt)
        assertTrue(canManageImportingPlaylist(stale, "u2", nowMs))
    }

    @Test
    fun prepareSnapshotPreservesOriginalSourceIndicesAndRetryDoesNotDuplicatePlaylist() = runTest {
        val sourceSongs = listOf(
            Song(id = "dQw4w9WgX01", title = "First", artists = listOf(ArtistRef("A"))),
            Song(id = "local:99", title = "Local File"),
            Song(id = "rss:abc", title = "Podcast", isEpisode = true),
            Song(id = "dQw4w9WgX02", title = "Fourth", artists = listOf(ArtistRef("B"))),
            Song(id = "dQw4w9WgX01", title = "Duplicate First", artists = listOf(ArtistRef("A"))),
        )
        val snapshot = preparePlaylistSnapshot(sourceSongs)
        assertEquals(5, snapshot.totalSourceTracks)
        assertEquals(2, snapshot.supportedCount)
        assertEquals(2, snapshot.unsupportedCount)
        assertEquals(1, snapshot.duplicateCount)
        // Original 1-based positions 1 and 4 are preserved despite local/rss tracks at 2 and 3
        assertEquals(listOf(1, 4), snapshot.items.map { it.sourceIndex })

        val auth = FakeAuthRepo(EverwaveAuthState.SignedIn("u1", "alex@example.com"))
        val spaceRepo = FakeSpaceRepo(space("space-1", "Space 1"))
        val playlistRepo = FakeSharedPlaylistRepo().apply { failSecondBatch = true }
        val vm = SharedPlaylistsViewModel(auth, spaceRepo, playlistRepo)
        advanceUntilIdle()

        val largeSnapshot = preparePlaylistSnapshot(
            (1..150).map { i ->
                Song(id = "dQw4w9Wg${i.toString().padStart(3, '0')}", title = "Song $i", artists = listOf(ArtistRef("A")))
            },
        )
        vm.startSnapshotImport("Testing", largeSnapshot)
        advanceUntilIdle()

        assertEquals(1, playlistRepo.createCalls)
        assertEquals(SharedPlaylistImportStatus.FAILED, vm.ui.value.importProgress?.status)
        assertEquals(1, vm.ui.value.importProgress?.failedBatchIndex)
        assertEquals(100, vm.ui.value.importProgress?.importedCount)

        // Retrying resumes the same playlist without calling createPlaylist a second time
        vm.retryFailedImport()
        advanceUntilIdle()
        assertEquals(1, playlistRepo.createCalls)
        assertTrue(vm.ui.value.importProgress?.isComplete == true)
        assertEquals(150, vm.ui.value.importProgress?.importedCount)
    }

    @Test
    fun loadTracksCalledBeforeSpaceResolvesAutomaticallyFetchesOnceSpaceReady() = runTest {
        val auth = FakeAuthRepo(EverwaveAuthState.SignedIn("u1", "alex@example.com"))
        val spaceRepo = FakeSpaceRepo(space("space-1", "Space 1"))
        val playlistRepo = FakeSharedPlaylistRepo().apply {
            playlistsToReturn = listOf(SharedPlaylist("pl-1", "space-1", "Test"))
            tracksToReturn = mapOf("pl-1" to listOf(track("r1", 1024.0)))
        }
        val vm = SharedPlaylistsViewModel(auth, spaceRepo, playlistRepo)
        // Simulate detail screen calling loadTracks immediately before init coroutine resolves space
        vm.loadTracks("pl-1")
        assertTrue(vm.ui.value.loadingTracks)

        advanceUntilIdle()
        assertEquals(false, vm.ui.value.loadingTracks)
        assertEquals(listOf("r1"), vm.ui.value.tracksByPlaylist["pl-1"]?.map { it.id })
    }

    @Test
    fun transientAuthLoadingAndFetchErrorDoNotClearValidTracks() = runTest {
        val auth = FakeAuthRepo(EverwaveAuthState.SignedIn("u1", "alex@example.com"))
        val spaceRepo = FakeSpaceRepo(space("space-1", "Space 1"))
        val playlistRepo = FakeSharedPlaylistRepo().apply {
            playlistsToReturn = listOf(
                SharedPlaylist("pl-1", "space-1", "First"),
                SharedPlaylist("pl-2", "space-1", "Second"),
            )
            tracksToReturn = mapOf(
                "pl-1" to listOf(track("r1", 1024.0)),
                "pl-2" to listOf(track("r2", 1024.0)),
            )
        }
        val vm = SharedPlaylistsViewModel(auth, spaceRepo, playlistRepo)
        advanceUntilIdle()
        vm.loadTracks("pl-1")
        advanceUntilIdle()
        assertEquals(listOf("r1"), vm.ui.value.tracksByPlaylist["pl-1"]?.map { it.id })

        // Transient Loading state must not clear cached tracks
        auth.emitAuth(EverwaveAuthState.Loading)
        advanceUntilIdle()
        assertEquals(listOf("r1"), vm.ui.value.tracksByPlaylist["pl-1"]?.map { it.id })

        // Transient fetch error must preserve previously valid tracks and surface error
        auth.emitAuth(EverwaveAuthState.SignedIn("u1", "alex@example.com"))
        advanceUntilIdle()
        playlistRepo.fetchError = IllegalStateException("timeout")
        vm.loadTracks("pl-1")
        advanceUntilIdle()
        assertEquals(listOf("r1"), vm.ui.value.tracksByPlaylist["pl-1"]?.map { it.id })
        assertNotNull(vm.ui.value.error)

        // Switching to pl-2 loads pl-2's tracks independently
        playlistRepo.fetchError = null
        vm.loadTracks("pl-2")
        advanceUntilIdle()
        assertEquals(listOf("r2"), vm.ui.value.tracksByPlaylist["pl-2"]?.map { it.id })
    }

    @Test
    fun emptyFailedAndCancelledTrackFetchesAlwaysExitLoadingState() = runTest {
        val auth = FakeAuthRepo(EverwaveAuthState.SignedIn("u1", "alex@example.com"))
        val spaceRepo = FakeSpaceRepo(space("space-1", "Space 1"))
        val playlistRepo = FakeSharedPlaylistRepo().apply {
            playlistsToReturn = listOf(
                SharedPlaylist("pl-empty", "space-1", "Empty"),
                SharedPlaylist("pl-fail", "space-1", "Fail"),
            )
            tracksToReturn = mapOf("pl-empty" to emptyList())
        }
        val vm = SharedPlaylistsViewModel(auth, spaceRepo, playlistRepo)
        advanceUntilIdle()

        // 1. Empty response exits loading and stores empty list
        vm.loadTracks("pl-empty")
        advanceUntilIdle()
        assertEquals(false, vm.ui.value.loadingTracks)
        assertEquals(emptyList<SharedPlaylistTrack>(), vm.ui.value.tracksByPlaylist["pl-empty"])
        assertNull(vm.ui.value.error)

        // 2. Failed request exits loading and sets error
        playlistRepo.fetchError = IllegalStateException("network_error")
        vm.loadTracks("pl-fail")
        advanceUntilIdle()
        assertEquals(false, vm.ui.value.loadingTracks)
        assertNotNull(vm.ui.value.error)

        // 3. Cancellation / switching playlists exits loading cleanly
        playlistRepo.fetchError = null
        vm.loadTracks("pl-fail")
        vm.loadTracks("pl-empty")
        advanceUntilIdle()
        assertEquals(false, vm.ui.value.loadingTracks)
        assertEquals("pl-empty", vm.ui.value.diagnostic?.requestedPlaylistId)
        assertEquals("space-1", vm.ui.value.diagnostic?.spaceId)
        assertEquals(true, vm.ui.value.diagnostic?.isSpaceMember)
    }

    @Test
    fun prePopulatedRepoCacheBeforeSpaceResolutionAndIdenticalTrackMapBothDisplayTracks() = runTest {
        val auth = FakeAuthRepo(EverwaveAuthState.SignedIn("u1", "alex@example.com"))
        val spaceDeferred = kotlinx.coroutines.CompletableDeferred<PrivateSpaceDetails?>()
        val delayedSpaceRepo = object : PrivateSpaceRepository {
            override val currentSpace = kotlinx.coroutines.flow.MutableStateFlow<PrivateSpaceDetails?>(null)
            override suspend fun fetchProfile() = EverwaveProfile("u1", "Alex")
            override suspend fun updateDisplayName(displayName: String) = EverwaveProfile("u1", displayName)
            override suspend fun fetchCurrentSpace(): PrivateSpaceDetails? = spaceDeferred.await()
            override suspend fun createSpace(name: String?) = null
            override suspend fun redeemInvitation(token: String) = null
            override suspend fun createInvitation(ttlMinutes: Int) = CreatedInvitation("tok", "2026-12-31T00:00:00Z")
            override suspend fun getActiveInvitation() = ActiveInvitationStatus(false, null)
            override suspend fun revokeInvitation() = true
            override suspend fun leaveSpace() = Unit
        }
        val twoTracks = listOf(track("r1", 1024.0), track("r2", 2048.0))
        val playlist1 = SharedPlaylist("pl-1", "space-1", "Prefetched")
        val playlist2 = SharedPlaylist("pl-2", "space-1", "Second")
        val playlistRepo = FakeSharedPlaylistRepo().apply {
            // Pre-populate StateFlows before VM is created (simulating LibraryScreen prefetch)
            playlistsToReturn = listOf(playlist1, playlist2)
            playlists.value = playlistsToReturn
            tracksToReturn = mapOf("pl-1" to twoTracks, "pl-2" to listOf(track("r3", 1024.0)))
            tracksByPlaylist.value = mapOf("pl-1" to twoTracks)
        }

        val vm = SharedPlaylistsViewModel(auth, delayedSpaceRepo, playlistRepo)
        vm.loadTracks("pl-1")
        advanceUntilIdle()
        // While space is unresolved, tracks are hidden
        assertTrue(vm.ui.value.tracksByPlaylist.isEmpty())

        // Resolve space: pre-cached playlists and tracks synchronize, and identical map does not lose tracks
        spaceDeferred.complete(space("space-1", "Our Space"))
        advanceUntilIdle()
        assertEquals(listOf("pl-1", "pl-2"), vm.ui.value.playlists.map { it.id })
        assertEquals(listOf("r1", "r2"), vm.ui.value.tracksByPlaylist["pl-1"]?.map { it.id })

        // Loading pl-2 preserves pl-1 cache
        vm.loadTracks("pl-2")
        advanceUntilIdle()
        assertEquals(listOf("r1", "r2"), vm.ui.value.tracksByPlaylist["pl-1"]?.map { it.id })
        assertEquals(listOf("r3"), vm.ui.value.tracksByPlaylist["pl-2"]?.map { it.id })
    }

    @Test
    fun staleConcurrentTrackRequestDoesNotOverwriteNewerResult() = runTest {
        val auth = FakeAuthRepo(EverwaveAuthState.SignedIn("u1", "alex@example.com"))
        val spaceRepo = FakeSpaceRepo(space("space-1", "Our Space"))
        val pl1Gate = kotlinx.coroutines.CompletableDeferred<List<SharedPlaylistTrack>>()
        val baseRepo = FakeSharedPlaylistRepo().apply {
            playlistsToReturn = listOf(
                SharedPlaylist("pl-1", "space-1", "First"),
                SharedPlaylist("pl-2", "space-1", "Second"),
            )
            tracksToReturn = mapOf("pl-2" to listOf(track("r2", 1024.0)))
        }
        val gatedRepo = object : SharedPlaylistRepository by baseRepo {
            override suspend fun fetchTracks(playlistId: String, setAsActive: Boolean): List<SharedPlaylistTrack> {
                return if (playlistId == "pl-1") pl1Gate.await() else baseRepo.fetchTracks(playlistId, setAsActive)
            }
        }
        val vm = SharedPlaylistsViewModel(auth, spaceRepo, gatedRepo)
        advanceUntilIdle()

        vm.loadTracks("pl-1")
        vm.loadTracks("pl-2")
        advanceUntilIdle()
        assertEquals(listOf("r2"), vm.ui.value.tracksByPlaylist["pl-2"]?.map { it.id })
        assertEquals(false, vm.ui.value.loadingTracks)

        // Completing pl-1 late must not overwrite pl-2 or change activeDetailPlaylistId state
        pl1Gate.complete(listOf(track("r1", 1024.0)))
        advanceUntilIdle()
        assertEquals(listOf("r2"), vm.ui.value.tracksByPlaylist["pl-2"]?.map { it.id })
        assertNull(vm.ui.value.tracksByPlaylist["pl-1"])
    }
}
