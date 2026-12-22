package com.streammydrone.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.Job

internal class ProfileEditorViewModel : ViewModel() {
    val instagramBrowser = InstagramBrowser()
    /** Survives this screen while it still broadcasts to Instagram (see keepWhileLive). */
    val instagramProducer = InstagramProducerSession.adoptKept() ?: InstagramProducerSession()
    /** Explicit manual-save fallback is valid for this app session, without a retained WebView. */
    val instagramManualProfiles = mutableSetOf<String>()
    var broadcastTitle: String? = null
    var broadcastInstagramAudience = InstagramAudience.PRACTICE
    var pendingStart: BroadcastStartRequest? = null
    var state by mutableStateOf<ProfileEditorState?>(null)
        private set

    /** Opens the editor for [profile], or for a new destination on [kind] when [profile] is null. */
    fun open(profile: DestinationProfile?, kind: DestinationKind) {
        state?.clearSecret()
        state = ProfileEditorState(profile, profile?.kind ?: kind)
    }

    fun close() {
        state?.clearSecret()
        state = null
    }

    override fun onCleared() {
        if (!instagramProducer.keepWhileLive()) instagramProducer.destroy()
        state?.clearSecret()
        state = null
        super.onCleared()
    }
}

internal class ProfileEditorState(
    val profile: DestinationProfile?,
    val kind: DestinationKind,
) {
    var youtubeSetup by mutableStateOf(kind == DestinationKind.YOUTUBE &&
        (profile?.youtube != null || profile == null && BuildConfig.YOUTUBE_ACCOUNT_CONNECTION))
    var facebookSetup by mutableStateOf(kind == DestinationKind.FACEBOOK &&
        (profile?.facebook != null || profile == null && BuildConfig.FACEBOOK_ACCOUNT_CONNECTION))
    /** Twitch's own connect screen; a key saved by hand keeps the key screen until asked. */
    var twitchSetup by mutableStateOf(kind == DestinationKind.TWITCH && twitchConfigured &&
        (profile?.twitch != null || profile == null))
    /** Kick's own connect screen, the same way. */
    var kickSetup by mutableStateOf(kind == DestinationKind.KICK && kickConfigured &&
        (profile?.kick != null || profile == null))
    var instagramManual by mutableStateOf(false)
    /** Sign out of the Instagram page: shown on the editor itself, the main screen is behind it. */
    var instagramSigningOut by mutableStateOf(false)
    var instagramSignedOut by mutableStateOf(false)
    /** Only a Go live request, never an ordinary connection edit, resumes after capture. */
    var instagramStartRequest: BroadcastStartRequest? = null
    val youtube = YouTubeEditorState(profile?.youtube)
    val facebook = FacebookEditorState(profile?.facebook)
    val initialServerUrl = profile?.serverUrl ?: kind.defaultServerUrl.orEmpty()

    var serverUrl by mutableStateOf(initialServerUrl)
    var streamKey by mutableStateOf("")
    var keyVisible by mutableStateOf(false)

    /** The address stays folded away while it is the platform's published default. */
    var serverExpanded by mutableStateOf(
        kind.defaultServerUrl == null || !sameServerUrl(initialServerUrl, kind.defaultServerUrl),
    )
    var serverTouched by mutableStateOf(false)
    var keyTouched by mutableStateOf(false)
    var editorError by mutableStateOf<UiText?>(null)
    /** Waiting for the user to approve on Twitch's page. */
    var twitchJob by mutableStateOf<Job?>(null)
    /** The code Twitch handed out, for entering on twitch.tv/activate anywhere. */
    var twitchCode by mutableStateOf<TwitchDeviceCode?>(null)
    /** Kick's login is open or its key is being read. */
    var kickBusy by mutableStateOf(false)
    var showDiscardConfirmation by mutableStateOf(false)
    var showDeleteConfirmation by mutableStateOf(false)

    internal fun clearSecret() {
        twitchJob?.cancel()
        instagramStartRequest = null
        youtube.clearSecret()
        streamKey = ""
        keyVisible = false
    }
}

internal fun sameServerUrl(first: String, second: String): Boolean =
    first.trim().trimEnd('/') == second.trim().trimEnd('/')
