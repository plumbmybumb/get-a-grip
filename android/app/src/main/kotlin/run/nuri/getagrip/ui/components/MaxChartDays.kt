// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.components

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import run.nuri.getagrip.engine.DayStamp
import run.nuri.getagrip.engine.Side

/// What a grip's max chart draws once a hand has a line of its own: **one point per hand per
/// training day, the day's highest.** The chart and the spoken summary both read this one list,
/// so they cannot disagree.
///
/// Retries on one evening are one fact. Drawn separately, they stood as a vertical zigzag on a
/// single date and a finger could never have said which of them it was reading.
///
/// A grip with only a shared max never gets one (`of` is null) and keeps its own chart.
internal class MaxChartDays private constructor(
    /// Oldest first. A side nobody recorded has no entry, so a shared max is never folded into a
    /// hand, and a hand never into it.
    val maxes: Map<Side, List<Point>>,
    val criticalForce: Map<Side, List<Point>>,
) {
    /// One saved value, as the records hold it.
    data class Reading(val side: Side, val kg: Double, val at: Instant)

    data class Point(val day: DayStamp, val kg: Double)

    private val points = (maxes.values + criticalForce.values).flatten()

    /// Every day with a point on it, oldest first: what a finger on the chart can land on.
    val days: List<DayStamp> = points.map { it.day }.distinct().sorted()

    /// Two days. The readout above already states one day's numbers.
    val isEnoughToDraw: Boolean get() = days.size >= 2

    fun best(side: Side): Double? = maxes[side]?.maxOf { it.kg }

    /// How far along the plot a day stands, 0 to 1.
    fun position(day: DayStamp): Float {
        val span = days.last() - days.first()
        return if (span == 0) 0.5f else (day - days.first()).toFloat() / span
    }

    /// The day closest to a finger that far along; halfway between two is the newer.
    fun nearestDay(position: Float): DayStamp = days.asReversed().minBy { abs(position(it) - position) }

    /// The value axis in kilograms: the data with a tenth of the span clear on each side. Never
    /// tighter than 5 kg or a fifth of the highest point, whichever is more, so a few hundred
    /// grams of day-to-day noise cannot fill the chart.
    val domainKg: ClosedFloatingPointRange<Double> get() {
        val low = points.minOf { it.kg }
        val high = points.maxOf { it.kg }
        val span = maxOf(high - low, 5.0, high * 0.2) * 1.2
        val bottom = maxOf(0.0, (low + high - span) / 2)
        return bottom..bottom + span
    }

    companion object {
        /// Null unless a left or right max exists.
        fun of(
            maxes: List<Reading>,
            criticalForce: List<Reading> = emptyList(),
            zone: ZoneId = ZoneId.systemDefault(),
        ): MaxChartDays? {
            val byHand = daily(maxes, zone)
            if (Side.left !in byHand && Side.right !in byHand) return null
            return MaxChartDays(byHand, daily(criticalForce, zone))
        }

        /// The rule itself. The day turns at 04:00 (`DayStamp.ROLLOVER_HOUR`), and a value that is
        /// not a load (zero, or not a number) is not a point.
        fun daily(readings: List<Reading>, zone: ZoneId): Map<Side, List<Point>> = readings
            .filter { it.kg.isFinite() && it.kg > 0 }
            .groupBy { it.side }
            .mapValues { (_, hand) ->
                hand.groupBy { DayStamp.trainingDayOf(it.at, zone) }
                    .map { (day, attempts) -> Point(day, attempts.maxOf { it.kg }) }
                    .sortedBy { it.day }
            }
    }
}
