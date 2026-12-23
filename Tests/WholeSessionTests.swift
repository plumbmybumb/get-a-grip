// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftData
import XCTest
@testable import Doigt

/// Somebody trains a whole routine through the app's own session: packets from the gauge, the
/// ten-a-second clock, and a hand that only does what the screen asks. The script keeps its own
/// account of the routine and of every reading, and what the app shows on the way and saves at
/// the end is held against that, never against the engine.
@MainActor
final class WholeSessionTests: XCTestCase {

    // MARK: - The person

    /// One pull the routine asks for, worked out here from the routine's own words.
    struct Asked: Equatable {
        var set: Int
        var number: Int
        var of: Int
        var side: Side
        var grip: GripSpec
        var hold: Int
    }

    struct Beat {
        var time: Double
        var snapshot: RunnerSnapshot
        var pushes: Int
        var wall: Date
        /// Real seconds the run itself has taken: a countdown's deadline is worked out on the
        /// real clock, and the script's stands still between beats.
        var ran: Double
        var fraction: Double?
        var left: Double
        var right: Double
    }

    struct Reading {
        var time: Double
        var micros: UInt64
        var kg: Double
    }

    @MainActor
    final class Climber {
        let plan: SessionPlan
        let session: RunnerSession
        let client: RecordingProgressorClient
        let device: DeviceStore
        let activity = RunnerActivityRecorder()
        let cues = RunnerCueRecorder()
        let template: SessionTemplate
        /// Script time, 100 ms a beat.
        private(set) var time = 0.0
        private(set) var beats: [Beat] = []
        private(set) var cueTimes: [(time: Double, cue: RunnerCue)] = []
        private(set) var readings: [Reading] = []
        private var micros: UInt64 = 4_294_000_000   // The gauge's counter wraps in the first minute.
        private var pushes = 0
        private var lastPush: Task<Void, Never>?
        var load: (RunnerSnapshot) -> Double = { _ in 20 }
        /// Beats between LET GO and the hand leaving the edge.
        var letGoBeats = 0
        private var letGoWait = 0
        /// Whether this beat brings a packet: a broadcast scale has holes.
        var hears: (Int) -> Bool = { _ in true }
        private var beatCount = 0
        private let born = ProcessInfo.processInfo.systemUptime
        let kind: GaugeKind

        init(_ plan: SessionPlan, kind: GaugeKind = .progressor, timerOnly: Bool = false,
             maxes: MaxTable = MaxTable(), criticalForces: CriticalForceTable = CriticalForceTable()) {
            var draft = RoutineDraft.blank(named: "Whole session")
            draft.plan = plan
            draft.plan.name = "Whole session"
            template = SessionTemplate(draft: draft, sortIndex: 0)
            self.plan = plan
            self.kind = kind
            client = RecordingProgressorClient(kind: kind)
            device = DeviceStore(client: client)
            client.setState(.connected)
            session = RunnerSession(template: template, device: device, maxes: maxes, criticalForces: criticalForces,
                                    timerOnly: timerOnly, liveActivity: activity, cues: cues, draftStore: nil,
                                    activityStartDelay: nil, finishCueTail: nil)
            session.begin()
            note()
        }

        private var hand: Double {
            switch session.snapshot.phase {
            case .armed, .working:
                letGoWait = letGoBeats
                return load(session.snapshot)
            case .releasing:
                letGoWait -= 1
                return letGoWait >= 0 ? load(session.snapshot) : 0.1
            default:
                return 0.1
            }
        }

        /// A tenth of a second: what the gauge sends, then the clock.
        func beat(_ kg: Double? = nil) {
            time += 0.1
            beatCount += 1
            let kg = kg ?? hand
            micros += 100_000
            if !session.timerOnly, client.state.isConnected, hears(beatCount) { packet(kg) }
            // A hair over a tenth: added to the machine's uptime a hundred times, exact tenths can
            // come out just short of 10 s, and every hold then takes one beat more.
            if !session.isFinished { session.debugAdvanceClock(by: 0.100_002) }
            note()
        }

        private func packet(_ kg: Double) {
            client.onPacketBoundary?(.began(receivedAt: ProcessInfo.processInfo.systemUptime))
            // The Progressor sends eight readings at its own 80 Hz; a scale without a clock one.
            let count = kind == .progressor ? 8 : 1
            for index in 0..<count {
                let at = micros - 100_000 + UInt64(index + 1) * (count == 8 ? 12_500 : 100_000)
                let reading = kg > 1 ? kg + 0.4 * sin(Double(at) / 90_000) : kg
                readings.append(Reading(time: time, micros: at, kg: reading))
                client.emit(.sample(ForceSample(kg: reading, deviceMicros: UInt32(truncatingIfNeeded: at),
                                                isBatchStart: index == 0)))
            }
            client.onPacketBoundary?(.ended)
        }

        func note() {
            if session.lastActivityPush != lastPush {
                lastPush = session.lastActivityPush
                pushes += 1
            }
            while cueTimes.count < cues.played.count { cueTimes.append((time, cues.played[cueTimes.count])) }
            beats.append(Beat(time: time, snapshot: session.snapshot, pushes: pushes, wall: .now,
                              ran: ProcessInfo.processInfo.systemUptime - born,
                              fraction: session.phaseRemainingFraction,
                              left: session.leftRecovery, right: session.rightRecovery))
        }

        /// Real seconds spent running the script. What is saved is timed on the real clock too.
        var ran: Double { beats.last?.ran ?? 0 }

        // The same calls the runner screen makes.

        func dropLink() {
            client.setState(.disconnected(reason: nil))
            session.connectionChanged(isConnected: false)
            note()
        }

        /// Back on a fresh device clock, as the Progressor comes back.
        func restoreLink() {
            micros = 40_000
            client.setState(.connected)
            session.connectionChanged(isConnected: true)
            note()
        }

        /// Zero, as the button does it. A Progressor that takes it starts its clock again.
        func zero() {
            let sent = client.commands.count
            session.tare()
            if client.commands.count > sent { micros = 40_000 }
            note()
        }

        func act(_ event: RunnerEvent) {
            if event == .skipRep || event == .skipSet { skippedAt.insert(beats.count) }
            if event == .skipSet { skippedSetAt = beats.count }
            session.send(event)
            note()
        }

        func leaveTheApp() {
            session.send(.streamRestarted)
            if BackgroundPausePolicy.pausesOnLeavingForeground(
                isBackground: true, isConnected: client.state.isConnected,
                sustainsBackgroundStreaming: kind.capabilities.sustainsBackgroundStreaming) { session.send(.pause) }
            note()
        }

        func comeBack() {
            device.dropStaleTrace()
            session.startIfReady(cause: .foreground)
            micros = 70_000
            if session.snapshot.phase.isPaused { session.send(.resume) }
            note()
        }

        /// Beats that follow a skip: the one thing besides a pull that may empty a hand.
        private(set) var skippedAt: Set<Int> = []
        private(set) var skippedSetAt = Int.max

        func run(limit: Double = 7200, until done: (RunnerSnapshot) -> Bool = { _ in false }) {
            let stop = time + limit
            while !session.isFinished, time < stop, !done(session.snapshot) { beat() }
        }

        /// Everything pushed to the lock screen, in order. The card's first state is the start's.
        func card() async -> [SessionActivity.ContentState] {
            for _ in 0..<4 { await session.lastActivityPush?.value; await Task.yield() }
            return activity.states
        }
    }

    /// The routine read aloud, the way the builder describes it.
    static func asked(_ plan: SessionPlan) -> [Asked] {
        let first = plan.startingHand, second: Side = first == .left ? .right : .left
        return plan.sets.filter { $0.repsPerSide > 0 }.enumerated().flatMap { index, set in
            let hold = set.holdSeconds ?? plan.holdSeconds
            func pull(_ number: Int, _ side: Side) -> Asked {
                Asked(set: index + 1, number: number, of: set.repsPerSide, side: side, grip: set.grip, hold: hold)
            }
            let numbers = Array(1...set.repsPerSide)
            return switch plan.handMode {
            case .bothHands: numbers.map { pull($0, .both) }
            case .alternateEachRep, .alternateRounds: numbers.flatMap { [pull($0, first), pull($0, second)] }
            case .alternateEachSet: numbers.map { pull($0, first) } + numbers.map { pull($0, second) }
            }
        }
    }

    /// What the hand did, one entry per time it took the edge: the first tenth of a second
    /// starts the hold, then the hold runs for its seconds. Read off the readings alone.
    static func done(_ readings: [Reading], holds: [Int], over threshold: Double,
                     firstReadingStarts: Bool = false, cap: UInt64 = .max)
        -> [(held: Double, peak: Double, average: Double)] {
        var out: [(Double, Double, Double)] = []
        var index = 0
        while index < readings.count, out.count < holds.count {
            guard readings[index].kg >= threshold else { index += 1; continue }
            let on = readings[index].micros
            if !firstReadingStarts {
                while index < readings.count, readings[index].micros - on < 100_000 { index += 1 }
            }
            guard index < readings.count else { break }
            var peak = readings[index].kg, held: UInt64 = 0, weighted = 0.0
            let target = UInt64(holds[out.count]) * 1_000_000
            index += 1
            while index < readings.count, held < target, readings[index].kg >= threshold {
                let gap = min(cap, readings[index].micros - readings[index - 1].micros)
                held += gap
                weighted += Double(gap) * readings[index].kg
                peak = max(peak, readings[index].kg)
                index += 1
            }
            out.append((Double(held) / 1e6, peak, held > 0 ? weighted / Double(held) : 0))
            while index < readings.count, readings[index].kg >= threshold { index += 1 }
        }
        return out
    }

    // MARK: - The checks every session gets

    /// The phone, and the lock screen card at the same moment, for every beat.
    private func checkEveryBeat(_ climber: Climber, file: StaticString = #filePath, line: UInt = #line) async {
        let asked = Self.asked(climber.plan)
        let cards = await climber.card()
        var pushedAt: [Int: Beat] = [:]
        var last: (id: Int?, fraction: Double)?
        for (number, beat) in climber.beats.enumerated() {
            let shown = beat.snapshot
            if pushedAt[beat.pushes] == nil { pushedAt[beat.pushes] = beat }
            guard !shown.isFinished else { continue }
            // Read only by a check that fails: building it for every beat costs more than the run.
            func at() -> String { "\(climber.plan.handMode) at \(String(format: "%.1f", beat.time)) s, \(shown.phase)" }
            // Which pull the screen is about: the one behind you only until you let go.
            var index = shown.completedRepCount
            if case .releasing = shown.phase { index -= 1 }
            if case .paused(.releasing) = shown.phase { index -= 1 }
            let want = asked[index]
            XCTAssertEqual(shown.setNumber, want.set, at(), file: file, line: line)
            XCTAssertEqual(shown.setCount, asked.last?.set, at(), file: file, line: line)
            XCTAssertEqual(shown.repInSet, RepInSet(number: want.number, count: want.of), at(), file: file, line: line)
            XCTAssertEqual(shown.side, want.side, at(), file: file, line: line)
            XCTAssertEqual(shown.grip, want.grip, at(), file: file, line: line)

            guard beat.pushes < cards.count else {
                XCTFail("\(at()): \(beat.pushes) pushes, \(cards.count) cards", file: file, line: line)
                continue
            }
            let card = cards[beat.pushes], pushed = pushedAt[beat.pushes]!
            XCTAssertEqual(card.repPosition, shown.repInSet?.number, at(), file: file, line: line)
            XCTAssertEqual(card.repTotal, shown.repInSet?.count, at(), file: file, line: line)
            XCTAssertEqual(card.setNumber, shown.setNumber, at(), file: file, line: line)
            XCTAssertEqual(card.side, shown.side, at(), file: file, line: line)
            XCTAssertEqual(card.grip, shown.grip, at(), file: file, line: line)
            XCTAssertEqual(card.targetLoKg, shown.targetBand?.lowerBound, at(), file: file, line: line)
            // The card's own clock, run on from the push to now, against the phone's numeral.
            if let endsAt = card.endsAt {
                let left = endsAt.timeIntervalSince(pushed.wall) + (card.phase == .pulling ? 0 : pushed.ran)
                    - (beat.time - pushed.time)
                XCTAssertGreaterThan(left, Double(shown.secondsShown) - 1.3, at(), file: file, line: line)
                XCTAssertLessThan(left, Double(shown.secondsShown) + 0.3, at(), file: file, line: line)
            } else if let pending = card.pendingSeconds {
                XCTAssertEqual(pending, shown.secondsShown, at(), file: file, line: line)
            } else {
                XCTAssertFalse(shown.phase.isCountingDown, at(), file: file, line: line)
            }
            // A countdown's bar only drains.
            if shown.phase.isCountingDown, let fraction = beat.fraction {
                if let last, last.id == shown.countdownID {
                    XCTAssertLessThanOrEqual(fraction, last.fraction + 1e-9, at(), file: file, line: line)
                }
                last = (shown.countdownID, fraction)
            }
            checkHands(beat, after: number > 0 ? climber.beats[number - 1] : nil,
                       skipped: climber.skippedAt.contains(number), owed: number < climber.skippedSetAt,
                       climber.plan, at, file: file, line: line)
        }
    }

    private func checkHands(_ beat: Beat, after last: Beat?, skipped: Bool, owed: Bool, _ plan: SessionPlan, _ at: () -> String,
                            file: StaticString, line: UInt) {
        guard plan.handMode == .alternateRounds else {
            XCTAssertEqual(beat.left, 1, at(), file: file, line: line)
            XCTAssertEqual(beat.right, 1, at(), file: file, line: line)
            return
        }
        if case .releasing = beat.snapshot.phase {
            XCTAssertEqual(beat.snapshot.secondsShown, 0, at(), file: file, line: line)
        }
        for (side, fill) in [(Side.left, beat.left), (.right, beat.right)] {
            switch beat.snapshot.phase {
            case .working:
                if beat.snapshot.side == side { XCTAssertEqual(fill, 1, at(), file: file, line: line) }
            case .releasing:
                if beat.snapshot.handOnEdge == side { XCTAssertEqual(fill, 1, at(), file: file, line: line) }
            case .armed:
                // Rested, or within half a second of it. Skip set owes no rest.
                if beat.snapshot.side == side, owed {
                    XCTAssertGreaterThan(fill, 1 - 0.55 / Double(max(1, plan.restSeconds)), at(), file: file, line: line)
                }
            default: break
            }
            XCTAssertTrue((0...1).contains(fill), at(), file: file, line: line)
            guard let last, !skipped else { continue }
            let before = side == .left ? last.left : last.right
            // It empties when its own pull ends, and at no other time.
            let wasOn: Bool = switch last.snapshot.phase {
            case .working, .paused(.working): last.snapshot.side == side
            case .releasing, .paused(.releasing): last.snapshot.handOnEdge == side
            default: false
            }
            if !wasOn { XCTAssertGreaterThanOrEqual(fill, before - 1e-9, "\(side) \(at())", file: file, line: line) }
            guard beat.snapshot.phase == last.snapshot.phase else { continue }
            if beat.snapshot.phase.isPaused { XCTAssertEqual(fill, before, "\(side) \(at())", file: file, line: line) }
            // Waiting for the load stops the hold's clock, never the rest of the hand that is off.
            if beat.snapshot.holdClockIsStopped, last.snapshot.holdClockIsStopped {
                if beat.snapshot.side == side {
                    XCTAssertEqual(fill, before, "\(side) \(at())", file: file, line: line)
                } else if (0.001...0.99).contains(before) {
                    XCTAssertGreaterThan(fill, before, "\(side) \(at())", file: file, line: line)
                }
            }
        }
    }

    /// The finish screen's four numbers, the left and right card, History's detail and both CSV
    /// files, against what the script did.
    private func checkWhatIsKept(_ climber: Climber, ends: [Int: RepOutcome] = [:], recorded: Int? = nil,
                                 over threshold: Double? = nil, seconds: Double? = nil,
                                 file: StaticString = #filePath, line: UInt = #line) throws {
        let asked = Self.asked(climber.plan)
        let reps = climber.session.runner.results
        let measured = !climber.session.timerOnly
        XCTAssertEqual(reps.count, recorded ?? asked.count, file: file, line: line)
        let pulled = asked.indices.filter { $0 < reps.count && ends[$0] == nil }
        let truth = measured
            ? Self.done(climber.readings, holds: pulled.map { asked[$0].hold },
                        over: threshold ?? climber.plan.thresholdKg,
                        firstReadingStarts: climber.kind.capabilities.isBroadcast,
                        cap: climber.kind.capabilities.hasDeviceClock ? .max : 1_000_000)
            : pulled.map { (Double(asked[$0].hold), 0, 0) }
        XCTAssertEqual(truth.count, pulled.count, file: file, line: line)
        for (index, rep) in reps.enumerated() {
            let want = asked[index], at = "\(climber.plan.handMode) pull \(index + 1)"
            XCTAssertEqual(rep.setIndex, want.set - 1, at, file: file, line: line)
            XCTAssertEqual(rep.side, want.side, at, file: file, line: line)
            XCTAssertEqual(rep.grip, want.grip, at, file: file, line: line)
            XCTAssertEqual(rep.targetSeconds, want.hold, at, file: file, line: line)
            XCTAssertEqual(rep.outcome, ends[index] ?? .completed, at, file: file, line: line)
            guard let found = pulled.firstIndex(of: index), found < truth.count else { continue }
            XCTAssertEqual(rep.heldSeconds, truth[found].held, accuracy: measured ? 0.0126 : 0.11, at, file: file, line: line)
            XCTAssertEqual(rep.peakKg, truth[found].peak, accuracy: 0.0001, at, file: file, line: line)
            XCTAssertEqual(rep.avgKg, truth[found].average, accuracy: 0.02, at, file: file, line: line)
        }

        if let seconds { XCTAssertEqual(climber.time, seconds, accuracy: 0.6, file: file, line: line) }
        try checkSaved(climber, file: file, line: line)
    }

    /// Saved the way the finish screen saves it, then read back everywhere it is shown.
    private func checkSaved(_ climber: Climber, file: StaticString = #filePath, line: UInt = #line) throws {
        let asked = Self.asked(climber.plan)
        let reps = climber.session.runner.results
        let measured = !climber.session.timerOnly
        let world = try World()
        let session = climber.session
        let log = try world.save(climber)
        XCTAssertEqual(log.finishedAt.timeIntervalSince(log.startedAt), climber.time, accuracy: 0.6 + climber.ran, file: file, line: line)

        let held = reps.reduce(0) { $0 + $1.heldSeconds }
        let peak = reps.map(\.peakKg).max() ?? 0
        let detail = SessionDetailContent(log: log, name: log.templateName, reps: log.reps, records: [])
        XCTAssertEqual(detail.reps, reps, "What was pulled is what is read back", file: file, line: line)
        XCTAssertEqual(detail.completedReps, reps.filter { $0.outcome == .completed }.count, file: file, line: line)
        XCTAssertEqual(detail.plannedReps, asked.count, file: file, line: line)
        XCTAssertEqual(PlanMath.totalReps(session.plan), asked.count, "The finish screen's", file: file, line: line)
        XCTAssertEqual(detail.heldSeconds, Int(held.rounded()), file: file, line: line)
        XCTAssertEqual(detail.peakKg, peak, file: file, line: line)
        XCTAssertEqual(detail.measured, measured && peak > 0, file: file, line: line)
        XCTAssertEqual(detail.setSizes.reduce(0, +), asked.count, file: file, line: line)

        let bothHands = Set(reps.filter { $0.heldSeconds > 0 }.map(\.side)).isSuperset(of: [.left, .right])
        XCTAssertEqual(detail.hands != nil, bothHands, file: file, line: line)
        if let hands = detail.hands {
            XCTAssertEqual(hands, TrainingLoad.handTotals(of: reps), file: file, line: line)
            XCTAssertEqual(hands.left.pulls + hands.right.pulls, detail.completedReps, file: file, line: line)
            XCTAssertEqual(hands.left.seconds + hands.right.seconds, held, accuracy: 1e-6, file: file, line: line)
            XCTAssertEqual(max(hands.left.peakKg ?? 0, hands.right.peakKg ?? 0), peak, file: file, line: line)
            XCTAssertEqual(hands.left.avgKg == nil, !detail.measured, file: file, line: line)
        }

        for table in [AnalysisExport.CSVDetail.summary, .pulls] {
            let rows = try world.csv(log, table)
            let workout = try XCTUnwrap(rows.first { $0["record"] == "workout" }, file: file, line: line)
            XCTAssertEqual(workout["completed"], "\(detail.completedReps)", file: file, line: line)
            XCTAssertEqual(workout["planned"], "\(asked.count)", file: file, line: line)
            XCTAssertEqual(Double(workout["held_s"] ?? "") ?? -1, held, accuracy: 0.051, file: file, line: line)
            XCTAssertEqual(workout["peak_kg"], detail.measured ? String(format: "%.1f", peak) : "", file: file, line: line)
            let parts = rows.filter { $0["record"] == (table == .pulls ? "pull" : "set") }
            XCTAssertEqual(parts.reduce(0) { $0 + (Double($1["held_s"] ?? "") ?? 0) }, held,
                           accuracy: 0.051 * Double(max(1, parts.count)), file: file, line: line)
            for side in [Side.left, .right] {
                guard let hand = side == .left ? detail.hands?.left : detail.hands?.right else { continue }
                let own = parts.filter { $0["hand"] == side.rawValue }
                XCTAssertEqual(own.reduce(0) { $0 + (Double($1["held_s"] ?? "") ?? 0) }, hand.seconds,
                               accuracy: 0.051 * Double(own.count), "\(table) \(side)", file: file, line: line)
                let completed = table == .pulls ? own.filter { $0["outcome"] == "completed" }.count
                    : own.reduce(0) { $0 + (Int($1["completed"] ?? "") ?? 0) }
                XCTAssertEqual(completed, hand.pulls, "\(table) \(side)", file: file, line: line)
            }
        }
    }

    @MainActor
    struct World {
        let container: ModelContainer
        let store: TemplateStore

        init() throws {
            container = try ModelContainer(for: TestFixtures.schema, configurations: [
                ModelConfiguration(schema: TestFixtures.schema, isStoredInMemoryOnly: true, cloudKitDatabase: .none)])
            store = TemplateStore(context: container.mainContext, clock: DayClock(), settings: SettingsStore())
        }

        /// The way the finish screen saves it.
        func save(_ climber: Climber) throws -> WorkoutLog {
            let session = climber.session
            return try XCTUnwrap(store.recordSession(
                plan: session.plan, template: climber.template, reps: session.runner.results,
                startedAt: session.startedAt, finishedAt: try XCTUnwrap(session.finishedAt), rpe: nil))
        }

        func csv(_ log: WorkoutLog, _ detail: AnalysisExport.CSVDetail) throws -> [[String: String]] {
            let input = try AnalysisExportAssembler.snapshot(from: .init(
                container: container, workoutID: log.id, routineNames: [:], today: DayStamp.today())).input()
            let lines = AnalysisExport.csv(input, scope: .workout, detail: detail).text
                .components(separatedBy: "\r\n").filter { !$0.isEmpty }
            let headers = lines[0].components(separatedBy: ",")
            return lines.dropFirst(2).map { line in
                Dictionary(uniqueKeysWithValues: zip(headers, line.components(separatedBy: ",")))
            }
        }
    }

    // MARK: - Every kind of session, start to finish

    private func routine(_ mode: HandMode, perSide: Int = 3, hold: Int = 3, rest: Int = 8, pause: Int = 12,
                         leadIn: Int = 0, first: Side = .left) -> SessionPlan {
        var plan = SessionPlan(name: "Whole session")
        plan.handMode = mode
        plan.startingHand = first
        plan.holdSeconds = hold
        plan.restSeconds = rest
        plan.setBreakSeconds = pause
        plan.leadInSeconds = leadIn
        plan.sets = [SetPlan(grip: GripSpec(), repsPerSide: perSide),
                     SetPlan(grip: GripSpec(edgeMM: 15, fingers: .frontTwo), repsPerSide: perSide - 1),
                     SetPlan(grip: GripSpec(fingers: .frontTwo, position: .pinch), repsPerSide: 1, holdSeconds: 2)]
        return plan
    }

    func testEveryKindOfRoutineIsShownAndKeptAsItWasPulled() async throws {
        for mode in HandMode.allCases {
            for leadIn in [0, 5] {
                for first in [Side.left, .right] {
                    let climber = Climber(routine(mode, leadIn: leadIn, first: first))
                    climber.load = { $0.side == .right ? 18 : 21 }
                    climber.letGoBeats = 4
                    climber.run()
                    await checkEveryBeat(climber)
                    try checkWhatIsKept(climber)
                }
            }
        }
    }

    func testWithoutAGaugeTheClockAloneIsShownAndKept() async throws {
        for mode in HandMode.allCases {
            for leadIn in [0, 5] {
                let plan = routine(mode, leadIn: leadIn)
                let climber = Climber(plan, timerOnly: true)
                climber.run()
                await checkEveryBeat(climber)
                try checkWhatIsKept(climber, seconds: Double(PlanMath.totalSeconds(plan, timerOnly: true)))
            }
        }
    }

    // MARK: - The numbers the routine promises

    private func morning(sets: Int = 2) -> SessionPlan {
        var plan = SessionPlan(name: "Whole session")
        plan.handMode = .alternateRounds
        plan.holdSeconds = 10
        plan.restSeconds = 20
        plan.setBreakSeconds = 60
        plan.leadInSeconds = 5
        plan.sets = Array(repeating: SetPlan(grip: GripSpec(), repsPerSide: 6), count: sets)
        return plan
    }

    /// When each pull ran, from the beats alone.
    private func pullTimes(_ climber: Climber) -> [(set: Int, side: Side, start: Double, end: Double)] {
        var out: [(Int, Side, Double, Double)] = []
        var on: (Int, Side, Double, Int)?
        for beat in climber.beats {
            if case .working(let slot) = beat.snapshot.phase {
                if on?.3 != slot {
                    if let on { out.append((on.0, on.1, on.2, beat.time)) }
                    on = (beat.snapshot.setNumber ?? 0, beat.snapshot.side ?? .both, beat.time, slot)
                }
            } else if let run = on {
                out.append((run.0, run.1, run.2, beat.time))
                on = nil
            }
        }
        return out.map { (set: $0.0, side: $0.1, start: $0.2, end: $0.3) }
    }

    /// 20 s of rest for each hand and 170 s a set, the other hand's pull being half of the rest.
    /// Without a gauge the hands get 5 s to swap, which leaves 5 s to wait: the same 20.
    func testTenOnTwentyOffSixPerSideTakesWhatItSays() async throws {
        for timerOnly in [true, false] {
            let between = timerOnly ? 5 : 0, wait = timerOnly ? 5 : 10, setLength = timerOnly ? 175 : 170
            let climber = Climber(morning(), timerOnly: timerOnly)
            climber.run()
            await checkEveryBeat(climber)
            try checkWhatIsKept(climber)
            let pulls = pullTimes(climber)
            XCTAssertEqual(pulls.count, 24)
            // A hand on a gauge takes a beat to be believed, and lets go on the next one.
            let slack = timerOnly ? 0.11 : 0.35
            for set in 1...2 {
                let own = pulls.filter { $0.set == set }
                XCTAssertEqual(own.last!.end - own[0].start, Double(setLength), accuracy: timerOnly ? 0.5 : 4)
                for side in [Side.left, .right] {
                    let hand = own.filter { $0.side == side }
                    XCTAssertEqual(hand.count, 6)
                    for (one, next) in zip(hand, hand.dropFirst()) {
                        XCTAssertEqual(next.start - one.end, 20, accuracy: slack * 3)
                    }
                }
            }
            // The break: 60 s from the last hand off to the first one on.
            XCTAssertEqual(pulls[12].start - pulls[11].end, 60, accuracy: slack)
            // Rep 1/6 to 6/6, twice each.
            var seen: [String] = []
            for beat in climber.beats {
                guard case .working = beat.snapshot.phase, let rep = beat.snapshot.repInSet else { continue }
                let text = "\(beat.snapshot.setNumber!) \(rep.number)/\(rep.count) \(beat.snapshot.side!.rawValue)"
                if seen.last != text { seen.append(text) }
            }
            XCTAssertEqual(seen, (1...2).flatMap { set in
                (1...6).flatMap { ["\(set) \($0)/6 left", "\(set) \($0)/6 right"] } })
            XCTAssertEqual(PlanMath.totalSeconds(climber.plan, timerOnly: timerOnly), 5 + setLength + 60 + setLength)
            if timerOnly { XCTAssertEqual(climber.time, 415, accuracy: 0.6) }

            // The file's own clock: what was asked between two pulls, and what went by.
            let world = try World()
            let rows = try world.csv(world.save(climber), .pulls).filter { $0["record"] == "pull" }
            // In steps: as one expression this is more than Xcode 26.6 will type-check.
            let withinSet: [Int] = (0..<11).map { $0 % 2 == 0 ? between : wait }
            let plannedRests: [Int] = withinSet + [60] + withinSet + [0]
            XCTAssertEqual(rows.map { $0["planned_rest_s"] }, plannedRests.map { String($0) })
            XCTAssertEqual(rows.map { $0["planned_lead_in_s"] }, (0..<24).map { $0 % 12 == 0 ? "5" : "0" })
            for (index, row) in rows.enumerated() {
                XCTAssertEqual(Double(row["started_elapsed_s"] ?? "") ?? -1, pulls[index].start, accuracy: 1 + climber.ran, "\(index)")
                XCTAssertEqual(Double(row["ended_elapsed_s"] ?? "") ?? -1, pulls[index].end, accuracy: 1 + climber.ran, "\(index)")
                guard index > 0 else { continue }
                XCTAssertEqual(Double(row["gap_before_s"] ?? "") ?? -1, index == 12 ? 60 : Double(index % 2 == 1 ? between : wait),
                               accuracy: slack * 2 + 0.1 + climber.ran, "before pull \(index + 1)")
            }

            // One countdown over the whole break: 60 to 0, and a bar that never jumps.
            let pause = climber.beats.filter { $0.time > pulls[11].end - 0.01 && $0.time < pulls[12].start - 0.15 }
            for (one, next) in zip(pause, pause.dropFirst()) {
                let a = one.snapshot.secondsShown
                if one.snapshot.phase.isCountingDown, next.snapshot.phase.isCountingDown {
                    XCTAssertTrue((0...1).contains(a - next.snapshot.secondsShown), "\(one.time): \(a) then \(next.snapshot.secondsShown)")
                    XCTAssertEqual((one.fraction ?? 0) - (next.fraction ?? 0), 0.1 / 60, accuracy: 0.0005, "\(one.time)")
                    XCTAssertEqual(one.snapshot.countdownID, next.snapshot.countdownID)
                }
            }
            XCTAssertEqual(pause.first(where: \.snapshot.phase.isCountingDown)?.snapshot.secondsShown, 60)
            // Three beeps, once, at 3, 2 and 1.
            let beeps = climber.cueTimes.filter { $0.time > pulls[11].end - 0.01 && $0.time < pulls[12].start }
                .compactMap { entry -> Int? in
                    switch entry.cue {
                    case .restTick(let left), .leadInTick(let left): (1...3).contains(left) ? left : nil
                    default: nil
                    }
                }
            XCTAssertEqual(beeps, [3, 2, 1])
            // And before an ordinary pull they are still there, where something counts down to it.
            for pull in timerOnly ? [1, 2, 3] : [2, 4] {
                let between = climber.cueTimes.filter { $0.time > pulls[pull - 1].end - 0.01 && $0.time < pulls[pull].start }
                    .compactMap { entry -> Int? in
                        if case .restTick(let left) = entry.cue, (1...3).contains(left) { left } else { nil }
                    }
                XCTAssertEqual(between, [3, 2, 1], "before pull \(pull + 1)")
            }
        }
    }

    /// Any routine at all, on whole seconds: what its card, the builder's title, the overview and
    /// a phone it is shared with say it takes is when it ends, but for the seconds a session
    /// without a gauge adds to change hands.
    func testEveryRoutineTakesTheTimeItSaysItTakes() throws {
        let store = try World().store
        var random = MaxChartDaysTests.Seeded(state: 20_261_222)
        for _ in 0..<400 {
            var plan = SessionPlan()
            plan.name = "Whole session"
            plan.handMode = HandMode.allCases.randomElement(using: &random)!
            plan.startingHand = Bool.random(using: &random) ? .left : .right
            plan.holdSeconds = .random(in: 3...12, using: &random)
            plan.restSeconds = [0, 3, 5, 6, 20].randomElement(using: &random)!
            plan.setBreakSeconds = [0, 4, 30, 60].randomElement(using: &random)!
            plan.leadInSeconds = [0, 3, 5, 10].randomElement(using: &random)!
            plan.waitForReleaseBeforeRest = .random(using: &random)
            plan.sets = (0..<Int.random(in: 1...4, using: &random)).map { _ in
                SetPlan(repsPerSide: .random(in: 0...6, using: &random), holdSeconds: Bool.random(using: &random) ? 7 : nil,
                        restSeconds: Bool.random(using: &random) ? 9 : nil)
            }
            guard PlanMath.totalReps(plan) > 0 else { continue }
            var runner = SessionRunner(plan: plan, timerOnly: true)
            runner.handle(.start, at: 0)
            var second = 0
            while !runner.isFinished, second < 10_000 {
                second += 1
                runner.handle(.tick, at: Double(second))
            }
            var draft = RoutineDraft.blank(named: plan.name)
            draft.plan = plan
            let shared = try RoutineShare.draft(from: XCTUnwrap(RoutineShare.url(for: draft)))
            let card = store.summary(for: SessionTemplate(draft: draft, sortIndex: 0))
            let live = plan.executable
            XCTAssertEqual(PlanMath.totalSeconds(plan, timerOnly: true), second, "\(plan)")
            // With a gauge the hands need no 5 s to swap, so a card says less.
            let perHand = plan.handMode == .alternateRounds
            let said = perHand ? PlanMath.totalSeconds(plan) : second
            XCTAssertLessThanOrEqual(said, second)
            XCTAssertEqual(card.estimatedSeconds, said, "\(plan)")
            XCTAssertEqual(RoutineSummary(previewing: draft).estimatedSeconds, said)
            XCTAssertEqual(RoutineSummary(previewing: shared).estimatedSeconds, said)
            XCTAssertEqual(card.totalReps, runner.results.count)
            XCTAssertTrue(card.metaLine.hasSuffix(PlanMath.approxMinutes(said)), card.metaLine)
            XCTAssertTrue(PlanMath.subtitleLine(plan).hasPrefix(PlanMath.approxMinutes(said)))
            // Set by set, as a row says it, with the breaks between them.
            let rows = live.sets.reduce(0) { $0 + PlanMath.setSeconds($1, in: live) }
                + (live.sets.count - 1) * PlanMath.breakRest(live)
            // A hand's rest may run on into the next set, which no row can say.
            if perHand { XCTAssertLessThanOrEqual(rows, said) } else { XCTAssertEqual(rows, said) }
        }
    }

    /// A hand's fill is a straight line from the end of its pull over the rest that was typed,
    /// whatever the other hand does, and after its last pull too.
    func testAHandFillsInAStraightLineOverItsOwnRest() async throws {
        for (leadIn, first) in [(0, Side.left), (5, .right)] {
            let climber = Climber(routine(.alternateRounds, perSide: 3, hold: 4, rest: 12, pause: 20,
                                          leadIn: leadIn, first: first), timerOnly: true)
            climber.run()
            let pulls = pullTimes(climber)
            for beat in climber.beats where !beat.snapshot.isFinished {
                for side in [Side.left, .right] {
                    let own = pulls.filter { $0.side == side }
                    let fill = side == .left ? beat.left : beat.right
                    let at = "\(side) at \(beat.time)"
                    guard let last = own.last(where: { $0.end <= beat.time + 0.001 }) else {
                        XCTAssertEqual(fill, 1, at)
                        continue
                    }
                    XCTAssertEqual(fill, min(1, (beat.time - last.end) / 12), accuracy: 0.02, at)
                }
            }
        }
    }

    // MARK: - When something goes wrong

    /// Every place a session can be, with a hand that takes its time over LET GO.
    private static let places: [(name: String, reached: (RunnerSnapshot) -> Bool)] = [
        ("ready", { $0.phase == .leadIn(slot: 0) }),
        ("armed", { if case .armed(let slot) = $0.phase { slot == 2 } else { false } }),
        ("working", { if case .working(let slot) = $0.phase { slot == 2 && $0.secondsShown == 2 } else { false } }),
        ("let go before the other hand", { $0.phase == .releasing(slot: 2) }),
        ("the other hand's turn", { $0.phase == .armed(slot: 3) }),
        ("let go before a rest", { $0.phase == .releasing(slot: 3) }),
        ("rest", { $0.phase == .resting(slot: 3) && $0.secondsShown == 4 }),
        ("last let go of the set", { $0.phase == .releasing(slot: 5) }),
        ("set break", { $0.isSetBreak && $0.secondsShown == 9 }),
        ("break's ready", { $0.isBreakLeadIn && $0.secondsShown == 3 }),
        ("last pull", { if case .working(let slot) = $0.phase { slot == 11 } else { false } }),
    ]

    /// Each pull at a load of its own, so a reading kept with the wrong pull shows.
    private func weighed(_ plan: SessionPlan) -> Climber {
        let climber = Climber(plan)
        climber.letGoBeats = 6
        climber.load = { shown in
            var pull = shown.completedRepCount
            if case .releasing = shown.phase { pull -= 1 }
            return 12 + Double(pull)
        }
        return climber
    }

    private func checkLoads(_ climber: Climber, _ at: String, file: StaticString = #filePath, line: UInt = #line) {
        for (index, rep) in climber.session.runner.results.enumerated() where rep.heldSeconds > 0 {
            // A pull cut off in its first moments has not met the whole wobble yet.
            let whole = rep.outcome == .completed
            XCTAssertEqual(rep.avgKg, 12 + Double(index), accuracy: whole ? 0.25 : 0.42, "\(at), pull \(index + 1)", file: file, line: line)
            XCTAssertEqual(rep.peakKg, (whole ? 12.4 : 12) + Double(index), accuracy: whole ? 0.05 : 0.42, "\(at), pull \(index + 1)", file: file, line: line)
            if rep.outcome == .completed {
                XCTAssertEqual(rep.heldSeconds, Double(rep.targetSeconds), accuracy: 0.0126, at, file: file, line: line)
            }
        }
    }

    func testNothingIsLostOrMixedWhenTheLinkDropsOrTheSessionPausesAnywhere() async throws {
        typealias Step = (Climber) -> Void
        func wait(_ climber: Climber) { for _ in 0..<23 { climber.beat() } }
        let troubles: [(name: String, steps: [Step])] = [
            ("link lost and back", [{ $0.dropLink() }, { $0.restoreLink() }]),
            ("pause, resume", [{ $0.act(.pause) }, { $0.act(.resume) }]),
            ("pause, lost, back, resume", [{ $0.act(.pause) }, { $0.dropLink() }, { $0.restoreLink() }, { $0.act(.resume) }]),
            ("pause, lost, resume, back", [{ $0.act(.pause) }, { $0.dropLink() }, { $0.act(.resume) }, { $0.restoreLink() }]),
            ("lost, pause, back, resume", [{ $0.dropLink() }, { $0.act(.pause) }, { $0.restoreLink() }, { $0.act(.resume) }]),
            ("lost, pause, resume, back", [{ $0.dropLink() }, { $0.act(.pause) }, { $0.act(.resume) }, { $0.restoreLink() }]),
            ("out of the app and back", [{ $0.leaveTheApp() }, { $0.comeBack() }]),
            ("zeroed", [{ $0.zero() }]),
            ("pause, zeroed, resume", [{ $0.act(.pause) }, { $0.zero() }, { $0.act(.resume) }]),
        ]
        for mode in [HandMode.alternateRounds, .alternateEachRep] {
            for place in Self.places {
                for trouble in troubles {
                    let at = "\(trouble.name) at \(place.name), \(mode)"
                    let climber = weighed(routine(mode, leadIn: 5))
                    climber.run(until: place.reached)
                    XCTAssertFalse(climber.session.isFinished, "never met \(at)")
                    for step in trouble.steps { step(climber); wait(climber) }
                    climber.run()
                    XCTAssertTrue(climber.session.isFinished, at)
                    XCTAssertTrue(climber.session.runner.results.allSatisfy { $0.outcome == .completed }, at)
                    checkLoads(climber, at)
                    await checkEveryBeat(climber)
                }
            }
        }
    }

    func testASkippedPullASkippedSetAndAnEarlyEndKeepExactlyWhatWasDone() async throws {
        for mode in [HandMode.alternateRounds, .alternateEachRep] {
            for place in Self.places {
                for event in [RunnerEvent.skipRep, .skipSet, .abort] {
                    let at = "\(event) at \(place.name), \(mode)"
                    let climber = weighed(routine(mode, leadIn: 5))
                    climber.run(until: place.reached)
                    let asked = Self.asked(climber.plan)
                    let next = climber.session.runner.results.count
                    var started: Double?
                    if case .working = climber.session.snapshot.phase {
                        started = climber.beats.last { if case .working = $0.snapshot.phase { false } else { true } }?.time
                    }
                    let held = started.map { climber.time - $0 } ?? 0
                    climber.act(event)
                    climber.run()
                    XCTAssertTrue(climber.session.isFinished, at)

                    var ends: [Int: RepOutcome] = [:]
                    switch event {
                    case .skipRep: ends[next] = .skipped
                    case .skipSet:
                        for index in next..<asked.count where asked[index].set == asked[next].set { ends[index] = .skipped }
                    default: ends[next] = .aborted
                    }
                    let results = climber.session.runner.results
                    XCTAssertEqual(results.count, event == .abort ? next + 1 : asked.count, at)
                    for (index, rep) in results.enumerated() {
                        XCTAssertEqual(rep.outcome, ends[index] ?? .completed, "\(at), pull \(index + 1)")
                    }
                    if next < results.count {
                        XCTAssertEqual(results[next].heldSeconds, held, accuracy: 0.15, at)
                    }
                    checkLoads(climber, at)
                    await checkEveryBeat(climber)
                    try checkSaved(climber)
                }
            }
        }
    }

    // MARK: - Other hands, other gauges

    /// In the target, over it for a while, under it for a while, and back.
    func testAWalkThroughTheTargetCountsWhatTheRoutineCounts() async throws {
        for gate in [TargetBandGate.outside, .below, .off] {
            var plan = routine(.alternateRounds, perSide: 2, hold: 4, leadIn: 5)
            for index in plan.sets.indices { (plan.sets[index].targetLoKg, plan.sets[index].targetHiKg) = (18, 24) }
            plan.targetBandGate = gate
            plan.waitForReleaseBeforeRest = false
            let climber = Climber(plan)
            var beats: [Int: Int] = [:]
            climber.load = { shown in
                guard case .working(let slot) = shown.phase else { return 20 }
                beats[slot, default: 0] += 1
                return switch beats[slot]! { case 6..<14: 30; case 14..<20: 10; default: 20 }
            }
            climber.run()
            await checkEveryBeat(climber)
            try checkSaved(climber)
            let reps = climber.session.runner.results
            XCTAssertEqual(reps.count, Self.asked(plan).count)
            for rep in reps {
                XCTAssertEqual(rep.outcome, .completed)
                XCTAssertEqual(rep.heldSeconds, Double(rep.targetSeconds), accuracy: 0.0126)
                XCTAssertEqual(rep.targetBand, 18...24)
                XCTAssertEqual(rep.peakKg, 30.4, accuracy: 0.05, "the hardest reading, wherever it was")
                let hold = Double(rep.targetSeconds)
                let average: Double = switch gate {
                case .outside: 20
                case .below: (0.8 * 30 + (hold - 0.8) * 20) / hold
                case .off: (0.8 * 30 + 0.6 * 10 + (hold - 1.4) * 20) / hold
                }
                XCTAssertEqual(rep.avgKg, average, accuracy: 0.35, "\(gate)")
            }
            let words = Set(climber.beats.map { beat in
                beat.snapshot.isDropped ? "slipped" : beat.snapshot.isOverTarget ? "over" : "" })
            let expected: [TargetBandGate: Set<String>] = [.outside: ["", "slipped", "over"], .below: ["", "slipped"]]
            XCTAssertEqual(words, expected[gate] ?? [""])
        }
    }

    /// A scale that is only heard now and then: one reading at a time, and holes of up to 2.5 s.
    func testAScaleHeardInBurstsKeepsWhatItHeard() async throws {
        for mode in HandMode.allCases {
            let climber = Climber(routine(mode, hold: 5, rest: 8, leadIn: 5), kind: .whc06)
            climber.hears = { beat in ![7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25].contains(beat % 41) && beat % 3 != 0 }
            climber.load = { $0.side == .right ? 16 : 22 }
            climber.run()
            XCTAssertTrue(climber.session.isFinished)
            // Seconds on the card run ahead of a clock the radio holds back, so only what is kept.
            try checkWhatIsKept(climber)
        }
    }

    func testHalfAKiloIsEnoughForARoutineThatSaysSo() async throws {
        for mode in HandMode.allCases {
            for rest in [6, 0] {
                var plan = routine(mode, rest: rest)
                plan.thresholdKg = 0.5
                let climber = Climber(plan)
                climber.letGoBeats = 3
                climber.load = { $0.side == .right ? 0.8 : 0.95 }
                climber.run()
                XCTAssertTrue(climber.session.isFinished, "\(mode), rest \(rest)")
                await checkEveryBeat(climber)
                XCTAssertTrue(climber.session.runner.results.allSatisfy { $0.outcome == .completed })
                XCTAssertEqual(Set(climber.session.runner.results.filter { $0.side == .right }.map(\.peakKg)), mode == .bothHands ? [] : [0.8])
                try checkSaved(climber)
            }
        }
    }

    func testAnExerciseIsKeptUnderItsNameForEachHand() async throws {
        let wrist = GripSpec(position: try XCTUnwrap(GripPosition.exercise(named: "Wrist flexion")))
        for mode in HandMode.allCases {
            var plan = routine(mode, leadIn: 5)
            plan.sets[1].grip = wrist
            let climber = weighed(plan)
            climber.run()
            await checkEveryBeat(climber)
            checkLoads(climber, "\(mode)")
            try checkSaved(climber)
            XCTAssertEqual(climber.session.runner.results.filter { $0.grip == wrist }.count, mode == .bothHands ? 2 : 4)
        }
    }

    /// Hands that are not equally strong, a share of whatever is on file for each: the hand's own
    /// number, else the shared one, else nothing. A hand held to the other's lane would never finish.
    func testEachHandIsHeldToAShareOfItsOwnNumberFromTheScreenToTheFile() async throws {
        let shared = GripSpec(edgeMM: 15, fingers: .frontTwo), leftOnly = GripSpec(fingers: .frontTwo, position: .pinch)
        let endurance = GripSpec(edgeMM: 10)
        for mode in HandMode.allCases {
            let world = try World(), store = world.store
            XCTAssertTrue(store.recordMaxes([
                .init(grip: GripSpec(), side: .left, kg: 60, source: .measured),
                .init(grip: GripSpec(), side: .right, kg: 41, source: .measured),
                .init(grip: shared, side: .both, kg: 70, source: .measured),
                .init(grip: leftOnly, side: .left, kg: 30, source: .measured),
                .init(grip: endurance, side: .left, kg: 90, source: .measured)]))
            for (side, kg) in [(Side.left, 24.0), (.right, 16)] {
                let result = CriticalForceResult(protocolUsed: .standard, criticalForceKg: kg, wPrimeKgS: 100, peakKg: 50,
                                                 endForceKg: nil, reps: [], criticalForceReps: 19...24)
                XCTAssertNotNil(store.recordCriticalForce(result, trace: Data(), grip: endurance, side: side, bodyMassKg: nil))
            }
            var plan = routine(mode, perSide: 2)
            (plan.targetLoPercent, plan.targetHiPercent) = (0.20, 0.25)
            plan.sets = [SetPlan(grip: GripSpec(), repsPerSide: 2), SetPlan(grip: shared, repsPerSide: 1),
                         SetPlan(grip: leftOnly, repsPerSide: 1),
                         SetPlan(grip: endurance, repsPerSide: 1, targetLoPercent: 0.75, targetHiPercent: 0.80,
                                 targetBasisRaw: TargetBasis.criticalForce.rawValue)]
            // By hand, to the half kilo: set, then the lane and the number it is a share of.
            func asked(_ set: Int, _ side: Side) -> (lane: ClosedRange<Double>, of: Double, from: String)? {
                switch (set, side) {
                case (1, .left): (12...15, 60, "hand_specific")
                case (1, .right): (8...10.5, 41, "hand_specific")      // 8.2 and 10.25
                case (2, .both): (14...17.5, 70, "both_hands")
                case (2, _): (14...17.5, 70, "both_hands_fallback")
                case (3, .left): (6...7.5, 30, "hand_specific")
                case (4, .left): (18...19, 24, "hand_specific")        // 19.2
                case (4, .right): (12...13, 16, "hand_specific")       // 12.8
                default: nil
                }
            }
            let climber = Climber(plan, maxes: store.maxTable, criticalForces: store.currentCriticalForces)
            climber.load = { shown in
                asked(shown.setNumber ?? 0, shown.side ?? .both).map { ($0.lane.lowerBound + $0.lane.upperBound) / 2 } ?? 20
            }
            climber.run()
            XCTAssertTrue(climber.session.isFinished, "\(mode)")
            await checkEveryBeat(climber)
            for beat in climber.beats where !beat.snapshot.isFinished {
                XCTAssertEqual(beat.snapshot.targetBand, asked(beat.snapshot.setNumber ?? 0, beat.snapshot.side ?? .both)?.lane,
                               "\(mode) at \(beat.time)")
            }
            let rows = try world.csv(world.save(climber), .pulls).filter { $0["record"] == "pull" }
            XCTAssertEqual(rows.count, Self.asked(plan).count)
            for (rep, row) in zip(climber.session.runner.results, rows) {
                let want = asked(rep.setIndex + 1, rep.side), at = "\(mode), set \(rep.setIndex + 1), \(rep.side)"
                XCTAssertEqual(rep.outcome, .completed, at)
                XCTAssertEqual(rep.targetBand, want?.lane, at)
                func text(_ kg: Double?) -> String { kg.map { String(format: "%.1f", $0) } ?? "" }
                XCTAssertEqual([row["target_low_kg"], row["target_high_kg"]], [text(want?.lane.lowerBound), text(want?.lane.upperBound)], at)
                let endured = rep.setIndex == 3
                XCTAssertEqual(row["target_basis"], endured ? "critical_force" : "max", at)
                XCTAssertEqual([row["max_at_start_kg"], row["cf_at_start_kg"]],
                               endured ? ["", text(want?.of)] : [text(want?.of), ""], at)
                XCTAssertEqual(row[endured ? "cf_reference" : "max_reference"],
                               want?.from ?? (endured ? "no_recorded_cf_at_start" : "no_recorded_max_at_start"), at)
            }
        }
    }

    /// No rest at all between the hands: LET GO comes up, and the other hand starts from nothing.
    func testWithNoRestTheOtherHandStartsFromNothing() async throws {
        for mode in [HandMode.alternateEachRep, .alternateRounds] {
            for waits in [true, false] {
                var plan = routine(mode, rest: 0, pause: 0)
                plan.waitForReleaseBeforeRest = waits
                let climber = weighed(plan)
                climber.run()
                await checkEveryBeat(climber)
                checkLoads(climber, "\(mode) \(waits)")
                try checkSaved(climber)
                var letGo: Set<Int> = [], begun: [Int: Int] = [:]
                for beat in climber.beats {
                    if case .releasing(let slot) = beat.snapshot.phase { letGo.insert(slot) }
                    if case .working(let slot) = beat.snapshot.phase, begun[slot] == nil { begun[slot] = beat.snapshot.secondsShown }
                }
                let asked = Self.asked(plan)
                XCTAssertEqual(letGo, Set(asked.indices.dropLast()), "\(mode) \(waits)")
                for (slot, seconds) in begun { XCTAssertEqual(seconds, asked[slot].hold, "\(mode), pull \(slot + 1)") }
            }
        }
    }

    /// Stopped while the gauge is away, in every place, both ways round.
    func testEndingWithTheGaugeAwayKeepsWhatWasHeld() async throws {
        for place in Self.places {
            for paused in [false, true] {
                let climber = weighed(routine(.alternateRounds, leadIn: 5))
                climber.run(until: place.reached)
                let next = climber.session.runner.results.count
                climber.dropLink()
                for _ in 0..<12 { climber.beat() }
                if paused { climber.act(.pause); climber.beat() }
                climber.act(.abort)
                XCTAssertTrue(climber.session.isFinished)
                let results = climber.session.runner.results
                XCTAssertGreaterThanOrEqual(results.count, next)
                XCTAssertEqual(results.filter { $0.outcome == .completed }.count, next, place.name)
                XCTAssertEqual(climber.session.finishedAt!.timeIntervalSince(climber.session.startedAt), climber.time,
                               accuracy: 0.6 + climber.ran)
                checkLoads(climber, place.name)
                try checkSaved(climber)
            }
        }
    }

    func testStoppingAtPullTenOfThirtySixReadsNineOfThirtySix() async throws {
        for timerOnly in [false, true] {
            let climber = Climber(morning(sets: 3), timerOnly: timerOnly)
            climber.run { shown in if case .working(let slot) = shown.phase { slot == 9 && shown.secondsShown == 6 } else { false } }
            climber.act(.abort)
            let reps = climber.session.runner.results
            XCTAssertEqual(reps.count, 10)
            XCTAssertEqual(reps.filter { $0.outcome == .completed }.count, 9)
            try checkSaved(climber)
            let world = try World()
            let log = try world.save(climber)
            let detail = SessionDetailContent(log: log, name: "", reps: log.reps, records: [])
            XCTAssertEqual("\(detail.completedReps) of \(detail.plannedReps)", "9 of 36")
            XCTAssertEqual(detail.measured, !timerOnly)
            XCTAssertEqual(detail.hands?.left.peakKg == nil, timerOnly)
            for table in [AnalysisExport.CSVDetail.summary, .pulls] {
                for row in try world.csv(log, table) where timerOnly {
                    XCTAssertEqual([row["peak_kg"], row["avg_kg"]], ["", ""])
                }
            }
        }
    }
}
