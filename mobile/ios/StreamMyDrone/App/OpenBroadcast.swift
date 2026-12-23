import Foundation

/**
 * The broadcast that is on, kept on disk so that an app iOS closed in the middle of it can offer
 * to go live again. Every end the app itself makes clears it; what is still there at the next
 * start was cut short. Holds profile ids only, never a key or an address.
 */
struct OpenBroadcast: Codable, Equatable {
    /// Later than this the flight is over.
    static let validFor: TimeInterval = 30 * 60

    let profileIds: [String]
    /// Renewed while live.
    let seenAt: Date

    /// The platforms to go live on again, of those `saved`; empty when it is too long ago.
    func resumable(now: Date, saved: [String]) -> [String] {
        (0...Self.validFor).contains(now.timeIntervalSince(seenAt)) ? profileIds.filter(saved.contains) : []
    }
}
