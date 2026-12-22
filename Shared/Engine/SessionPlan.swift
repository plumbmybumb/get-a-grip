// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation

// The routine, as value types: what the runner executes, the builder edits and a log
// freezes — one vocabulary, no DTO layer. The MODEL says rep, the UI says pull; one rep
// IS one pull, and nothing counts halves.

// MARK: - Sides

enum Side: String, Codable, Hashable, Sendable, CaseIterable {
    case left, right, both

    var other: Side {
        switch self {
        case .left:  .right
        case .right: .left
        case .both:  .both
        }
    }

    var name: String {
        switch self {
        case .left:  String(localized: "Left")
        case .right: String(localized: "Right")
        case .both:  String(localized: "Both")
        }
    }

    /// Caps: read at arm's length, mid-set, by eyes on a fingerboard.
    var prompt: String {
        switch self {
        case .left:  String(localized: "LEFT")
        case .right: String(localized: "RIGHT")
        case .both:  String(localized: "BOTH")
        }
    }

    /// The hand a routine STARTS on, read from a raw. `both` is not a hand to start on
    /// and an unknown raw is a newer build's idea, so both read as nil — "no readable
    /// choice" — and `startingHand(fallback:)` turns that into the default, left.
    static func startingHand(from raw: String) -> Side? {
        switch Side(rawValue: raw) {
        case .left?:  .left
        case .right?: .right
        default:      nil
        }
    }

    static func startingHand(fallback raw: String) -> Side {
        startingHand(from: raw) ?? .left
    }
}

/// How a set is shared between hands.
enum HandMode: String, Codable, Hashable, Sendable, CaseIterable {
    case alternateEachRep      // L R L R … one pull at a time
    /// L R L R as well, but the typed rest belongs to each HAND: it starts when that hand lets
    /// go and runs through the other hand's pull. A rep is one pull on each.
    case alternateRounds
    case alternateEachSet      // all of one side, then all of the other, WITHIN a set
    case bothHands             // one pull, both hands

    /// How many sides a set covers. `repsPerSide × this` is its real rep count, and
    /// `PlanMath.repCount` is the only place that multiplication is allowed to happen.
    var sideCount: Int {
        switch self {
        case .alternateEachRep, .alternateRounds, .alternateEachSet: 2
        case .bothHands: 1
        }
    }

    /// Every set starts here — alternation RESETS at each set boundary, so an odd rep
    /// count never starts the next set on the wrong hand. WHICH hand is the routine's
    /// (`SessionPlan.startingHand`); a `.both` passed in reads as the default, left.
    func startSide(startingHand: Side) -> Side {
        switch self {
        case .alternateEachRep, .alternateRounds, .alternateEachSet:
            startingHand == .right ? .right : .left
        case .bothHands: .both
        }
    }

    var name: String {
        switch self {
        case .alternateEachRep: String(localized: "Alternate each pull")
        case .alternateRounds:  String(localized: "Alternate, rest per hand")
        case .alternateEachSet: String(localized: "One hand at a time")
        case .bothHands:        String(localized: "Both hands")
        }
    }

    var explainer: String {
        switch self {
        case .alternateEachRep: String(localized: "Hands swap every pull.")
        case .alternateRounds:  String(localized: "Each hand gets its own rest.")
        case .alternateEachSet: String(localized: "All pulls on one hand, then the other, in each set.")
        case .bothHands:        String(localized: "Both hands pull together.")
        }
    }

    /// The choices the HANDS control offers. Where the rest falls is a separate question,
    /// asked on the rest row, so `alternateRounds` is not a fourth choice here.
    static let pickerCases: [HandMode] = [.alternateEachRep, .alternateEachSet, .bothHands]

    /// Which of `pickerCases` this mode shows as: rounds is a way of alternating.
    var pickerChoice: HandMode { self == .alternateRounds ? .alternateEachRep : self }

    /// The decode door: a newer build's unknown mode becomes the default rather than
    /// throwing, while `SessionTemplate.handModeRaw` keeps the original verbatim.
    init(fallback raw: String) {
        self = HandMode(rawValue: raw) ?? .alternateEachRep
    }
}

// MARK: - What a percentage is OF

/// **What a target PERCENTAGE is a percentage of** (2026-10-31, support request): the
/// grip's max, as always, or its CRITICAL FORCE — the aerobic protocols prescribe
/// submaximal work as a fraction of CF, and CF is roughly 40 % of max, so "80 %" means two
/// very different loads depending on this one word.
///
/// Stored as a RAW string (`SetPlan.targetBasisRaw`, `SessionPlan.targetBasisRaw`, JSON key
/// `targetBasis`) so a basis written by a newer build survives a round-trip through this
/// one verbatim. A raw this build cannot read — and an absent key — reads as `.max`, the
/// meaning every routine had before the field existed. Resolution lives in
/// `PlanMath.referenceKg`; the spec is `docs/TARGET_BASIS.md`.
enum TargetBasis: String, Codable, Hashable, Sendable, CaseIterable {
    case max
    case criticalForce

    /// nil, empty and unknown all read as `.max`.
    init(fallback raw: String?) {
        self = raw.flatMap(TargetBasis.init(rawValue:)) ?? .max
    }
}

// MARK: - One row of the routine

struct SetPlan: Identifiable, Hashable, Sendable, Codable {
    /// Editor identity, not content identity. Two sets can be byte-identical and still
    /// be distinct rows — Nuri's protocol repeats front-2 at a different position.
    var id: UUID = UUID()
    var grip: GripSpec = GripSpec()
    /// Reps PER SIDE — the unit Nuri actually speaks ("6 reps each side"). The real
    /// count is this × `HandMode.sideCount`; the property NAME is the whole defence
    /// against the silent factor of two.
    var repsPerSide: Int = 6
    /// nil == follow the routine's rhythm. The prefill leaves every one of these nil,
    /// which is what makes "change every rest to 25 s" a single edit.
    var holdSeconds: Int? = nil
    var restSeconds: Int? = nil
    var targetLoKg: Double? = nil
    var targetHiKg: Double? = nil
    /// This set's own percentage-of-max band. nil == follow the routine's, which is what
    /// makes "everything at 17–22 %" a single edit. Only consulted when the set carries
    /// no explicit kg band — see `PlanMath.targetBand(_:in:maxKg:)` for the precedence.
    var targetLoPercent: Double? = nil
    var targetHiPercent: Double? = nil
    /// WHICH max this set's own percentage is of: nil is the PEAK (every routine written
    /// before timed maxes), otherwise a timed max of this many seconds — "90 % of your
    /// 10 s max". Belongs to the percentage, so it is read only alongside this set's own
    /// band; an inheriting set uses the routine's. Chosen explicitly, never derived from
    /// the hold: changing a hang from 10 s to 12 s must not silently point the set at a
    /// different (possibly unmeasured) max.
    var targetMaxSeconds: Int? = nil
    /// WHAT this set's own percentage is of, as a raw `TargetBasis` (JSON key
    /// `targetBasis`). nil — never written — is `.max`. Belongs to the percentage exactly
    /// like `targetMaxSeconds`: read only alongside this set's own band, an inheriting set
    /// uses the routine's (`PlanMath.targetBasis`). Raw so a newer build's basis survives.
    var targetBasisRaw: String? = nil

    /// Decode clamps. `repsRange` starts at 0 because a zero-rep set is representable
    /// (and dropped by `SessionPlan.executable`); the UI floor is 1.
    // A practical storage bound while the runner records individual pulls, including
    // skipped pulls. Keep the editor tied to this same range so saving never reduces
    // a count the user was allowed to enter.
    static let repsRange = 0...100
    // Match the hold dial: positive whole seconds, including short 1–2 s pulls.
    static let holdRange = 1...120
    static let restRange = 0...600
    /// 1 %…100 %: a max-effort routine is legitimate to author, and a 0 % target is a
    /// target of nothing.
    static let percentRange = 0.01...1.0
    /// A typed kilogram target as STORED. Not the editor's range — that one grows with
    /// the band and the strongest max on file — but a ceiling no hand reaches, the same
    /// order as the gauges' own plausibility bounds. It exists because these two fields
    /// were the only numbers in a routine the decoder took on trust: a share link carrying
    /// `1e30` read as a 2e28-fold intensity against any max on file, and the card that
    /// speaks that percentage trapped converting it. Every other consumer divides by,
    /// multiplies by or formats this number; a bound here is a bound everywhere.
    static let kgRange = 0.0...1000.0

    /// One decoded kilogram endpoint: absent stays absent, a non-finite value carries
    /// nothing, and anything else lands inside `kgRange`. Applied on EVERY decode, stored
    /// blobs included, so a routine saved before the bound existed heals on its next read.
    static func kilograms(_ raw: Double?) -> Double? {
        guard let raw, raw.isFinite else { return nil }
        return kgRange.clamping(raw)
    }

    var overridesTiming: Bool { holdSeconds != nil || restSeconds != nil }

    /// An explicit band ON THIS SET, of either kind — NOT "this set will show a target",
    /// which also depends on the routine's band and on a max existing for the grip.
    var hasTarget: Bool { targetLoKg != nil || targetHiKg != nil }
    var hasPercentTarget: Bool { targetLoPercent != nil || targetHiPercent != nil }

    /// This set's own basis, read through the raw. Setting it ALWAYS writes the raw — once
    /// chosen, `max` is encoded too; only a set nobody chose for stays keyless.
    var targetBasis: TargetBasis {
        get { TargetBasis(fallback: targetBasisRaw) }
        set { targetBasisRaw = newValue.rawValue }
    }

    /// Normalized on the way out, so an upside-down band is never returned. One endpoint
    /// alone is a degenerate range — a target line, which is what one endpoint means.
    var targetBand: ClosedRange<Double>? { Self.band(lo: targetLoKg, hi: targetHiKg) }

    /// This set's own percentage band, ignoring the routine's.
    var targetPercentBand: ClosedRange<Double>? {
        Self.band(lo: targetLoPercent, hi: targetHiPercent)
    }

    /// A timed-max length as stored: positive and within the hold range, else nil (the
    /// peak). An unreadable or zero value reads as the peak, the meaning every routine
    /// had before the field existed.
    static func maxSeconds(_ raw: Int?) -> Int? {
        guard let raw, raw > 0 else { return nil }
        return holdRange.clamping(raw)
    }

    /// The one place two optional endpoints become a range, shared with `SessionPlan` so
    /// kg bands and percentage bands cannot normalize differently.
    static func band(lo: Double?, hi: Double?) -> ClosedRange<Double>? {
        switch (lo, hi) {
        case (.some(let lo), .some(let hi)): return Swift.min(lo, hi)...Swift.max(lo, hi)
        case (.some(let lo), .none):         return lo...lo
        case (.none, .some(let hi)):         return hi...hi
        case (.none, .none):                 return nil
        }
    }

    /// FROZEN — see `SessionPlan.CodingKeys`. Additive only, with ONE deliberate removal:
    /// `note` (2026-10-04, Nuri — a per-set note nobody could edit). Blobs and share codes
    /// that still carry it decode as before; the key is simply ignored.
    enum CodingKeys: String, CodingKey {
        case id, grip, repsPerSide, holdSeconds, restSeconds, targetLoKg, targetHiKg
        case targetLoPercent, targetHiPercent
        case targetMaxSeconds
        case targetBasisRaw = "targetBasis"
    }
}

// In an extension so the memberwise `SetPlan(grip:repsPerSide:)` survives — declaring
// `init(from:)` in the body would delete it, and the prefill is memberwise.
extension SetPlan {
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.id = c.value(.id, or: UUID())
        self.grip = c.value(.grip, or: GripSpec())
        self.repsPerSide = Self.repsRange.clamping(c.value(.repsPerSide, or: 6))
        let hold: Int? = c.optional(.holdSeconds)
        let rest: Int? = c.optional(.restSeconds)
        self.holdSeconds = hold.map { Self.holdRange.clamping($0) }
        self.restSeconds = rest.map { Self.restRange.clamping($0) }
        self.targetLoKg = Self.kilograms(c.optional(.targetLoKg))
        self.targetHiKg = Self.kilograms(c.optional(.targetHiKg))
        self.targetLoPercent = c.optional(.targetLoPercent).map { Self.percentRange.clamping($0) }
        self.targetHiPercent = c.optional(.targetHiPercent).map { Self.percentRange.clamping($0) }
        self.targetMaxSeconds = Self.maxSeconds(c.optional(.targetMaxSeconds))
        self.targetBasisRaw = Self.basisRaw(c.optional(.targetBasisRaw))
    }

    /// A stored basis raw: kept VERBATIM (a newer build's value must survive), except that
    /// an empty string carries nothing and reads as absent.
    static func basisRaw(_ raw: String?) -> String? {
        guard let raw, !raw.isEmpty else { return nil }
        return raw
    }
}

// MARK: - The routine

/// What the runner executes and a log freezes. Carries NO scheduling: reminders and
/// sessions-a-day are arranged by a person, not done by a session.
struct SessionPlan: Hashable, Sendable, Codable {
    var name: String = String(localized: "Daily no-hangs")
    var sets: [SetPlan] = []
    var handMode: HandMode = .alternateEachRep
    /// Which hand the first pull of every set is on under either alternating mode
    /// (Nuri, 2026-09-18). Left by default, as every older routine was. Never `.both`:
    /// the decoder reads that, and any unknown raw, as left.
    var startingHand: Side = .left
    /// RHYTHM — the routine-level defaults every set inherits unless it overrides.
    var holdSeconds: Int = 10
    var restSeconds: Int = 20
    var setBreakSeconds: Int = 60
    /// "Get ready" before the FIRST rep of each set, not before every rep. A NEW routine
    /// starts at 0 (Nuri, 2026-10-04); a stored blob missing the key still reads as the
    /// 5 s it ran with when it was written (decoder below).
    var leadInSeconds: Int = 0
    /// Engagement DETECTOR, not intensity: "you have taken the load". One value because
    /// ~2 kg sits below every set's working load; intensity lives in the target band.
    var thresholdKg: Double = 2.0
    /// Hold the rest countdown until you are actually OFF the edge. Default ON, even for
    /// older routines: starting the clock when the hold completes charges the rest for
    /// the seconds it takes to stand down, so a 20 s rest was never 20 s. Off is still
    /// honest — a fixed cadence you pace yourself to.
    var waitForReleaseBeforeRest: Bool = true

    /// Whether leaving the TARGET BAND stops the rep clock. Default ON, the rule the band
    /// exists to enforce. Off is for training by feel or against a stale max: the band
    /// still draws as a lane and the clock runs whenever you are ENGAGED. It never
    /// loosens the engagement threshold — letting go still stops the rep.
    var pausesOutsideTargetBand: Bool = true
    /// Whether the band's CEILING referees too, when it referees at all. Default ON. Off
    /// is "pause only below the range" (GitHub issue, 2026-10-01): an overshoot counts.
    /// Its own key rather than a rewrite of the one above, so an older build reading a
    /// routine set to "below" keeps BOTH edges — stricter, never looser. Read through
    /// `targetBandGate`, never on its own.
    var pausesAboveTargetBand: Bool = true

    /// TARGET LOAD as a fraction of your max on whichever grip a set uses, inherited like
    /// `holdSeconds`. A percentage because the prescription IS a fraction, so ONE band is
    /// the right load on every grip at once; kilograms would freeze one day's arithmetic
    /// and go stale the next time a max is recorded.
    var targetLoPercent: Double? = nil
    var targetHiPercent: Double? = nil
    /// The routine's target in KILOGRAMS (2026-12-22): one typed load for every set without
    /// a target of its own, the same on each hand. It outranks the routine's percentage and
    /// no max is needed. NOT a SwiftData column: `RoutineDraft.normalized` demotes it onto
    /// the sets, where every older build already reads kilograms.
    var targetLoKg: Double? = nil
    var targetHiKg: Double? = nil
    /// Which max the routine's percentage is of — see `SetPlan.targetMaxSeconds`. NOT a
    /// SwiftData column: `RoutineDraft.normalized` demotes the routine band onto the sets
    /// (this with it) before every save, so it lives only in a draft and a share code.
    var targetMaxSeconds: Int? = nil
    /// What the routine's percentage is of — see `SetPlan.targetBasisRaw`. Demoted onto
    /// the sets with the band by `RoutineDraft.normalized`, like `targetMaxSeconds`, so it
    /// is NOT a SwiftData column: it lives only in a draft and a share code, and
    /// `normalized` is the one guarantee that it never reaches a stored routine.
    var targetBasisRaw: String? = nil

    var targetBasis: TargetBasis {
        get { TargetBasis(fallback: targetBasisRaw) }
        set { targetBasisRaw = newValue.rawValue }
    }

    /// nil when no band is set. Normalized the same way `SetPlan.targetBand` is — one
    /// endpoint alone is a LINE, which is what one endpoint means.
    var targetPercentBand: ClosedRange<Double>? {
        SetPlan.band(lo: targetLoPercent, hi: targetHiPercent)
    }

    /// The routine's kilograms, normalized like `targetPercentBand`.
    var targetBand: ClosedRange<Double>? { SetPlan.band(lo: targetLoKg, hi: targetHiKg) }

    /// Shared with the editor so typed values survive persistence and sharing.
    static let setBreakRange = 0...900
    // Preserve legacy sub-0.5 kg thresholds while accepting the editor's full upper limit.
    static let thresholdRange = 0.1...30.0

    /// Sets that will actually run. Everything in `PlanMath` operates on this, and the
    /// runner freezes THIS, so `RepSummary.setIndex` is unambiguous forever after.
    var executable: SessionPlan {
        var out = self
        out.sets = sets.filter { $0.repsPerSide > 0 }
        return out
    }

    /// FROZEN — names already in every routine blob ever written. ADDITIVE only: a new
    /// case is fine (older blobs simply lack the key and take the decoder's default), a
    /// renamed or removed one silently drops a field on every routine on disk.
    enum CodingKeys: String, CodingKey {
        case name, sets, handMode, holdSeconds, restSeconds, setBreakSeconds, leadInSeconds, thresholdKg
        case waitForReleaseBeforeRest
        case targetLoPercent, targetHiPercent
        case pausesOutsideTargetBand
        case startingHand
        case targetMaxSeconds
        case pausesAboveTargetBand
        case targetBasisRaw = "targetBasis"
        case targetLoKg, targetHiKg
    }

    /// Which edges of the target band stop the rep clock — the two stored flags as the one
    /// three-way choice the builder offers.
    var targetBandGate: TargetBandGate {
        get {
            guard pausesOutsideTargetBand else { return .off }
            return pausesAboveTargetBand ? .outside : .below
        }
        set {
            pausesOutsideTargetBand = newValue != .off
            pausesAboveTargetBand = newValue != .below
        }
    }
}

/// Which edges of a rep's target band stop its clock. Letting go stops it in every case:
/// that is about whether you pull, not in which range.
enum TargetBandGate: String, CaseIterable, Sendable {
    /// Below reads RE-GRIP, above reads EASE OFF. The default, and the rule the band
    /// exists to enforce.
    case outside
    /// The floor only: an overshoot banks.
    case below
    /// The band is drawn and never referees.
    case off
}

extension SessionPlan {
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.name = c.value(.name, or: String(localized: "Daily no-hangs"))
        self.sets = c.value(.sets, or: [])
        // Falling back is SAFE only because this blob is a write-once WorkoutLog's;
        // the LIVE routine keeps its raw mode in SessionTemplate.handModeRaw.
        self.handMode = HandMode(fallback: c.value(.handMode, or: HandMode.alternateEachRep.rawValue))
        // Left for every blob written before the field existed, and for a raw this build
        // does not know — `both` included, which is not a hand to start on.
        self.startingHand = Side.startingHand(fallback: c.value(.startingHand, or: Side.left.rawValue))
        self.holdSeconds = SetPlan.holdRange.clamping(c.value(.holdSeconds, or: 10))
        self.restSeconds = SetPlan.restRange.clamping(c.value(.restSeconds, or: 20))
        self.setBreakSeconds = Self.setBreakRange.clamping(c.value(.setBreakSeconds, or: 60))
        self.leadInSeconds = (0...60).clamping(c.value(.leadInSeconds, or: 5))
        // A zero threshold would read as "engaged" against sensor noise and start the
        // clock before the user touched the edge.
        self.thresholdKg = Self.thresholdRange.clamping(c.value(.thresholdKg, or: 2.0))
        // Absent key → true, so an existing routine GAINS the behaviour (see the property).
        self.waitForReleaseBeforeRest = c.value(.waitForReleaseBeforeRest, or: true)
        // Absent key → true: older routines keep the behaviour they were authored under.
        self.pausesOutsideTargetBand = c.value(.pausesOutsideTargetBand, or: true)
        self.pausesAboveTargetBand = c.value(.pausesAboveTargetBand, or: true)
        self.targetLoPercent = c.optional(.targetLoPercent).map { SetPlan.percentRange.clamping($0) }
        self.targetHiPercent = c.optional(.targetHiPercent).map { SetPlan.percentRange.clamping($0) }
        self.targetMaxSeconds = SetPlan.maxSeconds(c.optional(.targetMaxSeconds))
        self.targetBasisRaw = SetPlan.basisRaw(c.optional(.targetBasisRaw))
        self.targetLoKg = SetPlan.kilograms(c.optional(.targetLoKg))
        self.targetHiKg = SetPlan.kilograms(c.optional(.targetHiKg))
    }
}

// MARK: - Reminders

/// A daily reminder slot. NO UUID, on purpose: identity IS the time, so two reminders
/// at 08:00 are unrepresentable and the notification identifier can be content-keyed —
/// editing 08:00 → 09:00 replaces the pending request in place instead of leaking one.
struct ReminderTime: Hashable, Comparable, Sendable, Identifiable, Codable {
    var minutesFromMidnight: Int {
        didSet { minutesFromMidnight = Self.range.clamping(minutesFromMidnight) }
    }

    static let range = 0...1439

    init(minutesFromMidnight: Int) {
        // didSet does not run during init, so the clamp is repeated here rather than
        // assumed.
        self.minutesFromMidnight = Self.range.clamping(minutesFromMidnight)
    }

    init(hour: Int, minute: Int) {
        self.init(minutesFromMidnight: hour * 60 + minute)
    }

    var hour: Int { minutesFromMidnight / 60 }
    var minute: Int { minutesFromMidnight % 60 }
    var id: Int { minutesFromMidnight }

    /// "r0480" — readable in a log AND content-keyed, so the identifier for 08:00 is
    /// the same on both of the user's devices without anything being synced.
    var slot: String { "r" + String(format: "%04d", minutesFromMidnight) }

    /// Locale-correct — 08:00 or 8:00 AM, never hand-assembled. Built on a fixed
    /// mid-January date so a DST transition can never shift the hour being displayed.
    func displayText(calendar: Calendar = .current) -> String {
        var comps = DateComponents()
        comps.year = 2001
        comps.month = 1
        comps.day = 15
        comps.hour = hour
        comps.minute = minute
        let date = calendar.date(from: comps) ?? Date(timeIntervalSince1970: 0)
        return date.formatted(date: .omitted, time: .shortened)
    }

    /// Hour and minute only — a repeating daily trigger, never a dated one.
    var dateComponents: DateComponents { DateComponents(hour: hour, minute: minute) }

    /// Minutes since the TRAINING day began (`DayStamp.rolloverHour`) — the order a
    /// day's slots are lived in. A 01:00 slot is the last of the evening before, not the
    /// first of the morning, so it sorts after 23:00. The reminder planner's suppression
    /// and Today's "calling" routine both order by this; ordered by the calendar instead,
    /// the two disagree between midnight and the rollover.
    var trainingDayOrder: Int { Self.trainingDayOrder(minutesFromMidnight) }

    /// The same order for a bare minutes-from-midnight value, such as the clock's.
    static func trainingDayOrder(_ minutesFromMidnight: Int) -> Int {
        let rollover = DayStamp.rolloverHour * 60
        return (minutesFromMidnight - rollover + 1440) % 1440
    }

    /// The ladder new slots are filled from, in order: morning, evening, then the two
    /// in-between times someone training four times a day actually uses.
    static let defaults: [ReminderTime] = [
        ReminderTime(hour: 8, minute: 0),
        ReminderTime(hour: 19, minute: 0),
        ReminderTime(hour: 12, minute: 30),
        ReminderTime(hour: 21, minute: 30),
    ]

    static func < (lhs: ReminderTime, rhs: ReminderTime) -> Bool {
        lhs.minutesFromMidnight < rhs.minutesFromMidnight
    }
}

// Codable is SINGLE-VALUE over `minutesFromMidnight`, and decodes through the clamping
// initializer so a bad number cannot become a notification at hour 47.
extension ReminderTime {
    init(from decoder: Decoder) throws {
        self.init(minutesFromMidnight: try decoder.singleValueContainer().decode(Int.self))
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.singleValueContainer()
        try c.encode(minutesFromMidnight)
    }
}

// MARK: - The draft

/// The editor's working copy — the ONE type that new, prefilled and edited routines
/// all produce, so no create path drifts from an edit path.
struct RoutineDraft: Hashable, Sendable, Codable {
    /// nil = this routine does not exist yet.
    var templateID: UUID? = nil
    var plan: SessionPlan = SessionPlan()
    var sessionsPerDay: Int = 2
    var reminders: [ReminderTime] = Array(ReminderTime.defaults.prefix(2))
    /// Times removed by lowering `sessionsPerDay`, kept so raising it again restores
    /// the user's own 19:00 rather than a default.
    var parkedReminders: [ReminderTime] = []
    var remindersEnabled: Bool = true
    /// A WHENEVER routine (Nuri, 2026-08-10): no daily target, no reminders, never owed —
    /// a max day is done when you're fresh, not a ritual you break.
    var isOnDemand: Bool = false

    static let sessionsRange = 1...4

    var isNew: Bool { templateID == nil }

    /// Why Save is refused, in the exact words shown under it. nil = ready.
    var validationIssue: String? {
        if plan.executable.sets.isEmpty { return String(localized: "Add at least one set with a pull in it.") }
        // A Whenever routine shows no reminders, so none can hold it back.
        guard !isOnDemand else { return nil }
        if remindersEnabled && reminders.isEmpty { return String(localized: "Add a reminder time, or turn reminders off.") }
        if remindersEnabled && Set(reminders).count != reminders.count {
            return String(localized: "Choose a different time for each daily reminder.")
        }
        return nil
    }

    /// The shape that is safe to persist (trimmed name, tidy reminders, bands the right
    /// way up, dead sets dropped). Applied INTO the store, never on read — that would
    /// rewrite a blob nobody edited and sync a no-op.
    var normalized: RoutineDraft {
        var out = self
        let trimmed = out.plan.name.trimmingCharacters(in: .whitespacesAndNewlines)
        out.plan.name = trimmed.isEmpty ? String(localized: "Daily no-hangs") : trimmed
        out.plan.sets = out.plan.sets
            .filter { $0.repsPerSide > 0 }
            .map { set in
                var s = set
                if let lo = s.targetLoKg, let hi = s.targetHiKg, lo > hi {
                    s.targetLoKg = hi
                    s.targetHiKg = lo
                }
                if let lo = s.targetLoPercent, let hi = s.targetHiPercent, lo > hi {
                    s.targetLoPercent = hi
                    s.targetHiPercent = lo
                }
                // A length or basis with no percentage of its own says nothing; keep blobs
                // honest. A percentage of CRITICAL FORCE has no max length either.
                if !s.hasPercentTarget || s.hasTarget {
                    s.targetMaxSeconds = nil
                    s.targetBasisRaw = nil
                }
                if s.targetBasis == .criticalForce { s.targetMaxSeconds = nil }
                return s
            }
        // The routine's own band too: an inverted one would invert every inheriting set.
        if let lo = out.plan.targetLoPercent, let hi = out.plan.targetHiPercent, lo > hi {
            out.plan.targetLoPercent = hi
            out.plan.targetHiPercent = lo
        }
        out.plan = Self.consolidatingInheritance(out.plan)
        // DEMOTE the routine-level band onto the sets and clear it, so "load lives per set"
        // holds in storage. Resolution-preserving: a set with its own target already
        // outranked it; one without now shows the numbers it inherited. Kilograms first,
        // as in `PlanMath.targetBand`: once they land, the percentage finds no set to fill.
        if let band = out.plan.targetBand {
            out.plan.sets = out.plan.sets.map { set in
                guard !set.hasTarget, !set.hasPercentTarget else { return set }
                var s = set
                s.targetLoKg = band.lowerBound
                s.targetHiKg = band.upperBound
                return s
            }
            out.plan.targetLoKg = nil
            out.plan.targetHiKg = nil
        }
        if let band = out.plan.targetPercentBand {
            out.plan.sets = out.plan.sets.map { set in
                guard !set.hasTarget, !set.hasPercentTarget else { return set }
                var s = set
                s.targetLoPercent = band.lowerBound
                s.targetHiPercent = band.upperBound
                // The basis travels WITH the band: 80 % of critical force demoted as
                // "80 %" would read as 80 % of max — twice the load.
                s.targetBasisRaw = out.plan.targetBasisRaw
                s.targetMaxSeconds = s.targetBasis == .criticalForce ? nil : out.plan.targetMaxSeconds
                return s
            }
            out.plan.targetLoPercent = nil
            out.plan.targetHiPercent = nil
        }
        out.plan.targetMaxSeconds = nil
        out.plan.targetBasisRaw = nil
        out.sessionsPerDay = Self.sessionsRange.clamping(out.sessionsPerDay)
        out.reminders = Self.tidy(out.reminders)
        out.parkedReminders = Self.tidy(out.parkedReminders)
        if out.remindersEnabled, !out.isOnDemand, !out.reminders.isEmpty,
           out.reminders.count < out.sessionsPerDay {
            out.setSessionsPerDay(out.sessionsPerDay)
        }
        // A whenever routine cannot remind — the times are KEPT so flipping back to a
        // ritual restores the user's own schedule, but the switch is forced off.
        if out.isOnDemand { out.remindersEnabled = false }
        return out
    }

    /// Fold per-set values that are really ROUTINE values back where they belong.
    ///
    /// The setup deck writes hold/rest overrides onto every grip card (and `addGrip`
    /// copies them), so deck-built routines arrived with every set overriding and
    /// `plan.holdSeconds` at a phantom 10: the RHYTHM card quoted a number no set used
    /// and "change it here once" did nothing. Two passes, both RESOLUTION-PRESERVING:
    ///
    /// 1. **Promote** a value every executable set overrides identically — none of them
    ///    is inheriting, so moving it onto the plan changes nothing.
    /// 2. **Clear** an override that equals the routine's value; one that merely agrees
    ///    silently skips that set the next time the rhythm changes.
    ///
    /// `PlanMath.hold`/`rest`/`targetBand` answer identically before and after — the
    /// property the tests pin, and what makes this safe to run on every save.
    private static func consolidatingInheritance(_ plan: SessionPlan) -> SessionPlan {
        var out = plan
        let live = out.sets
        guard !live.isEmpty else { return out }

        if let hold = uniform(live, { $0.holdSeconds }) { out.holdSeconds = hold }
        if let rest = uniform(live, { $0.restSeconds }) { out.restSeconds = rest }
        // Targets are never promoted: load lives per set (Nuri, 2026-08-10), and with no
        // routine-level load editor a promoted band would be active but invisible.
        // `normalized` DEMOTES any legacy routine-level band right after this pass.

        out.sets = out.sets.map { set in
            var s = set
            if s.holdSeconds == out.holdSeconds { s.holdSeconds = nil }
            if s.restSeconds == out.restSeconds { s.restSeconds = nil }
            return s
        }
        return out
    }

    /// The one value every set carries, or nil if they disagree or any is inheriting.
    private static func uniform<T: Equatable>(_ sets: [SetPlan],
                                              _ value: (SetPlan) -> T?) -> T? {
        guard let first = value(sets[0]) else { return nil }
        return sets.allSatisfy { value($0) == first } ? first : nil
    }

    /// The ONE mutator that parks and restores reminder times; setting `sessionsPerDay`
    /// directly loses the user's times on the first 2 → 1 → 2.
    mutating func setSessionsPerDay(_ n: Int) {
        let target = Self.sessionsRange.clamping(n)
        reminders = Self.tidy(reminders)
        if target < reminders.count {
            parkedReminders = Self.tidy(parkedReminders + reminders.suffix(reminders.count - target))
            reminders = Array(reminders.prefix(target))
        } else if target > reminders.count {
            var filled = reminders
            var parked = parkedReminders
            while filled.count < target, !parked.isEmpty {
                let candidate = parked.removeFirst()
                if !filled.contains(candidate) { filled.append(candidate) }
            }
            // Then the default ladder, skipping anything already on the list.
            for candidate in ReminderTime.defaults where filled.count < target {
                if !filled.contains(candidate) { filled.append(candidate) }
            }
            reminders = Self.tidy(filled)
            parkedReminders = Self.tidy(parked)
        }
        sessionsPerDay = target
    }

    /// Sorted and deduped by the time itself — identity IS the time.
    private static func tidy(_ times: [ReminderTime]) -> [ReminderTime] {
        Array(Set(times)).sorted()
    }

    /// FROZEN — this is what the debounced draft rescue writes to UserDefaults.
    /// `isOnDemand` arrived later and decodes as false on every draft stashed before it
    /// existed, which is the honest reading — those drafts were all rituals.
    enum CodingKeys: String, CodingKey {
        case templateID, plan, sessionsPerDay, reminders, parkedReminders, remindersEnabled
        case isOnDemand
    }
}

extension RoutineDraft {
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.templateID = c.optional(.templateID)
        self.plan = c.value(.plan, or: SessionPlan())
        self.sessionsPerDay = Self.sessionsRange.clamping(c.value(.sessionsPerDay, or: 2))
        self.reminders = c.value(.reminders, or: Array(ReminderTime.defaults.prefix(2)))
        self.parkedReminders = c.value(.parkedReminders, or: [])
        self.remindersEnabled = c.value(.remindersEnabled, or: true)
        self.isOnDemand = c.value(.isOnDemand, or: false)
    }
}

// MARK: - Seeds

extension RoutineDraft {
    /// Nuri's actual protocol. A computed VAR, never a `static let`: a lazy `let` mints
    /// the six SetPlan UUIDs once per process and would hand identical ids to two
    /// routines built in one sitting.
    ///
    /// Every set inherits the routine's 10 s / 20 s — ZERO timing overrides, so changing
    /// one rest interval is one edit. The 3-finger and plain 2-finger positions are a
    /// GUESS (the protocol names only the 4-finger half crimp and the crimped pair); they
    /// ship as the low-intensity counterparts of the crimped sets that follow.
    static var starter: RoutineDraft {
        RoutineDraft(
            templateID: nil,
            plan: SessionPlan(
                name: String(localized: "Daily no-hangs"),
                sets: [
                    // 20 mm, 4 fingers half-crimp — 6 each side       key "20|IMRL|halfCrimp"
                    SetPlan(grip: GripSpec(edgeMM: 20, fingers: .four,       position: .halfCrimp),
                            repsPerSide: 6),
                    // 3 fingers — 6 each side                          key "20|IMR|halfCrimp"
                    SetPlan(grip: GripSpec(edgeMM: 20, fingers: .frontThree, position: .halfCrimp),
                            repsPerSide: 6),
                    // front 2 — 2 each side                            key "20|IM|openHand"
                    SetPlan(grip: GripSpec(edgeMM: 20, fingers: .frontTwo,   position: .openHand),
                            repsPerSide: 2),
                    // middle 2 — 2 each side                           key "20|MR|openHand"
                    SetPlan(grip: GripSpec(edgeMM: 20, fingers: .middleTwo,  position: .openHand),
                            repsPerSide: 2),
                    // front 2 crimped — 1 each side                    key "20|IM|fullCrimp"
                    SetPlan(grip: GripSpec(edgeMM: 20, fingers: .frontTwo,   position: .fullCrimp),
                            repsPerSide: 1),
                    // middle 2 crimped — 1 each side                   key "20|MR|fullCrimp"
                    SetPlan(grip: GripSpec(edgeMM: 20, fingers: .middleTwo,  position: .fullCrimp),
                            repsPerSide: 1),
                ],
                handMode: .alternateEachRep,   // "swapping hands every pull"
                holdSeconds: 10,               // "~10s pulls"
                restSeconds: 20,               // "20s rest"
                setBreakSeconds: 60,
                leadInSeconds: 5,
                thresholdKg: 2.0),             // engagement detector, not intensity
            sessionsPerDay: 2,                 // "twice a day, every day"
            reminders: [ReminderTime(hour: 8, minute: 0), ReminderTime(hour: 19, minute: 0)],
            parkedReminders: [],
            // TRUE. The permission ask happens on SAVE, not on tapping a prefill — by
            // then the user has read step 5 of 5 and seen both times on screen.
            remindersEnabled: true)
    }

    /// TRULY EMPTY (Nuri, 2026-08-11: "there shouldn't be anything in here"). A seeded
    /// set was a GUESS presented as your routine and usually the first thing deleted;
    /// an empty list costs two taps, not a form. `validationIssue` keeps Save disabled,
    /// and says why, until a real set exists.
    static func blank(named name: String = String(localized: "My routine")) -> RoutineDraft {
        var d = RoutineDraft()
        d.plan.name = name
        d.plan.sets = []
        return d
    }

    /// Fresh SetPlan ids and no templateID: a duplicate must never share row identity
    /// with its source, or reordering one reorders the other under `.onMove`.
    static func copying(_ source: RoutineDraft) -> RoutineDraft {
        var d = source
        d.templateID = nil
        d.plan.name = String(localized: "Copy of \(source.plan.name)")
        d.plan.sets = d.plan.sets.map { set in
            var s = set
            s.id = UUID()
            return s
        }
        return d
    }

    /// The C4 max-testing ladder (camp4humanperformance.com/blog/progressor): 3 s pulls,
    /// 5 s rests, one hand at a time, one grip ramped over three sets to a two-rep max.
    /// The final set carries NO band: a band gates the clock, and pausing a max attempt
    /// as it fades below 95 % is exactly wrong. A WHENEVER routine: nobody maxes daily.
    /// Computed for the same reason as `.starter`.
    static var maxDay: RoutineDraft {
        let grip = GripSpec(edgeMM: 20, fingers: .four, position: .halfCrimp)
        var d = RoutineDraft()
        d.plan.name = String(localized: "Max day")
        d.plan.holdSeconds = 3
        d.plan.restSeconds = 5
        d.plan.setBreakSeconds = 120
        d.plan.handMode = .alternateEachSet
        d.plan.sets = [
            SetPlan(grip: grip, repsPerSide: 4, targetLoPercent: 0.50, targetHiPercent: 0.60),
            SetPlan(grip: grip, repsPerSide: 4, targetLoPercent: 0.65, targetHiPercent: 0.75),
            SetPlan(grip: grip, repsPerSide: 4, targetLoPercent: 0.80, targetHiPercent: 0.90),
            SetPlan(grip: grip, repsPerSide: 2),
        ]
        d.sessionsPerDay = 1
        d.isOnDemand = true
        return d
    }
}
