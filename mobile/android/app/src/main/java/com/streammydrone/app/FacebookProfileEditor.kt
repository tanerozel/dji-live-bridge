package com.streammydrone.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Kept by the activity ViewModel; the access token stays in the encrypted login store. */
internal class FacebookEditorState(connection: FacebookConnection?) {
    var user by mutableStateOf(connection?.let { FacebookUser(it.userId, it.userName) })
    var pages by mutableStateOf(connection?.takeIf { it.page }?.let { listOf(FacebookPage(it.targetId, it.targetName)) }.orEmpty())
    var targetId by mutableStateOf(connection?.targetId)
    /** Only a fallback for the first broadcast's title: Go live asks for the title every time. */
    val title = connection?.title ?: "Stream My Drone"
    /** Who can watch on the profile; a Page is always public. */
    // A new connection, or one that streamed to a Page, starts public.
    var privacy by mutableStateOf<String?>(connection?.takeIf { !it.page }?.privacy ?: FacebookPrivacy.EVERYONE.apiValue)
    var busy by mutableStateOf(false)
    var error by mutableStateOf<UiText?>(null)
    var touched by mutableStateOf(false)
    var confirmDisconnect by mutableStateOf(false)
    var confirmDiscard by mutableStateOf(false)
    var pagesRefreshed = false
}

@Composable
internal fun FacebookProfileEditor(
    state: ProfileEditorState,
    onDismiss: () -> Unit,
    onManual: () -> Unit,
    onSave: (FacebookConnection) -> UiText?,
    onDelete: (() -> UiText?)?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val editor = state.facebook
    val original = state.profile?.facebook
    val colors = BridgeTheme.colors

    fun dismiss() {
        if (editor.busy) return
        if (editor.touched) editor.confirmDiscard = true else onDismiss()
    }

    /** Lists the Pages the logged-in user may publish to. */
    fun showPages(user: FacebookUser, login: FacebookLogin, userChosen: Boolean) {
        editor.busy = true
        scope.launch {
            try {
                val canListPages = "pages_show_list" in login.scopes
                val canPublishPages = facebookLoginAllows(login, page = true)
                val pages = withContext(Dispatchers.IO) {
                    if (canListPages) FacebookApi(GraphFacebookTransport()).pages(login.token) else emptyList()
                }
                editor.user = user
                editor.pages = pages
                // Listing and publishing need different permissions. Never silently turn a
                // partial Page grant into a profile-only connection; saving still checks all grants.
                editor.error = if (canPublishPages) null else uiText(R.string.facebook_error_auth)
                editor.targetId = editor.targetId?.takeIf { id -> id == user.id || pages.any { it.id == id } } ?: user.id
                if (userChosen) editor.touched = true
            } catch (error: Exception) {
                editor.error = facebookError(error)
            } finally {
                editor.busy = false
            }
        }
    }

    // Facebook's redirect arrives through FacebookRedirectActivity while the Custom Tab closes.
    // Taking it clears FacebookLoginFlow.callback, which restarts this effect, so the login is
    // finished in the screen's own scope rather than in the effect.
    val callback = FacebookLoginFlow.callback
    LaunchedEffect(callback) {
        if (callback == null) return@LaunchedEffect
        val (state, url) = FacebookLoginFlow.finish() ?: return@LaunchedEffect
        scope.launch {
            try {
                val (user, login) = withContext(Dispatchers.IO) { completeFacebookLogin(context, url!!, state) }
                showPages(user, login, userChosen = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                editor.error = facebookError(error)
                editor.busy = false
            }
        }
    }

    // Back on screen with no redirect: the user closed the tab or Facebook never sent one back.
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(1_000)
            if (FacebookLoginFlow.pendingState != null && FacebookLoginFlow.callback == null) {
                FacebookLoginFlow.finish()
                editor.error = uiText(R.string.facebook_login_incomplete)
                editor.busy = false
            }
        }
    }

    // An existing connection lists its Pages again while the same Facebook user is logged in.
    LaunchedEffect(editor) {
        if (editor.pagesRefreshed || original == null) return@LaunchedEffect
        editor.pagesRefreshed = true
        val login = withContext(Dispatchers.IO) { currentFacebookLogin(context) }?.takeIf { it.userId == original.userId } ?: return@LaunchedEffect
        showPages(FacebookUser(original.userId, original.userName), login, userChosen = false)
    }

    fun connect() {
        if (editor.busy) return
        editor.error = null
        if (!facebookConfigured) {
            editor.error = uiText(R.string.facebook_error_setup)
            return
        }
        editor.busy = true
        if (!FacebookLoginFlow.start(context)) {
            editor.error = uiText(R.string.facebook_error_auth)
            editor.busy = false
        }
    }

    fun save() {
        val user = editor.user ?: return
        val page = editor.pages.firstOrNull { it.id == editor.targetId }
        if (page == null && editor.targetId != user.id) return
        val privacy = if (page != null) FacebookPrivacy.EVERYONE.apiValue else editor.privacy ?: return
        val title = try { validateBroadcastTitle(editor.title) } catch (error: Exception) {
            editor.error = facebookError(error)
            return
        }
        // Facebook must have granted what this target needs; a declined permission asks again.
        val login = currentFacebookLogin(context)
        if (login == null || login.userId != user.id || !facebookLoginAllows(login, page != null)) {
            editor.error = uiText(R.string.facebook_error_auth)
            return
        }
        editor.error = onSave(FacebookConnection(user.id, user.name, page?.id ?: user.id, page?.name ?: user.name, page != null, title, privacy))
    }

    BackHandler(onBack = ::dismiss)
    val user = editor.user
    val onPage = user != null && editor.targetId != user.id
    val accent = platformAccent(DestinationKind.FACEBOOK)
    Scaffold(
        containerColor = colors.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
                Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = ::dismiss, enabled = !editor.busy) {
                        Icon(Icons.Rounded.Close, stringResource(R.string.close), tint = colors.muted)
                    }
                }
                // Talking to Facebook can take a moment; the bar says the tap was taken.
                if (editor.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accent, trackColor = colors.field)
            }
        },
        bottomBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (user != null) {
                    PrimaryButton(
                        modifier = Modifier.widthIn(max = 560.dp),
                        text = stringResource(R.string.save),
                        onClick = ::save,
                        enabled = !editor.busy && (onPage || editor.privacy != null),
                        icon = Icons.Outlined.Sensors,
                        containerColor = accent.fill,
                        contentColor = accent.onFill,
                    )
                } else {
                    // Both ways in sit together: connect the account, or paste a key by hand.
                    Column(Modifier.widthIn(max = 560.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        ConnectButton(DestinationKind.FACEBOOK, stringResource(R.string.facebook_connect), ::connect, enabled = !editor.busy)
                        if (original == null) {
                            TextButton(onClick = onManual, enabled = !editor.busy) {
                                Text(stringResource(R.string.youtube_manual))
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                PlatformHeader(DestinationKind.FACEBOOK, "Facebook", stringResource(R.string.facebook_connection_help),
                    stringResource(R.string.platform_settings_subtitle), compact = user != null)
                if (user != null) {
                    AccountCard(email = user.name, channel = null, enabled = !editor.busy, onChange = ::connect)
                    SettingsBlock(Icons.Outlined.AccountCircle, stringResource(R.string.facebook_target)) {
                        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ChoiceRow(user.name, stringResource(R.string.facebook_target_profile), editor.targetId == user.id, !editor.busy) {
                                editor.targetId = user.id; editor.touched = true
                            }
                            editor.pages.forEach { page ->
                                ChoiceRow(page.name, stringResource(R.string.facebook_target_page), editor.targetId == page.id, !editor.busy) {
                                    editor.targetId = page.id; editor.touched = true
                                }
                            }
                        }
                    }
                    SectionDivider()
                    val privacy = FacebookPrivacy.entries.firstOrNull { it.apiValue == editor.privacy }
                    // The line under the title says what the current choice means; a Page is always public.
                    val privacyHint = if (onPage) stringResource(R.string.facebook_page_public_hint) else privacy?.let { stringResource(it.hint) }
                    SettingsBlock(Icons.Outlined.Visibility, stringResource(R.string.facebook_privacy), privacyHint) {
                        if (!onPage) {
                            SegmentedChoice(FacebookPrivacy.entries, privacy, !editor.busy, accent, label = { stringResource(it.label) }, icon = { it.icon }) {
                                editor.privacy = it.apiValue; editor.touched = true
                            }
                        }
                    }
                } else {
                    BridgeCard(verticalSpacing = 14.dp) {
                        SectionHeader(title = stringResource(R.string.how_it_works))
                        NumberedSteps(
                            listOf(
                                stringResource(R.string.facebook_step_account),
                                stringResource(R.string.facebook_step_prepare),
                                stringResource(R.string.facebook_auto_hint),
                            ),
                        )
                    }
                }
                editor.error?.let { AlertBanner(title = it.asString()) }
                if (original != null && onDelete != null) {
                    SectionDivider()
                    TextButton(
                        onClick = { editor.confirmDisconnect = true },
                        enabled = !editor.busy,
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.dangerText),
                    ) {
                        Icon(Icons.Outlined.LinkOff, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.facebook_disconnect))
                    }
                }
            }
        }
    }
    if (editor.confirmDiscard) {
        AlertDialog(onDismissRequest = { editor.confirmDiscard = false },
            title = { Text(stringResource(R.string.discard_title)) },
            text = { Text(stringResource(R.string.discard_message)) },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
            dismissButton = { TextButton(onClick = { editor.confirmDiscard = false }) { Text(stringResource(R.string.cancel)) } })
    }
    if (editor.confirmDisconnect && original != null && onDelete != null) {
        AlertDialog(onDismissRequest = { editor.confirmDisconnect = false },
            title = { Text(stringResource(R.string.facebook_disconnect)) },
            text = { Text(stringResource(R.string.facebook_disconnect_message)) },
            confirmButton = {
                TextButton(onClick = {
                    editor.confirmDisconnect = false
                    editor.busy = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                finishOrForgetFacebookSession(context, state.profile.id)
                                revokeFacebookAccess(context)
                            }
                            editor.error = onDelete()
                        } catch (error: Exception) {
                            editor.error = facebookError(error)
                        } finally { editor.busy = false }
                    }
                }) { Text(stringResource(R.string.facebook_disconnect)) }
            },
            dismissButton = { TextButton(onClick = { editor.confirmDisconnect = false }) { Text(stringResource(R.string.cancel)) } })
    }
}

private val FacebookPrivacy.label get() = when (this) {
    FacebookPrivacy.SELF -> R.string.facebook_only_me
    FacebookPrivacy.ALL_FRIENDS -> R.string.facebook_friends
    FacebookPrivacy.EVERYONE -> R.string.facebook_public
}

private val FacebookPrivacy.hint get() = when (this) {
    FacebookPrivacy.SELF -> R.string.facebook_only_me_hint
    FacebookPrivacy.ALL_FRIENDS -> R.string.facebook_friends_hint
    FacebookPrivacy.EVERYONE -> R.string.facebook_public_hint
}

private val FacebookPrivacy.icon get() = when (this) {
    FacebookPrivacy.SELF -> Icons.Outlined.Lock
    FacebookPrivacy.ALL_FRIENDS -> Icons.Outlined.People
    FacebookPrivacy.EVERYONE -> Icons.Outlined.Public
}
