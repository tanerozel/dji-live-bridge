package com.streammydrone.app

import android.content.Intent
import androidx.core.net.toUri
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Twitch's own screen, laid out like YouTube's and Facebook's: connect the account, or paste a key
 * by hand. Connecting reads the stream key once and saves it; no Twitch login is kept.
 */
@Composable
internal fun TwitchProfileEditor(
    state: ProfileEditorState,
    onDismiss: () -> Unit,
    onManual: () -> Unit,
    onSave: (serverUrl: String, streamKey: String, twitch: TwitchConnection) -> UiText?,
    onDelete: (() -> UiText?)?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = BridgeTheme.colors
    val account = state.profile?.twitch
    val connecting = state.twitchJob != null
    val code = state.twitchCode

    fun dismiss() {
        state.clearSecret()
        onDismiss()
    }

    fun connect() {
        state.editorError = null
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
                state.editorError = onSave(state.serverUrl, result.key, result.connection)
                if (state.editorError == null) state.clearSecret()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                state.editorError = twitchError(error)
            } finally {
                state.twitchJob = null
                state.twitchCode = null
            }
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
                // Waiting for the approval on Twitch; the bar says the app is still on it.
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
                // Both ways in sit together: connect the account, or paste a key by hand.
                Column(Modifier.widthIn(max = 560.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (account == null || connecting) {
                        ConnectButton(DestinationKind.TWITCH, stringResource(R.string.twitch_connect), ::connect, enabled = !connecting)
                    }
                    if (connecting) {
                        TextButton(onClick = { state.twitchJob?.cancel() }) { Text(stringResource(R.string.cancel)) }
                    } else {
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
                PlatformHeader(DestinationKind.TWITCH, "Twitch", stringResource(R.string.twitch_connection_help),
                    stringResource(R.string.platform_settings_subtitle), compact = account != null && !connecting)
                when {
                    connecting -> BridgeCard(verticalSpacing = 12.dp) {
                        Text(
                            text = stringResource(R.string.twitch_connect_waiting),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.text,
                        )
                        if (code != null && code.userCode.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.twitch_code_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.muted,
                            )
                            Text(
                                text = code.userCode,
                                modifier = Modifier.fillMaxWidth(),
                                style = MaterialTheme.typography.headlineMedium.copy(textDirection = TextDirection.Ltr),
                                fontFamily = FontFamily.Monospace,
                                textAlign = TextAlign.Center,
                            )
                            TextButton(
                                onClick = {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, code.verificationUri.toUri()))
                                    }
                                },
                                modifier = Modifier.align(Alignment.CenterHorizontally),
                            ) { Text(stringResource(R.string.twitch_open_browser)) }
                        }
                    }
                    account != null -> AccountCard(
                        email = "twitch.tv/${account.login}",
                        channel = account.displayName,
                        enabled = true,
                        onChange = ::connect,
                    )
                    else -> BridgeCard(verticalSpacing = 14.dp) {
                        SectionHeader(title = stringResource(R.string.how_it_works))
                        NumberedSteps(
                            listOf(
                                stringResource(R.string.twitch_step_account),
                                stringResource(R.string.twitch_step_key),
                                stringResource(R.string.twitch_auto_hint),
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
            title = { Text(stringResource(R.string.delete_platform_title, "Twitch")) },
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
