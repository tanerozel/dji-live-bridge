import Foundation
import Observation

/// How often a YouTube chat is read. Every read costs 5 units of one daily quota shared by all users
/// of the app, and without quota nobody can start a YouTube broadcast: do not shorten this before
/// Google raises the quota (mobile/YOUTUBE_QUOTA_REQUEST.md has the numbers).
let youTubeCommentPoll: Duration = .seconds(20)
/// A chat where nobody writes is read half as often, until someone does.
let youTubeQuietPoll: Duration = .seconds(40)
/// Reads in a row without a message (about five minutes) before a chat counts as quiet.
let youTubeQuietReads = 15
/// Failed reads in a row before the app stops asking; a failed request costs quota too.
private let youTubeFailedReads = 3

/// How one chat is read: where the next read continues, when it may happen, and when to give up.
struct YouTubeCommentsReader {
    private(set) var comments: [LiveComment] = []
    /// The shared daily quota ran out: no more comments on this broadcast.
    private(set) var quotaReached = false
    /// Asking again would change nothing for this broadcast.
    private(set) var stopped = false
    private(set) var pageToken: String?
    private var chatId: String?
    private var quietReads = 0
    private var failedReads = 0
    /// Not before this moment, so hiding and showing the comments never adds requests.
    private(set) var nextReadAt: ContinuousClock.Instant?

    /// A new broadcast starts with an empty list; the same one goes on where it was.
    mutating func open(_ liveChatId: String) {
        guard chatId != liveChatId else { return }
        let earliest = nextReadAt
        self = YouTubeCommentsReader()
        chatId = liveChatId
        nextReadAt = earliest
    }

    /// Counts a request as spent even if the pilot hides the comments before it answers.
    mutating func reading(_ now: ContinuousClock.Instant) {
        nextReadAt = now + youTubeCommentPoll
    }

    mutating func read(_ page: YouTubeChatPage, _ now: ContinuousClock.Instant) {
        failedReads = 0
        quietReads = page.comments.isEmpty ? quietReads + 1 : 0
        pageToken = page.nextPageToken
        comments = mergeLiveComments(comments, page.comments)
        nextReadAt = now + max(quietReads >= youTubeQuietReads ? youTubeQuietPoll : youTubeCommentPoll, page.poll)
    }

    mutating func failed(_ key: String?) {
        switch key {
        // Never reached YouTube's counter, and the connection usually comes back.
        case "youtube_error_network":
            return
        case "youtube_error_quota":
            quotaReached = true
            stopped = true
        case "youtube_chat_closed":
            stopped = true
        default:
            // An old page token is refused too: the next read starts from the recent messages.
            pageToken = nil
            failedReads += 1
            if failedReads >= youTubeFailedReads { stopped = true }
        }
    }
}

/**
 * Viewers' messages in one connected profile's YouTube live chat, for the pilot's screen only.
 * The broadcast itself is never touched, and nothing that fails here can stop it.
 */
@MainActor
@Observable
final class YouTubeCommentsFeed {
    /// Knows whether the broadcast is live and which chat it has.
    let broadcast: YouTubeBroadcastView
    private var reader = YouTubeCommentsReader()
    @ObservationIgnored private var task: Task<Void, Never>?

    init(broadcast: YouTubeBroadcastView) { self.broadcast = broadcast }

    var comments: [LiveComment] { reader.comments }
    var quotaReached: Bool { reader.quotaReached }

    /// Reads the chat while the broadcast is live, the app is on screen and the comments are shown.
    func start() {
        guard task == nil else { return }
        task = Task { [weak self] in
            let clock = ContinuousClock()
            while let self, !Task.isCancelled {
                // No request here: the broadcast's own status check says when it is live.
                guard let chatId = self.broadcast.liveChatId else {
                    try? await Task.sleep(for: .seconds(2))
                    continue
                }
                self.reader.open(chatId)
                if self.reader.stopped {
                    try? await Task.sleep(for: .seconds(10))
                    continue
                }
                if let next = self.reader.nextReadAt, next > clock.now {
                    try? await Task.sleep(until: next, clock: clock)
                    continue
                }
                self.reader.reading(clock.now)
                do {
                    let api = try await YouTubeAuthorization.shared.api(for: self.broadcast.connection.accountEmail)
                    let page = try await api.chat(chatId, pageToken: self.reader.pageToken)
                    guard !Task.isCancelled else { return }
                    self.reader.read(page, clock.now)
                } catch {
                    guard !Task.isCancelled else { return }
                    self.reader.failed((error as? YouTubeError)?.key)
                }
            }
        }
    }

    func stop() {
        task?.cancel()
        task = nil
    }
}
