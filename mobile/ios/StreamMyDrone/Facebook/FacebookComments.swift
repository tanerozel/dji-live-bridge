import Foundation
import Observation
import SwiftUI

/// How often a live video's comments are read while the pilot looks at the screen.
private let commentPoll: Duration = .seconds(4)
/// After Facebook says "too many calls", wait this long before asking again.
private let commentRateBackoff: Duration = .seconds(60)
/// Comments kept per live video; the pilot can scroll back through them.
let commentsKept = 100
/// Height of the comment list over the picture: about four short comments, the rest scroll.
private let commentsMaxHeight: CGFloat = 216

/// Adds what Facebook returned, oldest first, without repeating comments already shown.
func mergeLiveComments(_ current: [LiveComment], _ latest: [LiveComment]) -> [LiveComment] {
    let known = Set(current.map(\.id))
    let added = latest.filter { !known.contains($0.id) }
    return added.isEmpty ? current : Array((current + added).suffix(commentsKept))
}

/**
 * Viewers' comments on one connected profile's Facebook live video, for the pilot's screen only.
 * The broadcast itself is never touched: the video goes to the platforms as it came from DJI Fly.
 */
@MainActor
@Observable
final class FacebookCommentsFeed {
    let profileId: String
    let connection: FacebookConnection
    private(set) var comments: [LiveComment] = []
    /// Set when Facebook refuses to share the comments, so the pilot is not left waiting for them.
    private(set) var unavailable = false
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var liveVideoId: String?

    init(profileId: String, connection: FacebookConnection) {
        self.profileId = profileId
        self.connection = connection
    }

    /**
     * A live video on the user's own profile. Facebook counts its comments but never returns them
     * to an app (checked 2026-12-20: total_count 2, data empty), so the app does not ask.
     */
    var profileTarget: Bool { !connection.page }

    /// Reads the comments every few seconds while the app is on screen and the comments are shown.
    func start(_ manager: FacebookBroadcastManager) {
        guard task == nil, !profileTarget else { return }
        task = Task { [weak self] in
            var token: String?
            while let self, !Task.isCancelled {
                var wait = commentPoll
                do {
                    if let session = manager.session(for: self.profileId),
                       session.userId == self.connection.userId, session.targetId == self.connection.targetId {
                        let current: String
                        if let token { current = token } else { current = try await manager.readToken(for: session) }
                        token = current
                        let latest = try await FacebookAPI(transport: GraphFacebookTransport()).comments(session.liveVideoId, token: current)
                        guard !Task.isCancelled else { return }
                        // A new broadcast on the same profile starts with an empty list.
                        if session.liveVideoId != self.liveVideoId {
                            self.liveVideoId = session.liveVideoId
                            self.comments = []
                        }
                        self.comments = mergeLiveComments(self.comments, latest)
                    }
                    self.unavailable = false
                } catch {
                    guard !Task.isCancelled else { return }
                    token = nil
                    switch (error as? FacebookError)?.key {
                    // Facebook will not share comments with this login: asking again changes nothing.
                    case "facebook_error_auth":
                        self.unavailable = true
                        return
                    case "facebook_error_rate":
                        wait = commentRateBackoff
                    default:
                        break
                    }
                }
                try? await Task.sleep(for: wait)
            }
        }
    }

    func stop() {
        task?.cancel()
        task = nil
    }
}

/// The comments action of instagram-api.js, oldest first. Ids get an "instagram:" prefix so they
/// never meet a Facebook comment's id in the shared list.
func instagramComments(_ result: [String: Any]) -> [LiveComment] {
    let items = result["comments"] as? [[String: Any]] ?? []
    let comments: [LiveComment] = items.compactMap { item in
        guard let id = item["id"] as? String, !id.isEmpty, id.count <= 120 else { return nil }
        let message = String((item["message"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines).prefix(facebookCommentMaxChars))
        guard !message.isEmpty else { return nil }
        let name = (item["name"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
        let at = (item["at"] as? NSNumber)?.int64Value ?? 0
        return LiveComment(id: "instagram:\(id)", name: name?.isEmpty == false ? name : nil, message: message, at: max(at, 0),
                           avatar: commentAvatarURL(item["avatar"] as? String))
    }
    return comments.enumerated().sorted { ($0.element.at, $0.offset) < ($1.element.at, $1.offset) }.map(\.element)
}

/// Viewers' comments over the picture, newest at the bottom like a chat: the viewer's picture, the
/// name and the message under it. One soft shade behind the whole list, with no edge of its own,
/// keeps white letters readable on sky and snow. The list follows new comments; once the pilot
/// scrolls back it stays put and an arrow brings it down again.
struct LiveCommentsOverlay: View {
    let comments: [LiveComment]
    let note: String?
    var shadeEnd: CGFloat = Metrics.edge
    var shadeFades = false

    /// The comment at the bottom edge of the list; nil until the list is first laid out.
    @State private var bottomId: String?
    @State private var contentHeight: CGFloat = 0

    var body: some View {
        if !comments.isEmpty || note != nil {
            VStack(alignment: .leading, spacing: 10) {
                if let note {
                    Text(note)
                        .font(.system(size: 13))
                        .foregroundStyle(.white.opacity(0.8))
                        .shadow(color: .black.opacity(0.6), radius: 2, x: 0, y: 1)
                }
                if !comments.isEmpty { list }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(shade)
        }
    }

    /// Without an edge of its own: it starts at the screen's left side and runs `shadeEnd` past the
    /// list. Upright that is the other side of the screen; sideways, where the list covers only
    /// part of the picture, it melts away there instead (`shadeFades`). Below the list it passes
    /// into the shade the screen already has at the bottom.
    private var shade: some View {
        VStack(spacing: 0) {
            LinearGradient(stops: [.init(color: .clear, location: 0), .init(color: .black.opacity(0.16), location: 0.46),
                                   .init(color: .black.opacity(0.45), location: 1)], startPoint: .top, endPoint: .bottom)
                .frame(height: 143)
            Color.black.opacity(0.45)
            LinearGradient(colors: [.black.opacity(0.45), .clear], startPoint: .top, endPoint: .bottom)
                .frame(height: 120)
        }
        .mask(LinearGradient(stops: [.init(color: .black, location: 0.3), .init(color: .black.opacity(shadeFades ? 0.55 : 1), location: 0.7),
                                     .init(color: .black.opacity(shadeFades ? 0 : 1), location: 1)], startPoint: .leading, endPoint: .trailing))
        .padding(.top, -110)
        .padding(.bottom, -120)
        .padding(.leading, -Metrics.edge)
        .padding(.trailing, -shadeEnd)
        .allowsHitTesting(false)
    }

    private var following: Bool { bottomId == nil || bottomId == comments.last?.id }

    private var list: some View {
        ScrollView(.vertical, showsIndicators: false) {
            LazyVStack(alignment: .leading, spacing: 12) {
                ForEach(comments) { comment in
                    CommentRow(comment: comment).id(comment.id)
                }
            }
            .scrollTargetLayout()
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { contentHeight = $0 }
        }
        .scrollPosition(id: $bottomId, anchor: .bottom)
        .defaultScrollAnchor(.bottom)
        .scrollBounceBehavior(.basedOnSize)
        // As tall as the comments, up to about four; a short list leaves the picture free to tap.
        .frame(maxHeight: min(contentHeight, commentsMaxHeight))
        // The oldest visible comment fades out instead of being cut.
        .mask(LinearGradient(stops: [.init(color: contentHeight > commentsMaxHeight ? .clear : .black, location: 0),
                                     .init(color: .black, location: 0.13)], startPoint: .top, endPoint: .bottom))
        .onChange(of: comments.last?.id) { previous, last in
            // Follow the newest comment only while the pilot is at the bottom.
            guard bottomId == nil || bottomId == previous else { return }
            withAnimation(.easeInOut(duration: 0.2)) { bottomId = last }
        }
        .overlay(alignment: .bottomTrailing) {
            if !following {
                Button {
                    withAnimation(.easeInOut(duration: 0.2)) { bottomId = comments.last?.id }
                } label: {
                    Image(systemName: "chevron.down")
                        .font(.system(size: 15, weight: .bold))
                        .foregroundStyle(.black)
                        .frame(width: 36, height: 36)
                        .background(.white.opacity(0.92), in: Circle())
                }
            }
        }
    }
}

private struct CommentRow: View {
    let comment: LiveComment

    var body: some View {
        HStack(alignment: .top, spacing: 10) {
            CommentAvatar(comment: comment).padding(.top, 1)
            VStack(alignment: .leading, spacing: 1) {
                if let name = comment.name {
                    Text(name).font(.system(size: 13, weight: .bold)).lineLimit(1)
                }
                Text(comment.message).font(.system(size: 15)).lineLimit(3)
            }
            .foregroundStyle(.white)
            .shadow(color: .black.opacity(0.6), radius: 2, x: 0, y: 1)
            // As tall as the picture, so a message without a name sits beside its middle.
            .frame(maxWidth: .infinity, minHeight: 35, alignment: .leading)
        }
        .accessibilityElement(children: .combine)
    }
}
