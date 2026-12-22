// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest
@testable import Doigt

/// What a grip's chart, its Best and its spoken summary read once a hand has its own line:
/// one point per hand per training day, the day's highest.
final class MaxChartDaysTests: XCTestCase {
    private let calendar: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/Paris")!
        return calendar
    }()

    private func at(_ month: Int, _ day: Int, _ hour: Int, _ minute: Int = 0) -> Date {
        calendar.date(from: DateComponents(year: 2026, month: month, day: day, hour: hour, minute: minute))!
    }

    private func day(_ month: Int, _ day: Int) -> DayStamp { DayStamp(year: 2026, month: month, day: day) }

    private func reading(_ side: Side, _ kg: Double, _ at: Date) -> MaxChartDays.Reading {
        .init(side: side, kg: kg, at: at)
    }

    private func days(_ maxes: [MaxChartDays.Reading], _ tests: [MaxChartDays.Reading] = []) -> MaxChartDays? {
        MaxChartDays(maxes: maxes, criticalForce: tests, calendar: calendar)
    }

    func testOnePointPerHandPerDayAndItIsTheHighest() throws {
        let lines = try XCTUnwrap(days([
            reading(.left, 24, at(11, 4, 10)), reading(.left, 26, at(11, 4, 12)), reading(.left, 25, at(11, 4, 19)),
            reading(.right, 22, at(11, 4, 10)),
            reading(.left, 23, at(11, 20, 10)),
        ]))
        XCTAssertEqual(lines.maxes[.left], [.init(day: day(11, 4), kg: 26), .init(day: day(11, 20), kg: 23)])
        XCTAssertEqual(lines.maxes[.right], [.init(day: day(11, 4), kg: 22)])
        XCTAssertEqual(lines.best(.left), 26)
        XCTAssertEqual(lines.best(.right), 22)
    }

    func testTheDayTurnsAtFourInTheMorning() throws {
        let lines = try XCTUnwrap(days([
            reading(.left, 24, at(11, 4, 23, 50)),
            reading(.left, 25, at(11, 5, 3, 59)),
            reading(.left, 23, at(11, 5, 4)),
        ]))
        XCTAssertEqual(lines.maxes[.left], [.init(day: day(11, 4), kg: 25), .init(day: day(11, 5), kg: 23)])
    }

    func testOrderDoesNotMatter() throws {
        let readings = [
            reading(.left, 24, at(11, 4, 10)), reading(.left, 26, at(11, 4, 12)),
            reading(.left, 23, at(11, 20, 10)), reading(.right, 21, at(10, 2, 10)),
        ]
        XCTAssertEqual(days(readings), days(readings.reversed()))
        XCTAssertEqual(days(readings)?.days, [day(10, 2), day(11, 4), day(11, 20)], "oldest first")
    }

    func testASharedMaxNeverJoinsAHand() throws {
        let lines = try XCTUnwrap(days([
            reading(.both, 40, at(11, 4, 10)), reading(.left, 26, at(11, 4, 10)), reading(.both, 41, at(11, 9, 10)),
        ]))
        XCTAssertEqual(lines.maxes[.left], [.init(day: day(11, 4), kg: 26)])
        XCTAssertEqual(lines.maxes[.both]?.map(\.kg), [40, 41])
        XCTAssertNil(lines.maxes[.right], "a hand nobody measured has no line")
        XCTAssertNil(lines.best(.right))
    }

    /// The grip then keeps the chart it always had, whatever its critical force tests say.
    func testASharedOnlyGripHasNoHandLines() {
        XCTAssertNil(days([reading(.both, 30, at(11, 4, 10)), reading(.both, 31, at(11, 9, 10))],
                          [reading(.left, 17, at(11, 9, 10)), reading(.right, 16, at(11, 9, 10))]))
        XCTAssertNil(days([]))
    }

    func testValuesThatAreNotLoadsAreNotPoints() throws {
        XCTAssertNil(days([reading(.left, 0, at(11, 4, 10)), reading(.right, .nan, at(11, 4, 10))]))
        let lines = try XCTUnwrap(days([reading(.left, 25, at(11, 4, 10)), reading(.left, .infinity, at(11, 4, 11)),
                                        reading(.left, -3, at(11, 9, 10))]))
        XCTAssertEqual(lines.maxes[.left], [.init(day: day(11, 4), kg: 25)])
        XCTAssertTrue(lines.domainKg.upperBound.isFinite)
    }

    func testOneDayIsNotEnoughToDraw() throws {
        XCTAssertFalse(try XCTUnwrap(days([
            reading(.left, 24, at(11, 4, 10)), reading(.left, 25, at(11, 4, 11)), reading(.right, 22, at(11, 4, 10)),
        ])).isEnoughToDraw)
        XCTAssertTrue(try XCTUnwrap(days([
            reading(.left, 24, at(11, 4, 10)), reading(.right, 22, at(11, 5, 10)),
        ])).isEnoughToDraw)
        XCTAssertTrue(try XCTUnwrap(days([reading(.left, 24, at(11, 4, 10))],
                                         [reading(.left, 17, at(11, 9, 10))])).isEnoughToDraw,
                      "critical force days are on the chart too")
    }

    func testTheNearestDayWins() throws {
        let lines = try XCTUnwrap(days([
            reading(.left, 24, at(11, 1, 10)), reading(.right, 22, at(11, 11, 10)), reading(.left, 25, at(11, 21, 10)),
        ]))
        func nearest(_ date: Date) -> DayStamp? { lines.nearestDay(to: date, calendar: calendar) }
        XCTAssertEqual(nearest(at(9, 1, 0)), day(11, 1), "before the first day")
        XCTAssertEqual(nearest(at(11, 5, 0)), day(11, 1))
        XCTAssertEqual(nearest(at(11, 7, 0)), day(11, 11))
        XCTAssertEqual(nearest(at(11, 6, 0)), day(11, 11), "halfway is the newer")
        XCTAssertEqual(nearest(at(12, 30, 0)), day(11, 21), "after the last day")
    }

    func testTheAxisFitsTheDataButNoiseCannotFillIt() throws {
        // A few hundred grams apart: the axis stays 5 kg and its air wide.
        let noise = try XCTUnwrap(days([reading(.left, 20.1, at(11, 1, 10)), reading(.left, 20.4, at(11, 9, 10))])).domainKg
        XCTAssertEqual(noise.upperBound - noise.lowerBound, 6, accuracy: 0.001)
        XCTAssertEqual((noise.upperBound + noise.lowerBound) / 2, 20.25, accuracy: 0.001, "centred on the data")
        // The same share of a much stronger hand.
        let strong = try XCTUnwrap(days([reading(.left, 60, at(11, 1, 10)), reading(.left, 59, at(11, 9, 10))])).domainKg
        XCTAssertEqual(strong.upperBound - strong.lowerBound, 14.4, accuracy: 0.001)
        // Real progress sets its own span, critical force and a shared max included.
        let wide = try XCTUnwrap(days([reading(.left, 30, at(11, 1, 10)), reading(.both, 40, at(11, 9, 10))],
                                      [reading(.left, 15, at(11, 9, 10))])).domainKg
        XCTAssertEqual(wide.lowerBound, 12.5, accuracy: 0.001)
        XCTAssertEqual(wide.upperBound, 42.5, accuracy: 0.001)
        // A load is never negative, so neither is the axis.
        let weak = try XCTUnwrap(days([reading(.left, 1, at(11, 1, 10)), reading(.left, 1.2, at(11, 9, 10))])).domainKg
        XCTAssertEqual(weak.lowerBound, 0)
        XCTAssertEqual(weak.upperBound, 6, accuracy: 0.001)
    }
}
