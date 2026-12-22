import SwiftUI

/// The screen for one platform: Instagram, YouTube, Facebook, Twitch and Kick connect themselves, the others take a key.
struct DestinationEditorView: View {
    @Environment(AppModel.self) private var model
    let request: ProfileEditorRequest
    /// Chosen on this screen; until then a key pasted earlier in this session keeps the key screen.
    @State private var manual: Bool?

    var body: some View {
        switch request.kind {
        case .instagram:
            let manual = manual ?? request.profile.map { model.instagramManualProfiles.contains($0.id) } ?? false
            if manual {
                ProfileEditorView(request: request, onAutomatic: { self.manual = false })
            } else {
                InstagramConnectView(request: request, onManual: { self.manual = true })
            }
        case .youtube where showsAccount(connected: request.profile?.youtube != nil, offered: AccountConnection.youtube):
            YouTubeProfileEditor(request: request, onManual: { self.manual = true })
        case .facebook where showsAccount(connected: request.profile?.facebook != nil, offered: AccountConnection.facebook):
            FacebookProfileEditor(request: request, onManual: { self.manual = true })
        // Twitch and Kick open on their connect screen also for a key saved by hand: connecting only
        // fills in the key, and "Enter a stream key instead" leads to the key screen.
        case .twitch where showsAccount(connected: twitchConfigured, offered: twitchConfigured):
            TwitchProfileEditor(request: request, onManual: { self.manual = true })
        case .kick where showsAccount(connected: kickConfigured, offered: kickConfigured):
            KickProfileEditor(request: request, onManual: { self.manual = true })
        case .youtube where AccountConnection.youtube, .facebook where AccountConnection.facebook, .twitch where twitchConfigured,
             .kick where kickConfigured:
            // A key profile can still switch to the account connection without being deleted first.
            ProfileEditorView(request: request, onAutomatic: { self.manual = false })
        default:
            ProfileEditorView(request: request)
        }
    }

    /// A connected profile and a new one open on the account; a key profile stays on its key until asked.
    private func showsAccount(connected: Bool, offered: Bool) -> Bool {
        if let manual { return !manual && (connected || offered) }
        return connected || (request.profile == nil && offered)
    }
}

/// Google's OAuth verification and Meta's App Review (approved 2026-11-29) both passed, so YouTube and
/// Facebook "connect account" ship in every build since 1.3 (4).
enum AccountConnection {
    static let youtube = true
    static let facebook = true
    /// Off in release until Google raises the YouTube API quota: every user shares 10,000 units a
    /// day, and when they run out nobody can start a YouTube broadcast (mobile/YOUTUBE_QUOTA_REQUEST.md).
    #if DEBUG
    static let youtubeComments = true
    #else
    static let youtubeComments = false
    #endif
}

struct YouTubeProfileEditor: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var palette
    let request: ProfileEditorRequest
    let onManual: () -> Void
    @State private var email: String
    @State private var channels: [YouTubeChannel]
    @State private var channelId: String
    /// Only a fallback for the first broadcast's title: Go live asks for the title every time.
    private let title: String
    @State private var privacy: String
    @State private var kids: Bool?
    @State private var latency: String
    @State private var busy = false
    @State private var error: UiText?
    @State private var disconnect = false

    init(request: ProfileEditorRequest, onManual: @escaping () -> Void) {
        self.request = request
        self.onManual = onManual
        let old = request.profile?.youtube
        _email = State(initialValue: old?.accountEmail ?? "")
        _channels = State(initialValue: old.map { [YouTubeChannel(id: $0.channelId, title: $0.channelTitle)] } ?? [])
        _channelId = State(initialValue: old?.channelId ?? "")
        title = old?.title ?? "Stream My Drone"
        // A new connection starts public, not made for kids, at normal latency; Save works at once.
        _privacy = State(initialValue: old?.privacy ?? "public")
        _kids = State(initialValue: old?.madeForKids ?? false)
        _latency = State(initialValue: old?.latencyPreference ?? "normal")
    }

    var body: some View {
        let connected = !email.isEmpty && !channels.isEmpty
        VStack(spacing: 0) {
            HStack {
                Button { model.editor = nil } label: {
                    Image(systemName: "xmark").font(.body.weight(.semibold)).foregroundStyle(palette.muted).frame(width: 44, height: 44)
                }.accessibilityLabel(tr("close")).disabled(busy)
                Spacer()
            }.padding(.horizontal, 4)
            // Talking to Google can take a moment; the bar says the tap was taken.
            ProgressView().progressViewStyle(.linear).tint(palette.accent).opacity(busy ? 1 : 0)
            ScrollView {
                VStack(spacing: 16) {
                    PlatformHeader(kind: .youtube, name: "YouTube", help: tr("youtube_connection_help"),
                                   subtitle: tr("platform_settings_subtitle"), compact: connected)
                    if !connected {
                        HowItWorksCard(steps: [tr("youtube_step_account"), tr("youtube_step_prepare"), tr("youtube_auto_hint")])
                    } else {
                        accountCard
                        if channels.count > 1 {
                            SettingsBlock(icon: "play.rectangle", title: tr("youtube_channel")) {
                                ForEach(channels) { channel in
                                    OptionCard(label: channel.title, selected: channelId == channel.id) { channelId = channel.id }
                                }
                            }
                            SectionDivider()
                        }
                        // The line under each title says what the current choice means.
                        SettingsBlock(icon: "eye", title: tr("youtube_privacy"), subtitle: tr("youtube_\(privacy)_hint")) {
                            SegmentedChoice(options: ["private", "unlisted", "public"], selected: privacy, accent: accent,
                                            label: { tr("youtube_\($0)") }, icon: { Self.privacyIcon($0) }) { privacy = $0 }
                        }
                        SectionDivider()
                        SettingsBlock(icon: "person.2", title: tr("youtube_audience"), subtitle: tr("youtube_audience_hint")) {
                            SegmentedChoice(options: [false, true], selected: kids, accent: accent,
                                            label: { tr($0 ? "youtube_kids" : "youtube_not_kids") },
                                            icon: { $0 ? "figure.and.child.holdinghands" : "face.smiling" }) { kids = $0 }
                        }
                        SectionDivider()
                        SettingsBlock(icon: "bolt", title: tr("youtube_latency"), subtitle: tr("\(Self.latencyKey(latency))_hint")) {
                            SegmentedChoice(options: YouTubeConnection.latencies, selected: latency, accent: accent,
                                            label: { tr(Self.latencyKey($0)) }) { latency = $0 }
                        }
                    }
                    if let error { AlertBanner(title: tr("save_failed"), message: error.resolve()) }
                    if request.profile?.youtube != nil {
                        SectionDivider()
                        Button(role: .destructive) { disconnect = true } label: {
                            Label(tr("youtube_disconnect"), systemImage: "minus.circle")
                        }
                        .font(.subheadline.weight(.semibold)).foregroundStyle(palette.dangerText).disabled(busy)
                    }
                    Link(tr("privacy_policy"), destination: URL(string: "https://tanerozel.github.io/dji-live-bridge/privacy-policy.html#google-youtube")!)
                        .font(.caption)
                }
                .padding(.horizontal, 20).frame(maxWidth: 560).frame(maxWidth: .infinity)
                .disabled(busy)
            }.scrollDismissesKeyboard(.interactively)
            Group {
                if connected {
                    PrimaryButton(title: tr("save"), systemImage: "dot.radiowaves.left.and.right", enabled: !busy && !channelId.isEmpty && kids != nil,
                                  fill: accent.fill, onFill: accent.onFill) { save() }
                } else {
                    // Both ways in sit together: connect the account, or paste a key by hand.
                    VStack(spacing: 4) {
                        ConnectButton(kind: .youtube, title: tr("youtube_connect"), enabled: !busy && !model.liveYouTube) { connect() }
                        // Also from a key profile, which came here from its key screen.
                        if request.profile?.youtube == nil {
                            Button(tr("youtube_manual"), action: onManual)
                                .font(.subheadline.weight(.semibold)).foregroundStyle(palette.link)
                                .frame(maxWidth: .infinity, minHeight: 44).disabled(busy)
                        }
                    }
                }
            }
            .frame(maxWidth: 560).padding(.horizontal, 20).padding(.vertical, 12)
        }
        .foregroundStyle(palette.text).background(palette.background.ignoresSafeArea())
        .interactiveDismissDisabled(busy)
        .alert(tr("youtube_disconnect"), isPresented: $disconnect) {
            Button(tr("youtube_disconnect"), role: .destructive) {
                guard let profile = request.profile else { return }
                busy = true
                Task { error = await model.disconnectYouTube(profile); busy = false }
            }
            Button(tr("cancel"), role: .cancel) {}
        } message: { Text(tr("youtube_disconnect_message")) }
    }

    private var accent: PlatformAccent { .of(.youtube, palette) }

    private static func privacyIcon(_ value: String) -> String {
        switch value {
        case "private": "lock"
        case "unlisted": "link"
        default: "globe"
        }
    }

    private static func latencyKey(_ value: String) -> String {
        "youtube_latency_\(value == "ultraLow" ? "ultra_low" : value)"
    }

    /// The Google account in use, with a way to pick another.
    private var accountCard: some View {
        BridgeCard(padding: EdgeInsets(top: 12, leading: 16, bottom: 12, trailing: 8)) {
            HStack(spacing: 12) {
                Text(email.first.map { String($0).uppercased() } ?? "")
                    .font(.headline)
                    .foregroundStyle(palette.onAccentSoft)
                    .frame(width: 40, height: 40)
                    .background(palette.accentSoft, in: Circle())
                VStack(alignment: .leading, spacing: 2) {
                    if channels.count == 1, let channel = channels.first {
                        Text(channel.title).font(.subheadline.weight(.semibold)).lineLimit(1)
                    }
                    Text(email).font(.footnote).foregroundStyle(palette.muted).lineLimit(1).truncationMode(.middle)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Button { connect() } label: { Image(systemName: "arrow.left.arrow.right") }
                    .font(.body.weight(.semibold)).foregroundStyle(palette.text)
                    .frame(width: 44, height: 44).overlay(Circle().strokeBorder(palette.border, lineWidth: 1))
                    .accessibilityLabel(tr("change")).disabled(busy || model.liveYouTube)
            }
        }
    }


    private func connect() {
        guard !model.liveYouTube else { error = .tr("youtube_error_edit_live"); return }
        busy = true
        error = nil
        Task {
            do {
                let connected = try await YouTubeAuthorization.shared.connect(hint: email.isEmpty ? nil : email)
                let available = try await connected.api.channels()
                email = connected.email
                channels = available
                if !available.contains(where: { $0.id == channelId }) { channelId = available[0].id }
            } catch { self.error = youTubeErrorText(error) }
            busy = false
        }
    }

    private func save() {
        guard let channel = channels.first(where: { $0.id == channelId }), let kids else { return }
        busy = true
        error = nil
        Task {
            error = await model.saveYouTube(request, email: email, channel: channel, title: title, privacy: privacy, madeForKids: kids, latency: latency)
            busy = false
        }
    }
}
