// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.text.format.DateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.units.WeightUnit
import run.nuri.getagrip.ui.units.WeightUnits

/// One point on a max curve: when it was pulled and how much.
///
/// `x` is any monotonically increasing quantity — the callers hand it epoch millis. The
/// chart never formats a date, which is what keeps it a drawing rather than a screen.
data class MaxPoint(val x: Double, val kg: Double)

/// One hand's series. `side` chooses the dash, and nothing else.
data class MaxSeries(val side: Side, val points: List<MaxPoint>)

/// The max curves for one grip — **all in bleu, because measured kilograms get the
/// measurement colour everywhere in this app.** A grip with only a shared max: once a hand has
/// a max of its own, `HandMaxChart` takes over, and what is left to tell apart here is a
/// critical force measured one hand at a time.
///
/// **Hands differ by DASH, not hue**, so the distinction survives greyscale and every kind
/// of colour vision: solid for the left, dashed for the right, and a thin line for both
/// hands beside them. The wash under the curve appears ONLY on a single-series chart,
/// where it cannot smear two hands into one shape.
///
/// Drawn as the iOS card draws it with Swift Charts: MONOTONE curves through every test
/// (`MonotoneCubic` — Fritsch–Carlson, so the line never bulges past a measured value and
/// never invents a peak between two tests), a value axis from zero on the trailing edge
/// with the unit above it, ~3 date labels along the bottom, and quiet grid lines at every
/// tick (tertiary ink at 0.2).
///
/// TRANSLATION NOTE: iOS builds this from Swift Charts' `AreaMark`/`LineMark`/`PointMark`.
/// There is no Compose equivalent in this project's dependency set and a charting library
/// would be a large dependency for two cards, so it is a Canvas with the same marks, the
/// same brush as `ForceTraceView`'s fill (bleu 0.28 → 0.02) and the same axis layout.
///
/// `criticalForce` adds a grip's critical force tests UNDER its max, in steel with SQUARE
/// points: the gap between the two lines is the picture, the ceiling against what you can
/// keep using. Hands still differ by dash, so the two vocabularies never cross. With any
/// critical force on the chart there is no wash: it ended at the last max while the grey
/// lines ran on, and read as cut off.
@Composable
fun MaxChart(
    series: List<MaxSeries>,
    modifier: Modifier = Modifier,
    tint: Color = LocalGripPalette.current.bleu,
    criticalForce: List<MaxSeries> = emptyList(),
    criticalForceTint: Color = LocalGripPalette.current.calm,
) {
    val palette = LocalGripPalette.current
    val drawable = series.filter { it.points.isNotEmpty() }
    val tests = criticalForce.filter { it.points.isNotEmpty() }
    if (drawable.isEmpty() && tests.isEmpty()) return

    val measurer = rememberTextMeasurer(cacheSize = 16)
    val axes = chartAxisStyle()

    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(
            Modifier
                .fillMaxWidth()
                // iOS scales the chart with the body text (`@ScaledMetric`), so the labels keep
                // their share of it.
                .height(CHART_HEIGHT * chartScale())
                .clearAndSetSemantics {},
        ) {
            drawMaxChart(drawable, tint, tests, criticalForceTint, axes, measurer)
        }
        // A DRAWN key — each entry a sample of the very stroke it names — instead of the
        // sentence "blue max · grey critical force · solid left · dashed right", which asked
        // the reader to translate words back into lines (Nuri, 2026-09-30). Colour entries only
        // when both series are on the chart; hand entries only when a hand has its own line.
        // Hidden from TalkBack: the card speaks the numbers, and nobody needs which is dashed.
        val series = drawable.isNotEmpty() && tests.isNotEmpty()
        val hands = (drawable + tests).any { it.side != Side.both }
        if (series || hands) {
            androidx.compose.foundation.layout.FlowRow(
                Modifier.fillMaxWidth().clearAndSetSemantics {},
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (series) {
                    LegendItem(tr("Max"), tint, Side.both)
                    LegendItem(tr("Critical force"), criticalForceTint, Side.both)
                }
                if (hands) {
                    LegendItem(Side.left.displayName, palette.inkSecondary, Side.left)
                    LegendItem(Side.right.displayName, palette.inkSecondary, Side.right)
                }
            }
        }
    }
}

/// One key entry: a 20 dp sample of the chart's own stroke for that series, then its name.
@Composable
private fun LegendItem(title: String, colour: Color, side: Side) {
    val palette = LocalGripPalette.current
    androidx.compose.foundation.layout.Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(width = 20.dp, height = 8.dp)) {
            drawLine(
                colour,
                start = Offset(1.dp.toPx(), size.height / 2),
                end = Offset(size.width - 1.dp.toPx(), size.height / 2),
                strokeWidth = strokeWidth(side).toPx(),
                cap = cap(side),
                pathEffect = dash(side)?.let {
                    PathEffect.dashPathEffect(floatArrayOf(it.first.dp.toPx(), it.second.dp.toPx()))
                },
            )
        }
        Text(title, style = MaterialTheme.typography.labelMedium, color = palette.inkSecondary, maxLines = 1)
    }
}

internal val CHART_HEIGHT = 130.dp

@Composable
internal fun chartScale(): Float = LocalDensity.current.fontScale.coerceIn(1f, 2f)

internal class ChartAxisStyle(
    val grid: Color,
    val label: TextStyle,
    val unit: WeightUnit,
    val dates: DateTimeFormatter,
    val dateCount: Int,
)

/// Both max charts wear the same axes.
@Composable
internal fun chartAxisStyle(): ChartAxisStyle {
    val palette = LocalGripPalette.current
    val locale = LocalConfiguration.current.locales[0]
    return ChartAxisStyle(
        grid = palette.inkTertiary.copy(alpha = 0.2f),
        label = MaterialTheme.typography.labelSmall.copy(
            fontWeight = FontWeight.Normal,
            letterSpacing = 0.sp,
            color = palette.inkSecondary,
            fontFeatureSettings = "tnum",
        ),
        unit = WeightUnits.current,
        dates = remember(locale) {
            DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "dMMM"), locale)
        },
        // Two date labels at accessibility sizes, as iOS asks for: three wide labels collide.
        dateCount = if (LocalDensity.current.fontScale >= 1.5f) 2 else 3,
    )
}

private fun DrawScope.drawMaxChart(
    series: List<MaxSeries>,
    tint: Color,
    criticalForce: List<MaxSeries>,
    criticalForceTint: Color,
    axes: ChartAxisStyle,
    measurer: TextMeasurer,
) {
    val all = (series + criticalForce).flatMap { it.points }
    val minX = all.minOf { it.x }
    val maxX = all.maxOf { it.x }
    // Ticks in the unit the climber reads, so a pound chart labels round pounds.
    val valueTicks = MaxChartAxes.valueTicks(
        axes.unit.fromKg(all.maxOf { it.kg }),
        count = if (size.height < 110.dp.toPx()) 3 else 4,
    )
    val top = valueTicks.last()

    val gap = AXIS_GAP.toPx()
    val valueLabels = axes.valueLabels(valueTicks, measurer)
    val unitLabel = measurer.measure(axes.unit.symbol, axes.label)
    val labelHeight = valueLabels.first().size.height.toFloat()
    val labelColumn = maxOf(valueLabels.maxOf { it.size.width }, unitLabel.size.width).toFloat()

    // The plot: the value labels ride the trailing edge (Swift Charts' default), the unit sits
    // above them, and the dates take a row underneath.
    val plotLeft = POINT_CLEARANCE.toPx()
    val plotRight = size.width - labelColumn - gap
    val plotTop = unitLabel.size.height + labelHeight / 2
    val plotBottom = size.height - labelHeight - gap
    val plotWidth = maxOf(1f, plotRight - plotLeft - POINT_CLEARANCE.toPx())
    val plotHeight = maxOf(1f, plotBottom - plotTop)

    fun x(value: Double): Float =
        if (maxX <= minX) plotLeft + plotWidth / 2f
        else plotLeft + ((value - minX) / (maxX - minX)).toFloat() * plotWidth

    fun y(kg: Double): Float {
        val fraction = (axes.unit.fromKg(kg) / top).coerceIn(0.0, 1.0)
        return plotBottom - fraction.toFloat() * plotHeight
    }

    drawValueAxis(valueLabels, axes.grid, plotRight) { plotBottom - (valueTicks[it] / top).toFloat() * plotHeight }
    drawText(unitLabel, topLeft = Offset(plotRight + gap, 0f))

    val zone = ZoneId.systemDefault()
    val dateTicks = MaxChartAxes.dateTicks(minX.toLong(), maxX.toLong(), axes.dateCount, zone)
    drawDateAxis(dateTicks.map { x(it.toDouble()) to axes.dateLabel(it, zone, measurer) }, axes.grid,
        plotTop, plotBottom, plotRight)

    val single = series.size == 1 && criticalForce.isEmpty()

    val besideHands = (series + criticalForce).any { it.side != Side.both }
    fun line(line: MaxSeries, colour: Color, square: Boolean) {
        val ordered = line.points.sortedBy { it.x }
        val xs = FloatArray(ordered.size) { x(ordered[it].x) }
        val ys = FloatArray(ordered.size) { y(ordered[it].kg) }
        val path = Path().apply { MonotoneCubic.append(this, xs, ys) }

        // The wash, only when there is one series to wash under — the runner's own brush,
        // because these are the same species of data (measured kilograms). It runs down to
        // zero, the axis's floor, as Swift Charts' area does.
        if (single && !square && ordered.size >= 2) {
            val fill = Path().apply {
                addPath(path)
                lineTo(xs.last(), plotBottom)
                lineTo(xs.first(), plotBottom)
                close()
            }
            drawPath(
                path = fill,
                brush = Brush.verticalGradient(
                    colors = listOf(tint.copy(alpha = 0.28f), tint.copy(alpha = 0.02f)),
                    startY = plotTop,
                    endY = plotBottom,
                ),
            )
        }

        if (ordered.size >= 2) {
            drawPath(
                path = path,
                color = colour,
                style = Stroke(
                    width = strokeWidth(line.side, besideHands).toPx(),
                    cap = cap(line.side),
                    join = StrokeJoin.Round,
                    pathEffect = dash(line.side)?.let {
                        PathEffect.dashPathEffect(floatArrayOf(it.first.dp.toPx(), it.second.dp.toPx()))
                    },
                ),
            )
        }

        // The points, always — a two-test series is two facts, and the curve between them is
        // the inference. A single-point series draws nothing BUT its point.
        for (index in ordered.indices) {
            val center = Offset(xs[index], ys[index])
            if (square) {
                val half = SQUARE_HALF.toPx()
                drawRect(colour, topLeft = Offset(center.x - half, center.y - half), size = Size(half * 2, half * 2))
            } else {
                drawCircle(color = colour, radius = POINT_RADIUS.toPx(), center = center)
            }
        }
    }

    // Critical force first, so the max — the number it is a share of — draws on top.
    for (test in criticalForce) line(test, criticalForceTint, square = true)
    for (max in series) line(max, tint, square = false)
}

internal fun ChartAxisStyle.valueLabels(ticks: List<Double>, measurer: TextMeasurer): List<TextLayoutResult> {
    val decimals = if (ticks[1] - ticks[0] < 1.0) 1 else 0
    return ticks.map { measurer.measure(WeightUnits.formatDisplayed(it, decimals), label) }
}

internal fun ChartAxisStyle.dateLabel(tick: Long, zone: ZoneId, measurer: TextMeasurer): TextLayoutResult =
    measurer.measure(dates.format(Instant.ofEpochMilli(tick).atZone(zone)), label)

/// The value axis: a grid line at every tick, its number beside it.
internal fun DrawScope.drawValueAxis(labels: List<TextLayoutResult>, grid: Color, plotRight: Float, y: (Int) -> Float) {
    val hairline = 1.dp.toPx() / 2
    labels.forEachIndexed { index, label ->
        val lineY = y(index)
        drawRect(grid, topLeft = Offset(0f, lineY - hairline / 2), size = Size(plotRight, hairline))
        drawText(label, topLeft = Offset(plotRight + AXIS_GAP.toPx(), lineY - label.size.height / 2f))
    }
}

/// The date axis: calendar-aligned ticks, a grid line and a date under each.
internal fun DrawScope.drawDateAxis(
    ticks: List<Pair<Float, TextLayoutResult>>,
    grid: Color,
    plotTop: Float,
    plotBottom: Float,
    plotRight: Float,
) {
    val hairline = 1.dp.toPx() / 2
    for ((x, label) in ticks) {
        drawRect(grid, topLeft = Offset(x - hairline / 2, plotTop), size = Size(hairline, plotBottom - plotTop))
        val labelX = (x - label.size.width / 2f).coerceIn(0f, maxOf(0f, plotRight - label.size.width))
        drawText(label, topLeft = Offset(labelX, plotBottom + AXIS_GAP.toPx()))
    }
}

private val POINT_RADIUS = 2.5.dp
/// A square of roughly the circle's area, so neither mark reads as the heavier fact.
private val SQUARE_HALF = 2.2.dp
/// Keeps the first and last points whole inside the plot.
internal val POINT_CLEARANCE = 4.dp
internal val AXIS_GAP = 4.dp

/// A shared line beside a hand's own is the thin one, as on `HandMaxChart`.
private fun strokeWidth(side: Side, besideHands: Boolean = false) =
    if (side != Side.both) 2.dp else if (besideHands) 1.dp else 2.5.dp

/// Left solid and right dashed, as on `HandMaxChart` and iOS.
private fun dash(side: Side): Pair<Double, Double>? = if (side == Side.right) 9.0 to 5.0 else null

/// Butt ends keep the gaps of a dashed line open.
private fun cap(side: Side) = if (side == Side.right) StrokeCap.Butt else StrokeCap.Round

/// Monotone cubic interpolation (Fritsch–Carlson), what Swift Charts calls `.monotone`: a
/// smooth curve through every point that is monotone wherever the data is, so it never
/// overshoots a measured value — a max curve that swung above the best test would be
/// inventing strength nobody pulled.
internal object MonotoneCubic {
    /// The curve's slope at each point, in y per x.
    fun tangents(xs: FloatArray, ys: FloatArray): FloatArray {
        val n = xs.size
        val m = FloatArray(n)
        if (n < 2) return m
        val secants = FloatArray(n - 1) { k ->
            val h = xs[k + 1] - xs[k]
            if (h > 0f) (ys[k + 1] - ys[k]) / h else 0f
        }
        m[0] = secants[0]
        m[n - 1] = secants[n - 2]
        for (k in 1 until n - 1) {
            val a = secants[k - 1]
            val b = secants[k]
            m[k] = if (a * b <= 0f) 0f else (a + b) / 2f
        }
        for (k in 0 until n - 1) {
            val d = secants[k]
            if (d == 0f) {
                m[k] = 0f
                m[k + 1] = 0f
                continue
            }
            val alpha = m[k] / d
            val beta = m[k + 1] / d
            val length = alpha * alpha + beta * beta
            if (length > 9f) {
                val tau = 3f / kotlin.math.sqrt(length)
                m[k] = tau * alpha * d
                m[k + 1] = tau * beta * d
            }
        }
        return m
    }

    /// Moves to the first point and adds one cubic per interval. Points must be sorted by x.
    fun append(path: Path, xs: FloatArray, ys: FloatArray) {
        if (xs.isEmpty()) return
        path.moveTo(xs[0], ys[0])
        val m = tangents(xs, ys)
        for (k in 0 until xs.size - 1) {
            val third = (xs[k + 1] - xs[k]) / 3f
            path.cubicTo(
                xs[k] + third, ys[k] + m[k] * third,
                xs[k + 1] - third, ys[k + 1] - m[k + 1] * third,
                xs[k + 1], ys[k + 1],
            )
        }
    }
}

/// Where the chart's ticks fall, as Swift Charts picks them: round values from zero, and
/// dates on calendar boundaries.
internal object MaxChartAxes {
    /// The heaviest load an axis is made for. A stored one can be too small to divide into
    /// steps, or no number at all: those stand on a scale of 1.
    fun scaleFor(maxValue: Double): Double = if (maxValue.isFinite() && maxValue >= 0.01) maxValue else 1.0

    /// Zero to a round ceiling at or above `maxValue`, in steps of 1, 2 or 5 × 10ⁿ, about
    /// `count` intervals.
    fun valueTicks(maxValue: Double, count: Int): List<Double> {
        val ceiling = scaleFor(maxValue)
        val raw = ceiling / count
        val magnitude = Math.pow(10.0, kotlin.math.floor(kotlin.math.log10(raw)))
        val step = listOf(1.0, 2.0, 5.0, 10.0).map { it * magnitude }.first { it >= raw - 1e-9 }
        val top = kotlin.math.ceil(ceiling / step - 1e-9) * step
        val ticks = ArrayList<Double>()
        var value = 0.0
        while (value <= top + step / 2) {
            ticks += value
            value += step
        }
        return ticks
    }

    /// The round values inside an axis that fits its data, in the finest step of 1, 2 or
    /// 5 × 10ⁿ that needs no more than `most` of them.
    fun ticksInside(range: ClosedFloatingPointRange<Double>, most: Int): List<Double> {
        val magnitude = Math.pow(10.0, kotlin.math.floor(kotlin.math.log10((range.endInclusive - range.start) / most)))
        return listOf(1.0, 2.0, 5.0, 10.0, 20.0).map { it * magnitude }.map { step ->
            val first = kotlin.math.ceil(range.start / step - 1e-9).toInt()
            val last = kotlin.math.floor(range.endInclusive / step + 1e-9).toInt()
            (first..last).map { it * step }
        }.first { it.size <= most }
    }

    /// Up to `count` calendar-aligned instants (epoch millis) inside `[from, to]`: days,
    /// weeks, months or years, whichever is the finest that fits. A span shorter than any
    /// boundary labels its first test.
    fun dateTicks(from: Long, to: Long, count: Int, zone: ZoneId): List<Long> {
        val start = Instant.ofEpochMilli(from).atZone(zone)
        val end = Instant.ofEpochMilli(to)
        for (step in DATE_STEPS) {
            val ticks = ArrayList<Long>()
            var tick = step.first(start)
            while (!tick.toInstant().isAfter(end)) {
                if (tick.toInstant().toEpochMilli() >= from) ticks += tick.toInstant().toEpochMilli()
                if (ticks.size > count) break
                tick = step.next(tick)
            }
            if (ticks.size in 1..count) return ticks
        }
        return listOf(from)
    }

    private class DateStep(val unit: ChronoUnit, val amount: Long) {
        /// The first boundary at or after the start of `date`'s unit.
        fun first(date: ZonedDateTime): ZonedDateTime {
            val day = date.toLocalDate()
            val aligned = when (unit) {
                ChronoUnit.DAYS -> day
                ChronoUnit.WEEKS -> day.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
                ChronoUnit.MONTHS -> day.withDayOfMonth(1).let {
                    it.withMonth(((it.monthValue - 1) / amount.toInt()) * amount.toInt() + 1)
                }
                else -> day.withDayOfYear(1)
            }
            return aligned.atStartOfDay(date.zone)
        }

        fun next(date: ZonedDateTime): ZonedDateTime = date.plus(amount, unit)
    }

    private val DATE_STEPS = listOf(
        DateStep(ChronoUnit.DAYS, 1), DateStep(ChronoUnit.DAYS, 2),
        DateStep(ChronoUnit.WEEKS, 1), DateStep(ChronoUnit.WEEKS, 2),
        DateStep(ChronoUnit.MONTHS, 1), DateStep(ChronoUnit.MONTHS, 2), DateStep(ChronoUnit.MONTHS, 3),
        DateStep(ChronoUnit.MONTHS, 6), DateStep(ChronoUnit.YEARS, 1), DateStep(ChronoUnit.YEARS, 2),
        DateStep(ChronoUnit.YEARS, 5),
    )
}

@Preview(name = "MaxChart", showBackground = true, widthDp = 360)
@Composable
private fun MaxChartPreview() {
    GetAGripTheme {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            MaxChart(
                listOf(
                    MaxSeries(Side.both, listOf(
                        MaxPoint(0.0, 28.0), MaxPoint(1.0, 29.5),
                        MaxPoint(2.0, 29.0), MaxPoint(3.0, 31.5),
                    )),
                ),
            )
            MaxChart(
                listOf(
                    MaxSeries(Side.left, listOf(MaxPoint(0.0, 30.0), MaxPoint(2.0, 32.0))),
                    MaxSeries(Side.right, listOf(MaxPoint(0.0, 27.0), MaxPoint(2.0, 29.5))),
                ),
            )
        }
    }
}
