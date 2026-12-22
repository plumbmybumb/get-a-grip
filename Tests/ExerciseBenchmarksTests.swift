// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest
@testable import Doigt

/// The tests of an exercise of one's own, from the gauge to the target they feed: whole critical
/// force visits and max visits, on one hand, each in turn and both together. What each hand did
/// is known here from the readings alone, and no other grip's number may move.
@MainActor
final class ExerciseBenchmarksTests: XCTestCase {
    private let wrist = GripSpec(position: .exercise(named: "Wrist flexion")!)
    private let others = [
        GripSpec(), GripSpec(edgeMM: 15, fingers: .frontTwo), GripSpec(position: .pinch),
        GripSpec(position: .exercise(named: "Wrist flexion 2")!),
    ]

    private struct Numbers: Equatable {
        var maxes: [Double?] = []
        var criticalForces: [Double?] = []
    }

    /// Every number a routine could read for these grips.
    private func numbers(_ store: TemplateStore, _ grips: [GripSpec]) -> Numbers {
        var out = Numbers()
        for grip in grips {
            for side in Side.allCases {
                for seconds in [nil, 5, 7, 10] { out.maxes.append(store.maxTable.max(grip: grip.key, side: side, seconds: seconds)) }
                out.criticalForces.append(store.currentCriticalForces.criticalForce(grip: grip.key, side: side))
            }
        }
        return out
    }

    /// A max and a 10 s max on each hand and both, and a critical force test, on every other grip.
    private func seeded() throws -> WholeSessionTests.World {
        let world = try WholeSessionTests.World()
        for (index, grip) in others.enumerated() {
            for (at, side) in Side.allCases.enumerated() {
                let kg = 40 + Double(index * 10 + at)
                XCTAssertTrue(world.store.recordMaxes([
                    .init(grip: grip, side: side, kg: kg, source: .manual),
                    .init(grip: grip, side: side, kg: kg - 5, source: .manual, seconds: 10)]))
                let result = CriticalForceResult(protocolUsed: .standard, criticalForceKg: kg / 2, wPrimeKgS: 100,
                                                 peakKg: kg, endForceKg: nil, reps: [], criticalForceReps: 19...24)
                XCTAssertNotNil(world.store.recordCriticalForce(result, trace: Data(), grip: grip, side: side, bodyMassKg: nil))
            }
        }
        return world
    }

    /// One hand's 24 pulls, 40 readings a second, and the mean and peak the script gave them.
    private func test(_ visit: CriticalForceVisit, _ device: DeviceStore, _ clock: Clock, floor: Double)
        -> (mean: Double, peak: Double) {
        let start = clock.wall
        var last: [Double] = [], peak = 0.0
        for step in 0...(238 * 40) {
            let rel = Double(step) / 40, rep = Int(rel / 10), into = rel - Double(rep) * 10
            let kg = rep < 24 && into < 7 ? floor + 20 * exp(-Double(rep) / 5) + 0.5 * sin(rel * 9) : 0
            clock.wall = start + rel
            device.onTracePoint?(DeviceStore.TracePoint(kg: kg, t: clock.wall))
            peak = max(peak, kg)
            if (18..<24).contains(rep), into < 7 { last.append(kg) }
            if step % 4 == 0 {
                visit.session.tick()
                visit.phaseChanged(visit.session.phase)
            }
        }
        clock.wall += 1
        return (last.reduce(0, +) / Double(last.count), peak)
    }

    private final class Clock { var wall = 10_000.0 }

    /// What a routine asks of each hand at half of everything it can be a share of.
    private func half(_ store: TemplateStore, _ grip: GripSpec, basis: TargetBasis = .max, seconds: Int? = nil,
                      mode: HandMode = .alternateRounds) -> [Side: Double?] {
        var plan = SessionPlan()
        plan.handMode = mode
        plan.sets = [SetPlan(grip: grip, repsPerSide: 1, targetLoPercent: 0.5, targetHiPercent: 0.5,
                             targetMaxSeconds: seconds, targetBasisRaw: basis == .max ? nil : basis.rawValue)]
        return Dictionary(uniqueKeysWithValues: PlanMath
            .sequence(for: plan, maxes: store.maxTable, criticalForces: store.currentCriticalForces)
            .map { ($0.side, $0.targetBand?.lowerBound) })
    }

    func testACriticalForceTestOfAnExerciseFeedsThatHandOfThatExercise() throws {
        for (hands, floors) in [(CriticalForceHands.single(.left), [Side.left: 8.0]),
                                (.single(.right), [.right: 6]),
                                (.oneAtATime(first: .right), [.right: 7, .left: 9]),
                                (.bothHands, [.both: 15])] {
            let world = try seeded(), store = world.store
            let before = numbers(store, others)
            let client = RecordingProgressorClient(), clock = Clock()
            let device = DeviceStore(client: client)
            client.setState(.connected)
            let visit = CriticalForceVisit(grip: wrist, hands: hands, newSession: {
                CriticalForceSession(cues: RunnerCueRecorder(), now: { clock.wall })
            })
            visit.start(device: device)
            var did: [Side: (mean: Double, peak: Double)] = [:]
            for side in hands.sides {
                if visit.awaitingNextHand { visit.startNextHand(device: device) }
                XCTAssertEqual(visit.side, side)
                did[side] = test(visit, device, clock, floor: try XCTUnwrap(floors[side]))
            }
            XCTAssertEqual(visit.stage, .result)
            XCTAssertEqual(visit.results.map(\.side), hands.sides)
            let saved = try XCTUnwrap(store.recordCriticalForces(
                visit.results.map { .init(side: $0.side, result: $0.result, trace: $0.trace) },
                grip: wrist, bodyMassKg: 70,
                alsoMaxes: visit.results.map { .init(grip: wrist, side: $0.side, kg: $0.result.peakKg, source: .measured) }))

            XCTAssertEqual(numbers(store, others), before, "\(hands)")
            for record in saved {
                let own = try XCTUnwrap(did[record.side])
                XCTAssertEqual(record.grip, wrist)
                XCTAssertEqual(record.criticalForceKg, own.mean, accuracy: 0.05)
                XCTAssertEqual(record.peakKg, own.peak, accuracy: 1e-9)
                XCTAssertNil(record.maxAtTestKg, "nothing was on file for the exercise")
            }
            // Each hand's target is its own test, or the one with both hands on it, and never the
            // other's: to the half kilo a target is given in.
            for basis in [TargetBasis.criticalForce, .max] {
                let asked = half(store, wrist, basis: basis)
                for side in [Side.left, .right] {
                    let own = (did[side] ?? did[.both]).map { basis == .max ? $0.peak / 2 : $0.mean / 2 }
                    XCTAssertEqual(try XCTUnwrap(asked[side]) ?? -1, own ?? -1, accuracy: 0.26, "\(hands) \(basis) \(side)")
                }
                let both = try XCTUnwrap(half(store, wrist, basis: basis, mode: .bothHands)[.both])
                XCTAssertEqual(both ?? -1, did[.both].map { basis == .max ? $0.peak / 2 : $0.mean / 2 } ?? -1, accuracy: 0.26)
            }
        }
    }

    func testAMaxAndATimedMaxOfAnExerciseFeedTheirOwnTargets() throws {
        for together in [false, true] {
            let world = try seeded(), store = world.store
            let before = numbers(store, others)
            var time = 1_000.0
            for seconds in [0, 10] {
                let visit = LiveMaxSession(bothTogether: together, side: together ? .both : .left, windowSeconds: seconds)
                /// A pull with a spike, held at `kg`: 80 readings a second, then a second and a half off.
                func pull(_ kg: Double, for held: Double) {
                    for step in 0..<Int((held + 1.5) * 80) {
                        let into = Double(step) / 80
                        visit.receive(.init(kg: into > held ? 0 : into < 0.1 ? kg + 4 : kg, t: time))
                        time += 1.0 / 80
                    }
                }
                pull(20, for: 12)
                pull(18, for: 12)
                pull(30, for: 4)   // Let go early: a peak, but not ten seconds.
                if !together { visit.select(.right); pull(16, for: 12) }
                XCTAssertNotNil(store.recordMaxesWithReceipt(visit.snapshot.results.map {
                    .init(grip: wrist, side: $0.side, kg: $0.kg, source: $0.source, seconds: $0.seconds)
                }))
            }
            XCTAssertEqual(numbers(store, others), before)
            let sides: [Side] = together ? [.both] : [.left, .right]
            for side in sides {
                let peak = try XCTUnwrap(store.maxTable.exact(grip: wrist.key, side: side))
                XCTAssertEqual(peak, side == .right ? 20 : 34)
                let average = try XCTUnwrap(store.maxTable.exact(grip: wrist.key, side: side, seconds: 10))
                XCTAssertEqual(average, side == .right ? 16.04 : 20.04, accuracy: 0.01)
                XCTAssertNil(store.maxTable.max(grip: wrist.key, side: side, seconds: 7))
                let mode: HandMode = together ? .bothHands : .alternateRounds
                XCTAssertEqual(try XCTUnwrap(half(store, wrist, mode: mode)[side]), peak / 2)
                XCTAssertEqual(try XCTUnwrap(half(store, wrist, seconds: 10, mode: mode)[side]), side == .right ? 8 : 10)
            }
            XCTAssertEqual(store.currentMaxes.values.filter { $0.grip == wrist }.count, sides.count)
        }
    }

    /// And the other way round: a day of testing a built-in grip leaves the exercise alone.
    func testTestingABuiltInGripLeavesTheExerciseAlone() throws {
        let world = try seeded(), store = world.store
        XCTAssertTrue(store.recordMaxes([.init(grip: wrist, side: .left, kg: 21, source: .measured)]))
        let before = numbers(store, [wrist] + others.dropFirst())
        XCTAssertTrue(store.recordMaxes([
            .init(grip: GripSpec(), side: .left, kg: 99, source: .measured),
            .init(grip: GripSpec(), side: .both, kg: 120, source: .measured, seconds: 10)]))
        XCTAssertEqual(numbers(store, [wrist] + others.dropFirst()), before)
    }
}
