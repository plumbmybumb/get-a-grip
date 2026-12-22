// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.engine

import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Base64
import java.util.zip.Inflater
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/// An exercise somebody named, stored as a grip position behind a tilde. The names fixture
/// is shared with Tests/CustomExerciseTests.swift.
class CustomExerciseTests {
    private val wrist = GripSpec(position = GripPosition.exercise("Wrist flexion")!!)
    private val key = "20||~Wrist flexion"

    // MARK: - The name

    @Test
    fun everyDifficultNameIsCleanedAsTheSharedFixtureSays() {
        val cases = Fixtures.load("keys/exercise-names.json").jsonArray.map { it.jsonObject }
        assertTrue(cases.size >= 60, "the fixture lost its cases")
        for (row in cases) {
            val label = row.getValue("name").jsonPrimitive.content
            val input = row.getValue("input").jsonPrimitive.content
            val clean = row.getValue("clean").jsonPrimitive.contentOrNull
            assertEquals(clean ?: "", ExerciseName.cleaned(input), label)
            val position = GripPosition.exercise(input)
            assertEquals(clean?.let { "~$it" }, position?.rawValue, label)
            if (clean == null || position == null) continue
            assertEquals(clean, ExerciseName.cleaned(clean), "$label: twice")
            assertTrue(clean.codePointCount(0, clean.length) <= ExerciseName.maxScalars, label)
            assertEquals(clean, position.exerciseName, label)
            assertTrue(position.hasCleanName, label)
            // Only a name that was already clean is one another build may send.
            assertEquals(input == clean, GripPosition("~$input").hasCleanName, label)
        }
    }

    /// Not in the shared fixture: a Swift string cannot hold half a surrogate pair.
    @Test
    fun halfASurrogatePairIsDropped() {
        assertEquals("Wrist", ExerciseName.cleaned("Wr\uD83Dist\uDE00"))
        assertNull(GripPosition.exercise("\uD83D"))
        assertFalse(GripPosition("~Wr\uD83Dist").hasCleanName)
    }

    // MARK: - The grip

    @Test
    fun anExerciseHasNoEdgeAndNoFingersThroughEveryDoor() {
        assertEquals(key, wrist.key)
        assertEquals(wrist, GripSpec(35, FingerSet.frontTwo, wrist.position))
        assertEquals(wrist, wrist.withEdgeMM(8).withFingers(FingerSet.of(listOf(FingerSet.index, FingerSet.thumb))))
        val becomes = GripSpec(12, FingerSet.frontTwo, GripPosition.pinch).withPosition(wrist.position)
        assertEquals(wrist, becomes)
        assertTrue(becomes.fingers.isEmpty)
    }

    @Test
    fun leavingAnExerciseGivesTheHandBack() {
        assertEquals(GripSpec(), wrist.withPosition(GripPosition.halfCrimp))
        assertEquals("20|IMRLT|pinch", wrist.withPosition(GripPosition.pinch).key)
        assertEquals("15|IMRL|openHand", GripSpec(15, FingerSet.of(emptyList()), GripPosition.openHand).key)
    }

    @Test
    fun anExerciseIsItsNameInEveryForm() {
        assertEquals("Wrist flexion", wrist.position.name)
        assertEquals("Wrist flexion", wrist.position.shortName)
        for (form in listOf(wrist.line, wrist.displayName, wrist.shortName, wrist.spoken, AnalysisExport.gripCode(wrist))) {
            // Plain spaces too, so a long name can wrap.
            assertEquals("Wrist flexion", form)
        }
        assertEquals("Wrist flexion", AnalysisExport.positionCode(wrist.position))
        assertEquals("an exercise the climber named", AnalysisExport.positionEnglish(wrist.position))
        assertNull(GripPosition.fingerCurl.exerciseName)
        assertFalse(GripPosition.halfCrimp.hasCleanName)
        assertFalse(GripPosition("~").hasCleanName)
    }

    @Test
    fun anExerciseHasNoSayInTheRoutinesEdge() {
        fun edges(vararg grips: GripSpec): Pair<Int?, String?> {
            val draft = RoutineDraft().let { it.copy(plan = it.plan.copy(sets = grips.map { grip -> SetPlan(grip = grip) })) }
            return PlanMath.sharedEdgeMM(draft.plan) to
                RoutineSummary.previewing(draft).edgeLine?.let(DisplayText::plain)
        }
        assertEquals(15 to "15 mm", edges(wrist, GripSpec(15), wrist))
        assertEquals(null to "15–10 mm", edges(wrist, GripSpec(15), wrist, GripSpec(10)))
        assertEquals(null to null, edges(wrist, wrist))
        assertEquals(20 to "20 mm", edges(GripSpec(), GripSpec()))
    }

    @Test
    fun aRoutineOfOnlyExercisesSaysNothingAboutAnEdge() {
        val draft = RoutineDraft().let { it.copy(plan = it.plan.copy(sets = listOf(SetPlan(grip = wrist)))) }
        val summary = RoutineSummary.previewing(draft)
        assertTrue(DisplayText.plain(summary.metaLine).startsWith("1 set · "), summary.metaLine)
        assertEquals(true, summary.signatureFingers?.isEmpty)
    }

    @Test
    fun anExercisesTargetComesFromItsOwnMaxOnly() {
        val plan = SessionPlan(targetLoPercent = 0.5, targetHiPercent = 0.5)
        val set = SetPlan(grip = wrist)
        val maxes = MaxTable()
        maxes.record(80.0, GripSpec().key, Side.both)
        assertNull(PlanMath.targetBand(set, plan, Side.left, maxes))
        maxes.record(20.0, wrist.key, Side.both)
        assertEquals(10.0..10.0, PlanMath.targetBand(set, plan, Side.left, maxes))
    }

    // MARK: - The share code

    private fun payload(draft: RoutineDraft): String {
        val fragment = assertNotNull(RoutineShare.url(draft)).substringAfter('#')
        val inflater = Inflater(true)
        inflater.setInput(Base64.getUrlDecoder().decode(fragment))
        val buffer = ByteArray(64 * 1024)
        val length = inflater.inflate(buffer)
        inflater.end()
        return String(buffer, 0, length, Charsets.UTF_8)
    }

    private fun RoutineDraft.adding(set: SetPlan) = copy(plan = plan.copy(sets = plan.sets + set))

    @Test
    fun onlyARoutineWithAnExerciseNeedsTheNewerVersion() {
        assertTrue(payload(RoutineDraft.starter).endsWith("\"v\":1}"))
        // A set with no pulls travels too, and an older build would refuse its name.
        val draft = RoutineDraft.starter.adding(SetPlan(grip = wrist, repsPerSide = 0))
        assertTrue(payload(draft).endsWith("\"v\":2}"))
        assertEquals(wrist, RoutineShare.draft(assertNotNull(RoutineShare.url(draft))).plan.sets.last().grip)
        assertEquals(1, RoutineShare.version(RoutineDraft.starter.plan))
    }

    @Test
    fun aNameThatIsNotCleanMakesNoCode() {
        for (raw in listOf("~", "~ Wrist", "~Front|back", "~Fle\u0301chisseurs", "~Wrist\u200F", "~" + "a".repeat(33))) {
            assertNull(RoutineShare.url(RoutineDraft().adding(SetPlan(grip = GripSpec(position = GripPosition(raw))))), raw)
        }
    }
}
