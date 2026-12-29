import Foundation

/**
 * Finds the moment to ask for a store rating: right after a broadcast of a real flight that went
 * well from start to end. The first such broadcast asks, a later one only after a long pause
 * (`mayAsk`). Kept in memory only, so the question never greets someone who just opened the app.
 * Times are seconds of `ProcessInfo.systemUptime`.
 */
struct ReviewMoment {
    /// The app's App Store page with the form for a rating open, for the menu's own entry.
    static let writePage = URL(string: "https://apps.apple.com/app/id6818233095?action=write-review")!

    /// Long enough that the app has shown what it does.
    static let minDelivered: TimeInterval = 3 * 60
    /// Later than this the pilot is busy with something else, perhaps the next flight.
    static let validFor: TimeInterval = 30 * 60
    /// The screen stays free this long before the question, so it does not cut in.
    static let quiet: TimeInterval = 1
    /// The App Store shows the question at most three times a year; asking more often is wasted.
    private static let pause: TimeInterval = 120 * 24 * 60 * 60

    private var delivered: TimeInterval = 0
    private var deliveringSince: TimeInterval?
    private var troubled = false
    private var earnedAt: TimeInterval?

    /// A new broadcast begins; an earlier one no longer counts.
    mutating func started() {
        self = ReviewMoment()
    }

    /// Called with each snapshot: `delivering` while a platform receives the drone's own video,
    /// `troubled` when viewers of any platform saw the broadcast break off or stutter.
    mutating func watched(delivering: Bool, troubled: Bool = false, now: TimeInterval) {
        if troubled { self.troubled = true }
        if let deliveringSince { delivered += now - deliveringSince }
        deliveringSince = delivering ? now : nil
    }

    /// The broadcast ended everywhere; `well` unless something broke it off.
    mutating func ended(well: Bool, now: TimeInterval) {
        watched(delivering: false, now: now)
        earnedAt = well && !troubled && delivered >= Self.minDelivered ? now : nil
        delivered = 0
    }

    func isDue(now: TimeInterval) -> Bool {
        earnedAt.map { now - $0 <= Self.validFor } ?? false
    }

    /// Asked, or not worth asking any more.
    mutating func done() {
        earnedAt = nil
    }

    /// Whether enough time passed since `askedAt`, nil when never asked.
    static func mayAsk(askedAt: Date?, now: Date) -> Bool {
        askedAt.map { now.timeIntervalSince($0) >= pause } ?? true
    }
}
