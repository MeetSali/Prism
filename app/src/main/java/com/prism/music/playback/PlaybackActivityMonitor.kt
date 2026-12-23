package com.prism.music.playback

import android.os.SystemClock
import com.prism.music.data.model.Song
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs

enum class PlaybackStatus {
    PLAYING,
    PAUSED,
    STOPPED,
}

enum class PlaybackActivityEventType {
    TRACK_CHANGED,
    STARTED,
    RESUMED,
    PAUSED,
    STOPPED,
    SEEKED,
    HEARTBEAT,
}

data class PlaybackActivitySnapshot(
    val song: Song?,
    val status: PlaybackStatus,
    val positionMs: Long,
    val durationMs: Long,
    val eventType: PlaybackActivityEventType,
    val sequence: Long,
    val timestampMs: Long,
)

/**
 * Application-scoped observer of [PlayerConnection] that produces normalized, throttled playback
 * activity snapshots without adding a [androidx.media3.common.Player.Listener] or polling at high frequency.
 */
class PlaybackActivityMonitor internal constructor(
    private val currentSong: StateFlow<Song?>,
    private val isPlaying: StateFlow<Boolean>,
    private val jumps: StateFlow<Int>,
    private val readPositionAndDuration: () -> Pair<Long, Long>,
    private val scope: CoroutineScope,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val monotonicClockMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
    private val heartbeatIntervalMs: Long = DEFAULT_HEARTBEAT_INTERVAL_MS,
    private val seekThresholdMs: Long = DEFAULT_SEEK_THRESHOLD_MS,
) {
    constructor(
        player: PlayerConnection,
        scope: CoroutineScope,
    ) : this(
        currentSong = player.currentSong,
        isPlaying = player.isPlaying,
        jumps = player.jumps,
        readPositionAndDuration = { player.position to player.duration },
        scope = scope,
    )

    private val lock = Any()
    private val mutex = Mutex()

    private val _current = MutableStateFlow(
        PlaybackActivitySnapshot(
            song = null,
            status = PlaybackStatus.STOPPED,
            positionMs = 0L,
            durationMs = 0L,
            eventType = PlaybackActivityEventType.STOPPED,
            sequence = 0L,
            timestampMs = 0L,
        )
    )
    val current: StateFlow<PlaybackActivitySnapshot> = _current.asStateFlow()

    private val _events = MutableSharedFlow<PlaybackActivitySnapshot>(
        replay = 0,
        extraBufferCapacity = EVENT_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<PlaybackActivitySnapshot> = _events.asSharedFlow()

    private var monitorJob: Job? = null
    private var heartbeatJob: Job? = null

    private var sequenceCounter: Long = 0L
    private var hasSessionBaseline: Boolean = false
    private var baselineSongId: String? = null
    private var baselineStatus: PlaybackStatus = PlaybackStatus.STOPPED
    private var baselinePositionMs: Long = 0L
    private var baselineMonotonicMs: Long = 0L
    private var baselineJumps: Int = 0

    fun currentSnapshot(): PlaybackActivitySnapshot = _current.value

    /**
     * Starts observing playback state. Safe to call multiple times; if already active, this is a no-op.
     */
    fun start() {
        synchronized(lock) {
            if (monitorJob?.isActive == true) return
            hasSessionBaseline = false
            monitorJob = scope.launch {
                combine(currentSong, isPlaying, jumps) { song, playing, jumpCount ->
                    Triple(song, playing, jumpCount)
                }.collect { (song, playing, jumpCount) ->
                    mutex.withLock {
                        handleStateChange(song, playing, jumpCount)
                    }
                }
            }
        }
    }

    /**
     * Stops playback observation and cancels any active heartbeat timer.
     * Preserves the latest [current] snapshot.
     */
    fun stop() {
        synchronized(lock) {
            heartbeatJob?.cancel()
            heartbeatJob = null
            monitorJob?.cancel()
            monitorJob = null
            hasSessionBaseline = false
        }
    }

    private suspend fun handleStateChange(
        song: Song?,
        playing: Boolean,
        jumpCount: Int,
    ) {
        if (synchronized(lock) { monitorJob?.isActive != true }) return

        val (rawPos, rawDur) = withContext(mainDispatcher) { readPositionAndDuration() }
        if (synchronized(lock) { monitorJob?.isActive != true }) return

        val posMs = rawPos.coerceAtLeast(0L)
        val durMs = rawDur.coerceAtLeast(0L)
        val nowMono = monotonicClockMs()
        val newStatus = when {
            song == null -> PlaybackStatus.STOPPED
            playing -> PlaybackStatus.PLAYING
            else -> PlaybackStatus.PAUSED
        }

        if (!hasSessionBaseline) {
            hasSessionBaseline = true
            val previous = _current.value
            val eventType = classifyTransition(
                previousSongId = previous.song?.id,
                previousStatus = previous.status,
                newSong = song,
                newStatus = newStatus,
                jumpChanged = false,
                posMs = posMs,
                expectedPosMs = posMs,
            )
            updateBaseline(song?.id, newStatus, posMs, nowMono, jumpCount)
            if (eventType != null) {
                emitSnapshot(song, newStatus, posMs, durMs, eventType)
            }
            syncHeartbeat(newStatus, resetTimer = eventType != null)
            return
        }

        val expectedPosMs = if (baselineStatus == PlaybackStatus.PLAYING) {
            baselinePositionMs + (nowMono - baselineMonotonicMs).coerceAtLeast(0L)
        } else {
            baselinePositionMs
        }

        val eventType = classifyTransition(
            previousSongId = baselineSongId,
            previousStatus = baselineStatus,
            newSong = song,
            newStatus = newStatus,
            jumpChanged = jumpCount != baselineJumps,
            posMs = posMs,
            expectedPosMs = expectedPosMs,
        )

        updateBaseline(song?.id, newStatus, posMs, nowMono, jumpCount)
        if (eventType != null) {
            emitSnapshot(song, newStatus, posMs, durMs, eventType)
        }
        syncHeartbeat(newStatus, resetTimer = eventType != null)
    }

    private fun classifyTransition(
        previousSongId: String?,
        previousStatus: PlaybackStatus,
        newSong: Song?,
        newStatus: PlaybackStatus,
        jumpChanged: Boolean,
        posMs: Long,
        expectedPosMs: Long,
    ): PlaybackActivityEventType? {
        if (newSong == null) {
            return if (previousStatus != PlaybackStatus.STOPPED || previousSongId != null) {
                PlaybackActivityEventType.STOPPED
            } else {
                null
            }
        }
        if (newSong.id != previousSongId) {
            return PlaybackActivityEventType.TRACK_CHANGED
        }
        if (newStatus != previousStatus) {
            return when (newStatus) {
                PlaybackStatus.PLAYING -> {
                    if (previousStatus == PlaybackStatus.STOPPED) {
                        PlaybackActivityEventType.STARTED
                    } else {
                        PlaybackActivityEventType.RESUMED
                    }
                }
                PlaybackStatus.PAUSED -> PlaybackActivityEventType.PAUSED
                PlaybackStatus.STOPPED -> PlaybackActivityEventType.STOPPED
            }
        }
        if (jumpChanged && abs(posMs - expectedPosMs) >= seekThresholdMs) {
            return PlaybackActivityEventType.SEEKED
        }
        return null
    }

    private fun updateBaseline(
        songId: String?,
        status: PlaybackStatus,
        posMs: Long,
        nowMono: Long,
        jumpCount: Int,
    ) {
        baselineSongId = songId
        baselineStatus = status
        baselinePositionMs = posMs
        baselineMonotonicMs = nowMono
        baselineJumps = jumpCount
    }

    private fun emitSnapshot(
        song: Song?,
        status: PlaybackStatus,
        positionMs: Long,
        durationMs: Long,
        eventType: PlaybackActivityEventType,
    ) {
        sequenceCounter += 1L
        val snapshot = PlaybackActivitySnapshot(
            song = song,
            status = status,
            positionMs = positionMs,
            durationMs = durationMs,
            eventType = eventType,
            sequence = sequenceCounter,
            timestampMs = wallClockMs(),
        )
        _current.value = snapshot
        _events.tryEmit(snapshot)
    }

    private fun syncHeartbeat(status: PlaybackStatus, resetTimer: Boolean) {
        synchronized(lock) {
            if (monitorJob?.isActive != true || status != PlaybackStatus.PLAYING) {
                heartbeatJob?.cancel()
                heartbeatJob = null
                return
            }
            if (heartbeatJob?.isActive == true && !resetTimer) return
            heartbeatJob?.cancel()
            heartbeatJob = scope.launch {
                while (isActive) {
                    delay(heartbeatIntervalMs)
                    mutex.withLock {
                        if (monitorJob?.isActive != true) return@withLock
                        val song = currentSong.value ?: return@withLock
                        if (!isPlaying.value) return@withLock
                        val (rawPos, rawDur) = withContext(mainDispatcher) { readPositionAndDuration() }
                        if (monitorJob?.isActive != true) return@withLock
                        val posMs = rawPos.coerceAtLeast(0L)
                        val durMs = rawDur.coerceAtLeast(0L)
                        baselinePositionMs = posMs
                        baselineMonotonicMs = monotonicClockMs()
                        emitSnapshot(
                            song = song,
                            status = PlaybackStatus.PLAYING,
                            positionMs = posMs,
                            durationMs = durMs,
                            eventType = PlaybackActivityEventType.HEARTBEAT,
                        )
                    }
                }
            }
        }
    }

    companion object {
        const val DEFAULT_HEARTBEAT_INTERVAL_MS: Long = 20_000L
        const val DEFAULT_SEEK_THRESHOLD_MS: Long = 1_500L
        private const val EVENT_BUFFER_CAPACITY: Int = 32
    }
}
