package com.streammydrone.app.osmo

import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.streammydrone.app.AlertBanner
import com.streammydrone.app.BridgeTheme
import com.streammydrone.app.GoLiveStart
import com.streammydrone.app.PanelButton
import com.streammydrone.app.PanelText
import com.streammydrone.app.PlatformAccent
import com.streammydrone.app.PrimaryButton
import com.streammydrone.app.R
import com.streammydrone.app.ReadyColor
import com.streammydrone.app.SegmentedChoice
import com.streammydrone.app.TipBox
import com.streammydrone.app.WarningColor

/** Dark text on the app's orange. */
private val OnOrange = Color(0xFF1C0B00)

/** Under the drone's address: the way in for people with a DJI Osmo camera instead of a drone. */
@Composable
internal fun OsmoOffer(osmo: OsmoCamera, onSetup: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color.White.copy(alpha = 0.08f))
            .border(1.dp, Color.White.copy(alpha = 0.12f), shape)
            .clickable(role = Role.Button) { if (osmo.settings == null) onSetup() else osmo.select(true) }
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Rounded.Videocam, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.osmo_connect),
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.osmo_no_mimo),
                color = Color.White.copy(alpha = 0.7f),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Icon(
            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.7f),
            modifier = Modifier.size(18.dp),
        )
    }
}

/** The connect card for a saved camera: start it, watch it start, or read what went wrong. */
@Composable
internal fun OsmoPanel(osmo: OsmoCamera, settings: OsmoSettings, onSetup: () -> Unit, onShareReport: () -> Unit) {
    val state = osmo.state
    val step = osmo.step
    val start = rememberWithPermission(osmo::start)
    // The full width keeps the card from changing size with every state.
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Rounded.Videocam, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
        Text(
            text = settings.displayName,
            color = Color.White,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
    }
    when {
        step != null -> {
            OsmoSteps(step)
            if (osmo.needsApproval) IconText(Icons.Rounded.TouchApp, stringResource(R.string.osmo_approve_now))
            PanelButton(stringResource(R.string.cancel), Icons.Rounded.Close, osmo::stop)
        }
        state == OsmoState.Stopping -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
            PanelText(stringResource(R.string.osmo_stopping))
        }
        state is OsmoState.Failed -> {
            val failure = state.failure
            IconText(Icons.Rounded.WarningAmber, stringResource(failure.text))
            FixButton(failure, onAllowed = osmo::start)
            if (failure.concernsNetwork) PanelButton(stringResource(R.string.osmo_change), Icons.Rounded.Wifi, onSetup)
            PanelButton(stringResource(R.string.share_report), Icons.Rounded.Share, onShareReport)
            OrangeButton(stringResource(R.string.retry), Icons.Rounded.Refresh, onClick = start)
            if (!failure.concernsNetwork) OtherChoices(osmo, onSetup)
        }
        else -> {
            val network = stringResource(if (settings.network == OsmoNetwork.HOTSPOT) R.string.osmo_network_hotspot else R.string.osmo_network_wifi)
            PanelText("$network: ${settings.ssid}\n${settings.quality.label}")
            OrangeButton(stringResource(R.string.osmo_start), Icons.Rounded.Videocam, onClick = start)
            OtherChoices(osmo, onSetup)
        }
    }
}

@Composable
private fun OtherChoices(osmo: OsmoCamera, onSetup: () -> Unit) {
    PanelButton(stringResource(R.string.osmo_change), Icons.Rounded.Tune, onSetup)
    PanelButton(stringResource(R.string.osmo_use_drone), Icons.Rounded.SwapHoriz) { osmo.select(false) }
}

@Composable
private fun OrangeButton(text: String, icon: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) =
    PrimaryButton(text = text, icon = icon, enabled = enabled, containerColor = GoLiveStart, contentColor = OnOrange, onClick = onClick)

@Composable
private fun IconText(icon: ImageVector, text: String) {
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = WarningColor, modifier = Modifier.size(18.dp))
        PanelText(text)
    }
}

@Composable
private fun OsmoSteps(current: OsmoStep) {
    Column(modifier = Modifier.padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OsmoStep.entries.forEach { step ->
            Row(
                modifier = Modifier.semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(modifier = Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                    when {
                        step < current -> Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = ReadyColor)
                        step == current -> CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                        else -> Icon(Icons.Rounded.RadioButtonUnchecked, contentDescription = null, tint = Color.White.copy(alpha = 0.4f))
                    }
                }
                PanelText(stringResource(step.label), color = Color.White.copy(alpha = if (step <= current) 0.9f else 0.55f))
            }
        }
    }
}

/** Choosing the camera and the network it joins; saving starts the camera. */
@Composable
internal fun OsmoSetup(osmo: OsmoCamera, onDone: () -> Unit) {
    // A saved camera opens on its settings; another one can be chosen from there.
    var picked by remember { mutableStateOf(osmo.settings?.camera) }
    val camera = picked
    if (camera == null) {
        OsmoFinder(osmo, onPick = { picked = it })
    } else {
        OsmoNetworkForm(osmo, camera, onOtherCamera = { picked = null }, onDone = onDone)
    }
}

@Composable
private fun Title(text: String) = Text(
    text = text,
    style = MaterialTheme.typography.titleLarge,
    modifier = Modifier.semantics { heading() },
)

@Composable
private fun OsmoFinder(osmo: OsmoCamera, onPick: (OsmoFound) -> Unit) {
    val colors = BridgeTheme.colors
    val search = rememberWithPermission(osmo::startScan)
    DisposableEffect(Unit) {
        search()
        onDispose { osmo.stopScan() }
    }
    Title(stringResource(R.string.osmo_pick_title))
    Text(stringResource(R.string.osmo_pick_help), style = MaterialTheme.typography.bodyMedium, color = colors.muted)
    osmo.found.forEach { camera ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .background(colors.field)
                .clickable(role = Role.Button) { onPick(camera) }
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Rounded.Videocam, contentDescription = null, tint = colors.text)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = camera.model.displayName ?: stringResource(R.string.osmo_unknown_camera),
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.text,
                )
                if (camera.name.isNotEmpty()) {
                    Text(camera.name, style = MaterialTheme.typography.bodySmall, color = colors.muted)
                }
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = colors.muted)
        }
    }
    val failure = osmo.scanFailure
    if (failure != null) {
        AlertBanner(title = stringResource(failure.text))
        FixButton(failure, onAllowed = osmo::startScan)
    } else {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), color = colors.muted, strokeWidth = 2.dp)
            Text(stringResource(R.string.osmo_searching), style = MaterialTheme.typography.bodyMedium, color = colors.muted)
        }
    }
    TipBox(stringResource(R.string.osmo_experimental), icon = Icons.Rounded.Science)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OsmoNetworkForm(osmo: OsmoCamera, camera: OsmoFound, onOtherCamera: () -> Unit, onDone: () -> Unit) {
    val colors = BridgeTheme.colors
    val context = LocalContext.current
    val saved = osmo.settings
    // Another camera joins the same networks as the one before it. In the field there is no Wi-Fi:
    // the phone's own hotspot is then the way.
    var settings by remember(camera) {
        mutableStateOf(
            saved?.copy(camera = camera)
                ?: OsmoSettings(camera, if (osmo.isOn(OsmoNetwork.WIFI)) OsmoNetwork.WIFI else OsmoNetwork.HOTSPOT),
        )
    }
    var password by remember(settings.network) { mutableStateOf(osmo.savedPassword(settings.network)) }
    var passwordVisible by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    val hotspot = settings.network == OsmoNetwork.HOTSPOT

    Title(settings.displayName)
    Text(stringResource(R.string.osmo_network_title), style = MaterialTheme.typography.titleSmall)
    SegmentedChoice(
        options = OsmoNetwork.entries,
        selected = settings.network,
        enabled = true,
        accent = PlatformAccent(colors.text, colors.background),
        label = { stringResource(if (it == OsmoNetwork.HOTSPOT) R.string.osmo_network_hotspot else R.string.osmo_network_wifi) },
        icon = { if (it == OsmoNetwork.HOTSPOT) Icons.Rounded.WifiTethering else Icons.Rounded.Wifi },
        onSelect = { settings = settings.copy(network = it) },
    )
    Text(
        text = stringResource(if (hotspot) R.string.osmo_network_hotspot_help else R.string.osmo_network_wifi_help),
        style = MaterialTheme.typography.bodySmall,
        color = colors.muted,
    )
    if (hotspot) {
        PanelButton(stringResource(R.string.osmo_hotspot_settings), Icons.Rounded.Settings) { openHotspotSettings(context) }
    }
    OutlinedTextField(
        modifier = Modifier.fillMaxWidth(),
        value = settings.ssid,
        onValueChange = { settings = settings.withSsid(it) },
        label = { Text(stringResource(R.string.osmo_ssid)) },
        textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            imeAction = ImeAction.Next,
        ),
        shape = MaterialTheme.shapes.small,
    )
    val passwordValid = osmoPasswordValid(password)
    OutlinedTextField(
        modifier = Modifier.fillMaxWidth(),
        value = password,
        onValueChange = { password = it },
        label = { Text(stringResource(R.string.osmo_password)) },
        textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
        singleLine = true,
        isError = !passwordValid,
        supportingText = if (passwordValid) null else ({ Text(stringResource(R.string.osmo_password_length)) }),
        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                Icon(
                    imageVector = if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    contentDescription = stringResource(if (passwordVisible) R.string.osmo_password_hide else R.string.osmo_password_show),
                )
            }
        },
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Done,
        ),
        shape = MaterialTheme.shapes.small,
    )
    Choice(stringResource(R.string.osmo_quality), OsmoQuality.entries, settings.quality, { it.label }) {
        settings = settings.copy(quality = it)
    }
    if (settings.camera.model.takesStabilization) {
        Choice(
            stringResource(R.string.osmo_stabilization),
            OsmoStabilization.entries,
            settings.stabilization,
            { it.displayName ?: stringResource(R.string.osmo_off) },
        ) { settings = settings.copy(stabilization = it) }
    }
    if (saveFailed) AlertBanner(title = stringResource(R.string.osmo_error_save))
    OrangeButton(stringResource(R.string.osmo_save_start), enabled = osmoNetworkValid(settings.ssid, password)) {
        saveFailed = runCatching { osmo.save(settings, password) }.isFailure
        if (!saveFailed) {
            osmo.start()
            onDone()
        }
    }
    Text(stringResource(R.string.osmo_approve_hint), style = MaterialTheme.typography.bodySmall, color = colors.muted)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onOtherCamera) { Text(stringResource(R.string.osmo_other_camera), color = colors.text) }
        if (saved != null) {
            TextButton(
                onClick = {
                    osmo.forget()
                    onDone()
                },
            ) { Text(stringResource(R.string.osmo_forget), color = colors.dangerText) }
        }
    }
}

/** A setting on one line, its choices in a menu. */
@Composable
private fun <T> Choice(title: String, options: List<T>, selected: T, label: @Composable (T) -> String, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val colors = BridgeTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Box {
            TextButton(onClick = { open = true }) {
                Text(label(selected), color = colors.accent)
                Icon(Icons.Rounded.ExpandMore, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(label(option)) },
                        onClick = {
                            open = false
                            onSelect(option)
                        },
                    )
                }
            }
        }
    }
}

/** The one tap that removes [failure]'s cause, where Android offers one. */
@SuppressLint("MissingPermission") // Bluetooth is only reported off once its permission is there.
@Composable
private fun FixButton(failure: OsmoFailure, onAllowed: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        when {
            granted.values.all { it } -> onAllowed()
            // Android stops showing its question after two refusals; then only its settings help.
            activity != null && OSMO_PERMISSIONS.none(activity::shouldShowRequestPermissionRationale) -> openAppSettings(activity)
        }
    }
    val turnOn = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) onAllowed()
    }
    when (failure) {
        OsmoFailure.BLUETOOTH_DENIED -> PanelButton(stringResource(R.string.vmic_allow_bluetooth), Icons.Rounded.Bluetooth) {
            ask.launch(OSMO_PERMISSIONS.toTypedArray())
        }
        OsmoFailure.LOCATION_DENIED -> PanelButton(stringResource(R.string.osmo_allow_location), Icons.Rounded.LocationOn) {
            ask.launch(OSMO_PERMISSIONS.toTypedArray())
        }
        OsmoFailure.LOCATION_OFF -> PanelButton(stringResource(R.string.osmo_location_settings), Icons.Rounded.LocationOn) {
            context.open(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        }
        OsmoFailure.BLUETOOTH_OFF -> PanelButton(stringResource(R.string.vmic_turn_on_bluetooth), Icons.Rounded.Bluetooth) {
            runCatching { turnOn.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                .onFailure { context.open(Settings.ACTION_BLUETOOTH_SETTINGS) }
        }
        OsmoFailure.HOTSPOT_OFF -> PanelButton(stringResource(R.string.osmo_hotspot_settings), Icons.Rounded.WifiTethering) {
            openHotspotSettings(context)
        }
        else -> Unit
    }
}

/** Runs [action] once Android's permissions were asked for; without them it reports what is missing. */
@Composable
private fun rememberWithPermission(action: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { action() }
    return { if (hasOsmoPermissions(context)) action() else ask.launch(OSMO_PERMISSIONS.toTypedArray()) }
}

/** Android has no public name for the hotspot's own page; most phones know this one. */
private fun openHotspotSettings(context: Context) {
    if (!context.open("android.settings.TETHER_SETTINGS")) context.open(Settings.ACTION_WIRELESS_SETTINGS)
}

private fun openAppSettings(context: Context) {
    context.open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
}

private fun Context.open(action: String, data: Uri? = null): Boolean =
    runCatching { startActivity(Intent(action, data)) }.isSuccess
