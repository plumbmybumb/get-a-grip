// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.
package run.nuri.getagrip.ui

import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test
import run.nuri.getagrip.engine.DayStamp
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.ui.components.MaxChartDays
import run.nuri.getagrip.ui.components.MaxChartDays.Point
import run.nuri.getagrip.ui.components.MaxChartDays.Reading

/// What a grip's chart and its spoken summary read once a hand has its own line: one point per
/// hand per training day, the day's highest.
class MaxChartDaysTests {
    private val paris = ZoneId.of("Europe/Paris")

    private fun day(month: Int, day: Int) = DayStamp(LocalDate.of(2026, month, day).toEpochDay().toInt())
    private fun reading(side: Side, kg: Double, local: String) =
        Reading(side, kg, LocalDateTime.parse("2026-$local").atZone(paris).toInstant())
    private fun days(maxes: List<Reading>, tests: List<Reading> = emptyList()) = MaxChartDays.of(maxes, tests, paris)

    @Test fun onePointPerHandPerDayAndItIsTheHighest() {
        val lines = assertNotNull(days(listOf(
            reading(Side.left, 24.0, "11-04T10:00"), reading(Side.left, 26.0, "11-04T12:00"),
            reading(Side.left, 25.0, "11-04T19:00"), reading(Side.right, 22.0, "11-04T10:00"),
            reading(Side.left, 23.0, "11-20T10:00"))))
        assertEquals(listOf(Point(day(11, 4), 26.0), Point(day(11, 20), 23.0)), lines.maxes[Side.left])
        assertEquals(listOf(Point(day(11, 4), 22.0)), lines.maxes[Side.right])
        assertEquals(26.0, lines.best(Side.left))
        assertEquals(22.0, lines.best(Side.right))
    }

    @Test fun theDayTurnsAtFourInTheMorning() {
        val lines = assertNotNull(days(listOf(reading(Side.left, 24.0, "11-04T23:50"),
            reading(Side.left, 25.0, "11-05T03:59"), reading(Side.left, 23.0, "11-05T04:00"))))
        assertEquals(listOf(Point(day(11, 4), 25.0), Point(day(11, 5), 23.0)), lines.maxes[Side.left])
    }

    @Test fun orderDoesNotMatter() {
        val readings = listOf(reading(Side.left, 24.0, "11-04T10:00"), reading(Side.left, 26.0, "11-04T12:00"),
            reading(Side.left, 23.0, "11-20T10:00"), reading(Side.right, 21.0, "10-02T10:00"))
        assertEquals(days(readings)?.maxes, days(readings.reversed())?.maxes)
        assertEquals(listOf(day(10, 2), day(11, 4), day(11, 20)), days(readings.reversed())?.days, "oldest first")
    }

    @Test fun aSharedMaxNeverJoinsAHand() {
        val lines = assertNotNull(days(listOf(reading(Side.both, 40.0, "11-04T10:00"),
            reading(Side.left, 26.0, "11-04T10:00"), reading(Side.both, 41.0, "11-09T10:00"))))
        assertEquals(listOf(Point(day(11, 4), 26.0)), lines.maxes[Side.left])
        assertEquals(listOf(40.0, 41.0), lines.maxes[Side.both]?.map { it.kg })
        assertNull(lines.maxes[Side.right], "a hand nobody measured has no line")
        assertNull(lines.best(Side.right))
    }

    /// The grip then keeps the chart it always had, whatever its critical force tests say.
    @Test fun aSharedOnlyGripHasNoHandLines() {
        assertNull(days(listOf(reading(Side.both, 30.0, "11-04T10:00"), reading(Side.both, 31.0, "11-09T10:00")),
            listOf(reading(Side.left, 17.0, "11-09T10:00"), reading(Side.right, 16.0, "11-09T10:00"))))
        assertNull(days(emptyList()))
    }

    @Test fun valuesThatAreNotLoadsAreNotPoints() {
        assertNull(days(listOf(reading(Side.left, 0.0, "11-04T10:00"), reading(Side.right, Double.NaN, "11-04T10:00"))))
        val lines = assertNotNull(days(listOf(reading(Side.left, 25.0, "11-04T10:00"),
            reading(Side.left, Double.POSITIVE_INFINITY, "11-04T11:00"), reading(Side.left, -3.0, "11-09T10:00"))))
        assertEquals(listOf(Point(day(11, 4), 25.0)), lines.maxes[Side.left])
        assertTrue(lines.domainKg.endInclusive.isFinite())
    }

    @Test fun oneDayIsNotEnoughToDraw() {
        assertFalse(assertNotNull(days(listOf(reading(Side.left, 24.0, "11-04T10:00"),
            reading(Side.left, 25.0, "11-04T11:00"), reading(Side.right, 22.0, "11-04T10:00")))).isEnoughToDraw)
        assertTrue(assertNotNull(days(listOf(reading(Side.left, 24.0, "11-04T10:00"),
            reading(Side.right, 22.0, "11-05T10:00")))).isEnoughToDraw)
        assertTrue(assertNotNull(days(listOf(reading(Side.left, 24.0, "11-04T10:00")),
            listOf(reading(Side.left, 17.0, "11-09T10:00")))).isEnoughToDraw, "critical force days are on the chart too")
    }

    @Test fun theNearestDayWins() {
        val lines = assertNotNull(days(listOf(reading(Side.left, 24.0, "11-01T10:00"),
            reading(Side.right, 22.0, "11-11T10:00"), reading(Side.left, 25.0, "11-21T10:00"))))
        assertEquals(listOf(0f, 0.5f, 1f), lines.days.map(lines::position))
        assertEquals(day(11, 1), lines.nearestDay(-0.3f), "before the first day")
        assertEquals(day(11, 1), lines.nearestDay(0.24f))
        assertEquals(day(11, 11), lines.nearestDay(0.26f))
        assertEquals(day(11, 11), lines.nearestDay(0.25f), "halfway is the newer")
        assertEquals(day(11, 21), lines.nearestDay(1.4f), "after the last day")
    }

    @Test fun theAxisFitsTheDataButNoiseCannotFillIt() {
        fun domain(maxes: List<Reading>, tests: List<Reading> = emptyList()) = assertNotNull(days(maxes, tests)).domainKg
        // A few hundred grams apart: the axis stays 5 kg and its air wide.
        val noise = domain(listOf(reading(Side.left, 20.1, "11-01T10:00"), reading(Side.left, 20.4, "11-09T10:00")))
        assertEquals(6.0, noise.endInclusive - noise.start, 0.001)
        assertEquals(20.25, (noise.endInclusive + noise.start) / 2, 0.001, "centred on the data")
        // The same share of a much stronger hand.
        val strong = domain(listOf(reading(Side.left, 60.0, "11-01T10:00"), reading(Side.left, 59.0, "11-09T10:00")))
        assertEquals(14.4, strong.endInclusive - strong.start, 0.001)
        // Real progress sets its own span, critical force and a shared max included.
        val wide = domain(listOf(reading(Side.left, 30.0, "11-01T10:00"), reading(Side.both, 40.0, "11-09T10:00")),
            listOf(reading(Side.left, 15.0, "11-09T10:00")))
        assertEquals(12.5, wide.start, 0.001)
        assertEquals(42.5, wide.endInclusive, 0.001)
        // A load is never negative, so neither is the axis.
        val weak = domain(listOf(reading(Side.left, 1.0, "11-01T10:00"), reading(Side.left, 1.2, "11-09T10:00")))
        assertEquals(0.0, weak.start)
        assertEquals(6.0, weak.endInclusive, 0.001)
    }

    /// Two years of attempts, most of them in the small hours and some on the nights the clocks
    /// change, against the same rule worked out from what a clock on the wall would say.
    @Test fun twoYearsOfMaxesInAnyZoneMatchTheWallClock() {
        val random = Random(20_261_222)
        for (name in listOf("Europe/Paris", "America/New_York", "Australia/Lord_Howe", "Pacific/Apia")) {
            val zone = ZoneId.of(name)
            val wall = SimpleDateFormat("yyyy-MM-dd HH", Locale.US).apply { timeZone = TimeZone.getTimeZone(name) }
            val expected = Side.entries.associateWith { sortedMapOf<String, Double>() }
            val readings = mutableListOf<Reading>()
            var start = wall.parse("2025-01-01 12")!!.time
            repeat(700) {
                start += 86_400_000
                repeat(random.nextInt(4)) {
                    val at = start + (3_600_000 * random.nextDouble(10.0, 18.0)).toLong()
                    val side = Side.entries.random(random)
                    // Whole kilograms, so a day often holds the same one twice.
                    val kg = random.nextInt(20, 31).toDouble()
                    readings += Reading(side, kg, Instant.ofEpochMilli(at))
                    val (date, hour) = wall.format(Date(at)).split(" ")
                    // Before four it is still the evening before: noon of that date, a day back.
                    val day = if (hour.toInt() < 4) wall.format(Date(wall.parse("$date 12")!!.time - 86_400_000)).take(10) else date
                    expected.getValue(side).merge(day, kg) { one, two -> maxOf(one, two) }
                }
            }
            val lines = assertNotNull(MaxChartDays.of(readings.shuffled(random), zone = zone))
            for (side in Side.entries) {
                val points = lines.maxes.getValue(side)
                assertEquals(expected.getValue(side).keys.toList(), points.map { "${it.day.localDate()}" }, "$name $side")
                assertEquals(expected.getValue(side).values.toList(), points.map { it.kg })
                assertEquals(readings.filter { it.side == side }.maxOf { it.kg }, lines.best(side))
            }
        }
    }
}
