package com.prism.music.ui.screens.everwave

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.prism.music.R
import com.prism.music.data.everwave.EverwaveAuthState
import com.prism.music.data.everwave.SharedPlaylist
import com.prism.music.data.everwave.SharedPlaylistImportStatus
import com.prism.music.data.everwave.SharedPlaylistRpcArgs
import com.prism.music.tr
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Routes
import com.prism.music.ui.components.EmptyState
import com.prism.music.ui.components.PrismButton
import com.prism.music.ui.components.PrismOutlinedButton
import com.prism.music.ui.components.PrismTextButton
import com.prism.music.ui.components.PrismTextField
import com.prism.music.ui.components.SubPage
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismIcons

@Composable
fun SharedPlaylistsScreen(bottomPadding: Dp) {
    val c = LocalContainer.current
    val nav = LocalNavigator.current
    val vm: SharedPlaylistsViewModel = viewModel(
        factory = SharedPlaylistsViewModel.factory(c.everwaveAuth, c.privateSpace, c.sharedPlaylists),
    )
    SharedPlaylistsContent(
        vm = vm,
        bottomPadding = bottomPadding,
        onOpenPlaylist = { id -> nav.go(Routes.sharedPlaylist(id)) },
        onOpenPrivateSpace = { nav.go(Routes.PRIVATE_SPACE) },
    )
}

@Composable
internal fun SharedPlaylistsContent(
    vm: SharedPlaylistsViewModel,
    bottomPadding: Dp,
    onOpenPlaylist: (String) -> Unit,
    onOpenPrivateSpace: () -> Unit,
) {
    val state by vm.ui.collectAsState()
    val currentUserId = (state.authState as? EverwaveAuthState.SignedIn)?.userId
    var createOpen by rememberSaveable { mutableStateOf(false) }
    var renameTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var renameTitle by rememberSaveable { mutableStateOf("") }
    var renameDesc by rememberSaveable { mutableStateOf("") }
    var deleteTargetId by rememberSaveable { mutableStateOf<String?>(null) }

    if (createOpen) {
        var name by rememberSaveable { mutableStateOf("") }
        var desc by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { createOpen = false },
            title = { Text(tr(R.string.new_shared_playlist)) },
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
                        label = { Text(tr(R.string.shared_playlist_desc_hint)) },
                        singleLine = false,
                    )
                }
            },
            confirmButton = {
                PrismButton(
                    onClick = {
                        createOpen = false
                        vm.createPlaylist(name, desc)
                    },
                    enabled = name.trim().isNotEmpty() && !state.busy,
                ) { Text(tr(R.string.shared_playlist_create)) }
            },
            dismissButton = {
                PrismTextButton(onClick = { createOpen = false }) { Text(tr(R.string.cancel)) }
            },
        )
    }

    renameTarget?.let { targetId ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text(tr(R.string.shared_playlist_rename_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrismTextField(
                        value = renameTitle,
                        onValueChange = { if (it.length <= SharedPlaylistRpcArgs.MAX_PLAYLIST_NAME) renameTitle = it },
                        label = { Text(tr(R.string.shared_playlist_name_hint)) },
                        singleLine = true,
                    )
                    PrismTextField(
                        value = renameDesc,
                        onValueChange = { if (it.length <= SharedPlaylistRpcArgs.MAX_PLAYLIST_DESCRIPTION) renameDesc = it },
                        label = { Text(tr(R.string.shared_playlist_desc_label)) },
                        singleLine = false,
                    )
                }
            },
            confirmButton = {
                PrismButton(
                    onClick = {
                        renameTarget = null
                        vm.renamePlaylist(targetId, renameTitle, renameDesc)
                    },
                    enabled = renameTitle.trim().isNotEmpty() && !state.busy,
                ) { Text(tr(R.string.save)) }
            },
            dismissButton = {
                PrismTextButton(onClick = { renameTarget = null }) { Text(tr(R.string.cancel)) }
            },
        )
    }

    deleteTargetId?.let { targetId ->
        val targetName = state.playlists.firstOrNull { it.id == targetId }?.name ?: tr(R.string.shared_playlist)
        AlertDialog(
            onDismissRequest = { deleteTargetId = null },
            title = { Text(tr(R.string.shared_playlist_delete_title)) },
            text = { Text(tr(R.string.shared_playlist_delete_body, targetName)) },
            confirmButton = {
                PrismButton(
                    onClick = {
                        deleteTargetId = null
                        vm.deletePlaylist(targetId)
                    },
                    enabled = !state.busy,
                ) { Text(tr(R.string.delete)) }
            },
            dismissButton = {
                PrismTextButton(onClick = { deleteTargetId = null }) { Text(tr(R.string.cancel)) }
            },
        )
    }

    val subtitle = state.space?.name
    SubPage(
        title = tr(R.string.shared_playlists),
        subtitle = subtitle,
        bottomPadding = bottomPadding,
        actions = {
            if (state.space != null) {
                IconButton(onClick = { vm.loadPlaylists() }, enabled = !state.loadingPlaylists && !state.busy) {
                    Icon(PrismIcons.Refresh, contentDescription = tr(R.string.shared_refresh))
                }
                IconButton(onClick = { createOpen = true }, enabled = !state.busy) {
                    Icon(PrismIcons.Add, contentDescription = tr(R.string.new_shared_playlist))
                }
            }
        },
    ) {
        if (!state.error.isNullOrBlank()) {
            item(key = "shared:error") {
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
                        PrismTextButton(onClick = { vm.refreshSpaceAndPlaylists() }) {
                            Text(tr(R.string.shared_retry))
                        }
                    }
                }
            }
        }

        if (!state.statusMessage.isNullOrBlank()) {
            item(key = "shared:status") {
                Text(
                    state.statusMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
        }

        when {
            state.authState is EverwaveAuthState.Loading || state.loadingSpace -> {
                item(key = "shared:loading") {
                    Row(
                        Modifier.fillMaxWidth().padding(32.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.5.dp)
                    }
                }
            }

            state.authState !is EverwaveAuthState.SignedIn || state.space == null -> {
                item(key = "shared:no-space") {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp).testTag("sharedNoSpace"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        EmptyState(
                            PrismIcons.Groups,
                            tr(R.string.shared_no_space_title),
                            tr(R.string.shared_no_space_body),
                        )
                        Spacer(Modifier.height(12.dp))
                        PrismButton(onClick = onOpenPrivateSpace) {
                            Text(tr(R.string.shared_open_private_space))
                        }
                    }
                }
            }

            state.loadingPlaylists && state.playlists.isEmpty() -> {
                item(key = "shared:loading-lists") {
                    Row(
                        Modifier.fillMaxWidth().padding(32.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.5.dp)
                    }
                }
            }

            state.playlists.isEmpty() -> {
                item(key = "shared:empty") {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp).testTag("sharedEmpty"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        EmptyState(
                            PrismIcons.QueueMusic,
                            tr(R.string.shared_empty_title),
                            tr(R.string.shared_empty_body, state.space!!.name),
                        )
                        Spacer(Modifier.height(12.dp))
                        PrismButton(onClick = { createOpen = true }, enabled = !state.busy) {
                            Text(tr(R.string.new_shared_playlist))
                        }
                    }
                }
            }

            else -> {
                items(state.playlists, key = { it.id }) { playlist ->
                    val canManage = canManageImportingPlaylist(playlist, currentUserId)
                    SharedPlaylistListRow(
                        playlist = playlist,
                        canManage = canManage,
                        busy = state.busy,
                        onClick = { onOpenPlaylist(playlist.id) },
                        onRename = {
                            renameTarget = playlist.id
                            renameTitle = playlist.name
                            renameDesc = playlist.description
                        },
                        onDelete = { deleteTargetId = playlist.id },
                        onKeepPartial = { vm.finalizePartialImport(playlist.id) },
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 20.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                    )
                }
            }
        }
    }
}

@Composable
private fun SharedPlaylistListRow(
    playlist: SharedPlaylist,
    canManage: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onKeepPartial: () -> Unit,
) {
    var menuOpen by rememberSaveable(playlist.id) { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val hasMenuActions = playlist.importStatus == SharedPlaylistImportStatus.READY ||
        playlist.importStatus == SharedPlaylistImportStatus.FAILED ||
        canManage

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp)
            .testTag("sharedPlaylist:${playlist.id}"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                PrismIcons.QueueMusic,
                contentDescription = null,
                tint = scheme.primary,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    playlist.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val statusLabel = when (playlist.importStatus) {
                    SharedPlaylistImportStatus.IMPORTING -> tr(R.string.shared_importing_tracks)
                    SharedPlaylistImportStatus.FAILED -> tr(R.string.shared_import_incomplete)
                    SharedPlaylistImportStatus.READY -> playlist.description.takeIf { it.isNotBlank() }
                }
                if (!statusLabel.isNullOrBlank()) {
                    Text(
                        statusLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (playlist.importStatus == SharedPlaylistImportStatus.FAILED) scheme.error else scheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (hasMenuActions) {
                IconButton(onClick = { menuOpen = true }, enabled = !busy) {
                    Icon(PrismIcons.MoreVertical, contentDescription = tr(R.string.shared_playlist_options))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (playlist.importStatus == SharedPlaylistImportStatus.READY) {
                        DropdownMenuItem(
                            text = { Text(tr(R.string.rename)) },
                            onClick = {
                                menuOpen = false
                                onRename()
                            },
                        )
                    }
                    if (playlist.importStatus == SharedPlaylistImportStatus.FAILED) {
                        DropdownMenuItem(
                            text = { Text(tr(R.string.shared_keep_imported_tracks)) },
                            onClick = {
                                menuOpen = false
                                onKeepPartial()
                            },
                        )
                    }
                    if (canManage) {
                        DropdownMenuItem(
                            text = { Text(tr(R.string.delete), color = scheme.error) },
                            onClick = {
                                menuOpen = false
                                onDelete()
                            },
                        )
                    }
                }
            }
        }
        if (playlist.importStatus == SharedPlaylistImportStatus.FAILED) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrismOutlinedButton(onClick = onKeepPartial, enabled = !busy) {
                    Text(tr(R.string.shared_keep_imported_tracks))
                }
                PrismTextButton(onClick = onDelete, enabled = !busy) {
                    Text(tr(R.string.delete), color = scheme.error)
                }
            }
        }
    }
}
