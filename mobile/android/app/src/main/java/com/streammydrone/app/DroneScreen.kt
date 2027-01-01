package com.streammydrone.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import com.streammydrone.app.osmo.OsmoCamera
import com.streammydrone.app.osmo.OsmoOffer
import com.streammydrone.app.osmo.OsmoPanel
import com.streammydrone.app.osmo.OsmoSetup
import com.streammydrone.app.virtualmicrophone.VirtualMicrophoneControlPhase
import com.streammydrone.app.virtualmicrophone.VirtualMicrophoneControlState
import com.streammydrone.app.virtualmicrophone.VirtualMicrophoneSheet
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Comment
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CommentsDisabled
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Hd
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Which sheet is open over the picture. */
private enum class DroneSheet { PLATFORMS, DETAILS, VIRTUAL_MICROPHONE, OSMO }

/**
 * The app's one screen, laid out like a camera app: what is connected and the stream's state at
 * the top, a switch per platform and the one big button at the bottom. Until the drone's picture
 * comes, a small card in the middle says how to connect DJI Fly; then the picture fills the screen.
 * "Preview" hides everything but the picture; a double tap switches between the whole picture and
 * a screen-filling one.
 */
@Composable
internal fun DroneScreen(
    phase: BridgePhase,
    serviceState: RelayServiceUiState,
    /** The picture is up (or was, moments ago); otherwise the connect card takes its place. */
    showPicture: Boolean,
    destinations: DestinationProfiles,
    /** Why the saved platforms could not be read, if they could not. */
    profileError: UiText?,
    lan: LanAddress?,
    pictureFit: PictureFit,
    snackbarHostState: SnackbarHostState,
    onPictureFitChange: (PictureFit) -> Unit,
    /** Goes live on every chosen platform. */
    onGoLive: () -> Unit,
    onOpenInstagram: () -> Unit = {},
    onRetryInstagram: () -> Unit = {},
    instagramPublishStatus: Int? = null,
    instagramPublishing: Boolean = false,
    instagramConfirmation: InstagramPublicationConfirmation? = null,
    instagramManualProfileIds: Set<String> = emptySet(),
    /** The audience the app chose on Instagram for this broadcast. */
    instagramAudience: InstagramAudience? = null,
    /** Viewers' comments on the Instagram broadcast, oldest first. */
    instagramComments: List<LiveComment> = emptyList(),
    /** Whether the pilot's screen shows comments, so the Instagram heartbeat reads them. */
    onInstagramCommentsWanted: (Boolean) -> Unit = {},
    /** Ends the broadcast on one platform, or on all of them for null. */
    onEndLive: (profileId: String?) -> Unit,
    /** A platform's switch: choose it for the next broadcast, or while live start or end it there. */
    onPlatformToggle: (DestinationKind) -> Unit,
    onPlatformEdit: (DestinationKind) -> Unit,
    onEditProfile: (DestinationProfile) -> Unit,
    onStartReceiver: (restart: Boolean) -> Unit,
    onTestVideo: () -> Unit,
    onStopTestVideo: () -> Unit,
    onCopyAddress: (String) -> Unit,
    onOpenWifiSettings: () -> Unit,
    onShowLanguagePicker: () -> Unit,
    onShowThemePicker: () -> Unit,
    onShowGuide: () -> Unit,
    /** Turns the phone's microphone on or off for the broadcast. */
    onMicrophoneToggle: () -> Unit = {},
    /** Sends the recent broadcasts' report (BlackBox) to the app the pilot picks. */
    onShareReport: () -> Unit = {},
    /** Opens the app's page in Google Play for a rating. */
    onRateApp: () -> Unit = {},
    /** Opens the stream delay choice (StreamDelay). */
    onShowDelayPicker: () -> Unit = {},
) {
    val snapshot = serviceState.snapshot
    val liveDestinations = serviceState.liveProfileIds.mapNotNull { id -> destinations.profiles.firstOrNull { it.id == id } }
    val pictureState = rememberDronePictureState()
    var sheet by rememberSaveable { mutableStateOf<DroneSheet?>(null) }
    var pictureOnly by rememberSaveable { mutableStateOf(false) }
    if (!showPicture) pictureOnly = false
    val otherFit = if (pictureState.shownFit == PictureFit.WHOLE) PictureFit.FILL else PictureFit.WHOLE
    // A DJI Osmo camera the app starts itself over Bluetooth, in place of a drone.
    val context = LocalContext.current
    val osmo = remember { OsmoCamera.get(context) }
    if (showPicture || osmo.isRunning) KeepScreenOn()
    // A picture that stopped coming must not look live, but a gap of a moment, such as DJI Fly
    // reconnecting at once, should not flash the screen.
    val stopped by produceState(initialValue = !phase.hasPicture, phase.hasPicture) {
        if (phase.hasPicture) {
            value = false
        } else {
            delay(DIM_DELAY_MS)
            value = true
        }
    }
    val dim by animateFloatAsState(if (stopped) DIM_ALPHA else 0f, label = "dim")

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (showPicture) SolidColor(Color.Black) else WaitingBackground),
    ) {
        if (showPicture) {
            DronePicture(state = pictureState, fit = pictureFit, modifier = Modifier.fillMaxSize())
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = dim))
                    .pointerInput(otherFit, pictureOnly) {
                        detectTapGestures(
                            onDoubleTap = { onPictureFitChange(otherFit) },
                            onTap = { if (pictureOnly) pictureOnly = false },
                        )
                    },
            )
        }
        AnimatedVisibility(visible = !pictureOnly, enter = fadeIn(), exit = fadeOut()) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (showPicture) Scrims()
                Controls(
                    phase = phase,
                    serviceState = serviceState,
                    showPicture = showPicture,
                    destinations = destinations,
                    liveDestinations = liveDestinations,
                    profileError = profileError,
                    lan = lan,
                    osmo = osmo,
                    onOsmoSetup = { sheet = DroneSheet.OSMO },
                    pictureState = pictureState,
                    snackbarHostState = snackbarHostState,
                    onDetails = { sheet = DroneSheet.DETAILS },
                    onVirtualMicrophone = { sheet = DroneSheet.VIRTUAL_MICROPHONE },
                    onPlatforms = { sheet = DroneSheet.PLATFORMS },
                    onFitToggle = { onPictureFitChange(otherFit) },
                    onPictureOnly = { pictureOnly = true },
                    onGoLive = onGoLive,
                    onOpenInstagram = onOpenInstagram,
                    onRetryInstagram = onRetryInstagram,
                    instagramPublishStatus = instagramPublishStatus,
                    instagramPublishing = instagramPublishing,
                    instagramConfirmation = instagramConfirmation,
                    instagramManualProfileIds = instagramManualProfileIds,
                    instagramAudience = instagramAudience,
                    instagramComments = instagramComments,
                    onInstagramCommentsWanted = onInstagramCommentsWanted,
                    onEndLive = onEndLive,
                    onPlatformToggle = onPlatformToggle,
                    onPlatformEdit = onPlatformEdit,
                    onStartReceiver = onStartReceiver,
                    onTestVideo = onTestVideo,
                    onStopTestVideo = onStopTestVideo,
                    onCopyAddress = onCopyAddress,
                    onOpenWifiSettings = onOpenWifiSettings,
                    onShowLanguagePicker = onShowLanguagePicker,
                    onShowThemePicker = onShowThemePicker,
                    onShowGuide = onShowGuide,
                    onMicrophoneToggle = onMicrophoneToggle,
                    onShareReport = onShareReport,
                    onRateApp = onRateApp,
                    onShowDelayPicker = onShowDelayPicker,
                )
            }
        }
        if (pictureOnly) ControlsHint(modifier = Modifier.align(Alignment.BottomCenter))
    }

    when (sheet) {
        DroneSheet.PLATFORMS -> BridgeSheet(onDismiss = { sheet = null }) {
            PlatformsSheet(
                destinations = destinations,
                liveDestinations = liveDestinations,
                live = serviceState.isLive,
                snapshot = snapshot,
                onToggle = onPlatformToggle,
                onEdit = onPlatformEdit,
                onEditProfile = onEditProfile,
                instagramManualProfileIds = instagramManualProfileIds,
            )
        }
        DroneSheet.DETAILS -> BridgeSheet(onDismiss = { sheet = null }) {
            LiveDetails(
                phase = phase,
                snapshot = snapshot,
                destinations = liveDestinations,
                lan = lan,
                onEndPlatform = { profile -> onEndLive(profile.id) },
                onOpenInstagram = onOpenInstagram,
                instagramConfirmation = instagramConfirmation,
                skipReminders = automaticProfileIds(liveDestinations, instagramManualProfileIds),
            )
        }
        DroneSheet.VIRTUAL_MICROPHONE -> BridgeSheet(onDismiss = { sheet = null }) { VirtualMicrophoneSheet() }
        DroneSheet.OSMO -> BridgeSheet(onDismiss = { sheet = null }) { OsmoSetup(osmo, onDone = { sheet = null }) }
        null -> Unit
    }
}

/** Everything over the picture, laid out for an upright phone or one turned sideways. */
@Composable
private fun Controls(
    phase: BridgePhase,
    serviceState: RelayServiceUiState,
    showPicture: Boolean,
    destinations: DestinationProfiles,
    liveDestinations: List<DestinationProfile>,
    profileError: UiText?,
    lan: LanAddress?,
    osmo: OsmoCamera,
    onOsmoSetup: () -> Unit,
    pictureState: DronePictureState,
    snackbarHostState: SnackbarHostState,
    onDetails: () -> Unit,
    onVirtualMicrophone: () -> Unit,
    onPlatforms: () -> Unit,
    onFitToggle: () -> Unit,
    onPictureOnly: () -> Unit,
    onGoLive: () -> Unit,
    onOpenInstagram: () -> Unit,
    onRetryInstagram: () -> Unit,
    instagramPublishStatus: Int?,
    instagramPublishing: Boolean,
    instagramConfirmation: InstagramPublicationConfirmation?,
    instagramManualProfileIds: Set<String>,
    instagramAudience: InstagramAudience?,
    instagramComments: List<LiveComment>,
    onInstagramCommentsWanted: (Boolean) -> Unit,
    onEndLive: (profileId: String?) -> Unit,
    onPlatformToggle: (DestinationKind) -> Unit,
    onPlatformEdit: (DestinationKind) -> Unit,
    onStartReceiver: (restart: Boolean) -> Unit,
    onTestVideo: () -> Unit,
    onStopTestVideo: () -> Unit,
    onCopyAddress: (String) -> Unit,
    onOpenWifiSettings: () -> Unit,
    onShowLanguagePicker: () -> Unit,
    onShowThemePicker: () -> Unit,
    onShowGuide: () -> Unit,
    onMicrophoneToggle: () -> Unit,
    onShareReport: () -> Unit,
    onRateApp: () -> Unit,
    onShowDelayPicker: () -> Unit,
) {
    val snapshot = serviceState.snapshot
    val live = serviceState.isLive
    val testing = serviceState.testVideoName != null
    val automaticInstagram = liveDestinations.filter { it.kind == DestinationKind.INSTAGRAM && it.id !in instagramManualProfileIds }
    val youtube = liveDestinations.mapNotNull { profile ->
        profile.youtube?.let { connection -> key(profile.id) { rememberYouTubeBroadcast(profile, connection) } }
    }
    val facebook = liveDestinations.mapNotNull { profile ->
        profile.facebook?.let { connection -> key(profile.id) { rememberFacebookBroadcast(profile, connection) } }
    }
    val instagramLive = liveDestinations.any { instagramPublicationConfirmed(it, snapshot.output(it.id), instagramConfirmation) }
    // A connected Twitch or Kick channel: its stream is at a known address, so it gets a row to open it.
    val twitch = liveDestinations.filter { it.twitch != null || it.kick != null }
    val context = LocalContext.current
    val uiPreferences = remember(context.applicationContext) { UiPreferences(context.applicationContext) }
    var commentsShown by remember(uiPreferences) { mutableStateOf(uiPreferences.liveCommentsShown) }
    // Viewers' comments are for the pilot's screen only; the broadcast goes out untouched.
    val facebookComments = liveDestinations.mapNotNull { profile ->
        profile.facebook?.let { connection -> key(profile.id) { rememberFacebookComments(profile, connection, commentsShown && showPicture) } }
    }
    // A broadcast made for kids has no chat on YouTube.
    val youtubeComments = youtube.filter { BuildConfig.YOUTUBE_COMMENTS && !it.connection.madeForKids }.map { broadcast ->
        key(broadcast) { rememberYouTubeComments(broadcast, commentsShown && showPicture) }
    }
    // A connected Twitch channel's chat, read without a login.
    val twitchComments = twitch.map { profile ->
        key(profile.id) {
            if (profile.twitch != null) rememberTwitchComments(profile.twitch, commentsShown && showPicture)
            else rememberKickComments(profile.kick!!, commentsShown && showPicture)
        }
    }
    // Instagram's comments come with its own heartbeat, read only while they would show.
    val instagramOn = liveDestinations.any { it.kind == DestinationKind.INSTAGRAM }
    val readInstagram = commentsShown && showPicture && instagramOn
    DisposableEffect(readInstagram) {
        onInstagramCommentsWanted(readInstagram)
        onDispose { onInstagramCommentsWanted(false) }
    }
    // One list for every platform, in the order the comments were written.
    val comments = (facebookComments.flatMap { it.comments } + youtubeComments.flatMap { it.comments } +
        twitchComments.flatMap { it.comments } + if (instagramOn) instagramComments else emptyList())
        .sortedBy { it.at }
    val commentsOverlay: @Composable (Modifier, Dp, Boolean) -> Unit = { modifier, shadeEnd, shadeFades ->
        if (commentsShown && showPicture) {
            val note = when {
                // Shown over older comments too: without it a stopped chat looks like a quiet one.
                youtubeComments.any { it.quotaReached } -> stringResource(R.string.youtube_error_quota)
                comments.isNotEmpty() -> null
                facebookComments.any { it.profileTarget } -> stringResource(R.string.comments_page_only)
                facebookComments.any { it.unavailable } -> stringResource(R.string.comments_unavailable)
                else -> null
            }
            LiveCommentsOverlay(comments, note, modifier, shadeEnd, shadeFades)
        }
    }
    val deviceCard: @Composable (Modifier) -> Unit = { modifier ->
        DeviceCard(
            phase = phase,
            testing = testing,
            camera = osmo.settings?.displayName?.takeIf { osmo.selected },
            onClick = onDetails,
            modifier = modifier,
        )
    }
    val statusCard: @Composable (Modifier) -> Unit = { modifier ->
        StatusCard(
            look = statusLook(
                phase = phase,
                snapshot = snapshot,
                live = live,
                // Instagram's own start is the moment viewers see the broadcast.
                liveSinceElapsedMillis = instagramConfirmation?.takeIf { instagramLive }?.sinceElapsedMillis
                    ?: serviceState.liveSinceElapsedMillis,
                target = LiveTarget(liveDestinations),
                // Twitch and Kick have no broadcast to confirm: the channel is live while it takes the video.
                confirmed = instagramLive || youtube.any { it.live } || facebook.any { it.live(snapshot) } ||
                    liveDestinations.any { it.kind.liveOnArrival && snapshot.output(it.id)?.status == "forwarding" },
                waiting = if (osmo.selected && !testing) R.string.osmo_waiting else R.string.status_waiting_for_picture,
            ),
            modifier = modifier,
        )
    }
    val chips: @Composable () -> Unit = {
        InfoChips(
            videoSize = pictureState.videoSize?.takeIf { showPicture }?.let { "${it.width}×${it.height}" },
            bitrateKbps = snapshot.bitrateKbps,
            lan = lan,
            microphone = VirtualMicrophoneControlState.value.phase == VirtualMicrophoneControlPhase.CONNECTED,
            phoneMicrophone = serviceState.microphoneOn,
            recording = serviceState.recording,
        )
    }
    val connect: @Composable (Modifier) -> Unit = { modifier ->
        if (!showPicture) {
            ConnectPanel(
                phase = phase,
                snapshot = snapshot,
                testing = testing,
                converting = serviceState.testVideoConverting,
                lan = lan,
                onStartReceiver = onStartReceiver,
                onTestVideo = onTestVideo,
                onCopyAddress = onCopyAddress,
                onOpenWifiSettings = onOpenWifiSettings,
                osmo = osmo,
                onOsmoSetup = onOsmoSetup,
                onShareReport = onShareReport,
                modifier = modifier,
            )
        }
    }
    val canShowComments = showPicture && (facebookComments.isNotEmpty() || youtubeComments.isNotEmpty() || twitchComments.isNotEmpty() || instagramOn)
    val sideButtonCount = (if (showPicture) 2 else 0) + 1 + (if (testing) 1 else 0) + (if (canShowComments) 1 else 0)
    val sideButtons: @Composable (vertical: Boolean) -> Unit = { vertical ->
        SideButtons(vertical) {
            val whole = pictureState.shownFit == PictureFit.WHOLE
            if (showPicture) {
                GlassIconButton(
                    icon = if (whole) Icons.Rounded.Fullscreen else Icons.Rounded.FullscreenExit,
                    description = stringResource(if (whole) R.string.picture_fill else R.string.picture_fit),
                    onClick = onFitToggle,
                )
            }
            MenuButton(
                items = buildList {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        add(MenuEntry(R.string.language, Icons.Rounded.Language, onShowLanguagePicker))
                    }
                    add(MenuEntry(R.string.theme, Icons.Rounded.Palette, onShowThemePicker))
                    add(MenuEntry(R.string.stream_delay, Icons.Rounded.Timer, onShowDelayPicker))
                    add(MenuEntry(R.string.how_to_use, Icons.AutoMirrored.Rounded.HelpOutline, onShowGuide))
                    if (osmo.selected && osmo.isRunning && !live) add(MenuEntry(R.string.osmo_stop, Icons.Rounded.VideocamOff, osmo::stop))
                    add(MenuEntry(R.string.share_report, Icons.Rounded.Share, onShareReport))
                    // Not on air: Google Play would take the pilot out of the app mid-broadcast.
                    if (!live) add(MenuEntry(R.string.rate_app, Icons.Rounded.StarOutline, onRateApp))
                },
            ) { open -> GlassIconButton(icon = Icons.Rounded.Settings, description = stringResource(R.string.settings), onClick = open) }
            if (canShowComments) {
                GlassIconButton(
                    icon = if (commentsShown) Icons.Rounded.CommentsDisabled else Icons.AutoMirrored.Rounded.Comment,
                    description = stringResource(if (commentsShown) R.string.comments_hide else R.string.comments_show),
                    onClick = {
                        commentsShown = !commentsShown
                        uiPreferences.liveCommentsShown = commentsShown
                    },
                )
            }
            if (showPicture) {
                GlassIconButton(
                    icon = Icons.Rounded.Image,
                    description = stringResource(R.string.preview_badge),
                    onClick = onPictureOnly,
                )
            }
            if (testing) {
                GlassIconButton(
                    icon = Icons.Rounded.Stop,
                    description = stringResource(R.string.stop_test_video),
                    onClick = onStopTestVideo,
                )
            }
        }
    }
    val bottom: @Composable ColumnScope.() -> Unit = {
        SnackbarHost(snackbarHostState) { data ->
            Snackbar(
                snackbarData = data,
                shape = CARD_SHAPE,
                containerColor = SheetColor,
                contentColor = Color.White,
                actionColor = GoLiveStart,
            )
        }
        Message(
            phase = phase,
            serviceState = serviceState,
            showPicture = showPicture,
            profileError = profileError,
            liveDestinations = liveDestinations,
            // The status panel already says what these platforms confirmed.
            automaticProfileIds = automaticProfileIds(liveDestinations, instagramManualProfileIds),
            lan = lan,
        )
        AutomaticPlatforms(
            instagram = liveDestinations.any { it.kind == DestinationKind.INSTAGRAM } ||
                instagramPublishStatus in setOf(R.string.instagram_end_starting, R.string.instagram_end_failed),
            instagramStatus = instagramPublishStatus,
            instagramBusy = instagramPublishing,
            instagramConfirmed = instagramLive,
            instagramAudience = instagramAudience?.takeIf { automaticInstagram.isNotEmpty() },
            youtube = youtube,
            facebook = facebook,
            twitch = twitch,
            snapshot = snapshot,
            onOpenInstagram = onOpenInstagram,
            onRetryInstagram = onRetryInstagram,
        )
        StreamToCard(
            destinations = destinations,
            liveDestinations = liveDestinations,
            live = live,
            ready = phase.hasPicture,
            snapshot = snapshot,
            onToggle = onPlatformToggle,
            onEdit = onPlatformEdit,
            onMore = onPlatforms,
        )
    }
    val actions: @Composable (Modifier) -> Unit = { modifier ->
        ActionRow(
            live = live,
            hasPicture = phase.hasPicture,
            hasPlatform = destinations.selectedProfiles.isNotEmpty(),
            snackbarHostState = snackbarHostState,
            onGoLive = onGoLive,
            onEndLive = { onEndLive(null) },
            onPlatforms = onPlatforms,
            onDetails = onDetails,
            onVirtualMicrophone = onVirtualMicrophone,
            // Only a running receiver can record; the button comes with it.
            microphoneOn = serviceState.microphoneOn.takeIf { serviceState.isActive },
            onMicrophone = onMicrophoneToggle,
            modifier = modifier,
        )
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = EDGE, vertical = GAP),
    ) {
        if (maxWidth > maxHeight && !showPicture) {
            // Sideways without a picture: the connect card beside the platforms, not squeezed
            // between the top and bottom rows.
            Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(EDGE)) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(GAP),
                ) {
                    deviceCard(Modifier.fillMaxWidth())
                    chips()
                    Spacer(modifier = Modifier.weight(1f))
                    SidewaysBottom(bottom)
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(GAP),
                ) {
                    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(GAP)) {
                        statusCard(Modifier.weight(1f))
                        sideButtons(true)
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        connect(Modifier.verticalScroll(rememberScrollState()))
                    }
                    actions(Modifier.fillMaxWidth())
                }
            }
        } else if (maxWidth > maxHeight) {
            // Sideways: two columns, each with the whole height, so that the round buttons on the
            // right take nothing from the messages and platforms on the left.
            Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(EDGE)) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(GAP),
                ) {
                    deviceCard(Modifier.widthIn(max = 280.dp))
                    chips()
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        // Sideways the picture is wide: the comments keep to its left part.
                        commentsOverlay(Modifier.align(Alignment.BottomStart).widthIn(max = 480.dp), 120.dp, true)
                    }
                    SidewaysBottom(bottom)
                }
                Column(
                    modifier = Modifier
                        .width(LANDSCAPE_ACTIONS_WIDTH)
                        .fillMaxHeight(),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(GAP),
                ) {
                    statusCard(Modifier.widthIn(max = 220.dp))
                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.TopEnd,
                    ) {
                        sideButtons(maxHeight >= SIDE_BUTTON * sideButtonCount + GAP * (sideButtonCount - 1))
                    }
                    actions(Modifier.fillMaxWidth())
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(GAP)) {
                Row(horizontalArrangement = Arrangement.spacedBy(GAP), verticalAlignment = Alignment.Top) {
                    deviceCard(Modifier.weight(1.15f))
                    statusCard(Modifier.weight(1f))
                }
                chips()
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    // The card takes the middle; the settings button sits above its corner. When
                    // the platforms leave too little height, the buttons line up across instead.
                    val vertical = maxHeight >= SIDE_BUTTON * sideButtonCount + GAP * (sideButtonCount - 1)
                    connect(
                        Modifier
                            .padding(top = SIDE_BUTTON + GAP)
                            .verticalScroll(rememberScrollState()),
                    )
                    // Left of the side buttons, so a long comment never runs under them; drawn first,
                    // because its shade reaches across the screen behind them.
                    commentsOverlay(
                        Modifier
                            .align(Alignment.BottomStart)
                            .padding(end = SIDE_BUTTON + GAP),
                        SIDE_BUTTON + GAP + EDGE,
                        false,
                    )
                    Box(modifier = Modifier.align(Alignment.TopEnd)) { sideButtons(vertical) }
                }
                bottom()
                actions(Modifier.fillMaxWidth())
            }
        }
    }
}

/**
 * The messages and the platforms with the phone sideways. When they need more height than there
 * is they scroll, from the platforms at the bottom up, rather than being squeezed flat.
 */
@Composable
private fun SidewaysBottom(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .widthIn(max = 440.dp)
            .verticalScroll(rememberScrollState(), reverseScrolling = true),
        verticalArrangement = Arrangement.spacedBy(GAP),
        content = content,
    )
}

/**
 * Instagram set up by the app and a connected YouTube or Facebook: the app starts and checks these
 * itself, and gives them the broadcast's title.
 */
internal fun automaticProfileIds(destinations: List<DestinationProfile>, instagramManualProfileIds: Set<String>): Set<String> =
    destinations.filter {
        it.youtube != null || it.facebook != null || (it.kind == DestinationKind.INSTAGRAM && it.id !in instagramManualProfileIds)
    }.mapTo(mutableSetOf()) { it.id }

/** The round buttons beside the picture, in a column or, where the height is short, a row. */
@Composable
private fun SideButtons(vertical: Boolean, content: @Composable () -> Unit) {
    if (vertical) {
        Column(verticalArrangement = Arrangement.spacedBy(GAP)) { content() }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(GAP)) { content() }
    }
}

/**
 * The platforms the app starts and checks by itself, Instagram and a connected YouTube or
 * Facebook: what each one confirmed, in a line, and a tap to look at it there.
 */
@Composable
private fun AutomaticPlatforms(
    instagram: Boolean,
    @StringRes instagramStatus: Int?,
    instagramBusy: Boolean,
    instagramConfirmed: Boolean,
    instagramAudience: InstagramAudience?,
    youtube: List<YouTubeBroadcastView>,
    facebook: List<FacebookBroadcastView>,
    twitch: List<DestinationProfile>,
    snapshot: RelaySnapshot,
    onOpenInstagram: () -> Unit,
    onRetryInstagram: () -> Unit,
) {
    if (!instagram && youtube.isEmpty() && facebook.isEmpty() && twitch.isEmpty()) return
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(PANEL_SHAPE)
            .padding(vertical = 2.dp),
    ) {
        if (instagram) {
            val failed = instagramStatus in setOf(R.string.instagram_publish_failed, R.string.instagram_end_failed)
            val busy = !failed && !instagramConfirmed && (instagramBusy || instagramStatus in INSTAGRAM_BUSY)
            PlatformStatusRow(
                kind = DestinationKind.INSTAGRAM,
                badge = instagramAudience?.let { stringResource(it.label) },
                // Practice is not visible to viewers; that should not go unnoticed.
                badgeColor = if (instagramAudience == InstagramAudience.PRACTICE) WarningColor else Color.White,
                status = stringResource(
                    instagramStatus ?: if (instagramConfirmed) R.string.instagram_publish_live else R.string.instagram_producer_live,
                ),
                dot = when {
                    failed -> DangerColor
                    instagramConfirmed -> ReadyColor
                    else -> Color.White.copy(alpha = 0.5f)
                },
                busy = busy,
                openLabel = stringResource(R.string.instagram_open_producer),
                onOpen = onOpenInstagram,
                onRetry = if (failed) onRetryInstagram else null,
            )
        }
        youtube.forEachIndexed { index, view ->
            if (instagram || index > 0) RowDivider()
            val error = view.error
            val lifecycle = view.status?.lifecycle
            PlatformStatusRow(
                kind = DestinationKind.YOUTUBE,
                badge = stringResource(view.privacy),
                badgeColor = if (view.privacy == R.string.youtube_private) WarningColor else Color.White,
                status = error?.asString() ?: stringResource(view.lifecycle),
                dot = when {
                    error != null -> DangerColor
                    view.live -> ReadyColor
                    lifecycle == "testing" || lifecycle == "testStarting" -> WarningColor
                    else -> Color.White.copy(alpha = 0.5f)
                },
                busy = error == null && view.lifecycle == R.string.youtube_status_pending,
                openLabel = stringResource(R.string.youtube_open_broadcast),
                onOpen = {
                    runCatching { openInApp(context, view.url) }.onFailure { view.error = uiText(R.string.youtube_error_api) }
                },
                onRetry = null,
            )
        }
        facebook.forEachIndexed { index, view ->
            if (instagram || youtube.isNotEmpty() || index > 0) RowDivider()
            val error = view.error
            PlatformStatusRow(
                kind = DestinationKind.FACEBOOK,
                // Which of the user's Pages is live, and whose comments are on the screen.
                account = view.connection.targetName.takeIf { view.connection.page },
                badge = stringResource(view.privacy),
                // Only me is not visible to viewers; that should not go unnoticed.
                badgeColor = if (view.privacy == R.string.facebook_only_me) WarningColor else Color.White,
                status = error?.asString() ?: stringResource(view.lifecycle(snapshot)),
                dot = when {
                    error != null -> DangerColor
                    view.live(snapshot) -> ReadyColor
                    else -> Color.White.copy(alpha = 0.5f)
                },
                busy = error == null && view.lifecycle(snapshot) == R.string.facebook_status_pending,
                openLabel = stringResource(R.string.facebook_open_broadcast),
                onOpen = {
                    runCatching { openInApp(context, view.url) }.onFailure { view.error = uiText(R.string.facebook_error_api) }
                },
                onRetry = null,
            )
        }
        twitch.forEachIndexed { index, profile ->
            val kick = profile.kick
            val login = profile.twitch?.login ?: kick?.slug ?: return@forEachIndexed
            val channelUrl = profile.twitch?.channelUrl ?: kick!!.channelUrl
            if (instagram || youtube.isNotEmpty() || facebook.isNotEmpty() || index > 0) RowDivider()
            // Twitch and Kick have no broadcast to create or confirm: the channel is live while it takes the stream.
            val status = snapshot.output(profile.id)?.status
            PlatformStatusRow(
                kind = profile.kind,
                badge = null,
                badgeColor = Color.White,
                status = if (status == "forwarding") {
                    stringResource(if (kick != null) R.string.kick_status_sending else R.string.twitch_status_sending, login)
                } else {
                    stringResource(outputLabel(status, BridgeTheme.colors).first)
                },
                dot = when (status) {
                    "forwarding" -> ReadyColor
                    "congested", "reconnecting", "holding" -> WarningColor
                    "stopped", "error" -> DangerColor
                    else -> Color.White.copy(alpha = 0.5f)
                },
                busy = status == "connecting" || status == "ready",
                openLabel = stringResource(if (kick != null) R.string.kick_open_broadcast else R.string.twitch_open_broadcast),
                onOpen = { runCatching { openInApp(context, channelUrl) } },
                onRetry = null,
            )
        }
    }
}

@Composable
private fun RowDivider() {
    HorizontalDivider(modifier = Modifier.padding(start = 54.dp, end = 12.dp), color = Color.White.copy(alpha = 0.08f))
}

/** One platform in the status panel; the whole row opens the platform. */
@Composable
private fun PlatformStatusRow(
    kind: DestinationKind,
    badge: String?,
    badgeColor: Color,
    status: String,
    dot: Color,
    busy: Boolean,
    openLabel: String,
    onOpen: () -> Unit,
    onRetry: (() -> Unit)?,
    account: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = openLabel, role = Role.Button, onClick = onOpen)
            .heightIn(min = 52.dp)
            .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PlatformTile(kind = kind, size = 30.dp)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = account?.let { "${kind.displayName()} · $it" } ?: kind.displayName(),
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    // A long Page name is cut so the badge after it stays whole.
                    modifier = if (account != null) Modifier.weight(1f, fill = false) else Modifier,
                )
                badge?.let {
                    Text(
                        text = it,
                        color = badgeColor,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .background(badgeColor.copy(alpha = 0.16f), CircleShape)
                            .padding(horizontal = 7.dp, vertical = 1.dp),
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(10.dp), color = Color.White, strokeWidth = 1.5.dp)
                } else {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(dot, CircleShape),
                    )
                }
                Text(
                    text = status,
                    color = Color.White.copy(alpha = 0.8f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        onRetry?.let {
            IconButton(onClick = it) {
                Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.retry), tint = GoLiveStart, modifier = Modifier.size(20.dp))
            }
        }
        Icon(
            Icons.AutoMirrored.Rounded.OpenInNew,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.6f),
            modifier = Modifier.size(18.dp),
        )
    }
}

/** Darkens the top and bottom edges so the controls over the picture stay readable. */
@Composable
private fun Scrims() {
    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(180.dp)
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent))),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(300.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f)))),
        )
    }
}

/** What sends the picture, and whether it is connected; opens the connection details. */
@Composable
private fun DeviceCard(
    phase: BridgePhase,
    testing: Boolean,
    /** The DJI Osmo camera used in place of a drone. */
    camera: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (dot, state) = when {
        phase == BridgePhase.RECEIVER_ERROR || phase == BridgePhase.START_FAILED ->
            DangerColor to R.string.hero_receiver_stopped
        phase.hasPicture || phase == BridgePhase.DRONE_CONNECTED -> ReadyColor to R.string.device_connected
        else -> WarningColor to R.string.device_waiting
    }
    Row(
        modifier = modifier
            .glass(CARD_SHAPE)
            .clickable(onClickLabel = stringResource(R.string.show_details), role = Role.Button, onClick = onClick)
            .heightIn(min = CARD_HEIGHT)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (testing) {
            Icon(Icons.Rounded.Movie, contentDescription = null, tint = Color.White, modifier = Modifier.size(ICON))
        } else if (camera != null) {
            Icon(Icons.Rounded.Videocam, contentDescription = null, tint = Color.White, modifier = Modifier.size(ICON))
        } else {
            Icon(painterResource(R.drawable.ic_drone), contentDescription = null, tint = Color.White, modifier = Modifier.size(ICON))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            FittedText(
                text = if (testing) stringResource(R.string.device_test_video) else camera ?: stringResource(R.string.device_drone),
                style = MaterialTheme.typography.titleSmall.copy(color = Color.White, fontWeight = FontWeight.SemiBold),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .background(dot, CircleShape),
                )
                Text(
                    text = stringResource(state),
                    color = Color.White.copy(alpha = 0.8f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.7f),
            modifier = Modifier.size(18.dp),
        )
    }
}

/** The colors of a state: ready, live, working on it, a warning or an error. */
private enum class Tone(val accent: Color, val tint: Color) {
    READY(ReadyColor, Color(0xFF052E16)),
    LIVE(Color(0xFFF87171), Color(0xFF450A0A)),
    BUSY(Color.White, Color(0xFF111827)),
    WARNING(WarningColor, Color(0xFF451A03)),
    ERROR(DangerColor, Color(0xFF450A0A)),
}

private enum class Leading { CHECK, LIVE_DOT, PROGRESS, WARNING, ERROR }

private class StatusLook(
    val tone: Tone,
    val leading: Leading,
    val headline: String?,
    val caption: (@Composable () -> Unit)?,
    /** What a screen reader says: the state without the running time and bitrate, which never rest. */
    val spoken: String,
)

/** The stream's state in a word, with a line under it, for the card in the top corner. */
@Composable
private fun statusLook(
    phase: BridgePhase,
    snapshot: RelaySnapshot,
    live: Boolean,
    liveSinceElapsedMillis: Long?,
    target: LiveTarget,
    /** A platform itself said the broadcast is on air, not only that video reaches it. */
    confirmed: Boolean,
    /** What is waited for while no picture comes: the drone's or a camera's. */
    @StringRes waiting: Int,
): StatusLook {
    fun look(tone: Tone, leading: Leading, headline: String?, caption: String? = null) = StatusLook(
        tone = tone,
        leading = leading,
        headline = headline,
        caption = caption?.let { { StatusCaption(it) } },
        spoken = listOfNotNull(headline, caption).joinToString(", "),
    )
    if (!live) {
        return when (phase) {
            BridgePhase.PREVIEW ->
                look(Tone.READY, Leading.CHECK, stringResource(R.string.status_ready), stringResource(R.string.status_not_live))
            BridgePhase.IDLE, BridgePhase.START_FAILED, BridgePhase.RECEIVER_ERROR ->
                look(Tone.ERROR, Leading.ERROR, stringResource(R.string.hero_receiver_stopped))
            BridgePhase.STARTING -> look(Tone.BUSY, Leading.PROGRESS, null, stringResource(R.string.receiver_starting))
            else -> look(Tone.BUSY, Leading.PROGRESS, null, stringResource(waiting))
        }
    }
    return when (phase) {
        BridgePhase.LIVE -> {
            val congested = snapshot.outputs.any { it.status == "congested" }
            val detail = if (congested) stringResource(R.string.status_congested) else formatBitrate(snapshot.bitrateKbps)
            val headline = stringResource(if (confirmed) R.string.status_live else R.string.status_forwarding)
            StatusLook(
                tone = if (congested) Tone.WARNING else Tone.LIVE,
                leading = if (congested) Leading.WARNING else Leading.LIVE_DOT,
                headline = headline,
                spoken = headline,
                caption = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        liveSinceElapsedMillis?.let { since ->
                            LiveTimer(since, color = Color.White, style = MaterialTheme.typography.labelSmall)
                            StatusCaption(" · ")
                        }
                        StatusCaption(detail)
                    }
                },
            )
        }
        BridgePhase.PREVIEW, BridgePhase.CONNECTING_TARGET ->
            look(Tone.BUSY, Leading.PROGRESS, stringResource(R.string.status_connecting), target.label())
        BridgePhase.RECONNECTING ->
            look(Tone.WARNING, Leading.WARNING, stringResource(R.string.status_reconnecting), target.label())
        BridgePhase.STARTING, BridgePhase.WAITING_FOR_DRONE, BridgePhase.DRONE_CONNECTED ->
            if (snapshot.outputStatus == "holding") {
                look(Tone.WARNING, Leading.WARNING, null, stringResource(R.string.status_holding))
            } else {
                look(Tone.BUSY, Leading.PROGRESS, null, stringResource(waiting))
            }
        BridgePhase.RECEIVER_ERROR -> look(Tone.ERROR, Leading.ERROR, stringResource(R.string.hero_receiver_stopped))
        BridgePhase.IDLE, BridgePhase.START_FAILED -> look(Tone.ERROR, Leading.ERROR, stringResource(R.string.status_stopped))
    }
}

@Composable
private fun StatusCard(look: StatusLook, modifier: Modifier = Modifier) {
    val locale = LocalConfiguration.current.locales[0]
    Row(
        modifier = modifier
            .clip(CARD_SHAPE)
            .background(look.tone.tint.copy(alpha = 0.78f))
            .border(1.dp, look.tone.accent.copy(alpha = 0.75f), CARD_SHAPE)
            .heightIn(min = CARD_HEIGHT)
            .padding(horizontal = 10.dp, vertical = 8.dp)
            // Not the texts inside: a live region with the running time in it speaks every second.
            .clearAndSetSemantics {
                contentDescription = look.spoken
                liveRegion = LiveRegionMode.Polite
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (look.leading) {
            Leading.CHECK -> Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = look.tone.accent, modifier = Modifier.size(ICON))
            Leading.LIVE_DOT -> PulsingDot(color = look.tone.accent, size = 10.dp)
            Leading.PROGRESS -> CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
            Leading.WARNING -> Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = look.tone.accent, modifier = Modifier.size(20.dp))
            Leading.ERROR -> Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = look.tone.accent, modifier = Modifier.size(20.dp))
        }
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            look.headline?.let {
                // One line that shrinks to fit: "RECONNECTING" is long in most languages.
                BasicText(
                    text = it.uppercase(locale),
                    style = MaterialTheme.typography.titleMedium.copy(color = look.tone.accent, fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 16.sp),
                )
            }
            look.caption?.invoke()
        }
    }
}

@Composable
private fun StatusCaption(text: String) {
    Text(
        text = text,
        color = Color.White.copy(alpha = 0.9f),
        style = MaterialTheme.typography.labelSmall,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * The picture's size, the incoming bitrate, how the phone is connected, whether RC 2 has it as its
 * microphone and whether the phone's own microphone is on air.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InfoChips(videoSize: String?, bitrateKbps: Double, lan: LanAddress?, microphone: Boolean, phoneMicrophone: Boolean, recording: Boolean) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Numbers read left to right in every language: "1280×720" must not turn into "720×1280".
        videoSize?.let { InfoChip(Icons.Rounded.Hd, it, numbers = true) }
        if (bitrateKbps > 0) InfoChip(Icons.Rounded.SignalCellularAlt, formatBitrate(bitrateKbps), numbers = true)
        lan?.kind?.let { kind ->
            val icon = when (kind) {
                LanKind.WIFI -> Icons.Rounded.Wifi
                LanKind.HOTSPOT -> Icons.Rounded.WifiTethering
                LanKind.WIRED, LanKind.OTHER -> Icons.Rounded.Lan
            }
            InfoChip(icon, networkName(kind))
        }
        if (microphone) InfoChip(Icons.Rounded.Mic, stringResource(R.string.vmic_chip), tint = ReadyColor)
        if (phoneMicrophone) MicrophoneChip()
        if (recording) InfoChip(Icons.Rounded.FiberManualRecord, stringResource(R.string.record_chip), tint = BridgeTheme.colors.live)
    }
}

/** The phone's microphone is on, with a meter so the pilot sees their voice reaching it. */
@Composable
private fun MicrophoneChip() {
    val level by animateFloatAsState(PhoneMicrophoneLevel.value.coerceIn(0f, 1f), label = "level")
    Row(
        modifier = Modifier
            .glass(CircleShape)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(Icons.Rounded.Mic, contentDescription = null, tint = ReadyColor, modifier = Modifier.size(14.dp))
        Text(text = stringResource(R.string.phone_mic_chip), color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        Box(
            modifier = Modifier
                .size(width = 28.dp, height = 4.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.2f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(level)
                    .background(ReadyColor),
            )
        }
    }
}

@Composable
private fun InfoChip(icon: ImageVector, text: String, numbers: Boolean = false, tint: Color = Color.White) {
    Row(
        modifier = Modifier
            .glass(CircleShape)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
        Text(
            text = text,
            color = Color.White,
            style = MaterialTheme.typography.labelMedium.let { if (numbers) it.copy(textDirection = TextDirection.Ltr) else it },
            maxLines = 1,
        )
    }
}

/**
 * The one message worth reading now: why going live failed, why the drone's picture is gone, or
 * the tip for the platform (such as pressing "Go live" in Instagram too).
 */
@Composable
private fun Message(
    phase: BridgePhase,
    serviceState: RelayServiceUiState,
    showPicture: Boolean,
    profileError: UiText?,
    liveDestinations: List<DestinationProfile>,
    automaticProfileIds: Set<String>,
    lan: LanAddress?,
) {
    val snapshot = serviceState.snapshot
    val notice = serviceState.notice
    val holding = serviceState.isLive && snapshot.outputStatus == "holding" &&
        (phase == BridgePhase.WAITING_FOR_DRONE || phase == BridgePhase.DRONE_CONNECTED)
    // A test video starting and stopping counts as reconnects; only a flight says anything.
    val flying = showPicture && serviceState.testVideoName == null
    val weakLink = flying && snapshot.recentInterruptions >= WEAK_LINK_INTERRUPTIONS
    // DJI Fly's sound still comes but its picture does not: it is changing its live settings.
    val videoPaused = flying && snapshot.videoPausedMs >= VIDEO_PAUSED_TIP_MS
    val wifi = rememberWifiAdvice(active = flying && lan?.kind == LanKind.WIFI)
    val powerSaving = rememberPowerSaving()
    // Closed, it makes room for the notes below it; it shows again when battery saver comes back on.
    var powerSaverClosed by rememberSaveable(powerSaving) { mutableStateOf(false) }
    when {
        notice != null -> Banner(
            key = notice,
            title = notice.title.asString(),
            message = notice.message.asString(),
            icon = if (notice.good) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
            accent = if (notice.good) ReadyColor else DangerColor,
        )
        profileError != null -> Banner(
            key = profileError,
            title = stringResource(R.string.profile_list_unreadable),
            message = profileError.asString(),
            icon = Icons.Rounded.ErrorOutline,
            accent = DangerColor,
        )
        holding -> Banner(
            key = "holding",
            title = stringResource(R.string.hero_drone_lost),
            message = stringResource(R.string.hero_drone_lost_subtitle),
            icon = Icons.Rounded.WarningAmber,
            accent = WarningColor,
        )
        phase == BridgePhase.RECEIVER_ERROR && showPicture -> Banner(
            key = "receiver",
            title = stringResource(R.string.hero_receiver_stopped),
            message = snapshot.error?.asString(),
            icon = Icons.Rounded.ErrorOutline,
            accent = DangerColor,
        )
        videoPaused -> Banner(
            key = "video_paused",
            title = stringResource(R.string.video_paused_title),
            message = stringResource(R.string.video_paused_tip),
            icon = Icons.Rounded.VideocamOff,
            accent = WarningColor,
        )
        // Before the Wi-Fi notes: it is the likelier reason for freezes, and one switch away.
        flying && powerSaving && !powerSaverClosed -> Banner(
            key = "power_saver",
            title = stringResource(R.string.power_saver_title),
            message = stringResource(R.string.power_saver_tip),
            icon = Icons.Rounded.BatterySaver,
            accent = WarningColor,
            onClose = { powerSaverClosed = true },
        )
        wifi.roaming -> Banner(
            key = "wifi_roaming",
            title = stringResource(R.string.wifi_roaming_title),
            message = stringResource(R.string.wifi_roaming_tip),
            icon = Icons.Rounded.WifiOff,
            accent = WarningColor,
        )
        weakLink && wifi.weakSignalDbm != null -> Banner(
            key = "weak_wifi",
            title = stringResource(R.string.weak_link_title),
            message = stringResource(R.string.weak_link_tip_weak_wifi, wifi.weakSignalDbm),
            icon = Icons.Rounded.WifiOff,
            accent = WarningColor,
        )
        weakLink -> Banner(
            key = "weak_link",
            title = stringResource(R.string.weak_link_title),
            message = stringResource(
                if (lan?.kind == LanKind.HOTSPOT) R.string.weak_link_tip_hotspot else R.string.weak_link_tip,
            ),
            icon = Icons.Rounded.WifiOff,
            accent = WarningColor,
        )
        else -> liveTips(phase, snapshot, liveDestinations, skipReminders = automaticProfileIds).firstOrNull()?.let { tip ->
            // Closed, the slow-upload tip stays closed while the frame rate in it changes.
            val key = if (uplinkTipShown(phase, snapshot, liveDestinations)) "uplink_short" else tip
            Banner(key = key, title = null, message = tip, icon = Icons.Rounded.Lightbulb, accent = WarningColor)
        }
    }
}

private data class WifiAdvice(val roaming: Boolean = false, val weakSignalDbm: Int? = null)

/** What the phone's Wi-Fi says about freezes, sampled while the picture comes over it. */
@Composable
private fun rememberWifiAdvice(active: Boolean): WifiAdvice {
    val context = LocalContext.current
    val watch = remember { WifiWatch() }
    val advice by produceState(WifiAdvice(), active) {
        if (!active) {
            value = WifiAdvice()
            return@produceState
        }
        while (true) {
            val link = withContext(Dispatchers.IO) { currentWifiLink(context) }
            val now = SystemClock.elapsedRealtime()
            watch.add(now, link)
            value = WifiAdvice(watch.isRoaming(), watch.weakSignalDbm(now))
            delay(WIFI_SAMPLE_MS)
        }
    }
    return advice
}

/**
 * Whether the phone's battery saver is on. It slows Wi-Fi and background work down, so the drone's
 * picture freezes for a second or two at a time, most of all with another app in front.
 */
@Composable
private fun rememberPowerSaving(): Boolean {
    val context = LocalContext.current
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    var saving by remember(power) { mutableStateOf(power.isPowerSaveMode) }
    DisposableEffect(context, power) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                saving = power.isPowerSaveMode
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        // It may have changed before the receiver was there.
        saving = power.isPowerSaveMode
        onDispose { context.unregisterReceiver(receiver) }
    }
    return saving
}

/** A note over the picture that can be closed; a different message shows again. */
@Composable
private fun Banner(
    key: Any,
    title: String?,
    message: String?,
    icon: ImageVector,
    accent: Color,
    onClose: () -> Unit = {},
) {
    var closed by remember(key) { mutableStateOf(false) }
    if (closed) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .glass(CARD_SHAPE)
            .padding(start = 12.dp, top = 8.dp, bottom = 8.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = accent,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(16.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            title?.let { Text(text = it, color = Color.White, style = MaterialTheme.typography.labelLarge) }
            message?.let { Text(text = it, color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall) }
        }
        IconButton(
            onClick = {
                closed = true
                onClose()
            },
            modifier = Modifier.size(32.dp),
        ) {
            Icon(
                Icons.Rounded.Close,
                contentDescription = stringResource(R.string.close),
                tint = Color.White.copy(alpha = 0.8f),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/**
 * A switch per platform. Before going live it chooses where the broadcast goes; while live it
 * starts or ends the broadcast on that platform. A platform without a stream key asks for one.
 */
@Composable
private fun StreamToCard(
    destinations: DestinationProfiles,
    liveDestinations: List<DestinationProfile>,
    live: Boolean,
    /** The picture is there, so a platform is all that is missing to go live. */
    ready: Boolean,
    snapshot: RelaySnapshot,
    onToggle: (DestinationKind) -> Unit,
    onEdit: (DestinationKind) -> Unit,
    onMore: () -> Unit,
) {
    val saved = destinations.profiles.mapTo(mutableSetOf()) { it.kind }
    // The user's own platforms first, then the four big ones; the others once they have a key.
    // Switching one on or off never moves it.
    val shown = DestinationKind.entries.filter { it in saved } +
        DestinationKind.entries.filter { it in MAIN_PLATFORMS && it !in saved }
    val hidden = DestinationKind.entries.size > shown.size
    val on = if (live) {
        liveDestinations.mapTo(mutableSetOf()) { it.kind }
    } else {
        destinations.selectedProfiles.mapTo(mutableSetOf()) { it.kind }
    }
    val colors = BridgeTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glass(RoundedCornerShape(18.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(modifier = Modifier.padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                modifier = Modifier.weight(1f),
                text = stringResource(R.string.platforms),
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            val missing = ready && !live && on.isEmpty()
            Text(
                text = if (missing) stringResource(R.string.pick_platform_first)
                else stringResource(R.string.platforms_active, shown.count { it in on }, shown.size),
                color = if (missing) GoLiveStart else Color.White.copy(alpha = 0.7f),
                style = MaterialTheme.typography.labelMedium,
            )
        }
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val tileWidth = platformTileWidth(maxWidth.value, shown.size + if (hidden) 1 else 0).dp
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(TILE_SPACING),
            ) {
                shown.forEach { kind ->
                    val liveProfile = liveDestinations.firstOrNull { it.kind == kind }
                    PlatformSwitch(
                        kind = kind,
                        checked = kind in on,
                        saved = kind in saved,
                        state = liveProfile?.let { outputLabel(snapshot.output(it.id)?.status, colors).second },
                        stateText = liveProfile?.let { stringResource(outputLabel(spokenOutputStatus(snapshot.output(it.id)?.status), colors).first) },
                        // The others have a row of their own that says it (see AutomaticPlatforms).
                        announce = liveProfile != null && kind != DestinationKind.INSTAGRAM && liveProfile.youtube == null &&
                            liveProfile.facebook == null && liveProfile.twitch == null && liveProfile.kick == null,
                        onToggle = { onToggle(kind) },
                        onEdit = { onEdit(kind) },
                        modifier = Modifier.width(tileWidth),
                    )
                }
                if (hidden) OtherPlatforms(onClick = onMore, modifier = Modifier.width(tileWidth))
            }
        }
    }
}

/**
 * A slow upload comes and goes many times a minute, too often to be spoken each time; when it
 * lasts, the upload tip says so.
 */
private fun spokenOutputStatus(status: String?): String? = if (status == "congested") "forwarding" else status

/**
 * How wide a platform tile is in a row of [available] dp: all [count] of them when they fit, else
 * so that the row ends in half a tile, which shows that there is more to scroll to.
 */
internal fun platformTileWidth(available: Float, count: Int): Float {
    val fitting = ((available + TILE_SPACING.value) / (MIN_TILE_WIDTH + TILE_SPACING.value)).toInt()
    if (count <= fitting) return (available - TILE_SPACING.value * (count - 1)) / count
    val whole = (fitting - 1).coerceAtLeast(1)
    return (available - TILE_SPACING.value * whole) / (whole + 0.5f)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlatformSwitch(
    kind: DestinationKind,
    checked: Boolean,
    saved: Boolean,
    /** The platform's state as a dot while live. */
    state: Color?,
    /** The same in words, for a screen reader. */
    stateText: String? = null,
    /** Whether a screen reader says a change of it unasked. */
    announce: Boolean = false,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val name = kind.displayName()
    val notAdded = stringResource(R.string.state_not_added)
    val editLabel = stringResource(R.string.edit)
    Column(
        modifier = modifier
            .clip(TILE_SHAPE)
            .background(Color.White.copy(alpha = if (checked) 0.12f else 0.05f))
            .border(1.dp, if (checked) GoLiveStart.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.12f), TILE_SHAPE)
            .combinedClickable(
                onLongClickLabel = if (saved) editLabel else null,
                onLongClick = if (saved) onEdit else null,
                onClick = onToggle,
            )
            .semantics(mergeDescendants = true) {
                role = Role.Switch
                toggleableState = ToggleableState(checked)
                contentDescription = name
                if (!saved) stateDescription = notAdded else stateText?.let { stateDescription = it }
                if (announce) liveRegion = LiveRegionMode.Polite
            }
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box {
            PlatformTile(kind = kind, size = TILE_ICON)
            state?.let {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 3.dp, y = 3.dp)
                        .size(9.dp)
                        .background(it, CircleShape)
                        .border(1.5.dp, Color.Black, CircleShape),
                )
            }
        }
        FittedText(
            text = name,
            style = MaterialTheme.typography.labelSmall.copy(color = Color.White.copy(alpha = if (saved) 1f else 0.7f)),
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        MiniSwitch(checked = checked)
    }
}

/** One line that shrinks rather than cutting off a name at a large font size. */
@Composable
private fun FittedText(text: String, style: TextStyle, modifier: Modifier = Modifier) {
    BasicText(
        text = text,
        modifier = modifier,
        style = style,
        maxLines = 1,
        autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = style.fontSize),
    )
}

/** A small switch that fits a platform tile; the whole tile is the control. */
@Composable
internal fun MiniSwitch(checked: Boolean) {
    val thumbOffset by animateDpAsState(if (checked) MINI_SWITCH_TRAVEL else 0.dp, label = "miniSwitch")
    Box(
        modifier = Modifier
            .size(width = 32.dp, height = MINI_SWITCH_HEIGHT)
            .clip(CircleShape)
            .background(if (checked) GoLiveStart else Color.White.copy(alpha = 0.18f))
            .border(1.dp, if (checked) GoLiveStart else Color.White.copy(alpha = 0.3f), CircleShape)
            .padding(3.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset { IntOffset(thumbOffset.roundToPx(), 0) }
                .size(12.dp)
                .background(Color.White.copy(alpha = if (checked) 1f else 0.85f), CircleShape),
        )
    }
}

/** Twitch, Kick and custom servers, until they have a stream key. */
@Composable
private fun OtherPlatforms(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(TILE_SHAPE)
            .border(1.dp, Color.White.copy(alpha = 0.12f), TILE_SHAPE)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(TILE_ICON)
                .border(1.dp, Color.White.copy(alpha = 0.5f), RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
        Text(
            text = stringResource(R.string.other_platforms),
            color = Color.White,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        // As tall as the tiles beside it, which end in a switch.
        Spacer(Modifier.height(MINI_SWITCH_HEIGHT))
    }
}

/**
 * The middle of the screen until the drone's picture comes: the address to type into DJI Fly, or
 * what keeps DJI Fly from connecting (the receiver is off, the phone is not on Wi-Fi).
 */
@Composable
private fun ConnectPanel(
    phase: BridgePhase,
    snapshot: RelaySnapshot,
    testing: Boolean,
    /** How far the test video's conversion is, in percent, while it runs. */
    converting: Int?,
    lan: LanAddress?,
    onStartReceiver: (restart: Boolean) -> Unit,
    onTestVideo: () -> Unit,
    onCopyAddress: (String) -> Unit,
    onOpenWifiSettings: () -> Unit,
    osmo: OsmoCamera,
    onOsmoSetup: () -> Unit,
    onShareReport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val camera = osmo.settings?.takeIf { osmo.selected }
    Column(
        modifier = modifier
            .widthIn(max = 420.dp)
            .glass(PANEL_SHAPE)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        when {
            phase == BridgePhase.STARTING -> PanelWaiting(stringResource(R.string.receiver_starting))
            phase == BridgePhase.IDLE || phase == BridgePhase.START_FAILED || phase == BridgePhase.RECEIVER_ERROR -> {
                val failed = phase != BridgePhase.IDLE
                PanelText(
                    text = if (failed) snapshot.error?.asString().orEmpty() else stringResource(R.string.receiver_off),
                    color = if (failed) DangerColor else Color.White.copy(alpha = 0.85f),
                )
                PanelButton(
                    text = stringResource(if (failed) R.string.retry else R.string.open_receiver),
                    icon = Icons.Rounded.Refresh,
                    onClick = { onStartReceiver(phase == BridgePhase.RECEIVER_ERROR) },
                )
            }
            camera == null && (phase == BridgePhase.DRONE_CONNECTED || phase == BridgePhase.PREVIEW) ->
                PanelWaiting(stringResource(R.string.preview_connected))
            testing && converting != null -> PanelConverting(converting)
            testing -> PanelWaiting(stringResource(R.string.test_video_opening))
            camera != null -> OsmoPanel(osmo, camera, onOsmoSetup, onShareReport)
            lan == null -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.WifiOff, contentDescription = null, tint = WarningColor, modifier = Modifier.size(18.dp))
                    PanelText(stringResource(R.string.no_network), modifier = Modifier.weight(1f))
                }
                PanelButton(text = stringResource(R.string.wifi_settings), icon = Icons.Rounded.Wifi, onClick = onOpenWifiSettings)
                OsmoOffer(osmo, onOsmoSetup)
            }
            else -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(painterResource(R.drawable.ic_drone), contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                    Text(
                        text = stringResource(R.string.connect_drone),
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                PanelText(stringResource(R.string.dji_fly_instructions))
                AddressRow(address = lan.publishUrl, onCopy = { onCopyAddress(lan.publishUrl) })
                Text(
                    text = stringResource(R.string.dji_fly_path),
                    color = Color.White.copy(alpha = 0.6f),
                    style = MaterialTheme.typography.labelSmall,
                )
                NotConnecting()
                PanelButton(text = stringResource(R.string.try_test_video), icon = Icons.Rounded.Movie, onClick = onTestVideo)
                OsmoOffer(osmo, onOsmoSetup)
            }
        }
    }
}

@Composable
internal fun PanelText(text: String, modifier: Modifier = Modifier, color: Color = Color.White.copy(alpha = 0.85f)) {
    Text(text = text, color = color, style = MaterialTheme.typography.bodySmall, modifier = modifier)
}

@Composable
private fun PanelWaiting(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
        PanelText(text)
    }
}

/** A heavy test video being turned into what DJI Fly sends, with how far it got. */
@Composable
private fun PanelConverting(percent: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PanelWaiting(stringResource(R.string.test_video_converting))
        LinearProgressIndicator(
            progress = { percent / 100f },
            modifier = Modifier.fillMaxWidth(),
            color = GoLiveStart,
            trackColor = Color.White.copy(alpha = 0.15f),
        )
    }
}

/** A quiet orange text button, the only kind of button inside the connect card. */
@Composable
internal fun PanelButton(text: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 36.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, contentDescription = null, tint = GoLiveStart, modifier = Modifier.size(16.dp))
        Text(text = text, color = GoLiveStart, style = MaterialTheme.typography.labelLarge)
    }
}

/**
 * The RTMP address typed into DJI Fly on the remote controller, on one line on any phone and left
 * to right in every language; copying only helps when DJI Fly runs on this phone.
 */
@Composable
private fun AddressRow(address: String, onCopy: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SelectionContainer(modifier = Modifier.weight(1f)) {
            BasicText(
                text = address,
                style = TextStyle(
                    color = Color.White,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    textDirection = TextDirection.Ltr,
                ),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 15.sp),
            )
        }
        IconButton(onClick = onCopy) {
            Icon(
                Icons.Rounded.ContentCopy,
                contentDescription = stringResource(R.string.copy_address),
                tint = GoLiveStart,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** The usual reasons DJI Fly cannot reach the phone, folded away until asked for. */
@Composable
private fun NotConnecting() {
    var open by rememberSaveable { mutableStateOf(false) }
    val rotation by animateFloatAsState(if (open) 180f else 0f, label = "notConnecting")
    val expandLabel = stringResource(if (open) R.string.collapse else R.string.expand)
    val state = stringResource(if (open) R.string.state_expanded else R.string.state_collapsed)
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClickLabel = expandLabel, role = Role.Button) { open = !open }
                .semantics { stateDescription = state }
                .heightIn(min = 32.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                modifier = Modifier.weight(1f),
                text = stringResource(R.string.not_connecting),
                color = Color.White.copy(alpha = 0.85f),
                style = MaterialTheme.typography.labelLarge,
            )
            Icon(
                Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.7f),
                modifier = Modifier
                    .size(18.dp)
                    .rotate(rotation),
            )
        }
        AnimatedVisibility(visible = open) {
            Column(
                modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(
                    R.string.not_connecting_same_network,
                    R.string.not_connecting_exact_address,
                    R.string.not_connecting_guest_vpn,
                ).forEach { tip ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .padding(top = 6.dp)
                                .size(4.dp)
                                .background(Color.White.copy(alpha = 0.5f), CircleShape),
                        )
                        PanelText(stringResource(tip), color = Color.White.copy(alpha = 0.7f))
                    }
                }
            }
        }
    }
}

/**
 * Where the stream goes, in the style of the screen: every platform with its switch, then the saved
 * ones with their connection settings. Managed Instagram setup prepares its own connection.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlatformsSheet(
    destinations: DestinationProfiles,
    liveDestinations: List<DestinationProfile>,
    live: Boolean,
    snapshot: RelaySnapshot,
    onToggle: (DestinationKind) -> Unit,
    onEdit: (DestinationKind) -> Unit,
    onEditProfile: (DestinationProfile) -> Unit,
    instagramManualProfileIds: Set<String>,
) {
    val saved = destinations.profiles.mapTo(mutableSetOf()) { it.kind }
    val on = if (live) {
        liveDestinations.mapTo(mutableSetOf()) { it.kind }
    } else {
        destinations.selectedProfiles.mapTo(mutableSetOf()) { it.kind }
    }
    val colors = BridgeTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = stringResource(R.string.where_to_stream),
            color = Color.White,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = stringResource(R.string.pick_platforms_hint),
            color = Color.White.copy(alpha = 0.6f),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val tileWidth = (maxWidth - TILE_SPACING * (VISIBLE_TILES - 1)) / VISIBLE_TILES
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(TILE_SPACING),
            verticalArrangement = Arrangement.spacedBy(TILE_SPACING),
        ) {
            DestinationKind.entries.forEach { kind ->
                val liveProfile = liveDestinations.firstOrNull { it.kind == kind }
                PlatformSwitch(
                    kind = kind,
                    checked = kind in on,
                    saved = kind in saved,
                    state = liveProfile?.let { outputLabel(snapshot.output(it.id)?.status, colors).second },
                    stateText = liveProfile?.let { stringResource(outputLabel(spokenOutputStatus(snapshot.output(it.id)?.status), colors).first) },
                    onToggle = { onToggle(kind) },
                    onEdit = { onEdit(kind) },
                    modifier = Modifier.width(tileWidth),
                )
            }
        }
    }
    if (destinations.profiles.isNotEmpty()) {
        HorizontalDivider(color = Color.White.copy(alpha = 0.1f))
        destinations.profiles.forEach { profile ->
            SavedPlatform(profile = profile, automaticInstagram = profile.kind == DestinationKind.INSTAGRAM && profile.id !in instagramManualProfileIds,
                onEdit = { onEditProfile(profile) })
        }
    }
    val selected = destinations.selectedProfiles.size
    if (!live && selected > 1) {
        Text(
            text = if (snapshot.bitrateKbps > 0) {
                pluralStringResource(R.plurals.upload_note_total, selected, selected, formatBitrate(snapshot.bitrateKbps * selected))
            } else {
                pluralStringResource(R.plurals.upload_note, selected, selected)
            },
            color = Color.White.copy(alpha = 0.6f),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** A saved platform with its connection summary and settings action. */
@Composable
private fun SavedPlatform(profile: DestinationProfile, automaticInstagram: Boolean, onEdit: () -> Unit) {
    val renewKey = profile.kind.requiresManualKeyRenewal
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PlatformTile(kind = profile.kind, size = 28.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = profile.kind.displayName(),
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = when {
                    automaticInstagram -> stringResource(R.string.instagram_automatic_setup)
                    profile.youtube != null -> profile.youtube.channelTitle
                    profile.facebook != null -> profile.facebook.targetName
                    profile.twitch != null -> profile.twitch.displayName
                    profile.kick != null -> profile.kick.username
                    else -> stringResource(if (renewKey) R.string.key_changes_each_stream else R.string.key_saved)
                },
                color = if (renewKey) WarningColor else Color.White.copy(alpha = 0.6f),
                style = MaterialTheme.typography.labelSmall,
            )
        }
        PanelButton(
            text = stringResource(if (renewKey) R.string.update_key else R.string.edit),
            icon = if (profile.kind == DestinationKind.INSTAGRAM) Icons.Rounded.Settings else Icons.Rounded.Key,
            onClick = onEdit,
        )
    }
}

/** The big button and "More", like a camera app's shutter row. */
@Composable
private fun ActionRow(
    live: Boolean,
    hasPicture: Boolean,
    hasPlatform: Boolean,
    snackbarHostState: SnackbarHostState,
    onGoLive: () -> Unit,
    onEndLive: () -> Unit,
    onPlatforms: () -> Unit,
    onDetails: () -> Unit,
    onVirtualMicrophone: () -> Unit,
    /** Whether the phone's microphone is on, or null when there is no button for it. */
    microphoneOn: Boolean?,
    onMicrophone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (live) {
            BigButton(
                text = stringResource(R.string.end_broadcast),
                icon = Icons.Rounded.Stop,
                brush = Brush.horizontalGradient(listOf(Color(0xFFEF4444), Color(0xFFDC2626))),
                onClick = onEndLive,
                modifier = Modifier.weight(1f),
            )
        } else {
            val scope = rememberCoroutineScope()
            val missing = stringResource(if (hasPicture) R.string.pick_platform_first else R.string.go_live_needs_picture)
            BigButton(
                text = stringResource(R.string.go_live),
                icon = Icons.Rounded.Sensors,
                brush = Brush.horizontalGradient(listOf(GoLiveStart, GoLiveEnd)),
                enabled = hasPicture && hasPlatform,
                onClick = onGoLive,
                onDisabledClick = {
                    scope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(missing)
                    }
                },
                modifier = Modifier.weight(1f),
            )
        }
        microphoneOn?.let { on -> MicrophoneAction(on = on, onClick = onMicrophone) }
        MenuButton(
            items = buildList {
                if (!live) add(MenuEntry(R.string.platforms, Icons.Rounded.GridView, onPlatforms))
                add(MenuEntry(R.string.technical_details, Icons.Rounded.Info, onDetails))
                add(MenuEntry(R.string.vmic_title, Icons.Rounded.Mic, onVirtualMicrophone))
            },
        ) { open -> SquareAction(icon = Icons.Rounded.MoreHoriz, label = stringResource(R.string.more), onClick = open) }
    }
}

/** A square as tall as the broadcast button, so the shutter row lines up; its name is spoken. */
@Composable
private fun SquareAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(SQUARE_ACTION_SIZE)
            .glass(CircleShape)
            .clickable(onClickLabel = label, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(ICON))
    }
}

/** Turns the phone's microphone on air or off; green while the pilot's voice goes out. */
@Composable
private fun MicrophoneAction(on: Boolean, onClick: () -> Unit) {
    val label = stringResource(R.string.phone_mic)
    Box(
        modifier = Modifier
            .size(SQUARE_ACTION_SIZE)
            .then(if (on) Modifier.clip(CircleShape).background(ReadyColor) else Modifier.glass(CircleShape))
            .clickable(role = Role.Switch, onClick = onClick)
            .semantics {
                contentDescription = label
                toggleableState = ToggleableState(on)
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (on) Icons.Rounded.Mic else Icons.Rounded.MicOff,
            contentDescription = null,
            tint = if (on) Color.Black else Color.White,
            modifier = Modifier.size(ICON),
        )
    }
}

/** The broadcast button: orange to go live, red to end it. Its text shrinks to fit any language. */
@Composable
internal fun BigButton(
    text: String,
    icon: ImageVector,
    brush: Brush,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** Says why nothing happens, rather than ignoring the tap. */
    onDisabledClick: () -> Unit = {},
) {
    Row(
        modifier = modifier
            .height(SQUARE_ACTION_SIZE)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(CircleShape)
            .background(brush)
            .clickable(role = Role.Button, onClick = if (enabled) onClick else onDisabledClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(ICON))
        Spacer(Modifier.width(8.dp))
        BasicText(
            text = text,
            style = TextStyle(color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = 16.sp),
        )
    }
}

/** The one line shown while only the picture is on screen. */
@Composable
private fun ControlsHint(modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(CONTROLS_HINT_MS)
        visible = false
    }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(bottom = 24.dp),
    ) {
        Text(
            text = stringResource(R.string.controls_hint),
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier
                .glass(CircleShape)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

private class MenuEntry(@StringRes val text: Int, val icon: ImageVector, val action: () -> Unit)

/** A button that opens a short menu; [button] gets the function that opens it. */
@Composable
private fun MenuButton(items: List<MenuEntry>, button: @Composable (open: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        button { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            items.forEach { item ->
                DropdownMenuItem(
                    text = { Text(stringResource(item.text)) },
                    leadingIcon = { Icon(item.icon, contentDescription = null) },
                    onClick = {
                        open = false
                        item.action()
                    },
                )
            }
        }
    }
}

@Composable
private fun GlassIconButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(SIDE_BUTTON)
            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.15f)), CircleShape),
        colors = IconButtonDefaults.iconButtonColors(containerColor = OverlayGlass, contentColor = Color.White),
    ) {
        Icon(icon, contentDescription = description, modifier = Modifier.size(20.dp))
    }
}

/** The see-through dark surface with a faint edge that everything over the picture uses. */
private fun Modifier.glass(shape: Shape): Modifier =
    clip(shape)
        .background(OverlayGlass)
        .border(1.dp, Color.White.copy(alpha = 0.15f), shape)

/** A dark sheet like the screen under it, scrolling when its content is long. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BridgeSheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SheetColor,
        contentColor = Color.White,
    ) {
        // The cards inside use the app's dark theme, whatever theme the user picked.
        DjiLiveBridgeTheme(ThemeChoice.DARK) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(start = EDGE, end = EDGE, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                content()
            }
        }
    }
}

@Composable
private fun networkName(kind: LanKind): String = stringResource(
    when (kind) {
        LanKind.WIFI -> R.string.net_wifi
        LanKind.HOTSPOT -> R.string.net_hotspot
        LanKind.WIRED, LanKind.OTHER -> R.string.net_local
    },
)

/** The phone is a monitor while the picture shows; it should not go dark mid-flight. */
@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

/** Instagram statuses that mean the app is still working on it. */
private val INSTAGRAM_BUSY = setOf(
    R.string.instagram_waiting_video,
    R.string.instagram_publish_starting,
    R.string.instagram_end_starting,
)

private val MAIN_PLATFORMS = setOf(
    DestinationKind.INSTAGRAM,
    DestinationKind.TIKTOK,
    DestinationKind.YOUTUBE,
    DestinationKind.FACEBOOK,
)

/** Behind the connect card until the picture comes: the brand's blue, nearly black. */
private val WaitingBackground = Brush.verticalGradient(listOf(Color(0xFF101A2A), Color(0xFF05070B)))
internal val SheetColor = Color(0xFF14171C)
internal val ReadyColor = Color(0xFF4ADE80)
internal val WarningColor = Color(0xFFFBBF24)
internal val DangerColor = Color(0xFFF87171)
internal val GoLiveStart = Color(0xFFFF8A3D)
internal val GoLiveEnd = Color(0xFFEA580C)

// Sized for a 360 dp wide phone at a larger font size: four platform tiles fit in a row.
private val EDGE = 12.dp
private val GAP = 8.dp
private val ICON = 22.dp
private val CARD_HEIGHT = 52.dp
private val CARD_SHAPE = RoundedCornerShape(14.dp)
private val PANEL_SHAPE = RoundedCornerShape(18.dp)
private val SIDE_BUTTON = 40.dp
private val TILE_SHAPE = RoundedCornerShape(12.dp)
private val TILE_ICON = 30.dp
private val MINI_SWITCH_TRAVEL = 14.dp
private val MINI_SWITCH_HEIGHT = 18.dp
private const val VISIBLE_TILES = 4
private val TILE_SPACING = 6.dp

/** Five of these fit a 360 dp wide phone: the four big platforms and the one for the others. */
private const val MIN_TILE_WIDTH = 56f
private val SQUARE_ACTION_SIZE = 52.dp
private val LANDSCAPE_ACTIONS_WIDTH = 320.dp
private const val CONTROLS_HINT_MS = 2_500L
private const val DIM_DELAY_MS = 1_000L
private const val DIM_ALPHA = 0.55f

/** Pauses and reconnects of the drone's stream within a minute before the screen says why. */
private const val WEAK_LINK_INTERRUPTIONS = 3

/** A pause in DJI Fly's video (its audio still coming) this long gets a banner. */
private const val VIDEO_PAUSED_TIP_MS = 2_000L
private const val WIFI_SAMPLE_MS = 2_000L
