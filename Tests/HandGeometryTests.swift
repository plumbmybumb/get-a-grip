// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest
@testable import Doigt

/// **One hand, four marks** — and the numbers that make them one mark.
///
/// `HandMark` (the widget), `IslandHand` (under the cutout), `FingerGlyph` (the app) and
/// `EdgeMark` (the routine card) are the same drawing at four sizes, which is what lets
/// the app icon and the UI stay the same picture. They used to hold four copies of this
/// array, and four copies is how that promise breaks quietly: one gets tuned, the hand on
/// the card stops being the hand on the island, and nothing fails.
///
/// So the shape is pinned here rather than left to eyes on a screenshot.
final class HandGeometryTests: XCTestCase {

    func testTheFourLengthFactorsAreTheHouseHand() {
        XCTAssertEqual(HandGeometry.lengthFactor, [0.86, 1.0, 0.94, 0.80])
    }

    /// Index, MIDDLE, ring, little — anatomical order, so the mirror that flips a left
    /// hand to a right one keeps the middle finger longest either way round.
    func testTheMiddleFingerIsTheLongest() {
        let factors = HandGeometry.lengthFactor
        XCTAssertEqual(factors.count, 4, "Four fingers; the thumb is drawn separately")
        let middle = factors[1]
        XCTAssertEqual(middle, factors.max())
        for (index, factor) in factors.enumerated() where index != 1 {
            XCTAssertLessThan(factor, middle, "Only the middle finger may be the longest")
        }
        XCTAssertEqual(HandGeometry.longestFactor, middle)
    }

    /// The little finger is the shortest, and the index sits between it and the ring —
    /// the order is what stops the row reading as a chart instead of a hand.
    func testTheLadderRunsLittleIndexRingMiddle() {
        let (index, middle, ring, little) = (HandGeometry.lengthFactor[0], HandGeometry.lengthFactor[1],
                                             HandGeometry.lengthFactor[2], HandGeometry.lengthFactor[3])
        XCTAssertEqual(little, HandGeometry.lengthFactor.min())
        XCTAssertLessThan(little, index)
        XCTAssertLessThan(index, ring)
        XCTAssertLessThan(ring, middle)
    }

    /// A finger is TALLER than it is wide, and by enough that no bar can round into a
    /// dot — the collision that made session dots and finger pips indistinguishable.
    func testABarIsTallerThanItIsWide() {
        XCTAssertGreaterThan(HandGeometry.barAspect, 1.5)
        XCTAssertEqual(HandGeometry.barAspect, 1.75)
    }

    /// An exercise's handle takes the hand's box: the bar on its lower edge, the cords meeting
    /// at the top centre, nothing outside it, and both halves the same. The numbers are shared
    /// with Android.
    func testTheHandleFillsTheHandsBox() {
        XCTAssertEqual([HandGeometry.handleBarWidth, HandGeometry.handleBarHeight, HandGeometry.handleCordWidth],
                       [0.84, 0.42, 0.13])
        XCTAssertEqual(HandGeometry.handleBox(finger: 10, gap: 5), CGSize(width: 55, height: 17.5))
        let box = CGRect(x: 20, y: 40, width: 100, height: 50)
        let bar = HandGeometry.handleBar(in: box)
        XCTAssertEqual(bar.minX, 28, accuracy: 0.001)
        XCTAssertEqual(bar.maxX, 112, accuracy: 0.001)
        XCTAssertEqual(bar.minY, 69, accuracy: 0.001)
        XCTAssertEqual(bar.maxY, box.maxY, accuracy: 0.001)
        let cords = HandGeometry.handleCords(in: box)
        XCTAssertEqual(cords[1].x, box.midX, accuracy: 0.001)
        XCTAssertEqual(cords[0].x - box.minX, box.maxX - cords[2].x, accuracy: 0.001)
        let drawn = HandleMark().path(in: box).boundingRect
        XCTAssertEqual(drawn.minY, box.minY, accuracy: 0.1, "The cords reach the box's upper edge")
        XCTAssertEqual(drawn.maxY, box.maxY, accuracy: 0.1)
        XCTAssertTrue(box.insetBy(dx: -0.1, dy: -0.1).contains(drawn))
        // The cords stop at the bar, so an emptying bar shows nothing of them.
        XCTAssertFalse(HandleMark.cords(in: box).contains(CGPoint(x: cords[0].x, y: bar.midY)))
    }

    /// The island's top follows the safe area: measured on 14/15 Pro, 16/17 Pro and Air.
    func testIslandTopIsPlacedFromTheSafeAreaInset() {
        XCTAssertEqual(IslandGeometry.top(forTopInset: 59), 11)
        XCTAssertEqual(IslandGeometry.top(forTopInset: 62), 14)
        XCTAssertEqual(IslandGeometry.top(forTopInset: 68), 20)
        XCTAssertEqual(IslandGeometry.top(forTopInset: 0), IslandGeometry.fallbackTop,
                       "No window yet: the first island phones' answer, never a negative top")
    }
}
