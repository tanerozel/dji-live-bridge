package com.streammydrone.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.lang.ref.WeakReference
import java.net.URI
import java.util.UUID
import org.json.JSONObject
import org.json.JSONTokener

internal class InstagramCredentials(val serverUrl: String, val streamKey: String)

/** Instagram's own pages, never its sign-in, checkpoint or 2FA pages. */
internal fun instagramCaptureOrigin(url: String?): Boolean = try {
    val uri = URI(url.orEmpty())
    uri.scheme == "https" && uri.host == "www.instagram.com" && uri.rawUserInfo == null && uri.port in listOf(-1, 443) &&
        !Regex("^/(accounts|auth_platform|challenge|checkpoint)(/|$)").containsMatchIn(uri.path.orEmpty())
} catch (_: Exception) { false }

internal fun instagramNavigationAllowed(url: String): Boolean = try {
    val uri = URI(url)
    uri.scheme == "https" && uri.rawUserInfo == null && uri.port in listOf(-1, 443) &&
        uri.host in setOf("www.instagram.com", "instagram.com", "www.facebook.com", "m.facebook.com")
} catch (_: Exception) { false }

/** True when a Cookie header for instagram.com names Instagram's sign-in cookie; values are never read. */
internal fun instagramSignedInCookies(header: String?): Boolean =
    header?.split(';')?.any { it.substringBefore('=').trim() == "sessionid" } == true

/** What one run of instagram-api.js answered, or null for anything else. */
internal fun decodeInstagramApi(raw: String?): JSONObject? = try {
    if (raw == null || raw.length > 16_384) null else (JSONTokener(raw).nextValue() as? String)?.let(::JSONObject)
} catch (_: Exception) { null }

/** Instagram's upload URL is the RTMPS server and the stream key in one: `…/rtmp/<key>`. */
internal fun instagramUploadCredentials(uploadUrl: String): InstagramCredentials? = try {
    val split = uploadUrl.indexOf("/rtmp/")
    if (!uploadUrl.startsWith("rtmps://") || split < 0) null
    else InstagramCredentials(validateInstagramServer(uploadUrl.substring(0, split + 5)), validateInstagramKey(uploadUrl.substring(split + 6)))
} catch (_: Exception) { null }

internal fun instagramBroadcastId(value: String?): String? = value?.takeIf { Regex("^\\d{5,30}$").matches(it) }

/**
 * Instagram Live through Instagram's own web API, called from inside a retained, signed-in
 * www.instagram.com page (assets/instagram-api.js) with the page's own session, exactly as Live
 * Producer calls it. Connect creates a broadcast and saves its ingest; the app's Start goes live
 * once video reaches Instagram; End ends it before the ingest is cut. The page shows only when
 * Instagram needs the user to sign in, in its ordinary phone layout.
 */
internal class InstagramProducerSession {
    var visible by mutableStateOf(false)
        private set
    var loading by mutableStateOf(true)
        private set
    var pageError by mutableStateOf(false)
        private set
    var host by mutableStateOf("instagram.com")
        private set
    var producerUnavailable by mutableStateOf(false)
        private set
    var captureTarget: ProfileEditorState? = null
        private set
    var hasPage by mutableStateOf(false)
        private set
    var publishStatus by mutableStateOf<Int?>(null)
        private set
    var publishing by mutableStateOf(false)
        private set
    var ending by mutableStateOf(false)
        private set
    var preparing by mutableStateOf(false)
        private set
    /** Instagram asked the user to sign in or verify; the page shows until that is done. */
    var signingIn by mutableStateOf(false)
        private set
    var titleTooLong by mutableStateOf(false)
        private set
    var publicationConfirmation by mutableStateOf<InstagramPublicationConfirmation?>(null)
        private set

    private var automaticSetup = false
    private var setupDeadline = 0L
    /** Sign-in pages opened for this preparation; a page that keeps asking is shown as it is. */
    private var signInLoads = 0
    private var desiredAudience = InstagramAudience.PRACTICE
    private var preparedAudience: InstagramAudience? = null
    private var desiredTitle = "Stream My Drone"
    private var preparedTitle: String? = null
    private var connectedProfileId: String? = null
    /** The broadcast Instagram created for the saved ingest; null when there is none. */
    private var broadcastId: String? = null
    /** Instagram's start answered; the broadcast is public or practice-live, not a draft. */
    private var liveStarted = false
    private var creating = false
    private var starting = false
    private var checking = false
    private var lastPublishState: String? = null
    private var pendingPublish: InstagramPublishRequest? = null
    private var pendingEnd: InstagramEndRequest? = null
    private var endFinished: ((Boolean) -> Unit)? = null
    private var lastEndProfileId: String? = null
    private var document = 0
    /** Changes whenever the page is thrown away, so a Compose host builds a new one. */
    var pageGeneration by mutableIntStateOf(0)
        private set
    private var generation = 0
    private var apiScript = ""
    private var web: WebView? = null
    private var wrapper: MutableContextWrapper? = null
    private var application: Context? = null
    private var accounts: InstagramAccountStore? = null
    /** Viewers' comments on the live broadcast, oldest first; read only while [commentsWanted]. */
    var comments by mutableStateOf<List<LiveComment>>(emptyList())
        private set
    /** The pilot's screen shows comments: the heartbeat reads them too. */
    var commentsWanted = false
    private var commentsBroadcastId: String? = null
    private var commentsSince = 0L
    private var readingComments = false
    /** The account this phone is signed in to, once a connection has named it. */
    var account by mutableStateOf<InstagramAccount?>(null)
        private set

    fun restoreAccount(context: Context) {
        if (accounts != null) return
        accounts = InstagramAccountStore(context).also { account = it.load() }
    }
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val publishTick = object : Runnable {
        override fun run() {
            pollPublish()
            if (pendingPublish != null) handler.postDelayed(this, 1_000)
        }
    }
    /** Live Producer's own heartbeat, which also says whether the broadcast is live. */
    private val heartbeat = object : Runnable {
        override fun run() {
            checkBroadcast()
            if (broadcastId != null) handler.postDelayed(this, HEARTBEAT_MILLIS)
        }
    }

    fun setupTitle(title: String, force: Boolean = false) {
        val normalized = validateBroadcastTitle(title)
        if (normalized != desiredTitle || force) {
            desiredTitle = normalized
            titleTooLong = false
        }
    }

    fun rejectsTitle(title: String): Boolean = titleTooLong && desiredTitle == title

    /** True when the created broadcast already has this title and audience. */
    fun prepareForTitle(profileId: String, title: String, audience: InstagramAudience = InstagramAudience.PRACTICE): Boolean {
        val normalized = validateBroadcastTitle(title)
        if (hasConnection(profileId) && preparedTitle == normalized && preparedAudience == audience) return true
        desiredAudience = audience
        setupTitle(normalized, force = true)
        return false
    }

    fun hasConnection(profileId: String): Boolean =
        connectedProfileId == profileId && broadcastId != null && !liveStarted && web != null && !pageError

    fun connected(profileId: String) {
        connectedProfileId = profileId
        publicationConfirmation = null
        lastEndProfileId = null
        publishStatus = null
        retained = WeakReference(this)
    }

    /** Creating starts only after the app's own Connect or Start confirmation. */
    fun prepare(target: ProfileEditorState, title: String, audience: InstagramAudience) {
        setupTitle(title, force = true)
        desiredAudience = audience
        resetSetup(target)
        automaticSetup = true
        preparing = true
        visible = false
        setupDeadline = SystemClock.elapsedRealtime() + 60_000
        signInLoads = 0
        signingIn = false
        // An unused earlier broadcast is ended: every Start gets a broadcast of its own.
        discardDraft()
        connectedProfileId = null
        preparedTitle = null
        preparedAudience = null
        if (web != null && !instagramCaptureOrigin(web?.url)) web?.loadUrl(HOME)
    }

    /** Why preparation stopped, or null while it is on its way. */
    val setupProblem: Int?
        get() = when {
            !preparing || !automaticSetup -> null
            titleTooLong -> R.string.broadcast_title_instagram_error
            pageError -> R.string.instagram_error_page
            producerUnavailable -> R.string.instagram_setup_unavailable
            else -> null
        }

    private fun resetSetup(target: ProfileEditorState?) {
        captureTarget = target
        creating = false
        producerUnavailable = false
        generation++
    }

    fun show(target: ProfileEditorState?) {
        if (preparing && target === captureTarget) { visible = true; return }
        resetSetup(target)
        automaticSetup = false
        preparing = target != null
        visible = true
    }

    fun cancelSetup() {
        captureTarget?.instagramStartRequest = null
        hide()
    }

    fun hide() {
        visible = false
        preparing = false
        automaticSetup = false
        signingIn = false
        captureTarget = null
        generation++
    }

    @SuppressLint("SetJavaScriptEnabled") // Instagram's own page requires JS; no native JS bridge is installed.
    fun view(context: Context, interactive: Boolean = true): WebView {
        web?.let { existing ->
            wrapper?.baseContext = context
            (existing.parent as? ViewGroup)?.removeView(existing)
            configureInteraction(existing, interactive)
            return existing
        }
        application = context.applicationContext
        apiScript = context.assets.open("instagram-api.js").bufferedReader().use { it.readText() }
        val wrapped = MutableContextWrapper(context)
        wrapper = wrapped
        WebView.setWebContentsDebuggingEnabled(false)
        return WebView(wrapped).apply {
            // WebView treats WRAP_CONTENT as an unbounded document: vh/dvh can resolve to zero.
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                cacheMode = WebSettings.LOAD_NO_CACHE
                safeBrowsingEnabled = true
                setGeolocationEnabled(false)
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                // The WebView's own phone user agent: Instagram's ordinary phone layout, whose
                // page offers the same Live API as the desktop Live Producer.
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) { request.deny() }
                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    !instagramNavigationAllowed(request.url.toString())
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    document++
                    loading = true
                    pageError = false
                    // A new page, such as Instagram's own after signing in, gets fresh time and
                    // another try: signing in is all the user has to do.
                    if (preparing && automaticSetup) {
                        producerUnavailable = false
                        setupDeadline = SystemClock.elapsedRealtime() + 60_000
                    }
                    host = try { URI(url.orEmpty()).host ?: "instagram.com" } catch (_: Exception) { "instagram.com" }
                }
                override fun onPageFinished(view: WebView?, url: String?) { loading = false }
                override fun onReceivedError(view: WebView?, request: WebResourceRequest, error: WebResourceError?) {
                    if (request.isForMainFrame) { pageError = true; loading = false }
                }
                override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler, error: SslError?) {
                    handler.cancel()
                    pageError = true
                    loading = false
                }
                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    // A page-renderer crash must not kill the native relay/app process.
                    cancelPublish(failed = pendingPublish != null)
                    if (pendingEnd != null) finishEnd(false)
                    if (web === view) web = null
                    hasPage = false
                    (view?.parent as? ViewGroup)?.removeView(view)
                    view?.destroy()
                    hide()
                    pageError = true
                    loading = false
                    return true
                }
            }
            configureInteraction(this, interactive)
            web = this
            hasPage = true
            loadUrl(HOME)
        }
    }

    @SuppressLint("ClickableViewAccessibility") // Hidden host consumes touches, has no click action and is excluded from accessibility.
    private fun configureInteraction(view: WebView, interactive: Boolean) {
        view.isFocusable = interactive
        view.isFocusableInTouchMode = interactive
        view.importantForAccessibility = if (interactive) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        view.setOnTouchListener { _, _ -> !interactive }
        if (!interactive) view.clearFocus()
    }

    /**
     * The screen is going away for good (the app was swiped from Recents) while the service
     * still sends to Instagram. Instagram's End and heartbeat live here, so the session stays,
     * holding no Activity (the page moves to the application's context), until the broadcast
     * ends or the next screen takes it back with [adoptKept]. False when there is nothing to keep.
     */
    fun keepWhileLive(): Boolean {
        val live = broadcastId != null &&
            (pendingEnd != null || connectedProfileId in RelayServiceState.value.liveProfileIds)
        if (!live) return false
        hide()
        web?.let { (it.parent as? ViewGroup)?.removeView(it) }
        wrapper?.baseContext = application
        kept = this
        retained = WeakReference(this)
        return true
    }

    /** A kept session whose broadcast is over goes: nothing is left to end or keep alive. */
    private fun releaseIfKept() {
        if (kept !== this) return
        kept = null
        destroy()
    }

    fun detach() {
        // Release of the old Compose host can run after the new host has reparented this view.
        handler.post { if (web?.isAttachedToWindow != true) wrapper?.baseContext = application }
    }

    // MARK: Instagram's API

    /**
     * Runs one action of instagram-api.js, then reads its outcome until it is in. A page that
     * changes in between loses the outcome; that is answered as an error, never sent again.
     */
    private fun api(action: String, input: JSONObject, timeoutMillis: Long, onResult: (JSONObject) -> Unit) {
        val view = web
        if (view == null || loading || !instagramCaptureOrigin(view.url)) {
            onResult(JSONObject().put("state", if (view != null && !loading && !instagramCaptureOrigin(view.url)) "auth" else "error").put("code", "page"))
            return
        }
        val token = "$action-${UUID.randomUUID()}"
        val started = document
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        var done = false
        fun finish(result: JSONObject) {
            if (done) return
            done = true
            onResult(result)
        }
        fun source(name: String, payload: JSONObject) = apiScript.replace("/*ACTION*/''", JSONObject.quote(name))
            .replace("/*TOKEN*/''", JSONObject.quote(token)).replace("/*INPUT*/{}", payload.toString())
        fun answer(raw: String?, retry: () -> Unit) {
            val result = decodeInstagramApi(raw) ?: JSONObject().put("state", "error").put("code", "script")
            if (result.optString("state") == "pending") handler.postDelayed(retry, 500) else finish(result)
        }
        fun poll() {
            val current = web
            if (current == null || document != started) return finish(JSONObject().put("state", "error").put("code", "page"))
            if (SystemClock.elapsedRealtime() > deadline) return finish(JSONObject().put("state", "error").put("code", "timeout"))
            current.evaluateJavascript(source("poll", JSONObject())) { raw -> answer(raw, ::poll) }
        }
        view.evaluateJavascript(source(action, input)) { raw -> answer(raw, ::poll) }
    }

    private fun apiLog(action: String, result: JSONObject) {
        // Only the script's fixed state and code; never addresses, keys or Instagram's text.
        val state = result.optString("state").takeIf { it.matches(Regex("[a-z]{1,12}")) } ?: "?"
        val code = result.optString("code").takeIf { it.matches(Regex("[a-z0-9-]{1,32}")) }
        Log.i(LOG_TAG, "Instagram API: $action $state${code?.let { " $it" } ?: ""}")
    }

    /** One step of preparation, every second from the app: create, or wait for the user. */
    fun advanceSetup(onCaptured: (ProfileEditorState, InstagramCredentials) -> Unit) {
        if (!preparing || !automaticSetup) return
        // No page yet: never wait for one forever, the card offers Retry instead.
        val view = web ?: run {
            if (SystemClock.elapsedRealtime() >= setupDeadline) producerUnavailable = true
            return
        }
        if (signingIn) {
            // No time limit while the user signs in. Leaving the sign-in pages means it is done.
            if (loading || !instagramCaptureOrigin(view.url)) return
            signingIn = false
            visible = false
            setupDeadline = SystemClock.elapsedRealtime() + 60_000
        }
        if (SystemClock.elapsedRealtime() >= setupDeadline || pageError || producerUnavailable || titleTooLong) {
            if (!pageError && !titleTooLong) producerUnavailable = true
            return
        }
        if (loading || creating) return
        if (!instagramCaptureOrigin(view.url)) { beginSignIn(); return }
        val target = captureTarget ?: return
        val ticket = generation
        creating = true
        val input = JSONObject().put("title", desiredTitle).put("audience", desiredAudience.name)
        api("create", input, 20_000) { result ->
            creating = false
            apiLog("create", result)
            val id = instagramBroadcastId(result.optString("broadcastId"))
            val credentials = instagramUploadCredentials(result.optString("uploadUrl"))
            if (ticket != generation || !preparing || captureTarget !== target) {
                // Canceled meanwhile: the broadcast it made must not be left behind.
                if (id != null) api("end", JSONObject().put("broadcastId", id), 8_000) { apiLog("end", it) }
                return@api
            }
            when (result.optString("state")) {
                "ok" -> if (id == null || credentials == null) producerUnavailable = true else {
                    broadcastId = id
                    liveStarted = false
                    preparedTitle = desiredTitle
                    preparedAudience = desiredAudience
                    handler.removeCallbacks(heartbeat)
                    handler.postDelayed(heartbeat, HEARTBEAT_MILLIS)
                    parseInstagramAccount(result.optJSONObject("account"))?.let { reported ->
                        accounts?.let { store -> account = store.save(reported) { account = it } }
                    }
                    hide()
                    onCaptured(target, credentials)
                }
                "auth", "blocked" -> beginSignIn()
                else -> if (result.optString("code") == "input") titleTooLong = true else producerUnavailable = true
            }
        }
    }

    /**
     * Instagram wants the user: its sign-in, verification or captcha, in Instagram's ordinary
     * phone layout, as in any app's Instagram sign-in.
     */
    private fun beginSignIn() {
        visible = true
        signingIn = true
        setupDeadline = SystemClock.elapsedRealtime() + 60_000
        val view = web ?: return
        // A verification page under way stays; a page that keeps asking is shown as it is.
        if (!instagramCaptureOrigin(view.url) || signInLoads >= 2) return
        signInLoads++
        Log.i(LOG_TAG, "Instagram sign-in")
        view.loadUrl(LOGIN)
    }

    /** Ends a created broadcast nobody went live with, so it does not linger on Instagram. */
    private fun discardDraft() {
        val id = broadcastId ?: return
        if (liveStarted) return
        broadcastId = null
        handler.removeCallbacks(heartbeat)
        api("end", JSONObject().put("broadcastId", id), 8_000) { apiLog("discard", it) }
    }

    fun reload() {
        val target = captureTarget
        if (automaticSetup && target != null) {
            web?.loadUrl(HOME)
            prepare(target, desiredTitle, desiredAudience)
        } else web?.reload()
    }

    fun retryOpenProducer() {
        val target = captureTarget ?: return
        prepare(target, desiredTitle, desiredAudience)
    }

    // MARK: Going live

    /** Called only by the app's explicit Start action, never by opening or restoring a page. */
    fun requestPublish(profileId: String) {
        if (ending || pendingPublish?.profileId == profileId) return
        val id = broadcastId
        if (!hasConnection(profileId) || id == null) {
            publishStatus = R.string.instagram_publish_failed
            return
        }
        cancelPublish()
        hide()
        pendingPublish = InstagramPublishRequest(profileId, id, SystemClock.elapsedRealtime() + 90_000)
        publishing = true
        lastPublishState = null
        publicationConfirmation = null
        publishState("request")
        publishStatus = R.string.instagram_waiting_video
        handler.post(publishTick)
    }

    fun cancelPublish(profileId: String? = null, failed: Boolean = false) {
        if (profileId != null && pendingPublish?.profileId != profileId) return
        pendingPublish = null
        publishing = false
        publishStatus = if (failed) R.string.instagram_publish_failed else null
        handler.removeCallbacks(publishTick)
    }

    private fun publishState(state: String) {
        if (state != lastPublishState) {
            Log.i(LOG_TAG, "Instagram publication: $state")
            lastPublishState = state
        }
    }

    private fun pollPublish() {
        val request = pendingPublish ?: return
        val now = SystemClock.elapsedRealtime()
        val active = request.profileId in RelayServiceState.value.liveProfileIds
        if (!request.valid(now, active) || broadcastId != request.broadcastId) {
            publishState("expired")
            cancelPublish(failed = active)
            return
        }
        if (starting) return
        val output = RelayServiceState.value.snapshot.output(request.profileId)
        if (output == null || output.status !in LIVE_OUTPUT_STATUSES || output.outboundBytes <= 0) {
            publishState("video-waiting")
            return
        }
        // Instagram goes live with what its ingest has received: give the video a moment first.
        if (!request.videoArrived(now) || !request.mayTry(now)) return
        starting = true
        publishStatus = R.string.instagram_publish_starting
        api("start", JSONObject().put("broadcastId", request.broadcastId), 15_000) { result ->
            starting = false
            apiLog("start", result)
            if (pendingPublish !== request) return@api
            when (result.optString("state")) {
                "ok" -> {
                    liveStarted = true
                    pendingPublish = null
                    publishing = false
                    handler.removeCallbacks(publishTick)
                    publicationConfirmation = InstagramPublicationConfirmation(request.profileId, SystemClock.elapsedRealtime())
                    publishStatus = R.string.instagram_publish_live
                    publishState("live")
                }
                "auth" -> { publishState("auth"); cancelPublish(failed = true) }
                // Instagram may not have the video yet: try again until the request expires.
                else -> { publishState("retry"); request.tried(SystemClock.elapsedRealtime()) }
            }
        }
    }

    /** Heartbeat: keeps the broadcast alive and says whether it is still live. */
    private fun checkBroadcast() {
        val id = broadcastId ?: return
        if (checking || ending) return
        checking = true
        api("status", JSONObject().put("broadcastId", id), 8_000) { result ->
            checking = false
            if (broadcastId != id || result.optString("state") != "ok") return@api
            val status = result.optString("broadcastStatus")
            val profileId = connectedProfileId
            if (status in setOf("stopped", "hard_stop")) {
                Log.i(LOG_TAG, "Instagram broadcast: $status")
                broadcastId = null
                if (liveStarted) {
                    publicationConfirmation = null
                    publishStatus = R.string.instagram_publish_failed
                }
                liveStarted = false
                releaseIfKept()
                return@api
            }
            if (!liveStarted || profileId == null || pendingPublish != null) return@api
            val live = status == "active" && profileId in RelayServiceState.value.liveProfileIds
            val since = publicationConfirmation?.takeIf { it.profileId == profileId }?.sinceElapsedMillis
            publicationConfirmation = if (live) InstagramPublicationConfirmation(profileId, since ?: SystemClock.elapsedRealtime()) else null
            publishStatus = if (live) R.string.instagram_publish_live else R.string.instagram_publish_failed
            if (live && commentsWanted) readComments(id)
        }
    }

    /** Viewers' comments for the pilot's screen; never part of the broadcast. */
    private fun readComments(id: String) {
        if (readingComments) return
        if (commentsBroadcastId != id) {
            // A new broadcast starts with an empty list.
            commentsBroadcastId = id
            commentsSince = 0
            comments = emptyList()
        }
        readingComments = true
        // A second back, so a comment written in the same second as the last one is not missed;
        // the merge drops the repeats.
        val since = (commentsSince - 1).coerceAtLeast(0)
        api("comments", JSONObject().put("broadcastId", id).put("since", since), 8_000) { result ->
            readingComments = false
            if (commentsBroadcastId != id || result.optString("state") != "ok") return@api
            val latest = instagramComments(result)
            latest.maxOfOrNull { it.at }?.let { commentsSince = maxOf(commentsSince, it) }
            comments = mergeComments(comments, latest)
        }
    }

    // MARK: Ending

    /** Instagram's end runs before the ingest is cut, within 8 seconds. */
    private fun requestEnd(profileId: String, onFinished: (Boolean) -> Unit) {
        if (pendingEnd != null) return
        val id = broadcastId
        if (id == null) { onFinished(false); return }
        cancelPublish()
        lastEndProfileId = profileId
        endFinished = onFinished
        val request = InstagramEndRequest(profileId, id, SystemClock.elapsedRealtime() + 8_000)
        pendingEnd = request
        ending = true
        publishStatus = R.string.instagram_end_starting
        api("end", JSONObject().put("broadcastId", id), 8_000) { result ->
            apiLog("end", result)
            if (pendingEnd === request) finishEnd(result.optString("state") == "ok")
        }
        handler.postDelayed({ if (pendingEnd === request) finishEnd(false) }, 8_500)
    }

    fun retryEnd() {
        val profileId = lastEndProfileId ?: return
        requestEnd(profileId) { }
    }

    private fun finishEnd(success: Boolean) {
        if (pendingEnd == null) return
        pendingEnd = null
        ending = false
        publishStatus = if (success) R.string.instagram_end_done else R.string.instagram_end_failed
        val callback = endFinished
        endFinished = null
        if (success) {
            connectedProfileId = null
            broadcastId = null
            liveStarted = false
            publicationConfirmation = null
            handler.removeCallbacks(heartbeat)
        }
        callback?.invoke(success)
        // Without its screen nobody can try the End again, and the ingest is cut either way.
        releaseIfKept()
    }

    /**
     * Signs this app out of Instagram so another account can connect: a broadcast nobody went
     * live with is ended first, then the page, its cookies and its storage go.
     */
    fun signOut(onDone: () -> Unit) {
        Log.i(LOG_TAG, "Instagram sign-out")
        val id = broadcastId?.takeIf { !liveStarted }
        if (id == null || web == null) { clearWebSession(); onDone(); return }
        broadcastId = null
        handler.removeCallbacks(heartbeat)
        var done = false
        fun finish() { if (!done) { done = true; clearWebSession(); onDone() } }
        api("end", JSONObject().put("broadcastId", id), 5_000) { apiLog("discard", it); finish() }
        handler.postDelayed(::finish, 5_500)
    }

    fun clearWebSession() {
        accounts?.clear()
        account = null
        hide()
        web?.clearCache(true)
        destroy()
        CookieManager.getInstance().removeAllCookies { CookieManager.getInstance().flush() }
        android.webkit.WebStorage.getInstance().deleteAllData()
    }

    fun destroy() {
        if (pendingEnd != null) finishEnd(false)
        if (retained?.get() === this) retained = null
        cancelPublish()
        handler.removeCallbacks(heartbeat)
        document++
        pageGeneration++
        hasPage = false
        generation++
        creating = false
        starting = false
        checking = false
        connectedProfileId = null
        broadcastId = null
        liveStarted = false
        preparedTitle = null
        preparedAudience = null
        preparing = false
        automaticSetup = false
        signingIn = false
        captureTarget = null
        web?.apply { (parent as? ViewGroup)?.removeView(this); stopLoading(); destroy() }
        web = null
        wrapper?.baseContext = application
        wrapper = null
    }

    companion object {
        /** Whether this app's web storage holds an Instagram sign-in: looks at cookie names only. */
        fun hasSignedInSession(): Boolean = try {
            instagramSignedInCookies(CookieManager.getInstance().getCookie(HOME))
        } catch (_: RuntimeException) {
            false
        }

        private const val HOME = "https://www.instagram.com/"
        private const val LOGIN = "https://www.instagram.com/accounts/login/"
        /** Live Producer sends its heartbeat every few seconds (the create answer asks for 3). */
        private const val HEARTBEAT_MILLIS = 3_000L

        // A notification may finish the retained page; no Activity or destroyed ViewModel is retained.
        private var retained: WeakReference<InstagramProducerSession>? = null
        /** Main thread only: the session [keepWhileLive] kept after its screen went away. */
        private var kept: InstagramProducerSession? = null

        /** The session a screen that went away kept, for the new screen to take over. */
        fun adoptKept(): InstagramProducerSession? = kept.also { kept = null }

        /** The service stopped: nothing is sent to Instagram any more, so nothing is kept. */
        fun releaseKept() {
            val session = kept ?: return
            kept = null
            session.destroy()
        }

        fun singlePublicationConfirmed(profileIds: List<String>, snapshot: RelaySnapshot): Boolean {
            val profileId = profileIds.singleOrNull() ?: return false
            return instagramConfirmedOutput(profileId, snapshot.output(profileId), retained?.get()?.publicationConfirmation)
        }

        fun profileToEnd(profileIds: List<String>): String? = retained?.get()?.connectedProfileId?.takeIf { it in profileIds }

        fun endConnected(profileId: String, onFinished: (Boolean) -> Unit) {
            val session = retained?.get()
            if (session?.connectedProfileId != profileId) onFinished(false)
            else session.requestEnd(profileId, onFinished)
        }
    }
}
