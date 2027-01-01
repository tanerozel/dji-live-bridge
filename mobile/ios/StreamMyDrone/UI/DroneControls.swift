import SwiftUI

/// Everything over the picture, laid out for an upright phone or one turned sideways.
struct DroneControls: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL
    @Binding var sheet: DroneSheet?
    let showPicture: Bool
    let onPictureOnly: () -> Void
    let onFitToggle: () -> Void
    let onTestVideo: () -> Void
    let onShareReport: () -> Void
    let inspectingVideo: Bool
    /// Banners the user closed (see MessageBanner).
    @State private var closedBanners: Set<String> = []

    var body: some View {
        GeometryReader { geometry in
            let landscape = geometry.size.width > geometry.size.height
            Group {
                if landscape && !showPicture {
                    // Sideways without a picture: the connect card beside the platforms, not
                    // squeezed between the top and bottom rows.
                    HStack(alignment: .top, spacing: Metrics.edge) {
                        VStack(alignment: .leading, spacing: Metrics.gap) {
                            deviceCard.frame(maxWidth: .infinity)
                            chips
                            Spacer(minLength: 0)
                            sidewaysBottom
                        }
                        VStack(spacing: Metrics.gap) {
                            HStack(alignment: .top, spacing: Metrics.gap) {
                                statusCard.frame(maxWidth: .infinity)
                                sideButtons
                            }
                            CenteredScroll { connect }
                            actions
                        }
                    }
                } else if landscape {
                    // Sideways: two columns, each with the whole height, so that the round buttons
                    // on the right take nothing from the messages and platforms on the left.
                    HStack(spacing: Metrics.edge) {
                        VStack(alignment: .leading, spacing: Metrics.gap) {
                            deviceCard.frame(maxWidth: 280, alignment: .leading)
                            chips
                            // Viewers' comments in the space between; the picture is wide here, so
                            // they keep to its left part.
                            commentsOverlay(shadeEnd: 120, shadeFades: true)
                                .frame(maxWidth: 480)
                                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
                            sidewaysBottom.frame(maxWidth: 440).layoutPriority(1)
                        }
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
                        VStack(alignment: .trailing, spacing: Metrics.gap) {
                            statusCard.frame(maxWidth: 220)
                            ViewThatFits(in: .vertical) {
                                sideButtons
                                HStack(spacing: Metrics.gap) { sideButtonList }
                            }
                            .frame(maxHeight: .infinity, alignment: .topTrailing)
                            actions
                        }
                        .frame(width: Metrics.landscapeActionsWidth)
                    }
                } else {
                    VStack(spacing: Metrics.gap) {
                        // The device card a little wider than the state card, as on Android.
                        let cards = geometry.size.width - Metrics.edge * 2 - Metrics.gap
                        HStack(alignment: .top, spacing: Metrics.gap) {
                            deviceCard.frame(width: cards * 1.15 / 2.15)
                            statusCard.frame(width: cards / 2.15)
                        }
                        chips
                        ZStack(alignment: .topTrailing) {
                            // The card takes the middle; the settings button sits above its corner.
                            CenteredScroll { connect.padding(.top, Metrics.sideButton + Metrics.gap) }
                            // Viewers' comments at the bottom left, clear of the side buttons.
                            commentsOverlay(shadeEnd: Metrics.sideButton + Metrics.gap + Metrics.edge, shadeFades: false)
                                .padding(.trailing, Metrics.sideButton + Metrics.gap)
                                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
                            // When the platforms leave too little height, the buttons line up across.
                            ViewThatFits(in: .vertical) {
                                sideButtons
                                HStack(spacing: Metrics.gap) { sideButtonList }
                            }
                        }
                        .frame(maxHeight: .infinity)
                        bottom
                        actions
                    }
                }
            }
            .padding(.horizontal, Metrics.edge)
            .padding(.vertical, Metrics.gap)
        }
        // A closed banner stays closed only while it would show: the next pause or lost link
        // shows it again, as on Android. Here, not on the banner's stack, which turning the phone
        // replaces.
        .onChange(of: MessageBanner.content(model: model, showPicture: showPicture, closed: closedBanners)?.key) { _, key in
            closedBanners = closedBanners.filter { $0 == key || $0 == MessageBanner.powerSaverKey }
        }
        // Closed, the Low Power Mode note stays closed until that mode is turned on again.
        .onChange(of: model.powerSaving) { closedBanners.remove(MessageBanner.powerSaverKey) }
    }

    private var state: RelayUiState { model.relay.state }
    private var testing: Bool { state.testVideoName != nil }

    private var deviceCard: some View {
        DeviceCard(phase: model.phase, testing: testing, camera: model.osmo.selected ? model.osmo.settings?.displayName : nil) { sheet = .details }
    }

    private var statusCard: some View {
        let instagramLive = model.liveDestinations.contains {
            instagramConfirmedOutput(profileId: $0.id, output: state.snapshot.output($0.id), confirmation: model.instagram.publicationConfirmation)
        }
        // Instagram's own start is the moment viewers see the broadcast.
        let since = instagramLive ? model.instagram.publicationConfirmation?.since : nil
        return StatusCard(look: statusLook(phase: model.phase, state: state, target: LiveTarget(model.liveDestinations),
                                           // Twitch and Kick have no broadcast to confirm: the channel is live while it takes the video.
                                           confirmed: instagramLive || model.youtubeViews.values.contains { $0.live }
                                               || model.facebookViews.values.contains { $0.live(state.snapshot) }
                                               || model.liveDestinations.contains {
                                                   [.twitch, .kick].contains($0.kind) && state.snapshot.output($0.id)?.status == "forwarding"
                                               },
                                           liveSince: since ?? state.liveSince,
                                           camera: model.osmo.selected))
    }

    private var chips: some View {
        InfoChips(
            videoSize: showPicture ? model.picture.videoSize : nil,
            bitrateKbps: state.snapshot.bitrateKbps,
            lan: model.lan,
            phoneMicrophone: state.microphoneOn,
            recording: state.recording
        )
    }

    @ViewBuilder private var connect: some View {
        if !showPicture {
            ConnectPanel(inspectingVideo: inspectingVideo, onTestVideo: onTestVideo,
                         onOsmoSetup: { sheet = .osmo }, onShareReport: onShareReport)
                .frame(maxWidth: 420)
                .frame(maxWidth: .infinity)
        }
    }

    private var sideButtons: some View {
        VStack(spacing: Metrics.gap) { sideButtonList }
    }

    @ViewBuilder private var sideButtonList: some View {
        Group {
            let whole = model.picture.shownFit == .whole
            if showPicture {
                GlassIconButton(
                    systemImage: whole ? "arrow.up.left.and.arrow.down.right" : "arrow.down.right.and.arrow.up.left",
                    label: tr(whole ? "picture_fill" : "picture_fit"),
                    action: onFitToggle
                )
            }
            Menu {
                Button { sheet = .language } label: { Label(tr("language"), systemImage: "globe") }
                Button { sheet = .theme } label: { Label(tr("theme"), systemImage: "paintpalette") }
                Button { sheet = .streamDelay } label: { Label(tr("stream_delay"), systemImage: "timer") }
                Button { model.showGuide = true } label: { Label(tr("how_to_use"), systemImage: "questionmark.circle") }
                if model.osmo.selected && model.osmo.isRunning && !state.isLive {
                    Button(action: model.osmo.stop) { Label(tr("osmo_stop"), systemImage: "video.slash") }
                }
                Button(action: onShareReport) { Label(tr("share_report"), systemImage: "square.and.arrow.up") }
                // Not on air: the App Store would take the pilot out of the app mid-broadcast.
                if !state.isLive {
                    Button { openURL(ReviewMoment.writePage) } label: { Label(tr("rate_app"), systemImage: "star") }
                }
            } label: {
                GlassIconLabel(systemImage: "gearshape")
            }
            .accessibilityLabel(tr("settings"))
            if showPicture && (!model.facebookComments.isEmpty || !model.youtubeComments.isEmpty || !model.twitchComments.isEmpty ||
                !model.kickComments.isEmpty || model.liveInstagram) {
                GlassIconButton(
                    systemImage: model.commentsShown ? "text.bubble.fill" : "text.bubble",
                    label: tr(model.commentsShown ? "comments_hide" : "comments_show"),
                    action: { model.setCommentsShown(!model.commentsShown) }
                )
            }
            if showPicture {
                GlassIconButton(systemImage: "photo", label: tr("preview_badge"), action: onPictureOnly)
            }
            if testing {
                GlassIconButton(systemImage: "stop.fill", label: tr("stop_test_video"), action: model.stopTestVideo)
            }
        }
    }

    /// Viewers' comments over the picture, for the pilot only; never part of the broadcast.
    @ViewBuilder private func commentsOverlay(shadeEnd: CGFloat, shadeFades: Bool) -> some View {
        if showPicture && model.commentsShown {
            let feeds = Array(model.facebookComments.values)
            // One list for every platform, in the order the comments were written.
            let instagram = model.liveInstagram ? model.instagram.comments : []
            let comments = (feeds.flatMap(\.comments) + model.youtubeComments.values.flatMap(\.comments)
                + model.twitchComments.values.flatMap(\.comments) + model.kickComments.values.flatMap(\.comments) + instagram).enumerated()
                .sorted { ($0.element.at, $0.offset) < ($1.element.at, $1.offset) }.map(\.element)
            LiveCommentsOverlay(comments: comments, note: commentsNote(feeds, empty: comments.isEmpty),
                                shadeEnd: shadeEnd, shadeFades: shadeFades)
        }
    }

    private func commentsNote(_ feeds: [FacebookCommentsFeed], empty: Bool) -> String? {
        // Shown over older comments too: without it a stopped chat looks like a quiet one.
        if model.youtubeComments.values.contains(where: \.quotaReached) { return tr("youtube_error_quota") }
        guard empty else { return nil }
        if feeds.contains(where: \.profileTarget) { return tr("comments_page_only") }
        if feeds.contains(where: \.unavailable) { return tr("comments_unavailable") }
        return nil
    }

    /// The messages and the platforms with the phone sideways: when they need more height than
    /// there is they scroll, from the platforms at the bottom up.
    private var sidewaysBottom: some View {
        ViewThatFits(in: .vertical) {
            bottom
            ScrollView { bottom }.defaultScrollAnchor(.bottom)
        }
    }

    @ViewBuilder private var bottom: some View {
        VStack(spacing: Metrics.gap) {
            if let snackbar = model.snackbar {
                Snackbar(message: snackbar, onAction: model.snackbarActionTapped)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
            MessageBanner(showPicture: showPicture, closed: $closedBanners)
            AutomaticPlatforms()
            StreamToCard(onMore: { sheet = .platforms })
        }
        .animation(.easeInOut(duration: 0.2), value: model.snackbar)
    }

    private var actions: some View {
        ActionRow(
            live: state.isLive,
            hasPicture: model.phase.hasPicture,
            hasPlatform: !model.destinations.selectedProfiles.isEmpty,
            onPlatforms: { sheet = .platforms },
            onDetails: { sheet = .details },
            onVirtualMicrophone: { sheet = .virtualMicrophone }
        )
    }
}

/// Centered in the space it has, and scrollable when the text is too large for it.
private struct CenteredScroll<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        GeometryReader { geometry in
            ScrollView {
                content.frame(maxWidth: .infinity, minHeight: geometry.size.height)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
    }
}

// MARK: - Top

/// What sends the picture, and whether it is connected; opens the connection details.
private struct DeviceCard: View {
    let phase: BridgePhase
    let testing: Bool
    /// The DJI Osmo camera used in place of a drone.
    let camera: String?
    let onTap: () -> Void

    var body: some View {
        let (dot, stateKey): (Color, String) = switch phase {
        case .receiverError, .startFailed: (DroneColors.danger, "hero_receiver_stopped")
        case _ where phase.hasPicture || phase == .droneConnected: (DroneColors.ready, "device_connected")
        default: (DroneColors.warning, "device_waiting")
        }
        Button(action: onTap) {
            HStack(spacing: 8) {
                Group {
                    if testing {
                        Image(systemName: "film").resizable().scaledToFit()
                    } else if camera != nil {
                        Image(systemName: "video").resizable().scaledToFit()
                    } else {
                        Image("drone").resizable().renderingMode(.template).scaledToFit()
                    }
                }
                .frame(width: Metrics.icon, height: Metrics.icon)
                .foregroundStyle(.white)
                VStack(alignment: .leading, spacing: 1) {
                    FittedText(text: testing ? tr("device_test_video") : camera ?? tr("device_drone"), font: .subheadline, weight: .semibold)
                    HStack(spacing: 5) {
                        Circle().fill(dot).frame(width: 6, height: 6)
                        Text(tr(stateKey)).font(.caption).foregroundStyle(.white.opacity(0.8)).lineLimit(1)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Image(systemName: "chevron.forward").font(.caption.weight(.semibold)).foregroundStyle(.white.opacity(0.7))
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 8)
            .frame(minHeight: Metrics.cardHeight)
            .glass()
        }
        .buttonStyle(.plain)
        .accessibilityHint(tr("show_details"))
    }
}

/// The colors of a state: ready, live, working on it, a warning or an error.
private enum Tone {
    case ready, live, busy, warning, error

    var accent: Color {
        switch self {
        case .ready: DroneColors.ready
        case .live: Color(hex: 0xF87171)
        case .busy: .white
        case .warning: DroneColors.warning
        case .error: DroneColors.danger
        }
    }

    var tint: Color {
        switch self {
        case .ready: Color(hex: 0x052E16)
        case .live, .error: Color(hex: 0x450A0A)
        case .busy: Color(hex: 0x111827)
        case .warning: Color(hex: 0x451A03)
        }
    }
}

private enum Leading { case check, liveDot, progress, warning, error }

private struct StatusLook {
    let tone: Tone
    let leading: Leading
    let headline: String?
    var caption: String?
    var liveSince: TimeInterval?
    /// Video reaches a platform; the caption is then the bitrate or a slow upload.
    var onAir = false

    /// What VoiceOver says when the state changes: without the bitrate, which never rests.
    var spoken: String {
        [headline, onAir ? nil : caption].compactMap { $0 }.joined(separator: ", ")
    }
}

/// How the screen names where the stream goes: one platform by name, several by their count.
struct LiveTarget {
    let single: DestinationKind?
    let count: Int

    init(_ destinations: [DestinationProfile]) {
        single = destinations.count == 1 ? destinations[0].kind : nil
        count = destinations.count
    }

    var label: String { single?.displayName ?? trPlural("platform_count", count) }
}

/// The stream's state in a word, with a line under it, for the card in the top corner.
/// `confirmed`: a platform itself said the broadcast is on air, not only that video reaches it.
private func statusLook(phase: BridgePhase, state: RelayUiState, target: LiveTarget, confirmed: Bool, liveSince: TimeInterval?,
                        camera: Bool) -> StatusLook {
    let waiting = tr(camera ? "osmo_waiting" : "status_waiting_for_picture")
    let snapshot = state.snapshot
    if !state.isLive {
        switch phase {
        case .preview: return StatusLook(tone: .ready, leading: .check, headline: tr("status_ready"), caption: tr("status_not_live"))
        case .idle, .startFailed, .receiverError: return StatusLook(tone: .error, leading: .error, headline: tr("hero_receiver_stopped"))
        case .starting: return StatusLook(tone: .busy, leading: .progress, headline: nil, caption: tr("receiver_starting"))
        default: return StatusLook(tone: .busy, leading: .progress, headline: nil, caption: waiting)
        }
    }
    switch phase {
    case .live:
        let congested = snapshot.outputs.contains { $0.status == "congested" }
        return StatusLook(
            tone: congested ? .warning : .live,
            leading: congested ? .warning : .liveDot,
            headline: tr(confirmed ? "live_badge" : "status_forwarding"),
            caption: congested ? tr("status_congested") : formatBitrate(snapshot.bitrateKbps),
            liveSince: liveSince,
            onAir: true
        )
    case .preview, .connectingTarget:
        return StatusLook(tone: .busy, leading: .progress, headline: tr("status_connecting"), caption: target.label)
    case .reconnecting:
        return StatusLook(tone: .warning, leading: .warning, headline: tr("status_reconnecting"), caption: target.label)
    case .starting, .waitingForDrone, .droneConnected:
        return snapshot.outputStatus == "holding"
            ? StatusLook(tone: .warning, leading: .warning, headline: nil, caption: tr("status_holding"))
            : StatusLook(tone: .busy, leading: .progress, headline: nil, caption: waiting)
    case .receiverError: return StatusLook(tone: .error, leading: .error, headline: tr("hero_receiver_stopped"))
    case .idle, .startFailed: return StatusLook(tone: .error, leading: .error, headline: tr("status_stopped"))
    }
}

private struct StatusCard: View {
    let look: StatusLook

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Metrics.cardRadius, style: .continuous)
        HStack(spacing: 8) {
            switch look.leading {
            case .check: Image(systemName: "checkmark.circle.fill").foregroundStyle(look.tone.accent).font(.title3)
            case .liveDot: PulsingDot(color: look.tone.accent, size: 10)
            case .progress: ProgressView().tint(.white).controlSize(.small)
            case .warning: Image(systemName: "exclamationmark.triangle").foregroundStyle(look.tone.accent)
            case .error: Image(systemName: "exclamationmark.circle").foregroundStyle(look.tone.accent)
            }
            VStack(alignment: .leading, spacing: 1) {
                if let headline = look.headline {
                    // One line that shrinks to fit: "RECONNECTING" is long in most languages.
                    Text(headline.uppercased(with: Localizer.shared.locale))
                        .font(.headline.weight(.bold))
                        .foregroundStyle(look.tone.accent)
                        .lineLimit(1)
                        .minimumScaleFactor(0.6)
                }
                HStack(spacing: 0) {
                    if let since = look.liveSince {
                        LiveTimer(since: since)
                        caption(" · ")
                    }
                    if let text = look.caption { caption(text) }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .frame(minHeight: Metrics.cardHeight)
        .background(look.tone.tint.opacity(0.78), in: shape)
        .overlay(shape.strokeBorder(look.tone.accent.opacity(0.75), lineWidth: 1))
        .accessibilityElement(children: .combine)
        .announces(look.spoken)
    }

    private func caption(_ text: String) -> some View {
        Text(text).font(.caption2).foregroundStyle(.white.opacity(0.9)).lineLimit(2)
    }
}

/// The picture's size, the incoming bitrate, how the phone is connected and whether the phone's
/// microphone is on air.
private struct InfoChips: View {
    let videoSize: CGSize?
    let bitrateKbps: Double
    let lan: LanAddress?
    let phoneMicrophone: Bool
    let recording: Bool

    var body: some View {
        // Wraps to a second row while recording or with the microphone on.
        FlowLayout(spacing: 6) {
            // Numbers read left to right in every language: "1280×720" must not turn into "720×1280".
            if let videoSize { chip("rectangle.on.rectangle", "\(Int(videoSize.width))×\(Int(videoSize.height))", numbers: true) }
            if bitrateKbps > 0 { chip("cellularbars", formatBitrate(bitrateKbps), numbers: true) }
            if let kind = lan?.kind {
                switch kind {
                case .wifi: chip("wifi", tr("net_wifi"))
                case .hotspot: chip("personalhotspot", tr("net_hotspot"))
                case .wired, .other: chip("network", tr("net_local"))
                }
            }
            if phoneMicrophone { MicrophoneChip() }
            if recording { chip("record.circle", tr("record_chip"), tint: DroneColors.danger) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func chip(_ systemImage: String, _ text: String, numbers: Bool = false, tint: Color = .white) -> some View {
        HStack(spacing: 5) {
            Image(systemName: systemImage).font(.system(size: 11, weight: .semibold)).foregroundStyle(tint)
            Text(text).font(.caption.weight(.medium)).lineLimit(1)
                .environment(\.layoutDirection, numbers ? .leftToRight : Localizer.shared.isRightToLeft ? .rightToLeft : .leftToRight)
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 10)
        .padding(.vertical, 5)
        .glass(Capsule())
    }
}

/// The phone's microphone is on, with a meter so the pilot sees their voice reaching it.
private struct MicrophoneChip: View {
    private var level: Float { PhoneMicrophoneLevel.shared.value }

    var body: some View {
        HStack(spacing: 5) {
            Image(systemName: "mic.fill").font(.system(size: 11, weight: .semibold)).foregroundStyle(DroneColors.ready)
            Text(tr("phone_mic_chip")).font(.caption.weight(.medium)).lineLimit(1)
            Capsule()
                .fill(.white.opacity(0.2))
                .frame(width: 28, height: 4)
                .overlay(alignment: .leading) {
                    Capsule().fill(DroneColors.ready).frame(width: 28 * CGFloat(min(max(level, 0), 1)))
                }
                .animation(.linear(duration: 0.1), value: level)
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 10)
        .padding(.vertical, 5)
        .glass(Capsule())
    }
}

struct GlassIconLabel: View {
    let systemImage: String

    var body: some View {
        Image(systemName: systemImage)
            .font(.system(size: 17, weight: .medium))
            .foregroundStyle(.white)
            .frame(width: Metrics.sideButton, height: Metrics.sideButton)
            .glass(Circle())
    }
}

private struct GlassIconButton: View {
    let systemImage: String
    let label: String
    let action: () -> Void

    var body: some View {
        Button(action: action) { GlassIconLabel(systemImage: systemImage) }
            .buttonStyle(.plain)
            .accessibilityLabel(label)
    }
}

// MARK: - Bottom

/// A short message above the platforms, with an optional action such as "Update key".
private struct Snackbar: View {
    let message: SnackbarMessage
    let onAction: () -> Void

    var body: some View {
        HStack(spacing: 12) {
            Text(message.text.resolve()).font(.subheadline).foregroundStyle(.white).frame(maxWidth: .infinity, alignment: .leading)
            if let title = message.actionTitle {
                Button(title, action: onAction).font(.subheadline.weight(.semibold)).foregroundStyle(DroneColors.goLiveStart)
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
        .background(DroneColors.sheet, in: RoundedRectangle(cornerRadius: Metrics.cardRadius, style: .continuous))
        .accessibilityElement(children: .combine)
        .announces(message.text.resolve(), atOnce: true)
    }
}

/**
 * The one message worth reading now: why going live failed, why the drone's picture is gone, or
 * the tip for the platform (such as pressing "Go live" in Instagram too).
 */
private struct MessageBanner: View {
    @Environment(AppModel.self) private var model
    let showPicture: Bool
    @Binding var closed: Set<String>

    var body: some View {
        if let content = Self.content(model: model, showPicture: showPicture, closed: closed), !closed.contains(content.key) {
            HStack(alignment: .top, spacing: 8) {
                Image(systemName: content.systemImage).font(.footnote).foregroundStyle(content.accent).padding(.top, 1)
                VStack(alignment: .leading, spacing: 1) {
                    if let title = content.title { Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(.white) }
                    if let message = content.message { Text(message).font(.caption).foregroundStyle(.white.opacity(0.85)) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Button {
                    closed.insert(content.key)
                    if content.key.hasPrefix("notice:") { model.relay.dismissNotice() }
                } label: {
                    Image(systemName: "xmark").font(.caption.weight(.semibold)).foregroundStyle(.white.opacity(0.8)).frame(width: 32, height: 32)
                }
                .accessibilityLabel(tr("close"))
            }
            .padding(.leading, 12)
            .padding(.vertical, 8)
            .glass()
            .accessibilityElement(children: .combine)
            .announces([content.title, content.message].compactMap { $0 }.joined(separator: ". "), atOnce: true)
        }
    }

    struct Content {
        let key: String
        let title: String?
        let message: String?
        let systemImage: String
        let accent: Color
    }

    static let powerSaverKey = "power_saver"

    static func content(model: AppModel, showPicture: Bool, closed: Set<String>) -> Content? {
        let state = model.relay.state
        let phase = model.phase
        let snapshot = state.snapshot
        let holding = state.isLive && snapshot.outputStatus == "holding" && (phase == .waitingForDrone || phase == .droneConnected)
        // A test video starting and stopping counts as reconnects; only a flight says anything.
        let weakLink = showPicture && state.testVideoName == nil && snapshot.recentInterruptions >= 3
        // DJI Fly's sound still comes but its picture does not: it is changing its live settings.
        let videoPaused = showPicture && state.testVideoName == nil && snapshot.videoPausedMs >= videoPausedTipMs
        if let notice = state.notice {
            let title = notice.title.resolve()
            let message = notice.message.resolve()
            return Content(key: "notice:\(title)\(message)", title: title, message: message,
                           systemImage: notice.good ? "checkmark.circle" : "exclamationmark.circle",
                           accent: notice.good ? DroneColors.ready : DroneColors.danger)
        }
        if let error = model.profileError {
            return Content(key: "profile", title: tr("profile_list_unreadable"), message: error.resolve(), systemImage: "exclamationmark.circle", accent: DroneColors.danger)
        }
        if holding {
            return Content(key: "holding", title: tr("hero_drone_lost"), message: tr("hero_drone_lost_subtitle"), systemImage: "exclamationmark.triangle", accent: DroneColors.warning)
        }
        if phase == .receiverError && showPicture {
            return Content(key: "receiver", title: tr("hero_receiver_stopped"), message: snapshot.error?.resolve(), systemImage: "exclamationmark.circle", accent: DroneColors.danger)
        }
        if videoPaused {
            return Content(key: "video_paused", title: tr("video_paused_title"), message: tr("video_paused_tip"), systemImage: "video.slash", accent: DroneColors.warning)
        }
        // Before the Wi-Fi note: it is one switch away. Closed, it makes room for the notes below it.
        if model.powerSaving && showPicture && state.testVideoName == nil && !closed.contains(powerSaverKey) {
            return Content(key: powerSaverKey, title: tr("power_saver_title"), message: tr("power_saver_tip"), systemImage: "battery.25percent", accent: DroneColors.warning)
        }
        if weakLink {
            let tip = model.lan?.kind == .hotspot ? "weak_link_tip_hotspot" : "weak_link_tip"
            return Content(key: "weak_link", title: tr("weak_link_title"), message: tr(tip), systemImage: "wifi.slash", accent: DroneColors.warning)
        }
        // The status panel already says what Instagram and a connected YouTube or Facebook confirmed.
        if let tip = liveTips(phase: phase, snapshot: snapshot, destinations: model.liveDestinations,
                              skipReminders: automaticProfileIds(model)).first {
            // Closed, the slow-upload tip stays closed while the frame rate in it changes.
            let key = uplinkTipShown(phase: phase, snapshot: snapshot, destinations: model.liveDestinations) ? "uplink_short" : tip
            return Content(key: key, title: nil, message: tip, systemImage: "lightbulb", accent: DroneColors.warning)
        }
        return nil
    }
}

/// A pause in DJI Fly's video (its audio still coming) this long gets a banner.
private let videoPausedTipMs: Int64 = 2_000
/// Above this, the upload tip suggests DJI Fly's 30 fps quality.
private let highInputFps = 35.0

/// Whether the first live tip is the slow-upload one. Judged by the relay over the last seconds,
/// so it neither flickers nor misses a slow link; its text shows the frame rate, so a banner
/// keys it by this instead.
func uplinkTipShown(phase: BridgePhase, snapshot: RelaySnapshot, destinations: [DestinationProfile]) -> Bool {
    phase == .live && !destinations.isEmpty && snapshot.outputs.contains { $0.uplinkShort }
}

/// What the user can do about the stream's state right now, most urgent first.
/// `skipReminders`: platforms the app starts by itself, with no "press Go live there" reminder.
func liveTips(phase: BridgePhase, snapshot: RelaySnapshot, destinations: [DestinationProfile], skipReminders: Set<String> = []) -> [String] {
    if uplinkTipShown(phase: phase, snapshot: snapshot, destinations: destinations) {
        // DJI Fly's high-quality modes send 50 or 60 fps at several times the bitrate of 30 fps.
        let fps = snapshot.inputFps
        return [fps > highInputFps ? tr("tip_congested_fps", Int(fps.rounded())) : tr("tip_congested")]
    }
    let keys: [String]
    if destinations.isEmpty {
        keys = []
    } else if phase == .reconnecting && snapshot.outputs.contains(where: { $0.reconnectAttempts >= 3 }) {
        keys = ["tip_check_key"]
    } else if phase == .receiverError {
        keys = ["tip_receiver_error"]
    } else if phase == .live {
        var seen = Set<String>()
        keys = destinations.filter { !skipReminders.contains($0.id) }
            .compactMap { $0.youtube != nil ? "youtube_auto_hint" : $0.facebook != nil ? "facebook_auto_hint" : $0.kind.liveReminderKey }
            .filter { seen.insert($0).inserted }
    } else {
        keys = []
    }
    return keys.map { tr($0) }
}

/// Instagram set up by the app and a connected YouTube or Facebook: the app starts and checks these itself.
@MainActor
func automaticProfileIds(_ model: AppModel) -> Set<String> {
    Set(model.liveDestinations.filter { $0.youtube != nil || $0.facebook != nil || model.isAutomaticInstagram($0) }.map(\.id))
}

/**
 * The platforms the app starts and checks by itself, Instagram and a connected YouTube or
 * Facebook: what each one confirmed, in a line, and a tap to look at it there.
 */
private struct AutomaticPlatforms: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        let status = model.instagram.publishStatus ?? ""
        let instagram = model.liveInstagram || ["instagram_end_starting", "instagram_end_failed"].contains(status)
        let youtube: [YouTubeBroadcastView] = model.liveDestinations.compactMap { model.youtubeViews[$0.id] }
        let facebook: [FacebookBroadcastView] = model.liveDestinations.compactMap { model.facebookViews[$0.id] }
        // A connected Twitch or Kick channel: its stream is at a known address, so it gets a row to open it.
        let twitch = model.liveDestinations.filter { $0.twitch != nil || $0.kick != nil }
        if instagram || !youtube.isEmpty || !facebook.isEmpty || !twitch.isEmpty {
            VStack(spacing: 0) {
                if instagram { InstagramStatusRow() }
                ForEach(youtube, id: \.profileId) { view in
                    if instagram || view !== youtube.first {
                        Divider().overlay(.white.opacity(0.08)).padding(.leading, 54).padding(.trailing, 12)
                    }
                    YouTubeStatusRow(view: view)
                }
                ForEach(facebook, id: \.profileId) { view in
                    if instagram || !youtube.isEmpty || view !== facebook.first {
                        Divider().overlay(.white.opacity(0.08)).padding(.leading, 54).padding(.trailing, 12)
                    }
                    FacebookStatusRow(view: view)
                }
                ForEach(twitch) { profile in
                    if instagram || !youtube.isEmpty || !facebook.isEmpty || profile.id != twitch.first?.id {
                        Divider().overlay(.white.opacity(0.08)).padding(.leading, 54).padding(.trailing, 12)
                    }
                    TwitchStatusRow(profile: profile)
                }
            }
            .padding(.vertical, 2)
            .glass(radius: Metrics.panelRadius)
        }
    }
}

/// What Instagram's own page says about the broadcast the app started there.
private struct InstagramStatusRow: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        let session = model.instagram
        let status = session.publishStatus
        let snapshot = model.relay.state.snapshot
        let confirmed = model.liveDestinations.contains {
            instagramConfirmedOutput(profileId: $0.id, output: snapshot.output($0.id), confirmation: session.publicationConfirmation)
        }
        let failed = status == "instagram_publish_failed" || status == "instagram_end_failed"
        let working = ["instagram_waiting_video", "instagram_publish_starting", "instagram_end_starting"].contains(status ?? "")
        let automatic = model.liveDestinations.contains { model.isAutomaticInstagram($0) }
        let audience: InstagramAudience? = automatic ? model.broadcastAudience : nil
        let dot: Color = failed ? DroneColors.danger : confirmed ? DroneColors.ready : .white.opacity(0.5)
        PlatformStatusRow(
            kind: .instagram,
            badge: audience.map { tr($0.labelKey) },
            // Practice is not visible to viewers; that should not go unnoticed.
            badgeColor: audience == .practice ? DroneColors.warning : .white,
            status: tr(status ?? (confirmed ? "instagram_publish_live" : "instagram_producer_live")),
            dot: dot,
            busy: !failed && !confirmed && (session.publishing || working),
            openLabel: tr("instagram_open_producer"),
            onOpen: { model.openInstagram() },
            onRetry: retry(failed)
        )
    }

    private func retry(_ failed: Bool) -> (() -> Void)? {
        guard failed else { return nil }
        return { model.retryInstagram() }
    }
}

/// What YouTube says about the broadcast the app created there.
private struct YouTubeStatusRow: View {
    let view: YouTubeBroadcastView

    var body: some View {
        let dot: Color = view.error != nil ? DroneColors.danger : view.live ? DroneColors.ready : view.testing ? DroneColors.warning : .white.opacity(0.5)
        PlatformStatusRow(
            kind: .youtube,
            badge: tr(view.privacyKey),
            badgeColor: view.privacyKey == "youtube_private" ? DroneColors.warning : .white,
            status: view.error?.resolve() ?? tr(view.lifecycleKey),
            dot: dot,
            busy: view.pending,
            openLabel: tr("youtube_open_broadcast"),
            onOpen: { openInApp(view.url) },
            onRetry: nil
        )
    }
}

/// What Facebook says about the live video the app created there.
private struct FacebookStatusRow: View {
    let view: FacebookBroadcastView
    @Environment(AppModel.self) private var model

    var body: some View {
        let snapshot = model.relay.state.snapshot
        let dot: Color = view.error != nil ? DroneColors.danger : view.live(snapshot) ? DroneColors.ready : .white.opacity(0.5)
        PlatformStatusRow(
            kind: .facebook,
            // Which of the user's Pages is live, and whose comments are on the screen.
            account: view.connection.page ? view.connection.targetName : nil,
            badge: tr(view.privacyKey),
            // Only me is not visible to viewers; that should not go unnoticed.
            badgeColor: view.privacyKey == "facebook_only_me" ? DroneColors.warning : .white,
            status: view.error?.resolve() ?? tr(view.lifecycleKey(snapshot)),
            dot: dot,
            busy: view.pending(snapshot),
            openLabel: tr("facebook_open_broadcast"),
            onOpen: { openInApp(view.url) },
            onRetry: nil
        )
    }
}

/// A connected Twitch channel: Twitch has no broadcast to create or confirm, it is live while it takes the stream.
private struct TwitchStatusRow: View {
    let profile: DestinationProfile
    @Environment(AppModel.self) private var model

    var body: some View {
        let status = model.relay.state.snapshot.output(profile.id)?.status
        let kick = profile.kick
        let login = profile.twitch?.login ?? kick?.slug ?? ""
        let dot: Color = switch status {
        case "forwarding": DroneColors.ready
        case "congested", "reconnecting", "holding": DroneColors.warning
        case "stopped", "error": DroneColors.danger
        default: .white.opacity(0.5)
        }
        PlatformStatusRow(
            kind: profile.kind,
            badge: nil,
            badgeColor: .white,
            status: status == "forwarding" ? tr(kick != nil ? "kick_status_sending" : "twitch_status_sending", login) : tr(outputLabelKey(status)),
            dot: dot,
            busy: status == "connecting" || status == "ready",
            openLabel: tr(kick != nil ? "kick_open_broadcast" : "twitch_open_broadcast"),
            onOpen: { if let url = profile.twitch?.channelURL ?? kick?.channelURL { openInApp(url) } },
            onRetry: nil
        )
    }
}

/// One platform in the status panel; the whole row opens the platform.
private struct PlatformStatusRow: View {
    let kind: DestinationKind
    /// Shown after the platform's name; a long one is cut so the badge stays whole.
    var account: String?
    let badge: String?
    let badgeColor: Color
    let status: String
    let dot: Color
    let busy: Bool
    let openLabel: String
    let onOpen: () -> Void
    let onRetry: (() -> Void)?

    var body: some View {
        HStack(spacing: 10) {
            Button(action: onOpen) {
                HStack(spacing: 10) {
                    PlatformTile(kind: kind, size: 30)
                    VStack(alignment: .leading, spacing: 2) {
                        HStack(spacing: 6) {
                            Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(.white).lineLimit(1)
                            if let badge {
                                Text(badge).font(.caption2.weight(.semibold)).foregroundStyle(badgeColor).lineLimit(1)
                                    .padding(.horizontal, 7).padding(.vertical, 1)
                                    .background(badgeColor.opacity(0.16), in: Capsule())
                                    .layoutPriority(account == nil ? 0 : 1)
                            }
                        }
                        HStack(spacing: 6) {
                            if busy {
                                ProgressView().controlSize(.mini).tint(.white)
                            } else {
                                Circle().fill(dot).frame(width: 7, height: 7)
                            }
                            Text(status).font(.caption).foregroundStyle(.white.opacity(0.8)).lineLimit(2)
                                .multilineTextAlignment(.leading)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    Image(systemName: "arrow.up.forward.square").font(.subheadline).foregroundStyle(.white.opacity(0.6))
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .combine)
            .accessibilityHint(openLabel)
            .announces("\(kind.displayName): \(status)")
            if let onRetry {
                Button(action: onRetry) {
                    Image(systemName: "arrow.clockwise").font(.body.weight(.semibold)).foregroundStyle(DroneColors.goLiveStart)
                        .frame(width: 40, height: 40)
                }
                .accessibilityLabel(tr("retry"))
            }
        }
        .padding(.leading, 12)
        .padding(.trailing, 8)
        .padding(.vertical, 6)
        .frame(minHeight: 52)
    }

    private var title: String { account.map { "\(kind.displayName) · \($0)" } ?? kind.displayName }
}

/**
 * A switch per platform. Before going live it chooses where the broadcast goes; while live it
 * starts or ends the broadcast on that platform. A platform without a stream key asks for one.
 */
private struct StreamToCard: View {
    @Environment(AppModel.self) private var model
    let onMore: () -> Void

    var body: some View {
        let saved = Set(model.destinations.profiles.map(\.kind))
        // The user's own platforms first, then the four big ones; the others once they have a
        // key. Switching one on or off never moves it.
        let shown = DestinationKind.allCases.filter(saved.contains) +
            DestinationKind.allCases.filter { mainPlatforms.contains($0) && !saved.contains($0) }
        let hidden = DestinationKind.allCases.count > shown.count
        let on = switchedOn(model)
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(tr("platforms")).font(.subheadline.weight(.semibold)).foregroundStyle(.white)
                Spacer()
                // With the picture there, a platform is all that is missing to go live.
                let missing = model.phase.hasPicture && !model.relay.state.isLive && on.isEmpty
                Text(missing ? tr("pick_platform_first") : tr("platforms_active", shown.filter(on.contains).count, shown.count))
                    .font(.caption.weight(.medium))
                    .foregroundStyle(missing ? DroneColors.goLiveStart : .white.opacity(0.7))
            }
            .padding(.horizontal, 2)
            GeometryReader { geometry in
                let width = platformTileWidth(available: geometry.size.width, count: shown.count + (hidden ? 1 : 0))
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: Metrics.tileSpacing) {
                        ForEach(shown) { kind in
                            PlatformSwitch(kind: kind, checked: on.contains(kind), saved: saved.contains(kind), state: liveState(kind),
                                           stateText: liveStateText(kind), announce: !hasStatusRow(kind))
                                .frame(width: width)
                        }
                        if hidden { OtherPlatforms(onTap: onMore).frame(width: width) }
                    }
                }
            }
            .frame(height: platformSwitchHeight)
        }
        .padding(10)
        .glass(radius: 18)
    }

    private func liveStateText(_ kind: DestinationKind) -> String? {
        model.liveDestinations.first { $0.kind == kind }.map { profile in
            spokenOutputState(model.relay.state.snapshot.output(profile.id)?.status)
        }
    }

    /// The platforms with a row of their own that says their state (see AutomaticPlatforms).
    private func hasStatusRow(_ kind: DestinationKind) -> Bool {
        kind == .instagram || model.liveDestinations.contains {
            $0.kind == kind && ($0.youtube != nil || $0.facebook != nil || $0.twitch != nil || $0.kick != nil)
        }
    }

    private func liveState(_ kind: DestinationKind) -> Color? {
        model.liveDestinations.first { $0.kind == kind }.map { outputTone(model.relay.state.snapshot.output($0.id)?.status, palette: .dark) }
    }
}

private let mainPlatforms: Set<DestinationKind> = [.youtube, .instagram, .facebook, .tiktok]
/// A tile's height: padding, the platform tile, its name and the switch.
private let platformSwitchHeight: CGFloat = 8 + Metrics.tileIcon + 6 + 16 + 6 + 18 + 8

/// The platforms the switches show as on: the live ones while live, else the chosen ones.
@MainActor
func switchedOn(_ model: AppModel) -> Set<DestinationKind> {
    model.relay.state.isLive
        ? Set(model.liveDestinations.map(\.kind))
        : Set(model.destinations.selectedProfiles.map(\.kind))
}

struct PlatformSwitch: View {
    @Environment(AppModel.self) private var model
    let kind: DestinationKind
    let checked: Bool
    let saved: Bool
    /// The platform's state as a dot while live.
    let state: Color?
    /// The same in words, for VoiceOver.
    var stateText: String?
    /// Whether VoiceOver says a change of it unasked.
    var announce = false

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Metrics.tileRadius, style: .continuous)
        VStack(spacing: 6) {
            PlatformTile(kind: kind, size: Metrics.tileIcon)
                .overlay(alignment: .bottomTrailing) {
                    if let state {
                        Circle().fill(state).frame(width: 9, height: 9)
                            .overlay(Circle().strokeBorder(.black, lineWidth: 1.5))
                            .offset(x: 3, y: 3)
                    }
                }
            FittedText(text: kind.displayName, font: .caption2, color: .white.opacity(saved ? 1 : 0.7))
                .padding(.horizontal, 4)
            MiniSwitch(checked: checked)
        }
        .padding(.vertical, 8)
        .frame(maxWidth: .infinity)
        .background(.white.opacity(checked ? 0.12 : 0.05), in: shape)
        .overlay(shape.strokeBorder(checked ? DroneColors.goLiveStart.opacity(0.8) : .white.opacity(0.12), lineWidth: 1))
        .contentShape(shape)
        .onTapGesture { model.platformToggled(kind) }
        .onLongPressGesture { if saved { model.editPlatform(kind) } }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(kind.displayName)
        .accessibilityValue(saved ? stateText ?? "" : tr("state_not_added"))
        .accessibilityAddTraits(.isButton)
        .accessibilityAddTraits(checked ? .isSelected : [])
        .accessibilityAction { model.platformToggled(kind) }
        .accessibilityAction(named: tr("edit")) { if saved { model.editPlatform(kind) } }
        .announces(announce ? stateText.map { "\(kind.displayName): \($0)" } : nil)
    }
}

/// Twitch, Kick and custom servers, until they have a stream key.
private struct OtherPlatforms: View {
    let onTap: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Metrics.tileRadius, style: .continuous)
        Button(action: onTap) {
            VStack(spacing: 6) {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .strokeBorder(.white.opacity(0.5), lineWidth: 1)
                    .frame(width: Metrics.tileIcon, height: Metrics.tileIcon)
                    .overlay(Image(systemName: "plus").font(.system(size: 15, weight: .semibold)).foregroundStyle(.white))
                FittedText(text: tr("other_platforms"), font: .caption2).padding(.horizontal, 4)
            }
            .padding(.vertical, 8)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            .overlay(shape.strokeBorder(.white.opacity(0.12), lineWidth: 1))
            .contentShape(shape)
        }
        .buttonStyle(.plain)
    }
}

/// The big button and "More", like a camera app's shutter row.
private struct ActionRow: View {
    @Environment(AppModel.self) private var model
    let live: Bool
    let hasPicture: Bool
    let hasPlatform: Bool
    let onPlatforms: () -> Void
    let onDetails: () -> Void
    let onVirtualMicrophone: () -> Void

    var body: some View {
        HStack(alignment: .center, spacing: 10) {
            if live {
                BigButton(title: tr("end_broadcast"), systemImage: "stop.fill",
                          colors: [Color(hex: 0xEF4444), Color(hex: 0xDC2626)]) { model.confirmEndLive(nil) }
            } else {
                BigButton(title: tr("go_live"), systemImage: "dot.radiowaves.left.and.right",
                          colors: [DroneColors.goLiveStart, DroneColors.goLiveEnd], enabled: hasPicture && hasPlatform) {
                    if hasPicture && hasPlatform {
                        model.requestGoLive()
                    } else {
                        // Says why nothing happens, rather than ignoring the tap.
                        model.showMessage(.tr(hasPicture ? "pick_platform_first" : "go_live_needs_picture"))
                    }
                }
            }
            if model.relay.state.isActive { MicrophoneButton() }
            Menu {
                if !live { Button { onPlatforms() } label: { Label(tr("platforms"), systemImage: "square.grid.2x2") } }
                Button { onDetails() } label: { Label(tr("technical_details"), systemImage: "info.circle") }
                Button { onVirtualMicrophone() } label: { Label(tr("vmic_title"), systemImage: "mic") }
            } label: {
                // As tall as the broadcast button, so the shutter row lines up; its name is spoken.
                Image(systemName: "ellipsis")
                    .font(.system(size: 20, weight: .semibold))
                    .foregroundStyle(.white)
                    .frame(width: Metrics.squareAction, height: Metrics.squareAction)
                    .glass(Circle())
            }
            .accessibilityLabel(tr("more"))
        }
    }
}

/// Turns the phone's microphone on air or off; green while the pilot's voice goes out.
private struct MicrophoneButton: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        let on = model.relay.state.microphoneOn
        Button { model.toggleMicrophone() } label: {
            let icon = Image(systemName: on ? "mic.fill" : "mic.slash.fill")
                .font(.system(size: 20, weight: .semibold))
                .frame(width: Metrics.squareAction, height: Metrics.squareAction)
            if on {
                icon.foregroundStyle(.black).background(DroneColors.ready, in: Circle())
            } else {
                icon.foregroundStyle(.white).glass(Circle())
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel(tr("phone_mic"))
        .accessibilityAddTraits(on ? [.isToggle, .isSelected] : .isToggle)
    }
}

/// The broadcast button: orange to go live, red to end it. Its text shrinks to fit any language.
private struct BigButton: View {
    let title: String
    let systemImage: String
    let colors: [Color]
    var enabled = true
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 8) {
                Image(systemName: systemImage).font(.system(size: 18, weight: .semibold))
                Text(title).font(.system(size: 16, weight: .semibold)).lineLimit(1).minimumScaleFactor(0.65)
            }
            .foregroundStyle(.white)
            .padding(.horizontal, 16)
            .frame(maxWidth: .infinity, minHeight: Metrics.squareAction, maxHeight: Metrics.squareAction)
            .background(LinearGradient(colors: colors, startPoint: .leading, endPoint: .trailing), in: Capsule())
            .opacity(enabled ? 1 : 0.5)
        }
        .buttonStyle(.plain)
    }
}

/// A platform output's state as a color, for the dots on the tiles and in the details.
func outputTone(_ status: String?, palette: BridgePalette) -> Color {
    switch status {
    case "forwarding": palette.success
    case "congested", "reconnecting", "holding": palette.warningText
    case "ready", "connecting": palette.accent
    case "stopped", "error": palette.dangerText
    default: palette.faint
    }
}

/// The state for VoiceOver. A slow upload comes and goes many times a minute, too often to be
/// spoken each time; when it lasts, the upload tip says so.
func spokenOutputState(_ status: String?) -> String {
    tr(status == "forwarding" || status == "congested" ? "status_forwarding" : outputLabelKey(status))
}

func outputLabelKey(_ status: String?) -> String {
    switch status {
    case "forwarding": "status_live"
    case "congested": "status_congested"
    case "ready", "connecting": "status_connecting"
    case "reconnecting": "status_reconnecting"
    case "holding": "status_holding"
    case "stopped", "error": "status_stopped"
    default: "status_waiting_for_picture"
    }
}
