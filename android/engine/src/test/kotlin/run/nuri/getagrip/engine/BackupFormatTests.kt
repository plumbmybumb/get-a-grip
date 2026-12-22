// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.lang.reflect.Modifier
import java.time.Instant
import java.util.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/// The backup file. `Fixtures/backup/` is shared with `BackupFormatTests.swift`: the sample is
/// a file both apps must write byte for byte, and the cases are what both must make of a line
/// or a file that is damaged, hostile or from a later version.
class BackupFormatTests {

    // MARK: - Reading a whole file

    private class Outcome(
        val refusal: BackupRefusal? = null,
        val header: BackupHeader? = null,
        val rows: List<BackupRow> = emptyList(),
        val counts: BackupCounts = BackupCounts(),
        val skippedRows: Int = 0,
        val skippedFields: Int = 0,
    )

    private fun read(data: ByteArray, now: Instant = BackupSample.now): Outcome = read(ByteArrayInputStream(data), now)
    private fun read(text: String, now: Instant = BackupSample.now): Outcome = read(text.toByteArray(), now)

    private fun read(stream: InputStream, now: Instant = BackupSample.now): Outcome = try {
        val reader = BackupReader(stream, now)
        val rows = mutableListOf<BackupRow>()
        while (true) rows.add(reader.next() ?: break)
        assertNull(reader.next(), "the end stays the end")
        Outcome(null, reader.header, rows, reader.counts, reader.skippedRows, reader.skippedFields)
    } catch (refusal: BackupRefusal) {
        Outcome(refusal)
    }

    /// A last line that counts `rows` lines.
    private fun end(rows: Int): String = """{"criticalForce":0,"max":$rows,"routine":0,"type":"end","workout":0}"""

    private val headerLine = String(BackupWriter(BackupSample.header).firstLine)

    // MARK: - The two platforms

    @Test
    fun theSampleIsWrittenByteForByte() {
        val expected = File(Fixtures.root, "backup/sample.jsonl")
        val (data, leftOut) = BackupSample.file(BackupSample.rows)
        assertEquals(0, leftOut)
        assertEquals(expected.readText(), String(data))
        assertContentEquals(expected.readBytes(), data)
    }

    @Test
    fun theSampleReadsBackAsItsRows() {
        val outcome = read(File(Fixtures.root, "backup/sample.jsonl").readBytes())
        assertNull(outcome.refusal)
        assertEquals(BackupCounts(routines = 2, workouts = 2, maxes = 2, criticalForces = 1), outcome.counts)
        assertEquals(0, outcome.skippedRows + outcome.skippedFields)
        assertEquals(BackupSample.header, outcome.header)
        // All but the test, whose trace a data class compares by reference.
        assertEquals(BackupSample.rows.dropLast(1), outcome.rows.dropLast(1))
        val test = outcome.rows.last() as BackupCriticalForce
        assertContentEquals(BackupSample.test.traceData, test.traceData)
        assertEquals(BackupSample.test.copy(traceData = test.traceData), test)
        assertContentEquals(BackupSample.file(BackupSample.rows).first, BackupSample.file(outcome.rows).first)
        assertEquals(BackupSample.pulls, BlobCodec.decodeArray((outcome.rows[2] as BackupWorkout).resultsData) { RepSummary.fromJson(it) })
    }

    private val cases = Fixtures.load("backup/cases.json").jsonObject
    private val casesNow = Instant.ofEpochMilli(cases.getValue("now").jsonPrimitive.content.toLong())
    private val lines = cases.getValue("lines").jsonObject.mapValues { it.value.jsonPrimitive.content }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
    private fun JsonObject.count(key: String): Int = this[key]?.jsonPrimitive?.int ?: 0

    @Test
    fun everyLineReadsAsTheSharedCasesSay() {
        val rows = cases.getValue("rows").jsonArray.map { it.jsonObject }
        assertTrue(rows.size >= 450, "the fixture lost its cases")
        for (test in rows) {
            val name = test.text("name")!!
            val base = lines.getValue(test.text("row")!!)
            val find = test.text("find")!!
            assertTrue(find in base, name)
            val line = base.replaceFirst(find, test.text("put")!!)
            val outcome = read(listOf(lines.getValue("header"), line, end(1), "").joinToString("\n"), casesNow)
            assertNull(outcome.refusal, name)
            val reads = test.text("reads")
            if (reads == null) {
                assertEquals(1, outcome.skippedRows, name)
                assertTrue(outcome.rows.isEmpty(), name)
                continue
            }
            assertEquals(test.count("skippedFields"), outcome.skippedFields, name)
            val row = assertNotNull(outcome.rows.firstOrNull(), "$name: skipped")
            val written = BackupWriter(BackupHeader(exportedAt = casesNow)).line(row)
            assertEquals(base.replaceFirst(find, reads) + "\n", written?.let { String(it) }, name)
        }
    }

    @Test
    fun everyFileReadsAsTheSharedCasesSay() {
        val files = cases.getValue("files").jsonArray.map { it.jsonObject }
        assertTrue(files.size >= 60, "the fixture lost its cases")
        for (test in files) {
            val name = test.text("name")!!
            val data = test.text("base64")?.let { Base64.getDecoder().decode(it) } ?: run {
                val ending = test.text("ending") ?: "\n"
                val given = (test.getValue("lines") as JsonArray).map { it.jsonPrimitive.content }
                    .map { if (it.startsWith("@")) lines[it.drop(1)] ?: it else it }
                (given.joinToString(ending) + if (test.text("closed") == "false") "" else ending).toByteArray()
            }
            val outcome = read(data, casesNow)
            assertEquals(test.text("refusal"), outcome.refusal?.javaClass?.simpleName, name)
            if (outcome.refusal != null) continue
            val counts = outcome.counts
            assertEquals(
                test.getValue("counts").jsonArray.map { it.jsonPrimitive.int },
                listOf(counts.routines, counts.workouts, counts.maxes, counts.criticalForces), name,
            )
            assertEquals(counts.total, outcome.rows.size, name)
            assertEquals(test.count("skippedRows"), outcome.skippedRows, name)
            assertEquals(test.count("skippedFields"), outcome.skippedFields, name)
            if ("body weight" in name || "name to clean" in name) {
                assertEquals(test.text("profileName"), outcome.header?.profileName, name)
                assertEquals(test.text("bodyMassKg")?.toDouble(), outcome.header?.bodyMassKg, name)
            }
            // Of the first routine's sets: an id, "new" or "none".
            val setIDs = test["setIDs"]?.jsonArray?.map { it.jsonPrimitive.content } ?: continue
            val sets = BlobCodec.parse((outcome.rows.first() as BackupRoutine).setsData) as JsonArray
            val ids = sets.map { it.jsonObject.text("id") }
            assertEquals(setIDs, ids.map { if (it == null) "none" else if (it in setIDs) it else "new" }, name)
            assertEquals(ids.size, ids.toSet().size, name)
        }
    }

    /// What all rows of a file may hold together: `most` times `element`, `each` in a row,
    /// where `put` has a `*`. A `#` in one is its number.
    @Test
    fun aWholeFileHoldsNoMoreThanTheSharedCasesSay() {
        val limits = cases.getValue("limits").jsonArray.map { it.jsonObject }
        assertTrue(limits.size >= 8, "the fixture lost its cases")
        for (test in limits) {
            val name = test.text("name")!!
            val base = lines.getValue(test.text("row")!!)
            val find = test.text("find")!!
            assertTrue(find in base, name)
            fun row(first: Int, count: Int): String {
                val elements = (first until first + count).joinToString(",") { test.text("element")!!.replace("#", "$it") }
                return base.replace(find, test.text("put")!!.replace("*", elements))
                    .replace(Regex("\"id\":\"[^\"]*\""), "\"id\":\"${BackupSample.id(first)}\"")
            }
            fun file(rows: List<String>): String =
                (listOf(lines.getValue("header")) + rows + end(rows.size) + "").joinToString("\n")
            val most = test.count("most")
            val rows = (0 until most step test.count("each")).map { row(it, test.count("each")) }
            val oneMore = row(most, 1)
            val full = read(file(rows))
            assertNull(full.refusal, name)
            assertEquals(rows.size, full.rows.size, name)
            assertEquals(BackupRefusal.tooManyRows, read(file(rows + oneMore)).refusal, name)
            // The writer leaves out what the reader would refuse the file for.
            val (written, leftOut) = BackupSample.file(full.rows + read(file(listOf(oneMore))).rows)
            assertEquals(1, leftOut, name)
            assertEquals(rows.size, read(written).rows.size, name)
        }
    }

    // MARK: - Limits too large for a fixture

    @Test
    fun aLineAtTheLimitIsReadAndOnePastItIsSkipped() {
        val row = lines.getValue("max")
        for ((extra, expected) in listOf(0 to 1, 1 to 0)) {
            val line = row + " ".repeat(BackupFormat.maxLineBytes - row.length + extra)
            val outcome = read(headerLine + line + "\n" + end(1))
            assertNull(outcome.refusal)
            assertEquals(expected, outcome.counts.maxes)
            assertEquals(1 - expected, outcome.skippedRows)
        }
        val blank = " ".repeat(BackupFormat.maxLineBytes + 1)
        assertEquals(BackupRefusal.notABackup, read(blank + "\n" + headerLine + end(0)).refusal)
    }

    @Test
    fun aFileAtTheLimitIsReadAndOneBytePastItIsRefused() {
        val file = File.createTempFile("backup", ".jsonl")
        val last = "\n" + end(1)
        try {
            for ((extra, refusal) in listOf(0 to null, 1 to BackupRefusal.fileTooLarge)) {
                // One endless line of nothing, which takes no room on disk.
                RandomAccessFile(file, "rw").use {
                    it.setLength(0)
                    it.write(headerLine.toByteArray())
                    it.seek((BackupFormat.maxFileBytes + extra - last.length).toLong())
                    it.write(last.toByteArray())
                }
                val outcome = file.inputStream().use { read(it) }
                assertEquals(refusal, outcome.refusal)
                assertEquals(if (refusal == null) 1 else 0, outcome.skippedRows)
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun oneRowPastTheLimitOfItsKindRefusesTheFile() {
        val limits = listOf(
            BackupRow.Kind.routine to 200, BackupRow.Kind.workout to 20_000,
            BackupRow.Kind.max to 20_000, BackupRow.Kind.criticalForce to 2_000,
        )
        for ((kind, limit) in limits) {
            assertEquals(limit, kind.maxRows)
            val line = """{"type":"${kind.rawValue}"}""" + "\n"
            val full = headerLine + line.repeat(limit)
            val outcome = read(full + end(limit))
            assertNull(outcome.refusal, "$kind")
            assertEquals(limit, outcome.skippedRows, "$kind")
            assertEquals(BackupRefusal.tooManyRows, read(full + line + end(limit + 1)).refusal, "$kind")
        }
    }

    @Test
    fun aNumberAtTheLimitIsReadAndALongerOneIsSkipped() {
        val row = lines.getValue("max")
        val limit = BackupFormat.maxNumberLength
        for ((length, expected) in listOf(limit to 1, limit + 1 to 0, 500_000 to 0)) {
            for (number in listOf("40." + "0".repeat(length - 3), "4e" + "0".repeat(length - 3) + "1")) {
                val outcome = read(headerLine + row.replace("\"kg\":40", "\"kg\":$number") + "\n" + end(1))
                assertEquals(expected, outcome.counts.maxes, "$length")
                assertEquals(1 - expected, outcome.skippedRows, "$length")
            }
        }
    }

    @Test
    fun pullsAtTheLimitAreKept() {
        fun list(element: String, count: Int): String = List(count) { element }.joinToString(",", "[", "]")
        for ((extra, isKept) in listOf(0 to true, 1 to false)) {
            val writer = BackupWriter(BackupSample.header)
            val workout = BackupSample.session.copy(resultsData = list("{}", BackupFormat.maxPulls + extra))
            val pull = """{"coverage":0,"impulseKgS":0,"index":0,"peakKg":0}"""
            val test = BackupSample.test.copy(repsData = list(pull, BackupFormat.maxCriticalForcePulls + extra))
            assertEquals(isKept, writer.line(workout) != null)
            assertEquals(isKept, writer.line(test) != null)
        }
    }

    @Test
    fun aTraceAtTheLimitIsKept() {
        for ((count, isKept) in listOf(BackupFormat.maxTraceBytes to true, BackupFormat.maxTraceBytes + 1 to false)) {
            val row = BackupSample.test.copy(traceData = ByteArray(count) { 7 })
            assertEquals(isKept, BackupWriter(BackupSample.header).line(row) != null)
        }
    }

    // MARK: - Damage

    @Test
    fun aFileCutAnywhereIsRefused() {
        val whole = BackupSample.file(BackupSample.rows).first
        // Only the last line break can go.
        assertNull(read(whole.copyOf(whole.size - 1)).refusal)
        for (length in 0 until whole.size - 1) assertNotNull(read(whole.copyOf(length)).refusal, "cut at $length")
    }

    /// Whatever a changed byte does, nothing throws but a refusal, and anything still accepted
    /// is something the writer would have written.
    @Test
    fun changedBytesNeverGetAnythingPastTheCheck() {
        val random = Random(16)
        val whole = BackupSample.file(BackupSample.rows).first.toList()
        repeat(4_000) {
            val bytes = whole.toMutableList()
            repeat(random.nextInt(1, 7)) {
                val at = random.nextInt(bytes.size)
                when (random.nextInt(4)) {
                    0 -> bytes[at] = random.nextInt(256).toByte()
                    1 -> bytes[at] = "0123456789-.e\"{}[],:\\".random(random).code.toByte()
                    2 -> bytes.removeAt(at)
                    else -> bytes.add(at, bytes[at])
                }
            }
            val outcome = read(bytes.toByteArray())
            val (again, leftOut) = BackupSample.file(outcome.rows)
            assertEquals(0, leftOut)
            assertContentEquals(again, BackupSample.file(read(again).rows).first)
        }
    }

    @Test
    fun aStreamThatFailsIsNotARefusal() {
        val broken = object : InputStream() {
            override fun read(): Int = throw IOException("gone")
        }
        assertFailsWith<IOException> { BackupReader(broken, BackupSample.now) }
    }

    /// A provider may hand over a few bytes at a time.
    @Test
    fun aStreamInSmallPiecesReadsTheSame() {
        val whole = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + BackupSample.file(BackupSample.rows).first
        val slow = object : InputStream() {
            private var at = 0
            override fun read(): Int = if (at < whole.size) whole[at++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val byte = read()
                if (byte < 0) return -1
                b[off] = byte.toByte()
                return 1
            }
        }
        assertEquals(BackupSample.rows.size, read(slow).rows.size)
    }

    // MARK: - Writing

    @Test
    fun aRowThatCannotGoInIsCounted() {
        val writer = BackupWriter(BackupSample.header)
        assertNotNull(writer.line(BackupSample.peak))
        assertNull(writer.line(BackupSample.peak), "an id that already went in")
        assertNull(writer.line(BackupSample.exerciseMax.copy(kg = Double.NaN)))
        assertNull(writer.line(BackupSample.exerciseMax.copy(kg = Double.POSITIVE_INFINITY)))
        assertNull(writer.line(BackupSample.session.copy(resultsData = "[{")))
        assertNull(writer.line(BackupSample.session.copy(resultsData = "\uFFFD")))
        assertNull(writer.line(BackupSample.climb.copy(startedAt = Instant.EPOCH)))
        assertEquals(6, writer.leftOut)
        assertEquals(BackupCounts(maxes = 1), writer.counts)
        assertNotNull(writer.line(BackupSample.session), "a refused row does not take its id")
        assertEquals("""{"criticalForce":0,"max":1,"routine":0,"type":"end","workout":1}""" + "\n", String(writer.lastLine))
    }

    @Test
    fun aLongNameOrNoteIsCutAndNeverLosesTheRow() {
        val row = BackupSample.climb.copy(templateName = "a".repeat(5_000), notes = "b".repeat(50_000))
        val read = read(BackupSample.file(listOf(row)).first).rows.first() as BackupWorkout
        assertEquals(60, read.templateName.length)
        assertEquals(2_000, read.notes.length)
    }

    /// Kotlin can hold half a surrogate pair. A file cannot.
    @Test
    fun halfACharacterInANoteDoesNotDamageTheFile() {
        val row = BackupSample.climb.copy(notes = "a\uD83E", templateName = "\uDDD7b")
        val read = read(BackupSample.file(listOf(row)).first).rows.first() as BackupWorkout
        assertEquals("a?", read.notes)
        assertEquals("?b", read.templateName)
    }

    @Test
    fun aFullFileLeavesRowsOutAndStaysReadable() {
        val writer = BackupWriter(BackupSample.header, maxBytes = 1_200)
        val file = ByteArrayOutputStream()
        file.write(writer.firstLine)
        for (index in 0 until 20) writer.line(BackupSample.peak.copy(id = BackupSample.id(index)))?.let { file.write(it) }
        file.write(writer.lastLine)
        assertTrue(file.size() <= 1_200)
        assertTrue(writer.counts.maxes > 0)
        assertEquals(20, writer.counts.maxes + writer.leftOut)
        assertEquals(writer.counts, read(file.toByteArray()).counts)
    }

    @Test
    fun routinesPastTheLimitAreLeftOut() {
        val writer = BackupWriter(BackupSample.header)
        for (index in 0..BackupRow.Kind.routine.maxRows) writer.line(BackupSample.bareRoutine.copy(id = BackupSample.id(index)))
        assertEquals(200, writer.counts.routines)
        assertEquals(1, writer.leftOut)
    }

    /// Somebody's odd weight or name is not a reason to have no backup.
    @Test
    fun aHeaderIsAlwaysReadable() {
        for (kg in listOf(Double.NaN, -1.0, 0.0, 4.9e-324, 0.009, 1000.5, Double.POSITIVE_INFINITY)) {
            val header = BackupHeader(exportedAt = BackupSample.now, profileName = " \n", bodyMassKg = kg)
            assertEquals(BackupHeader(exportedAt = BackupSample.now), read(BackupSample.file(emptyList(), header).first).header)
        }
    }

    @Test
    fun fieldsFromALaterVersionInAStoredBlobAreCounted() {
        val writer = BackupWriter(BackupSample.header)
        assertNotNull(writer.line(BackupSample.routine.copy(setsData = """[{"later":1,"grip":{"later":2}}]""")))
        assertEquals(2, writer.leftOutFields)
        assertEquals(0, writer.leftOut)
    }

    // MARK: - Dates

    @Test
    fun aRoutineImportedWhereItWasMadeIsNotNewer() {
        val made = Instant.ofEpochSecond(1_766_299_999, 123_456_789)
        val read = read(BackupSample.file(listOf(BackupSample.routine.copy(updatedAt = made))).first).rows.first() as BackupRoutine
        assertFalse(BackupFormat.isNewer(read.updatedAt, made))
        assertFalse(BackupFormat.isNewer(made, read.updatedAt))
        assertTrue(BackupFormat.isNewer(read.updatedAt.plusMillis(1), made))
    }

    // MARK: - Nothing forgotten

    private fun stored(type: Class<*>): Set<String> =
        type.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }.map { it.name }.toSet()

    private fun known(fields: List<BackupField>): Set<String> = fields.map { it.name }.toSet()

    /// A new field in a stored blob has to be added to the format too, or a backup drops it.
    @Test
    fun theFormatKnowsEveryFieldOfEveryBlob() {
        fun blob(type: Class<*>) = stored(type).map { if (it == "targetBasisRaw") "targetBasis" else it }.toSet()
        assertEquals(blob(GripSpec::class.java), known(BackupFields.grip))
        assertEquals(blob(SetPlan::class.java), known(BackupFields.set))
        assertEquals(blob(SessionPlan::class.java), known(BackupFields.plan))
        assertEquals(blob(RepSummary::class.java), known(BackupFields.pull))
        assertEquals(blob(CriticalForceRep::class.java), known(BackupFields.criticalForcePull))
    }

    @Test
    fun aRowHasAFieldForEveryProperty() {
        for (row in BackupSample.rows) {
            assertEquals(stored(row.javaClass) + "type", known(BackupFields.of(row.kind)), "${row.kind}")
        }
    }
}
