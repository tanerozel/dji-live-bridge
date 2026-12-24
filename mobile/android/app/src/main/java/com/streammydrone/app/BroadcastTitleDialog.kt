package com.streammydrone.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * The last step before going live: where the broadcast goes, its title when a platform takes one
 * from the app and, for Instagram, who sees it. Dark like the camera screen it opens over, with the one big orange button.
 */
@Composable
internal fun BroadcastTitleDialog(
    initialTitle: String,
    /** Whether any of the platforms gets its title from the app; without one there is no field for it. */
    usesTitle: Boolean,
    /** The platforms that keep their own title, whatever is written here. */
    untitled: List<DestinationKind>,
    /** The platforms this broadcast goes to, in the order they are shown on the screen. */
    platforms: List<DestinationKind> = emptyList(),
    hasInstagram: Boolean = false,
    initialAudience: InstagramAudience = InstagramAudience.PRACTICE,
    /** Whether the last broadcast was recorded; null when there is nothing to choose. */
    initialRecording: Boolean? = null,
    onDismiss: () -> Unit,
    onStart: (String, InstagramAudience, Boolean?) -> Unit,
) {
    var draft by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initialTitle, TextRange(0, initialTitle.length)))
    }
    var audienceName by rememberSaveable { mutableStateOf(initialAudience.name) }
    val audience = InstagramAudience.fromStorage(audienceName)
    var recording by rememberSaveable { mutableStateOf(initialRecording) }
    var touched by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val title = runCatching { validateBroadcastTitle(draft.text) }.getOrNull()
    fun submit() { title?.let { onStart(it, audience, recording) } }
    // Sideways the keyboard leaves room for one row only: the field with the button beside it.
    val short = LocalConfiguration.current.screenHeightDp < SHORT_SCREEN_DP
    val titleField: @Composable (Modifier) -> Unit = { modifier ->
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it; touched = true },
            modifier = modifier.focusRequester(focus),
            label = { Text(stringResource(R.string.broadcast_title)) },
            singleLine = true,
            isError = touched && title == null,
            supportingText = {
                if (touched && title == null) Text(stringResource(R.string.broadcast_title_error))
                else Text("${draft.text.codePointCount(0, draft.text.length)}/100")
            },
            trailingIcon = {
                if (draft.text.isNotEmpty()) IconButton(onClick = {
                    draft = TextFieldValue(""); touched = true; focus.requestFocus()
                }) { Icon(Icons.Rounded.Close, stringResource(R.string.broadcast_title_clear)) }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            shape = RoundedCornerShape(14.dp),
            colors = liveFieldColors(),
        )
    }
    LiveDialog(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = if (short) 14.dp else 22.dp, bottom = if (short) 8.dp else 18.dp),
            verticalArrangement = Arrangement.spacedBy(if (short) 10.dp else 18.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(if (short) 4.dp else 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.go_live),
                        style = if (short) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                        color = Color.White,
                        modifier = Modifier.weight(1f).semantics { heading() },
                    )
                    // The place of Cancel is taken by the field.
                    if (short && usesTitle) IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, stringResource(R.string.cancel), tint = Color.White.copy(alpha = 0.8f))
                    }
                }
                if (platforms.isNotEmpty()) PlatformChips(platforms)
            }
            if (usesTitle && !short) titleField(Modifier.fillMaxWidth())
            if (usesTitle && untitled.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.broadcast_title_not_used, untitled.map { it.displayName() }.joinToString()),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.6f),
                )
            }
            if (hasInstagram) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.instagram_audience),
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White.copy(alpha = 0.7f),
                    )
                    Column(modifier = Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        InstagramAudience.entries.forEach { choice ->
                            LiveChoice(
                                label = stringResource(choice.label),
                                hint = stringResource(choice.hint),
                                selected = choice == audience,
                                onSelect = { audienceName = choice.name },
                            )
                        }
                    }
                }
            }
            recording?.let { on -> RecordingSwitch(on = on, onChange = { recording = it }) }
        }
        // Outside what scrolls, so the keyboard never covers them.
        val goLive: @Composable (Modifier) -> Unit = { modifier ->
            LiveButton(
                text = stringResource(R.string.go_live),
                icon = Icons.Rounded.Sensors,
                enabled = title != null,
                onClick = ::submit,
                modifier = modifier,
            )
        }
        if (short) {
            Row(
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
                verticalAlignment = if (usesTitle) Alignment.Top else Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (usesTitle) {
                    titleField(Modifier.weight(1.3f))
                    // Level with the field, whose outline starts under its label.
                    goLive(Modifier.weight(1f).padding(top = 10.dp))
                } else {
                    Box(modifier = Modifier.weight(1f)) { LiveTextButton(text = stringResource(R.string.cancel), onClick = onDismiss) }
                    goLive(Modifier.weight(2f))
                }
            }
        } else {
            Column(
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                goLive(Modifier)
                LiveTextButton(text = stringResource(R.string.cancel), onClick = onDismiss)
            }
        }
    }
    // Sideways the keyboard would hide the rest at once; there it opens when the field is tapped.
    LaunchedEffect(Unit) { if (usesTitle && !short) focus.requestFocus() }
}

private const val SHORT_SCREEN_DP = 480

/** Whether this broadcast is saved on the phone too. */
@Composable
private fun RecordingSwitch(on: Boolean, onChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val lowSpace = remember { BroadcastRecorder.lowSpace(context) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = on, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.record_broadcast), style = MaterialTheme.typography.titleSmall, color = Color.White)
            if (on && lowSpace) {
                Text(stringResource(R.string.record_low_space), style = MaterialTheme.typography.bodySmall, color = WarningColor)
            }
        }
        MiniSwitch(checked = on)
    }
}

/** The platforms a broadcast goes to, as small labelled tiles. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlatformChips(platforms: List<DestinationKind>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        platforms.forEach { kind ->
            Row(
                modifier = Modifier
                    .background(Color.White.copy(alpha = 0.07f), CircleShape)
                    .border(1.dp, Color.White.copy(alpha = 0.1f), CircleShape)
                    .padding(start = 4.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PlatformTile(kind = kind, size = 20.dp)
                Text(kind.displayName(), style = MaterialTheme.typography.labelMedium, color = Color.White)
            }
        }
    }
}

/**
 * A dialog over the camera screen: always dark, whatever theme the rest of the app uses. It lays
 * itself out in the whole window, because Android's own dialog window does not get smaller for the
 * keyboard, which then covers the buttons.
 */
@Composable
internal fun LiveDialog(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        DjiLiveBridgeTheme(ThemeChoice.DARK) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(onDismiss) { detectTapGestures { onDismiss() } }
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 24.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    // Its own taps stay with it; those around it close the dialog.
                    modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth().pointerInput(Unit) { detectTapGestures {} },
                    shape = RoundedCornerShape(28.dp),
                    color = SheetColor,
                    contentColor = Color.White,
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
                ) {
                    Column(content = content)
                }
            }
        }
    }
}

/** One choice in a list of them, with a line under its name saying what it means. */
@Composable
internal fun LiveChoice(label: String, hint: String?, selected: Boolean, onSelect: () -> Unit, enabled: Boolean = true) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) GoLiveStart.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.04f))
            .border(1.dp, if (selected) GoLiveStart.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.12f), shape)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .alpha(if (enabled) 1f else 0.5f)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
            colors = RadioButtonDefaults.colors(selectedColor = GoLiveStart, unselectedColor = Color.White.copy(alpha = 0.5f)),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.titleSmall, color = Color.White)
            hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.65f)) }
        }
    }
}

/** The orange button of the camera screen, full width; its text shrinks to fit any language. */
@Composable
internal fun LiveButton(text: String, icon: ImageVector?, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(CircleShape)
            .background(Brush.horizontalGradient(listOf(GoLiveStart, GoLiveEnd)))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        icon?.let {
            Icon(it, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
        }
        BasicText(
            text = text,
            style = TextStyle(color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = 16.sp),
        )
    }
}

@Composable
internal fun LiveTextButton(text: String, onClick: () -> Unit, color: Color = Color.White.copy(alpha = 0.8f)) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(text, color = color, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
internal fun liveFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = GoLiveStart,
    focusedLabelColor = GoLiveStart,
    cursorColor = GoLiveStart,
    unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
)
