// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation

/// What a grip's max chart draws once a hand has a line of its own: **one point per hand
/// per training day, the day's highest.** The chart, Best and the spoken summary all read
/// this one list, so they cannot disagree.
///
/// Retries on one evening are one fact. Drawn separately, they stood as a vertical zigzag
/// on a single date and a finger could never have said which of them it was reading.
///
/// A grip with only a shared max never gets one (`init?` is nil) and keeps its own chart.
struct MaxChartDays: Equatable, Sendable {
    /// One saved value, as the records hold it.
    struct Reading: Equatable, Sendable {
        var side: Side
        var kg: Double
        var at: Date
    }

    struct Point: Equatable, Sendable {
        var day: DayStamp
        var kg: Double
    }

    /// Oldest first. A side nobody recorded has no entry, so `.both` is never folded into a
    /// hand, and a hand never into it.
    let maxes: [Side: [Point]]
    let criticalForce: [Side: [Point]]
    /// Every day with a point on it, oldest first: what a finger on the chart can land on.
    let days: [DayStamp]

    /// Nil unless a left or right max exists.
    init?(maxes: [Reading], criticalForce: [Reading] = [], calendar: Calendar = .current) {
        let maxes = Self.daily(maxes, calendar: calendar)
        guard maxes[.left] != nil || maxes[.right] != nil else { return nil }
        self.maxes = maxes
        self.criticalForce = Self.daily(criticalForce, calendar: calendar)
        days = Set((Array(maxes.values) + Array(self.criticalForce.values)).joined().map(\.day)).sorted()
    }

    /// The rule itself. The day turns at 04:00 (`DayStamp.rolloverHour`), and a value that is
    /// not a load (zero, or not a number) is not a point.
    static func daily(_ readings: [Reading], calendar: Calendar = .current) -> [Side: [Point]] {
        var best: [Side: [DayStamp: Double]] = [:]
        for reading in readings where reading.kg.isFinite && reading.kg > 0 {
            let day = DayStamp(trainingDayOf: reading.at, calendar: calendar)
            best[reading.side, default: [:]][day] = max(best[reading.side]?[day] ?? 0, reading.kg)
        }
        return best.mapValues { days in
            days.map { Point(day: $0.key, kg: $0.value) }.sorted { $0.day < $1.day }
        }
    }

    /// Two days. The readout above already states one day's numbers.
    var isEnoughToDraw: Bool { days.count >= 2 }

    func best(_ side: Side) -> Double? { maxes[side]?.map(\.kg).max() }

    /// The day closest to `date`; halfway between two is the newer.
    func nearestDay(to date: Date, calendar: Calendar = .current) -> DayStamp? {
        days.reversed().min { a, b in
            abs(a.date(calendar: calendar).timeIntervalSince(date))
                < abs(b.date(calendar: calendar).timeIntervalSince(date))
        }
    }

    /// The value axis in kilograms: the data with a tenth of the span clear on each side.
    /// Never tighter than 5 kg or a fifth of the highest point, whichever is more, so a
    /// few hundred grams of day-to-day noise cannot fill the chart.
    var domainKg: ClosedRange<Double> {
        let values = (Array(maxes.values) + Array(criticalForce.values)).joined().map(\.kg)
        guard let low = values.min(), let high = values.max() else { return 0...5 }
        let span = max(high - low, 5, high * 0.2) * 1.2
        let bottom = max(0, (low + high - span) / 2)
        return bottom...(bottom + span)
    }
}
