// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.engine

import java.time.Instant
import java.util.Base64
import java.util.Locale
import java.util.UUID

// A person's data as a text file, the same on both platforms: what a row holds and what is
// accepted in one. `BackupReader` and `BackupWriter` are the way in and out, and
// docs/BACKUP_FORMAT.md is the format in words.

object BackupFormat {
    /// Raised only when an older app would MISREAD the file. A new column does not need it:
    /// it is an extra field to an older app, and must be optional to a newer one.
    const val version = 1
    const val fileExtension = "jsonl"

    const val maxFileBytes = 128 * 1024 * 1024
    const val maxLineBytes = 1024 * 1024
    const val maxNesting = 64
    const val maxNoteScalars = 2_000

    /// Characters in one number. Past some length the platforms no longer read it alike.
    const val maxNumberLength = 1_000

    /// Not reachable by training: they bound what one row can make a screen work out.
    const val maxSets = 200
    const val maxTraceBytes = 64 * 1024
    const val maxPulls = 10_000

    /// As many as a `protocolKey` can ask for.
    const val maxCriticalForcePulls = 999

    /// The same for a whole file. The routine list works out every set, History keeps every
    /// pull, an export every planned set, and a grip or an old routine's name is a card.
    const val maxFileSets = 5_000
    const val maxFilePulls = 500_000
    const val maxFilePlannedSets = 500_000
    const val maxFileGrips = 1_000
    const val maxFileNames = 200

    /// Less is nothing a gauge measured, and no chart can be drawn to it.
    const val minKg = 0.01
    /// The most a gauge's reading may be (`SamplePlausibility.maxAcceptedKilograms`): a session the
    /// app kept is never left out of a backup for one wild reading.
    const val maxKg = 1500.0

    val firstDate: Instant = Instant.parse("2015-01-01T00:00:00Z")
    const val maxAheadSeconds = 2 * 86_400L

    /// Whether a routine in a file is newer than the one here, in whole milliseconds, which
    /// is what a file holds. Equal is not newer, which is what makes importing a file where
    /// it was made change nothing.
    fun isNewer(instant: Instant, than: Instant): Boolean = instant.toEpochMilli() > than.toEpochMilli()
}

/// Why a whole file is refused. `newerVersion` is "update the app"; the others are all "this
/// file cannot be read", and nothing has been taken from it.
sealed class BackupRefusal : Exception() {
    /// No first line this format wrote: another kind of file, or a damaged one.
    object notABackup : BackupRefusal()
    object newerVersion : BackupRefusal()
    object fileTooLarge : BackupRefusal()

    /// More rows of one kind, or more in all rows together, than the format allows.
    object tooManyRows : BackupRefusal()

    /// The last line is missing, does not add up, or is not the last: the file was cut short
    /// or changed on the way.
    object incomplete : BackupRefusal()
}

// MARK: - What a file holds

data class BackupHeader(
    val exportedAt: Instant,
    /// null for a profile that was never renamed.
    val profileName: String? = null,
    /// For the receiver only if they have none.
    val bodyMassKg: Double? = null,
) {
    companion object {
        const val kind = "backup"
    }
}

data class BackupCounts(
    val routines: Int = 0,
    val workouts: Int = 0,
    val maxes: Int = 0,
    val criticalForces: Int = 0,
) {
    val total: Int get() = routines + workouts + maxes + criticalForces

    operator fun get(kind: BackupRow.Kind): Int = when (kind) {
        BackupRow.Kind.routine -> routines
        BackupRow.Kind.workout -> workouts
        BackupRow.Kind.max -> maxes
        BackupRow.Kind.criticalForce -> criticalForces
    }

    internal fun plusOne(kind: BackupRow.Kind): BackupCounts = when (kind) {
        BackupRow.Kind.routine -> copy(routines = routines + 1)
        BackupRow.Kind.workout -> copy(workouts = workouts + 1)
        BackupRow.Kind.max -> copy(maxes = maxes + 1)
        BackupRow.Kind.criticalForce -> copy(criticalForces = criticalForces + 1)
    }
}

/// One stored row. Every property is a stored column under its own name, blobs included, so
/// moving a row in or out of the database is a plain copy.
sealed interface BackupRow {
    val id: UUID
    val kind: Kind

    enum class Kind(val rawValue: String, val maxRows: Int) {
        routine("routine", 200),
        workout("workout", 20_000),
        max("max", 20_000),
        criticalForce("criticalForce", 2_000);

        companion object {
            fun fromRaw(raw: String): Kind? = entries.firstOrNull { it.rawValue == raw }
        }
    }
}

data class BackupRoutine(
    override val id: UUID,
    /// Can be empty, if nothing of it was fit to show.
    val name: String,
    val handModeRaw: String,
    val startingHandRaw: String,
    val holdSeconds: Int,
    val restSeconds: Int,
    val setBreakSeconds: Int,
    val leadInSeconds: Int,
    val thresholdKg: Double,
    val waitForReleaseBeforeRest: Boolean,
    val pausesOutsideTargetBand: Boolean,
    val pausesAboveTargetBand: Boolean,
    val targetLoPercent: Double?,
    val targetHiPercent: Double?,
    val setsData: String,
    val sessionsPerDay: Int,
    val remindersData: String,
    val parkedRemindersData: String,
    val remindersEnabled: Boolean,
    val isOnDemand: Boolean,
    val sortIndex: Int,
    val createdAt: Instant,
    val updatedAt: Instant,
) : BackupRow {
    override val kind: BackupRow.Kind get() = BackupRow.Kind.routine
}

data class BackupWorkout(
    override val id: UUID,
    val startedAt: Instant,
    val finishedAt: Instant,
    val dayKey: Int,
    val templateID: UUID?,
    val templateName: String,
    val planData: String,
    val resultsData: String,
    val sessionsPerDayTarget: Int,
    val totalHeldSeconds: Double,
    val peakKg: Double,
    val avgKg: Double,
    val completedReps: Int,
    val plannedReps: Int,
    val rpe: Int?,
    val fingerStrainRaw: Int?,
    val durationMinutes: Int?,
    val notes: String,
    val kindRaw: String,
) : BackupRow {
    override val kind: BackupRow.Kind get() = BackupRow.Kind.workout
}

data class BackupMax(
    override val id: UUID,
    val edgeMM: Int,
    val fingersRaw: String,
    val positionRaw: String,
    val kg: Double,
    val recordedAt: Instant,
    val sourceRaw: String,
    val sideRaw: String,
    val note: String,
    val durationSeconds: Int,
) : BackupRow {
    override val kind: BackupRow.Kind get() = BackupRow.Kind.max
}

/// Not for `==`: a data class compares `traceData` by reference.
data class BackupCriticalForce(
    override val id: UUID,
    val edgeMM: Int,
    val fingersRaw: String,
    val positionRaw: String,
    val sideRaw: String,
    val recordedAt: Instant,
    val protocolKey: String,
    val criticalForceKg: Double,
    val wPrimeKgS: Double,
    val peakKg: Double,
    val endForceKg: Double?,
    val repsRun: Int,
    val restsKept: Int,
    val restsTotal: Int,
    val bodyMassKg: Double?,
    val maxAtTestKg: Double?,
    val repsData: String,
    val traceData: ByteArray,
    val note: String,
) : BackupRow {
    override val kind: BackupRow.Kind get() = BackupRow.Kind.criticalForce
}

// MARK: - What a value may be

/// What is accepted in one field.
///
/// **A word is checked for its shape, not looked up.** A hand mode or an outcome from a newer
/// app is kept as it came, exactly as a stored blob already keeps it.
sealed interface BackupRule {
    data object Flag : BackupRule

    /// A column takes the app's own range. Inside a blob the decoders clamp, so there a
    /// number only has to be one no arithmetic can trip on.
    data class Whole(val range: IntRange = 0..100_000) : BackupRule
    data class Decimal(val range: ClosedFloatingPointRange<Double> = 0.0..1_000_000.0) : BackupRule

    /// Up to `maxKg`. Below `minKg` it reads as 0.
    data object Kg : BackupRule

    /// Whole milliseconds, from 2015 to two days ahead.
    data object Time : BackupRule

    /// `DayStamp.raw` within the same span, a day either side for the time zone.
    data object Day : BackupRule
    data object Id : BackupRule
    data object Word : BackupRule
    data object Position : BackupRule
    data object Fingers : BackupRule
    data object ProtocolKey : BackupRule
    data object Name : BackupRule
    data object Note : BackupRule
    data object Trace : BackupRule

    /// `isCut` drops what is past `max` instead of refusing the list.
    data class Items(val element: BackupRule, val max: Int, val isCut: Boolean = false) : BackupRule
    data class Object(val fields: List<BackupField>) : BackupRule

    companion object {
        /// The load a row is about. Without one there is no row.
        val measuredKg = Decimal(BackupFormat.minKg..BackupFormat.maxKg)
    }
}

/// `isRequired` is everything the app always writes. Inside a blob nothing is, except where
/// the app's own decoder would drop every pull over one missing number.
data class BackupField(val name: String, val rule: BackupRule, val isRequired: Boolean = true) {
    companion object {
        fun optional(name: String, rule: BackupRule) = BackupField(name, rule, isRequired = false)
    }
}

/// Holds one line to the format. Used on the way out and on the way in, so a file this app
/// writes is a file this app reads.
class BackupCheck(now: Instant) {
    private val times: ClosedFloatingPointRange<Double>
    private val days: ClosedFloatingPointRange<Double>

    /// Fields nobody here knows, dropped.
    var extraFields = 0
        private set

    init {
        val first = BackupFormat.firstDate.toEpochMilli()
        val last = maxOf(first, now.plusSeconds(BackupFormat.maxAheadSeconds).toEpochMilli())
        val day = 86_400_000L
        times = first.toDouble()..last.toDouble()
        days = (first / day - 1).toDouble()..(last / day + 1).toDouble()
    }

    /// The known fields of `value`, cleaned, or null when one is missing or not acceptable.
    fun obj(value: BackupJson, fields: List<BackupField>): Map<String, BackupJson>? {
        val given = (value as? BackupJson.Object)?.members ?: return null
        val kept = HashMap<String, BackupJson>()
        for (field in fields) {
            val raw = given[field.name]
            if (raw == null) {
                if (field.isRequired) return null
                continue
            }
            kept[field.name] = cleaned(raw, field.rule) ?: return null
        }
        extraFields += given.size - kept.size
        return kept
    }

    private fun cleaned(value: BackupJson, rule: BackupRule): BackupJson? = when (value) {
        is BackupJson.Flag -> value.takeIf { rule == BackupRule.Flag }
        is BackupJson.Number -> value.takeIf { isAccepted(it.value, rule) }
            ?.let { if (rule == BackupRule.Kg && it.value < BackupFormat.minKg) BackupJson.Number(0.0) else it }
        is BackupJson.Text -> cleaned(value.value, rule)?.let { BackupJson.Text(it) }
        is BackupJson.Items -> (rule as? BackupRule.Items)?.let { cleaned(value.elements, it) }
        is BackupJson.Object -> (rule as? BackupRule.Object)
            ?.let { obj(value, it.fields) }?.let { BackupJson.Object(it) }
    }

    private fun isAccepted(number: Double, rule: BackupRule): Boolean = when (rule) {
        is BackupRule.Whole -> isWhole(number) && number >= rule.range.first && number <= rule.range.last
        is BackupRule.Decimal -> number in rule.range
        BackupRule.Kg -> number in 0.0..BackupFormat.maxKg
        BackupRule.Time -> isWhole(number) && number in times
        BackupRule.Day -> isWhole(number) && number in days
        else -> false
    }

    private fun isWhole(number: Double): Boolean = number == Math.rint(number)

    private fun cleaned(text: String, rule: BackupRule): String? = when (rule) {
        BackupRule.Id -> if (isID(text)) text.uppercase(Locale.ROOT) else null
        BackupRule.Word -> text.takeIf { RoutineShare.isWireToken(it) }
        BackupRule.Position -> text.takeIf { RoutineShare.isWirePosition(GripPosition(it)) }
        BackupRule.Fingers -> text.takeIf { isFingers(it) }
        BackupRule.ProtocolKey -> text.takeIf { protocolKey.matches(it) }
        BackupRule.Name -> RoutineShare.sanitizedName(text)
        BackupRule.Note -> note(text)
        BackupRule.Trace -> text.takeIf { isTrace(it) }
        else -> null
    }

    private fun cleaned(elements: List<BackupJson>, rule: BackupRule.Items): BackupJson? {
        if (elements.size > rule.max && !rule.isCut) return null
        val kept = ArrayList<BackupJson>(minOf(elements.size, rule.max))
        for (given in elements.take(rule.max)) kept.add(cleaned(given, rule.element) ?: return null)
        return BackupJson.Items(kept)
    }

    /// 36 characters in the one shape both platforms read, whichever case they are in.
    /// `UUID.fromString` takes much less for an id.
    private fun isID(text: String): Boolean = text.length == 36 && text.withIndex().all { (index, it) ->
        if (index == 8 || index == 13 || index == 18 || index == 23) it == '-'
        else it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F'
    }

    /// `FingerSet.token`: its letters, each once at most and in order. Empty for an exercise.
    private fun isFingers(text: String): Boolean {
        var next = 0
        return text.all { letter ->
            val index = FingerSet.letters.indexOf(letter, next)
            next = index + 1
            index >= 0
        }
    }

    /// Written back the same or not base64 as this app writes it.
    private fun isTrace(text: String): Boolean = try {
        val bytes = Base64.getDecoder().decode(text)
        bytes.size <= BackupFormat.maxTraceBytes && Base64.getEncoder().encodeToString(bytes) == text
    } catch (_: IllegalArgumentException) {
        false
    }

    /// Cut, never refused. Somebody's own lines and tabs stay; other control characters are
    /// nothing anybody typed.
    private fun note(text: String): String {
        val kept = text.filter { it == '\n' || it == '\t' || !(it < ' ' || it == '\u007F') }
        return if (kept.codePointCount(0, kept.length) <= BackupFormat.maxNoteScalars) kept
        else kept.substring(0, kept.offsetByCodePoints(0, BackupFormat.maxNoteScalars))
    }

    private companion object {
        /// `CriticalForceProtocol.key`: seconds on, seconds off, pulls ("7:3x24"). The digits
        /// are counted because a chart is drawn pull by pull.
        val protocolKey = Regex("[0-9]{1,4}(?:\\.[0-9]{1,3})?:[0-9]{1,4}(?:\\.[0-9]{1,3})?x[0-9]{1,3}")
    }
}

// MARK: - The fields

/// Every field of every line. `BackupColumnsTests` holds the columns to the stored tables.
object BackupFields {
    private fun optional(name: String, rule: BackupRule) = BackupField.optional(name, rule)
    private val whole = BackupRule.Whole()
    private val decimal = BackupRule.Decimal()

    // The blobs, field by field: the keys of `GripSpec`, `SetPlan`, `SessionPlan`,
    // `RepSummary` and `CriticalForceRep`.

    val grip = listOf(
        optional("edgeMM", whole), optional("fingers", BackupRule.Fingers),
        optional("position", BackupRule.Position),
    )

    val set = listOf(
        optional("id", BackupRule.Id), optional("grip", BackupRule.Object(grip)), optional("repsPerSide", whole),
        optional("holdSeconds", whole), optional("restSeconds", whole),
        optional("targetLoKg", BackupRule.Kg), optional("targetHiKg", BackupRule.Kg),
        optional("targetLoPercent", decimal), optional("targetHiPercent", decimal),
        optional("targetMaxSeconds", whole), optional("targetBasis", BackupRule.Word),
    )

    private val sets = BackupRule.Items(BackupRule.Object(set), max = BackupFormat.maxSets)

    val plan = listOf(
        optional("name", BackupRule.Name), optional("sets", sets),
        optional("handMode", BackupRule.Word), optional("startingHand", BackupRule.Word),
        optional("holdSeconds", whole), optional("restSeconds", whole),
        optional("setBreakSeconds", whole), optional("leadInSeconds", whole),
        optional("thresholdKg", BackupRule.Kg), optional("waitForReleaseBeforeRest", BackupRule.Flag),
        optional("pausesOutsideTargetBand", BackupRule.Flag), optional("pausesAboveTargetBand", BackupRule.Flag),
        optional("targetLoKg", BackupRule.Kg), optional("targetHiKg", BackupRule.Kg),
        optional("targetLoPercent", decimal), optional("targetHiPercent", decimal),
        optional("targetMaxSeconds", whole), optional("targetBasis", BackupRule.Word),
    )

    val pull = listOf(
        optional("setIndex", whole), optional("repIndex", whole), optional("side", BackupRule.Word),
        optional("grip", BackupRule.Object(grip)), optional("targetSeconds", whole),
        optional("heldSeconds", decimal), optional("peakKg", BackupRule.Kg), optional("avgKg", BackupRule.Kg),
        optional("targetLoKg", BackupRule.Kg), optional("targetHiKg", BackupRule.Kg),
        optional("outcome", BackupRule.Word),
        optional("startedElapsedSeconds", decimal), optional("endedElapsedSeconds", decimal),
    )

    val criticalForcePull = listOf(
        BackupField("index", whole), optional("meanKg", BackupRule.Kg), BackupField("peakKg", BackupRule.Kg),
        optional("endKg", BackupRule.Kg), BackupField("impulseKgS", decimal),
        BackupField("coverage", BackupRule.Decimal(0.0..1.0)), optional("restLoadSeconds", decimal),
    )

    private val reminders = BackupRule.Items(
        BackupRule.Whole(ReminderTime.range), max = RoutineDraft.sessionsRange.last, isCut = true,
    )

    val header = listOf(
        BackupField("type", BackupRule.Word), BackupField("version", whole),
        BackupField("exportedAt", BackupRule.Time),
        optional("profileName", BackupRule.Name), optional("bodyMassKg", BackupRule.Kg),
    )

    private val gripColumns = listOf(
        BackupField("edgeMM", BackupRule.Whole(GripSpec.edgeRange)), BackupField("fingersRaw", BackupRule.Fingers),
        BackupField("positionRaw", BackupRule.Position), BackupField("sideRaw", BackupRule.Word),
    )

    private val routine = listOf(
        BackupField("type", BackupRule.Word), BackupField("id", BackupRule.Id), BackupField("name", BackupRule.Name),
        BackupField("handModeRaw", BackupRule.Word), BackupField("startingHandRaw", BackupRule.Word),
        BackupField("holdSeconds", BackupRule.Whole(SetPlan.holdRange)),
        BackupField("restSeconds", BackupRule.Whole(SetPlan.restRange)),
        BackupField("setBreakSeconds", BackupRule.Whole(SessionPlan.setBreakRange)),
        BackupField("leadInSeconds", BackupRule.Whole(0..60)),
        BackupField("thresholdKg", BackupRule.Decimal(SessionPlan.thresholdRange)),
        BackupField("waitForReleaseBeforeRest", BackupRule.Flag),
        BackupField("pausesOutsideTargetBand", BackupRule.Flag),
        BackupField("pausesAboveTargetBand", BackupRule.Flag),
        optional("targetLoPercent", BackupRule.Decimal(SetPlan.percentRange)),
        optional("targetHiPercent", BackupRule.Decimal(SetPlan.percentRange)),
        optional("setsData", sets),
        BackupField("sessionsPerDay", BackupRule.Whole(RoutineDraft.sessionsRange)),
        optional("remindersData", reminders), optional("parkedRemindersData", reminders),
        BackupField("remindersEnabled", BackupRule.Flag), BackupField("isOnDemand", BackupRule.Flag),
        BackupField("sortIndex", whole),
        BackupField("createdAt", BackupRule.Time), BackupField("updatedAt", BackupRule.Time),
    )

    private val workout = listOf(
        BackupField("type", BackupRule.Word), BackupField("id", BackupRule.Id),
        BackupField("startedAt", BackupRule.Time), BackupField("finishedAt", BackupRule.Time),
        BackupField("dayKey", BackupRule.Day),
        optional("templateID", BackupRule.Id), BackupField("templateName", BackupRule.Name),
        optional("planData", BackupRule.Object(plan)),
        optional("resultsData", BackupRule.Items(BackupRule.Object(pull), max = BackupFormat.maxPulls)),
        BackupField("sessionsPerDayTarget", BackupRule.Whole(RoutineDraft.sessionsRange)),
        BackupField("totalHeldSeconds", decimal),
        BackupField("peakKg", BackupRule.Kg), BackupField("avgKg", BackupRule.Kg),
        BackupField("completedReps", whole), BackupField("plannedReps", whole),
        optional("rpe", whole), optional("fingerStrainRaw", whole), optional("durationMinutes", whole),
        BackupField("notes", BackupRule.Note), BackupField("kindRaw", BackupRule.Word),
    )

    private val max = gripColumns + listOf(
        BackupField("type", BackupRule.Word), BackupField("id", BackupRule.Id), BackupField("kg", BackupRule.measuredKg),
        BackupField("recordedAt", BackupRule.Time), BackupField("sourceRaw", BackupRule.Word),
        BackupField("note", BackupRule.Note),
        // Each length has a line of its own on the grip's card.
        BackupField("durationSeconds", BackupRule.Whole(0..SetPlan.holdRange.last)),
    )

    private val criticalForce = gripColumns + listOf(
        BackupField("type", BackupRule.Word), BackupField("id", BackupRule.Id),
        BackupField("recordedAt", BackupRule.Time), BackupField("protocolKey", BackupRule.ProtocolKey),
        BackupField("criticalForceKg", BackupRule.measuredKg), BackupField("wPrimeKgS", decimal),
        BackupField("peakKg", BackupRule.Kg), optional("endForceKg", BackupRule.Kg),
        BackupField("repsRun", whole), BackupField("restsKept", whole), BackupField("restsTotal", whole),
        optional("bodyMassKg", BackupRule.Kg), optional("maxAtTestKg", BackupRule.Kg),
        optional("repsData", BackupRule.Items(BackupRule.Object(criticalForcePull), max = BackupFormat.maxCriticalForcePulls)),
        optional("traceData", BackupRule.Trace),
        BackupField("note", BackupRule.Note),
    )

    /// The columns of a row, plus `type`.
    fun of(kind: BackupRow.Kind): List<BackupField> = when (kind) {
        BackupRow.Kind.routine -> routine
        BackupRow.Kind.workout -> workout
        BackupRow.Kind.max -> max
        BackupRow.Kind.criticalForce -> criticalForce
    }
}
