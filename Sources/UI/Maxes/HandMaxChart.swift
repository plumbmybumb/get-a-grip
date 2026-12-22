// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Charts
import SwiftUI

/// The max curves of a grip whose hands have lines of their own (`MaxChartDays`), and the
/// reading under a finger.
///
/// **Hands differ by LINE and DOT, never by hue**: left is solid with a filled dot, right a
/// long dash with a hollow one, a shared max a thinner line. All bleu, because measured
/// kilograms wear the measurement colour, and all of it survives greyscale. Critical force
/// keeps its steel squares and tells its hands apart the same way.
///
/// The value axis fits the data (`domainKg`): from zero, two hands a kilo or two apart were
/// one thick line along the top.
///
/// Its own view so a drag re-evaluates this chart and nothing else on Benchmarks.
struct HandMaxChart: View {
    let lines: MaxChartDays
    /// The band and the plot together, so the card stands as tall as any other.
    let height: CGFloat
    /// What VoiceOver hears before any day is picked.
    let spoken: String
    let identifier: String

    @Environment(\.weightUnit) private var weightUnit
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.sideColumns) private var side
    /// The band's second line, at the accessibility sizes only.
    @ScaledMetric(relativeTo: .caption) private var bandLine: CGFloat = 16
    /// The day under the finger, kept after it lifts so a tap can be read.
    @State private var picked: DayStamp?
    /// Ticks on a LANDING, as the dials do.
    @State private var landings = 0

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            VStack(spacing: 2) {
                band
                chart
            }
            .frame(height: height + (dynamicTypeSize.isAccessibilitySize ? bandLine : 0))
            .chartReachesCardEdge()
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(spoken)
            .accessibilityValue(shown.map(spokenReading) ?? "")
            .accessibilityAdjustableAction(step)
            .accessibilityIdentifier(identifier)

            legend.accessibilityHidden(true)
        }
        .sensoryFeedback(.selection, trigger: landings)
    }

    // MARK: - Series

    private struct Series: Identifiable {
        let id: String
        let name: String
        let mark: SeriesMark
        let points: [MaxChartDays.Point]
    }

    /// In reading order: the hands, what they share, then critical force. The band and the
    /// legend follow it; the plot draws it backwards, so the hands end up on top.
    private var series: [Series] {
        let sides = [Side.left, .right, .both]
        return sides.compactMap { side in
            lines.maxes[side].map {
                Series(id: "max·\(side.rawValue)",
                       name: side == .both ? String(localized: "Shared max") : side.name,
                       mark: SeriesMark(side: side), points: $0)
            }
        } + sides.compactMap { side in
            lines.criticalForce[side].map {
                Series(id: "cf·\(side.rawValue)", name: String(localized: "Critical force"),
                       mark: SeriesMark(side: side, isCriticalForce: true), points: $0)
            }
        }
    }

    // MARK: - Chart

    private var chart: some View {
        Chart {
            if let shown {
                RuleMark(x: .value("Date", shown.date()))
                    .foregroundStyle(Ink.tertiary.opacity(0.6))
                    .lineStyle(StrokeStyle(lineWidth: 1))
            }
            ForEach(series.reversed()) { series in
                ForEach(series.points, id: \.day) { point in
                    LineMark(x: .value("Date", point.day.date()),
                             y: .value("Max", weightUnit.fromKg(point.kg)),
                             series: .value("Hand", series.id))
                        .interpolationMethod(.monotone)
                        .foregroundStyle(series.mark.color)
                        .lineStyle(series.mark.stroke)
                }
                ForEach(series.points, id: \.day) { point in
                    PointMark(x: .value("Date", point.day.date()),
                              y: .value("Max", weightUnit.fromKg(point.kg)))
                        .symbol { SeriesDot(mark: series.mark) }
                }
            }
        }
        // Clear of the first and last dots, which a fitted axis would otherwise cut in half.
        .chartXScale(range: .plotDimension(startPadding: 5, endPadding: max(5, side.chartEndPadding)))
        .chartYScale(domain: weightUnit.rangeFromKg(lines.domainKg))
        .chartXAxis {
            AxisMarks(values: .automatic(desiredCount: dynamicTypeSize.isAccessibilitySize ? 2 : 3)) { value in
                AxisGridLine().foregroundStyle(Ink.tertiary.opacity(0.2))
                AxisValueLabel(format: .dateTime.day().month(.abbreviated),
                               anchor: side.dateLabelAnchor(value), collisionResolution: .greedy)
            }
        }
        .chartYAxis {
            AxisMarks(position: side.chartValueAxis, values: .automatic(desiredCount: 4)) { _ in
                AxisGridLine().foregroundStyle(Ink.tertiary.opacity(0.2))
                AxisValueLabel()
            }
        }
        .chartOverlay { proxy in
            GeometryReader { geo in
                Color.clear
                    .contentShape(.rect)
                    .onTapGesture { location in
                        guard let day = day(at: location.x, proxy, geo) else { return }
                        pick(day == shown ? nil : day)
                    }
                    // Horizontal only, so a vertical drag begun here still scrolls the page.
                    // A drag never clears just because it crossed the day already picked.
                    .gesture(HorizontalPan(
                        began: { x in pick(day(at: x, proxy, geo)) },
                        changed: { x, _ in pick(day(at: x, proxy, geo)) },
                        ended: {}))
            }
        }
    }

    // MARK: - Picking a day

    /// Checked against the data: the day's only max can be deleted while it is picked.
    private var shown: DayStamp? {
        picked.flatMap { lines.days.contains($0) ? $0 : nil }
    }

    private func day(at x: CGFloat, _ proxy: ChartProxy, _ geo: GeometryProxy) -> DayStamp? {
        guard let anchor = proxy.plotFrame else { return nil }
        let plot = geo[anchor]
        let inside = min(max(0, x - plot.minX), plot.width)
        return proxy.value(atX: inside, as: Date.self).flatMap { lines.nearestDay(to: $0) }
    }

    private func pick(_ day: DayStamp?) {
        guard day != picked else { return }
        picked = day
        landings += 1
    }

    /// What a finger does by dragging, one day at a time. The first step lands on the newest.
    private func step(_ direction: AccessibilityAdjustmentDirection) {
        guard let shown, let index = lines.days.firstIndex(of: shown) else {
            pick(lines.days.last)
            return
        }
        let next = direction == .increment ? index + 1 : index - 1
        if lines.days.indices.contains(next) { pick(lines.days[next]) }
    }

    // MARK: - The band above the plot

    private struct Value: Identifiable {
        let id: String
        let name: String
        let mark: SeriesMark
        let kg: Double
    }

    private func values(on day: DayStamp) -> [Value] {
        series.compactMap { series in
            series.points.first { $0.day == day }
                .map { Value(id: series.id, name: series.name, mark: series.mark, kg: $0.kg) }
        }
    }

    /// The row the unit already stood in. Its height is reserved whether or not a day is
    /// picked, so nothing below it moves; two lines at the accessibility sizes, where the
    /// date and the values cannot share one.
    private var band: some View {
        let unit = Text(weightUnit.symbol)
            .font(.system(.caption2))
            .foregroundStyle(Ink.tertiary)
        return HStack(alignment: .firstTextBaseline, spacing: 8) {
            // Over the labels it is the unit of, whichever edge they are on (`chartValueAxis`).
            if side.trailing > 0 { unit }
            Text(verbatim: dynamicTypeSize.isAccessibilitySize ? "0\n0" : "0")
                .font(.system(.caption))
                .hidden()
                .frame(maxWidth: .infinity)
                .overlay(alignment: .topLeading) {
                    if let shown { reading(shown) }
                }
            if side.trailing == 0 { unit }
        }
    }

    @ViewBuilder
    private func reading(_ day: DayStamp) -> some View {
        let date = Text(day.formatted())
            .font(.system(.caption, weight: .semibold))
            .foregroundStyle(Ink.primary)
        let values = values(on: day)
        if dynamicTypeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 0) {
                date
                ViewThatFits(in: .horizontal) {
                    row(values, named: true).fixedSize()
                    row(values, named: false)
                }
            }
            .lineLimit(1)
            .minimumScaleFactor(0.5)
        } else {
            // The names go first when a day holds more than fits: the marks still say which.
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 12) { date; row(values, named: true) }.fixedSize()
                HStack(spacing: 12) { date; row(values, named: false) }
            }
            .lineLimit(1)
            .minimumScaleFactor(0.7)
        }
    }

    private func row(_ values: [Value], named: Bool) -> some View {
        HStack(spacing: 10) {
            ForEach(values) { value in
                HStack(spacing: 4) {
                    SeriesDot(mark: value.mark)
                    if named {
                        Text(value.name).foregroundStyle(Ink.secondary)
                    }
                    Text(weightUnit.number(value.kg))
                        .monospacedDigit()
                        .foregroundStyle(Ink.primary)
                }
            }
        }
        .font(.system(.caption))
    }

    private func spokenReading(_ day: DayStamp) -> String {
        ([day.formatted()] + values(on: day).map { value in
            // A critical force names its hand too; a max is already named by it.
            let hand = value.mark.isCriticalForce && value.mark.side != .both ? " \(value.mark.side.name)" : ""
            return "\(value.name)\(hand) \(weightUnit.text(value.kg))"
        }).joined(separator: ", ")
    }

    // MARK: - Legend

    /// Each entry is a sample of the very stroke and dot it names. Critical force is named
    /// once: which hand is the line's business, as it is for the maxes.
    @ViewBuilder
    private var legend: some View {
        let hands = [Side.left, .right].filter { lines.maxes[$0] != nil || lines.criticalForce[$0] != nil }
        let handKeys = ForEach(hands, id: \.self) { LegendKey(title: $0.name, mark: SeriesMark(side: $0)) }
        let otherKeys = Group {
            if lines.maxes[.both] != nil {
                LegendKey(title: String(localized: "Shared max"), mark: SeriesMark(side: .both))
            }
            if let test = series.first(where: \.mark.isCriticalForce) {
                LegendKey(title: test.name, mark: test.mark)
            }
        }
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 14) { handKeys; otherKeys }
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 14) { handKeys }
                HStack(spacing: 14) { otherKeys }
            }
            VStack(alignment: .leading, spacing: 6) { handKeys; otherKeys }
        }
    }
}

// MARK: - Marks

/// How one series is drawn, stated once for the plot, the band and the legend.
private struct SeriesMark {
    var side: Side
    var isCriticalForce = false

    var color: Color { isCriticalForce ? StatusTint.calm : Accent.bleu }
    var isHollow: Bool { side == .right }
    var stroke: StrokeStyle {
        switch side {
        case .left:  StrokeStyle(lineWidth: 2, lineCap: .round)
        // Butt ends: round caps would fill a third of each gap.
        case .right: StrokeStyle(lineWidth: 2, lineCap: .butt, dash: [9, 5])
        case .both:  StrokeStyle(lineWidth: 1, lineCap: .round)
        }
    }
    /// A hollow mark is a touch larger, or its ring reads as the lighter fact.
    var size: CGFloat {
        switch side {
        case .left:  isCriticalForce ? 5.5 : 6
        case .right: isCriticalForce ? 6.5 : 7
        case .both:  isCriticalForce ? 4 : 4.5
        }
    }
}

private struct SeriesDot: View {
    var mark: SeriesMark

    var body: some View {
        Group {
            if mark.isCriticalForce { dot(Rectangle()) } else { dot(Circle()) }
        }
        .frame(width: mark.size, height: mark.size)
    }

    @ViewBuilder
    private func dot(_ shape: some InsettableShape) -> some View {
        if mark.isHollow {
            // The card's own fill, twice because it is translucent: once, the line showed
            // through the ring.
            shape.fill(CardFill.flat)
                .overlay { shape.fill(CardFill.flat) }
                .overlay { shape.strokeBorder(mark.color, lineWidth: 1.75) }
        } else {
            shape.fill(mark.color)
        }
    }
}

private struct LegendKey: View {
    var title: String
    var mark: SeriesMark

    var body: some View {
        HStack(spacing: 6) {
            Path { path in
                path.move(to: CGPoint(x: 1, y: 4))
                path.addLine(to: CGPoint(x: 24, y: 4))
            }
            .stroke(mark.color, style: mark.stroke)
            .frame(width: 25, height: 8)
            .overlay { SeriesDot(mark: mark) }
            Text(title)
                .font(.system(.caption))
                .foregroundStyle(Ink.secondary)
                .fixedSize()
        }
    }
}
