package com.prism.music.data.everwave

/**
 * Temporary read-only diagnostics for tracing shared-playlist track loading on User B's device.
 * Never stores tokens, credentials, user emails, or track titles/artists.
 */
data class SharedPlaylistLoadDiagnostic(
    val requestedPlaylistId: String,
    val hasSession: Boolean? = null,
    val spaceLoaded: Boolean = false,
    val spaceId: String? = null,
    val isSpaceMember: Boolean? = null,
    val requestStarted: Boolean = false,
    val requestCompleted: Boolean = false,
    val durationMs: Long? = null,
    val cancelled: Boolean = false,
    val errorDetail: String? = null,
    val rawRowCount: Int? = null,
    val mappedRowCount: Int? = null,
    val rejectedOrSkippedCount: Int? = null,
    val allRowsMatchPlaylistId: Boolean? = null,
) {
    fun formatReport(
        vmLoadingTracks: Boolean,
        vmError: String?,
        vmTrackCount: Int,
        uiTrackCount: Int,
    ): String = buildString {
        appendLine("Everwave Shared Playlist Diagnostics")
        appendLine()
        appendLine("[Session and space]")
        appendLine("authenticated_session: ${hasSession ?: "unknown"}")
        appendLine("private_space_loaded: $spaceLoaded")
        appendLine("private_space_id: ${spaceId ?: "none"}")
        appendLine("recognized_space_member: ${isSpaceMember ?: "unknown"}")
        appendLine()
        appendLine("[Playlist request]")
        appendLine("requested_playlist_id: $requestedPlaylistId")
        appendLine("request_started: $requestStarted")
        appendLine("request_completed: $requestCompleted")
        appendLine("duration_ms: ${durationMs ?: "n/a"}")
        appendLine("cancelled: $cancelled")
        appendLine("error_detail: ${errorDetail ?: "none"}")
        appendLine()
        appendLine("[Response and mapping]")
        appendLine("raw_rows_returned: ${rawRowCount ?: "n/a"}")
        appendLine("mapped_tracks: ${mappedRowCount ?: "n/a"}")
        appendLine("rejected_or_skipped_rows: ${rejectedOrSkippedCount ?: "n/a"}")
        appendLine("all_rows_match_playlist_id: ${allRowsMatchPlaylistId ?: "n/a"}")
        appendLine()
        appendLine("[ViewModel and UI]")
        appendLine("vm_loading_tracks: $vmLoadingTracks")
        appendLine("vm_error: ${sanitizeDiagnosticError(vmError) ?: "none"}")
        appendLine("vm_track_count: $vmTrackCount")
        appendLine("ui_displayed_track_count: $uiTrackCount")
    }.trimEnd()

    companion object {
        private val JWT_REGEX = Regex("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+")
        private val BEARER_REGEX = Regex("(?i)bearer\\s+[A-Za-z0-9._-]+")
        private val EMAIL_REGEX = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")

        fun sanitizeDiagnosticError(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            return raw
                .replace(JWT_REGEX, "[REDACTED_JWT]")
                .replace(BEARER_REGEX, "Bearer [REDACTED]")
                .replace(EMAIL_REGEX, "[REDACTED_EMAIL]")
                .take(240)
        }
    }
}
