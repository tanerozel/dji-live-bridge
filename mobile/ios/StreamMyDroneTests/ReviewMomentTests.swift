import XCTest
@testable import StreamMyDrone

final class ReviewMomentTests: XCTestCase {
    private let enough = ReviewMoment.minDelivered

    private func broadcast(_ delivered: TimeInterval, well: Bool = true) -> ReviewMoment {
        var moment = ReviewMoment()
        moment.started()
        moment.watched(delivering: true, now: 0)
        moment.watched(delivering: true, now: delivered)
        moment.ended(well: well, now: delivered)
        return moment
    }

    func testDueAfterABroadcastThatWasLongEnoughAndEndedWell() {
        XCTAssertTrue(broadcast(enough).isDue(now: enough))
        XCTAssertFalse(broadcast(enough - 1).isDue(now: enough))
        XCTAssertFalse(broadcast(enough, well: false).isDue(now: enough))
        XCTAssertFalse(ReviewMoment().isDue(now: 0))
    }

    func testCountsOnlyTheTimeAPlatformReceivedTheDronesVideo() {
        var moment = ReviewMoment()
        moment.started()
        moment.watched(delivering: true, now: 0)
        moment.watched(delivering: false, now: 60)
        // A long break without video, or with a test video, does not count.
        moment.watched(delivering: true, now: 60 + 2 * enough)
        moment.ended(well: true, now: 120 + 2 * enough)
        XCTAssertFalse(moment.isDue(now: 120 + 2 * enough))
    }

    func testAddsUpThePartsAroundAPauseOfTheDrone() {
        var moment = ReviewMoment()
        moment.started()
        moment.watched(delivering: true, now: 0)
        moment.watched(delivering: false, now: enough / 2)
        moment.watched(delivering: true, now: enough)
        moment.ended(well: true, now: enough * 1.5)
        XCTAssertTrue(moment.isDue(now: enough * 1.5))
    }

    func testNotDueWhenAPlatformDroppedOrTheUploadFellBehind() {
        var moment = ReviewMoment()
        moment.started()
        moment.watched(delivering: true, now: 0)
        moment.watched(delivering: true, troubled: true, now: 10)
        moment.watched(delivering: true, now: 20)
        moment.ended(well: true, now: enough * 2)
        XCTAssertFalse(moment.isDue(now: enough * 2))
        // The next broadcast starts with a clean slate.
        moment.started()
        moment.watched(delivering: true, now: 0)
        moment.ended(well: true, now: enough)
        XCTAssertTrue(moment.isDue(now: enough))
    }

    func testRunsOutAndEndsWhenAskedOrWhenTheNextBroadcastStarts() {
        var moment = broadcast(enough)
        XCTAssertTrue(moment.isDue(now: enough + ReviewMoment.validFor))
        XCTAssertFalse(moment.isDue(now: enough + ReviewMoment.validFor + 1))
        moment.done()
        XCTAssertFalse(moment.isDue(now: enough))
        var next = broadcast(enough)
        next.started()
        XCTAssertFalse(next.isDue(now: enough))
    }

    func testAsksAgainOnlyAfter120Days() {
        let asked = Date(timeIntervalSince1970: 1_800_000_000)
        let day: TimeInterval = 24 * 60 * 60
        XCTAssertTrue(ReviewMoment.mayAsk(askedAt: nil, now: asked))
        XCTAssertFalse(ReviewMoment.mayAsk(askedAt: asked, now: asked + 119 * day))
        XCTAssertTrue(ReviewMoment.mayAsk(askedAt: asked, now: asked + 120 * day))
    }
}
