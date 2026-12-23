package com.prism.music.ui.screens.everwave

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.everwave.SharedPlaylistImportStatus
import com.prism.music.data.everwave.SharedPlaylistRpcArgs
import com.prism.music.data.model.Song
import com.prism.music.tr
import com.prism.music.ui.components.PrismButton
import com.prism.music.ui.components.PrismOutlinedButton
import com.prism.music.ui.components.PrismTextButton
import com.prism.music.ui.components.PrismTextField

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareWithEverwaveSheet(
    sourceTitle: String,
    sourceSongs: List<Song>,
    loadingMore: Boolean,
    vm: SharedPlaylistsViewModel,
    onOpenSharedPlaylist: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = {
        if (!vm.ui.value.busy) {
            vm.clearImportState()
            onDismiss()
        }
    }) {
        ShareWithEverwaveContent(
            sourceTitle = sourceTitle,
            sourceSongs = sourceSongs,
            loadingMore = loadingMore,
            vm = vm,
            onOpenSharedPlaylist = { id ->
                vm.clearImportState()
                onDismiss()
                onOpenSharedPlaylist(id)
            },
            onDismiss = {
                vm.clearImportState()
                onDismiss()
            },
        )
    }
}

@Composable
internal fun ShareWithEverwaveContent(
    sourceTitle: String,
    sourceSongs: List<Song>,
    loadingMore: Boolean,
    vm: SharedPlaylistsViewModel,
    onOpenSharedPlaylist: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val state by vm.ui.collectAsState()
    val scheme = MaterialTheme.colorScheme
    val snapshot = remember(sourceSongs) { preparePlaylistSnapshot(sourceSongs) }
    var playlistName by rememberSaveable(sourceTitle) {
        mutableStateOf(sourceTitle.trim().take(SharedPlaylistRpcArgs.MAX_PLAYLIST_NAME))
    }

    val progress = state.importProgress

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (progress == null && state.importingPlaylistName == null) {
            // Confirmation step
            Text(tr(R.string.share_with_everwave), style = MaterialTheme.typography.titleLarge)

            state.space?.let { space ->
                Text(
                    tr(R.string.share_with_everwave_snapshot_info, space.name),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            }

            if (loadingMore) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        tr(R.string.share_with_everwave_loading_more),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            } else {
                Text(
                    tr(
                        R.string.share_with_everwave_counts,
                        snapshot.totalSourceTracks,
                        snapshot.supportedCount,
                        snapshot.unsupportedCount + snapshot.duplicateCount,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("shareSnapshotCounts"),
                )
                if (snapshot.truncatedCount > 0) {
                    Text(
                        tr(R.string.share_with_everwave_cap_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.error,
                    )
                }
                if (snapshot.supportedCount == 0) {
                    Text(
                        tr(R.string.share_with_everwave_no_supported),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.error,
                    )
                }
            }

            PrismTextField(
                value = playlistName,
                onValueChange = { if (it.length <= SharedPlaylistRpcArgs.MAX_PLAYLIST_NAME) playlistName = it },
                label = { Text(tr(R.string.shared_playlist_name_hint)) },
                singleLine = true,
                enabled = !state.busy,
            )

            if (!state.error.isNullOrBlank()) {
                Text(state.error!!, style = MaterialTheme.typography.bodySmall, color = scheme.error)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                PrismTextButton(onClick = onDismiss, enabled = !state.busy) {
                    Text(tr(R.string.cancel))
                }
                PrismButton(
                    onClick = { vm.startSnapshotImport(playlistName, snapshot) },
                    enabled = !loadingMore &&
                        snapshot.supportedCount > 0 &&
                        playlistName.trim().isNotEmpty() &&
                        state.space != null &&
                        !state.busy,
                    modifier = Modifier.testTag("shareConfirmButton"),
                ) {
                    Text(tr(R.string.share_with_everwave))
                }
            }
        } else {
            // Active / Failed / Complete import progress step
            val displayName = state.importingPlaylistName ?: playlistName
            Text(
                tr(R.string.share_with_everwave_importing_title, displayName),
                style = MaterialTheme.typography.titleLarge,
            )

            val totalCandidates = progress?.totalCandidates ?: snapshot.supportedCount
            val importedNow = progress?.importedCount ?: 0
            val fraction = if (totalCandidates > 0) (importedNow.toFloat() / totalCandidates.toFloat()).coerceIn(0f, 1f) else 0f

            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().testTag("shareImportProgressBar"),
            )

            Text(
                tr(R.string.share_with_everwave_progress_counts, importedNow, totalCandidates),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("shareImportProgressCounts"),
            )

            val excluded = (snapshot.unsupportedCount + snapshot.duplicateCount) +
                (progress?.rejectedCount ?: 0) + (progress?.skippedCount ?: 0)
            if (excluded > 0) {
                Text(
                    tr(R.string.share_with_everwave_skipped_info, excluded),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }

            when {
                progress?.isComplete == true -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        PrismTextButton(onClick = onDismiss) { Text(tr(R.string.done)) }
                        PrismButton(
                            onClick = { onOpenSharedPlaylist(progress.playlistId) },
                            modifier = Modifier.testTag("shareOpenPlaylistButton"),
                        ) {
                            Text(tr(R.string.share_with_everwave_open_playlist))
                        }
                    }
                }

                progress?.status == SharedPlaylistImportStatus.FAILED || !state.error.isNullOrBlank() -> {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = scheme.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            progress?.lastError ?: state.error.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        if (progress != null) {
                            PrismTextButton(
                                onClick = { vm.deletePlaylist(progress.playlistId, onDeleted = onDismiss) },
                                enabled = !state.busy,
                            ) {
                                Text(tr(R.string.delete), color = scheme.error)
                            }
                            PrismOutlinedButton(
                                onClick = { vm.finalizePartialImport(progress.playlistId); onOpenSharedPlaylist(progress.playlistId) },
                                enabled = !state.busy,
                            ) {
                                Text(tr(R.string.shared_keep_imported_tracks))
                            }
                        }
                        PrismButton(
                            onClick = { vm.retryFailedImport() },
                            enabled = !state.busy && progress?.failedBatchIndex != null,
                            modifier = Modifier.testTag("shareRetryButton"),
                        ) {
                            Text(tr(R.string.shared_retry))
                        }
                    }
                }

                else -> {
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }
}
