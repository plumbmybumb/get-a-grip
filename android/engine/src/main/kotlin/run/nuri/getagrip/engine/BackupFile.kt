// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.engine

import java.io.InputStream
import java.time.Instant
import java.util.Base64
import java.util.Locale
import java.util.UUID

// MARK: - Out

/// Turns rows into the lines of a backup, each with its line break:
///
///     val writer = BackupWriter(header)
///     out.write(writer.firstLine)
///     for (row in rows) writer.line(row)?.let { out.write(it) }
///     out.write(writer.lastLine)
///
/// Both apps write routines (by `createdAt`), workouts (`startedAt`), maxes and critical force
/// tests (`recordedAt`), then by id: whole milliseconds, then the id's text, because `UUID`
/// itself sorts by signed halves. The reader takes any order.
class BackupWriter(
    /// `exportedAt` is now: rows are dated against it.
    header: BackupHeader,
    /// A test seam.
    private val maxBytes: Int = BackupFormat.maxFileBytes,
) {
    val firstLine: ByteArray

    /// What was written, and what the last line says.
    var counts = BackupCounts()
        private set

    /// Rows that failed the reader's own checks, came twice, or did not fit. Say so.
    var leftOut = 0
        private set

    /// Fields inside stored blobs that this version does not know.
    var leftOutFields = 0
        private set

    private val check = BackupCheck(header.exportedAt)
    private val ids = BackupRow.Kind.entries.associateWith { HashSet<UUID>() }
    private val totals = BackupTotals()
    private var bytes: Int

    init {
        val fields = hashMapOf(
            "type" to BackupJson.Text(BackupHeader.kind),
            "version" to BackupJson.whole(BackupFormat.version),
            "exportedAt" to time(header.exportedAt),
        )
        // Neither is worth losing a backup over.
        val name = RoutineShare.sanitizedName(header.profileName ?: "")
        if (name.isNotEmpty()) fields["profileName"] = BackupJson.Text(name)
        header.bodyMassKg?.takeIf { it > 0 && it <= BackupFormat.maxKg }?.let { fields["bodyMassKg"] = BackupJson.Number(it) }
        firstLine = line(fields)
        bytes = firstLine.size
    }

    /// null, and counted, when the row cannot go in.
    fun line(row: BackupRow): ByteArray? {
        val kind = row.kind
        val extraBefore = check.extraFields
        val clean = if (counts[kind] >= kind.maxRows || row.id in ids.getValue(kind)) null
            else row.json()?.let { check.obj(it, BackupFields.of(kind)) }
        val line = clean?.let { line(it) }
        if (clean == null || line == null || line.size - 1 > BackupFormat.maxLineBytes ||
            bytes + line.size + LAST_LINE_ROOM > maxBytes || !totals.add(Fields(clean))
        ) {
            leftOut += 1
            return null
        }
        bytes += line.size
        ids.getValue(kind).add(row.id)
        counts = counts.plusOne(kind)
        leftOutFields += check.extraFields - extraBefore
        return line
    }

    /// The counts, which are also how a reader knows the file is whole.
    val lastLine: ByteArray
        get() = line(
            BackupRow.Kind.entries.associate { it.rawValue to BackupJson.whole(counts[it]) } +
                ("type" to BackupJson.Text(BackupReader.end)),
        )

    private fun line(fields: Map<String, BackupJson>): ByteArray =
        StringBuilder().also { BackupJson.Object(fields).write(it) }.append('\n').toString().toByteArray()

    private companion object {
        const val LAST_LINE_ROOM = 256
    }
}

// MARK: - In

/// Reads a backup line by line, holding one line at a time:
///
///     val reader = BackupReader(stream, now)               // reader.header
///     while (true) { val row = reader.next() ?: break … }  // null: the file is whole
///
/// **Nothing is certain until `next()` has returned null.** A file cut short is only known at
/// its end, so go through it once for the counts before anything is stored, and again, with
/// the same `now`, to store it. Any `BackupRefusal` is about the whole file.
///
/// Throws a `BackupRefusal`, or the stream's own `IOException`. Closing the stream is the
/// caller's.
class BackupReader(stream: InputStream, private val now: Instant) {
    val header: BackupHeader

    /// Rows returned so far.
    var counts = BackupCounts()
        private set

    /// Lines passed over: damaged, of an unknown kind, or an id that already came.
    var skippedRows = 0
        private set

    /// Unknown fields passed over inside the rows that were returned.
    var skippedFields = 0
        private set

    private val lines = BackupLines(stream)
    private val ids = BackupRow.Kind.entries.associateWith { HashSet<UUID>() }
    private var seen = BackupCounts()
    private val totals = BackupTotals()
    private var rowLines = 0
    private var isDone = false

    init {
        if (!lines.next()) throw BackupRefusal.notABackup
        val json = lines.json() ?: throw BackupRefusal.notABackup
        val version = (json.members["version"] as? BackupJson.Number)?.value
        if (json.type != BackupHeader.kind || version == null || version != Math.rint(version) || version < 1) {
            throw BackupRefusal.notABackup
        }
        // Before anything else in the line: a newer format may have reshaped the rest.
        if (version > BackupFormat.version) throw BackupRefusal.newerVersion
        val check = BackupCheck(now)
        val fields = Fields(check.obj(json, BackupFields.header) ?: throw BackupRefusal.notABackup)
        skippedFields = check.extraFields
        header = BackupHeader(
            exportedAt = fields.instant("exportedAt"),
            profileName = fields.string("profileName").ifEmpty { null },
            bodyMassKg = fields.optionalDouble("bodyMassKg")?.takeIf { it > 0 },
        )
    }

    /// The next good row, or null once the last line has been read and adds up.
    fun next(): BackupRow? {
        while (!isDone) {
            if (!lines.next()) throw BackupRefusal.incomplete
            val json = lines.json()
            val type = json?.type
            if (type == null) { skip(); continue }
            if (type == end) { finish(json); break }
            val kind = BackupRow.Kind.fromRaw(type)
            if (kind == null) { skip(); continue }

            seen = seen.plusOne(kind)
            if (seen[kind] > kind.maxRows) throw BackupRefusal.tooManyRows
            val check = BackupCheck(now)
            val fields = check.obj(json, BackupFields.of(kind))?.let { Fields(it) }
            val row = fields?.row(kind)
            if (fields == null || row == null || !ids.getValue(kind).add(row.id)) { skip(); continue }
            if (!totals.add(fields)) throw BackupRefusal.tooManyRows
            rowLines += 1
            counts = counts.plusOne(kind)
            skippedFields += check.extraFields
            return row
        }
        return null
    }

    private fun skip() {
        rowLines += 1
        skippedRows += 1
    }

    /// Every number in the last line is a count of lines, those of a kind this app does not
    /// know included. Together they are every line since the first, or lines were lost.
    private fun finish(last: BackupJson.Object) {
        val counts = last.members.mapNotNull { (key, value) -> (value as? BackupJson.Number)?.let { key to it.value } }
            .toMap()
        if (BackupRow.Kind.entries.any { it.rawValue !in counts } ||
            counts.values.any { it < 0 || it != Math.rint(it) } ||
            counts.values.sum() != rowLines.toDouble() || lines.next()
        ) throw BackupRefusal.incomplete
        isDone = true
    }

    private val BackupJson.Object.type: String? get() = (members["type"] as? BackupJson.Text)?.value

    companion object {
        internal const val end = "end"
    }
}

/// What the rows of a file hold together, counted alike on the way out and on the way in.
private class BackupTotals {
    private var sets = 0
    private var pulls = 0
    private var plannedSets = 0

    /// As written, because iPhone calls two spellings of one accent the same name.
    private val grips = HashSet<String>()
    private val names = HashSet<String>()

    /// Adds a checked row, or adds nothing and is false when the file would hold too much.
    fun add(row: Fields): Boolean {
        val rowSets = row.objects("setsData")
        val rowPulls = row.objects("resultsData")
        val sets = sets + rowSets.size
        val pulls = pulls + rowPulls.size
        val plannedSets = plannedSets + row.obj("planData").objects("sets").size
        val newGrips = (rowSets + rowPulls).mapNotNullTo(HashSet()) { it["grip"]?.text }
        val edge = row["edgeMM"]
        val fingers = row["fingersRaw"]
        val position = row["positionRaw"]
        if (edge != null && fingers != null && position != null) {
            newGrips.add(BackupJson.Object(mapOf("edgeMM" to edge, "fingers" to fingers, "position" to position)).text)
        }
        newGrips.removeAll(grips)
        val name = if (row["templateID"] == null) row["templateName"]?.text else null
        val newNames = setOfNotNull(name) - names
        if (sets > BackupFormat.maxFileSets || pulls > BackupFormat.maxFilePulls ||
            plannedSets > BackupFormat.maxFilePlannedSets ||
            grips.size + newGrips.size > BackupFormat.maxFileGrips ||
            names.size + newNames.size > BackupFormat.maxFileNames
        ) return false
        this.sets = sets
        this.pulls = pulls
        this.plannedSets = plannedSets
        grips.addAll(newGrips)
        names.addAll(newNames)
        return true
    }
}

/// The lines of a stream, blank ones left out, a chunk and a line in memory at a time.
private class BackupLines(private val stream: InputStream) {
    private val chunk = ByteArray(64 * 1024)
    private var at = 0
    private var filled = 0
    private var total = 0L

    private var line = ByteArray(16 * 1024)
    private var length = 0

    /// Over the limit. Its bytes were let go as they came.
    private var isTooLong = false

    /// The line `next` stopped at, or null when it is not one JSON object.
    fun json(): BackupJson.Object? {
        if (isTooLong) return null
        return try { BackupJson.parse(line, length) as? BackupJson.Object } catch (_: BackupJson.Malformed) { null }
    }

    /// False at the end of the file.
    fun next(): Boolean {
        while (true) {
            length = 0
            isTooLong = false
            var isEnded = false
            while (!isEnded) {
                if (at == filled) {
                    fill()
                    if (filled == 0) break
                }
                var stop = at
                while (stop < filled && chunk[stop] != '\n'.code.toByte()) stop += 1
                isEnded = stop < filled
                if (isTooLong || length + stop - at > BackupFormat.maxLineBytes) isTooLong = true
                else append(stop)
                at = if (isEnded) stop + 1 else stop
            }
            if (isTooLong || !isBlank()) return true
            // Blank, or the end of the file.
            if (!isEnded) return false
        }
    }

    private fun append(stop: Int) {
        val needed = length + stop - at
        if (needed > line.size) line = line.copyOf(minOf(maxOf(needed, line.size * 2), BackupFormat.maxLineBytes))
        chunk.copyInto(line, length, at, stop)
        length = needed
    }

    private fun isBlank(): Boolean {
        for (index in 0 until length) {
            val byte = line[index].toInt()
            if (byte != 0x20 && byte != 0x09 && byte != 0x0D) return false
        }
        return true
    }

    private fun fill() {
        val isFirst = total == 0L
        at = 0
        // Filled to the brim, so that a mark at the front is never split across two reads.
        filled = 0
        while (filled < chunk.size) {
            val read = stream.read(chunk, filled, chunk.size - filled)
            if (read < 0) break
            filled += read
        }
        total += filled
        if (total > BackupFormat.maxFileBytes) throw BackupRefusal.fileTooLarge
        // Some editors put a byte order mark in front of a text file.
        if (isFirst && filled >= 3 && chunk[0] == 0xEF.toByte() && chunk[1] == 0xBB.toByte() &&
            chunk[2] == 0xBF.toByte()
        ) at = 3
    }
}

// MARK: - Rows and JSON

private fun time(instant: Instant): BackupJson = BackupJson.Number(instant.toEpochMilli().toDouble())
private fun id(id: UUID): BackupJson = BackupJson.Text(id.toString().uppercase(Locale.ROOT))

/// A stored blob, or null for an empty column, which is not in the file at all.
private fun blob(text: String): BackupJson? = if (text.isEmpty()) null else BackupJson.parse(text)

/// Checked fields only: the fallbacks are for the compiler.
private class Fields(private val members: Map<String, BackupJson>) {
    operator fun get(key: String): BackupJson? = members[key]
    fun string(key: String): String = (members[key] as? BackupJson.Text)?.value ?: ""
    fun optionalDouble(key: String): Double? = (members[key] as? BackupJson.Number)?.value
    fun double(key: String): Double = optionalDouble(key) ?: 0.0
    fun optionalInt(key: String): Int? = optionalDouble(key)?.toInt()
    fun int(key: String): Int = optionalInt(key) ?: 0
    fun bool(key: String): Boolean = (members[key] as? BackupJson.Flag)?.value ?: false
    fun instant(key: String): Instant = Instant.ofEpochMilli(double(key).toLong())
    fun optionalID(key: String): UUID? = (members[key] as? BackupJson.Text)?.let { UUID.fromString(it.value) }
    fun id(key: String): UUID = optionalID(key) ?: UUID.randomUUID()
    fun blob(key: String): String = members[key]?.text ?: ""
    fun obj(key: String): Fields = Fields((members[key] as? BackupJson.Object)?.members ?: emptyMap())
    fun objects(key: String): List<Fields> = (members[key] as? BackupJson.Items)?.elements.orEmpty()
        .mapNotNull { (it as? BackupJson.Object)?.let { found -> Fields(found.members) } }

    /// The builder finds a set by its id, so one that already came gets a new one.
    fun sets(key: String): String {
        if (key !in members) return ""
        val ids = HashSet<UUID>()
        return BackupJson.Items(objects(key).map { set ->
            val given = set.optionalID("id")
            BackupJson.Object(if (given == null || ids.add(given)) set.members else set.members + ("id" to id(UUID.randomUUID())))
        }).text
    }

    fun row(kind: BackupRow.Kind): BackupRow = when (kind) {
        BackupRow.Kind.routine -> BackupRoutine(
            id = id("id"),
            name = string("name"),
            handModeRaw = string("handModeRaw"),
            startingHandRaw = string("startingHandRaw"),
            holdSeconds = int("holdSeconds"),
            restSeconds = int("restSeconds"),
            setBreakSeconds = int("setBreakSeconds"),
            leadInSeconds = int("leadInSeconds"),
            thresholdKg = double("thresholdKg"),
            waitForReleaseBeforeRest = bool("waitForReleaseBeforeRest"),
            pausesOutsideTargetBand = bool("pausesOutsideTargetBand"),
            pausesAboveTargetBand = bool("pausesAboveTargetBand"),
            targetLoPercent = optionalDouble("targetLoPercent"),
            targetHiPercent = optionalDouble("targetHiPercent"),
            setsData = sets("setsData"),
            sessionsPerDay = int("sessionsPerDay"),
            remindersData = blob("remindersData"),
            parkedRemindersData = blob("parkedRemindersData"),
            remindersEnabled = bool("remindersEnabled"),
            isOnDemand = bool("isOnDemand"),
            sortIndex = int("sortIndex"),
            createdAt = instant("createdAt"),
            updatedAt = instant("updatedAt"),
        )
        BackupRow.Kind.workout -> BackupWorkout(
            id = id("id"),
            startedAt = instant("startedAt"),
            finishedAt = instant("finishedAt"),
            dayKey = int("dayKey"),
            templateID = optionalID("templateID"),
            templateName = string("templateName"),
            planData = blob("planData"),
            resultsData = blob("resultsData"),
            sessionsPerDayTarget = int("sessionsPerDayTarget"),
            totalHeldSeconds = double("totalHeldSeconds"),
            peakKg = double("peakKg"),
            avgKg = double("avgKg"),
            completedReps = int("completedReps"),
            plannedReps = int("plannedReps"),
            rpe = optionalInt("rpe"),
            fingerStrainRaw = optionalInt("fingerStrainRaw"),
            durationMinutes = optionalInt("durationMinutes"),
            notes = string("notes"),
            kindRaw = string("kindRaw"),
        )
        BackupRow.Kind.max -> BackupMax(
            id = id("id"),
            edgeMM = int("edgeMM"),
            fingersRaw = string("fingersRaw"),
            positionRaw = string("positionRaw"),
            kg = double("kg"),
            recordedAt = instant("recordedAt"),
            sourceRaw = string("sourceRaw"),
            sideRaw = string("sideRaw"),
            note = string("note"),
            durationSeconds = int("durationSeconds"),
        )
        BackupRow.Kind.criticalForce -> BackupCriticalForce(
            id = id("id"),
            edgeMM = int("edgeMM"),
            fingersRaw = string("fingersRaw"),
            positionRaw = string("positionRaw"),
            sideRaw = string("sideRaw"),
            recordedAt = instant("recordedAt"),
            protocolKey = string("protocolKey"),
            criticalForceKg = double("criticalForceKg"),
            wPrimeKgS = double("wPrimeKgS"),
            peakKg = double("peakKg"),
            endForceKg = optionalDouble("endForceKg"),
            repsRun = int("repsRun"),
            restsKept = int("restsKept"),
            restsTotal = int("restsTotal"),
            bodyMassKg = optionalDouble("bodyMassKg"),
            maxAtTestKg = optionalDouble("maxAtTestKg"),
            repsData = blob("repsData"),
            traceData = Base64.getDecoder().decode(string("traceData")),
            note = string("note"),
        )
    }
}

/// Unchecked, or null when a stored blob is not JSON.
private fun BackupRow.json(): BackupJson? = try {
    val columns = columns() + ("type" to BackupJson.Text(kind.rawValue))
    BackupJson.Object(buildMap { for ((key, value) in columns) if (value != null) put(key, value) })
} catch (_: BackupJson.Malformed) {
    null
}

private fun BackupRow.columns(): Map<String, BackupJson?> = when (this) {
    is BackupRoutine -> mapOf(
        "id" to id(id),
        "name" to BackupJson.Text(name),
        "handModeRaw" to BackupJson.Text(handModeRaw),
        "startingHandRaw" to BackupJson.Text(startingHandRaw),
        "holdSeconds" to BackupJson.whole(holdSeconds),
        "restSeconds" to BackupJson.whole(restSeconds),
        "setBreakSeconds" to BackupJson.whole(setBreakSeconds),
        "leadInSeconds" to BackupJson.whole(leadInSeconds),
        "thresholdKg" to BackupJson.Number(thresholdKg),
        "waitForReleaseBeforeRest" to BackupJson.Flag(waitForReleaseBeforeRest),
        "pausesOutsideTargetBand" to BackupJson.Flag(pausesOutsideTargetBand),
        "pausesAboveTargetBand" to BackupJson.Flag(pausesAboveTargetBand),
        "targetLoPercent" to targetLoPercent?.let { BackupJson.Number(it) },
        "targetHiPercent" to targetHiPercent?.let { BackupJson.Number(it) },
        "setsData" to blob(setsData),
        "sessionsPerDay" to BackupJson.whole(sessionsPerDay),
        "remindersData" to blob(remindersData),
        "parkedRemindersData" to blob(parkedRemindersData),
        "remindersEnabled" to BackupJson.Flag(remindersEnabled),
        "isOnDemand" to BackupJson.Flag(isOnDemand),
        "sortIndex" to BackupJson.whole(sortIndex),
        "createdAt" to time(createdAt),
        "updatedAt" to time(updatedAt),
    )
    is BackupWorkout -> mapOf(
        "id" to id(id),
        "startedAt" to time(startedAt),
        "finishedAt" to time(finishedAt),
        "dayKey" to BackupJson.whole(dayKey),
        "templateID" to templateID?.let { id(it) },
        "templateName" to BackupJson.Text(templateName),
        "planData" to blob(planData),
        "resultsData" to blob(resultsData),
        "sessionsPerDayTarget" to BackupJson.whole(sessionsPerDayTarget),
        "totalHeldSeconds" to BackupJson.Number(totalHeldSeconds),
        "peakKg" to BackupJson.Number(peakKg),
        "avgKg" to BackupJson.Number(avgKg),
        "completedReps" to BackupJson.whole(completedReps),
        "plannedReps" to BackupJson.whole(plannedReps),
        "rpe" to rpe?.let { BackupJson.whole(it) },
        "fingerStrainRaw" to fingerStrainRaw?.let { BackupJson.whole(it) },
        "durationMinutes" to durationMinutes?.let { BackupJson.whole(it) },
        "notes" to BackupJson.Text(notes),
        "kindRaw" to BackupJson.Text(kindRaw),
    )
    is BackupMax -> mapOf(
        "id" to id(id),
        "edgeMM" to BackupJson.whole(edgeMM),
        "fingersRaw" to BackupJson.Text(fingersRaw),
        "positionRaw" to BackupJson.Text(positionRaw),
        "kg" to BackupJson.Number(kg),
        "recordedAt" to time(recordedAt),
        "sourceRaw" to BackupJson.Text(sourceRaw),
        "sideRaw" to BackupJson.Text(sideRaw),
        "note" to BackupJson.Text(note),
        "durationSeconds" to BackupJson.whole(durationSeconds),
    )
    is BackupCriticalForce -> mapOf(
        "id" to id(id),
        "edgeMM" to BackupJson.whole(edgeMM),
        "fingersRaw" to BackupJson.Text(fingersRaw),
        "positionRaw" to BackupJson.Text(positionRaw),
        "sideRaw" to BackupJson.Text(sideRaw),
        "recordedAt" to time(recordedAt),
        "protocolKey" to BackupJson.Text(protocolKey),
        "criticalForceKg" to BackupJson.Number(criticalForceKg),
        "wPrimeKgS" to BackupJson.Number(wPrimeKgS),
        "peakKg" to BackupJson.Number(peakKg),
        "endForceKg" to endForceKg?.let { BackupJson.Number(it) },
        "repsRun" to BackupJson.whole(repsRun),
        "restsKept" to BackupJson.whole(restsKept),
        "restsTotal" to BackupJson.whole(restsTotal),
        "bodyMassKg" to bodyMassKg?.let { BackupJson.Number(it) },
        "maxAtTestKg" to maxAtTestKg?.let { BackupJson.Number(it) },
        "repsData" to blob(repsData),
        "traceData" to if (traceData.isEmpty()) null else BackupJson.Text(Base64.getEncoder().encodeToString(traceData)),
        "note" to BackupJson.Text(note),
    )
}
