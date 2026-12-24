import Foundation

/// Non-sensitive UI settings. Stream keys never go here; they stay in the Keychain.
struct UiPreferences {
    private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    // Bumped when the guide changes so everyone sees the new one once.
    private static let guideCompletedKey = "guide_completed_v3"
    private static let themeKey = "theme"
    private static let pictureFitKey = "picture_fit"
    private static let notificationsAskedKey = "notifications_asked"
    private static let lastBroadcastTitleKey = "last_broadcast_title"
    private static let instagramAudienceKey = "instagram_audience"
    private static let recordBroadcastsKey = "record_broadcasts"
    private static let streamDelayKey = "stream_delay"
    private static let openBroadcastKey = "open_broadcast"
    private static let reviewAskedAtKey = "review_asked_at"
    private static let liveCommentsShownKey = "live_comments_shown"

    /// The broadcast that is on, or that was when the app was closed; nil after a normal end.
    var openBroadcast: OpenBroadcast? {
        get { defaults.data(forKey: Self.openBroadcastKey).flatMap { try? JSONDecoder().decode(OpenBroadcast.self, from: $0) } }
        nonmutating set { defaults.set(newValue.flatMap { try? JSONEncoder().encode($0) }, forKey: Self.openBroadcastKey) }
    }

    /// When the App Store's rating question was last asked for, or nil when never.
    var reviewAskedAt: Date? {
        get { defaults.object(forKey: Self.reviewAskedAtKey) as? Date }
        nonmutating set { defaults.set(newValue, forKey: Self.reviewAskedAtKey) }
    }

    var guideCompleted: Bool {
        get { defaults.bool(forKey: Self.guideCompletedKey) }
        nonmutating set { defaults.set(newValue, forKey: Self.guideCompletedKey) }
    }

    var theme: ThemeChoice {
        get { ThemeChoice.fromStorage(defaults.string(forKey: Self.themeKey)) }
        nonmutating set { defaults.set(newValue.rawValue, forKey: Self.themeKey) }
    }

    var pictureFit: PictureFit {
        get { PictureFit.fromStorage(defaults.string(forKey: Self.pictureFitKey)) }
        nonmutating set { defaults.set(newValue.rawValue, forKey: Self.pictureFitKey) }
    }

    /// The title the last broadcast went out with, offered again for the next one.
    var lastBroadcastTitle: String? {
        get { defaults.string(forKey: Self.lastBroadcastTitleKey) }
        nonmutating set { defaults.set(newValue, forKey: Self.lastBroadcastTitleKey) }
    }

    /// The audience last chosen for Instagram; Practice until the user picks Public.
    var instagramAudience: InstagramAudience {
        get { InstagramAudience.fromStorage(defaults.string(forKey: Self.instagramAudienceKey)) }
        nonmutating set { defaults.set(newValue.rawValue, forKey: Self.instagramAudienceKey) }
    }

    /// How long the video is held before the platforms get it.
    var streamDelay: StreamDelay {
        get { StreamDelay.fromStorage(defaults.string(forKey: Self.streamDelayKey)) }
        nonmutating set { defaults.set(newValue.rawValue, forKey: Self.streamDelayKey) }
    }

    /// The broadcast is also saved in Photos (see BroadcastRecorder); chosen at Go live, off at first.
    var recordBroadcasts: Bool {
        get { defaults.bool(forKey: Self.recordBroadcastsKey) }
        nonmutating set { defaults.set(newValue, forKey: Self.recordBroadcastsKey) }
    }

    /// Whether viewers' Facebook comments are drawn over the picture; on until the pilot hides them.
    var liveCommentsShown: Bool {
        get { defaults.object(forKey: Self.liveCommentsShownKey) as? Bool ?? true }
        nonmutating set { defaults.set(newValue, forKey: Self.liveCommentsShownKey) }
    }

    /// Whether the notification permission was asked for, which iOS allows only once.
    var notificationsAsked: Bool {
        get { defaults.bool(forKey: Self.notificationsAskedKey) }
        nonmutating set { defaults.set(newValue, forKey: Self.notificationsAskedKey) }
    }
}

/// How long the relay holds the video before each platform gets it. The longer it is, the longer
/// a Wi-Fi pause between DJI Fly and the phone can be without the viewers seeing it; the shorter,
/// the sooner they see the pilot. Applies from the next broadcast: every platform of one
/// broadcast keeps the delay its first platform started with.
enum StreamDelay: String, CaseIterable, Identifiable {
    case steady = "3s"
    case balanced = "2s"
    case low = "1s"

    static let `default` = StreamDelay.steady

    var id: String { rawValue }

    var millis: UInt32 {
        switch self {
        case .steady: 3_000
        case .balanced: 2_000
        case .low: 1_000
        }
    }

    var labelKey: String {
        switch self {
        case .steady: "stream_delay_steady"
        case .balanced: "stream_delay_balanced"
        case .low: "stream_delay_low"
        }
    }

    static func fromStorage(_ value: String?) -> StreamDelay {
        value.flatMap(StreamDelay.init(rawValue:)) ?? .default
    }
}
