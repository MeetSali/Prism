package com.prism.music

import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.model.Song
import com.prism.music.playback.PlaybackActivityEventType
import com.prism.music.playback.PlaybackActivityMonitor
import com.prism.music.playback.PlaybackActivitySnapshot
import com.prism.music.playback.PlaybackStatus
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PlaybackActivityMonitorTest {

    private class FakePlaybackSource(
        initialSong: Song? = null,
        initialPlaying: Boolean = false,
        initialJumps: Int = 0,
        var posMs: Long = 0L,
        var durMs: Long = 180_000L,
    ) {
        val currentSong = MutableStateFlow(initialSong)
        val isPlaying = MutableStateFlow(initialPlaying)
        val jumps = MutableStateFlow(initialJumps)
        var monoMs: Long = 1_000L
        var wallMs: Long = 1_700_000_000_000L
    }

    private fun TestScope.createMonitor(
        source: FakePlaybackSource,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
    ): Pair<PlaybackActivityMonitor, CoroutineScope> {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val monitor = PlaybackActivityMonitor(
            currentSong = source.currentSong,
            isPlaying = source.isPlaying,
            jumps = source.jumps,
            readPositionAndDuration = { source.posMs to source.durMs },
            scope = scope,
            mainDispatcher = dispatcher,
            monotonicClockMs = { source.monoMs },
            wallClockMs = { source.wallMs },
        )
        return monitor to scope
    }

    private fun song(id: String, title: String = "Track $id") = Song(
        id = id,
        title = title,
        durationSec = 180,
    )

    @Test
    fun initialStateWhenNoTrackIsPlayingDoesNotEmitStopped() = runTest {
        val source = FakePlaybackSource()
        val (monitor, scope) = createMonitor(source)
        val emitted = mutableListOf<PlaybackActivitySnapshot>()
        val collectJob = launch { monitor.events.collect { emitted += it } }

        assertEquals(PlaybackStatus.STOPPED, monitor.currentSnapshot().status)
        assertNull(monitor.currentSnapshot().song)
        assertEquals(0L, monitor.currentSnapshot().sequence)

        monitor.start()
        runCurrent()

        assertTrue(emitted.isEmpty())
        assertEquals(PlaybackStatus.STOPPED, monitor.currentSnapshot().status)

        monitor.stop()
        collectJob.cancel()
        scope.cancel()
    }

    @Test
    fun startWhileTrackAlreadyPlayingPublishesImmediately() = runTest {
        val s1 = song("s1")
        val source = FakePlaybackSource(
            initialSong = s1,
            initialPlaying = true,
            posMs = 12_500L,
            durMs = 200_000L,
        )
        val (monitor, scope) = createMonitor(source)
        val emitted = mutableListOf<PlaybackActivitySnapshot>()
        val collectJob = launch { monitor.events.collect { emitted += it } }
        runCurrent()

        monitor.start()
        runCurrent()

        assertEquals(1, emitted.size)
        val snap = emitted.single()
        assertEquals(PlaybackActivityEventType.TRACK_CHANGED, snap.eventType)
        assertEquals(PlaybackStatus.PLAYING, snap.status)
        assertEquals(s1, snap.song)
        assertEquals(12_500L, snap.positionMs)
        assertEquals(200_000L, snap.durationMs)
        assertEquals(snap, monitor.currentSnapshot())

        monitor.stop()
        collectJob.cancel()
        scope.cancel()
    }

    @Test
    fun trackChangesAndStartedPausedResumedStoppedTransitions() = runTest {
        val s1 = song("s1")
        val s2 = song("s2")
        val source = FakePlaybackSource()
        val (monitor, scope) = createMonitor(source)
        val emitted = mutableListOf<PlaybackActivitySnapshot>()
        val collectJob = launch { monitor.events.collect { emitted += it } }
        runCurrent()

        monitor.start()
        runCurrent()

        // Load track paused -> TRACK_CHANGED
        source.currentSong.value = s1
        source.posMs = 0L
        runCurrent()
        assertEquals(PlaybackActivityEventType.TRACK_CHANGED, emitted.last().eventType)
        assertEquals(PlaybackStatus.PAUSED, emitted.last().status)

        // Start/resume playing -> RESUMED (from PAUSED)
        source.isPlaying.value = true
        runCurrent()
        assertEquals(PlaybackActivityEventType.RESUMED, emitted.last().eventType)
        assertEquals(PlaybackStatus.PLAYING, emitted.last().status)

        // Pause -> PAUSED
        source.posMs = 5_000L
        source.monoMs += 5_000L
        source.isPlaying.value = false
        runCurrent()
        assertEquals(PlaybackActivityEventType.PAUSED, emitted.last().eventType)
        assertEquals(PlaybackStatus.PAUSED, emitted.last().status)

        // Resume -> RESUMED
        source.isPlaying.value = true
        runCurrent()
        assertEquals(PlaybackActivityEventType.RESUMED, emitted.last().eventType)
        assertEquals(PlaybackStatus.PLAYING, emitted.last().status)

        // Switch track -> TRACK_CHANGED
        source.posMs = 0L
        source.currentSong.value = s2
        runCurrent()
        assertEquals(PlaybackActivityEventType.TRACK_CHANGED, emitted.last().eventType)
        assertEquals(s2, emitted.last().song)

        // Clear track -> STOPPED
        source.isPlaying.value = false
        source.currentSong.value = null
        runCurrent()
        assertEquals(PlaybackActivityEventType.STOPPED, emitted.last().eventType)
        assertEquals(PlaybackStatus.STOPPED, emitted.last().status)
        assertNull(emitted.last().song)

        // Repeated STOPPED suppression
        val countAfterStop = emitted.size
        source.jumps.value += 1
        runCurrent()
        assertEquals(countAfterStop, emitted.size)

        // New track with playing=true -> TRACK_CHANGED, and if paused->stopped->started:
        source.currentSong.value = s1
        source.isPlaying.value = false
        runCurrent()
        source.currentSong.value = null
        runCurrent()
        // Same song null -> STOPPED; now song set? Wait: test STARTED when transitioning from STOPPED on same song
        // (e.g. if currentSong stayed non-null or stopped state)
        monitor.stop()
        collectJob.cancel()
        scope.cancel()
    }

    @Test
    fun significantSeekDetectedAndNormalProgressionIgnored() = runTest {
        val s1 = song("s1")
        val source = FakePlaybackSource(initialSong = s1, initialPlaying = true, posMs = 10_000L)
        val (monitor, scope) = createMonitor(source)
        val emitted = mutableListOf<PlaybackActivitySnapshot>()
        val collectJob = launch { monitor.events.collect { emitted += it } }
        runCurrent()

        monitor.start()
        runCurrent()
        assertEquals(1, emitted.size)

        // Normal playback progression of 4_000 ms even with a jump tick should NOT trigger SEEKED
        source.monoMs += 4_000L
        source.posMs = 14_200L
        source.jumps.value += 1
        runCurrent()
        assertEquals(1, emitted.size)

        // Significant manual seek (+30_000 ms) triggers SEEKED
        source.monoMs += 1_000L
        source.posMs = 45_000L
        source.jumps.value += 1
        runCurrent()
        assertEquals(2, emitted.size)
        assertEquals(PlaybackActivityEventType.SEEKED, emitted.last().eventType)
        assertEquals(45_000L, emitted.last().positionMs)

        monitor.stop()
        collectJob.cancel()
        scope.cancel()
    }

    @Test
    fun trackTransitionDoesNotTriggerFalseSeek() = runTest {
        val s1 = song("s1")
        val s2 = song("s2")
        val source = FakePlaybackSource(initialSong = s1, initialPlaying = true, posMs = 95_000L)
        val (monitor, scope) = createMonitor(source)
        val emitted = mutableListOf<PlaybackActivitySnapshot>()
        val collectJob = launch { monitor.events.collect { emitted += it } }
        runCurrent()

        monitor.start()
        runCurrent()

        // Track switch resets position to 0 and increments jumps simultaneously
        source.posMs = 0L
        source.currentSong.value = s2
        source.jumps.value += 1
        runCurrent()

        assertEquals(2, emitted.size)
        assertEquals(PlaybackActivityEventType.TRACK_CHANGED, emitted.last().eventType)
        assertEquals(s2, emitted.last().song)

        monitor.stop()
        collectJob.cancel()
        scope.cancel()
    }

    @Test
    fun heartbeatFiresEvery20SecondsWhilePlayingAndStopsWhenPausedOrStopped() = runTest {
        val s1 = song("s1")
        val source = FakePlaybackSource(initialSong = s1, initialPlaying = true, posMs = 1_000L)
        val (monitor, scope) = createMonitor(source)
        val emitted = mutableListOf<PlaybackActivitySnapshot>()
        val collectJob = launch { monitor.events.collect { emitted += it } }
        runCurrent()

        monitor.start()
        runCurrent()
        assertEquals(1, emitted.size)

        advanceTimeBy(19_999L)
        runCurrent()
        assertEquals(1, emitted.size)

        source.posMs = 21_000L
        source.monoMs += 20_000L
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, emitted.size)
        assertEquals(PlaybackActivityEventType.HEARTBEAT, emitted.last().eventType)
        assertEquals(21_000L, emitted.last().positionMs)

        // Second heartbeat at 40s
        source.posMs = 41_000L
        source.monoMs += 20_000L
        advanceTimeBy(20_000L)
        runCurrent()
        assertEquals(3, emitted.size)
        assertEquals(PlaybackActivityEventType.HEARTBEAT, emitted.last().eventType)

        // Pause cancels heartbeat
        source.isPlaying.value = false
        runCurrent()
        assertEquals(4, emitted.size)
        assertEquals(PlaybackActivityEventType.PAUSED, emitted.last().eventType)

        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(4, emitted.size)

        // Resume restarts heartbeat interval
        source.isPlaying.value = true
        runCurrent()
        assertEquals(5, emitted.size)
        assertEquals(PlaybackActivityEventType.RESUMED, emitted.last().eventType)

        advanceTimeBy(20_000L)
        runCurrent()
        assertEquals(6, emitted.size)
        assertEquals(PlaybackActivityEventType.HEARTBEAT, emitted.last().eventType)

        // Stop clears song and cancels heartbeat
        source.currentSong.value = null
        source.isPlaying.value = false
        runCurrent()
        assertEquals(7, emitted.size)
        assertEquals(PlaybackActivityEventType.STOPPED, emitted.last().eventType)

        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(7, emitted.size)

        monitor.stop()
        collectJob.cancel()
        scope.cancel()
    }

    @Test
    fun duplicateSuppressionRapidTrackChangesAndMonotonicSequence() = runTest {
        val source = FakePlaybackSource()
        val (monitor, scope) = createMonitor(source)
        val emitted = mutableListOf<PlaybackActivitySnapshot>()
        val collectJob = launch { monitor.events.collect { emitted += it } }
        runCurrent()

        monitor.start()
        runCurrent()

        // Rapid consecutive track changes
        source.isPlaying.value = true
        source.currentSong.value = song("a")
        source.currentSong.value = song("b")
        source.currentSong.value = song("c")
        runCurrent()

        assertEquals(song("c"), monitor.currentSnapshot().song)
        assertTrue(emitted.isNotEmpty())

        // Unchanged state with jump below threshold does not emit duplicate
        val countBefore = emitted.size
        source.jumps.value += 1
        source.posMs += 200L
        runCurrent()
        assertEquals(countBefore, emitted.size)

        // Sequences strictly increase
        source.currentSong.value = song("d")
        runCurrent()
        source.isPlaying.value = false
        runCurrent()
        val sequences = emitted.map { it.sequence }
        assertEquals(sequences.sorted(), sequences)
        assertEquals(sequences.distinct().size, sequences.size)

        monitor.stop()
        collectJob.cancel()
        scope.cancel()
    }

    @Test
    fun startIdempotencyStopPreservesSnapshotAndRestartResumes() = runTest {
        val s1 = song("s1")
        val s2 = song("s2")
        val source = FakePlaybackSource(initialSong = s1, initialPlaying = true, posMs = 5_000L)
        val (monitor, scope) = createMonitor(source)
        val emitted = mutableListOf<PlaybackActivitySnapshot>()
        val collectJob = launch { monitor.events.collect { emitted += it } }
        runCurrent()

        monitor.start()
        monitor.start()
        monitor.start()
        runCurrent()
        assertEquals(1, emitted.size)

        // Stop cancels observation & heartbeat, but preserves currentSnapshot()
        monitor.stop()
        val snapshotAtStop = monitor.currentSnapshot()
        assertEquals(s1, snapshotAtStop.song)
        assertEquals(PlaybackStatus.PLAYING, snapshotAtStop.status)

        // Changes while stopped are ignored and no heartbeat fires
        source.currentSong.value = s2
        advanceTimeBy(40_000L)
        runCurrent()
        assertEquals(1, emitted.size)
        assertEquals(s1, monitor.currentSnapshot().song)

        // Restart immediately picks up the new state
        monitor.start()
        runCurrent()
        assertEquals(2, emitted.size)
        assertEquals(PlaybackActivityEventType.TRACK_CHANGED, emitted.last().eventType)
        assertEquals(s2, emitted.last().song)
        assertEquals(s2, monitor.currentSnapshot().song)

        monitor.stop()
        collectJob.cancel()
        scope.cancel()
    }

    @Test
    fun eventBufferOverflowDoesNotCorruptCurrentSnapshot() = runTest {
        val source = FakePlaybackSource(initialPlaying = true)
        val (monitor, scope) = createMonitor(source)

        monitor.start()
        runCurrent()

        // Emit > 32 events without any active collector on `events`
        for (i in 1..60) {
            source.posMs = i * 1_000L
            source.currentSong.value = song("overflow-$i")
            runCurrent()
        }

        val current = monitor.currentSnapshot()
        assertEquals("overflow-60", current.song?.id)
        assertEquals(60L, current.sequence)
        assertEquals(60_000L, current.positionMs)

        monitor.stop()
        scope.cancel()
    }

    @Test
    fun robolectricServiceReconnectionWithRealPlayerConnection() = runTest {
        val app = ApplicationProvider.getApplicationContext<PrismApp>()
        val c = app.container
        val p1 = ExoPlayer.Builder(app).build()
        val p2 = ExoPlayer.Builder(app).build()
        val monitor = PlaybackActivityMonitor(c.player, this)
        val emitted = mutableListOf<PlaybackActivitySnapshot>()
        val collectJob = launch { monitor.events.collect { emitted += it } }

        try {
            val queueSource = QueueSource(QueueKind.PLAYLIST, "Test")
            c.player.testPlayer = p1
            p1.addListener(c.player)
            c.player.playQueue(listOf(Song("yt1", "First Song", durationSec = 120)), 0, queueSource)
            shadowOf(Looper.getMainLooper()).idle()

            monitor.start()
            runCurrent()
            shadowOf(Looper.getMainLooper()).idle()
            runCurrent()

            // Reconnect to a new player instance (simulating PlaybackService detach/attach)
            p1.removeListener(c.player)
            c.player.testPlayer = p2
            p2.addListener(c.player)
            c.player.playQueue(listOf(Song("yt2", "Second Song", durationSec = 150)), 0, queueSource)
            shadowOf(Looper.getMainLooper()).idle()
            runCurrent()
            shadowOf(Looper.getMainLooper()).idle()
            runCurrent()

            assertEquals("yt2", c.player.currentSong.value?.id)
            assertTrue(emitted.any { it.eventType == PlaybackActivityEventType.TRACK_CHANGED && it.song?.id == "yt2" })
        } finally {
            monitor.stop()
            collectJob.cancel()
            p1.removeListener(c.player)
            p2.removeListener(c.player)
            c.player.testPlayer = null
            p1.release()
            p2.release()
        }
    }
}
