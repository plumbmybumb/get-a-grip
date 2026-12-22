// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.floor
import run.nuri.getagrip.engine.DayStamp
import run.nuri.getagrip.engine.DisplayText
import run.nuri.getagrip.engine.L10n
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.units.WeightUnits

/// The max curves of a grip whose hands have lines of their own (`MaxChartDays`), and the
/// reading under a finger.
///
/// **Hands differ by LINE and DOT, never by hue**: left is solid with a filled dot, right a long
/// dash with a hollow one, a shared max a thinner line. All bleu, because measured kilograms wear
/// the measurement colour, and all of it survives greyscale. Critical force keeps its steel
/// squares and tells its hands apart the same way.
///
/// The value axis fits the data (`MaxChartDays.domainKg`): from zero, two hands a kilo or two
/// apart were one thick line along the top. No wash, then: a fill down to an axis that does not
/// start at zero would draw an amount nobody measured.
///
/// A tap or a sideways drag picks the nearest day and reads it out above the plot, beside the
/// unit. It stays when the finger lifts, and tapping that day again puts it away.
///
/// `spoken` is what TalkBack hears; swiping up or down then steps through the days.
@Composable
internal fun HandMaxChart(lines: MaxChartDays, spoken: String, modifier: Modifier = Modifier) {
    val palette = LocalGripPalette.current
    val series = remember(lines, palette) { series(lines, bleu = palette.bleu, steel = palette.calm) }
    val axes = chartAxisStyle()
    val measurer = rememberTextMeasurer(cacheSize = 16)
    val domain = remember(lines, axes.unit) {
        lines.domainKg.let { axes.unit.fromKg(it.start)..axes.unit.fromKg(it.endInclusive) }
    }
    val ticks = remember(domain) { MaxChartAxes.ticksInside(domain, most = 5) }
    val valueLabels = remember(ticks, axes.label, measurer) { axes.valueLabels(ticks, measurer) }
    val labelColumn = maxOf(valueLabels.maxOf { it.size.width },
        measurer.measure(axes.unit.symbol, axes.label).size.width)
    val picked = remember(lines) { mutableStateOf<DayStamp?>(null) }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(
            Modifier.testTag("maxes.chart").semantics {
                contentDescription = spoken
                // With no day picked it stands on the newest.
                val index = lines.days.indexOf(picked.value ?: lines.days.last())
                stateDescription = spokenReading(lines.days[index], series, axes)
                progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..lines.days.lastIndex.toFloat(),
                    steps = maxOf(0, lines.days.size - 2))
                setProgress { target ->
                    // Always a whole day in the direction asked for, however small the step.
                    val next = if (target > index) ceil(target) else floor(target)
                    picked.value = lines.days[next.toInt().coerceIn(lines.days.indices)]
                    true
                }
            },
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(AXIS_GAP),
                verticalAlignment = Alignment.Bottom,
            ) {
                DayBand(lines, series, axes, picked, Modifier.weight(1f))
                // Over the labels it is the unit of.
                Text(axes.unit.symbol, style = axes.label, maxLines = 1,
                    modifier = Modifier.width(with(LocalDensity.current) { labelColumn.toDp() })
                        .clearAndSetSemantics {})
            }
            HandPlot(lines, series, domain, ticks, valueLabels, labelColumn, axes, picked)
        }
        HandLegend(series)
    }
}

// MARK: - Series

private class HandSeries(val name: String, val mark: SeriesMark, val points: List<MaxChartDays.Point>) {
    fun kg(day: DayStamp): Double? = points.firstOrNull { it.day == day }?.kg
}

/// In reading order: the hands, what they share, then critical force. The band and the legend
/// follow it; the plot draws it backwards, so the hands end up on top.
private fun series(lines: MaxChartDays, bleu: Color, steel: Color): List<HandSeries> {
    val sides = listOf(Side.left, Side.right, Side.both)
    return sides.mapNotNull { side ->
        lines.maxes[side]?.let {
            HandSeries(if (side == Side.both) L10n.tr("Shared max") else side.displayName, SeriesMark(side, bleu), it)
        }
    } + sides.mapNotNull { side ->
        lines.criticalForce[side]?.let {
            HandSeries(L10n.tr("Critical force"), SeriesMark(side, steel, isCriticalForce = true), it)
        }
    }
}

/// How one series is drawn, stated once for the plot, the band and the legend.
private class SeriesMark(val side: Side, val colour: Color, val isCriticalForce: Boolean = false) {
    /// A hollow mark is a touch larger, or its ring reads as the lighter fact.
    val size: Dp = when (side) {
        Side.left -> if (isCriticalForce) 5.5.dp else 6.dp
        Side.right -> if (isCriticalForce) 6.5.dp else 7.dp
        Side.both -> if (isCriticalForce) 4.dp else 4.5.dp
    }

    fun stroke(density: Density): Stroke = with(density) {
        when (side) {
            Side.left -> Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            // Butt ends: round caps would fill a third of each gap.
            Side.right -> Stroke(2.dp.toPx(), cap = StrokeCap.Butt, join = StrokeJoin.Round,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(9.dp.toPx(), 5.dp.toPx())))
            Side.both -> Stroke(1.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        }
    }
}

/// `card` fills the right hand's ring, so its line does not run through it.
private fun DrawScope.drawDot(mark: SeriesMark, at: Offset, card: Color) {
    fun shape(colour: Color, reach: Float, style: DrawStyle) {
        if (mark.isCriticalForce) {
            drawRect(colour, Offset(at.x - reach, at.y - reach), Size(reach * 2, reach * 2), style = style)
        } else {
            drawCircle(colour, reach, at, style = style)
        }
    }
    val reach = mark.size.toPx() / 2
    if (mark.side == Side.right) {
        val ring = 1.75.dp.toPx()
        shape(card, reach, Fill)
        shape(mark.colour, reach - ring / 2, Stroke(ring))
    } else {
        shape(mark.colour, reach, Fill)
    }
}

// MARK: - Plot

/// With the band above it, `MaxChart`'s height.
private val PLOT_HEIGHT = CHART_HEIGHT - 16.dp

private class DrawnSeries(val mark: SeriesMark, val dots: List<Offset>, val curve: Path, val stroke: Stroke)

@Composable
private fun HandPlot(
    lines: MaxChartDays,
    series: List<HandSeries>,
    domain: ClosedFloatingPointRange<Double>,
    ticks: List<Double>,
    valueLabels: List<TextLayoutResult>,
    labelColumn: Int,
    axes: ChartAxisStyle,
    picked: MutableState<DayStamp?>,
) {
    val palette = LocalGripPalette.current
    val haptics = LocalHapticFeedback.current
    val measurer = rememberTextMeasurer(cacheSize = 8)

    fun Density.plotRight(width: Float) = width - labelColumn - AXIS_GAP.toPx()

    fun Density.day(x: Float, width: Int): DayStamp {
        val inset = POINT_CLEARANCE.toPx()
        return lines.nearestDay((x - inset) / maxOf(1f, plotRight(width.toFloat()) - inset * 2))
    }

    // Ticks on a LANDING, as the dials do.
    fun pick(day: DayStamp?) {
        if (day == picked.value) return
        picked.value = day
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
    }

    Spacer(
        Modifier
            .fillMaxWidth()
            .height(PLOT_HEIGHT * chartScale())
            .testTag("maxes.chart.plot")
            .clearAndSetSemantics {}
            .pointerInput(lines, labelColumn) {
                detectTapGestures { at ->
                    val day = day(at.x, size.width)
                    pick(if (day == picked.value) null else day)
                }
            }
            // Claims the pointer past the HORIZONTAL slop only, so a vertical drag begun here still
            // scrolls the page. A drag never clears just because it crossed the day already picked.
            .pointerInput(lines, labelColumn) {
                detectHorizontalDragGestures(onDragStart = { pick(day(it.x, size.width)) }) { change, _ ->
                    change.consume()
                    pick(day(change.position.x, size.width))
                }
            }
            // Built once and kept: a pick moves the rule and draws again, nothing more.
            .drawWithCache {
                val labelHeight = valueLabels.first().size.height.toFloat()
                val plotLeft = POINT_CLEARANCE.toPx()
                val plotRight = plotRight(size.width)
                val plotWidth = maxOf(1f, plotRight - plotLeft * 2)
                val plotTop = labelHeight / 2
                val plotBottom = size.height - labelHeight - AXIS_GAP.toPx()

                fun x(day: DayStamp) = plotLeft + lines.position(day) * plotWidth
                fun y(value: Double) = plotBottom -
                    ((value - domain.start) / (domain.endInclusive - domain.start)).toFloat() * (plotBottom - plotTop)

                val zone = ZoneId.systemDefault()
                fun millis(day: DayStamp) = day.startOfDay(zone).toInstant().toEpochMilli()
                val dates = MaxChartAxes
                    .dateTicks(millis(lines.days.first()), millis(lines.days.last()), axes.dateCount, zone)
                    .map { x(DayStamp.of(Instant.ofEpochMilli(it), zone)) to axes.dateLabel(it, zone, measurer) }

                val drawn = series.asReversed().map { series ->
                    val dots = series.points.map { Offset(x(it.day), y(axes.unit.fromKg(it.kg))) }
                    DrawnSeries(series.mark, dots, Path().apply {
                        MonotoneCubic.append(this, FloatArray(dots.size) { dots[it].x }, FloatArray(dots.size) { dots[it].y })
                    }, series.mark.stroke(this))
                }

                onDrawBehind {
                    drawValueAxis(valueLabels, axes.grid, plotRight) { y(ticks[it]) }
                    drawDateAxis(dates, axes.grid, plotTop, plotBottom, plotRight)
                    picked.value?.let { day ->
                        drawLine(palette.inkTertiary, Offset(x(day), plotTop), Offset(x(day), plotBottom), 1.dp.toPx())
                    }
                    for (series in drawn) {
                        if (series.dots.size >= 2) drawPath(series.curve, series.mark.colour, style = series.stroke)
                        for (dot in series.dots) drawDot(series.mark, dot, palette.card)
                    }
                }
            },
    )
}

// MARK: - The band above the plot

/// The picked day's date and values, in the row the unit already stood in.
///
/// **Its height never changes**: the widest thing it can say is laid out unseen, so a pick
/// cannot move the plot under the finger that made it.
@Composable
private fun DayBand(
    lines: MaxChartDays,
    series: List<HandSeries>,
    axes: ChartAxisStyle,
    picked: State<DayStamp?>,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
    fun values(day: DayStamp) = series.mapNotNull { series -> series.kg(day)?.let { series to it } }

    BoxWithConstraints(modifier, contentAlignment = Alignment.BottomStart) {
        val room = constraints.maxWidth
        // One reading at its widest for each set of lines some day has, and whether it has room
        // for their names. Those go first: the marks still say which is which.
        val widest = remember(lines, series, axes.unit, axes.dates, style, room) {
            val date = lines.days.map { axes.dates.format(it.localDate()) }.maxBy { it.length }
            lines.days.map { day -> values(day).map { it.first } }.distinct().associateWith { kind ->
                val tops = kind.map { series -> series to series.points.maxOf { it.kg } }
                DayReading(date, tops, named = true).takeIf { it.width(style, measurer, density) <= room }
                    ?: DayReading(date, tops, named = false)
            }
        }
        val tallest = remember(widest) { widest.values.maxBy { it.width(style, measurer, density) } }
        DayReadout(tallest, style, Modifier.alpha(0f))
        PickedReadout(picked, style, Modifier.matchParentSize()) { day ->
            val values = values(day)
            DayReading(axes.dates.format(day.localDate()), values, widest.getValue(values.map { it.first }).named)
        }
    }
}

private class DayReading(val date: String, val values: List<Pair<HandSeries, Double>>, val named: Boolean) {
    /// On one line. Dates of one length differ by a hair, hence the last gap.
    fun width(style: TextStyle, measurer: TextMeasurer, density: Density): Float = with(density) {
        fun text(text: String) = measurer.measure(text, style, softWrap = false).size.width
        text(date) + BAND_GAP.toPx() + values.sumOf { (series, kg) ->
            (BAND_GAP + series.mark.size + DOT_GAP).toPx() + text(label(series) + WeightUnits.number(kg)).toDouble()
        }.toFloat()
    }

    fun label(series: HandSeries): String = if (named) series.name + DisplayText.NBSP else ""
}

private val BAND_GAP = 10.dp
private val DOT_GAP = 4.dp

/// The leaf a drag recomposes.
@Composable
private fun PickedReadout(
    picked: State<DayStamp?>,
    style: TextStyle,
    modifier: Modifier,
    reading: (DayStamp) -> DayReading,
) {
    picked.value?.let { DayReadout(reading(it), style, modifier.testTag("maxes.chart.reading")) }
}

@Composable
private fun DayReadout(reading: DayReading, style: TextStyle, modifier: Modifier) {
    val palette = LocalGripPalette.current
    FlowRow(
        modifier.clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(BAND_GAP),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.Bottom),
    ) {
        Text(reading.date, style = style, color = palette.inkPrimary, maxLines = 1, softWrap = false)
        for ((series, kg) in reading.values) {
            Row(horizontalArrangement = Arrangement.spacedBy(DOT_GAP), verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(series.mark.size)) { drawDot(series.mark, center, palette.card) }
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = palette.inkSecondary)) { append(reading.label(series)) }
                        append(WeightUnits.number(kg))
                    },
                    style = style, color = palette.inkPrimary, maxLines = 1, softWrap = false,
                )
            }
        }
    }
}

private fun spokenReading(day: DayStamp, series: List<HandSeries>, axes: ChartAxisStyle): String =
    (listOf(axes.dates.format(day.localDate())) + series.mapNotNull { series ->
        val mark = series.mark
        // A critical force names its hand too; a max is already named by it.
        val hand = if (mark.isCriticalForce && mark.side != Side.both) " ${mark.side.displayName}" else ""
        series.kg(day)?.let { "${series.name}$hand ${WeightUnits.text(it)}" }
    }).joinToString(", ")

// MARK: - Legend

/// Each entry is a sample of the very stroke and dot it names. Critical force is named once:
/// which hand is the line's business, as it is for the maxes.
@Composable
private fun HandLegend(series: List<HandSeries>) {
    val palette = LocalGripPalette.current
    FlowRow(
        Modifier.fillMaxWidth().clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (side in listOf(Side.left, Side.right)) {
            if (series.any { it.mark.side == side }) LegendKey(side.displayName, SeriesMark(side, palette.bleu))
        }
        series.firstOrNull { !it.mark.isCriticalForce && it.mark.side == Side.both }?.let { LegendKey(it.name, it.mark) }
        series.firstOrNull { it.mark.isCriticalForce }?.let { LegendKey(it.name, it.mark) }
    }
}

@Composable
private fun LegendKey(title: String, mark: SeriesMark) {
    val palette = LocalGripPalette.current
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        // Two dashes and the gap between them, whichever hand it is.
        Canvas(Modifier.size(width = 23.dp, height = 8.dp)) {
            val stroke = mark.stroke(this)
            val cap = if (stroke.cap == StrokeCap.Round) stroke.width / 2 else 0f
            drawLine(mark.colour, Offset(cap, center.y), Offset(size.width - cap, center.y),
                strokeWidth = stroke.width, cap = stroke.cap, pathEffect = stroke.pathEffect)
            drawDot(mark, center, palette.card)
        }
        Text(title, style = MaterialTheme.typography.labelMedium, color = palette.inkSecondary, maxLines = 1)
    }
}

@Preview(name = "HandMaxChart", showBackground = true, widthDp = 360)
@Composable
private fun HandMaxChartPreview() {
    fun hand(side: Side, vararg kg: Double) = kg.mapIndexed { index, value ->
        MaxChartDays.Reading(side, value, Instant.parse("2026-06-01T12:00:00Z").plusSeconds(index * 21 * 86_400L))
    }
    GetAGripTheme {
        MaxChartDays.of(hand(Side.left, 30.5, 32.0, 33.0, 34.1) + hand(Side.right, 27.0, 28.4, 29.5, 31.0) +
            hand(Side.both, 45.0, 47.5))?.let { HandMaxChart(it, spoken = "") }
    }
}
