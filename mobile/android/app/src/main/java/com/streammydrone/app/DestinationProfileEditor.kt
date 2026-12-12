package com.streammydrone.app

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The stream key screen for one platform. The key stays masked unless the user shows it; the
 * screen itself may be recorded (needed for store review videos).
 */
@Composable
internal fun DestinationProfileEditor(
    state: ProfileEditorState,
    onDismiss: () -> Unit,
    /** [twitch] is the channel when the app fetched the key from Twitch, else null. */
    onSave: (serverUrl: String, streamKey: String, twitch: TwitchConnection?) -> UiText?,
    onDelete: (() -> UiText?)?,
    /** Switches YouTube or Facebook to its connected-account setup. */
    onConnectAccount: (() -> Unit)? = null,
    onOpenInstagram: (() -> Unit)? = null,
    onOpenInstagramBrowser: (() -> Unit)? = null,
    onSignOutInstagram: (() -> Unit)? = null,
    /** The Instagram account this saved platform goes live on, while the phone is signed in to it. */
    instagramAccount: InstagramAccount? = null,
    onChangeInstagramAccount: (() -> Unit)? = null,
) {
    val colors = BridgeTheme.colors
    val focusManager = LocalFocusManager.current
    val keyFocus = remember { FocusRequester() }
    val serverFocus = remember { FocusRequester() }
    val profile = state.profile
    val kind = state.kind
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Twitch hands the app the key itself once the user approves; pasting stays possible.
    val twitch = kind == DestinationKind.TWITCH && twitchConfigured
    val twitchConnecting = state.twitchJob != null

    var serverUrl by state::serverUrl
    var streamKey by state::streamKey
    var keyVisible by state::keyVisible
    var serverExpanded by state::serverExpanded
    var serverTouched by state::serverTouched
    var keyTouched by state::keyTouched
    var editorError by state::editorError
    var showDiscardConfirmation by state::showDiscardConfirmation
    var showDeleteConfirmation by state::showDeleteConfirmation

    val serverError = if (kind == DestinationKind.INSTAGRAM) {
        try { validateInstagramServer(serverUrl); null } catch (_: InstagramSetupException) { stringResource(R.string.instagram_error_server) }
    } else validationMessage { validateServerUrl(serverUrl) }?.asString()
    val keyError = when {
        streamKey.isEmpty() && profile != null -> null
        streamKey.isEmpty() -> stringResource(R.string.key_paste_prompt)
        kind == DestinationKind.INSTAGRAM -> {
            try { validateInstagramKey(streamKey); null } catch (_: InstagramSetupException) { stringResource(R.string.instagram_error_key) }
        }
        else -> validationMessage { validateStreamKey(streamKey) }?.asString()
    }
    val hasChanges = streamKey.isNotEmpty() || !sameServerUrl(serverUrl, state.initialServerUrl)
    // Instagram connected by the app itself: no key to type, one button to connect.
    val automaticInstagram = onOpenInstagram != null && !state.instagramManual
    // Already connected: the account is shown instead of a Connect button.
    val connectedInstagram = if (automaticInstagram) instagramAccount else null

    fun requestDismiss() {
        focusManager.clearFocus()
        if (hasChanges) {
            showDiscardConfirmation = true
        } else {
            state.clearSecret()
            onDismiss()
        }
    }

    fun save() {
        focusManager.clearFocus()
        serverTouched = true
        keyTouched = true
        if (serverError != null) serverExpanded = true
        if (serverError != null || keyError != null) return
        // A key pasted by hand may belong to another channel; keeping the key keeps the channel.
        editorError = onSave(serverUrl, if (kind == DestinationKind.INSTAGRAM) streamKey.trim() else streamKey,
            if (streamKey.isEmpty()) profile?.twitch else null)
        if (editorError == null) state.clearSecret()
    }

    fun connectTwitchAccount() {
        focusManager.clearFocus()
        editorError = null
        state.twitchJob?.cancel()
        state.twitchJob = scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    connectTwitch(TwitchApi(HttpsTwitchTransport()), open = { code ->
                        withContext(Dispatchers.Main) {
                            state.twitchCode = code
                            openInApp(context, code.verificationUri)
                        }
                    })
                }
                // Closes Twitch's page above the app, where Android lets the app come forward by itself.
                runCatching {
                    context.startActivity(Intent(context, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                }
                editorError = onSave(serverUrl, result.key, result.connection)
                if (editorError == null) state.clearSecret()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                editorError = twitchError(error)
            } finally {
                state.twitchJob = null
                state.twitchCode = null
            }
        }
    }

    BackHandler(onBack = ::requestDismiss)
    // Most visits are only for a key, so the keyboard opens straight on it. Platforms without a
    // published address start on the address instead; their field is always shown.
    LaunchedEffect(state) {
        if (kind == DestinationKind.INSTAGRAM || twitch) return@LaunchedEffect
        if (kind.defaultServerUrl == null && serverUrl.isBlank()) serverFocus.requestFocus() else keyFocus.requestFocus()
    }

    Scaffold(
        containerColor = colors.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = ::requestDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.close), tint = colors.muted)
                }
            }
        },
        bottomBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                    )
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (automaticInstagram) {
                    // Both ways in sit together: connect the account, or paste a key by hand.
                    Column(Modifier.widthIn(max = 560.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (connectedInstagram == null) {
                            ConnectButton(DestinationKind.INSTAGRAM, stringResource(R.string.instagram_connect), { onOpenInstagram?.invoke() })
                        }
                        TextButton(onClick = { state.instagramManual = true }) {
                            Text(stringResource(R.string.instagram_manual))
                        }
                        onSignOutInstagram?.let { signOut ->
                            when {
                                state.instagramSignedOut -> Text(
                                    stringResource(R.string.instagram_signed_out),
                                    color = colors.muted,
                                    style = MaterialTheme.typography.bodySmall,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                                )
                                else -> TextButton(onClick = signOut, enabled = !state.instagramSigningOut) {
                                    if (state.instagramSigningOut) {
                                        CircularProgressIndicator(modifier = Modifier.size(14.dp), color = colors.muted, strokeWidth = 2.dp)
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    Text(stringResource(R.string.instagram_sign_out), color = colors.muted)
                                }
                            }
                        }
                    }
                } else if (kind != DestinationKind.INSTAGRAM || state.instagramManual) {
                    PrimaryButton(
                        modifier = Modifier.widthIn(max = 560.dp),
                        text = stringResource(R.string.save),
                        onClick = ::save,
                        enabled = profile == null || hasChanges,
                    )
                }
            }
        },
    ) { contentPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                PlatformTile(kind = kind, size = 64.dp)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        modifier = Modifier.semantics { heading() },
                        text = kind.displayName(),
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        text = stringResource(
                            when {
                                connectedInstagram != null -> R.string.instagram_account_ready
                                automaticInstagram -> R.string.instagram_automatic_setup
                                else -> kind.keyHelp
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.muted,
                        textAlign = TextAlign.Center,
                    )
                }

                if (connectedInstagram != null) {
                    AccountCard(
                        email = "@" + connectedInstagram.username,
                        channel = connectedInstagram.fullName.ifEmpty { null },
                        enabled = !state.instagramSigningOut,
                        onChange = { onChangeInstagramAccount?.invoke() },
                        picture = connectedInstagram.picture,
                        changeLabel = stringResource(R.string.instagram_change_account),
                    )
                } else if (automaticInstagram) InstagramAutomaticSteps()
                if (state.instagramManual && onOpenInstagramBrowser != null) InstagramSetupGuide(onOpenBrowser = onOpenInstagramBrowser)

                val twitchAccount = profile?.twitch
                if (twitch && twitchAccount != null && !twitchConnecting) {
                    // Connected: the channel, and a way to connect another one.
                    AccountCard(
                        email = "twitch.tv/${twitchAccount.login}",
                        channel = twitchAccount.displayName,
                        enabled = true,
                        onChange = ::connectTwitchAccount,
                    )
                } else if (twitch) {
                    BridgeCard(verticalSpacing = 12.dp) {
                        Text(
                            text = stringResource(if (twitchConnecting) R.string.twitch_connect_waiting else R.string.twitch_connection_help),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.muted,
                        )
                        val code = state.twitchCode
                        if (twitchConnecting && code != null && code.userCode.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.twitch_code_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.muted,
                            )
                            Text(
                                text = code.userCode,
                                modifier = Modifier.fillMaxWidth(),
                                style = MaterialTheme.typography.headlineMedium,
                                fontFamily = FontFamily.Monospace,
                                textAlign = TextAlign.Center,
                            )
                            TextButton(onClick = {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(code.verificationUri)))
                                }
                            }) { Text(stringResource(R.string.twitch_open_browser)) }
                        }
                        if (twitchConnecting) {
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), color = colors.muted, strokeWidth = 2.dp)
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = { state.twitchJob?.cancel() }) { Text(stringResource(R.string.cancel)) }
                            }
                        } else {
                            ConnectButton(DestinationKind.TWITCH, stringResource(R.string.twitch_connect), ::connectTwitchAccount)
                        }
                    }
                }

                if (kind != DestinationKind.INSTAGRAM || state.instagramManual) {
                    if (serverExpanded) {
                        OutlinedTextField(
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(serverFocus)
                                .semantics { if (serverTouched && serverError != null) this.error(serverError) },
                            value = serverUrl,
                            onValueChange = {
                                serverUrl = it
                                serverTouched = true
                                editorError = null
                            },
                            label = { Text(stringResource(R.string.server_address)) },
                            trailingIcon = if (kind == DestinationKind.INSTAGRAM) {
                                { IconButton(onClick = { pasteInstagram(context, state, server = true) }) {
                                    Icon(Icons.Rounded.ContentPaste, contentDescription = stringResource(R.string.instagram_paste_server))
                                } }
                            } else null,
                            placeholder = { Text(kind.serverPlaceholder()) },
                            // Addresses read left to right in every language, Arabic included.
                            textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                            singleLine = true,
                            isError = serverTouched && serverError != null,
                            supportingText = if (serverTouched && serverError != null) {
                                { Text(serverError) }
                            } else {
                                null
                            },
                            keyboardOptions = KeyboardOptions(
                                autoCorrectEnabled = false,
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Next,
                            ),
                            keyboardActions = KeyboardActions(onNext = { keyFocus.requestFocus() }),
                            shape = MaterialTheme.shapes.small,
                        )
                    }

                    OutlinedTextField(
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(keyFocus)
                            .semantics { if (keyTouched && keyError != null) this.error(keyError) },
                        value = streamKey,
                        onValueChange = {
                            streamKey = it
                            keyTouched = true
                            editorError = null
                        },
                        label = { Text(stringResource(if (profile == null) R.string.stream_key else R.string.stream_key_new)) },
                        placeholder = {
                            Text(stringResource(if (profile == null) R.string.stream_key_paste_here else R.string.stream_key_keep_hint))
                        },
                        visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                        trailingIcon = {
                            Row {
                                if (kind == DestinationKind.INSTAGRAM) {
                                    IconButton(onClick = { pasteInstagram(context, state, server = false) }) {
                                        Icon(Icons.Rounded.ContentPaste, contentDescription = stringResource(R.string.instagram_paste_key))
                                    }
                                }
                                IconButton(onClick = { keyVisible = !keyVisible }) {
                                    Icon(
                                        imageVector = if (keyVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = stringResource(if (keyVisible) R.string.key_hide else R.string.key_show),
                                    )
                                }
                            }
                        },
                        singleLine = true,
                        isError = keyTouched && keyError != null,
                        supportingText = {
                            Text(
                                when {
                                    keyTouched && keyError != null -> keyError
                                    profile != null -> stringResource(R.string.stream_key_kept)
                                    else -> stringResource(R.string.stream_key_stored_encrypted)
                                },
                            )
                        },
                        keyboardOptions = KeyboardOptions(
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { save() }),
                        shape = MaterialTheme.shapes.small,
                    )

                    if (!serverExpanded) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.server_address),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.muted,
                                )
                                Text(
                                    text = serverUrl,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = colors.muted,
                                )
                            }
                            TextButton(onClick = { serverExpanded = true }) { Text(stringResource(R.string.change)) }
                        }
                    }

                }
                if (onConnectAccount != null) {
                    val facebook = kind == DestinationKind.FACEBOOK
                    BridgeCard(verticalSpacing = 12.dp) {
                        Text(
                            text = stringResource(if (facebook) R.string.facebook_connection_help else R.string.youtube_connection_help),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.muted,
                        )
                        OutlinedButton(
                            onClick = onConnectAccount,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            PlatformTile(kind = kind, size = 20.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(if (facebook) R.string.facebook_connect else R.string.youtube_connect))
                        }
                    }
                }
                editorError?.let { AlertBanner(title = stringResource(R.string.save_failed), message = it.asString()) }
                if (onOpenInstagram != null && state.instagramManual) {
                    // Back to the automatic way.
                    TextButton(onClick = { state.instagramManual = false }) {
                        Text(stringResource(R.string.instagram_connect))
                    }
                }

                if (onDelete != null) {
                    TextButton(
                        onClick = { showDeleteConfirmation = true },
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.dangerText),
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.delete_platform))
                    }
                }
            }
        }
    }

    if (showDiscardConfirmation) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirmation = false },
            containerColor = colors.card,
            title = { Text(stringResource(R.string.discard_title)) },
            text = { Text(stringResource(R.string.discard_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDiscardConfirmation = false
                        state.clearSecret()
                        onDismiss()
                    },
                ) {
                    Text(stringResource(R.string.delete), color = colors.dangerText)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardConfirmation = false }) { Text(stringResource(R.string.go_back)) }
            },
        )
    }

    if (showDeleteConfirmation && profile != null && onDelete != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmation = false },
            containerColor = colors.card,
            title = { Text(stringResource(R.string.delete_platform_title, kind.displayName())) },
            text = { Text(stringResource(R.string.delete_platform_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirmation = false
                        editorError = onDelete()
                    },
                ) {
                    Text(stringResource(R.string.delete), color = colors.dangerText)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmation = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

private inline fun validationMessage(block: () -> Unit): UiText? = try {
    block()
    null
} catch (error: DestinationProfileException) {
    error.text
}
