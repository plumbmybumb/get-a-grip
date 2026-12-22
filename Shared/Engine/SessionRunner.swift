// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation

// The guided session. Pure logic: no UI, no Bluetooth, no clock of its own. Every
// input arrives as an event and every output leaves as a returned cue, so a whole
// workout replays in a test from a synthetic force trace — the only way the timing
// rules below are checkable at all.

// MARK: - Phases

/// `indirect` because `.paused` wraps the phase it interrupted — resuming has to put
/// the runner back exactly where it was, including a countdown's remaining time.
indirect enum RunnerPhase: Sendable, Equatable {
    case idle
    /// "Get ready" before the first rep of a set. Wall-clock.
    case leadIn(slot: Int)
    /// Waiting for the climber to take the load. **No timeout, deliberately**: the
    /// human override is Skip, not a clock that gives up on you mid-chalk.
    case armed(slot: Int)
    /// Force is above threshold and the rep's clock is running.
    case working(slot: Int)
    /// The hold is DONE and recorded, but you are still on the edge. No clock runs: what
    /// comes next waits until you let go — see `SessionRunner.waitsForRelease`. Its own
    /// phase, not "resting but paused", because `isCountingDown` would lie and the screen
    /// must say LET GO.
    case releasing(slot: Int)
    /// Between reps, or between sets — the slot's own `restAfter` covers both, and
    /// `isSetBreak` is what tells them apart. Wall-clock.
    case resting(slot: Int)
    case paused(before: RunnerPhase)
    case finished

    /// The rep this phase belongs to, if any.
    var slotIndex: Int? {
        switch self {
        case .leadIn(let i), .armed(let i), .working(let i), .releasing(let i), .resting(let i): i
        case .paused(let inner): inner.slotIndex
        case .idle, .finished: nil
        }
    }

    var isPaused: Bool { if case .paused = self { true } else { false } }
    var isCountingDown: Bool {
        switch self {
        case .leadIn, .resting: true
        default: false
        }
    }
}

// MARK: - Events and cues

enum RunnerEvent: Sendable, Equatable {
    case start
    case sample(ForceSample)
    /// Wall-clock heartbeat, ~4–10 Hz. Drives every countdown; never work time.
    case tick
    case connectionLost
    case connectionRestored
    /// The gauge was re-zeroed, so the next sample's timestamp is not comparable
    /// with the last one.
    case tareCommitted
    /// The silence watchdog is restarting weight measurement. The device may begin a
    /// fresh timestamp epoch, so this breaks the timeline like a committed tare.
    case streamRestarted
    case pause
    case resume
    case skipRep
    case skipSet
    case abort
}

/// What the session wants the app to say or do. Returned, never played, so a test can
/// assert a workout's whole cue schedule without an audio session.
enum RunnerCue: Sendable, Equatable {
    case leadInTick(secondsRemaining: Int)
    case armed(Side)
    case repStarted
    case repHalfway
    case repEnded(completed: Bool)
    case restTick(secondsRemaining: Int)
    case setCompleted(setIndex: Int)
    case sessionCompleted
    /// Force fell below the release threshold mid-rep — the clock has stopped but the
    /// rep is still alive. Fires once per dip.
    case dropoutWarning
    case connectionLost
}

/// Where the displayed rep sits in its set, counted the way the builder's "per side"
/// number is typed: with alternating hands, one rep is a left AND a right.
struct RepInSet: Equatable, Sendable {
    let number: Int
    let count: Int
}

// MARK: - Runner

struct SessionRunner: Sendable {

    // MARK: Tuning
    //
    // Named so they tune from one place. Each absorbs a specific physical reality.

    /// Force must stay above the threshold this long before the rep's clock starts.
    /// Rejects the single-sample spike of bumping the edge on the way to gripping it.
    static let engageDebounceMicros: UInt64 = 100_000
    /// A larger device-time delta is a broken timeline, not hang time (the Progressor
    /// samples every ~12.5 ms). Applies to gauges that stamp their OWN samples; the rest
    /// get a clamp instead of a cliff — see `creditableDelta`.
    static let maxCreditableDeltaMicros: UInt32 = 200_000
    // THERE IS NO DROPOUT TIMEOUT, AND THERE MUST NOT BE ONE (Nuri, 2026-08-03).
    // Coming off the edge never ends a rep: the clock stops, the screen says RE-GRIP,
    // and it resumes where it paused. Re-gripping honestly takes more than three
    // seconds, so any grace long enough to be fair is long enough to be pointless.
    // Skip is the only way to end a rep early; a dropped connection likewise waits for
    // the gauge rather than abandoning work somebody actually did.

    /// Release sits BELOW engage by this band so force hovering at the threshold cannot
    /// chatter the rep on and off: 5% of the threshold, clamped to what a hand can feel.
    static func releaseBand(for thresholdKg: Double) -> Double {
        min(2.0, max(0.5, thresholdKg * 0.05))
    }

    /// Where a pull that starts at `engageKg` counts as let go: the band below it, but never
    /// under HALF of it. The half is what keeps the line above zero. A 0.5 kg threshold less
    /// the 0.5 kg band is 0 kg, which a gauge at rest never reads under, so coming off neither
    /// stopped the clock nor ended LET GO. Half rather than a fixed floor, because a floor
    /// would sit above the lightest thresholds; and the two meet exactly at 1 kg, so there is
    /// no jump and no line from 1 kg up moves.
    static func releaseLine(under engageKg: Double) -> Double {
        max(engageKg - releaseBand(for: engageKg), engageKg / 2)
    }

    /// The lowest load that can mean somebody is on the edge where nothing else says so: a
    /// band that starts at zero, or a next pull that would take the load at once. Below this
    /// a gauge is reading its own drift.
    private static let minimumEdgeKg = 0.5

    /// Less rest than this left on a hand counts as rested: a countdown that short is a flash.
    private static let shortestRestSeconds: TimeInterval = 0.5

    /// The window a rep's clock runs inside.
    ///
    /// No target band: the session threshold and no ceiling. With one, the BAND is the
    /// rule (Nuri, 2026-08-09): the clock runs only while the load is inside it, so a rep
    /// prescribed at 22.5–34 kg cannot be banked at 12. Below reads RE-GRIP, above reads
    /// EASE OFF; both stop the clock, neither ends the rep. `release*` sit OUTSIDE
    /// `engage*` by the same hysteresis both ways, so neither edge chatters and the
    /// ordinary overshoot at the start of a hard pull costs nothing.
    struct RepGate: Equatable, Sendable {
        var engageLo: Double
        var engageHi: Double
        var releaseLo: Double
        var releaseHi: Double

        func holds(_ kg: Double) -> Bool { kg >= releaseLo && kg <= releaseHi }
        func admits(_ kg: Double) -> Bool { kg >= engageLo && kg <= engageHi }
    }

    private func gate(for slot: RepSlot) -> RepGate {
        // `.off` takes the band-less gate: threshold, no ceiling. The band is still drawn,
        // it just stops refereeing. Letting go still stops the rep — that is about whether
        // you pull, not in which range.
        let referee = plan.targetBandGate
        guard referee != .off, let band = slot.targetBand, band.upperBound > 0 else {
            return RepGate(engageLo: engageKg, engageHi: .infinity,
                           releaseLo: releaseKg, releaseHi: .infinity)
        }
        // "Up to 10 kg" still needs a pull: from zero, the gauge's own drift would run the
        // clock and letting go would never stop it. Never above the middle of the band.
        let floor = max(band.lowerBound, min(Self.minimumEdgeKg, band.upperBound / 2))
        // A target line (including rounded percentage endpoints) cannot require
        // exact floating-point equality. Half the 0.5 kg display step is a small
        // engagement tolerance; ordinary bands keep their authored bounds. Under 1 kg it
        // shrinks with the line, to stay above the release line.
        let tolerance = band.lowerBound == band.upperBound ? 0.25 : 0
        // `.below` keeps the floor and drops the ceiling (GitHub issue, 2026-10-01): an
        // overshoot counts, so a pull that lands at 82 % of a 70–80 % band starts the
        // clock instead of making you ease off into an undershoot on a laggy scale.
        let ceiling = referee == .outside
        return RepGate(
            engageLo: floor - min(tolerance, floor / 4),
            engageHi: ceiling ? band.upperBound + tolerance : .infinity,
            releaseLo: Self.releaseLine(under: floor),
            releaseHi: ceiling ? band.upperBound + Self.releaseBand(for: band.upperBound) : .infinity)
    }

    // MARK: Plan

    let plan: SessionPlan
    /// The session as a flat list of fully-resolved reps from `PlanMath.sequence`, so
    /// the runner cannot drift from the duration the routine advertised.
    let slots: [RepSlot]

    /// No gauge at all — a flat battery, or the gauge left at home (Nuri, 2026-08-09).
    /// The engine changes in exactly three places:
    /// - no `armed` phase, because nothing can observe you taking the load, so the hold
    ///   starts when the lead-in ends;
    /// - the hold's clock runs on `tick` (wall time) instead of device timestamps;
    /// - LET GO is skipped, because there is no release to see.
    ///
    /// Everything else is the same code path: a real session with unmeasured load, not
    /// a simulation, which is why it books real reps.
    let timerOnly: Bool

    /// The most hang time ONE sample-to-sample gap may bank, for gauges whose timestamps
    /// the CLIENT synthesizes from host uptime (`SyntheticSampleClock`). nil, the
    /// Progressor's setting, keeps the device-clock rule: a gap over
    /// `maxCreditableDeltaMicros` credits nothing. See `creditableDelta`.
    let maxCreditedSampleGapSeconds: Double?

    /// Whether the FIRST reading inside the gate starts the rep, skipping
    /// `engageDebounceMicros`. For a broadcast scale (the WH-C06): its readings arrive half
    /// a second to a second apart, so a 100 ms debounce cost a whole second reading — a
    /// second of easing off with nothing happening, which is how a pull overcorrected
    /// below its band (GitHub issue, 2026-10-01). The scale smooths its own readings, so
    /// the bump spike the debounce exists for does not reach us as one reading.
    let engagesOnFirstReading: Bool

    private let engageKg: Double
    private let releaseKg: Double
    /// `maxCreditedSampleGapSeconds` in the accumulator's own units, resolved once.
    private let creditedGapCeilingMicros: UInt64?

    // MARK: Observable state

    private(set) var phase: RunnerPhase = .idle
    private(set) var results: [RepSummary] = []
    /// Live force, for the hero numeral. Zeroed when the link drops so a stale number
    /// can't sit on screen looking current.
    private(set) var currentKg: Double = 0
    private(set) var linkIsDown = false
    /// Seconds of the current rep already banked. Drives the ring and the countdown.
    private(set) var heldSeconds: Double = 0
    /// A rep is alive but its clock stopped because force fell below release. The screen
    /// must SAY so: a silently stopped timer looks broken and provokes pulling harder.
    private(set) var isDropped = false
    /// The other way to stall a banded rep: OVER the target range. Its own flag because
    /// "pull harder" is the wrong thing to tell someone already pulling too hard.
    private(set) var isOverTarget = false

    /// Observational timing only. It never participates in thresholds, countdowns,
    /// sample ordering or credited hold time.
    private var recordingOrigin: TimeInterval?
    private var recordingNow: TimeInterval = 0
    private var repStartedElapsedSeconds: Double?
    private(set) var finishedElapsedSeconds: Double?

    mutating func beginRecording(at time: TimeInterval) {
        if recordingOrigin == nil, time.isFinite { recordingOrigin = time }
    }

    private var recordedElapsed: Double? {
        guard let origin = recordingOrigin, recordingNow.isFinite else { return nil }
        return max(0, recordingNow - origin)
    }

    // MARK: Internal state

    /// One hand's rest: how long it takes, and when it is over.
    private struct HandRest {
        var seconds: TimeInterval
        var endsAt: TimeInterval
    }

    /// When the current countdown phase ends, in the caller's monotonic seconds.
    private var countdownEndsAt: TimeInterval = 0
    /// The original length of that countdown, so the dial can show the phase as a
    /// fraction. Replaced whenever `countdownEndsAt` is.
    private var countdownDuration: TimeInterval = 0
    /// Last second a countdown cue announced, so a tick speaks only when the number changes.
    private var lastAnnouncedSecond: Int = -1
    private var pausedAt: TimeInterval = 0
    /// When the last event came, for a readout that has to look ahead (`upcomingGrip`).
    private var lastEventAt: TimeInterval = 0

    /// The pull that was last armed or running: its hand is the one on the edge. A pull
    /// skipped from a rest, a lead-in or LET GO was neither, so it never moves this; nor does
    /// one that is armed while `releaseUnseen`.
    private var edgeSlot: Int?
    /// The last pull each hand actually STARTED, for `handGrip`.
    private var lastStartedLeft: Int?
    private var lastStartedRight: Int?
    /// The pull that started and whose hand has not let go yet, so it rests from no moment.
    private var pullStillOn: Int?
    /// Each hand's own rest, running since it let go. nil until it has pulled.
    private var leftRest: HandRest?
    private var rightRest: HandRest?
    /// How long the gap after the last recorded pull is: its rest or break, without the
    /// lead-in that follows. A hand's rest is known only when the gap starts.
    private var gapSeconds: TimeInterval = 0
    private var gapIsSwitch = false
    /// Skip set owes no rest and no break: what follows the last recorded pull is the next
    /// set itself. Holds until that set's first pull is recorded.
    private var restIsWaived = false
    /// The link went, and no reading has come since to say whether anybody is on the edge.
    private var isBlind = false
    /// The other hand's pull comes next, but nobody has seen `edgeSlot`'s hand let go: the link
    /// went at LET GO, a pull was skipped without one, or the rest did not wait for it. Until a
    /// reading falls below the line, the load on the edge is not the next pull's. Only a rest
    /// per hand carries this through a countdown, which can be under a second long there.
    private var releaseUnseen = false
    /// The next pull was handed over: whatever counted down before it is done. LET GO can still
    /// come after that, and goes straight back to the pull.
    private var countdownIsDone = false

    /// Previous sample, for wrap-aware deltas. Set to nil whenever the timeline breaks
    /// (pause, reconnect, tare) so an outage is never credited as hang time.
    private var lastSample: ForceSample?
    /// Last accepted device timestamp. A notification starting at or behind it is a
    /// retransmission, rejected as a unit. Cleared only by an explicit timeline break,
    /// so stale data can never authorize a new epoch.
    private var highWaterMicros: UInt32?
    private var rejectingBatch = false
    /// The previous tick, for the gauge-free hold's wall-clock delta. nil across every
    /// discontinuity, exactly like `lastSample`, so a pause is never banked as hang time.
    private var lastTickAt: TimeInterval?
    /// Device time at which force first rose above engage, for the debounce.
    private var engagedSince: UInt32?
    private var warnedThisDip = false
    /// Once force leaves the outer HOLD range, the clock cannot resume in the dead band;
    /// it must cross back through the stricter ENGAGE range first.
    private var mustReengage = false
    private var announcedHalfway = false

    private var accruedMicros: UInt64 = 0
    private var peakKg: Double = 0
    /// Σ(kg × µs) over engaged time only, so the average is time-weighted: a 1 s tail
    /// must not pull the mean as hard as a 9 s plateau.
    private var weightedKgMicros: Double = 0

    // MARK: Init

    /// `maxes` is read ONCE here, which freezes the session's loads: percentage targets
    /// become kilograms per rep, per hand, so a max recorded next month cannot rewrite
    /// what this morning prescribed. Empty by default for callers testing timing only.
    /// `criticalForces` is read once beside it, for sets prescribed as a percentage of
    /// critical force (`TargetBasis`); empty resolves those sets to no target.
    init(plan: SessionPlan, maxes: MaxTable = MaxTable(),
         criticalForces: CriticalForceTable = CriticalForceTable(), timerOnly: Bool = false,
         maxCreditedSampleGapSeconds: Double? = nil, engagesOnFirstReading: Bool = false) {
        let executable = plan.executable
        self.plan = executable
        let slots = PlanMath.sequence(for: executable, maxes: maxes, criticalForces: criticalForces,
                                      timerOnly: timerOnly)
        self.slots = slots
        self.setCount = executable.sets.count
        self.engageKg = executable.thresholdKg
        self.releaseKg = Self.releaseLine(under: executable.thresholdKg)
        self.timerOnly = timerOnly
        self.maxCreditedSampleGapSeconds = maxCreditedSampleGapSeconds
        self.engagesOnFirstReading = engagesOnFirstReading
        // Clamped at zero rather than trusted: a negative cap would underflow the
        // unsigned accumulator this feeds, and "no credit" is the honest reading of it.
        self.creditedGapCeilingMicros = maxCreditedSampleGapSeconds
            .map { UInt64(max(0, $0) * 1_000_000) }
    }

    // MARK: - The one entry point

    /// `t` is caller-supplied monotonic seconds. The engine never reads a clock itself,
    /// which is what makes a whole session replayable from `0.0, 0.1, 0.2…`.
    @discardableResult
    mutating func handle(_ event: RunnerEvent, at t: TimeInterval,
                         recordedAt recordingTime: TimeInterval? = nil) -> [RunnerCue] {
        recordingNow = recordingTime ?? t
        lastEventAt = t
        defer {
            if isFinished, finishedElapsedSeconds == nil { finishedElapsedSeconds = recordedElapsed }
        }
        switch event {
        case .start:             return start(at: t)
        case .sample(let s):     return receive(s, at: t)
        case .tick:              return tick(at: t)
        case .connectionLost:    return linkLost(at: t)
        case .connectionRestored: return linkRestored()
        case .tareCommitted:     breakTimeline(); return []
        case .streamRestarted:   breakTimeline(); return []
        case .pause:             return pause(at: t)
        case .resume:            return resume(at: t)
        case .skipRep:           return endCurrentRep(.skipped, at: t)
        case .skipSet:           return skipSet(at: t)
        case .abort:             return abort(at: t)
        }
    }

    // MARK: - Lifecycle

    private mutating func start(at t: TimeInterval) -> [RunnerCue] {
        guard case .idle = phase else { return [] }
        beginRecording(at: recordingNow)
        guard !slots.isEmpty else {
            phase = .finished
            return [.sessionCompleted]
        }
        return enter(slot: 0, at: t)
    }

    /// Begin a rep: its lead-in if it has one, otherwise straight to armed.
    private mutating func enter(slot index: Int, at t: TimeInterval) -> [RunnerCue] {
        resetRepAccumulators()
        let slot = slots[index]
        if slot.leadInBefore > 0 {
            phase = .leadIn(slot: index)
            return beginCountdown(seconds: TimeInterval(slot.leadInBefore), at: t, tick: RunnerCue.leadInTick)
        }
        return arm(slot: index, at: t)
    }

    /// Hand the rep over. With a gauge that means WAITING for the load; without one the
    /// hold starts on the same beat, which is what a count-in is for.
    private mutating func arm(slot index: Int, at t: TimeInterval) -> [RunnerCue] {
        countdownIsDone = true
        if releaseUnseen, !isBlind { return holdLetGo(before: index) }
        if !releaseUnseen { edgeSlot = index }
        guard timerOnly else {
            phase = .armed(slot: index)
            return [.armed(slots[index].side)]
        }
        phase = .working(slot: index)
        noteStarted(slot: index)
        repStartedElapsedSeconds = recordedElapsed
        lastTickAt = t
        return [.armed(slots[index].side), .repStarted]
    }

    private mutating func noteStarted(slot index: Int) {
        pullStillOn = index
        switch slots[index].side {
        case .left: lastStartedLeft = index
        case .right: lastStartedRight = index
        case .both: break
        }
    }

    // MARK: - Rest per hand (`HandMode.alternateRounds`)

    /// The hand that pulled is off the edge: its rest runs from here, whatever the other hand
    /// does. Only Pause stops it.
    private mutating func startHandRest(at t: TimeInterval) {
        guard let index = pullStillOn else { return }
        pullStillOn = nil
        let seconds = handRestSeconds(after: index)
        let rest = HandRest(seconds: seconds, endsAt: t + seconds)
        if slots[index].side == .left { leftRest = rest } else { rightRest = rest }
    }

    private func handRestSeconds(after index: Int) -> TimeInterval {
        TimeInterval(PlanMath.rest(plan.sets[slots[index].setIndex], in: plan))
    }

    /// What a hand still has to rest: all of it while its pull is on the edge, nothing before
    /// its first one.
    private func handRestLeft(_ side: Side, at t: TimeInterval) -> TimeInterval {
        if let index = pullStillOn, slots[index].side == side { return handRestSeconds(after: index) }
        guard let rest = side == .left ? leftRest : rightRest else { return 0 }
        return max(0, rest.endsAt - t)
    }

    /// The gap after a slot when each hand has its own rest: what the NEXT hand's has left.
    private func gapPerHand(after index: Int, at t: TimeInterval) -> (seconds: TimeInterval, isSwitch: Bool) {
        let slot = slots[index], next = slots[index + 1]
        let left = handRestLeft(next.side, at: t)
        let swap = timerOnly ? min(TimeInterval(PlanMath.handSwitchSeconds), handRestSeconds(after: index)) : 0
        let isSwitch = left < swap + Self.shortestRestSeconds
        guard slot.isLastOfSet else { return (isSwitch ? swap : left, isSwitch) }
        let seconds = max(left, swap, TimeInterval(plan.setBreakSeconds)) - TimeInterval(next.leadInBefore)
        return (seconds < Self.shortestRestSeconds ? 0 : seconds, false)
    }

    /// The slot NOT yet recorded — the one a skip or abort applies to. Differs from
    /// `phase.slotIndex` during `.resting(i)`, where slot `i` is already in `results`;
    /// treating it as current booked it twice and reported "37 of 36 pulls".
    private func pending(in phase: RunnerPhase) -> Int? {
        switch phase {
        case .leadIn(let i), .armed(let i), .working(let i):
            return i < slots.count ? i : nil
        // `.releasing` sits on the same side of the line as `.resting`: the rep is
        // already in `results` by the time either is entered.
        case .releasing(let i), .resting(let i):
            return i + 1 < slots.count ? i + 1 : nil
        case .paused(let inner):
            return pending(in: inner)
        case .idle, .finished:
            return nil
        }
    }

    /// Record the current rep and move on — the ONE place a rep is closed, so every
    /// outcome books the same fields.
    private mutating func endCurrentRep(_ outcome: RepOutcome, at t: TimeInterval) -> [RunnerCue] {
        guard let index = pending(in: phase), !phase.isPaused else { return [] }
        // A rep that never started still has to be recorded: a session summary with a
        // missing rep reads as a bug, and "you skipped it" is information.
        results.append(summary(for: slots[index], outcome: outcome))
        var cues: [RunnerCue] = [.repEnded(completed: outcome == .completed)]
        cues += advance(from: index, at: t)
        return cues
    }

    private func summary(for slot: RepSlot, outcome: RepOutcome) -> RepSummary {
        let held = Double(accruedMicros) / 1_000_000
        return RepSummary(
            setIndex: slot.setIndex,
            repIndex: slot.repIndex,
            side: slot.side,
            grip: slot.grip,
            targetSeconds: slot.holdSeconds,
            heldSeconds: held,
            peakKg: peakKg,
            avgKg: accruedMicros > 0 ? weightedKgMicros / Double(accruedMicros) : 0,
            // The load THIS hand was asked for, frozen with the rep that was asked for
            // it — see `RepSummary.targetLoKg`.
            targetLoKg: slot.targetBand?.lowerBound,
            targetHiKg: slot.targetBand?.upperBound,
            outcome: outcome,
            startedElapsedSeconds: repStartedElapsedSeconds,
            endedElapsedSeconds: recordedElapsed
        )
    }

    /// Move past `index`: rest if the slot calls for one, else the next rep, else finish.
    private mutating func advance(from index: Int, at t: TimeInterval) -> [RunnerCue] {
        var cues: [RunnerCue] = []
        if slots[index].isLastOfSet {
            cues.append(.setCompleted(setIndex: slots[index].setIndex))
        }
        let next = index + 1
        guard next < slots.count else {
            phase = .finished
            heldSeconds = 0
            cues.append(.sessionCompleted)
            return cues
        }
        restIsWaived = false
        resetRepAccumulators()
        return cues + leaveEdge(after: index, at: t)
    }

    /// Recorded: wait for the hand to come off the edge if this gap asks for it, else go on.
    private mutating func leaveEdge(after index: Int, at t: TimeInterval) -> [RunnerCue] {
        releaseUnseen = false
        countdownIsDone = false
        guard waitsForRelease(after: index, at: t) else { return moveOn(after: index, at: t) }
        phase = .releasing(slot: index)
        return []
    }

    /// Whatever follows slot `index` once the hand is off the edge: its rest, or the next
    /// pull straight away when no rest is owed. A countdown of 0 s is never started — its
    /// deadline has no tick left to finish on.
    private mutating func moveOn(after index: Int, at t: TimeInterval) -> [RunnerCue] {
        startHandRest(at: t)
        let gap = gap(after: index, at: t)
        (gapSeconds, gapIsSwitch) = gap
        releaseUnseen = !timerOnly && isOtherHandNext(after: index)
            && (isBlind || currentKg >= edgeLine(after: index, at: t))
        guard gapSeconds > 0 else { return enter(slot: index + 1, at: t) }
        phase = .resting(slot: index)
        // A set break counts down to the next set, so its ticks include the lead-in that
        // follows it: the numeral and the cues run on into the lead-in without restarting.
        let leadIn = restLeadIn
        return beginCountdown(seconds: gapSeconds, at: t) { .restTick(secondsRemaining: $0 + leadIn) }
    }

    // MARK: - LET GO

    /// Whether the session holds LET GO after slot `index`. Only when a release can be
    /// observed: with no gauge or a dead link it would sit there forever, which is worse
    /// than starting the rest a few seconds early. Then by what comes next:
    /// - something counts down: the routine's own choice (`waitForReleaseBeforeRest`), except
    ///   after Skip set, which goes straight to the next set's lead-in;
    /// - nothing does, and the OTHER hand is next: always, or the pull waiting for that hand
    ///   starts on this one's load;
    /// - nothing does, and the SAME hand is next: never. It is one continuous hold.
    private func waitsForRelease(after index: Int, at t: TimeInterval) -> Bool {
        guard !timerOnly, !linkIsDown, currentKg >= edgeLine(after: index, at: t) else { return false }
        if countsDown(after: index, at: t) { return plan.waitForReleaseBeforeRest && !restIsWaived }
        return isOtherHandNext(after: index)
    }

    /// Whether the pull after slot `index` belongs to the hand that is not on the edge.
    private func isOtherHandNext(after index: Int) -> Bool {
        guard let edgeSlot else { return false }
        return slots[edgeSlot].side != slots[index + 1].side
    }

    /// The release nobody had seen has been. The next pull has the edge if it is armed.
    private mutating func handOver(to index: Int) {
        releaseUnseen = false
        if case .armed = unpaused { edgeSlot = index }
    }

    /// The next pull is up and the other hand is still on the edge: LET GO before it, as if it
    /// had been seen all along.
    private mutating func holdLetGo(before index: Int) -> [RunnerCue] {
        // Its rest had been counted from when nobody could see it; it starts at the release.
        if plan.waitForReleaseBeforeRest, let edgeSlot, lastStarted(slots[edgeSlot].side) == edgeSlot {
            pullStillOn = edgeSlot
        }
        phase = .releasing(slot: index - 1)
        return []
    }

    /// The hand is off the edge, or nobody can say any more.
    private mutating func leftEdge(after index: Int, at t: TimeInterval) -> [RunnerCue] {
        guard countdownIsDone else { return moveOn(after: index, at: t) }
        startHandRest(at: t)
        return arm(slot: index + 1, at: t)
    }

    /// At or above this, the hand is still on the edge: the session's release line. Where the
    /// next pull starts with no countdown it is never above the load that would start that
    /// pull — a 1.0–1.5 kg band under a 2 kg threshold would otherwise start itself.
    private func edgeLine(after index: Int, at t: TimeInterval) -> Double {
        guard !countsDown(after: index, at: t) else { return releaseKg }
        return min(releaseKg, max(Self.minimumEdgeKg, gate(for: slots[index + 1]).engageLo))
    }

    private func countsDown(after index: Int, at t: TimeInterval) -> Bool {
        !countdownIsDone && (gap(after: index, at: t).seconds > 0 || slots[index + 1].leadInBefore > 0)
    }

    /// The rest that runs after slot `index` if its hand lets go now: nothing after Skip set.
    private func gap(after index: Int, at t: TimeInterval) -> (seconds: TimeInterval, isSwitch: Bool) {
        restIsWaived ? (0, false) : owedGap(after: index, at: t)
    }

    private func owedGap(after index: Int, at t: TimeInterval) -> (seconds: TimeInterval, isSwitch: Bool) {
        guard plan.handMode == .alternateRounds else { return (TimeInterval(slots[index].restAfter), false) }
        return gapPerHand(after: index, at: t)
    }

    private mutating func skipSet(at t: TimeInterval) -> [RunnerCue] {
        guard let index = pending(in: phase), !phase.isPaused else { return [] }
        let set = slots[index].setIndex
        // Everything still owed in this set is recorded as skipped, so the log says
        // what happened rather than quietly containing fewer reps than the plan.
        var i = index
        while i < slots.count, slots[i].setIndex == set {
            results.append(summary(for: slots[i], outcome: .skipped))
            resetRepAccumulators()
            i += 1
        }
        var cues: [RunnerCue] = [.repEnded(completed: false), .setCompleted(setIndex: set)]
        guard i < slots.count else {
            phase = .finished
            heldSeconds = 0
            cues.append(.sessionCompleted)
            return cues
        }
        restIsWaived = true
        return cues + leaveEdge(after: i - 1, at: t)
    }

    private mutating func abort(at t: TimeInterval) -> [RunnerCue] {
        guard phase != .finished else { return [] }
        // Only the rep in flight is aborted; finished reps keep their outcome.
        // `pending(in:)` resolves through `.paused`, so ending while paused still books
        // the rep with what it had accrued. No `!phase.isPaused` guard: it silently
        // dropped that rep, breaking `HoldToEndButton`'s "nothing is destroyed" promise.
        // See `testAbortWhilePausedMidHoldStillRecordsTheRepAndItsAccruedTime`.
        if let index = pending(in: phase) {
            results.append(summary(for: slots[index], outcome: .aborted))
        }
        phase = .finished
        heldSeconds = 0
        return [.sessionCompleted]
    }

    // MARK: - Countdowns (wall clock)

    private mutating func beginCountdown(seconds: TimeInterval, at t: TimeInterval,
                                         tick: (Int) -> RunnerCue) -> [RunnerCue] {
        // Where the typed rest counts down in full, it outlasts the release.
        if plan.handMode != .alternateRounds { releaseUnseen = false }
        countdownEndsAt = t + seconds
        countdownDuration = seconds
        lastAnnouncedSecond = countdownSeconds(at: t)
        return [tick(lastAnnouncedSecond)]
    }

    private mutating func tick(at t: TimeInterval) -> [RunnerCue] {
        // With no gauge the tick IS the hold's clock, filling the same accumulator the
        // force path fills, so every readout reads one number.
        if timerOnly, case .working(let index) = phase {
            return holdTick(slot: index, at: t)
        }
        guard phase.isCountingDown else { return [] }
        let remaining = countdownSeconds(at: t)
        guard remaining < lastAnnouncedSecond else { return [] }
        lastAnnouncedSecond = remaining
        guard remaining > 0 else { return countdownFinished(at: t) }
        switch phase {
        case .leadIn: return [.leadInTick(secondsRemaining: remaining)]
        case .resting: return [.restTick(secondsRemaining: remaining + restLeadIn)]
        default: return []
        }
    }

    /// The gauge-free hold, advanced by wall time. Deltas are CLAMPED to a second: the
    /// ticker is a sleep loop, so a backgrounded phone or stalled main thread would
    /// otherwise bank time never spent on the edge.
    private mutating func holdTick(slot index: Int, at t: TimeInterval) -> [RunnerCue] {
        defer { lastTickAt = t }
        guard let last = lastTickAt else { return [] }
        accruedMicros += UInt64(max(0, min(t - last, 1.0)) * 1_000_000)
        heldSeconds = Double(accruedMicros) / 1_000_000

        var cues: [RunnerCue] = []
        let targetMicros = UInt64(max(0, slots[index].holdSeconds)) * 1_000_000
        if !announcedHalfway, targetMicros > 0, accruedMicros * 2 >= targetMicros {
            announcedHalfway = true
            cues.append(.repHalfway)
        }
        guard accruedMicros >= targetMicros else { return cues }
        return cues + endCurrentRep(.completed, at: t)
    }

    private mutating func countdownFinished(at t: TimeInterval) -> [RunnerCue] {
        switch phase {
        case .leadIn(let index):
            return arm(slot: index, at: t)
        case .resting(let index):
            let next = index + 1
            guard next < slots.count else {
                phase = .finished
                return [.sessionCompleted]
            }
            return enter(slot: next, at: t)
        default:
            return []
        }
    }

    // MARK: - Force samples (device clock)

    private mutating func receive(_ sample: ForceSample, at t: TimeInterval) -> [RunnerCue] {
        guard accept(sample) else { return [] }
        currentKg = sample.kg
        isBlind = linkIsDown
        defer { lastSample = sample }
        // Seen at last, also behind a pause.
        if releaseUnseen, let next = pending(in: phase), sample.kg < edgeLine(after: next - 1, at: t) {
            handOver(to: next)
        }

        switch phase {
        case .armed(let index):
            guard releaseUnseen else { return armedSample(sample, slot: index, at: t) }
            // The link is back and the edge is still loaded.
            return linkIsDown ? [] : holdLetGo(before: index)
        case .working(let index):
            return workingSample(sample, slot: index, at: t)
        case .releasing(let index):
            // The ONE place a sample starts a countdown, below the same line that held LET
            // GO, so "off the edge" means one thing for the whole gap.
            guard sample.kg < edgeLine(after: index, at: t) else { return [] }
            return leftEdge(after: index, at: t)
        default:
            // Samples outside a rep still update the live readout — the gauge is on
            // screen during rests — but must never move a clock.
            return []
        }
    }

    /// Accept or reject one sample at its notification boundary. Wrapping subtraction
    /// distinguishes a genuine UInt32 rollover (a small forward delta) from an older
    /// epoch (a delta in the backward half of the counter's range). Once a batch start
    /// is stale, every interior sample remains rejected even if its raw timestamp moves
    /// beyond the previous high-water mark.
    private mutating func accept(_ sample: ForceSample) -> Bool {
        if sample.isBatchStart {
            rejectingBatch = false
            if let highWaterMicros {
                let forward = sample.deviceMicros &- highWaterMicros
                if forward == 0 || forward >= 0x8000_0000 {
                    rejectingBatch = true
                }
            }
        }
        guard !rejectingBatch else { return false }
        highWaterMicros = sample.deviceMicros
        return true
    }

    private mutating func armedSample(_ sample: ForceSample, slot index: Int,
                                      at t: TimeInterval) -> [RunnerCue] {
        // INSIDE the gate, not merely above its floor: blowing through a band's ceiling
        // on the way up never banks the first tenth of a second at the wrong load.
        guard gate(for: slots[index]).admits(sample.kg) else {
            engagedSince = nil
            return []
        }
        if !engagesOnFirstReading {
            guard let since = engagedSince else {
                engagedSince = sample.deviceMicros
                return []
            }
            // Debounce measured in DEVICE time, not arrival time: a stalled UI thread
            // must not be able to satisfy it.
            guard UInt64(sample.deviceMicros &- since) >= Self.engageDebounceMicros else { return [] }
        }
        phase = .working(slot: index)
        noteStarted(slot: index)
        resetRepAccumulators()
        repStartedElapsedSeconds = recordedElapsed
        peakKg = sample.kg
        return [.repStarted]
    }

    private mutating func workingSample(_ sample: ForceSample, slot index: Int,
                                        at t: TimeInterval) -> [RunnerCue] {
        var cues: [RunnerCue] = []
        peakKg = max(peakKg, sample.kg)
        let slot = slots[index]
        let repGate = gate(for: slot)
        let targetMicros = UInt64(max(0, slot.holdSeconds)) * 1_000_000

        // Crossing the outer HOLD edge latches the stall. Samples in the hysteresis
        // dead band keep both the latch and its one-shot warning; only re-entering the
        // stricter ENGAGE range resumes accrual and arms the next warning.
        if mustReengage {
            guard repGate.admits(sample.kg) else {
                if !repGate.holds(sample.kg) {
                    isDropped = sample.kg < repGate.releaseLo
                    isOverTarget = !isDropped
                }
                return cues
            }
            mustReengage = false
            warnedThisDip = false
            isDropped = false
            isOverTarget = false
        }

        if repGate.holds(sample.kg) {
            warnedThisDip = false
            isDropped = false
            isOverTarget = false
            // Accrue ONLY from sample-timestamp deltas, never arrival time, which BLE
            // batching and UI hitches distort. How much one delta may bank depends on
            // which clock stamped it — see `creditableDelta`.
            if let previous = lastSample, !linkIsDown {
                let credited = creditableDelta(UInt64(sample.microsSince(previous)))
                if credited > 0 {
                    accruedMicros += credited
                    weightedKgMicros += sample.kg * Double(credited)
                }
            }
            heldSeconds = Double(accruedMicros) / 1_000_000
            if !announcedHalfway, targetMicros > 0, accruedMicros * 2 >= targetMicros {
                announcedHalfway = true
                cues.append(.repHalfway)
            }
            if accruedMicros >= targetMicros {
                return cues + endCurrentRep(.completed, at: t)
            }
            return cues
        }

        // Outside the gate: the clock stops and the rep STAYS ALIVE for as long as it
        // takes, whether you came off the edge or went over the range.
        mustReengage = true
        isDropped = sample.kg < repGate.releaseLo
        isOverTarget = !isDropped
        if !warnedThisDip {
            warnedThisDip = true
            // One cue for both, because it says the same thing — the clock stopped. WHICH
            // way you left the range is a job for the screen, which can use words.
            cues.append(.dropoutWarning)
        }
        return cues
    }

    /// How much of one sample-to-sample gap may be banked as hang time. Two clocks, two
    /// opposite rules.
    ///
    /// A DEVICE clock (the Progressor's) measures the gauge's own sampling, so at ~80 Hz a
    /// delta over 200 ms is a broken timeline (retransmission, restarted epoch, corrupt
    /// payload). It credits NOTHING; `lastSample` still advances so the next coherent
    /// delta resumes.
    ///
    /// A SYNTHETIC clock stamps readings with host uptime, so its deltas measure the
    /// RADIO. An 8 Hz scale is already 125 ms apart and one coalesced advertisement
    /// doubles that, so the 200 ms rule would under-count every hang. The gap is CLAMPED
    /// instead, as `holdTick` does: credit what the cap can account for, never the
    /// surplus — a two-second RF hole is a fact about the antenna, not the hand.
    ///
    /// KNOWN LIMITATION: on a gauge that packs several readings into one notification,
    /// `avgKg` is sampled at the NOTIFICATION rate. Interior readings share the batch's
    /// stamp, so their zero delta never reaches `weightedKgMicros`. `accruedMicros` (the
    /// next delta carries the whole interval) and `peakKg` (taken before this gate) stay
    /// exact. Weighting interior samples by a share of the batch delta is the fix once a
    /// real ForceBoard can be measured; guessing the spacing now would fabricate it.
    private func creditableDelta(_ delta: UInt64) -> UInt64 {
        guard let ceiling = creditedGapCeilingMicros else {
            return delta <= UInt64(Self.maxCreditableDeltaMicros) ? delta : 0
        }
        return min(delta, ceiling)
    }

    // MARK: - Link and pause

    private mutating func linkLost(at t: TimeInterval) -> [RunnerCue] {
        guard !linkIsDown else { return [] }
        linkIsDown = true
        isBlind = true
        currentKg = 0
        breakTimeline()
        // A rep waits for the gauge; LET GO does not. Waiting for a release nobody can
        // observe would strand the session with no clock and no way out but Skip. What the
        // edge holds is asked again when the link is back — see `releaseUnseen`.
        if case .releasing(let index) = phase {
            return [.connectionLost] + leftEdge(after: index, at: t)
        }
        if case .paused(before: .releasing(let index)) = phase {
            _ = leftEdge(after: index, at: pausedAt)
            phase = .paused(before: phase)
        }
        return [.connectionLost]
    }

    private mutating func linkRestored() -> [RunnerCue] {
        linkIsDown = false
        breakTimeline()
        return []
    }

    private mutating func pause(at t: TimeInterval) -> [RunnerCue] {
        switch phase {
        case .idle, .finished, .paused: return []
        default:
            pausedAt = t
            phase = .paused(before: phase)
            breakTimeline()
            return []
        }
    }

    private mutating func resume(at t: TimeInterval) -> [RunnerCue] {
        guard case .paused(let inner) = phase else { return [] }
        // Shift the countdown by however long we were away, so a pause costs no rest
        // and steals none either.
        if inner.isCountingDown { countdownEndsAt += t - pausedAt }
        leftRest?.endsAt += t - pausedAt
        rightRest?.endsAt += t - pausedAt
        phase = inner
        breakTimeline()
        return []
    }

    /// Forget the previous sample so no delta spans a gap: pause, resume, disconnect,
    /// reconnect, tare and a watchdog stream restart.
    private mutating func breakTimeline() {
        lastSample = nil
        highWaterMicros = nil
        rejectingBatch = false
        engagedSince = nil
        lastTickAt = nil
    }

    private mutating func resetRepAccumulators() {
        repStartedElapsedSeconds = nil
        accruedMicros = 0
        weightedKgMicros = 0
        peakKg = 0
        heldSeconds = 0
        engagedSince = nil
        lastTickAt = nil
        warnedThisDip = false
        mustReengage = false
        announcedHalfway = false
        isDropped = false
        isOverTarget = false
    }

    // MARK: - Readouts for the UI

    var currentSlot: RepSlot? {
        guard let index = phase.slotIndex, index < slots.count else { return nil }
        return slots[index]
    }

    /// The rep the SCREEN should describe — during a rest, the one you are about to do
    /// (Nuri, 2026-08-04). Resting is preparation; the rep behind you is the one thing
    /// you do not need. `.releasing` does NOT look forward: you are still on the edge,
    /// and swapping the grip under a hand that has not let go describes nothing real.
    var displaySlot: RepSlot? {
        if case .resting = unpaused, let index = pending(in: phase), index < slots.count {
            return slots[index]
        }
        return currentSlot
    }

    /// Whether the running rest is a SET BREAK. Keyed to the slot just finished: it
    /// describes the rest itself, so it keeps looking back while the rest look forward
    /// (`isLastOfSet` on `displaySlot` would say "set break" before a set's last rep).
    var isSetBreak: Bool {
        guard case .resting(let index) = unpaused, index < slots.count else { return false }
        return slots[index].isLastOfSet
    }

    /// Whether the running rest leads into a DIFFERENT grip (Nuri, 2026-08-19: easy to
    /// miss while you shake out). Compared against the slot that OWNS the rest, since
    /// `displaySlot` has already swapped forward and would compare a slot with itself.
    /// `.releasing` is excluded: the warning belongs to the rest that follows. Whole
    /// specs, because an edge change alone moves your hand.
    var nextGripDiffers: Bool {
        guard case .resting(let index) = unpaused, index < slots.count,
              let next = pending(in: phase) else { return false }
        return slots[next].grip != slots[index].grip
    }

    /// Persists from the first display of a changed grip through its first pull,
    /// compared against recorded results so a skipped set counts. A hand swap or a
    /// repeated identical GripSpec is not a change.
    var newGripID: String? {
        guard let slot = displaySlot, let previous = results.last,
              slot.grip != previous.grip else { return nil }
        return slot.id
    }

    /// Advance notice only when no rest or lead-in will introduce the next grip.
    /// The current instruction remains current until the engine actually advances.
    var upcomingGrip: GripSpec? {
        guard case .working(let index) = unpaused, index + 1 < slots.count,
              slots[index + 1].leadInBefore == 0, slots[index].grip != slots[index + 1].grip else { return nil }
        let left = Double(slots[index].holdSeconds) - heldSeconds
        guard left <= 3, owedGap(after: index, at: (phase.isPaused ? pausedAt : lastEventAt) + left).seconds == 0
        else { return nil }
        return slots[index + 1].grip
    }

    /// The phase without its `.paused` wrapper: a paused rest is still a rest on screen.
    private var unpaused: RunnerPhase {
        if case .paused(let inner) = phase { return inner }
        return phase
    }

    /// 0…1 through the current rep's hold, for the measured runner's progress bar. The
    /// timer-only dial deliberately uses `phaseRemainingFraction` instead: lead-in and
    /// rest have no held seconds to report.
    var repProgress: Double {
        guard let slot = currentSlot, slot.holdSeconds > 0 else { return 0 }
        return min(1, heldSeconds / Double(slot.holdSeconds))
    }

    /// Whole seconds left on whatever is counting down, for the big numeral.
    ///
    /// A paused phase reads against `pausedAt`: the deadline shifts only on resume, so
    /// the current time would keep draining a paused rest behind the pause button.
    func secondsRemaining(at t: TimeInterval) -> Int? {
        let phaseToRead: RunnerPhase
        let clock: TimeInterval
        if case .paused = phase {
            phaseToRead = unpaused
            clock = pausedAt
        } else {
            phaseToRead = phase
            clock = t
        }
        guard phaseToRead.isCountingDown else { return nil }
        return countdownSeconds(at: clock) + restLeadIn
    }

    /// Unrounded wall-clock time for a system countdown, rather than the numeral's
    /// ceiling. Using the displayed integer would extend a Live Activity deadline.
    func countdownRemainingInterval(at t: TimeInterval) -> TimeInterval? {
        guard unpaused.isCountingDown else { return nil }
        return countdownLeft(at: t) + Double(restLeadIn)
    }

    /// The lead-in that follows the running rest, which only a set break has. A set break
    /// counts down to the next set, so every reading of its clock adds this: a 60 s break
    /// with a 10 s lead-in reads 60 down to 11, and the lead-in carries on from 10.
    private var restLeadIn: Int {
        guard case .resting = unpaused, let next = pending(in: phase) else { return 0 }
        return slots[next].leadInBefore
    }

    /// How long the running countdown is in all, for a bar's full length and for choosing the
    /// rest layout. A set break and the lead-in inside it are ONE countdown: 60 for a 60 s
    /// break with a 5 s lead-in, unchanged from the break into that lead-in, and 5 for a 3 s
    /// break whose lead-in swallowed it. nil while nothing counts down.
    var countdownTotalSeconds: Int? { countdownTotal.map { Int(saturating: $0.rounded(.up)) } }

    private var countdownTotal: TimeInterval? {
        switch unpaused {
        case .resting:
            return gapSeconds + TimeInterval(restLeadIn)
        case .leadIn(let index):
            return TimeInterval(slots[index].leadInBefore) + (isBreakLeadIn ? gapSeconds : 0)
        default:
            return nil
        }
    }

    /// Unrounded seconds left on the running countdown alone, without the lead-in after it.
    private func countdownLeft(at t: TimeInterval) -> TimeInterval {
        let clock = phase.isPaused ? pausedAt : t
        return max(0, min(countdownDuration, countdownEndsAt - clock))
    }

    private func countdownSeconds(at clock: TimeInterval) -> Int {
        let remaining = countdownEndsAt - clock
        guard remaining > 0 else { return 0 }
        // Adding a duration to uptime, then subtracting uptime, can leave 30 seconds
        // as 30.00000000000003. Snap only errors at the clock's floating-point
        // resolution; real fractional seconds must still round up. Never snap a
        // positive interval to zero: finishing remains gated by the actual deadline.
        let nearest = remaining.rounded()
        let tolerance = 2 * max(countdownEndsAt.ulp, clock.ulp)
        if nearest >= 1, abs(remaining - nearest) <= tolerance {
            return Int(nearest)
        }
        return Int(saturating: ceil(remaining))
    }

    /// The fraction of the CURRENT phase remaining, 1…0 as its clock runs down. A set break
    /// and its lead-in share one length (`countdownTotalSeconds`), so the fraction runs on
    /// from one into the other.
    ///
    /// `repProgress` is hold-only, zero through lead-in and rest; timer-only needs one
    /// dial filled in all three live phases. `RunnerSession` gates this to `timerOnly`
    /// so measured sessions do not publish a continuous value per force sample.
    func phaseRemainingFraction(at t: TimeInterval) -> Double? {
        switch unpaused {
        case .leadIn, .resting:
            guard let total = countdownTotal, total > 0 else { return nil }
            return max(0, min(1, (countdownLeft(at: t) + Double(restLeadIn)) / total))
        case .working(let index):
            guard timerOnly, index < slots.count, slots[index].holdSeconds > 0 else {
                return nil
            }
            return max(0, min(1,
                              1 - heldSeconds / Double(slots[index].holdSeconds)))
        default:
            return nil
        }
    }

    /// Reps closed out of reps planned — the "12 of 36" line.
    var completedRepCount: Int { results.count }
    var plannedRepCount: Int { slots.count }

    /// 1-based set position, for "SET 2 OF 6". Reads `displaySlot`, so a set break names
    /// the set you are about to start, in the same forward tense as the grip line.
    /// Before the start it is the first set, like `repInSet`.
    var setNumber: Int? { countedSlot.map { $0.setIndex + 1 } }
    /// STORED, not computed: `RunnerSession.publish()` reads it on EVERY sample, where
    /// recomputing it cost ~96,000 map-and-Set passes a session.
    let setCount: Int
    /// 1-based rep position within the current set.
    var repNumberInSet: Int? { displaySlot.map { $0.repIndex + 1 } }
    var repsInCurrentSet: Int? {
        guard let slot = displaySlot else { return nil }
        return PlanMath.repCount(plan.sets[slot.setIndex], mode: plan.handMode)
    }

    /// The pull the SET and REP counters stand on: `displaySlot`, like the hand and the grip,
    /// and before the start the first one, which is what the climber is getting ready for.
    /// nil when the session is over.
    private var countedSlot: RepSlot? {
        displaySlot ?? (phase == .idle ? slots.first : nil)
    }

    /// The rep to show as "REP 3/6", counted the way "per side" is typed.
    var repInSet: RepInSet? {
        guard let slot = countedSlot else { return nil }
        let perSide = plan.sets[slot.setIndex].repsPerSide
        return switch plan.handMode {
        case .alternateEachRep, .alternateRounds: RepInSet(number: slot.repIndex / 2 + 1, count: perSide)
        case .alternateEachSet, .bothHands: RepInSet(number: slot.repIndex % perSide + 1, count: perSide)
        }
    }

    /// Whether the running lead-in was absorbed by the set break before it, also while
    /// paused. False for the session's first lead-in, after Skip set, and where the routine
    /// has no break to absorb it: those are countdowns of their own and start full.
    var isBreakLeadIn: Bool {
        guard case .leadIn(let index) = unpaused else { return false }
        return index > 0 && (plan.setBreakSeconds > 0 || gapSeconds > 0) && !restIsWaived
    }

    // MARK: - Two hands (`HandMode.alternateRounds`)

    /// Whether the running gap is no longer than it takes to swap hands. Only a session without
    /// a gauge has it (`PlanMath.handSwitchSeconds`).
    var isHandSwitch: Bool {
        guard case .resting = unpaused else { return false }
        return gapIsSwitch
    }

    /// How rested a hand is, 0…1, for the two-hands view: full on the edge, empty the moment it
    /// lets go, full again once its own rest is over. nil ONLY when the routine does not use
    /// this mode (and for `.both`, which is not a hand). A paused session reads against the
    /// pause time. By phase, never by force: a hand still gripping when its rest starts rests.
    func handRecovery(_ side: Side, at t: TimeInterval) -> Double? {
        guard plan.handMode == .alternateRounds, side != .both else { return nil }
        guard !isOnEdge(side), let rest = side == .left ? leftRest : rightRest, rest.seconds > 0 else { return 1 }
        let left = rest.endsAt - (phase.isPaused ? pausedAt : t)
        return max(0, min(1, 1 - left / rest.seconds))
    }

    /// The grip to draw on a hand: the one it is holding while it is on the edge or at
    /// LET GO, otherwise the one its next unrecorded pull uses, or the last one it held when
    /// none is left. nil ONLY when the routine does not use this mode.
    func handGrip(_ side: Side) -> GripSpec? {
        guard plan.handMode == .alternateRounds, side != .both else { return nil }
        if isOnEdge(side), let edgeSlot { return slots[edgeSlot].grip }
        if let index = nextPull(of: side) ?? lastStarted(side) { return slots[index].grip }
        // Every one of its pulls was skipped, so it held nothing.
        return slots.last { $0.side == side }?.grip
    }

    /// The hand whose pull is running, slipped or at LET GO. After Skip pull at LET GO the
    /// phase has moved on to the skipped pull, but the hand has not: hence `edgeSlot`.
    var handOnEdge: Side? {
        switch unpaused {
        case .working, .releasing: edgeSlot.map { slots[$0].side }
        default: nil
        }
    }

    private func isOnEdge(_ side: Side) -> Bool { handOnEdge == side }

    /// The first pull of a hand that is not recorded yet. `results` is in slot order.
    private func nextPull(of side: Side) -> Int? {
        guard !isFinished else { return nil }
        return slots.indices.dropFirst(results.count).first { slots[$0].side == side }
    }

    private func lastStarted(_ side: Side) -> Int? {
        side == .left ? lastStartedLeft : lastStartedRight
    }

    var isFinished: Bool { phase == .finished }
    /// A batch is being rejected fail-closed (it began at or behind the high-water mark).
    /// RunnerSession mirrors this for the explicitly armed foreground recovery.
    var isRejectingStaleBatches: Bool { rejectingBatch }
    /// Any rep actually held — what decides whether a log is worth writing.
    var didAnyWork: Bool { results.contains { $0.heldSeconds > 0 } }
}
