package com.streammydrone.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val NETWORK_REFRESH_INTERVAL_MS = 3_000L

/** How long the drone screen stays after the picture stops, so a short drop does not flip screens. */
private const val PICTURE_GRACE_MS = 2_500L

private sealed interface BridgeScreen {
    /** The one dark screen: how to connect DJI Fly, then the drone's picture. */
    data object Home : BridgeScreen
    data object Guide : BridgeScreen
    data class Editor(val state: ProfileEditorState) : BridgeScreen
}

@Composable
internal fun RelayScreen(
    profileEditorViewModel: ProfileEditorViewModel,
    theme: ThemeChoice,
    onThemeChange: (ThemeChoice) -> Unit,
    /** True while the dark main screen shows, which needs light system bar icons. */
    onDroneScreenChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val uiPreferences = remember(context.applicationContext) { UiPreferences(context.applicationContext) }
    var showGuide by rememberSaveable { mutableStateOf(!uiPreferences.guideCompleted) }
    var showThemePicker by rememberSaveable { mutableStateOf(false) }
    var showDelayPicker by rememberSaveable { mutableStateOf(false) }
    var streamDelay by remember(uiPreferences) { mutableStateOf(uiPreferences.streamDelay) }
    var showLanguagePicker by rememberSaveable { mutableStateOf(false) }
    var lan by remember { mutableStateOf(findLocalLanAddress()) }
    val profileStore = remember(context.applicationContext) {
        DestinationProfileStore(context.applicationContext)
    }
    val initialProfiles = remember(profileStore) { runCatching { profileStore.load() } }
    var destinations by remember(profileStore) {
        mutableStateOf(initialProfiles.getOrDefault(DestinationProfiles()))
    }
    var profileError by remember(profileStore) {
        mutableStateOf(initialProfiles.exceptionOrNull()?.let(::profileErrorText))
    }
    var titleProfiles by rememberSaveable { mutableStateOf<List<String>?>(null) }
    // A broadcast cut short by the app closing: asked about, then waiting for the drone's picture.
    var interruptedIds by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var resumeIds by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var showEndLiveConfirmation by rememberSaveable { mutableStateOf(false) }
    // The platform whose broadcast the dialog ends, or null for all of them.
    var endLiveProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    val serviceState = RelayServiceState.value
    val phase = bridgePhase(serviceState)
    var pictureFit by remember { mutableStateOf(uiPreferences.pictureFit) }
    // The drone screen opens with the picture and stays through a short drop.
    var showingPicture by remember { mutableStateOf(phase.hasPicture) }
    LaunchedEffect(phase.hasPicture) {
        if (phase.hasPicture) {
            showingPicture = true
        } else {
            delay(PICTURE_GRACE_MS)
            showingPicture = false
        }
    }

    // Keeps the DJI Fly address current: the user usually leaves the app to join a Wi-Fi network
    // or turn the hotspot on and expects to see it when they come back.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                lan = withContext(Dispatchers.IO) { findLocalLanAddress() }
                delay(NETWORK_REFRESH_INTERVAL_MS)
            }
        }
    }

    fun showMessage(message: UiText) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message.resolve(context))
        }
    }

    /** Runs a store action; the error is returned and, unless the editor shows it, announced. */
    fun updateProfiles(announce: Boolean = true, action: () -> DestinationProfiles): UiText? = runCatching {
        action().also { updated ->
            destinations = updated
            profileError = null
        }
    }.exceptionOrNull()?.let { error ->
        profileErrorText(error).also {
            if (announce) {
                profileError = it
                showMessage(it)
            }
        }
    }

    /** The saved destination a platform tile stands for: a selected one, else the first. */
    fun profileFor(kind: DestinationKind): DestinationProfile? =
        destinations.selectedProfiles.firstOrNull { it.kind == kind }
            ?: destinations.profiles.firstOrNull { it.kind == kind }

    fun editProfile(profile: DestinationProfile?, kind: DestinationKind) {
        if (profile?.id in RelayServiceState.value.liveProfileIds && kind == DestinationKind.YOUTUBE) {
            showMessage(uiText(R.string.youtube_error_edit_live))
            return
        }
        if (profile?.id in RelayServiceState.value.liveProfileIds && profile?.facebook != null) {
            showMessage(uiText(R.string.facebook_error_edit_live))
            return
        }
        profileEditorViewModel.open(profile, kind)
    }

    val newKeyEachStream = stringResource(R.string.key_changes_each_stream)
    val updateKey = stringResource(R.string.update_key)

    /** A saved platform goes in or out of the broadcast; a new one is set up first. */
    fun onPlatformClick(kind: DestinationKind) {
        val profile = profileFor(kind)
        if (profile == null) {
            profileEditorViewModel.open(null, kind)
            return
        }
        val select = !destinations.isSelected(profile.id)
        updateProfiles { profileStore.setSelected(profile.id, select) }
        // Managed Instagram setup renews its own connection before Start.
        if (select && kind.requiresManualKeyRenewal) {
            scope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                val result = snackbarHostState.showSnackbar(
                    message = uiText(R.string.named_error, kind.nameText, newKeyEachStream).resolve(context),
                    actionLabel = updateKey,
                    duration = SnackbarDuration.Long,
                )
                if (result == SnackbarResult.ActionPerformed) profileEditorViewModel.open(profile, kind)
            }
        }
    }

    fun startReceiver(testVideo: TestVideoSelection? = null, restart: Boolean = false) {
        if (!RelayServiceState.value.isActive) RelayServiceState.starting()
        runCatching { RelayForegroundService.startReceiver(context, testVideo, restart) }
            .onFailure { error -> RelayServiceState.failed(serviceStartError(error)) }
    }

    // The receiver opens whenever the app is on screen, so DJI Fly can connect right away and
    // its picture shows before anything goes to a platform.
    LaunchedEffect(lifecycleOwner, showGuide) {
        if (showGuide) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (!RelayServiceState.value.isActive) startReceiver()
            awaitCancellation()
        }
    }

    /** Starts the broadcast on [profileIds]; while live, adds them to it. */
    fun goLive(request: BroadcastStartRequest) {
        val profileIds = request.profileIds
        if (profileIds.isEmpty()) return
        val instagram = destinations.profiles.firstOrNull { it.id in profileIds && it.kind == DestinationKind.INSTAGRAM }
        if (instagram != null && profileEditorViewModel.instagramProducer.ending) {
            showMessage(uiText(R.string.instagram_end_starting))
            return
        }
        // One set up with a stream key gets no title from the app.
        if (instagram != null && instagram.id !in profileEditorViewModel.instagramManualProfiles &&
            profileEditorViewModel.instagramProducer.rejectsTitle(request.title)) {
            showMessage(uiText(R.string.broadcast_title_instagram_error))
            titleProfiles = profileIds
            return
        }
        if (instagram != null && instagram.id !in RelayServiceState.value.liveProfileIds &&
            instagram.id !in profileEditorViewModel.instagramManualProfiles &&
            !profileEditorViewModel.instagramProducer.prepareForTitle(instagram.id, request.title, request.instagramAudience)
        ) {
            // A stored key cannot restore a lost Producer page. Prepare a fresh session first;
            // only this explicit Go live request resumes forwarding after a successful save.
            profileEditorViewModel.open(instagram, DestinationKind.INSTAGRAM)
            profileEditorViewModel.state?.let { editing ->
                editing.instagramStartRequest = request
                profileEditorViewModel.instagramProducer.prepare(editing, request.title, request.instagramAudience)
            }
            return
        }
        val startInstagram = instagram?.id?.takeIf { it !in RelayServiceState.value.liveProfileIds }
        // Switch to the live screen now; the service confirms or reports a failure.
        RelayServiceState.goingLive(profileIds)
        runCatching { RelayForegroundService.goLive(context, profileIds, request.title) }
            .onSuccess {
                if (startInstagram != null && startInstagram !in profileEditorViewModel.instagramManualProfiles) {
                    profileEditorViewModel.instagramProducer.requestPublish(startInstagram)
                }
            }
            .onFailure { error ->
                RelayServiceState.notLive(profileIds, RelayNotice(uiText(R.string.go_live_failed), serviceStartError(error)))
            }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) showMessage(uiText(R.string.notification_permission_denied))
        val request = profileEditorViewModel.pendingStart
        profileEditorViewModel.pendingStart = null
        request?.let(::goLive)
    }

    val microphonePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            RelayForegroundService.setMicrophone(context, true)
            showMessage(uiText(R.string.phone_mic_on))
        } else {
            showMessage(uiText(R.string.phone_mic_permission))
        }
    }

    fun toggleMicrophone() {
        when {
            RelayServiceState.value.microphoneOn -> RelayForegroundService.setMicrophone(context, false)
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> {
                RelayForegroundService.setMicrophone(context, true)
                showMessage(uiText(R.string.phone_mic_on))
            }
            else -> microphonePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun continueStart(request: BroadcastStartRequest) {
        val needsNotificationPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsNotificationPermission) {
            profileEditorViewModel.pendingStart = request
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else goLive(request)
    }

    /** Whether the app gives any of [profileIds] the broadcast's title. */
    fun usesTitle(profileIds: List<String>): Boolean = automaticProfileIds(
        destinations.profiles.filter { it.id in profileIds }, profileEditorViewModel.instagramManualProfiles,
    ).isNotEmpty()

    fun requestGoLive(profileIds: List<String> = destinations.selectedProfiles.map { it.id }) {
        if (profileIds.isEmpty()) {
            showMessage(uiText(R.string.pick_platform_first))
            return
        }
        val addingInstagram = destinations.profiles.any {
            it.id in profileIds && it.kind == DestinationKind.INSTAGRAM &&
                it.id !in RelayServiceState.value.liveProfileIds && it.id !in profileEditorViewModel.instagramManualProfiles
        }
        // A broadcast that began on platforms without a title has none yet.
        val needsTitle = profileEditorViewModel.broadcastTitle == null && usesTitle(profileIds)
        if (RelayServiceState.value.isLive && !addingInstagram && !needsTitle) {
            // Adding a destination belongs to the current broadcast, so it keeps that title.
            val title = profileEditorViewModel.broadcastTitle ?: initialBroadcastTitle(uiPreferences.lastBroadcastTitle, destinations.selectedProfiles)
            continueStart(BroadcastStartRequest(profileIds, title, profileEditorViewModel.broadcastInstagramAudience))
        } else titleProfiles = profileIds.toList()
    }

    // Another start after the app was closed in the middle of a broadcast: offer to go on with it.
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            RelayServiceState.appVisible = true
            try {
                if (!RelayServiceState.value.isLive) {
                    uiPreferences.openBroadcast?.let { open ->
                        uiPreferences.openBroadcast = null
                        interruptedIds = open.resumable(System.currentTimeMillis(), destinations.profiles.map { it.id })
                            .takeIf { it.isNotEmpty() }
                    }
                }
                awaitCancellation()
            } finally {
                RelayServiceState.appVisible = false
            }
        }
    }

    // Going on with it needs the drone's picture, like any broadcast; until then the choice waits.
    val dronePicture = phase.hasPicture && serviceState.testVideoName == null
    LaunchedEffect(resumeIds, dronePicture, serviceState.isLive) {
        val ids = resumeIds ?: return@LaunchedEffect
        if (serviceState.isLive) {
            resumeIds = null
        } else if (dronePicture) {
            resumeIds = null
            requestGoLive(ids.filter { id -> destinations.profiles.any { it.id == id } })
        }
    }

    /** Asks before ending; ending the last platform ends the whole broadcast. */
    fun confirmEndLive(profileId: String?) {
        endLiveProfileId = profileId?.takeIf { RelayServiceState.value.liveProfileIds.size > 1 }
        showEndLiveConfirmation = true
    }

    /**
     * A platform's switch on the drone screen. Before going live it chooses the platform; while
     * live it adds the platform to the broadcast or ends the broadcast there.
     */
    fun onPlatformToggle(kind: DestinationKind) {
        val state = RelayServiceState.value
        if (!state.isLive) return onPlatformClick(kind)
        val liveProfile = destinations.profiles.firstOrNull { it.kind == kind && it.id in state.liveProfileIds }
        val profile = liveProfile ?: profileFor(kind)
        when {
            liveProfile != null -> confirmEndLive(liveProfile.id)
            profile == null -> profileEditorViewModel.open(null, kind)
            else -> {
                if (!destinations.isSelected(profile.id)) updateProfiles { profileStore.setSelected(profile.id, true) }
                requestGoLive(listOf(profile.id))
            }
        }
    }

    val testVideoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { inspectTestVideo(context, uri) } }
                .onSuccess { video -> startReceiver(video) }
                .onFailure { error -> showMessage((error as? TestVideoException)?.text ?: uiText(R.string.test_video_unreadable)) }
        }
    }

    val clipLabel = stringResource(R.string.clip_address_label)

    fun copyAddress(url: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText(clipLabel, url))
        // Android 13+ confirms clipboard writes itself.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) showMessage(uiText(R.string.address_copied))
    }

    fun openWifiSettings() {
        runCatching { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
            .onFailure { showMessage(uiText(R.string.wifi_settings_failed)) }
    }

    val editorState = profileEditorViewModel.state
    val screen = when {
        editorState != null && (editorState.instagramStartRequest == null || editorState.instagramManual) -> BridgeScreen.Editor(editorState)
        showGuide -> BridgeScreen.Guide
        else -> BridgeScreen.Home
    }
    SideEffect { onDroneScreenChange(screen == BridgeScreen.Home) }

    // Asks for a store rating right after a good broadcast, once nothing else is open: every
    // dialog, sheet and menu is a window of its own and takes the focus.
    val activity = LocalActivity.current
    val screenFree = screen == BridgeScreen.Home && LocalWindowInfo.current.isWindowFocused &&
        !serviceState.isLive && serviceState.testVideoName == null && serviceState.notice?.good != false
    LaunchedEffect(screenFree) {
        val review = RelayServiceState.review
        if (!screenFree || activity == null || !review.isDue(SystemClock.elapsedRealtime())) return@LaunchedEffect
        delay(ReviewMoment.QUIET_MS)
        review.done()
        if (!ReviewMoment.mayAsk(uiPreferences.reviewAskedAt, System.currentTimeMillis())) return@LaunchedEffect
        askForReview(activity) { uiPreferences.reviewAskedAt = System.currentTimeMillis() }
    }

    Box(Modifier.fillMaxSize()) {
        InstagramProducerBackground(profileEditorViewModel.instagramProducer)
        Surface(color = BridgeTheme.colors.background, modifier = Modifier.fillMaxSize()) {
            AnimatedContent(
                targetState = screen,
                transitionSpec = { fadeIn(tween(durationMillis = 220)) togetherWith fadeOut(tween(durationMillis = 150)) },
                label = "screen",
            ) { target ->
                when (target) {
                    BridgeScreen.Guide -> GuideScreen(
                        onFinish = {
                            uiPreferences.guideCompleted = true
                            showGuide = false
                        },
                    )
                    is BridgeScreen.Editor -> {
                        val editing = target.state
                        val deleteProfile: (() -> UiText?)? = editing.profile?.let { profile ->
                            {
                                updateProfiles(announce = false) { profileStore.delete(profile.id) }.also { error ->
                                    if (error == null) {
                                        profileEditorViewModel.close()
                                        showMessage(uiText(R.string.platform_deleted, profile.kind.displayName(context)))
                                    }
                                }
                            }
                        }
                        val instagram = profileEditorViewModel.instagramProducer
                        val instagramLive = serviceState.liveProfileIds.any { id ->
                            destinations.profiles.any { it.id == id && it.kind == DestinationKind.INSTAGRAM }
                        }
                        // Cookie names only: whether this phone is still signed in to Instagram.
                        val instagramSignedIn = remember(editing, instagram.account, editing.instagramSigningOut) {
                            editing.kind == DestinationKind.INSTAGRAM && InstagramProducerSession.hasSignedInSession()
                        }
                        fun prepareInstagram() {
                            editing.instagramSignedOut = false
                            instagram.prepare(editing,
                                initialBroadcastTitle(uiPreferences.lastBroadcastTitle, destinations.selectedProfiles), uiPreferences.instagramAudience)
                        }
                        // Another account: sign out of this one, then Instagram's sign-in opens by itself.
                        fun signOutInstagram(reconnect: Boolean) {
                            if (instagramLive) {
                                editing.editorError = uiText(R.string.instagram_error_edit_live)
                                return
                            }
                            editing.editorError = null
                            editing.instagramSigningOut = true
                            instagram.signOut {
                                editing.instagramSigningOut = false
                                if (reconnect) prepareInstagram() else editing.instagramSignedOut = true
                            }
                        }
                        // A key, pasted by hand or read from Twitch or Kick; [channel] is where it came from.
                        val saveKey: (String, String, KeyConnection?) -> UiText? = { serverUrl, streamKey, channel ->
                            val resume = editing.instagramStartRequest
                            var savedId: String? = null
                            // The store adds a new platform to the ones the broadcast goes to.
                            updateProfiles(announce = false) {
                                profileStore.save(
                                    existingId = editing.profile?.id,
                                    name = editing.profile?.name ?: editing.kind.displayName(context),
                                    kind = editing.kind,
                                    serverUrl = serverUrl,
                                    streamKey = streamKey,
                                    twitch = channel as? TwitchConnection,
                                    kick = channel as? KickConnection,
                                ).also { updated ->
                                    savedId = editing.profile?.id ?: updated.profiles.last().id
                                }
                            }.also { error ->
                                if (error == null) {
                                    if (editing.kind == DestinationKind.INSTAGRAM) {
                                        savedId?.let { profileEditorViewModel.instagramManualProfiles.add(it) }
                                        profileEditorViewModel.instagramProducer.cancelPublish()
                                        profileEditorViewModel.instagramProducer.hide()
                                    }
                                    profileEditorViewModel.close()
                                    showMessage(
                                        if (editing.profile == null) {
                                            uiText(R.string.platform_added, editing.kind.displayName(context))
                                        } else {
                                            uiText(R.string.saved)
                                        },
                                    )
                                    if (resume != null) goLive(resume)
                                }
                            }
                        }
                        if (editing.twitchSetup) {
                            TwitchProfileEditor(
                                state = editing,
                                onDismiss = profileEditorViewModel::close,
                                onManual = { editing.twitchSetup = false },
                                onSave = saveKey,
                                onDelete = deleteProfile,
                            )
                        } else if (editing.kickSetup) {
                            KickProfileEditor(
                                state = editing,
                                onDismiss = profileEditorViewModel::close,
                                onManual = { editing.kickSetup = false },
                                onSave = saveKey,
                                onDelete = deleteProfile,
                            )
                        } else if (editing.youtubeSetup) {
                            YouTubeProfileEditor(
                                state = editing,
                                onDismiss = profileEditorViewModel::close,
                                onManual = { editing.youtubeSetup = false },
                                onSave = { connection, serverUrl, streamKey ->
                                    updateProfiles(announce = false) {
                                        profileStore.save(editing.profile?.id, "YouTube", DestinationKind.YOUTUBE, serverUrl, streamKey, connection)
                                    }.also { error ->
                                        if (error == null) {
                                            profileEditorViewModel.close()
                                            showMessage(uiText(R.string.saved))
                                        }
                                    }
                                },
                                onDelete = deleteProfile,
                            )
                        } else if (editing.facebookSetup) {
                            FacebookProfileEditor(
                                state = editing,
                                onDismiss = profileEditorViewModel::close,
                                onManual = { editing.facebookSetup = false },
                                onSave = { connection ->
                                    updateProfiles(announce = false) {
                                        profileStore.save(editing.profile?.id, "Facebook", DestinationKind.FACEBOOK,
                                            DestinationKind.FACEBOOK.defaultServerUrl!!, "", facebook = connection)
                                    }.also { error ->
                                        if (error == null) {
                                            profileEditorViewModel.close()
                                            showMessage(uiText(R.string.saved))
                                        }
                                    }
                                },
                                onDelete = deleteProfile,
                            )
                        } else DestinationProfileEditor(
                            state = editing,
                            onDismiss = profileEditorViewModel::close,
                            onConnectAccount = when (editing.kind) {
                                DestinationKind.YOUTUBE -> if (BuildConfig.YOUTUBE_ACCOUNT_CONNECTION) ({ editing.youtubeSetup = true }) else null
                                DestinationKind.FACEBOOK -> if (BuildConfig.FACEBOOK_ACCOUNT_CONNECTION) ({ editing.facebookSetup = true }) else null
                                DestinationKind.TWITCH -> if (twitchConfigured) ({ editing.twitchSetup = true }) else null
                                DestinationKind.KICK -> if (kickConfigured) ({ editing.kickSetup = true }) else null
                                else -> null
                            },
                            onOpenInstagram = if (editing.kind == DestinationKind.INSTAGRAM) ({
                                if (instagramLive) editing.editorError = uiText(R.string.instagram_error_edit_live) else prepareInstagram()
                            }) else null,
                            // Only offered while this phone is signed in to Instagram (or just signing out).
                            onSignOutInstagram = if (editing.kind == DestinationKind.INSTAGRAM &&
                                (editing.instagramSigningOut || editing.instagramSignedOut || instagramSignedIn)) ({
                                signOutInstagram(reconnect = false)
                            }) else null,
                            instagramAccount = instagram.account?.takeIf { editing.profile != null && instagramSignedIn },
                            onChangeInstagramAccount = { signOutInstagram(reconnect = true) },
                            onOpenInstagramBrowser = if (editing.kind == DestinationKind.INSTAGRAM) ({
                                profileEditorViewModel.instagramBrowser.open(context)?.let { editing.editorError = it }
                            }) else null,
                            onSave = saveKey,
                            onDelete = deleteProfile,
                        )
                    }
                    BridgeScreen.Home -> DroneScreen(
                        phase = phase,
                        serviceState = serviceState,
                        showPicture = serviceState.isLive || showingPicture,
                        destinations = destinations,
                        profileError = profileError,
                        lan = lan,
                        pictureFit = pictureFit,
                        snackbarHostState = snackbarHostState,
                        onPictureFitChange = { fit ->
                            pictureFit = fit
                            uiPreferences.pictureFit = fit
                        },
                        onGoLive = { requestGoLive() },
                        onRetryInstagram = {
                            if (profileEditorViewModel.instagramProducer.publishStatus == R.string.instagram_end_failed) {
                                profileEditorViewModel.instagramProducer.retryEnd()
                            } else destinations.profiles.firstOrNull {
                                it.kind == DestinationKind.INSTAGRAM && it.id in RelayServiceState.value.liveProfileIds
                            }?.let { profile ->
                                if (profileEditorViewModel.instagramProducer.hasConnection(profile.id)) {
                                    profileEditorViewModel.instagramProducer.requestPublish(profile.id)
                                } else {
                                    RelayServiceState.notLive(listOf(profile.id))
                                    RelayForegroundService.endLive(context, profile.id)
                                    profileEditorViewModel.open(profile, DestinationKind.INSTAGRAM)
                                    profileEditorViewModel.state?.let { editing ->
                                        val title = profileEditorViewModel.broadcastTitle ?: initialBroadcastTitle(uiPreferences.lastBroadcastTitle, destinations.selectedProfiles)
                                        editing.instagramStartRequest = BroadcastStartRequest(listOf(profile.id), title, profileEditorViewModel.broadcastInstagramAudience)
                                        profileEditorViewModel.instagramProducer.prepare(editing, title, profileEditorViewModel.broadcastInstagramAudience)
                                    }
                                }
                            }
                        },
                        instagramPublishStatus = profileEditorViewModel.instagramProducer.publishStatus,
                        instagramPublishing = profileEditorViewModel.instagramProducer.publishing,
                        instagramConfirmation = profileEditorViewModel.instagramProducer.publicationConfirmation,
                        instagramManualProfileIds = profileEditorViewModel.instagramManualProfiles,
                        instagramAudience = profileEditorViewModel.broadcastInstagramAudience,
                        instagramComments = profileEditorViewModel.instagramProducer.comments,
                        onInstagramCommentsWanted = { profileEditorViewModel.instagramProducer.commentsWanted = it },
                        onOpenInstagram = {
                            profileEditorViewModel.instagramProducer.show(null)
                        },
                        onEndLive = ::confirmEndLive,
                        onPlatformToggle = ::onPlatformToggle,
                        onPlatformEdit = { kind -> profileFor(kind)?.let { editProfile(it, kind) } },
                        onEditProfile = { profile -> editProfile(profile, profile.kind) },
                        onStartReceiver = { restart -> startReceiver(restart = restart) },
                        onTestVideo = {
                            testVideoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                        },
                        onStopTestVideo = {
                            // Back to the connect card at once, without waiting out the grace period.
                            if (!serviceState.isLive) showingPicture = false
                            RelayForegroundService.stopTestVideo(context)
                        },
                        onCopyAddress = ::copyAddress,
                        onOpenWifiSettings = ::openWifiSettings,
                        onShowLanguagePicker = { showLanguagePicker = true },
                        onShowThemePicker = { showThemePicker = true },
                        onShowGuide = { showGuide = true },
                        onMicrophoneToggle = ::toggleMicrophone,
                        onShareReport = { BlackBox.share(context) },
                        onRateApp = { openStorePage(context) },
                        onShowDelayPicker = { showDelayPicker = true },
                    )
                }
            }

        }
    }
    titleProfiles?.let { profileIds ->
        val usesTitle = usesTitle(profileIds)
        BroadcastTitleDialog(
            usesTitle = usesTitle,
            initialTitle = initialBroadcastTitle(uiPreferences.lastBroadcastTitle, destinations.selectedProfiles),
            untitled = destinations.profiles.filter {
                it.id in profileIds && (it.kind != DestinationKind.INSTAGRAM && it.youtube == null && it.facebook == null ||
                    it.id in profileEditorViewModel.instagramManualProfiles)
            }.map { it.kind }.distinct(),
            platforms = destinations.profiles.filter { it.id in profileIds }.map { it.kind }.distinct(),
            hasInstagram = destinations.profiles.any { it.id in profileIds && it.kind == DestinationKind.INSTAGRAM && it.id !in profileEditorViewModel.instagramManualProfiles },
            initialAudience = uiPreferences.instagramAudience,
            // A platform added to a broadcast does not change whether that one is recorded.
            initialRecording = uiPreferences.recordBroadcasts.takeIf { BroadcastRecorder.SUPPORTED && !serviceState.isLive },
            onDismiss = { titleProfiles = null },
            onStart = { title, audience, recording ->
                val request = BroadcastStartRequest(profileIds, title, audience)
                titleProfiles = null
                if (usesTitle) uiPreferences.lastBroadcastTitle = request.title
                uiPreferences.instagramAudience = audience
                recording?.let { uiPreferences.recordBroadcasts = it }
                profileEditorViewModel.broadcastInstagramAudience = audience
                profileEditorViewModel.broadcastTitle = request.title.takeIf { usesTitle }
                continueStart(request)
            },
        )
    }

    LaunchedEffect(profileEditorViewModel.instagramProducer.publishStatus) {
        if (profileEditorViewModel.instagramProducer.publishStatus == R.string.instagram_end_done) {
            showMessage(uiText(R.string.instagram_end_done))
        }
    }

    InstagramPreparingDialog(
        session = profileEditorViewModel.instagramProducer,
        onShowPage = { profileEditorViewModel.instagramProducer.show(profileEditorViewModel.instagramProducer.captureTarget) },
    ) {
        val target = profileEditorViewModel.state
        val resume = target?.instagramStartRequest
        profileEditorViewModel.instagramProducer.cancelSetup()
        if (resume != null) profileEditorViewModel.close()
    }
    LaunchedEffect(Unit) { profileEditorViewModel.instagramProducer.restoreAccount(context) }
    InstagramProducerAutomation(
        session = profileEditorViewModel.instagramProducer,
        onCaptured = { target, credentials ->
            if (profileEditorViewModel.state === target) {
                val resume = target.instagramStartRequest
                var savedId: String? = null
                val error = updateProfiles(announce = false) {
                    profileStore.save(target.profile?.id, target.profile?.name ?: "Instagram", DestinationKind.INSTAGRAM,
                        credentials.serverUrl, credentials.streamKey).also { updated ->
                        savedId = target.profile?.id ?: updated.profiles.last().id
                    }
                }
                if (error == null) {
                    savedId?.let {
                        profileEditorViewModel.instagramProducer.connected(it)
                        profileEditorViewModel.instagramManualProfiles.remove(it)
                    }
                    profileEditorViewModel.close()
                    showMessage(uiText(R.string.instagram_connected))
                    if (resume != null) goLive(resume)
                }
                else {
                    target.serverUrl = credentials.serverUrl
                    target.streamKey = credentials.streamKey
                    target.instagramManual = true
                    target.editorError = error
                }
            }
        },
    )
    InstagramProducerDialog(
        session = profileEditorViewModel.instagramProducer,
        live = serviceState.liveProfileIds.any { id -> destinations.profiles.any { it.id == id && it.kind == DestinationKind.INSTAGRAM } },
        onDismiss = {
            val resume = profileEditorViewModel.state?.instagramStartRequest
            profileEditorViewModel.instagramProducer.cancelSetup()
            if (resume != null) profileEditorViewModel.close()
        },
        onExternalBrowser = {
            profileEditorViewModel.state?.instagramManual = true
            profileEditorViewModel.instagramBrowser.open(context)?.let { showMessage(it) }
        },
    )

    if (showThemePicker) {
        ThemePickerDialog(
            current = theme,
            onSelect = onThemeChange,
            onDismiss = { showThemePicker = false },
        )
    }

    if (showDelayPicker) {
        StreamDelayDialog(
            current = streamDelay,
            onSelect = { choice ->
                streamDelay = choice
                uiPreferences.streamDelay = choice
            },
            onDismiss = { showDelayPicker = false },
        )
    }

    if (showLanguagePicker && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        LanguagePickerDialog(onDismiss = { showLanguagePicker = false })
    }

    interruptedIds?.let { ids ->
        val colors = BridgeTheme.colors
        val platforms = destinations.profiles.filter { it.id in ids }.map { it.kind.displayName() }.distinct().joinToString(", ")
        AlertDialog(
            onDismissRequest = { interruptedIds = null },
            containerColor = colors.card,
            title = { Text(stringResource(R.string.interrupted_title)) },
            text = { Text(stringResource(R.string.interrupted_message, platforms)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        interruptedIds = null
                        resumeIds = ids
                    },
                ) { Text(stringResource(R.string.interrupted_resume)) }
            },
            dismissButton = {
                TextButton(onClick = { interruptedIds = null }) { Text(stringResource(R.string.interrupted_dismiss)) }
            },
        )
    }

    if (showEndLiveConfirmation) {
        val colors = BridgeTheme.colors
        val ending = endLiveProfileId?.let { id -> destinations.profiles.firstOrNull { it.id == id } }
        val others = serviceState.liveProfileIds.size > 1
        AlertDialog(
            onDismissRequest = { showEndLiveConfirmation = false },
            containerColor = colors.card,
            title = {
                Text(
                    if (ending != null) {
                        stringResource(R.string.end_one_title, ending.kind.displayName())
                    } else {
                        stringResource(R.string.end_all_title)
                    },
                )
            },
            text = {
                Text(
                    when {
                        ending != null ->
                            stringResource(R.string.end_one_message, stringResource(ending.kind.onPlatform)).sentenceStart()
                        serviceState.testVideoName != null ->
                            stringResource(if (others) R.string.end_all_test_video_many else R.string.end_all_test_video)
                        else -> stringResource(if (others) R.string.end_all_drone_many else R.string.end_all_drone)
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showEndLiveConfirmation = false
                        val profileId = endLiveProfileId
                        RelayForegroundService.endLive(context, profileId)
                    },
                ) {
                    Text(stringResource(R.string.end_broadcast), color = colors.dangerText)
                }
            },
            dismissButton = {
                TextButton(onClick = { showEndLiveConfirmation = false }) { Text(stringResource(R.string.keep_streaming)) }
            },
        )
    }
}

@Composable
private fun ThemePickerDialog(current: ThemeChoice, onSelect: (ThemeChoice) -> Unit, onDismiss: () -> Unit) {
    val colors = BridgeTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.card,
        title = { Text(stringResource(R.string.theme)) },
        text = {
            Column(modifier = Modifier.selectableGroup()) {
                ThemeChoice.entries.forEach { choice ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clip(MaterialTheme.shapes.small)
                            .selectable(selected = choice == current, role = Role.RadioButton, onClick = { onSelect(choice) })
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        ThemeSwatch(choice)
                        Text(
                            modifier = Modifier.weight(1f),
                            text = stringResource(choice.label),
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.text,
                        )
                        RadioButton(selected = choice == current, onClick = null)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) }
        },
    )
}

/** How long the video is held before the platforms get it; see [StreamDelay]. */
@Composable
private fun StreamDelayDialog(current: StreamDelay, onSelect: (StreamDelay) -> Unit, onDismiss: () -> Unit) {
    val colors = BridgeTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.card,
        title = { Text(stringResource(R.string.stream_delay)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.stream_delay_explainer),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.muted,
                )
                Column(modifier = Modifier.selectableGroup()) {
                    StreamDelay.entries.forEach { choice ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .clip(MaterialTheme.shapes.small)
                                .selectable(selected = choice == current, role = Role.RadioButton, onClick = { onSelect(choice) })
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Text(
                                modifier = Modifier.weight(1f),
                                text = stringResource(choice.label),
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.text,
                            )
                            RadioButton(selected = choice == current, onClick = null)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) }
        },
    )
}

/** The phone's language or one of the app's; the system applies it at once. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun LanguagePickerDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val colors = BridgeTheme.colors
    // Read again after the system applies a choice and the configuration changes.
    val current = remember(LocalConfiguration.current) { AppLanguageSetting.current(context) }
    val options = listOf<AppLanguage?>(null) + APP_LANGUAGES
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.card,
        title = { Text(stringResource(R.string.language)) },
        text = {
            Column(
                modifier = Modifier
                    .selectableGroup()
                    .verticalScroll(rememberScrollState()),
            ) {
                options.forEach { language ->
                    val selected = language == current
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(MaterialTheme.shapes.small)
                            .selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                onClick = { if (!selected) AppLanguageSetting.set(context, language) },
                            )
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            modifier = Modifier.weight(1f),
                            text = language?.name ?: stringResource(R.string.language_system),
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.text,
                        )
                        RadioButton(selected = selected, onClick = null)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) }
        },
    )
}

/** A small preview of a theme: its background with its accent in the middle. */
@Composable
private fun ThemeSwatch(choice: ThemeChoice) {
    val systemDark = isSystemInDarkTheme()
    val outline = BridgeTheme.colors.border
    Canvas(modifier = Modifier.size(28.dp)) {
        if (choice == ThemeChoice.SYSTEM) {
            val light = paletteFor(ThemeChoice.LIGHT, systemDark = false)
            val dark = paletteFor(ThemeChoice.DARK, systemDark = true)
            drawArc(light.background, startAngle = 90f, sweepAngle = 180f, useCenter = true)
            drawArc(dark.background, startAngle = -90f, sweepAngle = 180f, useCenter = true)
            drawCircle(light.accent, radius = 5.dp.toPx())
        } else {
            val palette = paletteFor(choice, systemDark)
            drawCircle(palette.background)
            drawCircle(palette.accent, radius = 5.dp.toPx(), center = Offset(size.width / 2, size.height / 2))
        }
        drawCircle(outline, style = Stroke(width = 1.dp.toPx()))
    }
}

private val PreviewTwitch = DestinationProfile("2", "Twitch", DestinationKind.TWITCH, "rtmps://live.twitch.tv/app")

private val PreviewProfile = DestinationProfile(
    "1",
    "Instagram",
    DestinationKind.INSTAGRAM,
    "rtmps://edgetee-upload-ist1-2.xx.fbcdn.net:443/rtmp",
)

@Preview(name = "Waiting for the drone", widthDp = 360, heightDp = 760)
@Composable
private fun SetupPreview() {
    DjiLiveBridgeTheme(ThemeChoice.LIGHT) {
        DroneScreen(
            phase = BridgePhase.WAITING_FOR_DRONE,
            serviceState = RelayServiceUiState(isActive = true, snapshot = RelaySnapshot(status = "listening")),
            showPicture = false,
            destinations = DestinationProfiles(listOf(PreviewProfile), listOf(PreviewProfile.id)),
            profileError = null,
            lan = LanAddress("192.168.1.101", LanKind.WIFI),
            pictureFit = PictureFit.AUTO,
            snackbarHostState = remember { SnackbarHostState() },
            onPictureFitChange = {},
            onGoLive = {},
            onEndLive = {},
            onPlatformToggle = {},
            onPlatformEdit = {},
            onEditProfile = {},
            onStartReceiver = {},
            onTestVideo = {},
            onStopTestVideo = {},
            onCopyAddress = {},
            onOpenWifiSettings = {},
            onShowLanguagePicker = {},
            onShowThemePicker = {},
            onShowGuide = {},
        )
    }
}

@Preview(name = "Live", widthDp = 360, heightDp = 760)
@Composable
private fun LivePreview() {
    DjiLiveBridgeTheme(ThemeChoice.LIGHT) {
        DroneScreen(
            phase = BridgePhase.LIVE,
            serviceState = RelayServiceUiState(
                isActive = true,
                snapshot = RelaySnapshot(
                    status = "publishing",
                    bitrateKbps = 6_200.0,
                    videoCodec = "avc1",
                    audioCodec = "mp4a",
                    outputs = listOf(
                        OutputSnapshot(PreviewProfile.id, status = "forwarding", outboundBytes = 184_000_000),
                        OutputSnapshot(PreviewTwitch.id, status = "congested", outboundBytes = 150_000_000),
                    ),
                ),
                liveProfileIds = listOf(PreviewProfile.id, PreviewTwitch.id),
            ),
            showPicture = true,
            destinations = DestinationProfiles(listOf(PreviewProfile, PreviewTwitch), listOf(PreviewProfile.id, PreviewTwitch.id)),
            profileError = null,
            lan = LanAddress("192.168.1.101", LanKind.WIFI),
            pictureFit = PictureFit.WHOLE,
            snackbarHostState = remember { SnackbarHostState() },
            onPictureFitChange = {},
            onGoLive = {},
            onEndLive = {},
            onPlatformToggle = {},
            onPlatformEdit = {},
            onEditProfile = {},
            onStartReceiver = {},
            onTestVideo = {},
            onStopTestVideo = {},
            onCopyAddress = {},
            onOpenWifiSettings = {},
            onShowLanguagePicker = {},
            onShowThemePicker = {},
            onShowGuide = {},
        )
    }
}

/** A saved-platforms failure in the app's words; an unexpected one keeps its technical cause. */
private fun profileErrorText(error: Throwable): UiText = when (error) {
    is DestinationProfileException -> error.text
    else -> withCause(R.string.profile_error_generic, error)
}

/** The background service could not be started or reached. */
private fun serviceStartError(error: Throwable): UiText = withCause(R.string.error_service_start, error)
