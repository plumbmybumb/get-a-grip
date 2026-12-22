// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.MaxTable
import run.nuri.getagrip.engine.PlanMath
import run.nuri.getagrip.engine.RoutineDraft
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.ui.builder.BuilderDraft
import run.nuri.getagrip.ui.builder.BuilderPage
import run.nuri.getagrip.ui.builder.FineTuningValues
import run.nuri.getagrip.ui.builder.RoutineTargetKind
import run.nuri.getagrip.ui.builder.SetRowContext
import run.nuri.getagrip.ui.builder.inheritedTargetText
import run.nuri.getagrip.ui.builder.loadText
import run.nuri.getagrip.ui.builder.spokenOverride
import run.nuri.getagrip.ui.builder.timingOverrideText
import run.nuri.getagrip.ui.components.LadderMath
import run.nuri.getagrip.ui.units.WeightUnit
import run.nuri.getagrip.ui.units.WeightUnits

/// The three-page builder's non-drawing rules: the ladder's step, the routine-wide band, Custom
/// timing and the subtitle. Each is what a screenshot cannot show.
class BuilderPagesTests {
    private val hold = listOf(1.0, 3.0, 5.0, 7.0, 10.0, 12.0, 15.0, 20.0, 30.0, 45.0, 60.0)

    @Test fun theLadderStepsToItsNeighboursEvenFromATypedValue() {
        assertEquals(12.0, LadderMath.neighbour(hold, 10.0, up = true))
        assertEquals(7.0, LadderMath.neighbour(hold, 10.0, up = false))
        // A typed 22 sits between stops and steps to either side of itself.
        assertEquals(30.0, LadderMath.neighbour(hold, 22.0, up = true))
        assertEquals(20.0, LadderMath.neighbour(hold, 22.0, up = false))
        // The ends disable their button: nothing below 1, nothing above 60.
        assertNull(LadderMath.neighbour(hold, 1.0, up = false))
        assertNull(LadderMath.neighbour(hold, 60.0, up = true))
        // A typed value past the ladder still steps back onto it.
        assertEquals(60.0, LadderMath.neighbour(hold, 90.0, up = false))
    }

    @Test fun aBandEverySetSharesFoldsUpToTheRhythmPageAndBackDownOnSave() {
        val band = SetPlan(grip = GripSpec(), targetLoPercent = 0.2, targetHiPercent = 0.3)
        val draft = RoutineDraft(plan = SessionPlan(sets = listOf(band, band.copy(id = java.util.UUID.randomUUID()))))
        val opened = BuilderDraft.opening(draft)
        assertEquals(0.2..0.3, opened.plan.targetPercentBand)
        assertTrue(opened.plan.sets.none { it.hasPercentTarget })
        // Resolution is untouched in both directions.
        for (maxKg in listOf(null, 20.0, 60.0)) {
            for (i in draft.plan.sets.indices) {
                assertEquals(
                    PlanMath.targetBand(draft.plan.sets[i], draft.plan, maxKg),
                    PlanMath.targetBand(opened.plan.sets[i], opened.plan, maxKg),
                )
            }
        }
        val saved = opened.normalized
        assertNull(saved.plan.targetPercentBand)
        assertTrue(saved.plan.sets.all { it.targetPercentBand == 0.2..0.3 })
    }

    @Test fun kilogramsEverySetSharesFoldUpToTheRhythmPageAndBackDownOnSave() {
        val set = SetPlan(targetLoKg = 10.0, targetHiKg = 15.0)
        val draft = RoutineDraft(plan = SessionPlan(sets = listOf(set, set.copy(id = java.util.UUID.randomUUID()))))
        val opened = BuilderDraft.opening(draft)
        assertEquals(10.0..15.0, opened.plan.targetBand)
        assertTrue(opened.plan.sets.none { it.hasTarget })
        assertEquals(opened, BuilderDraft.opening(opened), "opening what is already open changes nothing")
        val saved = opened.normalized
        assertNull(saved.plan.targetBand)
        for (maxKg in listOf(null, 20.0, 60.0)) for (i in draft.plan.sets.indices) {
            val before = PlanMath.targetBand(draft.plan.sets[i], draft.plan, maxKg)
            assertEquals(before, PlanMath.targetBand(opened.plan.sets[i], opened.plan, maxKg))
            assertEquals(before, PlanMath.targetBand(saved.plan.sets[i], saved.plan, maxKg))
        }
    }

    /// A set's own target keeps the routine's kilograms from folding up: they stay on their sets.
    @Test fun aRoutineInKilogramsWithOneSetOfItsOwnOpensAsItRuns() {
        val own = SetPlan(targetLoPercent = 0.5, targetHiPercent = 0.6)
        val draft = RoutineDraft(plan = SessionPlan(sets = listOf(SetPlan(), own), targetLoKg = 10.0, targetHiKg = 15.0,
            targetLoPercent = 0.2, targetHiPercent = 0.3))
        val opened = BuilderDraft.opening(draft)
        assertNull(opened.plan.targetBand)
        assertNull(opened.plan.targetPercentBand)
        assertEquals(10.0..15.0, opened.plan.sets[0].targetBand)
        assertEquals(own, opened.plan.sets[1])
        for (maxKg in listOf(null, 40.0)) for (i in draft.plan.sets.indices) {
            assertEquals(PlanMath.targetBand(draft.plan.sets[i], draft.plan, maxKg),
                PlanMath.targetBand(opened.plan.sets[i], opened.plan, maxKg))
        }
    }

    @Test fun aRampOrAMixedTargetStaysOnTheSets() {
        val ramp = RoutineDraft(plan = SessionPlan(sets = listOf(
            SetPlan(targetLoPercent = 0.5, targetHiPercent = 0.6),
            SetPlan(targetLoPercent = 0.7, targetHiPercent = 0.8),
        )))
        assertEquals(ramp, BuilderDraft.promotingUniformBand(ramp))
        val kilograms = RoutineDraft(plan = SessionPlan(sets = listOf(
            SetPlan(targetLoPercent = 0.2, targetHiPercent = 0.3, targetLoKg = 5.0, targetHiKg = 6.0),
        )))
        assertEquals(kilograms, BuilderDraft.promotingUniformBand(kilograms))
        val oneWithout = RoutineDraft(plan = SessionPlan(sets = listOf(
            SetPlan(targetLoKg = 5.0, targetHiKg = 6.0), SetPlan())))
        assertEquals(oneWithout, BuilderDraft.promotingUniformBand(oneWithout))
    }

    // MARK: - What the target is expressed in

    private fun targeted(plan: SessionPlan = SessionPlan()) = RoutineDraft(plan = plan)

    @Test fun eachKindOfTargetClearsTheOthers() {
        val none = targeted(SessionPlan(sets = listOf(SetPlan())))
        assertEquals(RoutineTargetKind.None, BuilderDraft.routineTargetKind(none.plan))
        val ofMax = BuilderDraft.withRoutineTargetKind(none, RoutineTargetKind.PercentOfMax)
        assertEquals(0.2..0.3, ofMax.plan.targetPercentBand)
        assertEquals(RoutineTargetKind.PercentOfMax, BuilderDraft.routineTargetKind(ofMax.plan))

        // Between the percentages the numbers stay; a critical force has no length.
        val timed = BuilderDraft.withRoutineBasis(BuilderDraft.withRoutineBand(ofMax, 0.17..0.22), 10)
        val ofForce = BuilderDraft.withRoutineTargetKind(timed, RoutineTargetKind.PercentOfCriticalForce)
        assertEquals(RoutineTargetKind.PercentOfCriticalForce, BuilderDraft.routineTargetKind(ofForce.plan))
        assertEquals(0.17..0.22, ofForce.plan.targetPercentBand)
        assertNull(ofForce.plan.targetMaxSeconds)
        assertEquals(0.17..0.22,
            BuilderDraft.withRoutineTargetKind(ofForce, RoutineTargetKind.PercentOfMax).plan.targetPercentBand)

        val weight = BuilderDraft.withRoutineTargetKind(ofForce, RoutineTargetKind.Weight)
        assertEquals(RoutineTargetKind.Weight, BuilderDraft.routineTargetKind(weight.plan))
        assertEquals(10.0..15.0, weight.plan.targetBand)
        assertNull(weight.plan.targetPercentBand)
        assertNull(weight.plan.targetBasisRaw)

        // From kilograms a percentage starts over, and of the max: the critical force went with it.
        val again = BuilderDraft.withRoutineTargetKind(weight, RoutineTargetKind.PercentOfMax)
        assertEquals(RoutineTargetKind.PercentOfMax, BuilderDraft.routineTargetKind(again.plan))
        assertEquals(0.2..0.3, again.plan.targetPercentBand)
        assertNull(again.plan.targetBand)

        for (draft in listOf(ofMax, ofForce, weight)) {
            assertEquals(none, BuilderDraft.withRoutineTargetKind(draft, RoutineTargetKind.None))
        }
    }

    @Test fun theKindAlreadyChosenChangesNothing() {
        for (plan in listOf(
            SessionPlan(targetLoKg = 22.5, targetHiKg = 30.0),
            SessionPlan(targetLoPercent = 0.4, targetHiPercent = 0.6, targetMaxSeconds = 10),
            SessionPlan(targetLoPercent = 0.7, targetHiPercent = 0.8, targetBasisRaw = "criticalForce"),
            SessionPlan(),
        )) {
            val draft = targeted(plan)
            assertEquals(draft, BuilderDraft.withRoutineTargetKind(draft, BuilderDraft.routineTargetKind(plan)!!))
        }
    }

    /// "None" is only true when no set has a target of its own either; choosing it clears them.
    @Test fun aSetsOwnTargetIsNoKindOfTheRoutines() {
        val draft = targeted(SessionPlan(sets = listOf(SetPlan(targetLoKg = 5.0, targetHiKg = 6.0), SetPlan())))
        assertNull(BuilderDraft.routineTargetKind(draft.plan))
        val cleared = BuilderDraft.withRoutineTargetKind(draft, RoutineTargetKind.None)
        assertTrue(cleared.plan.sets.none { it.hasTarget })
        val weight = BuilderDraft.withRoutineTargetKind(draft, RoutineTargetKind.Weight)
        assertEquals(10.0..15.0, weight.plan.targetBand)
        assertTrue(weight.plan.sets.none { it.hasTarget }, "one load for every set")
    }

    @Test fun aPoundsUserStartsOnWholePoundsStoredExactly() {
        WeightUnits.current = WeightUnit.lb
        try {
            val band = BuilderDraft.withRoutineTargetKind(targeted(), RoutineTargetKind.Weight).plan.targetBand!!
            assertEquals(25 * 0.45359237, band.start)
            assertEquals(35 * 0.45359237, band.endInclusive)
        } finally {
            WeightUnits.current = WeightUnit.kg
        }
    }

    @Test fun theRoutineBandIsOneBandForEverySet() {
        val draft = RoutineDraft(plan = SessionPlan(sets = listOf(
            SetPlan(targetLoKg = 5.0, targetHiKg = 6.0),
            SetPlan(targetLoPercent = 0.5, targetHiPercent = 0.6),
        )))
        val banded = BuilderDraft.withRoutineBand(draft, 0.2..0.3)
        assertEquals(0.2..0.3, banded.plan.targetPercentBand)
        assertTrue(banded.plan.sets.none { it.hasTarget || it.hasPercentTarget })
        val cleared = BuilderDraft.withRoutineBand(banded, null)
        assertNull(cleared.plan.targetPercentBand)
        assertEquals(draft.copy(plan = draft.plan.copy(sets = banded.plan.sets, targetLoKg = 10.0, targetHiKg = 15.0)),
            BuilderDraft.withRoutineKilograms(draft, 10.0..15.0))
    }

    /// A set's own target outranks the routine's, so changing the routine's leaves it, whatever
    /// the change is. Only None takes them all.
    @Test fun changingTheRoutinesTargetKeepsASetsOwn() {
        val sets = listOf(SetPlan(), SetPlan(targetLoKg = 5.0, targetHiKg = 6.0),
            SetPlan(targetLoPercent = 0.8, targetHiPercent = 0.9, targetMaxSeconds = 10),
            SetPlan(targetLoPercent = 0.7, targetHiPercent = 0.8, targetBasisRaw = "criticalForce"))
        val percentage = targeted(SessionPlan(sets = sets, targetLoPercent = 0.2, targetHiPercent = 0.3, targetMaxSeconds = 7))
        val weight = targeted(SessionPlan(sets = sets, targetLoKg = 10.0, targetHiKg = 15.0))
        for (draft in listOf(percentage, weight)) {
            for (changed in listOf(
                BuilderDraft.withRoutineBand(draft, 0.4..0.6),
                BuilderDraft.withRoutineKilograms(draft, 10.5..15.0),
                BuilderDraft.withRoutineTargetKind(draft, RoutineTargetKind.PercentOfMax),
                BuilderDraft.withRoutineTargetKind(draft, RoutineTargetKind.PercentOfCriticalForce),
                BuilderDraft.withRoutineTargetKind(draft, RoutineTargetKind.Weight),
            )) {
                assertEquals(sets, changed.plan.sets)
                assertEquals(1, listOfNotNull(changed.plan.targetBand, changed.plan.targetPercentBand).size)
                // Saved, only the set that follows the routine takes the routine's.
                val saved = changed.normalized.plan.sets
                assertEquals(sets.drop(1), saved.drop(1))
                assertEquals(changed.plan.targetBand, saved[0].targetBand)
                assertEquals(changed.plan.targetPercentBand, saved[0].targetPercentBand)
            }
            val none = BuilderDraft.withRoutineTargetKind(draft, RoutineTargetKind.None).plan
            assertEquals(sets.map { SetPlan(id = it.id, grip = it.grip) }, none.sets)
            assertEquals(RoutineTargetKind.None, BuilderDraft.routineTargetKind(none))
        }
        // One kind for another leaves nothing of the first behind.
        val kilograms = BuilderDraft.withRoutineKilograms(percentage, 10.0..15.0).plan
        assertEquals(weight.plan, kilograms)
        assertNull(BuilderDraft.withRoutineBand(weight, 0.2..0.3).plan.targetBand)
    }

    /// The closed row shows the routine's kilograms, so it says them as it says a set's own.
    @Test fun aSetSpeaksTheKilogramsItFollows() {
        val plan = SessionPlan(targetLoKg = 10.0, targetHiKg = 15.0)
        fun spoken(set: SetPlan, plan: SessionPlan = SessionPlan(), vary: Boolean = false) =
            spokenOverride(set, SetRowContext.of(plan), percentBandsVary = vary)
        val own = spoken(SetPlan(targetLoKg = 10.0, targetHiKg = 15.0))
        assertEquals(", target 10.0 to 15.0 kilograms", own)
        assertEquals(own, spoken(SetPlan(), plan))
        // Its own still comes first, in either kind.
        assertEquals(own, spoken(SetPlan(targetLoKg = 10.0, targetHiKg = 15.0), plan.copy(targetLoKg = 20.0, targetHiKg = 30.0)))
        assertEquals(", target 40 to 60 percent of your max",
            spoken(SetPlan(targetLoPercent = 0.4, targetHiPercent = 0.6), plan, vary = true))
        assertEquals("", spoken(SetPlan()))
    }

    @Test fun customTimingSeedsFromTheRoutineAndOffFollowsItAgain() {
        val plan = SessionPlan(holdSeconds = 7, restSeconds = 3)
        val set = SetPlan()
        val on = BuilderDraft.withCustomTiming(set, plan, on = true)
        assertEquals(7, on.holdSeconds)
        assertEquals(3, on.restSeconds)
        assertTrue(on.overridesTiming)
        // Seeded but untouched: the closed row names nothing, because nothing differs.
        assertEquals("", timingOverrideText(on, SetRowContext.of(plan)))
        assertEquals("12 s hold", timingOverrideText(on.copy(holdSeconds = 12), SetRowContext.of(plan)))
        val off = BuilderDraft.withCustomTiming(on.copy(holdSeconds = 12), plan, on = false)
        assertNull(off.holdSeconds)
        assertNull(off.restSeconds)
        // Save clears an ON switch whose values equal the routine's: it comes back OFF.
        val saved = RoutineDraft(plan = plan.copy(sets = listOf(on, SetPlan()))).normalized
        assertTrue(saved.plan.sets.none { it.overridesTiming })
    }

    @Test fun theClosedRowStatesTheLoadItWillRun() {
        val routine = SetRowContext(targetLoPercent = 0.2, targetHiPercent = 0.3)
        assertEquals("20–30 %", loadText(SetPlan(), routine))
        assertEquals("40–50 %", loadText(SetPlan(targetLoPercent = 0.4, targetHiPercent = 0.5), routine))
        assertNull(loadText(SetPlan(), SetRowContext()))

        val weight = SetRowContext.of(SessionPlan(targetLoKg = 10.0, targetHiKg = 15.0))
        assertEquals("10.0–15.0\u00A0kg", loadText(SetPlan(), weight))
        assertEquals("40–50 %", loadText(SetPlan(targetLoPercent = 0.4, targetHiPercent = 0.5), weight))
        assertEquals("6.0–8.0\u00A0kg", loadText(SetPlan(targetLoKg = 6.0, targetHiKg = 8.0), weight))
    }

    /// The rows and the Schedule page redraw only for what their slices hold.
    @Test fun theRoutinesKilogramsAreInTheSlicesThatShowThem() {
        val plan = SessionPlan(targetLoKg = 10.0, targetHiKg = 15.0)
        assertNotEquals(SetRowContext.of(plan), SetRowContext.of(plan.copy(targetHiKg = 16.0)))
        assertNotEquals(SetRowContext.of(plan), SetRowContext.of(plan.copy(targetLoKg = 9.0)))
        assertTrue(FineTuningValues.of(plan).hasTarget)
        assertFalse(FineTuningValues.of(SessionPlan()).hasTarget)
    }

    @Test fun aSetThatFollowsTheRoutinesKilogramsSaysSoOnce() {
        val plan = SessionPlan(targetLoKg = 10.0, targetHiKg = 15.0)
        assertEquals("Routine target: 10.0–15.0\u00A0kg.", inheritedTargetText(SetPlan(), plan, MaxTable()))
        assertNull(inheritedTargetText(SetPlan(targetLoPercent = 0.4, targetHiPercent = 0.5), plan, MaxTable()))
    }

    @Test fun theSubtitleStaysQuietUntilTheSetsPageWhileCreating() {
        val blank = RoutineDraft.blank()
        assertEquals("", BuilderDraft.subtitle(blank, creating = true, page = BuilderPage.Rhythm))
        assertEquals(blank.validationIssue, BuilderDraft.subtitle(blank, creating = true, page = BuilderPage.Sets))
        assertEquals(blank.validationIssue, BuilderDraft.subtitle(blank, creating = false, page = BuilderPage.Rhythm))
        val starter = RoutineDraft.starter
        assertEquals(PlanMath.subtitleLine(starter.plan),
            BuilderDraft.subtitle(starter, creating = true, page = BuilderPage.Rhythm))
    }

    @Test fun pagesWalkInOrder() {
        assertEquals(listOf(BuilderPage.Rhythm, BuilderPage.Sets, BuilderPage.Schedule), BuilderPage.entries)
        assertNull(BuilderPage.Rhythm.previous)
        assertNull(BuilderPage.Schedule.next)
        assertEquals(BuilderPage.Sets, BuilderPage.Rhythm.next)
    }
}
