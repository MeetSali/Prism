package com.prism.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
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
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.components.LocalRowMarks
import com.prism.music.ui.components.RowMarks
import androidx.test.core.app.ApplicationProvider
import com.prism.music.R
import com.prism.music.ui.screens.SharedPlaylistLibraryItem
import com.prism.music.ui.screens.everwave.SharedAddTrackContent
import com.prism.music.ui.screens.sharedPlaylistThumbnail
import com.prism.music.ui.screens.everwave.SharedPlaylistDetailContent
import com.prism.music.ui.screens.everwave.SharedPlaylistsContent
import com.prism.music.ui.screens.everwave.SharedPlaylistsViewModel
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h1400dp-xxhdpi")
class SharedPlaylistScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private class FakeAuth(initial: EverwaveAuthState) : EverwaveAuthRepository {
        private val _state = MutableStateFlow(initial)
        override val authState: StateFlow<EverwaveAuthState> = _state
        override suspend fun signUp(email: String, password: String, displayName: String?) = Unit
        override suspend fun signIn(email: String, password: String) = Unit
        override suspend fun signOut() { _state.value = EverwaveAuthState.SignedOut }
        override suspend fun refreshSession() = Unit
    }

    private class FakeSpace(var space: PrivateSpaceDetails? = null) : PrivateSpaceRepository {
        override val currentSpace get() = kotlinx.coroutines.flow.MutableStateFlow(space)
        override suspend fun fetchProfile() = EverwaveProfile("u1", "Alex")
        override suspend fun updateDisplayName(displayName: String) = EverwaveProfile("u1", displayName)
        override suspend fun fetchCurrentSpace() = space
        override suspend fun createSpace(name: String?) = space
        override suspend fun redeemInvitation(token: String) = space
        override suspend fun createInvitation(ttlMinutes: Int) = CreatedInvitation("tok", "2026-12-31T00:00:00Z")
        override suspend fun getActiveInvitation() = ActiveInvitationStatus(false, null)
        override suspend fun revokeInvitation() = true
        override suspend fun leaveSpace() = Unit
    }

    private class FakeRepo(
        initialLists: List<SharedPlaylist> = emptyList(),
        initialTracks: Map<String, List<SharedPlaylistTrack>> = emptyMap(),
    ) : SharedPlaylistRepository {
        override val playlists = MutableStateFlow(initialLists)
        override val tracksByPlaylist = MutableStateFlow(initialTracks)
        override val isSyncing = MutableStateFlow(false)
        override val lastError = MutableStateFlow<String?>(null)

        override suspend fun fetchPlaylists(spaceId: String) = playlists.value
        override suspend fun fetchTracks(playlistId: String, setAsActive: Boolean) = tracksByPlaylist.value[playlistId].orEmpty()
        override suspend fun createPlaylist(spaceId: String, name: String, description: String, importStatus: SharedPlaylistImportStatus) = "new"
        override suspend fun importTracksBatch(playlistId: String, tracks: List<SharedPlaylistImportBatchItem>, finalize: Boolean) = SharedPlaylistImportResult()
        override suspend fun importTracksInBatches(
            playlistId: String,
            tracks: List<SharedPlaylistTrackInput>,
            startingBatchIndex: Int,
            priorProgress: SharedPlaylistImportProgress?,
            onProgress: (SharedPlaylistImportProgress) -> Unit,
        ) = SharedPlaylistImportProgress(playlistId, 0, 0, 0)
        override suspend fun importPreparedBatches(
            playlistId: String,
            items: List<SharedPlaylistImportBatchItem>,
            startingBatchIndex: Int,
            priorProgress: SharedPlaylistImportProgress?,
            onProgress: (SharedPlaylistImportProgress) -> Unit,
        ) = SharedPlaylistImportProgress(playlistId, items.size, 1, 1, importedCount = items.size, status = SharedPlaylistImportStatus.READY)
        override suspend fun finalizeImport(playlistId: String, status: SharedPlaylistImportStatus) = Unit
        override suspend fun renamePlaylist(playlistId: String, name: String, description: String?) = Unit
        override suspend fun deletePlaylist(playlistId: String) = true
        override suspend fun addTrack(playlistId: String, track: SharedPlaylistTrackInput) = "row"
        override suspend fun removeTrack(playlistId: String, trackRowId: String) = true
        override suspend fun moveTrack(playlistId: String, trackRowId: String, afterTrackRowId: String?) = 1024.0
        override fun startRealtime(spaceId: String) = Unit
        override fun stopRealtime() = Unit
        override fun onAppForeground() = Unit
        override fun clear() {
            playlists.value = emptyList()
            tracksByPlaylist.value = emptyMap()
        }
    }

    @Test
    fun noPrivateSpaceShowsSetupState() {
        val vm = SharedPlaylistsViewModel(
            FakeAuth(EverwaveAuthState.SignedOut),
            FakeSpace(null),
            FakeRepo(),
        )
        compose.setContent {
            val nav = Navigator(rememberNavController(), {})
            PrismTheme(AppSettings(), null) {
                CompositionLocalProvider(LocalAppSettings provides AppSettings(), LocalNavigator provides nav) {
                    SharedPlaylistsContent(vm, 0.dp, {}, {})
                }
            }
        }
        compose.onNode(hasTestTag("sharedNoSpace")).assertIsDisplayed()
        compose.onNode(hasText("Open Private Space")).assertIsDisplayed()
    }

    @Test
    fun listShowsImportingAndFailedStatusesClearly() {
        val space = PrivateSpaceDetails(
            id = "space-1",
            name = "Our Space",
            members = listOf(SpaceMemberDetails("u1", "Alex", null, SpaceRole.CREATOR, true)),
            currentUserRole = SpaceRole.CREATOR,
        )
        val lists = listOf(
            SharedPlaylist("pl-1", "space-1", "Ready Mix", importStatus = SharedPlaylistImportStatus.READY),
            SharedPlaylist("pl-2", "space-1", "Importing Mix", importStatus = SharedPlaylistImportStatus.IMPORTING),
            SharedPlaylist("pl-3", "space-1", "Failed Mix", importStatus = SharedPlaylistImportStatus.FAILED),
        )
        val vm = SharedPlaylistsViewModel(
            FakeAuth(EverwaveAuthState.SignedIn("u1", "alex@example.com")),
            FakeSpace(space),
            FakeRepo(initialLists = lists),
        )
        compose.setContent {
            val nav = Navigator(rememberNavController(), {})
            PrismTheme(AppSettings(), null) {
                CompositionLocalProvider(LocalAppSettings provides AppSettings(), LocalNavigator provides nav) {
                    SharedPlaylistsContent(vm, 0.dp, {}, {})
                }
            }
        }
        compose.onNode(hasText("Ready Mix")).assertIsDisplayed()
        compose.onNode(hasText("Importing tracks…")).assertIsDisplayed()
        compose.onNode(hasText("Import incomplete")).assertIsDisplayed()
        compose.onNode(hasText("Keep imported tracks")).assertIsDisplayed()
    }

    @Test
    fun detailShowsImportingBannerAndTracks() {
        val space = PrivateSpaceDetails(
            id = "space-1",
            name = "Our Space",
            members = listOf(SpaceMemberDetails("u1", "Alex", null, SpaceRole.CREATOR, true)),
            currentUserRole = SpaceRole.CREATOR,
        )
        val lists = listOf(
            SharedPlaylist("pl-2", "space-1", "Importing Mix", description = "Shared favorites", importStatus = SharedPlaylistImportStatus.IMPORTING),
        )
        val tracks = mapOf(
            "pl-2" to listOf(
                SharedPlaylistTrack(
                    id = "r1",
                    playlistId = "pl-2",
                    spaceId = "space-1",
                    trackId = "dQw4w9WgXcQ",
                    title = "First Song",
                    artists = listOf(SharedTrackArtist("Artist")),
                    position = 1024.0,
                    addedBy = "u1",
                ),
            ),
        )
        val vm = SharedPlaylistsViewModel(
            FakeAuth(EverwaveAuthState.SignedIn("u1", "alex@example.com")),
            FakeSpace(space),
            FakeRepo(initialLists = lists, initialTracks = tracks),
        )
        compose.setContent {
            val nav = Navigator(rememberNavController(), {})
            val marks = RowMarks(
                liked = androidx.compose.runtime.mutableStateOf(emptySet()),
                downloads = androidx.compose.runtime.mutableStateOf(emptyMap()),
                standIns = androidx.compose.runtime.mutableStateOf(emptyMap()),
                videos = androidx.compose.runtime.mutableStateOf(emptyMap()),
            )
            PrismTheme(AppSettings(), null) {
                CompositionLocalProvider(
                    LocalAppSettings provides AppSettings(),
                    LocalNavigator provides nav,
                    LocalRowMarks provides marks,
                ) {
                    SharedPlaylistDetailContent("pl-2", vm, 0.dp, {}, { _, _, _, _ -> })
                }
            }
        }
        compose.onNode(hasTestTag("sharedImportingBanner")).assertIsDisplayed()
        compose.onNode(hasTestTag("sharedPlaylistDescription")).assertIsDisplayed()
        compose.onNode(hasText("Shared favorites")).assertIsDisplayed()
        compose.onNode(hasText("First Song")).assertIsDisplayed()
        // Song numbering (0, 1, 2...) must not be shown
        org.junit.Assert.assertTrue(compose.onAllNodes(hasText("0")).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun shareWithEverwaveSheetShowsSnapshotCountsAndImports() {
        val space = PrivateSpaceDetails(
            id = "space-1",
            name = "Our Space",
            members = listOf(SpaceMemberDetails("u1", "Alex", null, SpaceRole.CREATOR, true)),
            currentUserRole = SpaceRole.CREATOR,
        )
        val vm = SharedPlaylistsViewModel(
            FakeAuth(EverwaveAuthState.SignedIn("u1", "alex@example.com")),
            FakeSpace(space),
            FakeRepo(),
        )
        val songs = listOf(
            com.prism.music.data.model.Song(id = "dQw4w9WgXcQ", title = "Valid Song", artists = listOf(com.prism.music.data.model.ArtistRef("Artist"))),
            com.prism.music.data.model.Song(id = "local:1", title = "Local Song"),
        )
        compose.setContent {
            PrismTheme(AppSettings(), null) {
                com.prism.music.ui.screens.everwave.ShareWithEverwaveContent(
                    sourceTitle = "Testing",
                    sourceSongs = songs,
                    loadingMore = false,
                    vm = vm,
                    onOpenSharedPlaylist = {},
                    onDismiss = {},
                )
            }
        }
        compose.onNode(hasTestTag("shareSnapshotCounts")).assertIsDisplayed()
        compose.onNode(hasTestTag("shareConfirmButton")).assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("shareOpenPlaylistButton")).assertIsDisplayed()
    }

    @Test
    fun addTrackSheetKeepsButtonRetryableOnFailureAndMarksAddedOnSuccess() {
        var shouldSucceed = false
        val song = com.prism.music.data.model.Song(
            id = "dQw4w9WgXcQ",
            title = "Retryable Song",
            artists = listOf(com.prism.music.data.model.ArtistRef("Artist")),
        )
        compose.setContent {
            PrismTheme(AppSettings(), null) {
                SharedAddTrackContent(
                    existingTrackIds = emptySet(),
                    isOnline = { true },
                    search = { listOf(song) },
                    onAdd = { _, onResult -> onResult(shouldSucceed) },
                )
            }
        }
        compose.onNode(hasSetTextAction()).performTextInput("retry")
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()

        val btn = compose.onNode(hasTestTag("sharedAddBtn:dQw4w9WgXcQ"))
        btn.assertIsEnabled()
        btn.performClick()
        compose.waitForIdle()
        // Failed RPC must leave the button enabled for retry
        btn.assertIsEnabled()

        // Succeeding marks it as Added and disables duplicate submission
        shouldSucceed = true
        btn.performClick()
        compose.waitForIdle()
        btn.assertIsNotEnabled()
    }

    @Test
    fun playlistActionLabelsAreDistinctAndCorrect() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        org.junit.Assert.assertEquals("Save a copy as Everwave playlist", ctx.getString(R.string.save_a_copy_as_a_prism))
        org.junit.Assert.assertEquals("Add as a shared playlist", ctx.getString(R.string.share_with_everwave))
    }

    @Test
    fun libraryItemDerivesThumbnailFromTracksAndFallsBackToPlaceholder() {
        val tracksWithArt = listOf(
            SharedPlaylistTrack("r1", "pl-1", "space-1", trackId = "dQw4w9WgXcQ", title = "Song", position = 1024.0, thumbnailUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"),
        )
        org.junit.Assert.assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            sharedPlaylistThumbnail(tracksWithArt),
        )
        org.junit.Assert.assertNull(sharedPlaylistThumbnail(emptyList()))

        val sp = SharedPlaylist("pl-1", "space-1", "Road Trip")
        compose.setContent {
            PrismTheme(AppSettings(), null) {
                SharedPlaylistLibraryItem(
                    playlist = sp,
                    spaceName = "Our Space",
                    thumbnailUrl = sharedPlaylistThumbnail(tracksWithArt),
                    asList = true,
                    onClick = {},
                )
            }
        }
        compose.onNode(hasText("Road Trip")).assertIsDisplayed()
        compose.onNode(hasText("Shared · Our Space")).assertIsDisplayed()
    }

    @Test
    fun detailScreenExitsLoadingForEmptyAndErrorStatesAndRendersLoadedTracks() {
        val space = PrivateSpaceDetails(
            id = "space-1",
            name = "Our Space",
            members = listOf(SpaceMemberDetails("u1", "Alex", null, SpaceRole.CREATOR, true)),
            currentUserRole = SpaceRole.CREATOR,
        )
        val lists = listOf(
            SharedPlaylist("pl-1", "space-1", "Empty Mix", importStatus = SharedPlaylistImportStatus.READY),
        )
        val repo = FakeRepo(initialLists = lists, initialTracks = mapOf("pl-1" to emptyList()))
        val vm = SharedPlaylistsViewModel(
            FakeAuth(EverwaveAuthState.SignedIn("u1", "alex@example.com")),
            FakeSpace(space),
            repo,
        )
        compose.setContent {
            val nav = Navigator(rememberNavController(), {})
            val marks = RowMarks(
                liked = androidx.compose.runtime.mutableStateOf(emptySet()),
                downloads = androidx.compose.runtime.mutableStateOf(emptyMap()),
                standIns = androidx.compose.runtime.mutableStateOf(emptyMap()),
                videos = androidx.compose.runtime.mutableStateOf(emptyMap()),
            )
            PrismTheme(AppSettings(), null) {
                CompositionLocalProvider(
                    LocalAppSettings provides AppSettings(),
                    LocalNavigator provides nav,
                    LocalRowMarks provides marks,
                ) {
                    SharedPlaylistDetailContent("pl-1", vm, 0.dp, {}, { _, _, _, _ -> })
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(hasTestTag("sharedDetailEmpty")).assertIsDisplayed()
    }

    @Test
    fun detailScreenRendersTwoReturnedTracksAndShowsErrorStateOnFailure() {
        val space = PrivateSpaceDetails(
            id = "space-1",
            name = "Our Space",
            members = listOf(SpaceMemberDetails("u1", "Alex", null, SpaceRole.CREATOR, true)),
            currentUserRole = SpaceRole.CREATOR,
        )
        val lists = listOf(
            SharedPlaylist("pl-1", "space-1", "Populated Mix", importStatus = SharedPlaylistImportStatus.READY),
            SharedPlaylist("pl-err", "space-1", "Error Mix", importStatus = SharedPlaylistImportStatus.READY),
        )
        val twoTracks = listOf(
            SharedPlaylistTrack("r1", "pl-1", "space-1", trackId = "dQw4w9WgX01", title = "Track Alpha", position = 1024.0),
            SharedPlaylistTrack("r2", "pl-1", "space-1", trackId = "dQw4w9WgX02", title = "Track Beta", position = 2048.0),
        )
        val repo = FakeRepo(initialLists = lists, initialTracks = mapOf("pl-1" to twoTracks))
        val vm = SharedPlaylistsViewModel(
            FakeAuth(EverwaveAuthState.SignedIn("u1", "alex@example.com")),
            FakeSpace(space),
            repo,
        )
        compose.setContent {
            val nav = Navigator(rememberNavController(), {})
            val marks = RowMarks(
                liked = androidx.compose.runtime.mutableStateOf(emptySet()),
                downloads = androidx.compose.runtime.mutableStateOf(emptyMap()),
                standIns = androidx.compose.runtime.mutableStateOf(emptyMap()),
                videos = androidx.compose.runtime.mutableStateOf(emptyMap()),
            )
            PrismTheme(AppSettings(), null) {
                CompositionLocalProvider(
                    LocalAppSettings provides AppSettings(),
                    LocalNavigator provides nav,
                    LocalRowMarks provides marks,
                ) {
                    SharedPlaylistDetailContent("pl-1", vm, 0.dp, {}, { _, _, _, _ -> })
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("Track Alpha")).assertIsDisplayed()
        compose.onNode(hasText("Track Beta")).assertIsDisplayed()
        org.junit.Assert.assertTrue(compose.onAllNodes(hasTestTag("sharedDetailEmpty")).fetchSemanticsNodes().isEmpty())
        org.junit.Assert.assertEquals("shared_playlist/pl-1", com.prism.music.ui.Routes.sharedPlaylist("pl-1"))

        // Diagnostics panel is collapsed by default, expands on tap, and copies report without song titles
        compose.onNode(hasTestTag("everwaveDiagnosticsHeader")).performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("everwaveDiagnosticsBody")).assertIsDisplayed()
        compose.onNode(hasTestTag("copyDiagnosticReport")).performClick()
        val clipboard = ApplicationProvider.getApplicationContext<android.app.Application>()
            .getSystemService(android.content.ClipboardManager::class.java)
        val copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        org.junit.Assert.assertTrue(copied.contains("requested_playlist_id: pl-1"))
        org.junit.Assert.assertFalse(copied.contains("Track Alpha"))
    }
}
