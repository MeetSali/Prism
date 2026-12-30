package com.prism.music.ui.screens.everwave

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.prism.music.R
import com.prism.music.data.everwave.EverwaveAuthState
import com.prism.music.data.everwave.SharedPlaylistImportStatus
import com.prism.music.data.everwave.SharedPlaylistLoadDiagnostic
import com.prism.music.data.everwave.SharedPlaylistRpcArgs
import com.prism.music.data.innertube.SearchFilter
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.data.model.songCount
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import com.prism.music.tr
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.components.Artwork
import com.prism.music.ui.components.ArtworkAccent
import com.prism.music.ui.components.EmptyState
import com.prism.music.ui.components.FrostedBackdrop
import com.prism.music.ui.components.PrismButton
import com.prism.music.ui.components.PrismChip
import com.prism.music.ui.components.PrismOutlinedButton
import com.prism.music.ui.components.PrismTextButton
import com.prism.music.ui.components.PrismTextField
import com.prism.music.ui.components.ReorderList
import com.prism.music.ui.components.RoundAction
import com.prism.music.ui.components.SearchField
import com.prism.music.ui.components.SheetItem
import com.prism.music.ui.components.SongRow
import com.prism.music.ui.components.rememberArtPalette
import com.prism.music.ui.components.rememberFrost
import com.prism.music.ui.screens.PlayShufflePills
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.LocalUi
import com.prism.music.ui.theme.PrismIcons
import com.prism.music.ui.theme.PrismTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun SharedPlaylistDetailScreen(playlistId: String, bottomPadding: Dp) {
    val c = LocalContainer.current
    val nav = LocalNavigator.current
    val vm: SharedPlaylistsViewModel = viewModel(
        factory = SharedPlaylistsViewModel.factory(c.everwaveAuth, c.privateSpace, c.sharedPlaylists),
    )

    var initialLoadDone by remember(playlistId) { mutableStateOf(false) }
    LaunchedEffect(playlistId) {
        initialLoadDone = true
        vm.loadTracks(playlistId)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (initialLoadDone) {
            vm.loadTracks(playlistId)
        }
    }

    SharedPlaylistDetailContent(
        playlistId = playlistId,
        vm = vm,
        bottomPadding = bottomPadding,
        onBack = { nav.back() },
        onPlaySongs = { songs, startIndex, shuffle, title ->
            c.player.playQueue(
                listed = songs,
                startIndex = startIndex,
                source = QueueSource(QueueKind.PLAYLIST, title, originId = "shared:$playlistId"),
                shuffle = shuffle,
            )
        },
        isOnline = { c.network.isOnline() },
        searchSongs = { query ->
            withContext(Dispatchers.Default) {
                c.ytm.search(query, SearchFilter.SONGS).items
                    .filterIsInstance<SongItem>()
                    .map { it.song }
                    .filter { it.toSharedTrackInputOrNull() != null }
            }
        },
    )
}

@Composable
internal fun SharedPlaylistDetailContent(
    playlistId: String,
    vm: SharedPlaylistsViewModel,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onPlaySongs: (List<Song>, Int, Boolean, String) -> Unit,
    isOnline: () -> Boolean = { true },
    searchSongs: (suspend (String) -> List<Song>)? = null,
) {
    val state by vm.ui.collectAsState()
    val currentUserId = (state.authState as? EverwaveAuthState.SignedIn)?.userId
    val playlist = state.playlists.firstOrNull { it.id == playlistId }
    val tracksOrNull = state.tracksByPlaylist[playlistId]
    val tracks = tracksOrNull.orEmpty()
    val songs = remember(tracks) { tracks.map { it.toPrismSong() } }
    val firstArt = remember(songs) { songs.firstOrNull { !it.thumbnail.isNullOrBlank() }?.thumbnail }
    val memberNames = remember(state.space) {
        state.space?.members.orEmpty().associate { it.userId to it.displayName }
    }
    val formerMemberLabel = tr(R.string.shared_former_member)

    var query by rememberSaveable(playlistId) { mutableStateOf("") }
    var rearranging by rememberSaveable(playlistId) { mutableStateOf(false) }
    var addingSong by rememberSaveable(playlistId) { mutableStateOf(false) }
    var menuOpen by rememberSaveable(playlistId) { mutableStateOf(false) }
    var renameOpen by rememberSaveable(playlistId) { mutableStateOf(false) }
    var deleteOpen by rememberSaveable(playlistId) { mutableStateOf(false) }

    val isReady = playlist?.importStatus == SharedPlaylistImportStatus.READY
    val canManage = playlist != null && canManageImportingPlaylist(playlist, currentUserId)
    if (!isReady && rearranging) rearranging = false

    val visibleEntries = remember(tracks, songs, query) {
        val paired = tracks.zip(songs)
        val clean = query.trim().lowercase()
        if (clean.isEmpty()) paired
        else paired.filter { (_, song) ->
            song.title.lowercase().contains(clean) || song.artistText.lowercase().contains(clean)
        }
    }

    if (renameOpen && playlist != null) {
        var name by rememberSaveable(playlistId) { mutableStateOf(playlist.name) }
        var desc by rememberSaveable(playlistId) { mutableStateOf(playlist.description) }
        AlertDialog(
            onDismissRequest = { renameOpen = false },
            title = { Text(tr(R.string.shared_playlist_rename_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrismTextField(
                        value = name,
                        onValueChange = { if (it.length <= SharedPlaylistRpcArgs.MAX_PLAYLIST_NAME) name = it },
                        label = { Text(tr(R.string.shared_playlist_name_hint)) },
                        singleLine = true,
                    )
                    PrismTextField(
                        value = desc,
                        onValueChange = { if (it.length <= SharedPlaylistRpcArgs.MAX_PLAYLIST_DESCRIPTION) desc = it },
                        label = { Text(tr(R.string.shared_playlist_desc_label)) },
                        singleLine = false,
                    )
                }
            },
            confirmButton = {
                PrismButton(
                    onClick = {
                        renameOpen = false
                        vm.renamePlaylist(playlistId, name, desc)
                    },
                    enabled = name.trim().isNotEmpty() && !state.busy,
                ) { Text(tr(R.string.save)) }
            },
            dismissButton = {
                PrismTextButton(onClick = { renameOpen = false }) { Text(tr(R.string.cancel)) }
            },
        )
    }

    if (deleteOpen && playlist != null) {
        AlertDialog(
            onDismissRequest = { deleteOpen = false },
            title = { Text(tr(R.string.shared_playlist_delete_title)) },
            text = { Text(tr(R.string.shared_playlist_delete_body, playlist.name)) },
            confirmButton = {
                PrismButton(
                    onClick = {
                        deleteOpen = false
                        vm.deletePlaylist(playlistId, onDeleted = onBack)
                    },
                    enabled = !state.busy,
                ) { Text(tr(R.string.delete)) }
            },
            dismissButton = {
                PrismTextButton(onClick = { deleteOpen = false }) { Text(tr(R.string.cancel)) }
            },
        )
    }

    if (addingSong && searchSongs != null) {
        SharedAddTrackSheet(
            playlistTitle = playlist?.name ?: tr(R.string.shared_playlist),
            existingTrackIds = tracks.mapTo(HashSet()) { it.trackId },
            isOnline = isOnline,
            search = searchSongs,
            onAdd = { song, onResult -> vm.addSong(playlistId, song, onResult) },
            onDismiss = { addingSong = false },
        )
    }

    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val heroHeight = statusTop + 340.dp
    val heroPx = with(density) { heroHeight.toPx() }
    val heroScroll = { if (listState.firstVisibleItemIndex == 0) listState.firstVisibleItemScrollOffset.toFloat() else heroPx }
    val topBarAlpha = remember {
        derivedStateOf {
            val threshold = with(density) { 200.dp.toPx() }
            if (listState.firstVisibleItemIndex > 0) 1f
            else (listState.firstVisibleItemScrollOffset / threshold).coerceIn(0f, 1f)
        }
    }
    val palette = rememberArtPalette(firstArt)
    val frost = rememberFrost(firstArt)

    ArtworkAccent(palette) {
        Box(Modifier.fillMaxSize()) {
            FrostedBackdrop(frost, palette, heroHeight, heroScroll, parallax = 0.35f, bleed = true)

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 0.dp, bottom = bottomPadding + 24.dp),
            ) {
                if (playlist == null && !state.loadingPlaylists && !state.loadingSpace) {
                    item(key = "detail:unavailable") {
                        Column(
                            Modifier.fillMaxWidth().statusBarsPadding().padding(top = 80.dp, start = 20.dp, end = 20.dp).testTag("sharedDetailUnavailable"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            EmptyState(
                                PrismIcons.QueueMusic,
                                tr(R.string.shared_unavailable_title),
                                tr(R.string.shared_unavailable_body),
                            )
                            Spacer(Modifier.height(12.dp))
                            PrismOutlinedButton(onClick = onBack) { Text(tr(R.string.back)) }
                        }
                    }
                    return@LazyColumn
                }

                if (playlist != null) {
                    item(key = "detail:header") {
                        val coverShape = LocalUi.current.shape(16.dp)
                        Column(
                            Modifier.fillMaxWidth().statusBarsPadding().padding(top = 64.dp, start = 24.dp, end = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (firstArt != null) {
                                Artwork(firstArt, Modifier.size(248.dp).shadow(30.dp, coverShape), coverShape, size = 900)
                            } else {
                                Box(
                                    Modifier.size(248.dp).shadow(30.dp, coverShape)
                                        .background(PrismTokens.spectrumRing(), coverShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(PrismIcons.QueueMusic, null, Modifier.size(96.dp), tint = MaterialTheme.colorScheme.onPrimary)
                                }
                            }
                            Spacer(Modifier.height(20.dp))
                            Text(
                                playlist.name,
                                style = MaterialTheme.typography.headlineMedium,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(6.dp))
                            val meta = buildList {
                                state.space?.name?.let { add(tr(R.string.shared_library_subtitle, it)) }
                                when (playlist.importStatus) {
                                    SharedPlaylistImportStatus.IMPORTING -> add(tr(R.string.shared_importing_tracks))
                                    SharedPlaylistImportStatus.FAILED -> add(tr(R.string.shared_import_incomplete))
                                    SharedPlaylistImportStatus.READY -> if (tracksOrNull != null) add(songCount(tracks.size))
                                }
                            }.joinToString(" · ")
                            Text(
                                meta,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }

                    item(key = "detail:play-pills") {
                        PlayShufflePills(
                            enabled = songs.isNotEmpty() && isReady,
                            onPlay = { onPlaySongs(songs, 0, false, playlist.name) },
                            onShuffle = { onPlaySongs(songs, 0, true, playlist.name) },
                        )
                    }

                    if (playlist.description.isNotBlank()) {
                        item(key = "detail:description") {
                            Text(
                                playlist.description,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp, vertical = 4.dp)
                                    .testTag("sharedPlaylistDescription"),
                            )
                        }
                    }
                }

                if (!state.error.isNullOrBlank()) {
                    item(key = "detail:error") {
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    state.error!!,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f),
                                )
                                PrismTextButton(onClick = { vm.loadTracks(playlistId) }) { Text(tr(R.string.shared_retry)) }
                            }
                        }
                    }
                }

                if (playlist?.importStatus == SharedPlaylistImportStatus.IMPORTING) {
                    item(key = "detail:importing-banner") {
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag("sharedImportingBanner"),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Text(
                                tr(R.string.shared_importing_banner),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(14.dp),
                            )
                        }
                    }
                } else if (playlist?.importStatus == SharedPlaylistImportStatus.FAILED) {
                    item(key = "detail:failed-banner") {
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag("sharedFailedBanner"),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    tr(R.string.shared_failed_banner),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PrismButton(onClick = { vm.finalizePartialImport(playlistId) }, enabled = !state.busy) {
                                        Text(tr(R.string.shared_keep_imported_tracks))
                                    }
                                    PrismTextButton(onClick = { deleteOpen = true }, enabled = !state.busy) {
                                        Text(tr(R.string.delete), color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }

                if (playlist != null && tracks.isNotEmpty() && isReady) {
                    item(key = "detail:search-and-reorder") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SearchField(
                                query = query,
                                hint = tr(R.string.search_songs_hint),
                                onChange = { query = it },
                                modifier = Modifier.weight(1f),
                            )
                            if (tracks.size > 1) {
                                PrismChip(
                                    selected = rearranging,
                                    onClick = { rearranging = !rearranging },
                                    label = if (rearranging) tr(R.string.done) else tr(R.string.shared_reorder),
                                    icon = if (rearranging) PrismIcons.Check else PrismIcons.SwapVertical,
                                )
                            }
                        }
                    }
                }

                when {
                    state.loadingTracks && tracks.isEmpty() -> {
                        item(key = "detail:loading") {
                            Row(Modifier.fillMaxWidth().padding(32.dp).testTag("sharedDetailLoading"), horizontalArrangement = Arrangement.Center) {
                                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.5.dp)
                            }
                        }
                    }

                    state.error != null && tracks.isEmpty() -> {
                        item(key = "detail:error-empty") {
                            Column(
                                Modifier.fillMaxWidth().padding(20.dp).testTag("sharedDetailError"),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                EmptyState(
                                    PrismIcons.Song,
                                    tr(R.string.shared_no_tracks_title),
                                    state.error!!,
                                )
                                Spacer(Modifier.height(12.dp))
                                PrismOutlinedButton(onClick = { vm.loadTracks(playlistId) }) {
                                    Text(tr(R.string.shared_retry))
                                }
                            }
                        }
                    }

                    tracksOrNull != null && tracks.isEmpty() -> {
                        item(key = "detail:empty") {
                            Box(Modifier.testTag("sharedDetailEmpty")) {
                                EmptyState(
                                    PrismIcons.Song,
                                    tr(R.string.shared_no_tracks_title),
                                    if (isReady) tr(R.string.shared_no_tracks_ready) else tr(R.string.shared_no_tracks_importing),
                                )
                            }
                        }
                    }

                    tracks.isEmpty() -> Unit

                    rearranging -> {
                        item(key = "detail:reorder") {
                            ReorderList(
                                items = tracks,
                                keyOf = { it.id },
                                onReorder = { reordered -> vm.reorderTracks(playlistId, reordered) },
                            ) { track, _, _, rowModifier ->
                                val song = remember(track) { track.toPrismSong() }
                                Row(
                                    modifier = rowModifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        PrismIcons.DragHandle,
                                        contentDescription = tr(R.string.shared_reorder_track_cd, track.title),
                                        modifier = Modifier.dragHandle().padding(end = 12.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Artwork(song.thumbnail, Modifier.size(48.dp), RoundedCornerShape(8.dp), size = 120)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(song.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(song.artistText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }

                    visibleEntries.isEmpty() && query.isNotBlank() -> {
                        item(key = "detail:no-matches") {
                            EmptyState(PrismIcons.Search, tr(R.string.no_matches), tr(R.string.nothing_found))
                        }
                    }

                    else -> {
                        itemsIndexed(visibleEntries, key = { _, (t, _) -> t.id }) { _, (track, song) ->
                            val fullIndex = songs.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
                            val addedBy = track.addedBy?.let { memberNames[it] ?: formerMemberLabel }
                            val actions = if (isReady) {
                                listOf(
                                    SheetItem(PrismIcons.Delete, tr(R.string.shared_remove_from_playlist)) {
                                        vm.removeTrack(playlistId, track.id)
                                    },
                                )
                            } else emptyList()
                            SongRow(
                                song = song,
                                index = null,
                                trailingInfo = addedBy?.let { tr(R.string.shared_added_by, it) },
                                extraActions = actions,
                                onClick = {
                                    if (playlist != null) onPlaySongs(songs, fullIndex, false, playlist.name)
                                },
                            )
                        }
                    }
                }

                item(key = "detail:diagnostics") {
                    val diag = state.diagnostic ?: SharedPlaylistLoadDiagnostic(
                        requestedPlaylistId = playlistId,
                        hasSession = state.authState is EverwaveAuthState.SignedIn,
                        spaceLoaded = state.space != null,
                        spaceId = state.space?.id,
                        isSpaceMember = state.space?.let { sp ->
                            currentUserId != null && sp.members.any { it.userId == currentUserId }
                        },
                    )
                    SharedPlaylistDiagnosticsPanel(
                        diagnostic = diag,
                        vmLoadingTracks = state.loadingTracks,
                        vmError = state.error,
                        vmTrackCount = tracks.size,
                        uiTrackCount = if (rearranging) tracks.size else visibleEntries.size,
                    )
                }
            }

            // Floating Prism glass TopBar matching CollectionScreen
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().height(60.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundAction(PrismIcons.ArrowBack, tr(R.string.back), glass = true, onClick = onBack)
                Text(
                    playlist?.name ?: tr(R.string.shared_playlist),
                    Modifier.weight(1f).padding(horizontal = 12.dp).graphicsLayer { alpha = topBarAlpha.value },
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    RoundAction(PrismIcons.Refresh, tr(R.string.shared_refresh), glass = true) {
                        if (!state.loadingTracks && !state.busy) vm.loadTracks(playlistId)
                    }
                    if (isReady && searchSongs != null) {
                        RoundAction(PrismIcons.PlaylistAdd, tr(R.string.add_songs), glass = true) {
                            addingSong = true
                        }
                    }
                    if (playlist != null && (isReady || canManage)) {
                        Box {
                            RoundAction(PrismIcons.More, tr(R.string.more), glass = true) {
                                if (!state.busy) menuOpen = true
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                if (isReady) {
                                    DropdownMenuItem(
                                        text = { Text(tr(R.string.rename)) },
                                        onClick = {
                                            menuOpen = false
                                            renameOpen = true
                                        },
                                    )
                                }
                                if (canManage) {
                                    DropdownMenuItem(
                                        text = { Text(tr(R.string.delete), color = MaterialTheme.colorScheme.error) },
                                        onClick = {
                                            menuOpen = false
                                            deleteOpen = true
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SharedPlaylistDiagnosticsPanel(
    diagnostic: SharedPlaylistLoadDiagnostic,
    vmLoadingTracks: Boolean,
    vmError: String?,
    vmTrackCount: Int,
    uiTrackCount: Int,
) {
    var expanded by rememberSaveable(diagnostic.requestedPlaylistId) { mutableStateOf(false) }
    val context = LocalContext.current
    val report = remember(diagnostic, vmLoadingTracks, vmError, vmTrackCount, uiTrackCount) {
        diagnostic.formatReport(
            vmLoadingTracks = vmLoadingTracks,
            vmError = vmError,
            vmTrackCount = vmTrackCount,
            uiTrackCount = uiTrackCount,
        )
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 14.dp, vertical = 12.dp)
                    .testTag("everwaveDiagnosticsHeader"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    tr(R.string.everwave_diagnostics),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Icon(
                    if (expanded) PrismIcons.ChevronUp else PrismIcons.ChevronDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp)
                        .testTag("everwaveDiagnosticsBody"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        report,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    PrismOutlinedButton(
                        onClick = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(ClipData.newPlainText(tr(R.string.everwave_diagnostics), report))
                            Toast.makeText(context, tr(R.string.diagnostic_report_copied), Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.testTag("copyDiagnosticReport"),
                    ) {
                        Text(tr(R.string.copy_diagnostic_report))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SharedAddTrackSheet(
    playlistTitle: String,
    existingTrackIds: Set<String>,
    isOnline: () -> Boolean = { true },
    search: suspend (String) -> List<Song>,
    onAdd: (Song, (Boolean) -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        SharedAddTrackContent(
            existingTrackIds = existingTrackIds,
            isOnline = isOnline,
            search = search,
            onAdd = onAdd,
        )
    }
}

@Composable
internal fun SharedAddTrackContent(
    existingTrackIds: Set<String>,
    isOnline: () -> Boolean = { true },
    search: suspend (String) -> List<Song>,
    onAdd: (Song, (Boolean) -> Unit) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Song>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchedQuery by remember { mutableStateOf("") }
    var offline by remember { mutableStateOf(false) }
    var addedIds by remember(existingTrackIds) { mutableStateOf(existingTrackIds) }
    var addingIds by remember { mutableStateOf(setOf<String>()) }

    LaunchedEffect(query) {
        val clean = query.trim()
        if (clean.isEmpty()) {
            results = emptyList()
            searching = false
            searchedQuery = ""
            offline = false
            return@LaunchedEffect
        }
        delay(350)
        offline = !isOnline()
        if (offline) {
            results = emptyList()
            searchedQuery = clean
            return@LaunchedEffect
        }
        searching = true
        try {
            results = search(clean)
            searchedQuery = clean
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            results = emptyList()
            searchedQuery = clean
        } finally {
            searching = false
        }
    }

    fun add(song: Song) {
        if (song.id in addedIds || song.id in addingIds) return
        addingIds = addingIds + song.id
        onAdd(song) { success ->
            addingIds = addingIds - song.id
            if (success) addedIds = addedIds + song.id
        }
    }

    Column(Modifier.fillMaxHeight(0.85f).padding(bottom = 28.dp)) {
        Text(
            tr(R.string.add_songs),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
        Spacer(Modifier.height(8.dp))
        SearchField(
            query = query,
            hint = tr(R.string.search_songs_hint),
            onChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        if (searching) {
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) {
                CircularProgressIndicator(Modifier.size(24.dp))
            }
        } else if (query.isNotBlank() && results.isEmpty() && searchedQuery == query.trim()) {
            if (offline) EmptyState(PrismIcons.Search, tr(R.string.no_results), tr(R.string.you_re_offline_check_your_connection))
            else EmptyState(PrismIcons.Search, tr(R.string.no_matches), tr(R.string.nothing_found))
        }
        LazyColumn(Modifier.weight(1f, fill = false)) {
            items(results, key = { it.id }) { song ->
                val added = song.id in addedIds
                val adding = song.id in addingIds
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !added && !adding) { add(song) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Artwork(song.thumbnail, Modifier.size(48.dp), RoundedCornerShape(8.dp), size = 120)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                        Text(song.artistText, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(
                        onClick = { add(song) },
                        enabled = !added && !adding,
                        modifier = Modifier.testTag("sharedAddBtn:${song.id}"),
                    ) {
                        Icon(
                            if (added) PrismIcons.Check else PrismIcons.Add,
                            if (added) null else tr(R.string.add_songs),
                        )
                    }
                }
            }
        }
    }
}
