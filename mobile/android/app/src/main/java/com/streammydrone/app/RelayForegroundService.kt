package com.streammydrone.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.streammydrone.app.osmo.OsmoCamera
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Keeps the receiver open so DJI Fly can connect and its picture shows on the phone, and sends
 * the stream to a platform only between "go live" and "end live".
 */
class RelayForegroundService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Set first thing in onDestroy: what this service queued or posted no longer acts. */
    @Volatile private var destroyed = false
    private val stopRequested = AtomicBoolean(false)
    /** The stopped receiver's report is on disk: onDestroy need not write it again. */
    private val finalReportSaved = AtomicBoolean(false)
    private var receiverStarted = false
    @Volatile private var receiverListening = false
    @Volatile private var pollThread: Thread? = null
    @Volatile private var testVideoThread: Thread? = null
    /** Turns a heavy test video into DJI Fly's format before it plays. Main thread only. */
    private var testVideoConverter: TestVideoConverter? = null
    /** The profiles the stream goes to. Touched on the main thread only. */
    private val liveProfileIds = mutableListOf<String>()
    /** Main thread only: late preparation/attach errors belong to one Go live attempt. */
    private val liveAttempts = mutableMapOf<String, Any>()
    private val pendingInstagramEnds = mutableSetOf<String>()
    @Volatile private var tlsCaBundle: File? = null
    /**
     * The delay chosen when the broadcast's first platform went live; the others it adds use it
     * too, so every platform of one broadcast is as far behind the drone. Main thread only.
     */
    private var broadcastDelay = StreamDelay.DEFAULT
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLocks: List<WifiManager.WifiLock> = emptyList()
    /** Main thread only. */
    private val idleReceiver = IdleReceiver()
    private var shownNotification: Pair<String, Boolean>? = null
    /** Records while the pilot talks over the broadcast. Main thread only. */
    private var microphone: PhoneMicrophone? = null
    /** Saves the broadcast on the phone. Started and finished on the command thread. */
    private lateinit var recorder: BroadcastRecorder
    private lateinit var youtube: YouTubeBroadcastManager
    private lateinit var facebook: FacebookBroadcastManager

    /** Set when the receiver stops because of a failure the user should see, not by request. */
    @Volatile private var failureMessage: UiText? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        recorder = BroadcastRecorder(applicationContext)
        youtube = YouTubeBroadcastManager(applicationContext) {
            RelayServiceState.showNotice(RelayNotice(uiText(R.string.end_broadcast), uiText(R.string.youtube_error_end)))
        }
        youtube.recover()
        facebook = FacebookBroadcastManager(applicationContext) {
            RelayServiceState.showNotice(RelayNotice(uiText(R.string.end_broadcast), uiText(R.string.facebook_error_end)))
        }
        facebook.recover()
        // A platform that could not be reached waits up to 15 s between tries; when the phone
        // gets another network (Wi-Fi to mobile data, or its connection back) it tries at once.
        // Every call goes to the relay, the first too (it may be the connection coming back):
        // the relay leaves connected platforms alone.
        runCatching {
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        }.onFailure { Log.w(LOG_TAG, "Network changes are not followed", it) }
    }

    private var networkCallbackRegistered = false
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = NativeRelay.nativeNetworkChanged()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_RECEIVER -> if (enterForeground()) {
                if (intent.getBooleanExtra(EXTRA_RESTART, false)) restartReceiver() else startReceiver()
                intent.data?.let { uri ->
                    val durationMs = intent.getLongExtra(EXTRA_TEST_VIDEO_DURATION_MS, -1).takeIf { it >= 0 }
                    startTestVideo(
                        uri,
                        testVideoLabel(intent.getStringExtra(EXTRA_TEST_VIDEO_NAME), durationMs),
                        convert = intent.getBooleanExtra(EXTRA_TEST_VIDEO_CONVERT, false),
                    )
                }
            }
            ACTION_GO_LIVE -> if (enterForeground()) {
                startReceiver()
                goLive(intent.getStringArrayExtra(EXTRA_DESTINATION_PROFILE_IDS).orEmpty().toList(), intent.getStringExtra(EXTRA_BROADCAST_TITLE))
            }
            ACTION_END_LIVE -> endLive(intent.getStringExtra(EXTRA_DESTINATION_PROFILE_ID))
            ACTION_STOP_TEST_VIDEO -> stopTestVideo()
            ACTION_MICROPHONE -> if (receiverStarted) setMicrophone(intent.getBooleanExtra(EXTRA_ON, false))
            ACTION_STOP -> requestStop()
        }
        // A stray end-live or stop-video command must not leave an idle service behind.
        if (!receiverStarted) stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Queues a native call that is skipped if this service is gone by the time it runs. */
    private fun runNative(task: () -> Unit) {
        if (!destroyed) commands.execute { if (!destroyed) task() }
    }

    /** Runs [block] on the main thread, unless this service is gone by then. */
    private fun postToService(block: () -> Unit) {
        mainHandler.post { if (!destroyed) block() }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        failureMessage = uiText(R.string.error_background_limit)
        requestStop()
        // Android allows only a few seconds; the relay may take longer to stop (a platform still
        // connecting), so the service goes regardless and onDestroy finishes the teardown.
        mainHandler.postDelayed({
            if (!destroyed && receiverStarted) {
                publishStoppedState()
                finishService()
            }
        }, TIMEOUT_STOP_GRACE_MS)
    }

    /** Swiping the app away closes the receiver, but never a broadcast in progress. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (liveProfileIds.isEmpty()) requestStop()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        destroyed = true
        stopRequested.set(true)
        if (networkCallbackRegistered) {
            runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback) }
            networkCallbackRegistered = false
        }
        youtube.close()
        facebook.close()
        InstagramProducerSession.releaseKept()
        pollThread?.interrupt()
        stopTestVideoWork()
        stopMicrophone()
        // Stopping the relay can take seconds (a platform still connecting): it runs on the command
        // thread, after anything queued before and before the next service's start. Normally the
        // report was saved by a stop queued earlier; a teardown without one (the system ending
        // the service) writes it here.
        val context = applicationContext
        val bundle = tlsCaBundle
        tlsCaBundle = null
        commands.execute {
            NativeRelay.nativeStop()
            finishRecording()
            if (!finalReportSaved.get()) BlackBox.save(context)
            bundle?.delete()
        }
        releaseWakeLock()
        releaseWifiLock()
        if (RelayServiceState.value.isActive) publishStoppedState()
        super.onDestroy()
    }

    private fun enterForeground(): Boolean = try {
        startForegroundAs(microphone != null)
        true
    } catch (error: RuntimeException) {
        RelayServiceState.failed(withCause(R.string.error_service_start, error))
        stopSelf()
        false
    }

    /** Recording in the background needs the microphone type, and only while it records. */
    private fun startForegroundAs(recording: Boolean) {
        val text = shownNotification?.first ?: getString(R.string.notification_waiting)
        val type = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && recording ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            else -> 0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(text, live = liveProfileIds.isNotEmpty()), type)
    }

    /** The pilot's voice from the phone in place of DJI Fly's audio, or DJI Fly's audio again. */
    private fun setMicrophone(on: Boolean) {
        if (on == (microphone != null)) return
        if (!on) {
            stopMicrophone()
            runCatching { startForegroundAs(false) }
            RelayServiceState.microphone(false)
            return
        }
        fun failed(message: UiText) {
            RelayServiceState.microphone(false, RelayNotice(uiText(R.string.phone_mic), message))
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            failed(uiText(R.string.phone_mic_permission))
            return
        }
        try {
            // Android allows this only while the app is on screen, which a tap on its button is.
            startForegroundAs(true)
        } catch (error: RuntimeException) {
            Log.w(LOG_TAG, "The microphone could not be added to the foreground service", error)
            failed(uiText(R.string.phone_mic_failed, error.message ?: error.javaClass.simpleName))
            return
        }
        lateinit var started: PhoneMicrophone
        started = PhoneMicrophone { message ->
            postToService {
                if (microphone === started) {
                    microphone = null
                    runCatching { startForegroundAs(false) }
                    failed(message)
                }
            }
        }
        microphone = started
        RelayServiceState.microphone(true)
    }

    private fun stopMicrophone() {
        microphone?.stop()
        microphone = null
    }

    private fun startReceiver() {
        if (receiverStarted) return
        receiverStarted = true
        stopRequested.set(false)
        finalReportSaved.set(false)
        failureMessage = null
        RelayServiceState.starting()
        acquireWifiLock()
        runNative {
            // Recordings a killed app left behind; listed now, so none of a new broadcast is among them.
            val leftovers = recorder.leftovers()
            if (leftovers.isNotEmpty()) thread(name = "dji-recording-recovery") {
                if (recorder.recover(leftovers)) showRecordingEnd(RecordingEnd.SAVED)
            }
            BlackBox.rotate(this)
            val error = runCatching { NativeRelay.nativeStartReceiver() }.getOrDefault("jni_argument")
            if (error.isNotEmpty()) {
                postToService {
                    RelayServiceState.failed(nativeError(error))
                    finishService()
                }
            } else {
                pollThread = thread(name = "dji-relay-status") { pollSnapshots() }
            }
        }
    }

    /** Opens the receiver again after it failed; never while a broadcast is on. */
    private fun restartReceiver() {
        if (!receiverStarted) {
            startReceiver()
            return
        }
        if (liveProfileIds.isNotEmpty()) return
        stopTestVideoWork()
        RelayServiceState.starting()
        RelayServiceState.microphone(microphone != null)
        runNative {
            // The run that failed is kept for the broadcast report, then a new one starts.
            BlackBox.save(this)
            BlackBox.rotate(this)
            NativeRelay.nativeStartReceiver()
        }
    }

    private fun pollSnapshots() {
        var previous = RelaySnapshot()
        var blackBoxSavedAt = SystemClock.elapsedRealtime()
        try {
            while (!stopRequested.get()) {
                if (SystemClock.elapsedRealtime() - blackBoxSavedAt >= BlackBox.SAVE_INTERVAL_MS) {
                    BlackBox.save(this)
                    blackBoxSavedAt = SystemClock.elapsedRealtime()
                    postToService { if (liveProfileIds.isNotEmpty()) rememberBroadcast() }
                }
                val snapshot = runCatching {
                    RelaySnapshot.fromJson(NativeRelay.nativeSnapshot())
                }.getOrElse { error ->
                    RelaySnapshot(status = "error", error = withCause(R.string.error_internal, error))
                }
                logInterruptions(previous, snapshot)
                val takenOver = snapshot.sourceTakeovers > previous.sourceTakeovers
                previous = snapshot
                receiverListening = snapshot.status in LISTENING_STATUSES
                val recording = recorder.poll()
                if (recording?.cutShort == true) runNative { finishRecording() }
                mainHandler.post {
                    if (!stopRequested.get()) {
                        RelayServiceState.running(snapshot)
                        OsmoCamera.current()?.relayChanged(
                            status = snapshot.status,
                            picture = snapshot.status == "publishing" && RelayServiceState.value.testVideoName == null,
                        )
                        RelayServiceState.recording(liveProfileIds.isNotEmpty() && recording?.state == "recording")
                        showNotification(notificationText(snapshot))
                        if (takenOver && RelayServiceState.value.notice == null) {
                            RelayServiceState.showNotice(RelayNotice(uiText(R.string.takeover_title), uiText(R.string.takeover_message)))
                        }
                        closeWhenIdle(snapshot)
                    }
                }
                Thread.sleep(SNAPSHOT_INTERVAL_MS)
            }
        } catch (_: InterruptedException) {
            // Stopping interrupts the sleep.
        }
    }

    /** Closes a receiver nobody has used for a while; opening the app opens it again. */
    private fun closeWhenIdle(snapshot: RelaySnapshot) {
        val idle = !RelayServiceState.appVisible && liveProfileIds.isEmpty() &&
            RelayServiceState.value.testVideoName == null && snapshot.status !in setOf("connected", "publishing")
        if (!idleReceiver.shouldClose(idle, SystemClock.elapsedRealtime())) return
        Log.i(LOG_TAG, "The receiver closes: unused for ${IdleReceiver.LIMIT_MS / 60_000} minutes")
        requestStop()
    }

    /** Notes on disk which platforms the broadcast is on, or that it is over (see OpenBroadcast). */
    private fun rememberBroadcast() {
        UiPreferences(this).openBroadcast =
            liveProfileIds.takeIf { it.isNotEmpty() }?.let { OpenBroadcast(it.toList(), System.currentTimeMillis()) }
    }

    /**
     * Leaves a line in logcat for each pause or reconnect of the drone's stream and each change
     * of a platform's state, so a capture shows which side a gap in the broadcast came from.
     * Only codes and counts: never an address or a key.
     */
    private fun logInterruptions(previous: RelaySnapshot, snapshot: RelaySnapshot) {
        if (snapshot.stalls > previous.stalls) {
            Log.i(
                LOG_TAG,
                "Drone video paused (${snapshot.stalls} so far, longest ${snapshot.longestStallMs} ms, " +
                    "${snapshot.recentInterruptions} in the last minute)",
            )
        }
        if (snapshot.sourceReconnects > previous.sourceReconnects) {
            Log.i(LOG_TAG, "DJI Fly reconnected (${snapshot.sourceReconnects} so far)")
        }
        snapshot.outputs.forEach { output ->
            val before = previous.output(output.id)?.status
            if (output.status != before) {
                Log.i(
                    LOG_TAG,
                    "Platform ${output.id.take(8)}: ${before ?: "added"} -> ${output.status}" +
                        (output.reason?.let { " ($it${output.reasonDetail?.let { detail -> ": $detail" }.orEmpty()})" }.orEmpty()) +
                        ", ${output.droppedFrames} frames skipped so far",
                )
            }
        }
    }

    /** Adds [profileIds] to the broadcast. A platform that fails is reported; the others go on. */
    private fun goLive(profileIds: List<String>, requestedTitle: String?) {
        val title = runCatching { validateBroadcastTitle(requestedTitle.orEmpty()) }.getOrNull()
        if (title == null) {
            RelayServiceState.notLive(profileIds, RelayNotice(uiText(R.string.go_live_failed), uiText(R.string.broadcast_title_error)))
            return
        }
        if (profileIds.isEmpty()) {
            RelayServiceState.notLive(emptyList(), RelayNotice(uiText(R.string.go_live_failed), uiText(R.string.pick_platform_first)))
            return
        }
        val added = profileIds.filterNot { it in liveProfileIds }
        if (added.isEmpty()) return
        if (liveProfileIds.isEmpty()) {
            broadcastDelay = UiPreferences(this).streamDelay
            if (UiPreferences(this).recordBroadcasts) runNative { recorder.start() }
        }
        liveProfileIds += added
        added.forEach { liveAttempts[it] = Any() }
        rememberBroadcast()
        RelayServiceState.goingLive(added)
        acquireWakeLock()
        showNotification(notificationText(RelayServiceState.value.snapshot))
        val profiles = runCatching { DestinationProfileStore(applicationContext).load() }.getOrNull()
        val manual = added.filter { id -> profiles?.profiles?.firstOrNull { it.id == id }?.let { it.youtube == null && it.facebook == null } ?: true }
        attachProfiles(manual)
        added.filterNot { it in manual }.forEach { id ->
            val profile = profiles!!.profiles.first { it.id == id }
            val attempt = liveAttempts[id]
            fun failed(error: UiText) = goLiveFailed(listOf(id to uiText(R.string.named_error, profile.kind.nameText, error)))
            if (profile.facebook != null) {
                facebook.prepare(profile, title,
                    // The stream URL is Facebook's for this one live video; it is never stored.
                    ready = { credentials ->
                        if (!stopRequested.get() && id in liveProfileIds && liveAttempts[id] === attempt) {
                            attachProfiles(listOf(id), mapOf(id to credentials))
                        }
                    },
                    failed = ::failed,
                )
            } else {
                youtube.prepare(profile, title,
                    ready = { if (!stopRequested.get() && id in liveProfileIds) attachProfiles(listOf(id)) },
                    failed = ::failed,
                )
            }
        }
    }

    /** [runtime] holds the credentials of platforms that hand out a new stream URL per broadcast. */
    private fun attachProfiles(profileIds: List<String>, runtime: Map<String, DestinationCredentials> = emptyMap()) {
        if (profileIds.isEmpty()) return
        val attempts = profileIds.associateWith { liveAttempts[it] }
        // Read now, on the main thread: the broadcast's delay as of this Go live.
        val delay = broadcastDelay
        runNative {
            val store = DestinationProfileStore(applicationContext)
            val failures = profileIds.mapNotNull { profileId ->
                val error = try {
                    attachDestination(store, profileId, runtime[profileId], delay).takeIf(String::isNotEmpty)?.let(::nativeError)
                } catch (failure: DestinationProfileException) {
                    failure.text
                } catch (_: Exception) {
                    uiText(R.string.error_internal)
                } ?: return@mapNotNull null
                val kind = runCatching { store.load().profiles.firstOrNull { it.id == profileId }?.kind }.getOrNull()
                profileId to (kind?.let { uiText(R.string.named_error, it.nameText, error) } ?: error)
            }
            if (failures.isNotEmpty()) postToService {
                if (!stopRequested.get()) goLiveFailed(failures.filter { (id, _) -> liveAttempts[id] === attempts[id] })
            }
        }
    }

    private fun goLiveFailed(failures: List<Pair<String, UiText>>) {
        val failed = failures.map { it.first }.filter { it in liveProfileIds }
        if (failed.isEmpty()) return
        youtube.end(failed)
        facebook.end(failed)
        failed.forEach(liveAttempts::remove)
        liveProfileIds.removeAll(failed)
        rememberBroadcast()
        val message = UiText.Raw(failures.joinToString("\n") { it.second.resolve(this) })
        RelayServiceState.notLive(failed, RelayNotice(uiText(R.string.go_live_failed), message))
        if (liveProfileIds.isEmpty()) {
            releaseWakeLock()
            runNative {
                deleteTlsCaBundle()
                finishRecording(minimumMs = FAILED_START_MS)
            }
        }
        showNotification(notificationText(RelayServiceState.value.snapshot))
    }

    /** On the command thread, after the platforms ended: completing a long recording may take a moment. */
    private fun finishRecording(minimumMs: Long = 0) = showRecordingEnd(recorder.finish(minimumMs))

    private fun showRecordingEnd(end: RecordingEnd) {
        val notice = when (end) {
            RecordingEnd.NOTHING -> return
            RecordingEnd.SAVED -> RelayNotice(uiText(R.string.record_saved_title), uiText(R.string.record_saved_message), good = true)
            RecordingEnd.STORAGE_FULL -> RelayNotice(uiText(R.string.record_stopped_title), uiText(R.string.record_storage_message))
            RecordingEnd.FAILED -> RelayNotice(uiText(R.string.record_stopped_title), uiText(R.string.record_failed_message))
        }
        // Also when this service is gone by then; a problem already on screen matters more.
        mainHandler.post { if (RelayServiceState.value.notice == null || !notice.good) RelayServiceState.showNotice(notice) }
    }

    private fun attachDestination(store: DestinationProfileStore, profileId: String, runtime: DestinationCredentials?, delay: StreamDelay): String {
        val credentials = runtime ?: store.credentials(profileId)
        val tlsCaFile = if (credentials.serverUrl.startsWith("rtmps://")) {
            try {
                // One bundle for every RTMPS platform; it goes when the last one ends.
                (tlsCaBundle?.takeIf(File::exists) ?: createAndroidSystemCaBundle(this))
                    .also { file -> tlsCaBundle = file }
                    .absolutePath
            } catch (_: Exception) {
                throw DestinationProfileException(R.string.error_ca_bundle)
            }
        } else {
            ""
        }
        return NativeRelay.nativeGoLive(profileId, credentials.serverUrl, credentials.streamKey, tlsCaFile, delay.millis)
    }

    /** Ends the broadcast on [profileId], or on every platform when null; the drone stays connected. */
    private fun endLive(profileId: String?) {
        val ended = if (profileId == null) liveProfileIds.toList() else listOf(profileId).filter { it in liveProfileIds }
        if (ended.isEmpty()) return
        val instagram = InstagramProducerSession.profileToEnd(ended)
        endRelay(ended.filterNot { it == instagram })
        if (instagram != null && pendingInstagramEnds.add(instagram)) {
            // Instagram's End/confirmation runs before cutting its ingest, with an 8-second bound.
            InstagramProducerSession.endConnected(instagram) { success ->
                pendingInstagramEnds.remove(instagram)
                if (!stopRequested.get()) {
                    endRelay(listOf(instagram))
                    if (!success) RelayServiceState.showNotice(RelayNotice(uiText(R.string.end_broadcast), uiText(R.string.instagram_end_failed)))
                }
            }
        }
        if (instagram == null) {
            val hasInstagram = runCatching { DestinationProfileStore(applicationContext).load().profiles }
                .getOrDefault(emptyList()).any { it.id in ended && it.kind == DestinationKind.INSTAGRAM }
            if (hasInstagram) RelayServiceState.showNotice(RelayNotice(uiText(R.string.end_broadcast), uiText(R.string.instagram_end_failed)))
        }
    }

    private fun endRelay(profileIds: List<String>) {
        val ended = profileIds.filter { it in liveProfileIds }
        if (ended.isEmpty()) return
        val drained = CountDownLatch(1)
        youtube.end(ended, drained)
        facebook.end(ended, drained)
        ended.forEach(liveAttempts::remove)
        liveProfileIds.removeAll(ended)
        rememberBroadcast()
        RelayServiceState.notLive(ended)
        val targets = relayEndTargets(ended, liveProfileIds)
        if (liveProfileIds.isEmpty()) {
            releaseWakeLock()
            // The broadcast is over: the phone stops listening too (the pilot turns it on again
            // for the next one), so it never records unseen between flights.
            setMicrophone(false)
        }
        showNotification(notificationText(RelayServiceState.value.snapshot))
        val over = liveProfileIds.isEmpty()
        commands.execute {
            try {
                if (!destroyed) {
                    targets.forEach { NativeRelay.nativeEndLive(it) }
                    if (targets == listOf("")) deleteTlsCaBundle()
                }
            } finally {
                drained.countDown()
            }
            if (over) finishRecording()
        }
    }

    /** Plays [uri] in place of DJI Fly, converted first to what DJI Fly sends when [convert]. */
    private fun startTestVideo(uri: Uri, name: UiText, convert: Boolean) {
        stopTestVideoWork()
        RelayServiceState.testVideo(name)
        if (!convert) {
            playTestVideo(uri)
            return
        }
        RelayServiceState.testVideoConverting(0)
        testVideoConverter = TestVideoConverter(
            applicationContext,
            onProgress = RelayServiceState::testVideoConverting,
            onFinished = { result ->
                testVideoConverter = null
                result
                    .onSuccess(::playTestVideo)
                    .onFailure { error ->
                        Log.w(LOG_TAG, "The test video could not be converted", error)
                        val notice = RelayNotice(uiText(R.string.test_video_stopped), uiText(R.string.test_video_convert_failed))
                        RelayServiceState.testVideo(null, notice)
                    }
            },
        ).also { it.start(uri) }
    }

    private fun playTestVideo(uri: Uri) {
        RelayServiceState.testVideoConverting(null)
        testVideoThread = thread(name = "dji-test-video") { runTestVideo(uri) }
    }

    /** Ends what the test video is doing, converting or playing. */
    private fun stopTestVideoWork() {
        testVideoConverter?.cancel()
        testVideoConverter = null
        testVideoThread?.interrupt()
        testVideoThread = null
    }

    /** Plays the picked video into the receiver, standing in for DJI Fly. */
    private fun runTestVideo(uri: Uri) {
        val self = Thread.currentThread()
        try {
            awaitReceiver()
            TestVideoStreamer(applicationContext, uri).run()
        } catch (_: InterruptedException) {
            // Stopping interrupts the pacing sleep.
        } catch (error: Exception) {
            if (self.isInterrupted || stopRequested.get()) return
            val detail = (error as? TestVideoException)?.text
                ?: uiText(R.string.test_video_failed, error.message ?: error.javaClass.simpleName)
            val notice = RelayNotice(uiText(R.string.test_video_stopped), detail)
            postToService {
                if (testVideoThread === self) {
                    testVideoThread = null
                    RelayServiceState.testVideo(null, notice)
                }
            }
        }
    }

    private fun awaitReceiver() {
        val deadline = SystemClock.elapsedRealtime() + RECEIVER_START_TIMEOUT_MS
        while (!receiverListening) {
            if (SystemClock.elapsedRealtime() > deadline) {
                throw TestVideoException(uiText(R.string.test_video_receiver_not_ready))
            }
            Thread.sleep(RECEIVER_START_POLL_MS)
        }
    }

    private fun stopTestVideo() {
        stopTestVideoWork()
        RelayServiceState.testVideo(null)
    }

    private fun requestStop() {
        stopRequested.set(true)
        val drained = CountDownLatch(1).takeIf { receiverStarted }
        youtube.end(liveProfileIds.toList(), drained)
        facebook.end(liveProfileIds.toList(), drained)
        liveAttempts.clear()
        liveProfileIds.clear()
        rememberBroadcast()
        stopTestVideoWork()
        stopMicrophone()
        pollThread?.interrupt()
        if (!receiverStarted) {
            finishService()
            return
        }
        // A stop always runs, even if the service is destroyed before its turn comes.
        commands.execute {
            try {
                NativeRelay.nativeStop()
            } finally {
                drained?.countDown()
            }
            finalReportSaved.set(BlackBox.save(this))
            val recorded = recorder.finish()
            deleteTlsCaBundle()
            postToService {
                publishStoppedState()
                finishService()
            }
            // Before that post it would be cleared with the rest of the state.
            showRecordingEnd(recorded)
        }
    }

    private fun publishStoppedState() {
        OsmoCamera.current()?.relayClosed()
        val failure = failureMessage
        if (failure != null) {
            RelayServiceState.failed(failure)
            return
        }
        RelayServiceState.stopped(
            RelayServiceState.value.snapshot.copy(
                status = "stopped",
                bitrateKbps = 0.0,
                outputs = emptyList(),
            ),
        )
    }

    private fun finishService() {
        receiverStarted = false
        deleteTlsCaBundle()
        releaseWakeLock()
        releaseWifiLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun deleteTlsCaBundle() {
        tlsCaBundle?.delete()
        tlsCaBundle = null
    }

    /** Held only while live: a broadcast must survive a locked screen, a preview need not. */
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "$packageName:rtmp-relay",
        ).apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { lock ->
            if (lock.isHeld) lock.release()
        }
        wakeLock = null
    }

    /**
     * Keeps Wi-Fi out of power save while the receiver runs. In power save the access point holds
     * the remote's packets until the phone wakes for a beacon, which arrives as stutter.
     *
     * Two locks, because the low-latency one works only while the app is on screen: the other
     * takes over with the screen off or DJI Fly in front. Newer Android versions turn the second
     * into the first, so there nothing an app can hold covers a dark screen.
     */
    private fun acquireWifiLock() {
        if (wifiLocks.isNotEmpty()) return
        val manager = applicationContext.getSystemService(WifiManager::class.java) ?: return
        @Suppress("DEPRECATION")
        val modes = buildList {
            add(WifiManager.WIFI_MODE_FULL_HIGH_PERF)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(WifiManager.WIFI_MODE_FULL_LOW_LATENCY)
        }
        wifiLocks = modes.mapNotNull { mode ->
            runCatching {
                manager.createWifiLock(mode, "$packageName:rtmp-receiver-$mode").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.onFailure { Log.w(LOG_TAG, "Wi-Fi lock $mode is not available", it) }.getOrNull()
        }
    }

    private fun releaseWifiLock() {
        wifiLocks.forEach { lock -> if (lock.isHeld) lock.release() }
        wifiLocks = emptyList()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // The app's language may have changed: the channel gets its new name now, and the next
        // status poll reposts the notification in the new language.
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_description)
                setShowBadge(false)
            },
        )
    }

    private fun buildNotification(text: String, live: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val actionIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, RelayForegroundService::class.java).setAction(if (live) ACTION_END_LIVE else ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_drone)
            .setColor(ContextCompat.getColor(this, R.color.bridge_brand))
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, getString(if (live) R.string.end_broadcast else R.string.close), actionIntent)
            .build()
    }

    /** Posts only real changes; Android throttles apps that update notifications too often. */
    private fun showNotification(text: String) {
        val next = text to liveProfileIds.isNotEmpty()
        if (next == shownNotification) return
        shownNotification = next
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(next.first, next.second))
    }

    private fun notificationText(snapshot: RelaySnapshot): String {
        val publishing = snapshot.status == "publishing"
        val confirmed = InstagramProducerSession.singlePublicationConfirmed(liveProfileIds.toList(), snapshot)
        return when {
            snapshot.status == "error" -> getString(R.string.notification_receiver_error)
            snapshot.status == "starting" -> getString(R.string.notification_starting)
            liveProfileIds.isNotEmpty() -> when {
                publishing && confirmed && snapshot.outputStatus == "congested" -> getString(R.string.notification_live_slow)
                publishing && confirmed -> getString(R.string.notification_live)
                publishing && snapshot.outputStatus == "congested" -> getString(R.string.notification_forwarding_slow)
                publishing && snapshot.outputStatus == "forwarding" -> getString(R.string.notification_forwarding)
                publishing && snapshot.outputStatus == "reconnecting" -> getString(R.string.notification_reconnecting)
                publishing -> getString(R.string.notification_connecting)
                snapshot.outputStatus == "holding" -> getString(R.string.notification_holding)
                else -> getString(R.string.notification_forwarding_waiting)
            }
            publishing && RelayServiceState.value.testVideoName != null -> getString(R.string.notification_test_video)
            publishing -> getString(R.string.notification_drone)
            snapshot.status == "connected" -> getString(R.string.notification_connected)
            else -> getString(R.string.notification_waiting)
        }
    }

    companion object {
        /**
         * Native start, go-live, end-live and stop calls run here, one at a time and in order,
         * shared by every instance of the service: a stop a destroyed one queued always runs
         * before the start of the next, and the relay stops without holding the main thread.
         */
        private val commands: ExecutorService = Executors.newSingleThreadExecutor { task ->
            Thread(task, "dji-relay-commands")
        }

        /** A broadcast that failed to start leaves no recording shorter than this. */
        private const val FAILED_START_MS = 10_000L
        private const val TIMEOUT_STOP_GRACE_MS = 2_000L
        private const val ACTION_START_RECEIVER = "com.streammydrone.app.action.START_RECEIVER"
        private const val ACTION_GO_LIVE = "com.streammydrone.app.action.GO_LIVE"
        private const val ACTION_END_LIVE = "com.streammydrone.app.action.END_LIVE"
        private const val ACTION_STOP_TEST_VIDEO = "com.streammydrone.app.action.STOP_TEST_VIDEO"
        private const val ACTION_STOP = "com.streammydrone.app.action.STOP_RELAY"
        private const val ACTION_MICROPHONE = "com.streammydrone.app.action.MICROPHONE"
        private const val EXTRA_ON = "on"
        private const val EXTRA_DESTINATION_PROFILE_ID = "destination_profile_id"
        private const val EXTRA_BROADCAST_TITLE = "broadcast_title"
        private const val EXTRA_DESTINATION_PROFILE_IDS = "destination_profile_ids"
        private const val EXTRA_TEST_VIDEO_NAME = "test_video_name"
        private const val EXTRA_TEST_VIDEO_DURATION_MS = "test_video_duration_ms"
        private const val EXTRA_TEST_VIDEO_CONVERT = "test_video_convert"
        private const val EXTRA_RESTART = "restart"
        private const val CHANNEL_ID = "relay_status"
        private const val NOTIFICATION_ID = 1935
        private const val SNAPSHOT_INTERVAL_MS = 500L
        private const val RECEIVER_START_TIMEOUT_MS = 5_000L
        private const val RECEIVER_START_POLL_MS = 50L
        private const val WAKE_LOCK_TIMEOUT_MS = 6L * 60L * 60L * 1_000L
        private val LISTENING_STATUSES = setOf("listening", "connected", "publishing")

        /**
         * Opens the receiver; with [testVideo] the picked file plays in place of DJI Fly, and with
         * [restart] a receiver that stopped on an error opens again.
         */
        internal fun startReceiver(
            context: Context,
            testVideo: TestVideoSelection? = null,
            restart: Boolean = false,
        ) {
            val intent = Intent(context, RelayForegroundService::class.java)
                .setAction(ACTION_START_RECEIVER)
                .putExtra(EXTRA_RESTART, restart)
            if (testVideo != null) {
                intent.setData(testVideo.uri)
                    .putExtra(EXTRA_TEST_VIDEO_NAME, testVideo.displayName)
                    .putExtra(EXTRA_TEST_VIDEO_DURATION_MS, testVideo.durationMs ?: -1)
                    .putExtra(EXTRA_TEST_VIDEO_CONVERT, testVideo.convert)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        /** Sends the received stream to every destination in [destinationProfileIds]. */
        fun goLive(context: Context, destinationProfileIds: List<String>, title: String) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, RelayForegroundService::class.java)
                    .setAction(ACTION_GO_LIVE)
                    .putExtra(EXTRA_DESTINATION_PROFILE_IDS, destinationProfileIds.toTypedArray())
                    .putExtra(EXTRA_BROADCAST_TITLE, validateBroadcastTitle(title)),
            )
        }

        /**
         * Ends the broadcast on [destinationProfileId], or everywhere when null; the drone stays
         * connected and its picture keeps showing.
         */
        fun endLive(context: Context, destinationProfileId: String? = null) {
            context.startService(
                Intent(context, RelayForegroundService::class.java)
                    .setAction(ACTION_END_LIVE)
                    .putExtra(EXTRA_DESTINATION_PROFILE_ID, destinationProfileId),
            )
        }

        /** Turns the phone's microphone on or off for the broadcast; needs RECORD_AUDIO to turn on. */
        fun setMicrophone(context: Context, on: Boolean) {
            context.startService(
                Intent(context, RelayForegroundService::class.java)
                    .setAction(ACTION_MICROPHONE)
                    .putExtra(EXTRA_ON, on),
            )
        }

        fun stopTestVideo(context: Context) {
            context.startService(Intent(context, RelayForegroundService::class.java).setAction(ACTION_STOP_TEST_VIDEO))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, RelayForegroundService::class.java).setAction(ACTION_STOP))
        }
    }
}
