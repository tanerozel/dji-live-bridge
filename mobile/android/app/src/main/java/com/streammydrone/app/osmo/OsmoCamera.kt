package com.streammydrone.app.osmo

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.streammydrone.app.BuildConfig
import com.streammydrone.app.R

/** The steps to the camera's picture, in the order the screen lists them. */
internal enum class OsmoStep(@StringRes val label: Int) {
    CAMERA(R.string.osmo_step_camera),
    WIFI(R.string.osmo_step_wifi),
    START(R.string.osmo_step_start),
    PICTURE(R.string.osmo_step_picture),
}

internal enum class OsmoFailure(@StringRes val text: Int) {
    BLUETOOTH_OFF(R.string.osmo_error_bluetooth_off),
    BLUETOOTH_DENIED(R.string.osmo_error_bluetooth_denied),
    BLUETOOTH_UNSUPPORTED(R.string.osmo_error_bluetooth_unsupported),
    LOCATION_DENIED(R.string.osmo_error_location_denied),
    LOCATION_OFF(R.string.osmo_error_location_off),
    NOT_FOUND(R.string.osmo_error_not_found),
    NOT_APPROVED(R.string.osmo_error_not_approved),
    WIFI(R.string.osmo_error_wifi),
    PHONE_NETWORK(R.string.osmo_error_phone_network),
    HOTSPOT_OFF(R.string.osmo_error_hotspot_off),
    PASSWORD(R.string.osmo_error_password),
    NO_ANSWER(R.string.osmo_error_no_answer),
    NO_PICTURE(R.string.osmo_error_no_picture),
    DISCONNECTED(R.string.osmo_error_disconnected),
    ;

    /** The network's name or password may be the reason, so offer to change them. */
    val concernsNetwork: Boolean get() = this in setOf(WIFI, PHONE_NETWORK, HOTSPOT_OFF, PASSWORD, NO_PICTURE)
}

internal sealed interface OsmoState {
    data object Off : OsmoState
    data class Starting(val step: OsmoStep) : OsmoState
    data object Streaming : OsmoState
    data object Stopping : OsmoState
    data class Failed(val failure: OsmoFailure) : OsmoState
}

/** Runs something later on the main thread; the result takes it back. */
internal fun interface OsmoClock {
    fun after(ms: Long, action: () -> Unit): () -> Unit
}

private object MainClock : OsmoClock {
    private val handler = Handler(Looper.getMainLooper())

    override fun after(ms: Long, action: () -> Unit): () -> Unit {
        val run = Runnable(action)
        handler.postDelayed(run, ms)
        return { handler.removeCallbacks(run) }
    }
}

/**
 * A DJI Osmo camera this app starts itself: it finds the camera over Bluetooth, gives it the
 * network and this phone's address, and starts it again when its picture stops coming. The
 * picture itself arrives at the relay like DJI Fly's. Main thread only; one for the whole app,
 * because the receiver goes on while the screen is closed.
 */
internal class OsmoCamera(
    private val bluetooth: OsmoBluetooth,
    private val store: OsmoStore,
    private val clock: OsmoClock,
    private val findHost: (OsmoNetwork) -> String?,
    private val log: (String) -> Unit,
) {
    var state by mutableStateOf<OsmoState>(OsmoState.Off)
        private set
    var settings by mutableStateOf(store.settings)
        private set

    /** The main screen offers this camera rather than a drone. */
    var selected by mutableStateOf(store.selected && settings != null)
        private set

    /** The camera waits for its user to accept the app on its screen. */
    var needsApproval by mutableStateOf(false)
        private set
    var found by mutableStateOf(emptyList<OsmoFound>())
        private set

    /** Why nothing can be found, while looking for cameras. */
    var scanFailure by mutableStateOf<OsmoFailure?>(null)
        private set

    private var session: OsmoSession? = null
    private var request: OsmoRequest? = null
    private var cancelTimer: () -> Unit = {}
    private var hasPicture = false
    private var relayStatus = ""

    /** The user wants the camera's picture: a lost one is asked for again. */
    private var wanted = false

    /** Starts made without a tap since the last picture. */
    private var restarts = 0

    init {
        bluetooth.onEvent = ::handle
    }

    /** The camera is on its way or its picture is here, so it can be stopped. */
    val isRunning: Boolean get() = state is OsmoState.Starting || state == OsmoState.Streaming

    /** The step the screen shows as under way; a picture that stopped is waited for again. */
    val step: OsmoStep?
        get() = when (val now = state) {
            is OsmoState.Starting -> now.step
            OsmoState.Streaming -> OsmoStep.PICTURE
            else -> null
        }

    // Setting up

    fun startScan() {
        found = emptyList()
        scanFailure = null
        bluetooth.scan()
    }

    fun stopScan() = bluetooth.stopScan()

    fun select(on: Boolean) {
        if (!on) stop()
        selected = on && settings != null
        store.selected = selected
    }

    fun savedPassword(network: OsmoNetwork): String = store.password(network).orEmpty()

    /** Whether this phone is on that network now, so the camera could reach it there. */
    fun isOn(network: OsmoNetwork): Boolean = findHost(network) != null

    /** Throws when the password cannot be encrypted. */
    fun save(new: OsmoSettings, password: String) {
        store.save(new, password)
        settings = new
        select(true)
    }

    fun forget() {
        stop()
        store.forget()
        settings = null
        selected = false
    }

    // Starting and stopping

    fun start() {
        restarts = 0
        wanted = true
        log("start tapped")
        connect()
    }

    fun stop() {
        if (!wanted && !isRunning) {
            if (state is OsmoState.Failed) state = OsmoState.Off
            return
        }
        wanted = false
        needsApproval = false
        log("stop asked")
        val ending = session ?: return finishStop()
        state = OsmoState.Stopping
        ending.stop().forEach(bluetooth::send)
        after(STOP_MS, ::finishStop)
    }

    private fun finishStop() {
        disconnect()
        state = OsmoState.Off
    }

    private fun disconnect() {
        cancelTimer()
        session = null
        needsApproval = false
        bluetooth.disconnect()
    }

    private fun connect() {
        disconnect()
        val settings = settings ?: return fail(OsmoFailure.NOT_FOUND)
        val password = store.password(settings.network) ?: return fail(OsmoFailure.PASSWORD)
        val host = findHost(settings.network)
            ?: return fail(if (settings.network == OsmoNetwork.HOTSPOT) OsmoFailure.HOTSPOT_OFF else OsmoFailure.PHONE_NETWORK)
        log("connecting: model ${settings.camera.model}, network ${settings.network}, ${settings.quality}")
        request = OsmoRequest(settings.camera.model, settings.ssid, password, osmoPublishUrl(host), settings.quality, settings.stabilization)
        state = OsmoState.Starting(OsmoStep.CAMERA)
        after(CONNECT_MS) { fail(if (needsApproval) OsmoFailure.NOT_APPROVED else OsmoFailure.NOT_FOUND) }
        bluetooth.connect(settings.camera)
    }

    // What the camera and the relay say

    /**
     * The relay's state, from every poll of the service. [picture]: the camera's or a drone's
     * video arrives; a test video is not one.
     */
    fun relayChanged(status: String, picture: Boolean) {
        if (wanted && status != relayStatus) log("receiver: $status")
        relayStatus = status
        if (picture == hasPicture) return
        hasPicture = picture
        if (!wanted) return
        log(if (picture) "picture arrived" else "picture stopped")
        if (picture) {
            // Also when the camera's last answer never came: the picture is what counts.
            if (isRunning) showStreaming()
        } else if (state == OsmoState.Streaming) {
            restartSoon()
        }
    }

    /** The receiver closed, so the camera has nobody left to stream to. */
    fun relayClosed() {
        hasPicture = false
        relayStatus = ""
        if (wanted || isRunning) stop()
    }

    private fun showStreaming() {
        cancelTimer()
        needsApproval = false
        restarts = 0
        state = OsmoState.Streaming
    }

    private fun restartSoon() = after(RESTART_MS) {
        if (wanted && !hasPicture) {
            restarts++
            log("restart $restarts")
            connect()
        }
    }

    private fun handle(event: OsmoBluetoothEvent) {
        when (event) {
            is OsmoBluetoothEvent.Unavailable -> {
                scanFailure = event.reason
                if (wanted && state != OsmoState.Streaming) fail(event.reason)
            }
            is OsmoBluetoothEvent.Found -> {
                scanFailure = null
                // Known models first: DJI's microphones and gimbals answer the search too.
                val others = found.map { if (it.id == event.camera.id) event.camera else it }
                found = (if (event.camera in others) others else others + event.camera).sortedBy { it.model == OsmoModel.UNKNOWN }
            }
            OsmoBluetoothEvent.Ready -> {
                val request = request
                if (!wanted || request == null) return
                log("bluetooth ready, longest message ${bluetooth.maxMessage}")
                session = OsmoSession(request, bluetooth.maxMessage).also { it.begin().forEach(bluetooth::send) }
            }
            is OsmoBluetoothEvent.Received -> received(event.message)
            OsmoBluetoothEvent.Disconnected -> {
                log("bluetooth disconnected")
                session = null
                val now = state
                if (now == OsmoState.Stopping) return finishStop()
                // Once told to stream, the camera may go on without Bluetooth: wait for the picture.
                if (now is OsmoState.Starting && now.step != OsmoStep.PICTURE) fail(OsmoFailure.DISCONNECTED)
            }
        }
    }

    private fun received(message: OsmoMessage) {
        val session = session ?: return
        val before = session.stage
        val next = session.received(message)
        if (session.stage == before) return
        log("$before -> ${session.stage}: $message")
        needsApproval = session.stage == OsmoSession.Stage.WAITING_FOR_APPROVAL
        next.forEach(bluetooth::send)
        when (session.stage) {
            OsmoSession.Stage.ENDING_OLD_STREAM -> show(OsmoStep.WIFI, ANSWER_MS, OsmoFailure.NO_ANSWER)
            // A camera that cannot join says so late or not at all.
            OsmoSession.Stage.JOINING_WIFI -> show(OsmoStep.WIFI, ANSWER_MS, OsmoFailure.WIFI)
            OsmoSession.Stage.WIFI_REJECTED -> fail(OsmoFailure.WIFI)
            OsmoSession.Stage.CONFIGURING, OsmoSession.Stage.STARTING -> show(OsmoStep.START, ANSWER_MS, OsmoFailure.NO_ANSWER)
            OsmoSession.Stage.STARTED -> show(OsmoStep.PICTURE, PICTURE_MS, OsmoFailure.NO_PICTURE)
            OsmoSession.Stage.STOPPED -> finishStop()
            else -> Unit
        }
    }

    /** Moves the screen to [step], which may take [limitMs] before it has failed. */
    private fun show(step: OsmoStep, limitMs: Long, failure: OsmoFailure) {
        if (state !is OsmoState.Starting) return
        state = OsmoState.Starting(step)
        after(limitMs) { fail(failure) }
    }

    private fun fail(failure: OsmoFailure) {
        log("failed: $failure" + session?.let { " at ${it.stage}" }.orEmpty())
        disconnect()
        if (wanted && restarts in 1 until MAX_RESTARTS) {
            // The picture was here before, so the settings are right: keep trying for a while.
            state = OsmoState.Starting(OsmoStep.CAMERA)
            restartSoon()
            return
        }
        wanted = false
        state = OsmoState.Failed(failure)
    }

    private fun after(ms: Long, action: () -> Unit) {
        cancelTimer()
        cancelTimer = clock.after(ms, action)
    }

    companion object {
        /** Long enough to wake the camera and accept the app on its screen. */
        const val CONNECT_MS = 60_000L
        const val ANSWER_MS = 30_000L
        const val PICTURE_MS = 45_000L

        /** A shorter gap in the picture is the relay's to bridge. */
        const val RESTART_MS = 5_000L
        const val STOP_MS = 5_000L
        const val MAX_RESTARTS = 5

        private var shared: OsmoCamera? = null

        fun get(context: Context): OsmoCamera = shared ?: context.applicationContext.let { app ->
            OsmoCamera(
                bluetooth = (if (BuildConfig.DEBUG) OsmoDemoBluetooth.create(MainClock) else null) ?: OsmoGattBluetooth(app),
                store = OsmoPreferencesStore(app),
                clock = MainClock,
                findHost = { findOsmoHost(app, it) },
                log = { OsmoLog.add(app, it) },
            )
        }.also { shared = it }

        /** The one [get] made, if any: the service must not set up Bluetooth for people without a camera. */
        fun current(): OsmoCamera? = shared
    }
}
