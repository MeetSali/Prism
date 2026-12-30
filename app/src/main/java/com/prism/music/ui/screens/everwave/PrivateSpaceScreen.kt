package com.prism.music.ui.screens.everwave

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.prism.music.R
import com.prism.music.data.everwave.BackgroundReliabilityHelper
import com.prism.music.data.everwave.BackgroundSetupStatus
import com.prism.music.data.everwave.EverwaveAuthState
import com.prism.music.data.everwave.EverwaveErrors
import com.prism.music.data.everwave.SpacePresenceSanitizer
import com.prism.music.data.everwave.SpacePresenceUiState
import com.prism.music.data.everwave.SpaceRole
import com.prism.music.data.prefs.AppSettings
import com.prism.music.playback.PlaybackStatus
import com.prism.music.tr
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Routes
import com.prism.music.ui.components.Artwork
import com.prism.music.ui.components.PrismButton
import com.prism.music.ui.components.PrismChip
import com.prism.music.ui.components.PrismOutlinedButton
import com.prism.music.ui.components.PrismTextButton
import com.prism.music.ui.components.PrismTextField
import com.prism.music.ui.screens.settings.LinkRow
import com.prism.music.ui.screens.settings.SettingsPageScaffold
import com.prism.music.ui.screens.settings.SwitchRow
import com.prism.music.ui.theme.LocalContainer

@Composable
fun PrivateSpaceScreen(
    bottomPadding: Dp,
    showBack: Boolean = true,
    onboarding: Boolean = false,
    initialCreateMode: Boolean = false,
    onContinueOnboarding: (() -> Unit)? = null,
) {
    val c = LocalContainer.current
    val vm: PrivateSpaceViewModel = viewModel(
        factory = PrivateSpaceViewModel.factory(c.everwaveAuth, c.privateSpace),
    )
    val presenceState by c.spacePresence.state.collectAsState()
    val settings by c.settings.flow.collectAsState(initial = AppSettings())
    PrivateSpaceContent(
        vm = vm,
        bottomPadding = bottomPadding,
        showBack = showBack,
        onboarding = onboarding,
        initialCreateMode = initialCreateMode,
        onContinueOnboarding = onContinueOnboarding,
        presenceState = presenceState,
        onlinePresenceEnabled = settings.everwaveOnlinePresence,
        listeningActivityEnabled = settings.everwaveListeningActivity,
        onToggleOnlinePresence = { c.settings.setEverwaveOnlinePresence(it) },
        onToggleListeningActivity = { c.settings.setEverwaveListeningActivity(it) },
        bgSetupStatus = settings.everwaveBgSetupStatus,
        bgSetupDeviceKey = settings.everwaveBgSetupDeviceKey,
        onUpdateBgSetup = { status, deviceKey -> c.settings.setEverwaveBackgroundSetup(status, deviceKey) },
    )
}

@Composable
internal fun PrivateSpaceContent(
    vm: PrivateSpaceViewModel,
    bottomPadding: Dp,
    showBack: Boolean = true,
    onboarding: Boolean = false,
    initialCreateMode: Boolean = false,
    onContinueOnboarding: (() -> Unit)? = null,
    presenceState: SpacePresenceUiState = SpacePresenceUiState(),
    onlinePresenceEnabled: Boolean = true,
    listeningActivityEnabled: Boolean = true,
    onToggleOnlinePresence: ((Boolean) -> Unit)? = null,
    onToggleListeningActivity: ((Boolean) -> Unit)? = null,
    bgSetupStatus: BackgroundSetupStatus = BackgroundSetupStatus.NOT_STARTED,
    bgSetupDeviceKey: String = "",
    onUpdateBgSetup: ((BackgroundSetupStatus, String) -> Unit)? = null,
) {
    val state by vm.ui.collectAsState()
    val context = LocalContext.current

    var leaveDialogOpen by rememberSaveable { mutableStateOf(false) }
    var showBgGuide by rememberSaveable { mutableStateOf(false) }
    var bgGuideIntro by rememberSaveable { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(state.backgroundSetupPromptPending, bgSetupStatus) {
        if (state.backgroundSetupPromptPending) {
            vm.consumeBackgroundSetupPrompt()
            if (!onboarding && bgSetupStatus == BackgroundSetupStatus.NOT_STARTED) {
                bgGuideIntro = true
                showBgGuide = true
            }
        }
    }

    if (showBgGuide) {
        BackgroundReliabilityScreen(
            bottomPadding = bottomPadding,
            status = bgSetupStatus,
            savedDeviceKey = bgSetupDeviceKey,
            startInIntro = bgGuideIntro,
            onUpdateStatus = { newStatus, key -> onUpdateBgSetup?.invoke(newStatus, key) },
            onClose = { showBgGuide = false },
        )
        return
    }

    if (leaveDialogOpen) {
        val isCreator = state.space?.isCreator == true
        val hasPartner = (state.space?.members?.size ?: 0) > 1
        AlertDialog(
            onDismissRequest = { leaveDialogOpen = false },
            title = { Text(tr(R.string.everwave_ps_leave_title)) },
            text = {
                Text(
                    when {
                        isCreator && hasPartner -> tr(R.string.everwave_ps_leave_creator_body)
                        !hasPartner -> tr(R.string.everwave_ps_leave_only_member_body)
                        else -> tr(R.string.everwave_ps_leave_member_body)
                    },
                )
            },
            confirmButton = {
                PrismButton(
                    onClick = {
                        leaveDialogOpen = false
                        vm.leaveSpace()
                    },
                    enabled = !state.busy,
                ) { Text(tr(R.string.everwave_ps_leave_confirm)) }
            },
            dismissButton = {
                PrismTextButton(onClick = { leaveDialogOpen = false }) { Text(tr(R.string.everwave_ps_cancel)) }
            },
        )
    }

    SettingsPageScaffold(
        title = tr(R.string.everwave_ps_title),
        bottomPadding = bottomPadding,
        showBack = showBack,
    ) {
        if (state.error != null) {
            item("error") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(
                        state.error.orEmpty(),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        if (state.statusMessage != null) {
            item("status") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(
                        state.statusMessage.orEmpty(),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        when (val auth = state.authState) {
            is EverwaveAuthState.Loading -> {
                item("loading") {
                    Row(
                        Modifier.fillMaxWidth().padding(24.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(tr(R.string.everwave_ps_checking_session), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            is EverwaveAuthState.SignedOut,
            is EverwaveAuthState.AwaitingEmailConfirmation,
            -> {
                group(tr(R.string.everwave_ps_account_group)) {
                    AuthCard(
                        awaitingEmail = (auth as? EverwaveAuthState.AwaitingEmailConfirmation)?.email,
                        initialCreateMode = initialCreateMode,
                        busy = state.busy,
                        onSignIn = vm::signIn,
                        onSignUp = vm::signUp,
                        onSkipOnboarding = if (onboarding) onContinueOnboarding else null,
                    )
                }
            }

            is EverwaveAuthState.SignedIn -> {
                group(tr(R.string.everwave_ps_account_group)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp).testTag("everwave:account"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            auth.email ?: tr(R.string.everwave_ps_signed_in),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            tr(R.string.everwave_ps_account_independent),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ProfileEditor(
                            currentName = state.profile?.displayName.orEmpty(),
                            busy = state.busy,
                            onSave = vm::updateDisplayName,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PrismOutlinedButton(onClick = vm::refreshSignedInData, enabled = !state.busy) {
                                Text(tr(R.string.everwave_ps_refresh))
                            }
                            PrismTextButton(onClick = vm::signOut, enabled = !state.busy) {
                                Text(tr(R.string.everwave_ps_sign_out))
                            }
                        }
                        if (onboarding && onContinueOnboarding != null) {
                            PrismButton(
                                onClick = onContinueOnboarding,
                                enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(tr(R.string.everwave_ps_continue))
                            }
                        }
                    }
                }

                if (state.loadingSpace) {
                    item("loading_space") {
                        Row(
                            Modifier.fillMaxWidth().padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(tr(R.string.everwave_ps_loading_space), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                } else {
                    val space = state.space
                    if (space == null) {
                        group(tr(R.string.everwave_ps_create_or_join_group)) {
                            NoSpaceCard(
                                busy = state.busy,
                                onCreate = vm::createSpace,
                                onJoin = vm::redeemInvitation,
                            )
                        }
                    } else {
                        group(tr(R.string.everwave_ps_space_group)) {
                            Column(Modifier.fillMaxWidth().padding(16.dp).testTag("everwave:space"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(space.name, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    tr(
                                        R.string.everwave_ps_role_summary,
                                        tr(if (space.isCreator) R.string.everwave_ps_role_creator else R.string.everwave_ps_role_member),
                                        space.members.size,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                space.members.forEach { member ->
                                    val roleLabel = tr(if (member.role == SpaceRole.CREATOR) R.string.everwave_ps_role_creator else R.string.everwave_ps_role_member)
                                    Text(
                                        tr(
                                            if (member.isCurrentUser) R.string.everwave_ps_member_row_you else R.string.everwave_ps_member_row,
                                            member.displayName,
                                            roleLabel,
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                                if (!onboarding) {
                                    val nav = LocalNavigator.current
                                    PrismButton(
                                        onClick = { nav.go(Routes.SHARED_PLAYLISTS) },
                                        enabled = !state.busy,
                                    ) {
                                        Text(tr(R.string.shared_playlists))
                                    }
                                }
                                PrismOutlinedButton(
                                    onClick = { leaveDialogOpen = true },
                                    enabled = !state.busy,
                                ) {
                                    Text(tr(R.string.everwave_ps_leave_button))
                                }
                            }
                        }

                        if (!onboarding) {
                            val partnerMember = space.members.firstOrNull { !it.isCurrentUser }
                            group(tr(R.string.everwave_partner_activity_group)) {
                                PartnerPresenceCard(
                                    partnerName = partnerMember?.displayName,
                                    partnerId = partnerMember?.userId,
                                    presenceState = presenceState,
                                )
                            }

                            group(tr(R.string.everwave_presence_settings_group)) {
                                SwitchRow(
                                    title = tr(R.string.everwave_online_presence_title),
                                    checked = onlinePresenceEnabled,
                                    info = tr(R.string.everwave_online_presence_info),
                                ) { enabled ->
                                    onToggleOnlinePresence?.invoke(enabled)
                                }
                                SwitchRow(
                                    title = tr(R.string.everwave_listening_activity_title),
                                    checked = listeningActivityEnabled,
                                    value = if (!onlinePresenceEnabled && listeningActivityEnabled) {
                                        tr(R.string.everwave_listening_paused_offline)
                                    } else {
                                        null
                                    },
                                    info = tr(R.string.everwave_listening_activity_info),
                                ) { enabled ->
                                    onToggleListeningActivity?.invoke(enabled)
                                }
                                val currentDeviceKey = remember { BackgroundReliabilityHelper.detectDevice().deviceKey }
                                val bgStatusSummary = when {
                                    bgSetupDeviceKey.isNotEmpty() && bgSetupDeviceKey != currentDeviceKey &&
                                        bgSetupStatus == BackgroundSetupStatus.COMPLETED ->
                                        tr(R.string.everwave_bg_reliability_status_review)
                                    bgSetupStatus == BackgroundSetupStatus.COMPLETED ->
                                        tr(R.string.everwave_bg_reliability_status_completed)
                                    bgSetupStatus == BackgroundSetupStatus.SKIPPED ->
                                        tr(R.string.everwave_bg_reliability_status_skipped)
                                    bgSetupStatus == BackgroundSetupStatus.IN_PROGRESS ->
                                        tr(R.string.everwave_bg_reliability_status_in_progress)
                                    else -> tr(R.string.everwave_bg_reliability_status_not_started)
                                }
                                LinkRow(
                                    title = tr(R.string.everwave_bg_reliability_title),
                                    value = bgStatusSummary,
                                    info = tr(R.string.everwave_bg_reliability_info),
                                ) {
                                    bgGuideIntro = bgSetupStatus == BackgroundSetupStatus.NOT_STARTED
                                    showBgGuide = true
                                }
                            }
                        }

                        if (space.isCreator) {
                            group(tr(R.string.everwave_ps_invitations_group)) {
                                CreatorInvitationCard(
                                    memberCount = space.members.size,
                                    active = state.activeInvitation,
                                    generated = state.generatedInvitation,
                                    busy = state.busy,
                                    onCreate = vm::createInvitation,
                                    onRevoke = vm::revokeInvitation,
                                    onCopyToken = { token ->
                                        val cleanToken = token.trim()
                                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                                        clipboard?.setPrimaryClip(ClipData.newPlainText(tr(R.string.everwave_ps_invitation_clip_label), cleanToken))
                                        Toast.makeText(context, tr(R.string.everwave_ps_invitation_copied), Toast.LENGTH_SHORT).show()
                                    },
                                    onShareToken = { token ->
                                        val send = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(
                                                Intent.EXTRA_TEXT,
                                                tr(R.string.everwave_ps_share_token_message, token.trim()),
                                            )
                                        }
                                        context.startActivity(Intent.createChooser(send, tr(R.string.everwave_ps_share_chooser_title)))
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

@Composable
private fun AuthCard(
    awaitingEmail: String?,
    initialCreateMode: Boolean,
    busy: Boolean,
    onSignIn: (String, String) -> Unit,
    onSignUp: (String, String, String) -> Unit,
    onSkipOnboarding: (() -> Unit)? = null,
) {
    var createMode by rememberSaveable(initialCreateMode) { mutableStateOf(initialCreateMode) }
    var email by rememberSaveable { mutableStateOf(awaitingEmail.orEmpty()) }
    var password by rememberSaveable { mutableStateOf("") }
    var displayName by rememberSaveable { mutableStateOf("") }

    Column(Modifier.fillMaxWidth().padding(16.dp).testTag("everwave:auth"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            tr(if (createMode) R.string.everwave_ps_create_account_title else R.string.everwave_ps_sign_in_title),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            tr(R.string.everwave_ps_auth_optional_info),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (awaitingEmail != null) {
            Text(
                tr(R.string.everwave_ps_confirmation_sent, awaitingEmail),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        PrismTextField(
            value = email,
            onValueChange = { email = it },
            label = { Text(tr(R.string.everwave_ps_email_label)) },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )
        PrismTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text(tr(R.string.everwave_ps_password_label)) },
            singleLine = true,
            enabled = !busy,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        if (createMode) {
            PrismTextField(
                value = displayName,
                onValueChange = { if (it.length <= EverwaveErrors.MAX_DISPLAY_NAME) displayName = it },
                label = { Text(tr(R.string.everwave_ps_display_name_optional, EverwaveErrors.MAX_DISPLAY_NAME)) },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrismButton(
                onClick = { if (createMode) onSignUp(email, password, displayName) else onSignIn(email, password) },
                enabled = !busy,
            ) {
                Text(tr(if (createMode) R.string.everwave_ps_create_account_button else R.string.everwave_ps_sign_in_button))
            }
            PrismTextButton(
                onClick = { createMode = !createMode },
                enabled = !busy,
            ) {
                Text(tr(if (createMode) R.string.everwave_ps_already_have_account else R.string.everwave_ps_create_account_button))
            }
        }
        if (onSkipOnboarding != null) {
            PrismTextButton(
                onClick = onSkipOnboarding,
                enabled = !busy,
            ) {
                Text(tr(R.string.everwave_bg_skip))
            }
        }
    }
}

@Composable
private fun ProfileEditor(
    currentName: String,
    busy: Boolean,
    onSave: (String) -> Unit,
) {
    var draft by remember(currentName) { mutableStateOf(currentName) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PrismTextField(
            value = draft,
            onValueChange = { if (it.length <= EverwaveErrors.MAX_DISPLAY_NAME) draft = it },
            label = { Text(tr(R.string.everwave_ps_display_name_max, EverwaveErrors.MAX_DISPLAY_NAME)) },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )
        PrismOutlinedButton(
            onClick = { onSave(draft) },
            enabled = !busy && draft.trim().isNotEmpty() && draft.trim() != currentName,
        ) {
            Text(tr(R.string.everwave_ps_save_display_name))
        }
    }
}

@Composable
private fun NoSpaceCard(
    busy: Boolean,
    onCreate: (String) -> Unit,
    onJoin: (String) -> Unit,
) {
    var spaceName by rememberSaveable { mutableStateOf("") }
    var inviteToken by rememberSaveable { mutableStateOf("") }

    Column(Modifier.fillMaxWidth().padding(16.dp).testTag("everwave:no_space"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            tr(R.string.everwave_ps_no_space_info),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PrismTextField(
            value = spaceName,
            onValueChange = { if (it.length <= EverwaveErrors.MAX_SPACE_NAME) spaceName = it },
            label = { Text(tr(R.string.everwave_ps_space_name_label)) },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )
        PrismButton(
            onClick = { onCreate(spaceName) },
            enabled = !busy,
        ) {
            Text(tr(R.string.everwave_ps_create_space_button))
        }
        Spacer(Modifier.height(4.dp))
        PrismTextField(
            value = inviteToken,
            onValueChange = { inviteToken = it },
            label = { Text(tr(R.string.everwave_ps_invitation_token_label)) },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )
        PrismOutlinedButton(
            onClick = { onJoin(inviteToken) },
            enabled = !busy && inviteToken.isNotBlank(),
        ) {
            Text(tr(R.string.everwave_ps_join_space_button))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CreatorInvitationCard(
    memberCount: Int,
    active: com.prism.music.data.everwave.ActiveInvitationStatus,
    generated: com.prism.music.data.everwave.CreatedInvitation?,
    busy: Boolean,
    onCreate: (Int) -> Unit,
    onRevoke: () -> Unit,
    onCopyToken: (String) -> Unit,
    onShareToken: (String) -> Unit,
) {
    var ttl by rememberSaveable { mutableIntStateOf(15) }
    val ttlOptions = listOf(5, 15, 30, 60)

    Column(Modifier.fillMaxWidth().padding(16.dp).testTag("everwave:invitations"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (memberCount >= 2) {
            Text(
                tr(R.string.everwave_ps_space_full),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }

        Text(tr(R.string.everwave_ps_invitation_expiry), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ttlOptions.forEach { mins ->
                PrismChip(
                    selected = ttl == mins,
                    onClick = { ttl = mins },
                    label = tr(R.string.everwave_ps_expiry_minutes, mins),
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrismButton(
                onClick = { onCreate(ttl) },
                enabled = !busy,
            ) {
                Text(tr(if (active.hasActive) R.string.everwave_ps_replace_invitation else R.string.everwave_ps_generate_invitation))
            }
            if (active.hasActive) {
                PrismOutlinedButton(
                    onClick = onRevoke,
                    enabled = !busy,
                ) {
                    Text(tr(R.string.everwave_ps_revoke))
                }
            }
        }

        if (active.hasActive && active.expiresAt != null) {
            Text(
                tr(R.string.everwave_ps_active_invitation_expires, active.expiresAt),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (generated != null) {
            Text(
                tr(R.string.everwave_ps_token_shown_once),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                generated.token,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrismButton(
                    onClick = { onCopyToken(generated.token) },
                    enabled = !busy,
                ) {
                    Text(tr(R.string.everwave_ps_copy_invitation_code))
                }
                PrismOutlinedButton(
                    onClick = { onShareToken(generated.token) },
                    enabled = !busy,
                ) {
                    Text(tr(R.string.everwave_ps_share_invitation_token))
                }
            }
        }
    }
}

@Composable
private fun PartnerPresenceCard(
    partnerName: String?,
    partnerId: String?,
    presenceState: SpacePresenceUiState,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(16.dp)
            .testTag("everwave:partner_presence"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (partnerName == null || partnerId == null) {
            Text(
                tr(R.string.everwave_partner_waiting),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }

        val partnerPresence = presenceState.partner?.takeIf { it.userId == partnerId }
        val isOnline = partnerPresence?.isOnline == true
        val statusLabel = if (isOnline) tr(R.string.everwave_partner_online) else tr(R.string.everwave_partner_offline)

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(partnerName, style = MaterialTheme.typography.titleSmall)
            Text(
                statusLabel,
                style = MaterialTheme.typography.labelMedium,
                color = if (isOnline) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (isOnline) {
            val listening = partnerPresence.listening
            if (listening != null && listening.status != PlaybackStatus.STOPPED && !listening.title.isNullOrBlank()) {
                val safeThumb = SpacePresenceSanitizer.sanitizeThumbnailUrl(listening.thumbnailUrl)
                val artistLine = listening.artists
                    .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
                    .joinToString(", ")
                    .ifBlank { tr(R.string.everwave_partner_unknown_artist) }
                val playbackLabel = when (listening.status) {
                    PlaybackStatus.PLAYING -> tr(R.string.everwave_partner_playing)
                    PlaybackStatus.PAUSED -> tr(R.string.everwave_partner_paused)
                    PlaybackStatus.STOPPED -> ""
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Artwork(
                        url = safeThumb,
                        modifier = Modifier.size(48.dp),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            listening.title,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                        )
                        Text(
                            "$artistLine · $playbackLabel",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            } else {
                Text(
                    tr(R.string.everwave_partner_not_sharing),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
