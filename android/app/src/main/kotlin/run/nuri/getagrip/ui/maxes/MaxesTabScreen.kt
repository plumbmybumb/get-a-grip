// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.maxes

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import run.nuri.getagrip.ui.components.pressFeedback
import run.nuri.getagrip.ui.theme.Motion
import run.nuri.getagrip.ui.theme.rememberReduceMotion
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import run.nuri.getagrip.ui.l10n.LocalizedPattern
import run.nuri.getagrip.ui.units.WeightUnits

import run.nuri.getagrip.ui.components.LocalFloatingTabBarInset
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import run.nuri.getagrip.ui.theme.InstrumentSurface as Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import run.nuri.getagrip.data.MaxRecordEntity
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.L10n
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.store.HistoryFeed
import run.nuri.getagrip.store.LocalHistoryFeed
import run.nuri.getagrip.store.MaxGripGroup
import run.nuri.getagrip.store.LocalTemplateStore
import run.nuri.getagrip.ui.components.CapsLabel
import run.nuri.getagrip.ui.components.FingerGlyph
import run.nuri.getagrip.ui.components.HandMaxChart
import run.nuri.getagrip.ui.components.MaxChart
import run.nuri.getagrip.ui.components.MaxChartDays
import run.nuri.getagrip.ui.components.MaxPoint
import run.nuri.getagrip.ui.components.MaxSeries
import run.nuri.getagrip.ui.components.SecondaryButton
import run.nuri.getagrip.ui.components.TabTitle
import run.nuri.getagrip.data.CriticalForceRecordEntity
import run.nuri.getagrip.data.latestHands
import run.nuri.getagrip.engine.CriticalForceHands
import run.nuri.getagrip.ui.criticalforce.CriticalForceHistorySheet
import run.nuri.getagrip.ui.criticalforce.handName
import run.nuri.getagrip.ui.criticalforce.roundedPercent
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.preview.PreviewWorld
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.theme.readablePageWidth
import run.nuri.getagrip.ui.theme.Metrics

/// How strong you are at your limit, per grip, over time — the fourth tab.
///
/// This is a different question from History's: History charts the WORKING load your
/// sessions actually averaged; this charts the CEILING the gauge has seen you pull.
/// `MaxRecordEntity` is append-only precisely so this screen costs nothing — every max ever
/// recorded is still there, and a card here is just one grip's rows drawn as a curve.
///
/// Each grip opens measurement directly, or its exact hand values and earlier records.
/// The toolbar + chooses another grip. All routes preserve the same max history.
///
/// **The WORKING max is the NEWEST record, not the highest**: a benchmark that tests lower
/// honestly lowers your percentage targets too. Best-ever is shown beside it as the PR.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MaxesTabScreen(
    onAddMax: (GripSpec?) -> Unit,
    onMeasure: (GripSpec, Side, Int) -> Unit,
    onEdit: (GripSpec) -> Unit,
    modifier: Modifier = Modifier,
    feed: HistoryFeed = LocalHistoryFeed.current,
    /// The critical force test, for a grip and how its hands are tested. The host decides
    /// where it shows.
    onCriticalForce: (GripSpec, CriticalForceHands) -> Unit = { _, _ -> },
) {
    MaxesOverview(onAddMax, onMeasure, onEdit, modifier = modifier,
        feed = feed, onCriticalForce = onCriticalForce)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MaxesOverview(
    onAddMax: (GripSpec?) -> Unit,
    onMeasure: (GripSpec, Side, Int) -> Unit,
    onEdit: (GripSpec) -> Unit,
    modifier: Modifier = Modifier,
    feed: HistoryFeed = LocalHistoryFeed.current,
    onCriticalForce: (GripSpec, CriticalForceHands) -> Unit = { _, _ -> },
) {
    val palette = LocalGripPalette.current
    val templates = LocalTemplateStore.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())

    // Reread only when a write landed since the last read — a tab switch is free. Keyed on
    // the revision too, so a write made while this tab is up still reaches it.
    LaunchedEffect(feed, templates.writeRevision) { feed.refreshIfStale() }

    // Maxes grouped by the feed, off the main thread, beside the read — not here on every
    // visit. Critical force lives on the SAME card as the max it is a share of: the ratio is
    // the point of it, and a section of its own at the bottom left it far from that max.
    val tests = templates.criticalForceRecords
    val groups = remember(feed.maxGroups, tests) { benchmarkGroupsOf(feed.maxGroups, tests) }
    /// The grip whose critical force history is open.
    var historyGrip by remember { mutableStateOf<GripSpec?>(null) }
    /// Grip keys whose cards are open. EMPTY by default: a card is a summary until asked
    /// (Nuri, 2026-09-30 — one open card filled the whole screen). Saveable, so rotation and
    /// a trip to the measure screen come back to the same cards open.
    var expanded by rememberSaveable { mutableStateOf(emptySet<String>()) }
    var addMenu by remember { mutableStateOf(false) }
    /// The grip whose Measure asked "What are you measuring?".
    var choosing by remember { mutableStateOf<GripSpec?>(null) }
    // Untested routine grips no longer get cards of their own (Nuri, 2026-10-04: they crowded
    // the tab); they lead the "+" › Measure a max sheet instead, as FROM YOUR ROUTINES.

    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            LargeTopAppBar(
                title = { TabTitle(tr("Benchmarks")) },
                actions = {
                    // The one door to both measurements. Critical force lives here, not on
                    // Today: a test every six to eight weeks is a measurement, not the ritual
                    // (Nuri, 2026-09-25).
                    Box {
                        IconButton(onClick = { addMenu = true },
                            modifier = Modifier.testTag("maxes.add")) {
                            Icon(Icons.Default.Add, contentDescription = tr("Add a benchmark"), tint = palette.inkPrimary)
                        }
                        DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(tr("Measure a max")) },
                                onClick = { addMenu = false; onAddMax(null) },
                                modifier = Modifier.testTag("maxes.add.max"),
                            )
                            DropdownMenuItem(
                                text = { Text(tr("Test critical force")) },
                                onClick = {
                                    addMenu = false
                                    val (grip, hands) = newCriticalForceTest(tests, templates.recentGrips)
                                    onCriticalForce(grip, hands)
                                },
                                modifier = Modifier.testTag("maxes.add.criticalForce"),
                            )
                        }
                    }
                },
                scrollBehavior = scrollBehavior,
                windowInsets = WindowInsets(0, 0, 0, 0),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    scrolledContainerColor = palette.card,
                    titleContentColor = palette.inkPrimary,
                ),
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).readablePageWidth(),
            contentPadding = PaddingValues(
            start = Metrics.hPadding, end = Metrics.hPadding, top = 12.dp,
            bottom = 12.dp + LocalFloatingTabBarInset.current,
        ),
            verticalArrangement = Arrangement.spacedBy(Metrics.spacing),
        ) {
            // The staleness line the soft nudge (`TemplateStore.benchmarkNudge`) is the icon-sized
            // version of. Nothing before the first test.
            templates.lastMeasuredMaxAt?.let { last ->
                item("subtitle") {
                    Text(
                        L10n.tr("Tested %s", relative(last)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.inkTertiary,
                    )
                }
            }

            if (groups.isEmpty()) {
                item("empty") { EmptyCard() }
            } else {
                items(groups, key = { it.key }) { group ->
                    GripCard(group, onMeasure = { choosing = group.grip }, onEdit,
                        onHistory = { historyGrip = group.grip },
                        isOpen = group.key in expanded,
                        onToggle = { expanded = if (group.key in expanded) expanded - group.key else expanded + group.key })
                }
            }


        }
    }

    // Outside the list, so the sheet outlives the card it came from: deleting a grip's last
    // test removes the card while its Undo is still on offer.
    historyGrip?.let { grip ->
        CriticalForceHistorySheet(gripKey = grip.key, title = grip.displayName, onClose = { historyGrip = null })
    }
    choosing?.let { grip ->
        // The kind of max is settled here, before the gauge screen opens.
        MaxMeasureChooser(
            grip = grip,
            initialSeconds = templates.missingTimedLength(grip) ?: 0,
            onMax = { side, seconds ->
                choosing = null
                onMeasure(grip, if (side == Side.both) side else templates.firstHandToMeasure(grip, seconds), seconds)
            },
            onCriticalForce = {
                choosing = null
                onCriticalForce(grip, criticalForceHandsFor(grip, tests))
            },
            onDismiss = { choosing = null },
        )
    }
}

/// On a grip already tested, the hands of its last visit; otherwise one at a time.
internal fun criticalForceHandsFor(grip: GripSpec, tests: List<CriticalForceRecordEntity>): CriticalForceHands =
    tests.filter { it.gripKey == grip.key }.latestHands ?: CriticalForceHands.OneAtATime(Side.left)

/// A new test from the Benchmarks "+": the grip and hands of the last test, else the
/// routines' first grip, one hand at a time.
fun newCriticalForceTest(
    tests: List<CriticalForceRecordEntity>,
    recentGrips: List<GripSpec>,
): Pair<GripSpec, CriticalForceHands> {
    val grip = tests.lastOrNull()?.grip ?: recentGrips.firstOrNull() ?: GripSpec()
    return grip to (tests.latestHands ?: CriticalForceHands.OneAtATime(Side.left))
}

// MARK: - Benchmark groups

/// One grip's card: its maxes (possibly none) and its critical force tests (possibly none),
/// each oldest first with every hand mixed.
internal class BenchmarkGroup(val maxes: MaxGripGroup, val tests: List<CriticalForceRecordEntity>) {
    val key: String get() = maxes.key
    val grip: GripSpec get() = maxes.grip
    val lastActivity: Instant =
        listOfNotNull(maxes.records.lastOrNull()?.recordedAt, maxes.timed.lastOrNull()?.recordedAt,
            tests.lastOrNull()?.recordedAt).maxOrNull() ?: Instant.MIN
}

/// Every grip with a max OR a critical force test — a grip with only a test still gets its
/// card. Most recently active first; a date tie (same morning) breaks on the key, so grips
/// don't swap between launches.
internal fun benchmarkGroupsOf(maxGroups: List<MaxGripGroup>, tests: List<CriticalForceRecordEntity>): List<BenchmarkGroup> {
    val maxesByKey = maxGroups.associateBy { it.key }
    val testsByKey = tests.sortedBy { it.recordedAt }.groupBy { it.gripKey }
    return (maxesByKey.keys + testsByKey.keys).map { key ->
        val cf = testsByKey[key].orEmpty()
        val maxes = maxesByKey[key] ?: MaxGripGroup(key, cf.last().grip, emptyList())
        BenchmarkGroup(maxes, cf)
    }.sortedWith(compareByDescending<BenchmarkGroup> { it.lastActivity }.thenBy { it.key })
}

/// The hands with a test, in the house order: both, left, right.
private fun criticalForceSides(group: BenchmarkGroup): List<Side> =
    listOf(Side.both, Side.left, Side.right).filter { side -> group.tests.any { it.side == side } }

/// "Critical force up 1.2 kg since 12 Jul" — the newest test against the one before it, on
/// the same hand.
internal fun criticalForceProgressLine(tests: List<CriticalForceRecordEntity>): String? {
    val newest = tests.lastOrNull() ?: return null
    val series = tests.filter { it.side == newest.side }
    if (series.size < 2) return L10n.tr("Critical force tested %s", relative(newest.recordedAt))
    val previous = series[series.size - 2]
    val delta = newest.criticalForceKg - previous.criticalForceKg
    val when_ = SHORT_DATE.format(previous.recordedAt.atZone(ZoneId.systemDefault()))
    if (Math.abs(delta) < 0.05) return L10n.tr("Critical force held since %s", when_)
    val verb = if (delta > 0) L10n.tr("up") else L10n.tr("down")
    return L10n.tr("Critical force %s %s %s since %s", verb, WeightUnits.number(Math.abs(delta)), WeightUnits.symbol, when_)
}

// MARK: - Grouping (`MaxGripGroup` and `groupsOf` live beside the read, in `HistoryFeed`)

/// Which hands this grip has records for, in a fixed order so the readout never reshuffles.
internal fun presentSides(group: MaxGripGroup): List<Side> =
    listOf(Side.both, Side.left, Side.right).filter { side -> group.records.any { it.side == side } }

private fun newest(group: MaxGripGroup, side: Side): MaxRecordEntity? =
    group.records.lastOrNull { it.side == side }

/// "Best 31.5 kg · up 2.4 kg since 12 Jul" — the PR beside how the newest test moved against
/// the one before it, ON THE SAME HAND. Comparing across hands would report a difference
/// between your arms as progress.
internal fun progressLine(group: MaxGripGroup): String {
    val sides = presentSides(group)
    val bests = sides.joinToString(" · ") { side ->
        val weight = WeightUnits.number(group.records.filter { it.side == side }.maxOfOrNull { it.kg } ?: 0.0, 1)
        if (sides.size == 1) weight else "${side.displayName} $weight"
    }
    val parts = mutableListOf(WeightUnits.tr("Best %s kg", bests))
    val newest = group.records.lastOrNull()
    if (newest != null) {
        val series = group.records.filter { it.side == newest.side }
        if (series.size >= 2) {
            val previous = series[series.size - 2]
            val delta = newest.kg - previous.kg
            val when_ = SHORT_DATE.format(previous.recordedAt.atZone(ZoneId.systemDefault()))
            parts += changeText(delta, when_)
        }
    }
    return parts.joinToString(" · ")
}

private fun changeText(delta: Double, since: String): String {
    if (Math.abs(delta) < 0.05) return L10n.tr("held since %s", since)
    val verb = if (delta > 0) L10n.tr("up") else L10n.tr("down")
    return WeightUnits.tr("%s %s kg since %s", verb, WeightUnits.number(Math.abs(delta), 1), since)
}

/// Each hand's own sentence, over its days: "Left, Best 28.3 kg · up 1.4 kg since 25 Nov". One
/// sentence for the newest record left out whose it was.
private fun handProgressLine(lines: MaxChartDays): String =
    listOf(Side.left, Side.right, Side.both).mapNotNull { side ->
        val best = lines.best(side) ?: return@mapNotNull null
        val parts = mutableListOf(WeightUnits.tr("Best %s kg", WeightUnits.number(best, 1)))
        val days = lines.maxes.getValue(side)
        if (days.size >= 2) {
            val previous = days[days.size - 2]
            parts += changeText(days.last().kg - previous.kg, SHORT_DATE.format(previous.day.localDate()))
        }
        val name = if (side == Side.both) L10n.tr("Shared max") else side.displayName
        "$name, ${parts.joinToString(" · ")}"
    }.joinToString(". ")

private val SHORT_DATE = LocalizedPattern("d MMM")

/// Plain relative wording, the twin of iOS's `.relative(presentation: .named)`. Deliberately
/// coarse: the useful fact about a max is that it is weeks old, never that it is 19 days old.
internal fun relative(instant: Instant, now: Instant = Instant.now()): String {
    val days = Duration.between(instant, now).toDays()
    return when {
        days <= 0L -> L10n.tr("today")
        days == 1L -> L10n.tr("yesterday")
        days < 7L -> L10n.tr("%d days ago", days)
        days < 14L -> L10n.tr("last week")
        days < 60L -> L10n.tr("%d weeks ago", days / 7)
        days < 365L -> L10n.tr("%d months ago", days / 30)
        else -> L10n.tr("over a year ago")
    }
}

// MARK: - Cards

/// **COLLAPSED BY DEFAULT** (Nuri, 2026-09-30), as on iOS. Shut, a card is the grip and its
/// current maxes — what the percentage targets run on, and what you came to read. Open, it adds
/// critical force, the chart and the actions.
///
/// The prose that used to sit under the chart — "Best … · up … since …" and "Critical force
/// tested … ago" — left the screen: each best sits under its own number, the legend is drawn,
/// and the trend and date are what the chart and the page subtitle already show. TalkBack still
/// hears both sentences on the chart.
@Composable
private fun GripCard(
    benchmark: BenchmarkGroup,
    onMeasure: () -> Unit,
    onEdit: (GripSpec) -> Unit,
    onHistory: () -> Unit,
    isOpen: Boolean,
    onToggle: () -> Unit,
) {
    val palette = LocalGripPalette.current
    val reduceMotion = rememberReduceMotion()
    val group = benchmark.maxes
    val tests = benchmark.tests
    val hasMax = group.records.isNotEmpty()
    val sides = remember(group) { presentSides(group) }
    val cfSides = remember(benchmark) { criticalForceSides(benchmark) }
    val line = remember(group, WeightUnits.current) { if (hasMax) progressLine(group) else null }
    val cfLine = remember(tests, WeightUnits.current) { criticalForceProgressLine(tests) }
    val disclosure = if (isOpen) tr("Expanded") else tr("Collapsed")
    val hint = if (isOpen) tr("Hides the chart and actions") else tr("Shows critical force, the chart and Measure again")
    val interaction = remember { MutableInteractionSource() }

    Card {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(interactionSource = interaction, indication = null, onClick = onToggle)
                .pressFeedback(interaction, scales = false)
                .semantics(mergeDescendants = true) {
                    contentDescription = group.grip.spoken
                    stateDescription = disclosure
                    role = Role.Button
                    onClick(label = hint) { onToggle(); true }
                }
                .testTag("maxes.card.${group.key}"),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphTile(group.grip)
            Text(
                group.grip.displayName,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.inkPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                if (isOpen) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = palette.inkTertiary,
                modifier = Modifier.size(20.dp),
            )
        }
        // Shut, Measure sits bottom-trailing beside the numbers (Nuri, 2026-10-04: measuring
        // again should not cost opening the card first; iOS twin). Open, it gives way to the
        // full Measure again beside Edit.
        //
        // THE SHAPE COMES FROM WHAT FITS, not from a font-scale threshold (2026-10-31, iOS
        // report): three weighted columns plus Measure broke "Shared max" onto two lines at
        // the DEFAULT scale and the unit to "k / g" at 1.3. `ReadoutFit` measures each column
        // with its real text styles and picks the first form that fits: all in one row; the
        // hands in a row with Measure under them; the hands stacked over a full Measure.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val fit = rememberReadoutFit()
            val readoutWidth = fit.readoutWidth(benchmark, sides, cfSides, isOpen = isOpen)
            val form = when {
                isOpen -> if (readoutWidth <= maxWidth) ReadoutForm.Row else ReadoutForm.Stacked
                readoutWidth + 12.dp + fit.compactMeasureWidth() <= maxWidth -> ReadoutForm.Row
                readoutWidth <= maxWidth -> ReadoutForm.MeasureBelow
                else -> ReadoutForm.Stacked
            }
            val stacked = form == ReadoutForm.Stacked
            // Not inside the header's merged node — each hand keeps its own spoken value — but
            // a tap here opens the card too. A bare tap GESTURE, not `clickable`: clickable
            // merges its children into one button and would read both hands as a single node.
            @Composable fun Readout(modifier: Modifier) {
                Column(
                    modifier.pointerInput(onToggle) { detectTapGestures { onToggle() } },
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (hasMax) {
                        // Named once a second kind of max shares the card.
                        if (group.timed.isNotEmpty()) CapsLabel(tr("Peak max"))
                        else if (isOpen && tests.isNotEmpty()) CapsLabel(tr("Max"))
                        CurrentReadout(group, sides, showBest = isOpen, stacked = stacked)
                        if (group.timed.isNotEmpty()) TimedReadout(group, stacked = stacked)
                    } else if (group.timed.isNotEmpty()) {
                        TimedReadout(group, stacked = stacked)
                    } else if (tests.isNotEmpty() && !isOpen) {
                        // Shut, a critical-force-only grip still states its number.
                        CriticalForceReadout(benchmark, cfSides, stacked = stacked)
                    } else {
                        Text(
                            tr("No max yet. Measure one to compare with critical force."),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkTertiary,
                        )
                    }
                }
            }
            when {
                isOpen -> Readout(Modifier.fillMaxWidth())
                form == ReadoutForm.Row ->
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Readout(Modifier.weight(1f))
                        CompactMeasureButton(group.grip, group.key, onMeasure)
                    }
                form == ReadoutForm.MeasureBelow ->
                    // Same capsule, same bottom-trailing corner as its neighbours, one row lower.
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Readout(Modifier.fillMaxWidth())
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                            CompactMeasureButton(group.grip, group.key, onMeasure)
                        }
                    }
                else ->
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Readout(Modifier.fillMaxWidth())
                        SecondaryButton(title = tr("Measure"),
                            modifier = Modifier.fillMaxWidth().testTag("maxes.measure.${group.key}"),
                            onClick = onMeasure)
                    }
            }
        }

        // `Motion.state`, not Compose's unguarded 400 ms default — see `TargetBandRow`.
        AnimatedVisibility(
            visible = isOpen,
            enter = expandVertically(Motion.state(reduceMotion)) + fadeIn(Motion.state(reduceMotion)),
            exit = shrinkVertically(Motion.state(reduceMotion)) + fadeOut(Motion.state(reduceMotion)),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (tests.isNotEmpty() && hasMax) {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val fit = rememberReadoutFit()
                        CriticalForceReadout(benchmark, cfSides,
                            stacked = fit.criticalForceWidth(benchmark, cfSides) > maxWidth)
                    }
                }

                // Hands with maxes of their own; null on a grip with just a shared one.
                val hands = remember(benchmark) {
                    MaxChartDays.of(group.records.map { MaxChartDays.Reading(it.side, it.kg, it.recordedAt) },
                        tests.map { MaxChartDays.Reading(it.side, it.criticalForceKg, it.recordedAt) })
                }
                if (hands != null) {
                    if (hands.isEnoughToDraw) {
                        val spoken = remember(hands, WeightUnits.current) {
                            listOfNotNull(group.grip.spoken, handProgressLine(hands), cfLine).joinToString(". ")
                        }
                        HandMaxChart(hands, spoken, Modifier.fillMaxWidth())
                    }
                } else if (group.records.size + tests.size >= 2) {
                    // A chart needs two points to have a direction; one record is a fact, not a trend.
                    val summary = listOfNotNull(group.grip.spoken, line, cfLine).joinToString(". ")
                    Box(Modifier.semantics { contentDescription = summary }) {
                        MaxChart(
                            sides.map { side ->
                                MaxSeries(
                                    side = side,
                                    points = group.records.filter { it.side == side }
                                        .map { MaxPoint(it.recordedAt.toEpochMilli().toDouble(), it.kg) },
                                )
                            },
                            Modifier.fillMaxWidth(),
                            criticalForce = cfSides.map { side ->
                                MaxSeries(
                                    side = side,
                                    points = tests.filter { it.side == side }
                                        .map { MaxPoint(it.recordedAt.toEpochMilli().toDouble(), it.criticalForceKg) },
                                )
                            },
                        )
                    }
                }

                // Half the row each while both labels fit one line; once "Measure again" would wrap
                // inside its capsule, each action takes the full row instead.
                run.nuri.getagrip.ui.components.EqualCellsOrStack(Modifier.fillMaxWidth(), spacing = 12.dp) {
                    if (hasMax) {
                        TextButton(onClick = { onEdit(group.grip) }, modifier = Modifier
                            .testTag("maxes.edit.${group.key}")) {
                            Text(tr("Edit"), color = palette.inkPrimary, fontWeight = FontWeight.SemiBold)
                        }
                    } else {
                        // Holds the leading half open; dropped when the actions stack.
                        Box(Modifier)
                    }
                    SecondaryButton(title = if (hasMax || group.timed.isNotEmpty()) tr("Measure again") else tr("Measure max"),
                        modifier = Modifier.testTag("maxes.measure.${group.key}")) {
                        onMeasure()
                    }
                }
                // Only on a grip that has been tested: a critical force door on every card was an
                // orphan row, and the test's own setup reaches any grip.
                if (tests.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        val historyLabel = L10n.tr("All critical force tests on %s", group.grip.spoken)
                        TextButton(onClick = onHistory, modifier = Modifier.weight(1f)
                            .semantics { contentDescription = historyLabel }
                            .testTag("maxes.cf.history.${group.key}")) {
                            Icon(Icons.AutoMirrored.Outlined.List, contentDescription = null, tint = palette.inkPrimary,
                                modifier = Modifier.size(18.dp))
                            // Standing alone now that Measure asks max or critical force.
                            Text(tr("Critical force history"), color = palette.inkPrimary, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 6.dp))
                        }
                    }
                }
            }
        }
    }
}

/// Critical force per hand, each with its share of that hand's max when it was tested.
@Composable
private fun CriticalForceReadout(group: BenchmarkGroup, sides: List<Side>, stacked: Boolean) {
    val palette = LocalGripPalette.current
    @Composable fun Readout(side: Side, modifier: Modifier = Modifier) {
        group.tests.lastOrNull { it.side == side }?.let { test ->
            val pct = test.percentOfMax?.let { roundedPercent(it) }
            val label = L10n.tr("Critical force, %s",
                if (side == Side.both) L10n.tr("both hands") else side.displayName)
            val value = WeightUnits.text(test.criticalForceKg) +
                (pct?.let { ", " + L10n.tr("%d %% of max", it) } ?: "")
            Column(modifier.testTag("maxes.cf.current.${group.key}.${side.rawValue}")
                .clearAndSetSemantics { contentDescription = "$label, $value" },
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(handName(side), style = MaterialTheme.typography.labelMedium, color = palette.inkSecondary, maxLines = 1, softWrap = false)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                    KgText(test.criticalForceKg, prominent = true)
                    pct?.let {
                        Text(tr("%d %%", it), style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary, modifier = Modifier.padding(bottom = 2.dp))
                    }
                }
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        CapsLabel(tr("Critical force"))
        HandsLayout(stacked) { sides.forEach { Readout(it) } }
    }
}

/// The shut card's Measure: an outlined capsule drawn 32 dp tall inside a 48 dp hit area, so it
/// sits beside the numbers without making the card taller.
@Composable
private fun CompactMeasureButton(grip: GripSpec, key: String, onMeasure: () -> Unit) {
    val palette = LocalGripPalette.current
    val interaction = remember { MutableInteractionSource() }
    val label = tr("Measure")
    val spoken = L10n.tr("%s for %s", label, grip.spoken)
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onMeasure)
            .pressFeedback(interaction)
            .semantics { contentDescription = spoken }
            .testTag("maxes.measure.$key"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .heightIn(min = 32.dp)
                .border(1.dp, palette.inkTertiary.copy(alpha = 0.35f), CircleShape)
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                color = palette.graphite)
        }
    }
}

@Composable
private fun EmptyCard() {
    Card {
        CapsLabel(tr("No maxes yet"))
    }
}

/// The current WORKING numbers, trailing the title. One value for a both-hands grip; a
/// compact L/R pair once the hands have their own records — because 25 % of the left max and
/// 25 % of the right max are simply different kilograms, and this is where you see that.
@Composable
private fun CurrentReadout(group: MaxGripGroup, sides: List<Side>, showBest: Boolean = false, stacked: Boolean) {
    val palette = LocalGripPalette.current
    @Composable fun Readout(side: Side, modifier: Modifier = Modifier) {
        newest(group, side)?.let { record ->
            val label = if (side == Side.both) tr("Shared max") else side.displayName
            // The PR, under the number it is the best OF — only when the working max is below
            // it, so a card at its best says nothing extra. Spoken too: the node clears its
            // children, so a best that is only drawn would be invisible to TalkBack.
            val best = bestShown(group, side, record.kg, showBest)
            val bestText = best?.let { tr("best %s", WeightUnits.number(it, 1)) }
            val spoken = listOfNotNull("$label, ${WeightUnits.text(record.kg)}", bestText).joinToString(", ")
            Column(modifier.testTag("maxes.current.${group.key}.${side.rawValue}")
                .clearAndSetSemantics { contentDescription = spoken },
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = palette.inkSecondary, maxLines = 1, softWrap = false)
                KgText(record.kg, prominent = true)
                bestText?.let {
                    Text(it, style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = palette.inkTertiary)
                }
            }
        }
    }
    HandsLayout(stacked) { sides.forEach { Readout(it) } }
}

/// Each timed length on its own line, newest value per hand — what a routine set to "90 % of
/// your 10 s max" runs on. Shown shut as well as open: like the peak, targets are made of it.
@Composable
private fun TimedReadout(group: MaxGripGroup, stacked: Boolean) {
    val palette = LocalGripPalette.current
    val lengths = group.timed.map { it.durationSeconds }.toSortedSet()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 6.dp)) {
        lengths.forEach { seconds ->
            val series = group.timed.filter { it.durationSeconds == seconds }
            val sides = listOf(Side.both, Side.left, Side.right).filter { side -> series.any { it.side == side } }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                CapsLabel(tr("%d s max", seconds))
                @Composable fun Readout(side: Side, modifier: Modifier = Modifier) {
                    val record = series.lastOrNull { it.side == side } ?: return
                    val label = if (side == Side.both) tr("Shared max") else side.displayName
                    val spoken = "${tr("%d second max", seconds)}, $label, ${WeightUnits.text(record.kg)}"
                    Column(modifier.testTag("maxes.timed.${group.key}.$seconds.${side.rawValue}")
                        .clearAndSetSemantics { contentDescription = spoken },
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(label, style = MaterialTheme.typography.labelMedium, color = palette.inkSecondary, maxLines = 1, softWrap = false)
                        KgText(record.kg, prominent = false)
                    }
                }
                HandsLayout(stacked) { sides.forEach { Readout(it) } }
            }
        }
    }
}

/// The PR under a working max, or nil when the card is shut or the max IS the best.
private fun bestShown(group: MaxGripGroup, side: Side, current: Double, showBest: Boolean): Double? =
    group.records.filter { it.side == side }.maxOfOrNull { it.kg }?.takeIf { showBest && it > current + 0.05 }

/// The three shapes a card's readout takes — see `GripCard`. iOS twin: the `ViewThatFits`
/// in `MaxesTab.gripCard`.
private enum class ReadoutForm { Row, MeasureBelow, Stacked }

private val HANDS_GAP = 16.dp

/// The hands side by side at their own widths, or one under another. Columns are not
/// stretched to equal shares: an equal share is what broke a wide label or number while a
/// narrow neighbour had room to spare.
@Composable
private fun HandsLayout(stacked: Boolean, content: @Composable () -> Unit) {
    if (stacked) Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
    else Row(horizontalArrangement = Arrangement.spacedBy(HANDS_GAP)) { content() }
}

@Composable
private fun rememberReadoutFit(): ReadoutFit {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val typography = MaterialTheme.typography
    return remember(measurer, density, typography) { ReadoutFit(measurer, density, typography) }
}

/// Single-line widths of a card's readout, measured with the SAME text styles the readout
/// draws (a `TextMeasurer`, not a character estimate — iOS measures with `ViewThatFits`), so
/// the row-or-stack decision is exact. Compose has no `ViewThatFits`; a `SubcomposeLayout`
/// of every candidate would compose each readout, and its test tags, three times over.
private class ReadoutFit(
    private val measurer: TextMeasurer,
    private val density: Density,
    private val typography: Typography,
) {
    private fun width(text: String, style: TextStyle): Dp =
        with(density) { measurer.measure(text, style, softWrap = false, maxLines = 1).size.width.toDp() }

    /// `KgText`: the number, 2 dp, the unit.
    private fun kg(kg: Double, prominent: Boolean): Dp {
        val number = (if (prominent) typography.headlineSmall else typography.bodyLarge)
            .copy(fontFeatureSettings = "tnum", fontWeight = FontWeight.SemiBold)
        return width(WeightUnits.number(kg, 1), number) + 2.dp + width(WeightUnits.symbol, typography.labelSmall)
    }

    private fun label(text: String) = width(text, typography.labelMedium)

    private fun row(columns: List<Dp>): Dp =
        if (columns.isEmpty()) 0.dp else columns.fold(0.dp) { sum, column -> sum + column } + HANDS_GAP * (columns.size - 1)

    @Composable
    fun compactMeasureWidth(): Dp =
        width(tr("Measure"), typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)) + 28.dp

    @Composable
    fun readoutWidth(benchmark: BenchmarkGroup, sides: List<Side>, cfSides: List<Side>, isOpen: Boolean): Dp {
        val group = benchmark.maxes
        return when {
            group.records.isNotEmpty() -> maxOf(currentWidth(group, sides, showBest = isOpen), timedWidth(group))
            group.timed.isNotEmpty() -> timedWidth(group)
            benchmark.tests.isNotEmpty() && !isOpen -> criticalForceWidth(benchmark, cfSides)
            else -> 0.dp
        }
    }

    @Composable
    private fun currentWidth(group: MaxGripGroup, sides: List<Side>, showBest: Boolean): Dp {
        val shared = tr("Shared max")
        return row(sides.mapNotNull { side ->
            val record = newest(group, side) ?: return@mapNotNull null
            val best = bestShown(group, side, record.kg, showBest)
            maxOf(label(if (side == Side.both) shared else side.displayName), kg(record.kg, prominent = true),
                best?.let { width(tr("best %s", WeightUnits.number(it, 1)),
                    typography.labelMedium.copy(fontFeatureSettings = "tnum")) } ?: 0.dp)
        })
    }

    @Composable
    private fun timedWidth(group: MaxGripGroup): Dp {
        val shared = tr("Shared max")
        return group.timed.map { it.durationSeconds }.distinct().maxOfOrNull { seconds ->
            val series = group.timed.filter { it.durationSeconds == seconds }
            row(listOf(Side.both, Side.left, Side.right).mapNotNull { side ->
                val record = series.lastOrNull { it.side == side } ?: return@mapNotNull null
                maxOf(label(if (side == Side.both) shared else side.displayName), kg(record.kg, prominent = false))
            })
        } ?: 0.dp
    }

    @Composable
    fun criticalForceWidth(benchmark: BenchmarkGroup, sides: List<Side>): Dp = row(sides.mapNotNull { side ->
        val test = benchmark.tests.lastOrNull { it.side == side } ?: return@mapNotNull null
        val pct = test.percentOfMax?.let { roundedPercent(it) }
        val number = kg(test.criticalForceKg, prominent = true) +
            (pct?.let { 6.dp + width(tr("%d %%", it), typography.bodySmall) } ?: 0.dp)
        maxOf(label(handName(side)), number)
    })
}

@Composable
internal fun KgText(kg: Double, prominent: Boolean) {
    val palette = LocalGripPalette.current
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
        Text(
            WeightUnits.number(kg, 1),
            // A MEASUREMENT snaps rather than rolling; no `animateContentSize`, no numeric
            // transition. There is nothing counting here.
            style = (if (prominent) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.bodyLarge)
                .copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
            color = if (prominent) palette.inkPrimary else palette.inkSecondary,
            maxLines = 1,
            softWrap = false,
        )
        Text(WeightUnits.symbol, style = MaterialTheme.typography.labelSmall, color = palette.inkTertiary,
            maxLines = 1, softWrap = false)
    }
}

@Composable
internal fun GlyphTile(grip: GripSpec, side: androidx.compose.ui.unit.Dp = 44.dp) {
    val palette = LocalGripPalette.current
    Box(
        Modifier
            .size(side)
            .background(palette.inkTertiary.copy(alpha = 0.16f), RoundedCornerShape(10.dp))
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        FingerGlyph(grip.fingers, position = grip.position, dot = 5.dp, gap = 2.5.dp)
    }
}

@Composable
private fun Card(
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(Metrics.radiusCard),
        color = LocalGripPalette.current.card,
        modifier = modifier.widthIn(max = Metrics.maxContentWidth).fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Preview(name = "MaxesTab", showBackground = true, widthDp = 400, heightDp = 860)
@Composable
private fun MaxesTabPreview() {
    PreviewWorld { feed ->
        MaxesTabScreen(onAddMax = {}, onMeasure = { _, _, _ -> }, onEdit = {}, feed = feed)
    }
}
