package com.streammydrone.app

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Kick's own screen, laid out like Twitch's: connect the account, or paste a key by hand.
 * Connecting opens Kick's login in a Custom Tab, reads the stream key once and saves it; no Kick
 * login is kept.
 */
@Composable
internal fun KickProfileEditor(
    state: ProfileEditorState,
    onDismiss: () -> Unit,
    onManual: () -> Unit,
    onSave: (serverUrl: String, streamKey: String, kick: KickConnection) -> UiText?,
    onDelete: (() -> UiText?)?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = BridgeTheme.colors
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val account = state.profile?.kick
    val connecting = state.kickBusy

    fun dismiss() {
        KickLoginFlow.finish()
        state.kickBusy = false
        state.clearSecret()
        onDismiss()
    }

    // Kick's redirect came back: trade its code for the key. Taking it clears the callback, which
    // restarts this effect, so the work runs in the screen's own scope.
    val callback = KickLoginFlow.callback
    LaunchedEffect(callback) {
        if (callback == null) return@LaunchedEffect
        val (login, url) = KickLoginFlow.finish() ?: return@LaunchedEffect
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { connectKick(KickApi(HttpsKickTransport()), login, url!!) }
                state.editorError = onSave(result.serverUrl, result.key, result.connection)
                if (state.editorError == null) state.clearSecret()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                state.editorError = kickError(error)
            } finally {
                state.kickBusy = false
            }
        }
    }
    // Back in the app without a redirect: the login was closed or abandoned.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(1_000)
            if (KickLoginFlow.pending != null && KickLoginFlow.callback == null) {
                KickLoginFlow.finish()
                state.kickBusy = false
            }
        }
    }

    fun connect() {
        if (state.kickBusy) return
        state.editorError = null
        if (!kickConfigured) {
            state.editorError = kickError(KickException(KickFailure.SETUP))
            return
        }
        state.kickBusy = true
        if (!KickLoginFlow.start(context)) {
            state.kickBusy = false
            state.editorError = kickError(KickException(KickFailure.SETUP))
        }
    }

    BackHandler(onBack = ::dismiss)
    Scaffold(
        containerColor = colors.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
                Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = ::dismiss) {
                        Icon(Icons.Rounded.Close, stringResource(R.string.close), tint = colors.muted)
                    }
                }
                if (connecting) LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accent, trackColor = colors.field)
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
                Column(Modifier.widthIn(max = 560.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (account == null || connecting) {
                        ConnectButton(DestinationKind.KICK, stringResource(R.string.kick_connect), ::connect, enabled = !connecting)
                    }
                    if (!connecting) {
                        TextButton(onClick = onManual) { Text(stringResource(R.string.youtube_manual)) }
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
                PlatformHeader(DestinationKind.KICK, "Kick", stringResource(R.string.kick_connection_help),
                    stringResource(R.string.platform_settings_subtitle), compact = account != null && !connecting)
                when {
                    connecting -> BridgeCard(verticalSpacing = 12.dp) {
                        Text(
                            text = stringResource(R.string.kick_connect_waiting),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.text,
                        )
                    }
                    account != null -> AccountCard(
                        email = "kick.com/${account.slug}",
                        channel = account.username,
                        enabled = true,
                        onChange = ::connect,
                    )
                    else -> BridgeCard(verticalSpacing = 14.dp) {
                        SectionHeader(title = stringResource(R.string.how_it_works))
                        NumberedSteps(
                            listOf(
                                stringResource(R.string.kick_step_account),
                                stringResource(R.string.kick_step_key),
                                stringResource(R.string.kick_auto_hint),
                            ),
                        )
                    }
                }
                state.editorError?.let { AlertBanner(title = stringResource(R.string.save_failed), message = it.asString()) }
                if (state.profile != null && onDelete != null && !connecting) {
                    SectionDivider()
                    TextButton(
                        onClick = { state.showDeleteConfirmation = true },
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
    if (state.showDeleteConfirmation && state.profile != null && onDelete != null) {
        AlertDialog(
            onDismissRequest = { state.showDeleteConfirmation = false },
            containerColor = colors.card,
            title = { Text(stringResource(R.string.delete_platform_title, "Kick")) },
            text = { Text(stringResource(R.string.delete_platform_message)) },
            confirmButton = {
                TextButton(onClick = {
                    state.showDeleteConfirmation = false
                    state.editorError = onDelete()
                }) { Text(stringResource(R.string.delete), color = colors.dangerText) }
            },
            dismissButton = {
                TextButton(onClick = { state.showDeleteConfirmation = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}
