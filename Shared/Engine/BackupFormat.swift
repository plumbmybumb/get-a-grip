// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation

// A person's data as a text file, the same on both platforms: what a row holds and what is
// accepted in one. `BackupReader` and `BackupWriter` are the way in and out, and
// docs/BACKUP_FORMAT.md is the format in words.

enum BackupFormat {
    /// Raised only when an older app would MISREAD the file. A new column does not need it:
    /// it is an extra field to an older app, and must be optional to a newer one.
    static let version = 1
    static let fileExtension = "jsonl"

    static let maxFileBytes = 128 * 1024 * 1024
    static let maxLineBytes = 1024 * 1024
    static let maxNesting = 64
    static let maxNoteScalars = 2_000
    /// Characters in one number. Past some length the platforms no longer read it alike.
    static let maxNumberLength = 1_000
    /// Not reachable by training: they bound what one row can make a screen work out.
    static let maxSets = 200
    static let maxTraceBytes = 64 * 1024
    static let maxPulls = 10_000
    /// As many as a `protocolKey` can ask for.
    static let maxCriticalForcePulls = 999
    /// The same for a whole file. The routine list works out every set, History keeps every
    /// pull, an export every planned set, and a grip or an old routine's name is a card.
    static let maxFileSets = 5_000
    static let maxFilePulls = 500_000
    static let maxFilePlannedSets = 500_000
    static let maxFileGrips = 1_000
    static let maxFileNames = 200
    /// Less is nothing a gauge measured, and no chart can be drawn to it.
    static let minKg = 0.01
    /// The most a gauge's reading may be (`DeviceStore.maxAcceptedKilograms`): a session the app
    /// kept is never left out of a backup for one wild reading.
    static let maxKg = 1500.0

    static let firstDate = Date(timeIntervalSince1970: 1_420_070_400)   // 2015-01-01 UTC
    static let maxAhead: TimeInterval = 2 * 86_400

    /// Whole milliseconds, rounded down: what a file holds, and the only thing dates may be
    /// compared by. A `Date` read back from milliseconds can land a hair under them, so a
    /// microsecond is forgiven before rounding.
    static func millis(_ date: Date) -> Int64 {
        let millis = (date.timeIntervalSince1970 * 1000 + 0.001).rounded(.down)
        return abs(millis) < 1e15 ? Int64(millis) : 0
    }

    static func date(millis: Int64) -> Date { Date(timeIntervalSince1970: Double(millis) / 1000) }

    /// Whether a routine in a file is newer than the one here. Equal is not newer, which is
    /// what makes importing a file where it was made change nothing.
    static func isNewer(_ date: Date, than other: Date) -> Bool { millis(date) > millis(other) }
}

/// Why a whole file is refused. `newerVersion` is "update the app"; the others are all "this
/// file cannot be read", and nothing has been taken from it.
enum BackupRefusal: Error, Equatable {
    /// No first line this format wrote: another kind of file, or a damaged one.
    case notABackup
    case newerVersion
    case fileTooLarge
    /// More rows of one kind, or more in all rows together, than the format allows.
    case tooManyRows
    /// The last line is missing, does not add up, or is not the last: the file was cut short
    /// or changed on the way.
    case incomplete
}

// MARK: - What a file holds

struct BackupHeader: Equatable, Sendable {
    var exportedAt: Date
    /// nil for a profile that was never renamed.
    var profileName: String? = nil
    /// For the receiver only if they have none.
    var bodyMassKg: Double? = nil
}

struct BackupCounts: Equatable, Sendable {
    var routines = 0
    var workouts = 0
    var maxes = 0
    var criticalForces = 0

    var total: Int { routines + workouts + maxes + criticalForces }

    subscript(kind: BackupRow.Kind) -> Int {
        get {
            switch kind {
            case .routine: routines
            case .workout: workouts
            case .max: maxes
            case .criticalForce: criticalForces
            }
        }
        set {
            switch kind {
            case .routine: routines = newValue
            case .workout: workouts = newValue
            case .max: maxes = newValue
            case .criticalForce: criticalForces = newValue
            }
        }
    }
}

/// One stored row. Every property is a stored column under its own name, blobs included, so
/// moving a row in or out of the database is a plain copy.
enum BackupRow: Equatable, Sendable {
    case routine(BackupRoutine)
    case workout(BackupWorkout)
    case max(BackupMax)
    case criticalForce(BackupCriticalForce)

    enum Kind: String, CaseIterable, Sendable {
        case routine, workout, max, criticalForce

        var maxRows: Int {
            switch self {
            case .routine: 200
            case .workout, .max: 20_000
            case .criticalForce: 2_000
            }
        }
    }

    var kind: Kind {
        switch self {
        case .routine: .routine
        case .workout: .workout
        case .max: .max
        case .criticalForce: .criticalForce
        }
    }

    var id: UUID {
        switch self {
        case .routine(let row): row.id
        case .workout(let row): row.id
        case .max(let row): row.id
        case .criticalForce(let row): row.id
        }
    }
}

struct BackupRoutine: Equatable, Sendable {
    var id: UUID
    /// Can be empty, if nothing of it was fit to show.
    var name: String
    var handModeRaw: String
    var startingHandRaw: String
    var holdSeconds: Int
    var restSeconds: Int
    var setBreakSeconds: Int
    var leadInSeconds: Int
    var thresholdKg: Double
    var waitForReleaseBeforeRest: Bool
    var pausesOutsideTargetBand: Bool
    var pausesAboveTargetBand: Bool
    var targetLoPercent: Double?
    var targetHiPercent: Double?
    var setsData: Data
    var sessionsPerDay: Int
    var remindersData: Data
    var parkedRemindersData: Data
    var remindersEnabled: Bool
    var isOnDemand: Bool
    var sortIndex: Int
    var createdAt: Date
    var updatedAt: Date
}

struct BackupWorkout: Equatable, Sendable {
    var id: UUID
    var startedAt: Date
    var finishedAt: Date
    var dayKey: Int
    var templateID: UUID?
    var templateName: String
    var planData: Data
    var resultsData: Data
    var sessionsPerDayTarget: Int
    var totalHeldSeconds: Double
    var peakKg: Double
    var avgKg: Double
    var completedReps: Int
    var plannedReps: Int
    var rpe: Int?
    var fingerStrainRaw: Int?
    var durationMinutes: Int?
    var notes: String
    var kindRaw: String
}

struct BackupMax: Equatable, Sendable {
    var id: UUID
    var edgeMM: Int
    var fingersRaw: String
    var positionRaw: String
    var kg: Double
    var recordedAt: Date
    var sourceRaw: String
    var sideRaw: String
    var note: String
    var durationSeconds: Int
}

struct BackupCriticalForce: Equatable, Sendable {
    var id: UUID
    var edgeMM: Int
    var fingersRaw: String
    var positionRaw: String
    var sideRaw: String
    var recordedAt: Date
    var protocolKey: String
    var criticalForceKg: Double
    var wPrimeKgS: Double
    var peakKg: Double
    var endForceKg: Double?
    var repsRun: Int
    var restsKept: Int
    var restsTotal: Int
    var bodyMassKg: Double?
    var maxAtTestKg: Double?
    var repsData: Data
    var traceData: Data
    var note: String
}

// MARK: - What a value may be

/// What is accepted in one field.
///
/// **A word is checked for its shape, not looked up.** A hand mode or an outcome from a newer
/// app is kept as it came, exactly as iCloud and a stored blob already keep it.
indirect enum BackupRule: Sendable {
    case flag
    /// A column takes the app's own range. Inside a blob the decoders clamp, so there a
    /// number only has to be one no arithmetic can trip on.
    case whole(ClosedRange<Int> = 0...100_000)
    case decimal(ClosedRange<Double> = 0...1_000_000)
    /// Up to `maxKg`. Below `minKg` it reads as 0.
    case kg
    /// Whole milliseconds, from 2015 to two days ahead.
    case time
    /// `DayStamp.raw` within the same span, a day either side for the time zone.
    case day
    case id
    case word
    case position
    case fingers
    case protocolKey
    case name
    case note
    case trace
    /// `isCut` drops what is past `max` instead of refusing the list.
    case list(BackupRule, max: Int, isCut: Bool = false)
    case object([BackupField])

    /// The load a row is about. Without one there is no row.
    static let measuredKg = BackupRule.decimal(BackupFormat.minKg...BackupFormat.maxKg)
}

struct BackupField: Sendable {
    let name: String
    let rule: BackupRule
    /// Everything the app always writes. Inside a blob nothing is, except where the app's own
    /// decoder would drop every pull over one missing number.
    var isRequired = true

    init(_ name: String, _ rule: BackupRule) {
        self.name = name
        self.rule = rule
    }

    static func optional(_ name: String, _ rule: BackupRule) -> BackupField {
        var field = BackupField(name, rule)
        field.isRequired = false
        return field
    }
}

/// Holds one line to the format. Used on the way out and on the way in, so a file this app
/// writes is a file this app reads.
struct BackupCheck {
    private let times: ClosedRange<Double>
    private let days: ClosedRange<Double>
    /// Fields nobody here knows, dropped.
    private(set) var extraFields = 0

    init(now: Date) {
        let first = BackupFormat.millis(BackupFormat.firstDate)
        let last = max(first, BackupFormat.millis(now.addingTimeInterval(BackupFormat.maxAhead)))
        let day: Int64 = 86_400_000
        times = Double(first)...Double(last)
        days = Double(first / day - 1)...Double(last / day + 1)
    }

    /// The known fields of `value`, cleaned, or nil when one is missing or not acceptable.
    mutating func object(_ value: BackupJSON, _ fields: [BackupField]) -> [String: BackupJSON]? {
        guard case .object(let given) = value else { return nil }
        var kept: [String: BackupJSON] = [:]
        for field in fields {
            guard let raw = given[field.name] else {
                if field.isRequired { return nil }
                continue
            }
            guard let clean = cleaned(raw, field.rule) else { return nil }
            kept[field.name] = clean
        }
        extraFields += given.count - kept.count
        return kept
    }

    private mutating func cleaned(_ value: BackupJSON, _ rule: BackupRule) -> BackupJSON? {
        switch (rule, value) {
        case (.flag, .flag):
            return value
        case (.whole(let range), .number(let number)):
            guard number == number.rounded(), number >= Double(range.lowerBound),
                  number <= Double(range.upperBound) else { return nil }
            return value
        case (.decimal(let range), .number(let number)):
            return range.contains(number) ? value : nil
        case (.kg, .number(let number)):
            guard (0...BackupFormat.maxKg).contains(number) else { return nil }
            return number < BackupFormat.minKg ? .number(0) : value
        case (.time, .number(let number)):
            return number == number.rounded() && times.contains(number) ? value : nil
        case (.day, .number(let number)):
            return number == number.rounded() && days.contains(number) ? value : nil
        case (.id, .text(let text)):
            // 36 characters in the one shape both platforms read, whichever case they are in.
            return text.utf8.count == 36 ? UUID(uuidString: text).map { .text($0.uuidString) } : nil
        case (.word, .text(let text)):
            return RoutineShare.isWireToken(text) ? value : nil
        case (.position, .text(let text)):
            return RoutineShare.isWirePosition(GripPosition(text)) ? value : nil
        case (.fingers, .text(let text)):
            return Self.isFingers(text) ? value : nil
        case (.protocolKey, .text(let text)):
            return Self.isProtocolKey(text) ? value : nil
        case (.name, .text(let text)):
            return .text(RoutineShare.sanitizedName(text))
        case (.note, .text(let text)):
            return .text(Self.note(text))
        case (.trace, .text(let text)):
            // Written back the same or not base64 as this app writes it.
            guard let data = Data(base64Encoded: text), data.count <= BackupFormat.maxTraceBytes,
                  data.base64EncodedString() == text else { return nil }
            return value
        case (.list(let element, let max, let isCut), .list(let elements)):
            guard elements.count <= max || isCut else { return nil }
            var kept: [BackupJSON] = []
            kept.reserveCapacity(min(elements.count, max))
            for given in elements.prefix(max) {
                guard let clean = cleaned(given, element) else { return nil }
                kept.append(clean)
            }
            return .list(kept)
        case (.object(let fields), .object):
            return object(value, fields).map { .object($0) }
        default:
            return nil
        }
    }

    /// `FingerSet.token`: its letters, each once at most and in order. Empty for an exercise.
    private static func isFingers(_ text: String) -> Bool {
        var letters = FingerSet.letters.utf8[...]
        return text.utf8.allSatisfy { byte in
            guard let index = letters.firstIndex(of: byte) else { return false }
            letters = letters[letters.index(after: index)...]
            return true
        }
    }

    /// `CriticalForceProtocol.key`: seconds on, seconds off, pulls ("7:3x24"). The digits are
    /// counted because a chart is drawn pull by pull.
    private static func isProtocolKey(_ text: String) -> Bool {
        let seconds = "[0-9]{1,4}(?:\\.[0-9]{1,3})?"
        return text.range(of: "\\A\(seconds):\(seconds)x[0-9]{1,3}\\z", options: .regularExpression) != nil
    }

    /// Cut, never refused. Somebody's own lines and tabs stay; other control characters are
    /// nothing anybody typed.
    private static func note(_ text: String) -> String {
        let kept = text.unicodeScalars.lazy.filter { scalar in
            scalar == "\n" || scalar == "\t" || !((0x00...0x1F).contains(scalar.value) || scalar.value == 0x7F)
        }
        return String(String.UnicodeScalarView(kept.prefix(BackupFormat.maxNoteScalars)))
    }
}

// MARK: - The fields

extension BackupHeader {
    static let kind = "backup"

    static let fields: [BackupField] = [
        BackupField("type", .word), BackupField("version", .whole()), BackupField("exportedAt", .time),
        .optional("profileName", .name), .optional("bodyMassKg", .kg),
    ]
}

extension BackupRow.Kind {
    /// The columns of a row, plus `type`. `BackupColumnsTests` holds this to the stored models.
    var fields: [BackupField] {
        switch self {
        case .routine: Self.routineFields
        case .workout: Self.workoutFields
        case .max: Self.maxFields
        case .criticalForce: Self.criticalForceFields
        }
    }

    private static let gripColumns: [BackupField] = [
        BackupField("edgeMM", .whole(GripSpec.edgeRange)), BackupField("fingersRaw", .fingers),
        BackupField("positionRaw", .position), BackupField("sideRaw", .word),
    ]

    private static let routineFields: [BackupField] = [
        BackupField("type", .word), BackupField("id", .id), BackupField("name", .name),
        BackupField("handModeRaw", .word), BackupField("startingHandRaw", .word),
        BackupField("holdSeconds", .whole(SetPlan.holdRange)),
        BackupField("restSeconds", .whole(SetPlan.restRange)),
        BackupField("setBreakSeconds", .whole(SessionPlan.setBreakRange)),
        BackupField("leadInSeconds", .whole(0...60)),
        BackupField("thresholdKg", .decimal(SessionPlan.thresholdRange)),
        BackupField("waitForReleaseBeforeRest", .flag), BackupField("pausesOutsideTargetBand", .flag),
        BackupField("pausesAboveTargetBand", .flag),
        .optional("targetLoPercent", .decimal(SetPlan.percentRange)),
        .optional("targetHiPercent", .decimal(SetPlan.percentRange)),
        .optional("setsData", .sets),
        BackupField("sessionsPerDay", .whole(RoutineDraft.sessionsRange)),
        .optional("remindersData", .reminders), .optional("parkedRemindersData", .reminders),
        BackupField("remindersEnabled", .flag), BackupField("isOnDemand", .flag),
        BackupField("sortIndex", .whole()),
        BackupField("createdAt", .time), BackupField("updatedAt", .time),
    ]

    private static let workoutFields: [BackupField] = [
        BackupField("type", .word), BackupField("id", .id),
        BackupField("startedAt", .time), BackupField("finishedAt", .time), BackupField("dayKey", .day),
        .optional("templateID", .id), BackupField("templateName", .name),
        .optional("planData", .plan), .optional("resultsData", .list(.pull, max: BackupFormat.maxPulls)),
        BackupField("sessionsPerDayTarget", .whole(RoutineDraft.sessionsRange)),
        BackupField("totalHeldSeconds", .decimal()),
        BackupField("peakKg", .kg), BackupField("avgKg", .kg),
        BackupField("completedReps", .whole()), BackupField("plannedReps", .whole()),
        .optional("rpe", .whole()), .optional("fingerStrainRaw", .whole()),
        .optional("durationMinutes", .whole()),
        BackupField("notes", .note), BackupField("kindRaw", .word),
    ]

    private static let maxFields: [BackupField] = gripColumns + [
        BackupField("type", .word), BackupField("id", .id), BackupField("kg", .measuredKg),
        BackupField("recordedAt", .time), BackupField("sourceRaw", .word),
        BackupField("note", .note),
        // Each length has a line of its own on the grip's card.
        BackupField("durationSeconds", .whole(0...SetPlan.holdRange.upperBound)),
    ]

    private static let criticalForceFields: [BackupField] = gripColumns + [
        BackupField("type", .word), BackupField("id", .id), BackupField("recordedAt", .time),
        BackupField("protocolKey", .protocolKey),
        BackupField("criticalForceKg", .measuredKg), BackupField("wPrimeKgS", .decimal()),
        BackupField("peakKg", .kg), .optional("endForceKg", .kg),
        BackupField("repsRun", .whole()), BackupField("restsKept", .whole()),
        BackupField("restsTotal", .whole()),
        .optional("bodyMassKg", .kg), .optional("maxAtTestKg", .kg),
        .optional("repsData", .list(.criticalForcePull, max: BackupFormat.maxCriticalForcePulls)),
        .optional("traceData", .trace),
        BackupField("note", .note),
    ]
}

/// The blobs, field by field: the coding keys of `GripSpec`, `SetPlan`, `SessionPlan`,
/// `RepSummary` and `CriticalForceRep`.
extension BackupRule {
    static let gripFields: [BackupField] = [
        .optional("edgeMM", .whole()), .optional("fingers", .fingers), .optional("position", .position),
    ]

    static let setFields: [BackupField] = [
        .optional("id", .id), .optional("grip", .object(gripFields)), .optional("repsPerSide", .whole()),
        .optional("holdSeconds", .whole()), .optional("restSeconds", .whole()),
        .optional("targetLoKg", .kg), .optional("targetHiKg", .kg),
        .optional("targetLoPercent", .decimal()), .optional("targetHiPercent", .decimal()),
        .optional("targetMaxSeconds", .whole()), .optional("targetBasis", .word),
    ]

    static let planFields: [BackupField] = [
        .optional("name", .name), .optional("sets", sets),
        .optional("handMode", .word), .optional("startingHand", .word),
        .optional("holdSeconds", .whole()), .optional("restSeconds", .whole()),
        .optional("setBreakSeconds", .whole()), .optional("leadInSeconds", .whole()),
        .optional("thresholdKg", .kg), .optional("waitForReleaseBeforeRest", .flag),
        .optional("pausesOutsideTargetBand", .flag), .optional("pausesAboveTargetBand", .flag),
        .optional("targetLoKg", .kg), .optional("targetHiKg", .kg),
        .optional("targetLoPercent", .decimal()), .optional("targetHiPercent", .decimal()),
        .optional("targetMaxSeconds", .whole()), .optional("targetBasis", .word),
    ]

    static let pullFields: [BackupField] = [
        .optional("setIndex", .whole()), .optional("repIndex", .whole()), .optional("side", .word),
        .optional("grip", .object(gripFields)), .optional("targetSeconds", .whole()),
        .optional("heldSeconds", .decimal()), .optional("peakKg", .kg), .optional("avgKg", .kg),
        .optional("targetLoKg", .kg), .optional("targetHiKg", .kg), .optional("outcome", .word),
        .optional("startedElapsedSeconds", .decimal()), .optional("endedElapsedSeconds", .decimal()),
    ]

    static let criticalForcePullFields: [BackupField] = [
        BackupField("index", .whole()), .optional("meanKg", .kg), BackupField("peakKg", .kg),
        .optional("endKg", .kg), BackupField("impulseKgS", .decimal()),
        BackupField("coverage", .decimal(0...1)), .optional("restLoadSeconds", .decimal()),
    ]

    static let sets = BackupRule.list(.object(setFields), max: BackupFormat.maxSets)
    static let plan = BackupRule.object(planFields)
    static let pull = BackupRule.object(pullFields)
    static let criticalForcePull = BackupRule.object(criticalForcePullFields)
    static let reminders = BackupRule.list(.whole(ReminderTime.range), max: RoutineDraft.sessionsRange.upperBound, isCut: true)
}
