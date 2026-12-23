package com.prism.music

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.prism.music.data.everwave.ActiveInvitationStatus
import com.prism.music.data.everwave.CreatedInvitation
import com.prism.music.data.everwave.EverwaveAppLifecycleObserver
import com.prism.music.data.everwave.EverwaveAuthState
import com.prism.music.data.everwave.EverwaveProfile
import com.prism.music.data.everwave.EverwaveSpaceDiscovery
import com.prism.music.data.everwave.ListeningActivityBroadcastPayload
import com.prism.music.data.everwave.PrivateSpaceDetails
import com.prism.music.data.everwave.PrivateSpaceRepository
import com.prism.music.data.everwave.SpaceMemberDetails
import com.prism.music.data.everwave.SpacePresenceEvent
import com.prism.music.data.everwave.SpacePresenceManager
import com.prism.music.data.everwave.SpacePresencePayload
import com.prism.music.data.everwave.SpacePresenceRealtimeSource
import com.prism.music.data.everwave.SpaceRole
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.playback.PlaybackActivityMonitor
import com.prism.music.playback.PlaybackStatus
import io.github.jan.supabase.realtime.Realtime
import io.github.jan.supabase.realtime.RealtimeChannel
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SpacePresenceManagerTest {

    private class FakeRealtimeSource : SpacePresenceRealtimeSource {
        val events = MutableSharedFlow<SpacePresenceEvent>(extraBufferCapacity = 32)
        val channelStatusFlow = MutableStateFlow(RealtimeChannel.Status.UNSUBSCRIBED)
        val realtimeStatusFlow = MutableStateFlow(Realtime.Status.DISCONNECTED)

        val connectedTopics = mutableListOf<String>()
        val trackedPayloads = mutableListOf<SpacePresencePayload>()
        val sentBroadcasts = mutableListOf<ListeningActivityBroadcastPayload>()
        var untrackCount = 0
        var disconnectCount = 0
        var remainingFailuresBeforeSuccess = 0

        override fun connect(spaceId: String, userId: String): Flow<SpacePresenceEvent> {
            if (remainingFailuresBeforeSuccess > 0) {
                remainingFailuresBeforeSuccess--
                return kotlinx.coroutines.flow.flow {
                    throw IllegalStateException("transient subscribe error")
                }
            }
            connectedTopics += "everwave:presence:$spaceId"
            channelStatusFlow.value = RealtimeChannel.Status.SUBSCRIBED
            realtimeStatusFlow.value = Realtime.Status.CONNECTED
            return events
        }

        override fun channelStatus(): Flow<RealtimeChannel.Status> = channelStatusFlow
        override fun realtimeStatus(): Flow<Realtime.Status> = realtimeStatusFlow

        override suspend fun trackPresence(payload: SpacePresencePayload) {
            trackedPayloads += payload
        }

        override suspend fun untrackPresence() {
            untrackCount += 1
        }

        override suspend fun sendListeningBroadcast(payload: ListeningActivityBroadcastPayload) {
            sentBroadcasts += payload
        }

        override suspend fun disconnect() {
            disconnectCount += 1
            channelStatusFlow.value = RealtimeChannel.Status.UNSUBSCRIBED
        }
    }

    private class Harness(testScope: TestScope) {
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val managerScope = CoroutineScope(SupervisorJob() + dispatcher)
        val monitorScope = CoroutineScope(SupervisorJob() + dispatcher)

        val authState = MutableStateFlow<EverwaveAuthState>(EverwaveAuthState.SignedOut)
        val currentSpace = MutableStateFlow<PrivateSpaceDetails?>(null)
        val onlineEnabled = MutableStateFlow(true)
        val listeningEnabled = MutableStateFlow(false)

        val currentSong = MutableStateFlow<Song?>(null)
        val isPlaying = MutableStateFlow(false)
        val jumps = MutableStateFlow(0)
        var posMs = 15_000L
        var durMs = 200_000L

        val monitor = PlaybackActivityMonitor(
            currentSong = currentSong,
            isPlaying = isPlaying,
            jumps = jumps,
            readPositionAndDuration = { posMs to durMs },
            scope = monitorScope,
            mainDispatcher = dispatcher,
            monotonicClockMs = { 10_000L },
            wallClockMs = { 1_700_000_000_000L },
        )

        val realtime = FakeRealtimeSource()

        val manager = SpacePresenceManager(
            authState = authState,
            currentSpace = currentSpace,
            onlinePresenceEnabled = onlineEnabled,
            listeningActivityEnabled = listeningEnabled,
            playbackMonitor = monitor,
            realtimeSource = realtime,
            scope = managerScope,
            wallClockMs = { 1_700_000_000_000L },
            retryDelaysMs = listOf(1_000L, 2_000L, 4_000L),
        )

        fun close() {
            manager.stop()
            managerScope.cancel()
            monitorScope.cancel()
        }
    }

    private fun space(id: String = "space-1", partnerId: String = "user-2") = PrivateSpaceDetails(
        id = id,
        name = "Space $id",
        members = listOf(
            SpaceMemberDetails("user-1", "User 1", null, SpaceRole.CREATOR, isCurrentUser = true),
            SpaceMemberDetails(partnerId, "Partner", null, SpaceRole.MEMBER, isCurrentUser = false),
        ),
        currentUserRole = SpaceRole.CREATOR,
    )

    private fun ytSong(id: String = "dQw4w9WgXcQ", title: String = "Valid Song") = Song(
        id = id,
        title = title,
        artists = listOf(ArtistRef(name = "Artist One")),
        thumbnail = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
        durationSec = 200,
    )

    @Test
    fun signedOutUserNeverCreatesChannel() = runTest {
        val h = Harness(this)
        h.currentSpace.value = space()
        h.manager.start()
        runCurrent()

        assertTrue(h.realtime.connectedTopics.isEmpty())
        assertFalse(h.manager.state.value.isConnected)
        h.close()
    }

    @Test
    fun userWithoutSpaceNeverCreatesChannel() = runTest {
        val h = Harness(this)
        h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
        h.currentSpace.value = null
        h.manager.start()
        runCurrent()

        assertTrue(h.realtime.connectedTopics.isEmpty())
        assertFalse(h.manager.state.value.isConnected)
        h.close()
    }

    @Test
    fun onlinePresenceDisabledPreventsConnection() = runTest(timeout = 5.seconds) {
        val h = Harness(this)
        try {
            h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
            h.currentSpace.value = space()
            h.onlineEnabled.value = false
            h.manager.start()
            runCurrent()

            assertTrue(h.realtime.connectedTopics.isEmpty())
            assertFalse(h.manager.state.value.isConnected)
        } finally {
            h.close()
        }
    }

    @Test
    fun bothPresenceSettingsEnabledByDefaultAndIndependent() = runTest {
        val defaults = AppSettings()
        assertTrue(defaults.everwaveOnlinePresence)
        assertTrue(defaults.everwaveListeningActivity)

        val h = Harness(this)
        try {
            h.listeningEnabled.value = false
            h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
            h.currentSpace.value = space()
            h.currentSong.value = ytSong()
            h.isPlaying.value = true
            h.manager.start()
            runCurrent()

            assertEquals(listOf("everwave:presence:space-1"), h.realtime.connectedTopics)
            assertTrue(h.manager.state.value.isConnected)
            assertEquals(1, h.realtime.trackedPayloads.size)
            assertFalse(h.realtime.trackedPayloads.single().sharingListening)
            assertTrue(h.realtime.sentBroadcasts.isEmpty())

            // Re-enable listening sharing -> resumes broadcasting
            h.listeningEnabled.value = true
            runCurrent()
            assertEquals(1, h.realtime.sentBroadcasts.size)
            assertEquals("playing", h.realtime.sentBroadcasts.last().status)

            // Disable online presence -> disconnects without changing listening preference
            h.onlineEnabled.value = false
            runCurrent()
            assertFalse(h.manager.state.value.isConnected)
            assertEquals("stopped", h.realtime.sentBroadcasts.last().status)

            // Re-enable online presence -> reconnects and resumes sharing
            h.onlineEnabled.value = true
            runCurrent()
            assertTrue(h.manager.state.value.isConnected)
            assertEquals("playing", h.realtime.sentBroadcasts.last().status)
        } finally {
            h.close()
        }
    }

    @Test
    fun enablingListeningSharingStartsMonitorBroadcastsSnapshotAndSubsequentEventsOnce() = runTest {
        val h = Harness(this)
        h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
        h.currentSpace.value = space()
        h.currentSong.value = ytSong()
        h.isPlaying.value = true
        h.manager.start()
        runCurrent()

        h.listeningEnabled.value = true
        runCurrent()

        assertEquals(1, h.realtime.sentBroadcasts.size)
        assertEquals("playing", h.realtime.sentBroadcasts.last().status)
        assertEquals("dQw4w9WgXcQ", h.realtime.sentBroadcasts.last().videoId)

        // Pause -> broadcasts exactly once
        h.isPlaying.value = false
        runCurrent()
        assertEquals(2, h.realtime.sentBroadcasts.size)
        assertEquals("paused", h.realtime.sentBroadcasts.last().status)

        // Track change -> broadcasts exactly once
        h.currentSong.value = ytSong("abcDEF12345", "Next Song")
        runCurrent()
        assertEquals(3, h.realtime.sentBroadcasts.size)
        assertEquals("abcDEF12345", h.realtime.sentBroadcasts.last().videoId)
        assertEquals(listOf(1L, 2L, 3L), h.realtime.sentBroadcasts.map { it.sequence })
        h.close()
    }

    @Test
    fun unsupportedLocalTracksNeverExposeLocalMetadata() = runTest {
        val h = Harness(this)
        h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
        h.currentSpace.value = space()
        h.listeningEnabled.value = true
        h.currentSong.value = Song(
            id = "local:/storage/emulated/0/Music/secret.mp3",
            title = "Secret Local File",
            artists = listOf(ArtistRef(name = "Local Artist")),
            thumbnail = "file:///storage/emulated/0/cover.jpg",
        )
        h.isPlaying.value = true
        h.manager.start()
        runCurrent()

        assertEquals(1, h.realtime.sentBroadcasts.size)
        val sent = h.realtime.sentBroadcasts.single()
        assertEquals("stopped", sent.status)
        assertNull(sent.videoId)
        assertNull(sent.title)
        assertTrue(sent.artists.isEmpty())
        assertNull(sent.thumbnailUrl)
        h.close()
    }

    @Test
    fun disablingListeningSharingSendsClearedBroadcastAndKeepsPresenceActive() = runTest {
        val h = Harness(this)
        h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
        h.currentSpace.value = space()
        h.listeningEnabled.value = true
        h.currentSong.value = ytSong()
        h.isPlaying.value = true
        h.manager.start()
        runCurrent()

        assertEquals(1, h.realtime.sentBroadcasts.size)

        h.listeningEnabled.value = false
        runCurrent()

        assertTrue(h.manager.state.value.isConnected)
        assertEquals(2, h.realtime.sentBroadcasts.size)
        assertEquals("stopped", h.realtime.sentBroadcasts.last().status)
        assertFalse(h.realtime.trackedPayloads.last().sharingListening)

        // Further playback changes are not broadcast while disabled
        h.currentSong.value = ytSong("xyz12345678", "Ignored")
        runCurrent()
        assertEquals(2, h.realtime.sentBroadcasts.size)
        h.close()
    }

    @Test
    fun partnerJoinReceivesCurrentSnapshotAndLeaveClearsListening() = runTest {
        val h = Harness(this)
        h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
        h.currentSpace.value = space()
        h.listeningEnabled.value = true
        h.currentSong.value = ytSong()
        h.isPlaying.value = true
        h.manager.start()
        runCurrent()

        val initialCount = h.realtime.sentBroadcasts.size

        // Partner joins
        h.realtime.events.emit(
            SpacePresenceEvent.PresenceDiff(
                joins = mapOf("ref-1" to SpacePresencePayload("user-2", "foreground", sharingListening = true)),
                leaves = emptyMap(),
            )
        )
        runCurrent()

        assertEquals(initialCount + 1, h.realtime.sentBroadcasts.size)
        assertTrue(h.manager.state.value.partner?.isOnline == true)

        // Partner sends listening broadcast
        h.realtime.events.emit(
            SpacePresenceEvent.ListeningBroadcast(
                ListeningActivityBroadcastPayload(
                    userId = "user-2",
                    status = "playing",
                    videoId = "abcDEF12345",
                    title = "Partner Song",
                    artists = listOf("Partner Artist"),
                    thumbnailUrl = "https://i.ytimg.com/vi/abcDEF12345/hqdefault.jpg",
                    durationMs = 180_000L,
                    positionMs = 30_000L,
                    sentAtMs = 1_700_000_000_000L,
                    sequence = 1L,
                )
            )
        )
        runCurrent()
        assertEquals("Partner Song", h.manager.state.value.partner?.listening?.title)

        // Partner leaves -> clears listening activity
        h.realtime.events.emit(
            SpacePresenceEvent.PresenceDiff(
                joins = emptyMap(),
                leaves = mapOf("ref-1" to SpacePresencePayload("user-2")),
            )
        )
        runCurrent()
        assertFalse(h.manager.state.value.partner?.isOnline ?: true)
        assertNull(h.manager.state.value.partner?.listening)
        h.close()
    }

    @Test
    fun spaceSwitchAndSignOutCleanUpChannelAndPartnerState() = runTest(timeout = 5.seconds) {
        val h = Harness(this)
        try {
            h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
            h.currentSpace.value = space("space-1", "user-2")
            h.listeningEnabled.value = true
            h.currentSong.value = ytSong()
            h.isPlaying.value = true
            h.manager.start()
            runCurrent()

            h.realtime.events.emit(
                SpacePresenceEvent.PresenceDiff(
                    joins = mapOf("ref-1" to SpacePresencePayload("user-2", "foreground", sharingListening = true)),
                    leaves = emptyMap(),
                )
            )
            runCurrent()
            assertEquals("space-1", h.manager.state.value.activeSpaceId)
            assertTrue(h.manager.state.value.partner?.isOnline == true)

            // Switch space
            h.currentSpace.value = space("space-2", "user-3")
            runCurrent()

            assertEquals(listOf("everwave:presence:space-1", "everwave:presence:space-2"), h.realtime.connectedTopics)
            assertEquals("space-2", h.manager.state.value.activeSpaceId)
            assertNull(h.manager.state.value.partner)

            // Sign out
            h.authState.value = EverwaveAuthState.SignedOut
            runCurrent()

            assertNull(h.manager.state.value.activeSpaceId)
            assertFalse(h.manager.state.value.isConnected)
            assertNull(h.manager.state.value.partner)
            assertTrue(h.realtime.disconnectCount >= 2)
        } finally {
            h.close()
        }
    }

    @Test
    fun reconnectRestoresPresenceAndListeningStateWithoutDuplicateSubscriptions() = runTest(timeout = 5.seconds) {
        val h = Harness(this)
        try {
            h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
            h.currentSpace.value = space()
            h.listeningEnabled.value = true
            h.currentSong.value = ytSong()
            h.isPlaying.value = true
            h.manager.start()
            runCurrent()

            val topicsBefore = h.realtime.connectedTopics.size
            val trackedBefore = h.realtime.trackedPayloads.size

            h.realtime.realtimeStatusFlow.value = Realtime.Status.DISCONNECTED
            runCurrent()
            h.realtime.realtimeStatusFlow.value = Realtime.Status.CONNECTED
            runCurrent()

            assertEquals(topicsBefore, h.realtime.connectedTopics.size)
            assertEquals(trackedBefore + 1, h.realtime.trackedPayloads.size)
        } finally {
            h.close()
        }
    }

    @Test
    fun malformedAndOutOfOrderPartnerBroadcastsAreRejected() = runTest {
        val h = Harness(this)
        h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
        h.currentSpace.value = space()
        h.manager.start()
        runCurrent()

        // Malformed video ID
        h.realtime.events.emit(
            SpacePresenceEvent.ListeningBroadcast(
                ListeningActivityBroadcastPayload(
                    userId = "user-2",
                    status = "playing",
                    videoId = "bad_id",
                    title = "Bad",
                    durationMs = 10_000L,
                    positionMs = 1_000L,
                    sentAtMs = 1_700_000_000_000L,
                    sequence = 1L,
                )
            )
        )
        runCurrent()
        assertNull(h.manager.state.value.partner)

        // Valid sequence 5
        h.realtime.events.emit(
            SpacePresenceEvent.ListeningBroadcast(
                ListeningActivityBroadcastPayload(
                    userId = "user-2",
                    status = "playing",
                    videoId = "dQw4w9WgXcQ",
                    title = "Current Song",
                    thumbnailUrl = "https://evil.example.com/pic.jpg",
                    durationMs = 100_000L,
                    positionMs = 20_000L,
                    sentAtMs = 1_700_000_000_000L,
                    sequence = 5L,
                )
            )
        )
        runCurrent()
        assertEquals("Current Song", h.manager.state.value.partner?.listening?.title)
        assertNull(h.manager.state.value.partner?.listening?.thumbnailUrl)

        // Out-of-order sequence 4 -> ignored
        h.realtime.events.emit(
            SpacePresenceEvent.ListeningBroadcast(
                ListeningActivityBroadcastPayload(
                    userId = "user-2",
                    status = "playing",
                    videoId = "abcDEF12345",
                    title = "Stale Song",
                    durationMs = 100_000L,
                    positionMs = 10_000L,
                    sentAtMs = 1_700_000_000_000L,
                    sequence = 4L,
                )
            )
        )
        runCurrent()
        assertEquals("Current Song", h.manager.state.value.partner?.listening?.title)
        assertEquals(PlaybackStatus.PLAYING, h.manager.state.value.partner?.listening?.status)
        h.close()
    }

    private class FakeDiscoverySpaceRepo(
        private val spaceToReturn: PrivateSpaceDetails?,
        var failuresBeforeSuccess: Int = 0,
        var delayFetch: kotlinx.coroutines.CompletableDeferred<PrivateSpaceDetails?>? = null,
    ) : PrivateSpaceRepository {
        private val _currentSpace = MutableStateFlow<PrivateSpaceDetails?>(null)
        override val currentSpace = _currentSpace
        var fetchCalls = 0

        override suspend fun fetchProfile() = EverwaveProfile("user-1", "User 1")
        override suspend fun updateDisplayName(displayName: String) = EverwaveProfile("user-1", displayName)
        override suspend fun fetchCurrentSpace(): PrivateSpaceDetails? {
            fetchCalls++
            delayFetch?.let { return it.await().also { s -> _currentSpace.value = s } }
            if (failuresBeforeSuccess > 0) {
                failuresBeforeSuccess--
                throw IllegalStateException("network_unavailable")
            }
            _currentSpace.value = spaceToReturn
            return spaceToReturn
        }
        override suspend fun createSpace(name: String?) = spaceToReturn
        override suspend fun redeemInvitation(token: String) = spaceToReturn
        override suspend fun createInvitation(ttlMinutes: Int) = CreatedInvitation("tok", "2026-12-31T00:00:00Z")
        override suspend fun getActiveInvitation() = ActiveInvitationStatus(false, null)
        override suspend fun revokeInvitation() = true
        override suspend fun leaveSpace() { _currentSpace.value = null }
        override fun clearSpace() { _currentSpace.value = null }
    }

    @Test
    fun signedInStartupAutomaticallyDiscoversActiveSpaceWithoutScreenOpen() = runTest(timeout = 5.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val discoveryScope = CoroutineScope(SupervisorJob() + dispatcher)
        val h = Harness(this)
        val spaceRepo = FakeDiscoverySpaceRepo(space("space-auto"))
        val discovery = EverwaveSpaceDiscovery(
            authState = h.authState,
            privateSpace = spaceRepo,
            onSpaceReady = {
                h.currentSpace.value = spaceRepo.currentSpace.value
                h.manager.start()
            },
            scope = discoveryScope,
            retryDelaysMs = listOf(500L, 1_000L),
        )
        try {
            discovery.start()
            h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
            runCurrent()

            assertEquals(1, spaceRepo.fetchCalls)
            assertEquals("space-auto", spaceRepo.currentSpace.value?.id)
            assertEquals(listOf("everwave:presence:space-auto"), h.realtime.connectedTopics)
            assertTrue(h.manager.state.value.isConnected)
        } finally {
            h.close()
            discoveryScope.cancel()
        }
    }

    @Test
    fun delayedSpaceDiscoveryRetriesAndEventuallyConnectsPresence() = runTest(timeout = 5.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val discoveryScope = CoroutineScope(SupervisorJob() + dispatcher)
        val h = Harness(this)
        val spaceRepo = FakeDiscoverySpaceRepo(space("space-delayed"), failuresBeforeSuccess = 2)
        val discovery = EverwaveSpaceDiscovery(
            authState = h.authState,
            privateSpace = spaceRepo,
            onSpaceReady = {
                h.currentSpace.value = spaceRepo.currentSpace.value
                h.manager.start()
            },
            scope = discoveryScope,
            retryDelaysMs = listOf(500L, 1_000L),
        )
        try {
            discovery.start()
            h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
            runCurrent()
            assertEquals(1, spaceRepo.fetchCalls)
            assertFalse(h.manager.state.value.isConnected)

            advanceTimeBy(500L)
            runCurrent()
            assertEquals(2, spaceRepo.fetchCalls)
            assertFalse(h.manager.state.value.isConnected)

            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(3, spaceRepo.fetchCalls)
            assertTrue(h.manager.state.value.isConnected)
            assertEquals(listOf("everwave:presence:space-delayed"), h.realtime.connectedTopics)
        } finally {
            h.close()
            discoveryScope.cancel()
        }
    }

    @Test
    fun signOutDuringDiscoveryPreventsStaleConnection() = runTest(timeout = 5.seconds) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val discoveryScope = CoroutineScope(SupervisorJob() + dispatcher)
        val h = Harness(this)
        val deferred = kotlinx.coroutines.CompletableDeferred<PrivateSpaceDetails?>()
        val spaceRepo = FakeDiscoverySpaceRepo(null, delayFetch = deferred)
        val discovery = EverwaveSpaceDiscovery(
            authState = h.authState,
            privateSpace = spaceRepo,
            onSpaceReady = {
                h.currentSpace.value = spaceRepo.currentSpace.value
                h.manager.start()
            },
            scope = discoveryScope,
        )
        try {
            discovery.start()
            h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
            runCurrent()

            // User signs out while fetchCurrentSpace is in flight
            h.authState.value = EverwaveAuthState.SignedOut
            runCurrent()
            deferred.complete(space("space-stale"))
            runCurrent()

            assertNull(spaceRepo.currentSpace.value)
            assertTrue(h.realtime.connectedTopics.isEmpty())
            assertFalse(h.manager.state.value.isConnected)
        } finally {
            h.close()
            discoveryScope.cancel()
        }
    }

    @Test
    fun rapidSpaceSwitchingABCLeavesOnlyCActive() = runTest(timeout = 5.seconds) {
        val h = Harness(this)
        try {
            h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
            h.manager.start()
            h.currentSpace.value = space("space-A", "uA")
            runCurrent()
            h.currentSpace.value = space("space-B", "uB")
            runCurrent()
            h.currentSpace.value = space("space-C", "uC")
            runCurrent()

            assertEquals("space-C", h.manager.state.value.activeSpaceId)
            assertEquals("everwave:presence:space-C", h.realtime.connectedTopics.last())
            assertTrue(h.manager.state.value.isConnected)
        } finally {
            h.close()
        }
    }

    @Test
    fun initialSubscriptionFailureRetriesAndEventuallySucceeds() = runTest(timeout = 5.seconds) {
        val h = Harness(this)
        try {
            h.realtime.remainingFailuresBeforeSuccess = 2
            h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
            h.currentSpace.value = space("space-retry")
            h.manager.start()
            runCurrent()
            assertFalse(h.manager.state.value.isConnected)
            assertTrue(h.realtime.connectedTopics.isEmpty())

            advanceTimeBy(1_000L)
            runCurrent()
            assertFalse(h.manager.state.value.isConnected)

            advanceTimeBy(2_000L)
            runCurrent()
            assertTrue(h.manager.state.value.isConnected)
            assertEquals(listOf("everwave:presence:space-retry"), h.realtime.connectedTopics)
            assertEquals(1, h.realtime.trackedPayloads.size)
        } finally {
            h.close()
        }
    }

    @Test
    fun cancellationPreventsFurtherSubscriptionRetries() = runTest(timeout = 5.seconds) {
        val h = Harness(this)
        try {
            h.realtime.remainingFailuresBeforeSuccess = 10
            h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
            h.currentSpace.value = space("space-cancel")
            h.manager.start()
            runCurrent()

            // Sign out cancels pending retry
            h.authState.value = EverwaveAuthState.SignedOut
            runCurrent()

            h.realtime.remainingFailuresBeforeSuccess = 0
            advanceTimeBy(10_000L)
            runCurrent()

            assertTrue(h.realtime.connectedTopics.isEmpty())
            assertFalse(h.manager.state.value.isConnected)
        } finally {
            h.close()
        }
    }

    @Test
    fun repeatedReconnectCyclesDoNotDuplicateSubscriptions() = runTest(timeout = 5.seconds) {
        val h = Harness(this)
        try {
            h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
            h.currentSpace.value = space()
            h.listeningEnabled.value = true
            h.currentSong.value = ytSong()
            h.isPlaying.value = true
            h.manager.start()
            runCurrent()

            val initialTracked = h.realtime.trackedPayloads.size
            repeat(3) {
                h.realtime.realtimeStatusFlow.value = Realtime.Status.DISCONNECTED
                runCurrent()
                h.realtime.realtimeStatusFlow.value = Realtime.Status.CONNECTED
                runCurrent()
            }

            assertEquals(1, h.realtime.connectedTopics.size)
            assertEquals(initialTracked + 3, h.realtime.trackedPayloads.size)
        } finally {
            h.close()
        }
    }

    @Test
    fun playbackSnapshotNotLostDuringMonitorStartupAndNotBroadcastTwice() = runTest(timeout = 5.seconds) {
        val h = Harness(this)
        try {
            h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
            h.currentSpace.value = space()
            h.currentSong.value = ytSong()
            h.isPlaying.value = true
            h.listeningEnabled.value = true
            h.manager.start()
            runCurrent()

            // Initial active snapshot captured via StateFlow without loss or duplication
            assertEquals(1, h.realtime.sentBroadcasts.size)
            assertEquals("playing", h.realtime.sentBroadcasts.single().status)

            // Re-emitting same song/playing state does not produce a duplicate broadcast
            h.jumps.value += 1
            runCurrent()
            assertEquals(1, h.realtime.sentBroadcasts.size)
        } finally {
            h.close()
        }
    }

    @Test
    fun multiplePresenceRefsKeepPartnerOnlineUntilLastRefLeaves() = runTest(timeout = 5.seconds) {
        val h = Harness(this)
        try {
            h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
            h.currentSpace.value = space()
            h.manager.start()
            runCurrent()

            // Partner joins with two refs (e.g. phone + reconnect overlap)
            h.realtime.events.emit(
                SpacePresenceEvent.PresenceDiff(
                    joins = mapOf(
                        "ref-a" to SpacePresencePayload("user-2", "foreground", sharingListening = true),
                        "ref-b" to SpacePresencePayload("user-2", "background", sharingListening = true),
                    ),
                    leaves = emptyMap(),
                )
            )
            h.realtime.events.emit(
                SpacePresenceEvent.ListeningBroadcast(
                    ListeningActivityBroadcastPayload(
                        userId = "user-2",
                        status = "playing",
                        videoId = "dQw4w9WgXcQ",
                        title = "Shared Track",
                        durationMs = 120_000L,
                        positionMs = 10_000L,
                        sentAtMs = 1_700_000_000_000L,
                        sequence = 1L,
                    )
                )
            )
            runCurrent()
            assertTrue(h.manager.state.value.partner?.isOnline == true)
            assertEquals("Shared Track", h.manager.state.value.partner?.listening?.title)

            // First ref leaves -> partner remains online and listening activity is preserved
            h.realtime.events.emit(
                SpacePresenceEvent.PresenceDiff(
                    joins = emptyMap(),
                    leaves = mapOf("ref-a" to SpacePresencePayload("user-2")),
                )
            )
            runCurrent()
            assertTrue(h.manager.state.value.partner?.isOnline == true)
            assertEquals("Shared Track", h.manager.state.value.partner?.listening?.title)

            // Last ref leaves -> partner goes offline and listening is cleared
            h.realtime.events.emit(
                SpacePresenceEvent.PresenceDiff(
                    joins = emptyMap(),
                    leaves = mapOf("ref-b" to SpacePresencePayload("user-2")),
                )
            )
            runCurrent()
            assertFalse(h.manager.state.value.partner?.isOnline ?: true)
            assertNull(h.manager.state.value.partner?.listening)
        } finally {
            h.close()
        }
    }

    @Test
    fun immediateStopStartCannotRemoveNewlyCreatedChannel() = runTest(timeout = 5.seconds) {
        val h = Harness(this)
        try {
            h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
            h.currentSpace.value = space("space-1")
            h.manager.start()
            runCurrent()
            assertTrue(h.manager.state.value.isConnected)

            // Immediate stop() followed synchronously by start()
            h.manager.stop()
            h.manager.start()
            runCurrent()

            assertTrue(h.manager.state.value.isConnected)
            assertEquals("space-1", h.manager.state.value.activeSpaceId)
        } finally {
            h.close()
        }
    }

    @Test
    fun appLifecycleObserverForwardsForegroundBackgroundWithoutDuplicatesAndCleansUp() = runTest(timeout = 5.seconds) {
        val h = Harness(this)
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry.createUnsafe(this)
            override val lifecycle: Lifecycle get() = registry
        }
        val observer = EverwaveAppLifecycleObserver { inForeground ->
            h.manager.setAppInForeground(inForeground)
        }
        try {
            h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
            h.currentSpace.value = space("space-1")
            h.manager.start()
            runCurrent()

            // Attach twice -> must not duplicate observer
            observer.attach(owner.lifecycle)
            observer.attach(owner.lifecycle)
            assertEquals(1, owner.registry.observerCount)

            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            runCurrent()
            assertEquals(SpacePresencePayload.APP_STATE_FOREGROUND, h.realtime.trackedPayloads.last().appState)

            // Entering background updates Presence without disconnecting
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            runCurrent()
            assertTrue(h.manager.state.value.isConnected)
            assertEquals(SpacePresencePayload.APP_STATE_BACKGROUND, h.realtime.trackedPayloads.last().appState)

            // Returning to foreground restores foreground state
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            runCurrent()
            assertEquals(SpacePresencePayload.APP_STATE_FOREGROUND, h.realtime.trackedPayloads.last().appState)

            // Detach removes observer cleanly
            observer.detach()
            assertEquals(0, owner.registry.observerCount)
        } finally {
            h.close()
        }
    }

    @Test
    fun backgroundPlaybackContinuesSendingTrackPauseResumeStopAndForegroundRestore() = runTest(timeout = 5.seconds) {
        val h = Harness(this)
        try {
            h.listeningEnabled.value = true
            h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
            h.currentSpace.value = space("space-bg")
            h.currentSong.value = ytSong("dQw4w9WgXcQ", "First")
            h.isPlaying.value = true
            h.manager.start()
            runCurrent()

            assertEquals(1, h.realtime.sentBroadcasts.size)

            // App enters background while music continues playing -> remains online with appState="background"
            h.manager.setAppInForeground(false)
            runCurrent()
            assertTrue(h.manager.state.value.isConnected)
            assertEquals(SpacePresencePayload.APP_STATE_BACKGROUND, h.realtime.trackedPayloads.last().appState)
            assertEquals(1, h.realtime.connectedTopics.size)

            // Track change in background
            h.currentSong.value = ytSong("abcDEF12345", "Second")
            runCurrent()
            assertEquals("abcDEF12345", h.realtime.sentBroadcasts.last().videoId)
            assertEquals("playing", h.realtime.sentBroadcasts.last().status)

            // Pause & resume in background
            h.isPlaying.value = false
            runCurrent()
            assertEquals("paused", h.realtime.sentBroadcasts.last().status)
            h.isPlaying.value = true
            runCurrent()
            assertEquals("playing", h.realtime.sentBroadcasts.last().status)

            // Stop in background
            h.currentSong.value = null
            h.isPlaying.value = false
            runCurrent()
            assertEquals("stopped", h.realtime.sentBroadcasts.last().status)

            // Return to foreground -> restores appState="foreground" without duplicating channels
            h.manager.setAppInForeground(true)
            runCurrent()
            assertEquals(1, h.realtime.connectedTopics.size)
            assertEquals(SpacePresencePayload.APP_STATE_FOREGROUND, h.realtime.trackedPayloads.last().appState)
        } finally {
            h.close()
        }
    }

    @Test
    fun presenceRetrackJoinAndLeaveTogetherKeepsPartnerOnlineAndListening() = runTest(timeout = 5.seconds) {
        val h = Harness(this)
        try {
            h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
            h.currentSpace.value = space("space-1")
            h.manager.start()
            runCurrent()

            h.realtime.events.emit(
                SpacePresenceEvent.PresenceDiff(
                    joins = mapOf("ref-fg" to SpacePresencePayload("user-2", "foreground", sharingListening = true)),
                    leaves = emptyMap(),
                )
            )
            h.realtime.events.emit(
                SpacePresenceEvent.ListeningBroadcast(
                    ListeningActivityBroadcastPayload(
                        userId = "user-2",
                        status = "playing",
                        videoId = "dQw4w9WgXcQ",
                        title = "Background Track",
                        durationMs = 180_000L,
                        positionMs = 20_000L,
                        sentAtMs = 1_700_000_000_000L,
                        sequence = 1L,
                    )
                )
            )
            runCurrent()
            assertTrue(h.manager.state.value.partner?.isOnline == true)
            assertEquals("Background Track", h.manager.state.value.partner?.listening?.title)

            // Partner backgrounds app -> Phoenix emits old ref in leaves and new ref in joins together
            h.realtime.events.emit(
                SpacePresenceEvent.PresenceDiff(
                    joins = mapOf("ref-bg" to SpacePresencePayload("user-2", "background", sharingListening = true)),
                    leaves = mapOf("ref-fg" to SpacePresencePayload("user-2", "foreground", sharingListening = true)),
                )
            )
            runCurrent()
            assertTrue(h.manager.state.value.partner?.isOnline == true)
            assertEquals("background", h.manager.state.value.partner?.appState)
            assertEquals("Background Track", h.manager.state.value.partner?.listening?.title)
        } finally {
            h.close()
        }
    }

    @Test
    fun reconnectWhileBackgroundedAndUnsubscribedRestartsChannelAndRestoresPresence() = runTest(timeout = 5.seconds) {
        val h = Harness(this)
        try {
            h.listeningEnabled.value = true
            h.authState.value = EverwaveAuthState.SignedIn("user-1", "u1@example.com")
            h.currentSpace.value = space("space-bg-rec")
            h.currentSong.value = ytSong("dQw4w9WgXcQ", "Keep Playing")
            h.isPlaying.value = true
            h.manager.start()
            runCurrent()

            h.manager.setAppInForeground(false)
            runCurrent()
            val topicsBefore = h.realtime.connectedTopics.size
            val trackedBefore = h.realtime.trackedPayloads.size

            // Socket and channel both drop while in background
            h.realtime.channelStatusFlow.value = RealtimeChannel.Status.UNSUBSCRIBED
            h.realtime.realtimeStatusFlow.value = Realtime.Status.DISCONNECTED
            runCurrent()
            assertFalse(h.manager.state.value.isConnected)

            // Socket recovers while channel stayed UNSUBSCRIBED -> manager restarts channel & restores background Presence
            h.realtime.realtimeStatusFlow.value = Realtime.Status.CONNECTED
            runCurrent()

            assertTrue(h.manager.state.value.isConnected)
            assertEquals(topicsBefore + 1, h.realtime.connectedTopics.size)
            assertEquals(trackedBefore + 1, h.realtime.trackedPayloads.size)
            assertEquals(SpacePresencePayload.APP_STATE_BACKGROUND, h.realtime.trackedPayloads.last().appState)
        } finally {
            h.close()
        }
    }
}
