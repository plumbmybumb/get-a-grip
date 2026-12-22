// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation

/// Everything History's "Load per grip" deck draws, built OFF the main actor from plain
/// values.
///
/// Built lazily in body, the first open of History decoded every rep blob on the main
/// thread — a freeze growing every week of training. `TrendDeck` now copies columns and
/// still-encoded `resultsData` into `Row`s on main (no decoding), and `build` does the
/// rest detached. The rules live here, pure, where a test can reach them.
struct TrendModel: Equatable, Sendable {
    /// One hang session, as copied off its model on the main actor.
    struct Row: Sendable {
        let id: UUID
        let templateID: UUID?
        let templateName: String
        let startedAt: Date
        /// Still encoded — decoding is the expensive part and happens in `build`.
        let resultsData: Data
    }

    struct GripOption: Hashable, Sendable {
        let key: String
        let grip: GripSpec
        let count: Int
    }

    /// One session on one grip's lines.
    struct Point: Identifiable, Hashable, Sendable {
        let id: UUID
        let date: Date
        /// The session's time-weighted mean on this grip — the "Average load" chart.
        let avgKg: Double
        /// What the session held for its hardest 5 % of time on this grip
        /// (`TrainingLoad.topLoadKg`) — the "Hardest 5 % of time" chart beside it, because
        /// warm-up pulls drag the mean down (support mail, 2026-10-31).
        let topKg: Double
    }

    /// One card: one routine's grips, most-trained first, and each grip's series.
    struct Routine: Identifiable, Equatable, Sendable {
        var id: String { key }
        let key: String
        /// The routine's live name where it exists, else the newest frozen one in the group.
        let name: String
        let grips: [GripOption]
        /// Oldest first, keyed by grip key.
        let series: [String: [Point]]

        /// The shared selection when this routine trained it, else its own most-trained grip —
        /// so the card that DID train the chosen grip keeps it as you swipe back.
        func selectedGrip(_ shared: String?) -> String? {
            if let shared, grips.contains(where: { $0.key == shared }) { return shared }
            return grips.first?.key
        }
    }

    /// Most recently trained first: the FRONT card is the routine you are mid-way through.
    let routines: [Routine]

    /// Cards in the deck, and grips on a card. Every one of them is built at once, and an
    /// imported history can hold thousands.
    static let limit = 20

    /// Where the chart's date labels go, by SESSION, not by calendar (Nuri, 2026-10-04): the x
    /// axis spaces sessions evenly, so two weeks off is not a two-week hole in the line, and
    /// every session ever logged stays in view for the long trend. Up to `desired` indices,
    /// always the first and the last, evenly between.
    static func sessionTicks(count: Int, desired: Int = 4) -> [Int] {
        guard count > 0 else { return [] }
        guard count > desired, desired > 1 else { return Array(0..<count) }
        var ticks: [Int] = []
        for step in 0..<desired {
            let index = Int((Double(step * (count - 1)) / Double(desired - 1)).rounded())
            if ticks.last != index { ticks.append(index) }
        }
        return ticks
    }

    /// A rep the LOAD chart may count: it finished, and a gauge was watching. Gauge-free reps
    /// log 0 kg (truthfully: nothing was measured), and charting those zeros dragged a grip's
    /// line to the floor. The month grid still counts those sessions; only the KILOGRAM
    /// chart ignores them.
    static func chartable(_ rep: RepSummary) -> Bool {
        rep.outcome == .completed && rep.avgKg > 0
    }

    /// The grouping key: the frozen `templateID` when present, else the frozen name. ID first
    /// so a renamed routine keeps ONE line; the name catches pre-ID sessions.
    static func routineKey(templateID: UUID?, templateName: String) -> String {
        templateID?.uuidString ?? templateName
    }

    /// `rows` newest first, as History's query sorts them; hang sessions only.
    /// `routineNames` is the store's live-name map: a session whose routine no longer exists
    /// gets no card (Nuri, 2026-09-20). Deleting a routine now deletes its sessions, so this
    /// catches rows from before that rule and CloudKit imports arriving ahead of their
    /// routine; both still list as sessions.
    static func build(rows: [Row], routineNames: [UUID: String]) -> TrendModel {
        struct Group {
            var name: String?
            var gripCounts: [String: (grip: GripSpec, count: Int)] = [:]
            /// Newest first while folding; reversed at the end.
            var series: [String: [Point]] = [:]
        }
        var groups: [String: Group] = [:]
        var order: [String] = []

        for row in rows {
            if Task.isCancelled { return TrendModel(routines: []) }
            let key = routineKey(templateID: row.templateID, templateName: row.templateName)
            guard groups[key] != nil || order.count < limit else { continue }
            var group = groups[key] ?? Group()
            // One pass per session: grip counts, each grip's time-weighted mean — a rep
            // dropped after a second must not weigh like a full hang (as in
            // `WorkoutLog.avgKg`) — and each grip's reps for its hardest 5 % of time
            // (`TrainingLoad.topLoadKg`). A grip with no held time gets no point on either.
            var held: [String: Double] = [:]
            var weighted: [String: Double] = [:]
            var byGrip: [String: [RepSummary]] = [:]
            var chartedAny = false
            for rep in BlobCodec.decodeArray(RepSummary.self, from: row.resultsData)
            where chartable(rep) {
                chartedAny = true
                let grip = rep.grip.key
                group.gripCounts[grip] = (rep.grip, (group.gripCounts[grip]?.count ?? 0) + 1)
                held[grip, default: 0] += rep.heldSeconds
                weighted[grip, default: 0] += rep.avgKg * rep.heldSeconds
                byGrip[grip, default: []].append(rep)
            }
            for (grip, seconds) in held where seconds > 0 {
                // Never nil here: held time > 0 means a qualifying rep exists.
                guard let top = TrainingLoad.topLoadKg(of: byGrip[grip] ?? []) else { continue }
                group.series[grip, default: []].append(
                    Point(id: row.id, date: row.startedAt,
                          avgKg: weighted[grip, default: 0] / seconds, topKg: top))
            }
            // A card exists from the newest session that charted anything and is named
            // from it; a routine deleted from the store gets none.
            let live = row.templateID.map { routineNames[$0] != nil } ?? true
            if chartedAny, live, group.name == nil {
                group.name = WorkoutLog.displayName(templateID: row.templateID,
                                                    templateName: row.templateName,
                                                    in: routineNames)
                order.append(key)
            }
            groups[key] = group
        }

        let routines = order.prefix(limit).compactMap { key -> Routine? in
            guard let group = groups[key], let name = group.name else { return nil }
            // The annotation is load-bearing: without it this chain exceeds the type
            // checker's time budget.
            let grips: [GripOption] = group.gripCounts
                .map { GripOption(key: $0.key, grip: $0.value.grip, count: $0.value.count) }
                // Count descending, then key, so ties do not shuffle between launches.
                .sorted { $0.count == $1.count ? $0.key < $1.key : $0.count > $1.count }
            return Routine(key: key, name: name, grips: Array(grips.prefix(limit)),
                           series: group.series.mapValues { Array($0.reversed()) })
        }
        return TrendModel(routines: routines)
    }
}
