// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.engine

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/// The Left / Right card is `TrainingLoad.handTotals`. `Fixtures/trend/hand-totals.json`
/// holds the vectors both engines must reproduce (the Swift reader is
/// `HandTotalsFixtureTests.swift`).
class HandTotalsFixtureTests {

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.number(key: String) = text(key).toDouble()

    private fun reps(case: JsonObject) = case.getValue("reps").jsonArray.map { it.jsonObject }.map { rep ->
        RepSummary(
            side = Side.entries.first { it.rawValue == rep.text("side") },
            heldSeconds = rep.number("heldSeconds"),
            avgKg = rep.number("avgKg"),
            peakKg = rep.number("peakKg"),
            outcome = RepOutcome.entries.first { it.rawValue == rep.text("outcome") },
        )
    }

    private fun check(actual: HandTotals, expected: JsonObject, name: String) {
        assertEquals(expected.text("pulls").toInt(), actual.pulls, name)
        assertTrue(abs(actual.seconds - expected.number("seconds")) < 1e-9, "$name: ${actual.seconds} s")
        for ((key, value) in listOf("avgKg" to actual.avgKg, "peakKg" to actual.peakKg)) {
            if (expected.getValue(key) is JsonNull) {
                assertNull(value, "$name: $key is blank, never a number")
            } else {
                val want = expected.number(key)
                assertNotNull(value, "$name: expected $key $want")
                assertTrue(abs(value - want) < 1e-9, "$name: expected $key $want, got $value")
            }
        }
    }

    @Test
    fun handTotalsMatchTheSharedFixture() {
        val cases = Fixtures.load("trend/hand-totals.json").jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
        assertTrue(cases.size >= 13, "the fixture lost its cases")
        for (case in cases) {
            val name = case.text("name")
            val actual = TrainingLoad.handTotals(reps(case))
            val expected = case.getValue("expect")
            if (expected is JsonNull) {
                assertNull(actual, name)
                continue
            }
            assertNotNull(actual, name)
            check(actual.left, expected.jsonObject.getValue("left").jsonObject, "$name, left")
            check(actual.right, expected.jsonObject.getValue("right").jsonObject, "$name, right")
        }
    }
}
