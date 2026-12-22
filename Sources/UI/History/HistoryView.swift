// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftData
import SwiftUI

/// What you have actually done, and whether it is going anywhere.
///
/// Two questions, in this order: **did I show up** (the month grid, the ritual) and
/// **is it getting stronger** (the per-grip trend, the training). Consistency comes
/// first: for a twice-a-day habit, turning up is the whole game, and a load chart that
/// creeps up while the grid is full of holes is telling you a comforting lie.
///
/// Every number comes from `WorkoutLog`, which freezes its plan and each rep's grip at
/// save time, so editing or deleting a routine never rewrites what you DID. Its NAME is
/// the one exception — see `WorkoutLog.displayName(in:)`.
struct HistoryView: View {
    @Environment(\.weightUnit) private var weightUnit
    /// Newest first — the session you are most likely looking for is the one you just did.
    @Query(sort: [SortDescriptor(\WorkoutLog.startedAt, order: .reverse)])
    private var logs: [WorkoutLog]

    /// The export's worker fetches from this container on a context of its own — see
    /// `AnalysisExportAssembler.Source`.
    @Environment(\.modelContext) private var modelContext

    @Environment(DayClock.self) private var clock
    @Environment(TemplateStore.self) private var templates
    @Environment(\.extraName) private var extraName
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// Half of the wide-layout gate; the view's own aspect is the other half. See `body`.
    @Environment(\.horizontalSizeClass) private var sizeClass
    /// The other half — wider than tall — and the width the wide layout divides. Written
    /// by `onGeometryChange` only when its answer changes; a screen-level `GeometryReader`
    /// rebuilt everything inside it on any geometry change (the undo bar's inset, say).
    @State private var isLandscape = false
    @State private var viewWidth: CGFloat = 0

    @State private var undoTick = 0
    /// Expanded stays expanded while the tab lives; collapsing back is just scrolling
    /// up, so there is no "show fewer".
    @State private var showAllSessions = false
    @State private var calendarShare: ShareCalendarRequest?
    @State private var analysisExport: AnalysisExportRequest?
    /// The session pushed onto this stack — a VALUE copied off the log at the tap, so a
    /// Delete from the detail cannot leave its view reading a removed model.
    @State private var openedSession: SessionDetailContent?

    /// Decoded rep blobs, once per log EVER.
    ///
    /// `WorkoutLog.resultsData` is write-once, so this never invalidates. Only session rows
    /// read it (one leading grip per visible row); the trend deck decodes its own copy off
    /// the main actor (`TrendModel`). A reference type mutated during body, outside
    /// observation — the same trick as ForceTraceView's AxisMemory.
    ///
    /// A deleted log's entry is left behind on purpose: undo re-inserts the SAME id with
    /// byte-identical `resultsData`, so the stale entry is still the right answer.
    private final class RepsCache {
        var byID: [UUID: [RepSummary]] = [:]
    }
    @State private var repsCache = RepsCache()

    private func reps(for log: WorkoutLog) -> [RepSummary] {
        if let hit = repsCache.byID[log.id] { return hit }
        let decoded = log.reps
        repsCache.byID[log.id] = decoded
        return decoded
    }

    /// The column-only folds over the whole history — the month grid's ledger and the
    /// odometer — kept for as long as the query hands back the SAME rows.
    ///
    /// This body re-runs for things that change none of their inputs ("Show earlier", the
    /// undo bar, a sheet). The key is the rows' IDENTITY (a pointer compare per row, so
    /// nothing is faulted) plus the day and the tracking start. A new, deleted or restored
    /// session is a different object, so the key cannot miss a change; the one field edited
    /// in place on a saved log is its grade, which neither fold reads. `generation` counts
    /// the rebuilds, which is what `TrendDeck` compares itself on.
    private final class DerivedCache {
        private var rows: [WorkoutLog] = []
        private var today: DayStamp?
        private var trackingSince: DayStamp?
        private(set) var generation = 0
        private(set) var ledger: DayLedger?
        private(set) var lifetime = LifetimeStats()

        func refresh(logs: [WorkoutLog], today: DayStamp, trackingSince: DayStamp?) {
            let sameRows = rows.count == logs.count
                && zip(rows, logs).allSatisfy { $0 === $1 }
            if !sameRows {
                rows = logs
                generation += 1
                lifetime = logs.lifetime
                ledger = nil
            }
            if ledger == nil || self.today != today || self.trackingSince != trackingSince {
                self.today = today
                self.trackingSince = trackingSince
                ledger = DayLedger(logs: logs, today: today, trackingSince: trackingSince)
            }
        }
    }
    @State private var derived = DerivedCache()
    /// Here rather than in `TrendDeck`, whose view is made again by a fold or a rotation.
    @State private var trend: TrendCache

    init(trend: TrendCache = TrendCache()) {
        _trend = State(initialValue: trend)
    }

    var body: some View {
        NavigationStack {
            // TWO PANES when the window is regular-width AND either wider than tall (an iPad
            // in landscape, a foldable opened sideways) or wide enough for two ~300 pt
            // panes in portrait — the unfolded iPhone Duo (669 pt) and an iPad in portrait,
            // the same shape, where one `List` drew the month grid's cells as coasters
            // (2026-10-31, `docs/IPHONE_DUO.md`). Size class and width, never the idiom — a
            // Slide Over or Split View column is compact and stays a phone.
            // (`RunnerView.live(_:)` still gates on the landscape half alone: a runner's
            // two columns are a different question from a list beside its summaries.)
            content(wide: sizeClass == .regular && (isLandscape || viewWidth >= Self.twoPanePortraitWidth),
                    width: viewWidth)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .onGeometryChange(for: Bool.self, of: { $0.size.width > $0.size.height }) {
                    isLandscape = $0
                }
                .onGeometryChange(for: CGFloat.self, of: { $0.size.width }) { viewWidth = $0 }
                .navigationTitle("History")
            .navigationSubtitle(subtitle.naming(extraName))
            // The screen-level action lives on the screen's bar: the month card's share
            // button exports ONE calendar as a picture, this exports the whole ledger. A
            // second button on the card would read as a variant of the first.
            .toolbar {
                ToolbarItem(placement: .primaryAction) { exportButton }
            }
            // A PUSH inside History's own stack (support request, Gleb, 1.4.0: "I can't
            // open each one to see the insights"). The back button says where it goes,
            // and the tab bar stays, as for any drill-down in a tab.
            .navigationDestination(item: $openedSession) { session in
                SessionDetailView(content: session,
                                  onExport: { analysisExport = makeExportRequest(session: session) },
                                  onDelete: { delete(session) })
            }
            #if DEBUG
            // Headless screenshots: `-openSession N` pushes the Nth row (simctl can't tap).
            .task {
                let args = ProcessInfo.processInfo.arguments
                guard openedSession == nil, let flag = args.firstIndex(of: "-openSession"),
                      flag + 1 < args.count, let index = Int(args[flag + 1]),
                      logs.indices.contains(index) else { return }
                open(logs[index])
            }
            #endif
        }
        // Declared ONCE and shared by both layouts, or the wide window would get two
        // undo bars and two copies of every sheet.
        .safeAreaInset(edge: .bottom) { undoBar }
        .sensoryFeedback(.success, trigger: undoTick)
        .sheet(item: $calendarShare) { request in
            ShareCalendarSheet(request: request) {
                calendarShare = nil
            }
        }
        .sheet(item: $analysisExport) { request in
            AnalysisExportSheet(request: request) {
                analysisExport = nil
            }
        }
    }

    /// One column or two, built from the same blocks.
    ///
    /// The empty state stays single-column in both: with nothing logged there is no log
    /// to stand beside the summaries, and two half-empty panes state the emptiness twice.
    @ViewBuilder
    private func content(wide: Bool, width: CGFloat) -> some View {
        if logs.isEmpty {
            List {
                emptyCard.houseListRow(top: 12, bottom: 10)
            }
            .historyList()
            .onAppear { trend.forget() }
            // ALWAYS via `.background {}`, never a ZStack sibling: as a sibling it disturbs
            // the safe-area layout and the title creeps under the status bar.
            .background { AppBackground() }
        } else {
            // Folded once per CHANGE to the rows, not per body evaluation, and handed down.
            // See `DerivedCache` and `DayLedger`.
            let _ = derived.refresh(logs: logs, today: clock.today,
                                    trackingSince: templates.trackingSince)
            let ledger = derived.ledger ?? DayLedger(logs: logs, today: clock.today,
                                                     trackingSince: templates.trackingSince)
            if wide {
                twoPane(ledger: ledger, lifetime: derived.lifetime, width: width)
            } else {
                singleColumn(ledger: ledger, lifetime: derived.lifetime)
            }
        }
    }

    /// The phone's History: one `List`, the two summary blocks as rows above the log.
    ///
    /// A real `List` rather than `ScreenScaffold`'s ScrollView, as on Maxes: swipe-to-delete,
    /// the row-slide physics and the full-swipe commit come from UIKit, and a hand-rolled
    /// drag never matches them.
    private func singleColumn(ledger: DayLedger, lifetime: LifetimeStats) -> some View {
        List {
            monthBlock(ledger).summaryListRow(top: 12, bottom: 6)
            trendBlock().summaryListRow(top: 6, bottom: 6)
            // THIRD, above the log (Nuri, 2026-09-20): month says how often, trend how
            // hard, the odometer how much — with the sessions it adds up right under it.
            lifetimeBlock(lifetime).summaryListRow(top: 6, bottom: 6)
            sessionRows
        }
        .historyList()
        // `.background {}`, never a ZStack sibling — see `content(wide:width:)`.
        .background { AppBackground() }
    }

    /// An iPad in landscape: the summaries left, the log right.
    ///
    /// Full-bleed, the one `List` grew the grid's cells to coasters and every session row a
    /// metre wide. Same two questions in the same order, turned ninety degrees. The right
    /// half stays a real `List` for the swipes; the summaries move to a plain ScrollView so
    /// the grid and trend stay put while years of sessions scroll past them.
    private func twoPane(ledger: DayLedger,
                         lifetime: LifetimeStats,
                         width: CGFloat) -> some View {
        HStack(spacing: 0) {
            ScrollView {
                // 12 between the blocks and 12 above the first, so the column keeps the
                // rhythm the `List` rows have today.
                VStack(spacing: 12) {
                    summaryBlocks(ledger: ledger, lifetime: lifetime, wide: true)
                }
                .padding(.top, 12)
                .padding(.bottom, 24)
            }
            // Two cards usually fit the height; nothing should rubber-band when they do.
            .scrollBounceBehavior(.basedOnSize)
            .scrollEdgeEffectStyle(.soft, for: .bottom)
            .frame(width: summaryWidth(in: width))

            List { sessionRows }
                .historyList()
        }
        // ONE field behind both panes: the mesh, highlight and vignette are relative to
        // their own bounds, so two would seam down the divider. Still `.background {}`.
        .background { AppBackground() }
    }

    /// How wide the summaries stand.
    ///
    /// A little under half the window, capped at the regular-width column: past 560 the
    /// five-week grid spaces its cells until a week stops reading as a row, and the log is
    /// the longer thing. Never more than half, so the sessions never get a gutter.
    ///
    /// The floor is the grid's card minimum (280), not the old 420 (2026-10-31): on an
    /// unfolded Duo (669 pt) 420 hit the half cap and split it 334/334, which truncated
    /// every session row's load ("23.2…"). At 0.44 the summaries are 294 — the month grid
    /// keeps square cells, the trend chips are a scrolling rail at any width — and the log
    /// gets 375, a 375 pt phone's row. A window wide enough for 0.44 × total ≥ 420 (every
    /// iPad landscape) is unchanged.
    private func summaryWidth(in total: CGFloat) -> CGFloat {
        min(max(total * 0.44, Metrics.cardMinWidth), Metrics.maxContentWidthRegular, total * 0.5)
    }

    /// The narrowest portrait window that gets two panes: two `cardMinWidth` cards with
    /// the house margins. 622 — the unfolded Duo is 669 on the simulator, 626 by the press
    /// figure.
    static let twoPanePortraitWidth: CGFloat = Metrics.cardMinWidth * 2 + Metrics.hPadding * 2 + Metrics.spacing

    // MARK: - The blocks both layouts are made of

    /// One card per 5-WEEK WINDOW, swiped like every other deck (Nuri, 2026-08-10), and
    /// only a deck once a second window exists to swipe to — the same rule as Today's.
    ///
    /// The block pads ITSELF rather than leaning on a row inset because it sits in two
    /// containers: the deck manages its own margins so the neighbour peeks at the
    /// container's edge (the screen in one column, the left pane in two).
    @ViewBuilder
    private func monthBlock(_ ledger: DayLedger, wide: Bool = false) -> some View {
        Group {
            if monthPageCount(ledger) > 1 {
                // In the wide pane the neighbour must not peek: cut off by the pane's edge
                // rather than the screen's, a sliver of card reads as a glitch. The deck
                // still pages; the indicator says so.
                monthDeck(ledger, peeks: !wide)
            } else {
                monthCard(0, ledger).columnPadding()
            }
        }
        // Stagger stops at the cards, the only rows guaranteed on screen at load. A
        // `List` is lazy, so a staggered session row would replay its entrance
        // mid-scroll and read as a glitch.
        .staggerIn(0)
    }

    /// One trend card per routine with measured pulls — see `TrendDeck`, which owns the
    /// grip selection and builds its model off the main actor, so a chip tap re-runs
    /// that block alone.
    private func trendBlock(wide: Bool = false) -> some View {
        TrendDeck(generation: derived.generation, logs: logs,
                  routineNames: templates.routineNames, cache: trend, wide: wide)
            .equatable()
            .staggerIn(1)
    }

    /// Both summaries, in order, for the wide layout's left column — the same views the
    /// single column places as `List` rows, so the two layouts cannot drift.
    @ViewBuilder
    private func summaryBlocks(ledger: DayLedger,
                               lifetime: LifetimeStats,
                               wide: Bool = false) -> some View {
        monthBlock(ledger, wide: wide)
        trendBlock(wide: wide)
        lifetimeBlock(lifetime)
    }

    /// The all-time card — see `LifetimeCard`. Same margins as the two blocks above it.
    private func lifetimeBlock(_ lifetime: LifetimeStats) -> some View {
        LifetimeCard(stats: lifetime)
            .columnPadding()
    }

    /// The log itself: label, sessions, the door to the rest, the footnote. `List` rows
    /// in BOTH layouts — that is what keeps the swipes.
    @ViewBuilder
    private var sessionRows: some View {
        // A plain row, never a `Section` header: plain-style headers PIN, and the
        // content then scrolls illegibly behind a clear background.
        CapsLabel(String(localized: "Sessions")).houseListRow(top: 10, bottom: 2)

        // TEN, then a door (Nuri, 2026-08-10): the log grows forever. The recent ones
        // are the ones you check; the rest are one tap away, not gone.
        ForEach(visibleLogs) { log in
            // A row OPENS its session; the swipes stay what they were.
            Button { open(log) } label: {
                SessionRow(log: log,
                           name: displayName(of: log),
                           leadingGrip: reps(for: log).first?.grip)
                    // MANDATORY: the row's Spacer and padding take no taps otherwise.
                    .contentShape(.rect)
            }
            .buttonStyle(PressFeedbackButtonStyle(scales: false))
            .accessibilityHint("Opens this workout")
            .accessibilityIdentifier("history.session")
            .sessionListRow()
            .swipeActions(edge: .leading, allowsFullSwipe: false) {
                Button {
                    analysisExport = makeExportRequest(workout: log)
                } label: {
                    Label("Share", systemImage: "square.and.arrow.up")
                }
                .tint(Accent.graphite)
                .accessibilityLabel("Export workout")
            }
            .swipeActions(edge: .trailing, allowsFullSwipe: true) {
                deleteButton(log)
            }
        }

        if !showAllSessions, logs.count > Self.recentSessionLimit {
            showAllRow
        }

        footnote.houseListRow(top: 14, bottom: 24)
    }

    /// Offered even with nothing logged — the sheet then says there is nothing to
    /// export, better than a toolbar item present on some launches and not others.
    private var exportButton: some View {
        Button {
            analysisExport = makeExportRequest()
        } label: {
            Image("glyph.export")
                .font(.system(.body, weight: .semibold))
                .foregroundStyle(Accent.graphite)
                // A toolbar item sizes its own hit area, but the shape has to be declared
                // or only the glyph's opaque pixels take the tap.
                .contentShape(.rect)
        }
        .accessibilityLabel("Export for analysis")
    }

    /// Freeze an address at the tap — nothing here walks the history. The sheet opens at
    /// once and its worker fetches rows and blobs off the main actor.
    private func makeExportRequest(workout: WorkoutLog? = nil) -> AnalysisExportRequest {
        let source = AnalysisExportAssembler.Source(
            container: modelContext.container,
            workoutID: workout?.id,
            routineNames: templates.routineNames,
            today: clock.today)
        return AnalysisExportRequest(
            source: source,
            workout: workout.map { .init(name: displayName(of: $0), day: $0.day) })
    }

    /// The detail's Export: the same per-workout export the leading swipe makes, addressed
    /// by the snapshot's id, so it never touches the model.
    private func makeExportRequest(session: SessionDetailContent) -> AnalysisExportRequest {
        let source = AnalysisExportAssembler.Source(
            container: modelContext.container,
            workoutID: session.id,
            routineNames: templates.routineNames,
            today: clock.today)
        return AnalysisExportRequest(source: source,
                                     workout: .init(name: session.name, day: session.day))
    }

    // MARK: - Opening a session

    /// Copy the tapped log into the detail's value. Reps come from `RepsCache`, so a
    /// session's blob is still decoded once ever; the plan blob and the max records are
    /// read for THIS session only, and only for the kinds that can have them — nothing on
    /// this path scales with the length of the history.
    private func open(_ log: WorkoutLog) {
        var records: [SessionDetailContent.RecordFact] = []
        let window: ClosedRange<Date>? = switch log.kind {
        case .hang:
            log.finishedAt.addingTimeInterval(-60)...log.finishedAt.addingTimeInterval(SessionDetailContent.saveWindow)
        case .benchmark:
            // The training day's span, padded for the 04:00 rollover; the rule itself
            // then keeps only records whose training day IS this one.
            log.day.date().addingTimeInterval(-86_400)...log.day.date().addingTimeInterval(3 * 86_400)
        default:
            nil
        }
        if let window {
            let lo = window.lowerBound, hi = window.upperBound
            let descriptor = FetchDescriptor<MaxRecord>(
                predicate: #Predicate { $0.recordedAt >= lo && $0.recordedAt <= hi })
            records = ((try? modelContext.fetch(descriptor)) ?? []).map(SessionDetailContent.RecordFact.init)
        }
        openedSession = SessionDetailContent(log: log, name: displayName(of: log),
                                             reps: reps(for: log), records: records)
    }

    /// Delete from the detail: pop first, then the store's own delete — which fills the
    /// undo slot only when the delete landed, so History's Undo bar is waiting on return.
    /// No dialog, same bargain as the swipe.
    private func delete(_ session: SessionDetailContent) {
        openedSession = nil
        guard let log = logs.first(where: { $0.id == session.id }) else { return }
        _ = templates.deleteSession(log)
    }

    private static let recentSessionLimit = 10

    private var visibleLogs: [WorkoutLog] {
        showAllSessions ? logs : Array(logs.prefix(Self.recentSessionLimit))
    }

    /// The door to the rest of the log. Says HOW MANY it is holding back — "show more"
    /// hiding an unknown quantity reads as a trick.
    private var showAllRow: some View {
        Button {
            withAnimation(Motion.state(reduceMotion)) { showAllSessions = true }
        } label: {
            HStack(spacing: 6) {
                Text("Show \(logs.count - Self.recentSessionLimit) earlier sessions")
                Image(systemName: "chevron.down")
                    .font(.system(.caption, weight: .semibold))
            }
            .font(.system(.footnote, weight: .semibold))
            .foregroundStyle(Accent.graphite)
            .frame(maxWidth: .infinity, minHeight: 44)
            // MANDATORY: a centred label in a full-width row takes taps only on its glyphs.
            .contentShape(.rect)
        }
        .buttonStyle(PressFeedbackButtonStyle())
        .houseListRow(top: 2, bottom: 2)
    }

    /// Full swipe is ON here, unlike Maxes, where `recordMax` stamps `recordedAt` as NOW
    /// so restoring a max would move it to today. A `WorkoutLog` is frozen — undo puts back
    /// the same id, dates and raw blobs — so the house gesture applies.
    private func deleteButton(_ log: WorkoutLog) -> some View {
        Button(role: .destructive) {
            _ = templates.deleteSession(log)
        } label: {
            Label("Delete", systemImage: "trash")
        }
        .tint(Accent.alarm)
        .accessibilityLabel(String(localized: "Delete this session, \(displayName(of: log)) on \(log.historyDate().formatted(.dateTime.weekday(.wide).day().month(.wide)))"))
    }

    /// No confirmation dialog, same bargain as a deleted routine: a dialog taxes every
    /// swipe that meant it and gets dismissed blindly; ten seconds of Undo costs nothing.
    @ViewBuilder
    private var undoBar: some View {
        VStack(spacing: 0) {
            if templates.lastDeletedSession != nil {
                UndoBar(message: String(localized: "Session deleted")) {
                    templates.undoDeleteSession()
                    undoTick += 1
                }
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        // 8, not 4: the bar sat close enough to the tab bar that a reach for Undo
        // could land on the tab strip instead.
        .padding(.bottom, 8)
        .animation(Motion.state(reduceMotion),
                   value: templates.lastDeletedSession)
    }

    /// What a delete here does and does not touch, said once at the foot of the list:
    /// deleting a session moves the month grid and the trend, which is a lot of
    /// consequence for a swipe, so the screen says so.
    private var footnote: some View {
        Text("Deleting a session also removes it from your streak and trends.")
            .font(.system(.footnote))
            .foregroundStyle(Ink.tertiary)
            .fixedSize(horizontal: false, vertical: true)
    }

    private var subtitle: String {
        logs.isEmpty ? String(localized: "Sessions and trends") : String(localized: "\(logs.count) session\(logs.count == 1 ? "" : "s")")
    }

    // MARK: - Empty

    private var emptyCard: some View {
        MaterialCard(surface: .flat) {
            VStack(alignment: .leading, spacing: 12) {
                CapsLabel(String(localized: "Nothing here yet"))
                Image("tab.history")
                    .font(.system(.largeTitle, weight: .light))
                    .foregroundStyle(Ink.tertiary.opacity(0.55))
                    .accessibilityHidden(true)
                Text("Your finished sessions and trends show up here.")
                    .font(.system(.subheadline))
                    .foregroundStyle(Ink.secondary)
            }
            .fixedSize(horizontal: false, vertical: true)
        }
    }

    // MARK: - The month

    /// The month grid's whole input, folded ONCE.
    ///
    /// Each cell used to scan the whole log array for itself (`fraction`, `climb`,
    /// `benchmark`, and a `min()` for `trackingSince` inside per-day loops): ~200
    /// whole-array passes per 35-day card, rebuilt during a deck swipe. Invisible at
    /// ninety sessions, not at two years of twice-daily training.
    ///
    /// Now one pass, and every cell is a dictionary lookup. A value built in `body`, not a
    /// cache: `logs` is a `@Query` that gains and loses rows, and `count` is no honest
    /// invalidation key (delete one, add one).
    /// Internal ONLY so `HistoryLedgerTests` can pin the day-fill rule the grid draws.
    struct DayLedger {
        /// What happened on one day, in the four terms the grid asks about.
        private struct Day {
            var hangs = 0
            /// The target frozen INTO the logs, not today's setting: a day trained under
            /// a once-a-day routine was a full day, even if the routine now asks for two.
            var target = 1
            var settled = false
            var climbed = false
            var benchmarked = false
        }

        private var days: [Int: Day] = [:]
        /// The first day there is any evidence of. Days before it are not missed days:
        /// drawing them as empty boxes would make a day without the app look skipped.
        let trackingSince: DayStamp

        init(logs: [WorkoutLog], today: DayStamp, trackingSince: DayStamp? = nil) {
            var earliest: Int?
            for log in logs {
                earliest = Swift.min(earliest ?? log.dayKey, log.dayKey)
                var day = days[log.dayKey] ?? Day()
                day.target = Swift.max(day.target, log.sessionsPerDayTarget)
                if log.kind.countsAsHang { day.hangs += 1 }
                if log.kind.settlesDay { day.settled = true }
                // Same predicate `Collection.climb(on:)` filters on, minus its hardest-first
                // precedence: the cell and the legend only want a yes or no.
                if log.kind.isClimb { day.climbed = true }
                if log.kind == .benchmark { day.benchmarked = true }
                days[log.dayKey] = day
            }
            self.trackingSince = trackingSince ?? earliest.map { DayStamp(raw: $0) } ?? today
        }

        func fraction(on day: DayStamp) -> Double {
            guard let d = days[day.raw] else { return 0 }
            // A climb — or a benchmark — FILLS the day: both complete it outright, so a
            // half-height bar would contradict the sentence on Today. The notch drawn
            // over the fill stays climb-only.
            guard !d.settled else { return 1 }
            return min(1, Double(d.hangs) / Double(d.target))
        }

        func climbed(on day: DayStamp) -> Bool { days[day.raw]?.climbed ?? false }
        func benchmarked(on day: DayStamp) -> Bool { days[day.raw]?.benchmarked ?? false }
    }

    /// Every 5-week window since tracking began, one card each, newest in front, with the
    /// same deck physics as Today and the trend. LAZY, unlike the other decks: the page
    /// count grows with history and must not build seventy hidden grids at once.
    /// `peeks` is the phone's 20 pt of neighbour; off in the wide pane, where a page
    /// indicator carries the "there is more" instead.
    private func monthDeck(_ ledger: DayLedger, peeks: Bool = true) -> some View {
        ScrollView(.horizontal) {
            LazyHStack(alignment: .top, spacing: 8) {
                ForEach(0..<monthPageCount(ledger), id: \.self) { window in
                    monthCard(window, ledger)
                        .containerRelativeFrame(.horizontal)
                }
            }
            .scrollTargetLayout()
        }
        .scrollTargetBehavior(.viewAligned(limitBehavior: .always))
        .scrollIndicators(peeks ? .hidden : .automatic)
        // Under a side column to the window edge — see `SideColumns`.
        .sideColumnRail(peek: peeks ? 8 : 0, insideColumn: false)
    }

    /// How many windows have anything to show: from today back to the first day on
    /// record, in 35-day pages.
    private func monthPageCount(_ ledger: DayLedger) -> Int {
        let span = clock.today.raw - ledger.trackingSince.raw + 1
        return max(1, Int((Double(span) / 35).rounded(.up)))
    }

    /// Five weeks ending 35×`window` days ago. Window 0 is home — the last five weeks.
    private func monthCard(_ window: Int, _ ledger: DayLedger) -> some View {
        let days = monthDays(window)
        return MaterialCard(surface: .flat) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 8) {
                    CapsLabel(windowTitle(window, days: days))
                    Spacer(minLength: 8)
                    Button {
                        calendarShare = ShareCalendarRequest(
                            days: days,
                            ledger: ledger,
                            title: windowTitle(window, days: days),
                            today: clock.today,
                            bestPull: heaviestCurrentMax)
                    } label: {
                        Image(systemName: "square.and.arrow.up")
                            .font(.system(.body, weight: .semibold))
                            .foregroundStyle(Accent.graphite)
                            .frame(width: 44, height: 44)
                            .contentShape(.rect)
                    }
                    .buttonStyle(PressFeedbackButtonStyle())
                    .accessibilityLabel("Share this five-week calendar")
                }
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: 7),
                          spacing: 6) {
                    ForEach(days, id: \.self) { day in
                        DayCell(fraction: ledger.fraction(on: day),
                                isToday: day == clock.today,
                                isTracked: day >= ledger.trackingSince,
                                climbed: ledger.climbed(on: day),
                                benchmarked: ledger.benchmarked(on: day))
                    }
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(monthSpokenSummary(days, ledger))

                Text(monthSummary(window, days: days, ledger))
                    .font(.system(.footnote))
                    .monospacedDigit()
                    .foregroundStyle(Ink.tertiary)

                // Only once there is a marked cell to explain.
                HStack(spacing: 14) {
                    if days.contains(where: { ledger.climbed(on: $0) }) {
                        HStack(spacing: 6) {
                            RoundedRectangle(cornerRadius: 3, style: .continuous)
                                .fill(Accent.graphite)
                                .frame(width: 14, height: 14)
                                .climbNotch(true)
                            Text("Climbing gym")
                                .font(.system(.footnote))
                                .foregroundStyle(Ink.tertiary)
                        }
                    }
                    if days.contains(where: { ledger.benchmarked(on: $0) }) {
                        HStack(spacing: 6) {
                            RoundedRectangle(cornerRadius: 3, style: .continuous)
                                .fill(Accent.bleu)
                                .frame(width: 14, height: 14)
                                .benchmarkBore(true, size: 5)
                            Text("Testing")
                                .font(.system(.footnote))
                                .foregroundStyle(Ink.tertiary)
                        }
                    }
                }
                .accessibilityHidden(true)
            }
        }
    }

    /// The share card always names the heaviest CURRENT record, never an older peak
    /// from the append-only max history. Ties are stable so two equal pulls do not make
    /// the shared grip depend on dictionary iteration order. Finger grips only: an exercise
    /// somebody named is no pull on an edge, and a biceps curl would outweigh every one.
    private var heaviestCurrentMax: ShareCalendarBestPull? {
        Self.bestPull(in: templates.currentMaxes.values)
    }

    static func bestPull(in maxes: some Sequence<MaxRecord>) -> ShareCalendarBestPull? {
        maxes
            .map(ShareCalendarBestPull.init)
            .filter { !$0.grip.position.isExercise }
            .sorted {
                if $0.kg != $1.kg { return $0.kg > $1.kg }
                if $0.recordedAt != $1.recordedAt { return $0.recordedAt > $1.recordedAt }
                return $0.sortKey < $1.sortKey
            }
            .first
    }

    private func monthDays(_ window: Int) -> [DayStamp] {
        (0..<35).map { clock.today - (34 - $0) - window * 35 }
    }

    /// Home says what it is; the past says WHEN it was — the window's identity once
    /// "last 5 weeks" stops being true of it.
    private func windowTitle(_ window: Int, days: [DayStamp]) -> String {
        guard window > 0, let first = days.first, let last = days.last else {
            return String(localized: "Last 5 weeks")
        }
        let from = first.date().formatted(.dateTime.day().month(.abbreviated))
        let to = last.date().formatted(.dateTime.day().month(.abbreviated))
        return String(localized: "\(from) – \(to)")
    }

    /// Counted against the days that were actually TRACKED, so a first week with the app
    /// doesn't read as 6 of 35.
    private func monthSummary(_ window: Int, days: [DayStamp], _ ledger: DayLedger) -> String {
        let tracked = days.filter { $0 >= ledger.trackingSince }
        let trained = tracked.filter { ledger.fraction(on: $0) > 0 }.count
        guard tracked.count < days.count else {
            return window == 0 ? String(localized: "\(trained) of the last 35 days trained")
                               : String(localized: "\(trained) of 35 days trained")
        }
        return String(localized: "\(trained) of \(tracked.count) days trained since you started")
    }

    /// Folds the climb/benchmark counts in, so the distinction the grid's shape-coding
    /// carries has a spoken equivalent — the legend is `.accessibilityHidden(true)`.
    private func monthSpokenSummary(_ days: [DayStamp], _ ledger: DayLedger) -> String {
        let tracked = days.filter { $0 >= ledger.trackingSince }
        let trained = tracked.filter { ledger.fraction(on: $0) > 0 }.count
        let full = tracked.filter { ledger.fraction(on: $0) >= 1 }.count
        let climbed = tracked.filter { ledger.climbed(on: $0) }.count
        let benchmarked = tracked.filter { ledger.benchmarked(on: $0) }.count
        var summary = String(localized: "Trained on \(trained) of \(tracked.count) tracked days, \(full) of them fully.")
        if climbed > 0 {
            summary += String(localized: " \(climbed) \(climbed == 1 ? String(localized: "day") : String(localized: "days")) at the climbing gym.")
        }
        if benchmarked > 0 {
            summary += String(localized: " \(benchmarked) \(benchmarked == 1 ? String(localized: "day") : String(localized: "days")) testing maxes.")
        }
        return summary
    }

    // MARK: - Derived

    /// See `WorkoutLog.displayName(in:)`.
    private func displayName(of log: WorkoutLog) -> String {
        log.displayName(in: templates.routineNames)
    }
}

// MARK: - Rows and lists shared by both layouts

private extension View {
    /// The house `List` treatment, shared so both layouts cannot drift. `AppBackground`
    /// is NOT here: one column puts it on this list, the wide layout behind both panes.
    func historyList() -> some View {
        self
            .listStyle(.plain)
            // The list draws its own cards on the slate field; the system's grouped fill
            // would sit between them and the background they are meant to float on.
            .scrollContentBackground(.hidden)
            .scrollEdgeEffectStyle(.soft, for: .bottom)
    }

    /// A summary block as a `List` row. NO horizontal inset, unlike `houseListRow`: the
    /// blocks pad themselves so they can sit in a plain column too, and a deck has to
    /// reach the container's edge for its neighbour to peek at it.
    func summaryListRow(top: CGFloat, bottom: CGFloat) -> some View {
        self
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)
            .listRowInsets(EdgeInsets(top: top, leading: 0, bottom: bottom, trailing: 0))
    }
}

// MARK: - Day cell

/// Shape-encoded, not colour-only: the fill RISES with how much of the day you did,
/// and today carries a ring — survives Reduce Transparency and colourblindness.
private struct DayCell: View {
    let fraction: Double
    let isToday: Bool
    /// false = before the first session on record. Drawn as a hairline rather than an
    /// empty box, so a day you never had the app cannot be mistaken for one you skipped.
    var isTracked: Bool = true
    /// A day at the climbing gym — full, and notched. See `ClimbNotch`.
    var climbed: Bool = false
    /// A max-testing day — full, BLEU, and bored (Nuri, 2026-08-10). Bleu because the
    /// gauge measured your ceiling that day, the bore because colour alone must never
    /// carry a calendar state. A climb on the same day wins the cell, matching the
    /// day-story precedence everywhere else.
    var benchmarked: Bool = false

    private var showsBenchmark: Bool { benchmarked && !climbed }

    var body: some View {
        ZStack {
            if isTracked {
                RoundedRectangle(cornerRadius: 5, style: .continuous)
                    .fill(Ink.tertiary.opacity(0.14))
            } else {
                Capsule()
                    .fill(Ink.tertiary.opacity(0.22))
                    .frame(height: 2)
            }
            if fraction > 0 {
                GeometryReader { geo in
                    RoundedRectangle(cornerRadius: 5, style: .continuous)
                        .fill(showsBenchmark ? Accent.bleu : Accent.graphite)
                        .frame(height: geo.size.height * fraction)
                        .frame(maxHeight: .infinity, alignment: .bottom)
                }
                .climbNotch(climbed)
                .benchmarkBore(showsBenchmark, size: 8)
            }
            if isToday {
                // Ink on a benchmark day: a bleu ring on the bleu fill is invisible,
                // and today must stay findable on the day you tested.
                RoundedRectangle(cornerRadius: 5, style: .continuous)
                    .strokeBorder(showsBenchmark ? Ink.primary : Accent.bleu, lineWidth: 2)
            }
        }
        .frame(height: 28)
        // The grid carries one spoken summary; 35 individually-labelled cells would be a
        // minute of VoiceOver to learn nothing.
        .accessibilityHidden(true)
    }
}


// MARK: - Session row

/// One past session, drawn as a MUSIC-APP ROW: artwork, two lines of text, a trailing
/// accessory (Nuri, 2026-08-08).
///
/// Artwork identifies the item before you read, the title says what it was, the
/// subtitle the detail, the date sits where Music puts its accessories. A material
/// card per row made ten sessions read as ten documents and fitted four on a screen.
private struct SessionRow: View {
    @Environment(\.weightUnit) private var weightUnit
    let log: WorkoutLog
    /// Resolved by `WorkoutLog.displayName(in:)`. Passed IN so the row stays a dumb leaf
    /// with nothing to observe.
    let name: String
    /// The session's first grip, for the artwork tile, from History's rep cache — a row
    /// that re-parsed JSON would make the list slower every week of training.
    var leadingGrip: GripSpec?

    /// The artwork tile: the grip you pulled, or a climber for a gym session.
    ///
    /// CLAMPED, like the `ConsistencyCard` dot: uncapped it grows with every row, and
    /// beside `trailing`'s fixed width the title (no shrink path) got squeezed hardest at
    /// accessibility sizes.
    @ScaledMetric(relativeTo: .subheadline) private var rawArtwork: CGFloat = 44
    private var artwork: CGFloat { min(rawArtwork, 56) }

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        Group {
            if typeSize < .xLarge {
                inlineRow(oneLineTexts: false)
            } else {
                // From xLarge up, the row keeps Music's shape only while title and subtitle
                // each fit on ONE line beside the date. Otherwise the date moves under the
                // title and the subtitle wraps: on a 13 mini the fixed-width date left
                // "Dail… / 36/…" at accessibility3 and "36/36 pulls · 6:0…" at XXXL
                // (2026-10-31), and an ellipsis inside a number is a wrong number.
                ViewThatFits(in: .horizontal) {
                    inlineRow(oneLineTexts: true)
                    stackedRow
                }
            }
        }
        .padding(.vertical, 4)
        // The row is one thing to VoiceOver; four separate stops to read one session is
        // the classic list-accessibility failure.
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(spoken)
    }

    /// `oneLineTexts`: inside `ViewThatFits` the texts claim their full one-line width, so
    /// a row that would shrink or truncate measures as not fitting.
    private func inlineRow(oneLineTexts: Bool) -> some View {
        HStack(spacing: 12) {
            artworkTile
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.system(.subheadline, weight: .medium))
                    .foregroundStyle(Ink.primary)
                    .lineLimit(1)
                    // Same shrink floor as `subtitle`: otherwise the title's only path as it
                    // grows toward the artwork's ceiling is truncation.
                    .minimumScaleFactor(0.85)
                    .fixedSize(horizontal: oneLineTexts, vertical: false)
                Text(subtitle)
                    .font(.system(.footnote))
                    .monospacedDigit()
                    .foregroundStyle(Ink.secondary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
                    .fixedSize(horizontal: oneLineTexts, vertical: false)
            }
            Spacer(minLength: 8)
            trailing
        }
    }

    /// Big type: the words get the row's whole width after the artwork, and the date (with
    /// the grade beside it) reads as a third line.
    private var stackedRow: some View {
        HStack(spacing: 12) {
            artworkTile
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.system(.subheadline, weight: .medium))
                    .foregroundStyle(Ink.primary)
                    .lineLimit(2)
                Text(subtitle)
                    .font(.system(.footnote))
                    .monospacedDigit()
                    .foregroundStyle(Ink.secondary)
                    .lineLimit(3)
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    dateText
                    gradeBadge
                }
            }
            Spacer(minLength: 0)
        }
    }

    private var artworkTile: some View {
        RoundedRectangle(cornerRadius: 10, style: .continuous)
            .fill(Ink.tertiary.opacity(0.16))
            .frame(width: artwork, height: artwork)
            .overlay {
                if log.kind.isClimb {
                    Image(systemName: "figure.climbing")
                        .font(.system(.body, weight: .medium))
                        .foregroundStyle(Accent.graphite)
                } else if log.kind == .benchmark {
                    // The Maxes tab's own symbol — kilograms on a scale.
                    Image(systemName: "scalemass.fill")
                        .font(.system(.body, weight: .medium))
                        .foregroundStyle(Accent.graphite)
                } else if log.kind == .hangManual {
                    Image(systemName: "dumbbell.fill")
                        .font(.system(.body, weight: .medium))
                        .foregroundStyle(Accent.graphite)
                } else if let leadingGrip {
                    FingerGlyph(fingers: leadingGrip.fingers,
                                position: leadingGrip.position, dot: 5, gap: 2.5)
                } else {
                    // A session whose reps did not decode still gets a tile rather than
                    // a hole — the row's shape must not depend on a blob surviving.
                    Image(systemName: "hand.raised")
                        .font(.system(.footnote, weight: .medium))
                        .foregroundStyle(Ink.tertiary)
                }
            }
            .accessibilityHidden(true)
    }

    private var title: String {
        log.kind.isLoggedByHand ? log.kind.name : name
    }

    /// Music's second line is the artist; ours is what the session cost. Compact, and
    /// unit-labelled only where a bare number would be ambiguous.
    private var subtitle: String {
        if log.kind.isLoggedByHand {
            let parts = handLoggedDetails
            if !parts.isEmpty { return parts.joined(separator: " · ") }
            return log.kind.isClimb ? String(localized: "At the climbing gym") : String(localized: "Away from the gauge")
        }
        guard log.kind != .benchmark else { return String(localized: "Tested your maxes") }
        let effort = String(localized: "\(log.completedReps)/\(log.plannedReps) pulls · \(PlanMath.clockText(Int(saturating: log.totalHeldSeconds.rounded())))")
        guard log.peakKg > 0 else { return effort }
        return effort + " · " + String(localized: "\(weightUnit.number(log.peakKg)) \(weightUnit.symbol)")
    }

    private var handLoggedDetails: [String] {
        var parts: [String] = []
        if let minutes = log.sessionMinutes {
            parts.append(durationText(minutes))
        }
        if let grade = log.grade { parts.append(grade.name) }
        if let strain = log.fingerStrain { parts.append(String(localized: "Fingers \(strain.name.lowercased())")) }
        return parts
    }

    private func durationText(_ minutes: Int) -> String {
        if minutes % 60 == 0 { return String(localized: "\(minutes / 60)h") }
        if minutes > 60 { return String(localized: "\(minutes / 60)h\(minutes % 60)") }
        return String(localized: "\(minutes)m")
    }

    private func spokenDuration(_ minutes: Int) -> String {
        if minutes % 60 == 0 {
            return String(localized: "\(minutes / 60) \(minutes == 60 ? String(localized: "hour") : String(localized: "hours"))")
        }
        if minutes > 60 {
            return String(localized: "\(minutes / 60) hours and \(minutes % 60) minutes")
        }
        return String(localized: "\(minutes) minutes")
    }

    /// The date, with the grade under it when there is one — Music's trailing accessory
    /// slot, carrying the two things you scan a log for.
    private var trailing: some View {
        VStack(alignment: .trailing, spacing: 3) {
            dateText
            gradeBadge
        }
        .fixedSize(horizontal: true, vertical: false)
    }

    private var dateText: some View {
        Text(log.historyDate().formatted(.dateTime.weekday(.abbreviated).day().month(.abbreviated)))
            .font(.system(.footnote))
            .monospacedDigit()
            .foregroundStyle(Ink.tertiary)
    }

    @ViewBuilder private var gradeBadge: some View {
        if let grade = log.grade {
            Text(grade.name)
                .font(.system(.caption2, weight: .semibold))
                .foregroundStyle(Ink.secondary)
                .padding(.horizontal, 7)
                .padding(.vertical, 2)
                .background(Capsule().stroke(Ink.tertiary.opacity(0.35), lineWidth: 1))
        }
    }

    private var spoken: String {
        let when = log.historyDate().formatted(.dateTime.weekday(.wide).day().month(.wide))
        var parts: [String]
        if log.kind.isLoggedByHand {
            parts = [log.kind.name, when]
            if let minutes = log.sessionMinutes {
                parts.append(String(localized: "for \(spokenDuration(minutes))"))
            }
            if let grade = log.grade { parts.append(String(localized: "felt \(grade.name)")) }
            if let strain = log.fingerStrain {
                parts.append(String(localized: "your fingers felt \(strain.name.lowercased())"))
            }
            if parts.count == 2 {
                parts.append(log.kind.isClimb ? String(localized: "at the climbing gym") : String(localized: "away from the gauge"))
            }
        } else if log.kind == .benchmark {
            parts = [log.kind.name, when, String(localized: "tested your maxes")]
        } else {
            parts = [
                name,
                when,
                String(localized: "\(log.completedReps) of \(log.plannedReps) pulls completed"),
                String(localized: "\(Int(saturating: log.totalHeldSeconds.rounded())) seconds under tension"),
            ]
            if log.peakKg > 0 {
                parts.append(String(localized: "peak \(weightUnit.number(log.peakKg)) \(weightUnit.spokenName)"))
            }
        }
        if !log.kind.isLoggedByHand, let grade = log.grade {
            parts.append(String(localized: "felt \(grade.name)"))
        }
        return parts.joined(separator: ", ")
    }
}
