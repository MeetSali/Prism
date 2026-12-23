package com.prism.music.data.everwave

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.prism.music.playback.PlaybackActivityMonitor
import com.prism.music.playback.PlaybackActivitySnapshot
import com.prism.music.playback.PlaybackStatus
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.realtime.Realtime
import io.github.jan.supabase.realtime.RealtimeChannel
import io.github.jan.supabase.realtime.broadcast
import io.github.jan.supabase.realtime.broadcastFlow
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.decodeJoinsAs
import io.github.jan.supabase.realtime.decodeLeavesAs
import io.github.jan.supabase.realtime.realtime
import io.github.jan.supabase.realtime.track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface SpacePresenceEvent {
    data class PresenceDiff(
        val joins: Map<String, SpacePresencePayload>,
        val leaves: Map<String, SpacePresencePayload>,
    ) : SpacePresenceEvent

    data class ListeningBroadcast(
        val payload: ListeningActivityBroadcastPayload,
    ) : SpacePresenceEvent
}

interface SpacePresenceRealtimeSource {
    fun connect(spaceId: String, userId: String): Flow<SpacePresenceEvent>
    fun channelStatus(): Flow<RealtimeChannel.Status>
    fun realtimeStatus(): Flow<Realtime.Status>
    suspend fun trackPresence(payload: SpacePresencePayload)
    suspend fun untrackPresence()
    suspend fun sendListeningBroadcast(payload: ListeningActivityBroadcastPayload)
    suspend fun disconnect()
}

class SupabaseSpacePresenceRealtimeSource(
    private val client: SupabaseClient,
) : SpacePresenceRealtimeSource {

    @Volatile
    private var activeChannel: RealtimeChannel? = null

    private val _channelFlow = MutableStateFlow<RealtimeChannel?>(null)

    override fun connect(spaceId: String, userId: String): Flow<SpacePresenceEvent> = flow {
        disconnect()
        val channel = client.realtime.channel(channelTopic(spaceId)) {
            isPrivate = true
            presence {
                key = userId
            }
            broadcast {
                receiveOwnBroadcasts = false
                acknowledgeBroadcasts = false
            }
        }
        activeChannel = channel
        _channelFlow.value = channel
        try {
            val presenceEvents = channel.presenceChangeFlow().map { action ->
                val joins = action.joins.mapNotNull { (ref, presence) ->
                    runCatching {
                        ref to SpacePresenceSanitizer.json.decodeFromJsonElement(
                            SpacePresencePayload.serializer(),
                            presence.state,
                        )
                    }.getOrNull()
                }.toMap()
                val leaves = action.leaves.mapNotNull { (ref, presence) ->
                    runCatching {
                        ref to SpacePresenceSanitizer.json.decodeFromJsonElement(
                            SpacePresencePayload.serializer(),
                            presence.state,
                        )
                    }.getOrNull()
                }.toMap()
                SpacePresenceEvent.PresenceDiff(joins = joins, leaves = leaves)
            }
            val broadcastEvents = channel
                .broadcastFlow<ListeningActivityBroadcastPayload>(EVENT_LISTENING_ACTIVITY)
                .map { SpacePresenceEvent.ListeningBroadcast(it) }

            logPresence("subscribing topic=${channelTopic(spaceId)}")
            channel.subscribe(blockUntilSubscribed = true)
            logPresence("subscribed topic=${channelTopic(spaceId)}")

            merge(presenceEvents, broadcastEvents).collect { event ->
                emit(event)
            }
        } finally {
            if (activeChannel === channel) {
                activeChannel = null
                _channelFlow.value = null
            }
            logPresence("cleanup topic=${channelTopic(spaceId)}")
            runCatching { channel.untrack() }
            runCatching { client.realtime.removeChannel(channel) }
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun channelStatus(): Flow<RealtimeChannel.Status> =
        _channelFlow.flatMapLatest { ch -> ch?.status ?: emptyFlow() }

    override fun realtimeStatus(): Flow<Realtime.Status> = client.realtime.status

    override suspend fun trackPresence(payload: SpacePresencePayload) {
        val channel = activeChannel ?: return
        logPresence("track appState=${payload.appState} sharing=${payload.sharingListening}")
        channel.track(payload)
    }

    override suspend fun untrackPresence() {
        val channel = activeChannel ?: return
        logPresence("untrack")
        runCatching { channel.untrack() }
    }

    override suspend fun sendListeningBroadcast(payload: ListeningActivityBroadcastPayload) {
        val channel = activeChannel ?: return
        logPresence("broadcast status=${payload.status} seq=${payload.sequence}")
        channel.broadcast(EVENT_LISTENING_ACTIVITY, payload)
    }

    override suspend fun disconnect() {
        val channel = activeChannel ?: return
        activeChannel = null
        _channelFlow.value = null
        runCatching { channel.untrack() }
        runCatching { client.realtime.removeChannel(channel) }
    }

    companion object {
        const val EVENT_LISTENING_ACTIVITY = "listening_activity"
        fun channelTopic(spaceId: String): String = "everwave:presence:$spaceId"
    }
}

/**
 * Application-scoped manager for Everwave Private Space online presence and listening activity.
 * Never depends on UI/Activity lifecycle and never persists presence or listening activity to PostgreSQL.
 */
class SpacePresenceManager(
    private val authState: StateFlow<EverwaveAuthState>,
    private val currentSpace: StateFlow<PrivateSpaceDetails?>,
    private val onlinePresenceEnabled: Flow<Boolean>,
    private val listeningActivityEnabled: Flow<Boolean>,
    private val playbackMonitor: PlaybackActivityMonitor,
    private val realtimeSource: SpacePresenceRealtimeSource,
    private val scope: CoroutineScope,
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
    private val retryDelaysMs: List<Long> = DEFAULT_RETRY_DELAYS_MS,
) {
    private data class DesiredSession(
        val userId: String?,
        val space: PrivateSpaceDetails?,
        val onlineEnabled: Boolean,
        val listeningEnabled: Boolean,
    ) {
        val canConnect: Boolean get() = !userId.isNullOrBlank() && space != null && onlineEnabled
    }

    private val lock = Any()
    private val lifecycleMutex = Mutex()

    private val _state = MutableStateFlow(SpacePresenceUiState())
    val state: StateFlow<SpacePresenceUiState> = _state.asStateFlow()

    private var lifecycleJob: Job? = null
    private var connectionJob: Job? = null
    private var channelStatusJob: Job? = null
    private var reconnectJob: Job? = null
    private var listeningJob: Job? = null

    @Volatile
    private var sessionGeneration: Long = 0L

    private var activeSpaceId: String? = null
    private var activeUserId: String? = null
    private var activePartnerIds: Set<String> = emptySet()
    private val partnerPresenceRefs = mutableMapOf<String, MutableSet<String>>()
    private var isSubscribed: Boolean = false
    private var isForeground: Boolean = true
    private var latestListeningEnabled: Boolean = false
    private var startedMonitor: Boolean = false

    private var outboundSequence: Long = 0L
    private var lastMonitorSequenceSent: Long = -1L
    private var lastPartnerSequence: Long = 0L

    fun start() {
        synchronized(lock) {
            if (lifecycleJob?.isActive == true) return
            val startGen = ++sessionGeneration
            lifecycleJob = scope.launch {
                combine(
                    authState,
                    currentSpace,
                    onlinePresenceEnabled.distinctUntilChanged(),
                    listeningActivityEnabled.distinctUntilChanged(),
                ) { auth, space, online, listening ->
                    val userId = (auth as? EverwaveAuthState.SignedIn)?.userId
                    DesiredSession(
                        userId = userId,
                        space = space,
                        onlineEnabled = online,
                        listeningEnabled = listening,
                    )
                }.collect { desired ->
                    lifecycleMutex.withLock {
                        if (sessionGeneration == startGen) {
                            reconcile(desired)
                        }
                    }
                }
            }
        }
    }

    fun stop() {
        val stopGen: Long
        synchronized(lock) {
            stopGen = ++sessionGeneration
            lifecycleJob?.cancel()
            lifecycleJob = null
        }
        scope.launch {
            lifecycleMutex.withLock {
                if (sessionGeneration == stopGen) {
                    teardownSession(sendClearedBroadcast = true)
                }
            }
        }
    }

    fun setAppInForeground(inForeground: Boolean) {
        isForeground = inForeground
        logPresence("lifecycle appState=${currentAppState()} subscribed=$isSubscribed gen=$sessionGeneration")
        val userId = activeUserId ?: return
        val spaceId = activeSpaceId ?: return
        if (isSubscribed) {
            scope.launch {
                runCatching {
                    realtimeSource.trackPresence(
                        SpacePresencePayload(
                            userId = userId,
                            appState = currentAppState(),
                            sharingListening = latestListeningEnabled,
                        )
                    )
                }.onFailure { err ->
                    logPresence("trackPresence foreground/background failed: ${err::class.simpleName}")
                }
            }
        } else if (inForeground && connectionJob?.isActive != true) {
            val gen = sessionGeneration
            scope.launch {
                lifecycleMutex.withLock {
                    if (sessionGeneration == gen && !isSubscribed && activeSpaceId == spaceId && activeUserId == userId) {
                        logPresence("foreground restore restarting connection space=$spaceId gen=$gen")
                        launchConnection(spaceId, userId, gen)
                    }
                }
            }
        }
    }

    private suspend fun reconcile(desired: DesiredSession) {
        latestListeningEnabled = desired.listeningEnabled
        _state.update {
            it.copy(
                onlinePresenceEnabled = desired.onlineEnabled,
                listeningActivityEnabled = desired.listeningEnabled,
            )
        }

        if (!desired.canConnect) {
            teardownSession(sendClearedBroadcast = true)
            _state.value = SpacePresenceUiState(
                activeSpaceId = null,
                onlinePresenceEnabled = desired.onlineEnabled,
                listeningActivityEnabled = desired.listeningEnabled,
                isConnected = false,
                partner = null,
            )
            return
        }

        val space = desired.space!!
        val userId = desired.userId!!
        val partnerIds = space.members.filter { !it.isCurrentUser && it.userId != userId }.map { it.userId }.toSet()
        activePartnerIds = partnerIds

        val spaceChanged = activeSpaceId != space.id || activeUserId != userId
        if (spaceChanged) {
            teardownSession(sendClearedBroadcast = true)
            startSession(space.id, userId, partnerIds, desired.listeningEnabled)
        } else {
            updateListeningSharing(desired.listeningEnabled)
        }
    }

    private fun startSession(
        spaceId: String,
        userId: String,
        partnerIds: Set<String>,
        listeningEnabled: Boolean,
    ) {
        val currentGen = sessionGeneration
        activeSpaceId = spaceId
        activeUserId = userId
        activePartnerIds = partnerIds
        partnerPresenceRefs.clear()
        isSubscribed = false
        lastPartnerSequence = 0L
        lastMonitorSequenceSent = -1L

        _state.value = SpacePresenceUiState(
            activeSpaceId = spaceId,
            onlinePresenceEnabled = true,
            listeningActivityEnabled = listeningEnabled,
            isConnected = false,
            partner = null,
        )

        channelStatusJob = scope.launch {
            realtimeSource.channelStatus().collect { status ->
                if (sessionGeneration != currentGen) return@collect
                val subscribed = status == RealtimeChannel.Status.SUBSCRIBED
                val becameSubscribed = subscribed && !isSubscribed
                isSubscribed = subscribed
                _state.update { it.copy(isConnected = subscribed) }
                logPresence("channelStatus=$status space=$spaceId gen=$currentGen")
                if (becameSubscribed) {
                    onChannelSubscribed(userId)
                }
            }
        }

        reconnectJob = scope.launch {
            var wasDisconnected = false
            var hadSubscribed = false
            realtimeSource.realtimeStatus().collect { status ->
                if (sessionGeneration != currentGen) return@collect
                if (isSubscribed) hadSubscribed = true
                logPresence("realtimeStatus=$status subscribed=$isSubscribed hadSubscribed=$hadSubscribed gen=$currentGen")
                when (status) {
                    Realtime.Status.DISCONNECTED -> if (hadSubscribed || isSubscribed) wasDisconnected = true
                    Realtime.Status.CONNECTED -> {
                        if (wasDisconnected) {
                            wasDisconnected = false
                            if (activeUserId == userId && activeSpaceId == spaceId) {
                                if (isSubscribed) {
                                    onChannelSubscribed(userId)
                                } else {
                                    logPresence("reconnected while unsubscribed; restarting channel space=$spaceId gen=$currentGen")
                                    connectionJob?.cancel()
                                    launchConnection(spaceId, userId, currentGen)
                                }
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }

        launchConnection(spaceId, userId, currentGen)
    }

    private fun launchConnection(spaceId: String, userId: String, currentGen: Long) {
        connectionJob?.cancel()
        connectionJob = scope.launch {
            var retryIndex = 0
            while (isActive && sessionGeneration == currentGen) {
                try {
                    realtimeSource.connect(spaceId, userId).collect { event ->
                        retryIndex = 0
                        if (sessionGeneration == currentGen) {
                            handleRealtimeEvent(event, userId)
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Throwable) {
                    logPresence("connect error=${err::class.simpleName} retry=$retryIndex space=$spaceId gen=$currentGen")
                }
                if (!isActive || sessionGeneration != currentGen) break
                val delayMs = retryDelaysMs[retryIndex.coerceAtMost(retryDelaysMs.lastIndex)]
                retryIndex++
                delay(delayMs)
            }
        }
    }

    private suspend fun onChannelSubscribed(userId: String) {
        runCatching {
            realtimeSource.trackPresence(
                SpacePresencePayload(
                    userId = userId,
                    appState = currentAppState(),
                    sharingListening = latestListeningEnabled,
                )
            )
        }
        updateListeningSharing(latestListeningEnabled, trackPresenceUpdate = false)
    }

    private suspend fun updateListeningSharing(enabled: Boolean, trackPresenceUpdate: Boolean = true) {
        val userId = activeUserId
        if (!enabled) {
            val wasSharing = listeningJob != null || startedMonitor
            listeningJob?.cancel()
            listeningJob = null
            if (startedMonitor) {
                playbackMonitor.stop()
                startedMonitor = false
            }
            lastMonitorSequenceSent = -1L
            if (wasSharing && isSubscribed && userId != null) {
                runCatching {
                    realtimeSource.trackPresence(
                        SpacePresencePayload(
                            userId = userId,
                            appState = currentAppState(),
                            sharingListening = false,
                        )
                    )
                }
                sendClearedBroadcast(userId)
            }
            return
        }

        if (!isSubscribed || userId == null) return

        if (trackPresenceUpdate) {
            runCatching {
                realtimeSource.trackPresence(
                    SpacePresencePayload(
                        userId = userId,
                        appState = currentAppState(),
                        sharingListening = true,
                    )
                )
            }
        }

        if (!startedMonitor) {
            playbackMonitor.start()
            startedMonitor = true
        }

        if (listeningJob?.isActive == true) return
        val currentGen = sessionGeneration
        // Observe StateFlow `current` so initial active playback is never lost across start() or reconnect.
        listeningJob = scope.launch {
            playbackMonitor.current.collect { snapshot ->
                if (sessionGeneration != currentGen || !latestListeningEnabled || !isSubscribed) return@collect
                if (snapshot.sequence == 0L && snapshot.status == PlaybackStatus.STOPPED) return@collect
                if (snapshot.sequence <= lastMonitorSequenceSent) return@collect
                lastMonitorSequenceSent = snapshot.sequence
                broadcastSnapshot(userId, snapshot)
            }
        }
    }

    private suspend fun handleRealtimeEvent(event: SpacePresenceEvent, currentUserId: String) {
        when (event) {
            is SpacePresenceEvent.PresenceDiff -> {
                var partnerJoined = false
                // Process joins before leaves so a Presence update (new phx_ref + old phx_ref)
                // never drops the partner offline or wipes cached listening activity.
                for ((ref, raw) in event.joins) {
                    val sanitized = SpacePresenceSanitizer.sanitizePresence(raw, activePartnerIds, currentUserId)
                        ?: continue
                    val refs = partnerPresenceRefs.getOrPut(sanitized.userId) { mutableSetOf() }
                    val wasEmpty = refs.isEmpty()
                    refs.add(ref)
                    logPresence("presence join ref=$ref refs=${refs.size} appState=${sanitized.appState} sharing=${sanitized.sharingListening}")
                    if (wasEmpty) {
                        partnerJoined = true
                    }
                    _state.update { current ->
                        val existingListening = if (current.partner?.userId == sanitized.userId) {
                            current.partner.listening
                        } else {
                            null
                        }
                        current.copy(
                            partner = PartnerPresenceState(
                                userId = sanitized.userId,
                                isOnline = true,
                                appState = sanitized.appState,
                                sharingListening = sanitized.sharingListening,
                                listening = if (sanitized.sharingListening) existingListening else null,
                            )
                        )
                    }
                }
                for ((ref, raw) in event.leaves) {
                    val sanitized = SpacePresenceSanitizer.sanitizePresence(raw, activePartnerIds, currentUserId)
                        ?: continue
                    val refs = partnerPresenceRefs[sanitized.userId]
                    refs?.remove(ref)
                    logPresence("presence leave ref=$ref remaining=${refs?.size ?: 0}")
                    if (refs.isNullOrEmpty()) {
                        partnerPresenceRefs.remove(sanitized.userId)
                        lastPartnerSequence = 0L
                        _state.update { current ->
                            if (current.partner?.userId == sanitized.userId) {
                                current.copy(
                                    partner = current.partner.copy(
                                        isOnline = false,
                                        listening = null,
                                    )
                                )
                            } else {
                                current
                            }
                        }
                    }
                }
                if (partnerJoined && latestListeningEnabled && isSubscribed) {
                    val snap = playbackMonitor.currentSnapshot()
                    if (snap.status != PlaybackStatus.STOPPED) {
                        lastMonitorSequenceSent = maxOf(lastMonitorSequenceSent, snap.sequence)
                        broadcastSnapshot(currentUserId, snap)
                    }
                }
            }

            is SpacePresenceEvent.ListeningBroadcast -> {
                val sanitized = SpacePresenceSanitizer.sanitizeInboundBroadcast(
                    payload = event.payload,
                    expectedPartnerIds = activePartnerIds,
                    currentUserId = currentUserId,
                ) ?: return
                if (sanitized.sequence <= lastPartnerSequence) return
                lastPartnerSequence = sanitized.sequence
                val senderId = event.payload.userId.trim()
                _state.update { current ->
                    val existing = current.partner
                    val updatedPartner = if (existing != null && existing.userId == senderId) {
                        existing.copy(
                            isOnline = true,
                            sharingListening = sanitized.status != PlaybackStatus.STOPPED,
                            listening = if (sanitized.status == PlaybackStatus.STOPPED) null else sanitized,
                        )
                    } else {
                        PartnerPresenceState(
                            userId = senderId,
                            isOnline = true,
                            sharingListening = sanitized.status != PlaybackStatus.STOPPED,
                            listening = if (sanitized.status == PlaybackStatus.STOPPED) null else sanitized,
                        )
                    }
                    current.copy(partner = updatedPartner)
                }
            }
        }
    }

    private suspend fun broadcastSnapshot(userId: String, snapshot: PlaybackActivitySnapshot) {
        val seq = ++outboundSequence
        val payload = SpacePresenceSanitizer.buildOutboundBroadcast(
            userId = userId,
            snapshot = snapshot,
            sentAtMs = wallClockMs(),
            sequence = seq,
        )
        runCatching {
            realtimeSource.sendListeningBroadcast(payload)
        }
    }

    private suspend fun sendClearedBroadcast(userId: String) {
        val seq = ++outboundSequence
        val payload = SpacePresenceSanitizer.clearedBroadcast(
            userId = userId,
            sentAtMs = wallClockMs(),
            sequence = seq,
        )
        runCatching {
            realtimeSource.sendListeningBroadcast(payload)
        }
    }

    private suspend fun teardownSession(sendClearedBroadcast: Boolean) {
        val prevUserId = activeUserId
        val wasSubscribed = isSubscribed
        val wasSharing = listeningJob != null || startedMonitor

        listeningJob?.cancel()
        listeningJob = null
        if (startedMonitor) {
            playbackMonitor.stop()
            startedMonitor = false
        }
        if (sendClearedBroadcast && wasSharing && wasSubscribed && prevUserId != null) {
            sendClearedBroadcast(prevUserId)
        }

        channelStatusJob?.cancel()
        channelStatusJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        connectionJob?.cancel()
        connectionJob = null

        isSubscribed = false
        activeSpaceId = null
        activeUserId = null
        activePartnerIds = emptySet()
        partnerPresenceRefs.clear()
        lastMonitorSequenceSent = -1L
        lastPartnerSequence = 0L

        runCatching { realtimeSource.untrackPresence() }
        runCatching { realtimeSource.disconnect() }
    }

    private fun currentAppState(): String =
        if (isForeground) SpacePresencePayload.APP_STATE_FOREGROUND
        else SpacePresencePayload.APP_STATE_BACKGROUND

    companion object {
        val DEFAULT_RETRY_DELAYS_MS = listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L)
    }
}

/**
 * Application-scoped coordinator that discovers the user's Private Space after Everwave session
 * restoration without requiring any screen to open, and starts [SpacePresenceManager] once ready.
 */
class EverwaveSpaceDiscovery(
    private val authState: StateFlow<EverwaveAuthState>,
    private val privateSpace: PrivateSpaceRepository,
    private val onSpaceReady: () -> Unit,
    private val scope: CoroutineScope,
    private val retryDelaysMs: List<Long> = DEFAULT_RETRY_DELAYS_MS,
) {
    private val lock = Any()
    private var started = false
    private var discoveryJob: Job? = null
    private var completedForUserId: String? = null

    fun start() {
        synchronized(lock) {
            if (started) return
            started = true
        }
        scope.launch {
            authState.collect { auth ->
                when (auth) {
                    is EverwaveAuthState.SignedOut -> {
                        discoveryJob?.cancel()
                        discoveryJob = null
                        completedForUserId = null
                        privateSpace.clearSpace()
                    }
                    is EverwaveAuthState.SignedIn -> {
                        val userId = auth.userId
                        if (
                            privateSpace.currentSpace.value == null &&
                            completedForUserId != userId &&
                            discoveryJob?.isActive != true
                        ) {
                            discoveryJob = scope.launch {
                                discoverSpace(userId)
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }
        scope.launch {
            combine(authState, privateSpace.currentSpace) { auth, space ->
                auth is EverwaveAuthState.SignedIn && space != null
            }.distinctUntilChanged().collect { shouldStart ->
                if (shouldStart) onSpaceReady()
            }
        }
    }

    private suspend fun discoverSpace(userId: String) {
        for (attempt in 0..retryDelaysMs.size) {
            val currentAuth = authState.value as? EverwaveAuthState.SignedIn ?: return
            if (currentAuth.userId != userId || privateSpace.currentSpace.value != null) return
            val result = runCatching { privateSpace.fetchCurrentSpace() }
            if (result.isSuccess) {
                if (authState.value !is EverwaveAuthState.SignedIn) {
                    privateSpace.clearSpace()
                    return
                }
                completedForUserId = userId
                return
            }
            val err = result.exceptionOrNull()
            if (err is CancellationException) throw err
            if (attempt < retryDelaysMs.size) {
                delay(retryDelaysMs[attempt])
            }
        }
    }

    companion object {
        val DEFAULT_RETRY_DELAYS_MS = listOf(2_000L, 5_000L, 15_000L, 30_000L)
    }
}

/**
 * Process-level lifecycle observer that forwards foreground/background transitions without
 * creating duplicate registrations or tying Presence to individual screens/Activities.
 */
class EverwaveAppLifecycleObserver(
    private val onForegroundChanged: (Boolean) -> Unit,
) : DefaultLifecycleObserver {

    private val lock = Any()
    private var attachedLifecycle: Lifecycle? = null

    fun attach(lifecycle: Lifecycle) {
        synchronized(lock) {
            if (attachedLifecycle === lifecycle) return
            attachedLifecycle?.removeObserver(this)
            attachedLifecycle = lifecycle
            lifecycle.addObserver(this)
        }
    }

    fun detach() {
        synchronized(lock) {
            attachedLifecycle?.removeObserver(this)
            attachedLifecycle = null
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        onForegroundChanged(true)
    }

    override fun onStop(owner: LifecycleOwner) {
        onForegroundChanged(false)
    }
}

private fun logPresence(message: String) {
    runCatching { android.util.Log.d("EverwavePresence", message) }
}
