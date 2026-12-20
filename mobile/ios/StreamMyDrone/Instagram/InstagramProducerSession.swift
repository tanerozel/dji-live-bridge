import Foundation
import Observation
import os
import UIKit
import WebKit

/// Who a captured Instagram connection is for: an editor's profile, and the Go live it resumes.
final class InstagramCaptureTarget {
    let profile: DestinationProfile?
    /// Only a Go live request, never an ordinary connection edit, resumes after capture.
    var startRequest: BroadcastStartRequest?

    init(profile: DestinationProfile?, startRequest: BroadcastStartRequest? = nil) {
        self.profile = profile
        self.startRequest = startRequest
    }
}

/**
 * Instagram Live through Instagram's own web API, called from inside a retained, signed-in
 * www.instagram.com page (Resources/Instagram/instagram-api.js, the Android app's script) with the
 * page's own session, exactly as Live Producer calls it. The iOS counterpart of the Android app's
 * InstagramProducerSession: Connect creates a broadcast and saves its ingest; the app's Start goes
 * live once video reaches Instagram; End ends it before the ingest is cut. The page shows only
 * when Instagram needs the user to sign in, in its ordinary phone layout.
 */
@MainActor
@Observable
final class InstagramProducerSession {
    private(set) var visible = false
    private(set) var loading = true
    private(set) var pageError = false
    private(set) var host = "instagram.com"
    private(set) var producerUnavailable = false
    private(set) var hasPage = false
    /// A string key: what Instagram's start or end is doing, or nil.
    private(set) var publishStatus: String?
    private(set) var publishing = false
    private(set) var ending = false
    private(set) var preparing = false
    private(set) var titleTooLong = false
    private(set) var publicationConfirmation: InstagramPublicationConfirmation?
    private(set) var captureTarget: InstagramCaptureTarget?
    /// Instagram asked the user to sign in or verify; the page shows until that is done.
    private(set) var signingIn = false
    /// The account this phone is signed in to, once a connection has named it.
    private(set) var account: InstagramAccount?
    /// Viewers' comments on the live broadcast, oldest first; read only while `commentsWanted`.
    private(set) var comments: [LiveComment] = []
    /// The pilot's screen shows comments: the heartbeat reads them too.
    @ObservationIgnored var commentsWanted = false
    @ObservationIgnored private var commentsBroadcastId: String?
    @ObservationIgnored private var commentsSince: Int64 = 0
    @ObservationIgnored private var readingComments = false
    /// Whether the app's web storage holds an Instagram sign-in; only cookie names are looked at.
    private(set) var signedIn = false
    private(set) var signingOut = false

    /// The relay's state, for publishing only while video reaches Instagram.
    @ObservationIgnored var relayState: () -> RelayUiState = { RelayUiState() }
    /// A captured connection; the app saves it, then calls `connected`.
    @ObservationIgnored var onCaptured: ((InstagramCaptureTarget, InstagramCredentials) -> Void)?

    @ObservationIgnored private var web: WKWebView?
    @ObservationIgnored private var delegate: WebDelegate?
    @ObservationIgnored private var apiScript = ""
    @ObservationIgnored private var document = 0
    @ObservationIgnored private var generation = 0
    @ObservationIgnored private var automaticSetup = false
    @ObservationIgnored private var setupDeadline: TimeInterval = 0
    /// Sign-in pages opened for this preparation; a page that keeps asking is shown as it is.
    @ObservationIgnored private var signInLoads = 0
    @ObservationIgnored private var desiredAudience: InstagramAudience = .practice
    @ObservationIgnored private var preparedAudience: InstagramAudience?
    @ObservationIgnored private var desiredTitle = "Stream My Drone"
    @ObservationIgnored private var preparedTitle: String?
    @ObservationIgnored private var connectedProfileId: String?
    /// The broadcast Instagram created for the saved ingest; nil when there is none.
    @ObservationIgnored private var broadcastId: String?
    /// Instagram's start answered; the broadcast is public or practice-live, not a draft.
    @ObservationIgnored private var liveStarted = false
    @ObservationIgnored private var creating = false
    @ObservationIgnored private var starting = false
    @ObservationIgnored private var checking = false
    @ObservationIgnored private var automation: Task<Void, Never>?
    @ObservationIgnored private var heartbeatTask: Task<Void, Never>?

    @ObservationIgnored private var pendingPublish: InstagramPublishRequest?
    @ObservationIgnored private var lastPublishState: String?
    @ObservationIgnored private var publishTask: Task<Void, Never>?

    @ObservationIgnored private var pendingEnd: InstagramEndRequest?
    @ObservationIgnored private var endFinished: ((Bool) -> Void)?
    @ObservationIgnored private var lastEndProfileId: String?

    @ObservationIgnored private let accounts = InstagramAccountStore()

    private static let home = URL(string: "https://www.instagram.com/")!
    private static let login = URL(string: "https://www.instagram.com/accounts/login/")!
    private static let log = Logger(subsystem: "com.streammydrone.app", category: "instagram")
    /// Live Producer sends its heartbeat every few seconds (the create answer asks for 3).
    private static let heartbeatSeconds: Double = 3

    private var now: TimeInterval { ProcessInfo.processInfo.systemUptime }

    init() {
        account = accounts.load()
        refreshSignedIn()
    }

    // MARK: Title and audience

    func setupTitle(_ title: String, force: Bool = false) {
        guard let normalized = try? validateBroadcastTitle(title) else { return }
        if normalized != desiredTitle || force {
            desiredTitle = normalized
            titleTooLong = false
        }
    }

    /// Why the hidden preparation stopped, as a string key, or nil while it is on its way.
    var setupProblem: String? {
        guard preparing, automaticSetup else { return nil }
        if titleTooLong { return "broadcast_title_instagram_error" }
        if pageError { return "instagram_error_page" }
        return producerUnavailable ? "instagram_setup_unavailable" : nil
    }

    func rejectsTitle(_ title: String) -> Bool { titleTooLong && desiredTitle == title }

    /// True when the created broadcast already has this title and audience.
    func prepareForTitle(profileId: String, title: String, audience: InstagramAudience) -> Bool {
        guard let normalized = try? validateBroadcastTitle(title) else { return false }
        if hasConnection(profileId) && preparedTitle == normalized && preparedAudience == audience { return true }
        desiredAudience = audience
        setupTitle(normalized, force: true)
        return false
    }

    func hasConnection(_ profileId: String) -> Bool {
        connectedProfileId == profileId && broadcastId != nil && !liveStarted && web != nil && !pageError
    }

    func connected(_ profileId: String) {
        connectedProfileId = profileId
        publicationConfirmation = nil
        lastEndProfileId = nil
        publishStatus = nil
    }

    var connectedProfile: String? { connectedProfileId }

    // MARK: Setup

    /// Creating starts only after the app's own Connect or Start confirmation.
    func prepare(_ target: InstagramCaptureTarget, title: String, audience: InstagramAudience) {
        setupTitle(title, force: true)
        desiredAudience = audience
        resetSetup(target)
        automaticSetup = true
        preparing = true
        visible = false
        setupDeadline = now + 60
        signInLoads = 0
        signingIn = false
        // An unused earlier broadcast is ended: every Start gets a broadcast of its own.
        discardDraft()
        connectedProfileId = nil
        preparedTitle = nil
        preparedAudience = nil
        if let web {
            if !instagramCaptureOrigin(web.url) { load(Self.home) }
        } else {
            _ = webView()
        }
        startAutomation()
    }

    private func resetSetup(_ target: InstagramCaptureTarget?) {
        captureTarget = target
        creating = false
        producerUnavailable = false
        generation += 1
    }

    /// Shows Instagram's page: to resolve a problem, sign in, or look at it.
    func show(_ target: InstagramCaptureTarget? = nil) {
        _ = webView()
        if preparing && (target == nil || target === captureTarget) { visible = true; return }
        resetSetup(target)
        automaticSetup = false
        preparing = target != nil
        visible = true
    }

    func cancelSetup() {
        captureTarget?.startRequest = nil
        hide()
    }

    func hide() {
        visible = false
        preparing = false
        automaticSetup = false
        signingIn = false
        captureTarget = nil
        generation += 1
        automation?.cancel()
        automation = nil
    }

    private func startAutomation() {
        automation?.cancel()
        automation = Task { [weak self] in
            while let self, self.preparing, !Task.isCancelled {
                self.advanceSetup()
                try? await Task.sleep(for: .seconds(1))
            }
        }
    }

    // MARK: Web view

    /// The retained page, created on first use, in Instagram's ordinary phone layout. Instagram's
    /// page needs JavaScript; no native script bridge, message handler or content blocker is installed.
    func webView() -> WKWebView {
        if let web { return web }
        if let url = Bundle.main.url(forResource: "instagram-api", withExtension: "js"),
           let source = try? String(contentsOf: url, encoding: .utf8) {
            apiScript = source
        }
        let configuration = WKWebViewConfiguration()
        // Sign-in cookies persist like a browser's; "Sign out of Instagram" removes them.
        configuration.websiteDataStore = .default()
        configuration.defaultWebpagePreferences.preferredContentMode = .mobile
        configuration.preferences.javaScriptCanOpenWindowsAutomatically = false
        configuration.mediaTypesRequiringUserActionForPlayback = .all
        configuration.dataDetectorTypes = []
        let view = WKWebView(frame: UIScreen.main.bounds, configuration: configuration)
        view.isInspectable = false
        view.allowsLinkPreview = false
        view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        let delegate = WebDelegate(session: self)
        view.navigationDelegate = delegate
        view.uiDelegate = delegate
        self.delegate = delegate
        web = view
        hasPage = true
        load(Self.home)
        return view
    }

    /// A page asked for counts as loading at once, so no step reads the page it replaces.
    private func load(_ url: URL) {
        guard let web else { return }
        loading = true
        web.load(URLRequest(url: url))
    }

    /// Moves the page into `container`; the hidden host never takes touches or VoiceOver focus.
    func place(in container: UIView, interactive: Bool) {
        let view = webView()
        if view.superview !== container {
            view.removeFromSuperview()
            view.frame = container.bounds
            container.addSubview(view)
        }
        view.isUserInteractionEnabled = interactive
        view.accessibilityElementsHidden = !interactive
        if !interactive { view.endEditing(true) }
    }

    fileprivate func pageStarted(_ url: URL?) {
        document += 1
        loading = true
        pageError = false
        // A new page, such as Instagram's own after signing in, gets fresh time and another try:
        // signing in is all the user has to do.
        if preparing && automaticSetup {
            producerUnavailable = false
            setupDeadline = now + 60
        }
        host = url?.host ?? "instagram.com"
    }

    fileprivate func pageFinished(_ view: WKWebView) {
        loading = false
        host = view.url?.host ?? host
    }

    fileprivate func pageFailed() {
        pageError = true
        loading = false
    }

    /// A crashed page must not take the relay down; it starts over on the next use.
    fileprivate func pageTerminated() {
        cancelPublish(failed: pendingPublish != nil)
        if pendingEnd != nil { finishEnd(false) }
        web?.removeFromSuperview()
        web = nil
        delegate = nil
        hasPage = false
        hide()
        pageError = true
        loading = false
    }

    // MARK: Instagram's API

    /**
     * Runs one action of instagram-api.js, then reads its outcome until it is in. A page that
     * changes in between loses the outcome; that is answered as an error, never sent again.
     */
    private func api(_ action: String, _ input: [String: Any], timeout: TimeInterval,
                     _ completion: @escaping @MainActor ([String: Any]) -> Void) {
        guard let view = web, !loading, instagramCaptureOrigin(view.url) else {
            let signedOut = web != nil && !loading && !instagramCaptureOrigin(web?.url)
            return completion(["state": signedOut ? "auth" : "error", "code": "page"])
        }
        let token = "\(action)-\(UUID().uuidString)"
        let started = document
        let deadline = now + timeout
        let payload = (try? JSONSerialization.data(withJSONObject: input)).map { String(decoding: $0, as: UTF8.self) } ?? "{}"
        func source(_ name: String, _ input: String) -> String {
            apiScript.replacingOccurrences(of: "/*ACTION*/''", with: javaScriptLiteral(name))
                .replacingOccurrences(of: "/*TOKEN*/''", with: javaScriptLiteral(token))
                .replacingOccurrences(of: "/*INPUT*/{}", with: input)
        }
        Task { [weak self] in
            var script = source(action, payload)
            while let self {
                guard let current = self.web, self.document == started else { return completion(["state": "error", "code": "page"]) }
                let raw = await Self.evaluate(current, script)
                let result = decodeInstagramApi(raw) ?? ["state": "error", "code": "script"]
                if result["state"] as? String != "pending" { return completion(result) }
                if self.now > deadline { return completion(["state": "error", "code": "timeout"]) }
                script = source("poll", "{}")
                try? await Task.sleep(for: .milliseconds(500))
            }
        }
    }

    private static func evaluate(_ view: WKWebView, _ source: String) async -> String? {
        await withCheckedContinuation { continuation in
            view.evaluateJavaScript(source) { result, error in continuation.resume(returning: error == nil ? result as? String : nil) }
        }
    }

    private func apiLog(_ action: String, _ result: [String: Any]) {
        // Only the script's fixed state and code; never addresses, keys or Instagram's text.
        let state = (result["state"] as? String).flatMap { $0.range(of: "^[a-z]{1,12}$", options: .regularExpression) != nil ? $0 : nil } ?? "?"
        let code = (result["code"] as? String).flatMap { $0.range(of: "^[a-z0-9-]{1,32}$", options: .regularExpression) != nil ? $0 : nil }
        Self.log.info("Instagram API: \(action, privacy: .public) \(state, privacy: .public)\(code.map { " \($0)" } ?? "", privacy: .public)")
    }

    /// One step of preparation, every second: create, or wait for the user.
    private func advanceSetup() {
        guard preparing, automaticSetup else { return }
        // No page yet: never wait for one forever, the card offers Retry instead.
        guard let view = web else {
            if now >= setupDeadline { producerUnavailable = true }
            return
        }
        if signingIn {
            // No time limit while the user signs in. Leaving the sign-in pages means it is done.
            guard !loading, instagramCaptureOrigin(view.url) else { return }
            signingIn = false
            visible = false
            setupDeadline = now + 60
        }
        if now >= setupDeadline || pageError || producerUnavailable || titleTooLong {
            if !pageError && !titleTooLong { producerUnavailable = true }
            return
        }
        guard !loading, !creating else { return }
        guard instagramCaptureOrigin(view.url) else { return beginSignIn() }
        guard let target = captureTarget else { return }
        let ticket = generation
        creating = true
        api("create", ["title": desiredTitle, "audience": desiredAudience.rawValue], timeout: 20) { [weak self] result in
            guard let self else { return }
            self.creating = false
            self.apiLog("create", result)
            let id = instagramBroadcastId(result["broadcastId"])
            let credentials = (result["uploadUrl"] as? String).flatMap(instagramUploadCredentials)
            guard ticket == self.generation, self.preparing, self.captureTarget === target else {
                // Canceled meanwhile: the broadcast it made must not be left behind.
                if let id { self.api("end", ["broadcastId": id], timeout: 8) { [weak self] in self?.apiLog("end", $0) } }
                return
            }
            switch result["state"] as? String {
            case "ok":
                guard let id, let credentials else { self.producerUnavailable = true; return }
                self.broadcastId = id
                self.liveStarted = false
                self.preparedTitle = self.desiredTitle
                self.preparedAudience = self.desiredAudience
                self.startHeartbeat()
                self.signedIn = true
                if let reported = parseInstagramAccount(result["account"]) {
                    self.account = self.accounts.save(reported) { [weak self] in self?.account = $0 }
                }
                self.hide()
                self.onCaptured?(target, credentials)
            case "auth", "blocked":
                self.beginSignIn()
            default:
                if result["code"] as? String == "input" { self.titleTooLong = true } else { self.producerUnavailable = true }
            }
        }
    }

    /// Instagram wants the user: its sign-in, verification or captcha, in Instagram's ordinary
    /// phone layout, as in any app's Instagram sign-in.
    private func beginSignIn() {
        visible = true
        signingIn = true
        setupDeadline = now + 60
        guard let view = web else { return }
        // A verification page under way stays; a page that keeps asking is shown as it is.
        guard instagramCaptureOrigin(view.url), signInLoads < 2 else { return }
        signInLoads += 1
        Self.log.info("Instagram sign-in")
        load(Self.login)
    }

    /// Ends a created broadcast nobody went live with, so it does not linger on Instagram.
    private func discardDraft() {
        guard let id = broadcastId, !liveStarted else { return }
        broadcastId = nil
        stopHeartbeat()
        api("end", ["broadcastId": id], timeout: 8) { [weak self] in self?.apiLog("discard", $0) }
    }

    func reload() {
        if automaticSetup, let target = captureTarget {
            load(Self.home)
            prepare(target, title: desiredTitle, audience: desiredAudience)
        } else {
            web?.reload()
        }
    }

    func retryOpenProducer() {
        guard let target = captureTarget else { return }
        prepare(target, title: desiredTitle, audience: desiredAudience)
    }

    // MARK: Going live

    /// Called only by the app's explicit Start, never by opening or restoring a page.
    func requestPublish(_ profileId: String) {
        if ending || pendingPublish?.profileId == profileId { return }
        guard hasConnection(profileId), let id = broadcastId else {
            publishStatus = "instagram_publish_failed"
            return
        }
        cancelPublish()
        hide()
        pendingPublish = InstagramPublishRequest(profileId: profileId, broadcastId: id, deadline: now + 90)
        publishing = true
        lastPublishState = nil
        publicationConfirmation = nil
        publishState("request")
        publishStatus = "instagram_waiting_video"
        publishTask = Task { [weak self] in
            while let self, self.pendingPublish != nil, !Task.isCancelled {
                self.pollPublish()
                try? await Task.sleep(for: .seconds(1))
            }
        }
    }

    func cancelPublish(_ profileId: String? = nil, failed: Bool = false) {
        if let profileId, pendingPublish?.profileId != profileId { return }
        pendingPublish = nil
        publishing = false
        publishStatus = failed ? "instagram_publish_failed" : nil
        publishTask?.cancel()
        publishTask = nil
    }

    private func isLive(_ profileId: String) -> Bool { relayState().liveProfileIds.contains(profileId) }

    private func publishState(_ state: String) {
        guard state != lastPublishState else { return }
        Self.log.info("Instagram publication: \(state, privacy: .public)")
        lastPublishState = state
    }

    private func pollPublish() {
        guard let request = pendingPublish else { return }
        let active = isLive(request.profileId)
        guard request.valid(now: now, active: active), broadcastId == request.broadcastId else {
            publishState("expired")
            return cancelPublish(failed: active)
        }
        if starting { return }
        guard let output = relayState().snapshot.output(request.profileId),
              liveOutputStatuses.contains(output.status), output.outboundBytes > 0 else {
            return publishState("video-waiting")
        }
        // Instagram goes live with what its ingest has received: give the video a moment first.
        guard request.videoArrived(now: now), request.mayTry(now: now) else { return }
        starting = true
        publishStatus = "instagram_publish_starting"
        api("start", ["broadcastId": request.broadcastId], timeout: 15) { [weak self] result in
            guard let self else { return }
            self.starting = false
            self.apiLog("start", result)
            guard self.pendingPublish === request else { return }
            switch result["state"] as? String {
            case "ok":
                self.liveStarted = true
                self.pendingPublish = nil
                self.publishing = false
                self.publishTask?.cancel()
                self.publishTask = nil
                self.publicationConfirmation = InstagramPublicationConfirmation(profileId: request.profileId, since: self.now)
                self.publishStatus = "instagram_publish_live"
                self.publishState("live")
            case "auth":
                self.publishState("auth")
                self.cancelPublish(failed: true)
            default:
                // Instagram may not have the video yet: try again until the request expires.
                self.publishState("retry")
                request.tried(now: self.now)
            }
        }
    }

    private func startHeartbeat() {
        heartbeatTask?.cancel()
        heartbeatTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(Self.heartbeatSeconds))
                guard let self, self.broadcastId != nil, !Task.isCancelled else { return }
                self.checkBroadcast()
            }
        }
    }

    private func stopHeartbeat() {
        heartbeatTask?.cancel()
        heartbeatTask = nil
    }

    /// Live Producer's heartbeat: keeps the broadcast alive and says whether it is still live.
    private func checkBroadcast() {
        guard let id = broadcastId, !checking, !ending else { return }
        checking = true
        api("status", ["broadcastId": id], timeout: 8) { [weak self] result in
            guard let self else { return }
            self.checking = false
            guard self.broadcastId == id, result["state"] as? String == "ok" else { return }
            let status = result["broadcastStatus"] as? String ?? "unknown"
            if status == "stopped" || status == "hard_stop" {
                Self.log.info("Instagram broadcast: \(status, privacy: .public)")
                self.broadcastId = nil
                self.stopHeartbeat()
                if self.liveStarted {
                    self.publicationConfirmation = nil
                    self.publishStatus = "instagram_publish_failed"
                }
                self.liveStarted = false
                return
            }
            guard self.liveStarted, let profileId = self.connectedProfileId, self.pendingPublish == nil else { return }
            let live = status == "active" && self.isLive(profileId)
            let since = self.publicationConfirmation.flatMap { $0.profileId == profileId ? $0.since : nil }
            self.publicationConfirmation = live ? InstagramPublicationConfirmation(profileId: profileId, since: since ?? self.now) : nil
            self.publishStatus = live ? "instagram_publish_live" : "instagram_publish_failed"
            if live && self.commentsWanted { self.readComments(id) }
        }
    }

    /// Viewers' comments for the pilot's screen; never part of the broadcast.
    private func readComments(_ id: String) {
        guard !readingComments else { return }
        if commentsBroadcastId != id {
            // A new broadcast starts with an empty list.
            commentsBroadcastId = id
            commentsSince = 0
            comments = []
        }
        readingComments = true
        // A second back, so a comment written in the same second as the last one is not missed;
        // the merge drops the repeats.
        let since = max(commentsSince - 1, 0)
        api("comments", ["broadcastId": id, "since": since], timeout: 8) { [weak self] result in
            guard let self else { return }
            self.readingComments = false
            guard self.commentsBroadcastId == id, result["state"] as? String == "ok" else { return }
            let latest = instagramComments(result)
            if let newest = latest.map(\.at).max() { self.commentsSince = max(self.commentsSince, newest) }
            self.comments = mergeLiveComments(self.comments, latest)
        }
    }

    // MARK: Ending

    /// Instagram's end runs before the ingest is cut, within 8 seconds.
    func requestEnd(_ profileId: String, onFinished: @escaping (Bool) -> Void) {
        guard pendingEnd == nil else { return }
        guard let id = broadcastId else { return onFinished(false) }
        cancelPublish()
        lastEndProfileId = profileId
        endFinished = onFinished
        let request = InstagramEndRequest(profileId: profileId, broadcastId: id, deadline: now + 8)
        pendingEnd = request
        ending = true
        publishStatus = "instagram_end_starting"
        api("end", ["broadcastId": id], timeout: 8) { [weak self] result in
            guard let self else { return }
            self.apiLog("end", result)
            if self.pendingEnd === request { self.finishEnd(result["state"] as? String == "ok") }
        }
        Task { [weak self] in
            try? await Task.sleep(for: .seconds(8.5))
            if let self, self.pendingEnd === request { self.finishEnd(false) }
        }
    }

    func retryEnd() {
        guard let profileId = lastEndProfileId else { return }
        requestEnd(profileId) { _ in }
    }

    /// The profile among `profileIds` whose broadcast this page runs, if any.
    func profileToEnd(_ profileIds: [String]) -> String? {
        connectedProfileId.flatMap { profileIds.contains($0) ? $0 : nil }
    }

    private func finishEnd(_ success: Bool) {
        guard pendingEnd != nil else { return }
        pendingEnd = nil
        ending = false
        publishStatus = success ? "instagram_end_done" : "instagram_end_failed"
        let callback = endFinished
        endFinished = nil
        if success {
            connectedProfileId = nil
            broadcastId = nil
            liveStarted = false
            publicationConfirmation = nil
            stopHeartbeat()
        }
        callback?(success)
    }

    // MARK: Signing out

    /// Looks at the names of this app's Instagram cookies only, never at their values.
    func refreshSignedIn() {
        WKWebsiteDataStore.default().httpCookieStore.getAllCookies { [weak self] cookies in
            let names = cookies.filter { $0.domain == "instagram.com" || $0.domain.hasSuffix(".instagram.com") }.map(\.name)
            Task { @MainActor [weak self] in self?.signedIn = instagramSignedInCookies(names) }
        }
    }

    /**
     * Signs this app out of Instagram so another account can connect: a broadcast nobody went
     * live with is ended first, then the page, its cookies and its storage go.
     */
    func signOut(_ onDone: @escaping () -> Void) {
        Self.log.info("Instagram sign-out")
        signingOut = true
        var done = false
        let finish: () -> Void = { [weak self] in
            guard !done else { return }
            done = true
            self?.clearWebSession {
                self?.signingOut = false
                onDone()
            }
        }
        guard let id = broadcastId, !liveStarted, web != nil else { return finish() }
        broadcastId = nil
        stopHeartbeat()
        api("end", ["broadcastId": id], timeout: 5) { [weak self] result in
            self?.apiLog("discard", result)
            finish()
        }
        Task {
            try? await Task.sleep(for: .seconds(5.5))
            finish()
        }
    }

    /// Signs out of Instagram in this app: cookies, storage, the retained page and the account all go.
    func clearWebSession(_ onDone: (() -> Void)? = nil) {
        accounts.clear()
        account = nil
        signedIn = false
        hide()
        destroy()
        let store = WKWebsiteDataStore.default()
        store.removeData(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(), modifiedSince: .distantPast) { [weak self] in
            self?.refreshSignedIn()
            onDone?()
        }
    }

    func destroy() {
        if pendingEnd != nil { finishEnd(false) }
        cancelPublish()
        stopHeartbeat()
        document += 1
        hasPage = false
        generation += 1
        creating = false
        starting = false
        checking = false
        connectedProfileId = nil
        broadcastId = nil
        liveStarted = false
        preparedTitle = nil
        preparedAudience = nil
        preparing = false
        automaticSetup = false
        signingIn = false
        captureTarget = nil
        automation?.cancel()
        web?.stopLoading()
        web?.removeFromSuperview()
        web = nil
        delegate = nil
    }

    /// The navigation and UI callbacks, kept apart so the observable session stays a plain class.
    @MainActor
    private final class WebDelegate: NSObject, WKNavigationDelegate, WKUIDelegate {
        weak var session: InstagramProducerSession?

        init(session: InstagramProducerSession) { self.session = session }

        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                     preferences: WKWebpagePreferences) async -> (WKNavigationActionPolicy, WKWebpagePreferences) {
            // Instagram's own frames load what they need; the page itself stays on Instagram.
            guard navigationAction.targetFrame?.isMainFrame ?? true else { return (.allow, preferences) }
            preferences.preferredContentMode = .mobile
            return (instagramNavigationAllowed(navigationAction.request.url) ? .allow : .cancel, preferences)
        }

        func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
            session?.pageStarted(webView.url)
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            session?.pageFinished(webView)
        }

        func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
            if !Self.superseded(error) { session?.pageFailed() }
        }

        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
            if !Self.superseded(error) { session?.pageFailed() }
        }

        func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
            session?.pageTerminated()
        }

        /// A load replaced by another, or one the policy above refused, is not a page error.
        private static func superseded(_ error: Error) -> Bool {
            let error = error as NSError
            return (error.domain == NSURLErrorDomain && error.code == NSURLErrorCancelled) ||
                (error.domain == "WebKitErrorDomain" && error.code == 102)
        }

        // No pop-up windows, camera, microphone or file pickers for the page.
        func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                     for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? { nil }

        func webView(_ webView: WKWebView, decideMediaCapturePermissionsFor origin: WKSecurityOrigin,
                     initiatedBy frame: WKFrameInfo, type: WKMediaCaptureType) async -> WKPermissionDecision { .deny }
    }
}
