// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.runner

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import run.nuri.getagrip.engine.FingerSet
import run.nuri.getagrip.engine.GripSpec
import run.nuri.getagrip.engine.L10n
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.runner.RestFocusPresentation
import run.nuri.getagrip.runner.RunnerSession
import run.nuri.getagrip.runner.RunnerSnapshot
import run.nuri.getagrip.ui.components.PalmGeometry
import run.nuri.getagrip.ui.components.PullHandle
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.theme.GripPalette
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.theme.armedText
import run.nuri.getagrip.ui.units.WeightUnits

// THE TWO HANDS — the runner of a routine that rests after both hands. A hand empties when it
// lets go and refills as it rests, so which one is ready is seen before anything is read. The
// word says what to do, and no number is spent on a hand.
//
// The pair stands at the panel's top, in one place all session, and no hand hangs under the
// camera. No gauge, or a phone on its side: a small hand either side of the words.

/// `PalmHand`'s own finger, at the sizes this screen draws it.
private val PALM_FINGER = PalmGeometry.BAR_WIDTH.dp
private val TOP_FINGER = PALM_FINGER * 0.9f
private val SMALL_FINGER = PALM_FINGER * 0.5f
private val DIAL_FINGER = PALM_FINGER * 0.64f

/// Two half-widths of this put the pair as far apart as they read as one drawing.
private val PAIR_MAX_WIDTH = 328.dp

/// A phone on its side, or a window too short for its text: a rest card of its own would leave
/// the countdown no room under it. There the pulling card stays in every phase, with the seconds
/// on it and the small pair beside the word, and the readouts scroll.
@Composable
internal fun isShortWindow(): Boolean {
    val window = LocalConfiguration.current
    if (window.orientation == Configuration.ORIENTATION_LANDSCAPE && window.screenHeightDp < 480) return true
    val fontScale = LocalDensity.current.fontScale
    // At accessibility sizes the rest card stands alone, shorter than the pulling one.
    return window.screenHeightDp < if (fontScale >= 1.5f) 720f else 560 * fontScale
}

/// The word shrinks before it wraps: at large text a phrase may take two lines, one word never
/// does (it would break inside itself).
@Composable
private fun linesFor(word: String): Int = if (LocalDensity.current.fontScale >= 1.5f && ' ' in word) 2 else 1

/// Both hands at the top of the panel, in every phase. Their names stand under them at rest,
/// and carry the sentence a screen reader hears.
@Composable
internal fun TwoHandsPair(session: RunnerSession, snapshot: RunnerSnapshot, tint: Color) {
    Row(Modifier.widthIn(max = PAIR_MAX_WIDTH).fillMaxWidth().padding(top = 4.dp, bottom = 4.dp)
        .testTag("runner.twoHands.top").clearAndSetSemantics {}) {
        for (side in listOf(Side.left, Side.right)) Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            LiveHand(session, snapshot, side, tint, TOP_FINGER)
        }
    }
}

/// Short of height: the pulling card's word between the two hands.
@Composable
internal fun TwoHandsWord(session: RunnerSession, snapshot: RunnerSnapshot, tint: Color, isConnected: Boolean) {
    Row(
        Modifier.fillMaxWidth().testTag("runner.twoHands.small"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LiveHand(session, snapshot, Side.left, tint, SMALL_FINGER)
        Prompt(snapshot, tint, timerOnly = false, isConnected = isConnected,
            modifier = Modifier.weight(1f), minFontSize = 12.sp,
            maxLines = linesFor(promptText(snapshot, timerOnly = false, isConnected = isConnected)))
        LiveHand(session, snapshot, Side.right, tint, SMALL_FINGER)
    }
}

/// No gauge: the grip and its target between the two hands, above the ring, in every phase. A
/// new grip is announced here, where it is named, so the ring keeps the notice's room.
@Composable
internal fun TwoHandsGripRow(session: RunnerSession, snapshot: RunnerSnapshot, tint: Color) {
    val palette = LocalGripPalette.current
    val grip = snapshot.grip ?: return
    // Laid out in every phase once any pull has a target, so the ring under it cannot move.
    val reserved = remember(session) { session.runner.slots.firstNotNullOfOrNull { it.targetBand } }
    val next = snapshot.upcomingGrip
    val changes = snapshot.newGripID != null || next != null
    Row(
        Modifier.fillMaxWidth().heightIn(min = (44 * LocalDensity.current.fontScale).dp)
            .testTag("runner.twoHands.small")
            .semantics(mergeDescendants = true) {
                contentDescription = spokenGrip(snapshot, grip, timerOnly = true) +
                    (next?.let { ". " + L10n.tr("Next grip: %s", it.spoken) } ?: "")
                if (changes) liveRegion = LiveRegionMode.Polite
            },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LiveHand(session, snapshot, Side.left, tint, DIAL_FINGER)
        Column(Modifier.weight(1f).clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (next == null) grip.shortName else "${grip.shortName} → ${next.shortName}",
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium,
                color = if (changes) palette.armedText else palette.inkSecondary,
                textAlign = TextAlign.Center, maxLines = 2)
            (snapshot.targetBand ?: reserved)?.let { band ->
                Text(WeightUnits.band(band), style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                    color = if (snapshot.targetBand == null) Color.Transparent else palette.inkSecondary)
            }
        }
        LiveHand(session, snapshot, Side.right, tint, DIAL_FINGER)
    }
}

/// The rest card, under the two hands: whose turn it is, the word, then the grip about to be
/// pulled and its target.
///
/// `RestFocusHeaderFrame` gives it exactly the pulling card's height, so nothing under it moves.
/// At large text it stands alone and scrolls: the routine's pills and counts come back inside it.
@Composable
internal fun TwoHandsRestCard(
    snapshot: RunnerSnapshot,
    tint: Color,
    isConnected: Boolean,
    routineRow: (@Composable () -> Unit)? = null,
) {
    val palette = LocalGripPalette.current
    val largeText = LocalDensity.current.fontScale >= 1.5f
    Column(
        Modifier.fillMaxWidth().then(if (largeText) Modifier else Modifier.fillMaxSize())
            .testTag("runner.twoHandsRest"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.Top),
    ) {
        val next = nextHandText(snapshot)
        Row(
            Modifier.widthIn(max = PAIR_MAX_WIDTH).fillMaxWidth().testTag("runner.twoHands.next")
                .clearAndSetSemantics { if (next != null) contentDescription = next },
        ) {
            HandName(Side.left, snapshot, Modifier.weight(1f))
            HandName(Side.right, snapshot, Modifier.weight(1f))
        }
        if (!largeText) Spacer(Modifier.height(4.dp))
        val word = promptText(snapshot, timerOnly = false, isConnected = isConnected)
        // The hands' own sentence carries the hand, so the word is spoken alone. One line at any
        // size: the countdown under the card needs the room of a second.
        Prompt(snapshot, tint, timerOnly = false, isConnected = isConnected, minFontSize = 12.sp,
            reservesTwoLines = false, spoken = word)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            snapshot.grip?.let { grip ->
                val changes = snapshot.gripChangesNext || snapshot.newGripID != null
                Text(grip.line, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                    color = if (changes) palette.armedText else palette.inkSecondary, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().testTag("runner.restFocus.grip").semantics {
                        contentDescription = if (changes) L10n.tr("New grip: %s", grip.spoken) else grip.spoken
                    })
            }
            snapshot.targetBand?.let { band ->
                val spoken = tr("Next target: %s–%s %s", WeightUnits.number(band.start),
                    WeightUnits.number(band.endInclusive), WeightUnits.symbol)
                Text(WeightUnits.band(band), style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                    color = palette.inkSecondary, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().testTag("runner.restFocus.target")
                        .semantics { contentDescription = spoken })
            }
        }
        if (largeText) {
            routineRow?.invoke()
            RestCounts(snapshot)
        }
    }
}

@Composable
private fun HandName(side: Side, snapshot: RunnerSnapshot, modifier: Modifier) {
    val palette = LocalGripPalette.current
    val isNext = side == snapshot.side
    BasicText(
        handLabel(side, isNext),
        style = MaterialTheme.typography.titleSmall.copy(textAlign = TextAlign.Center,
            fontWeight = if (isNext) FontWeight.Bold else FontWeight.Medium,
            color = if (isNext) palette.inkPrimary else palette.inkSecondary),
        autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 15.sp),
        maxLines = 1,
        modifier = modifier,
    )
}

internal fun handLabel(side: Side, isNext: Boolean): String = L10n.tr(when {
    side == Side.left -> if (isNext) "Left next" else "Left"
    else -> if (isNext) "Right next" else "Right"
})

/// One hand and its fill. **The fill is read while DRAWING, never here**: it moves with the
/// gauge's samples, and a sample must not recompose the card.
@Composable
private fun LiveHand(
    session: RunnerSession,
    snapshot: RunnerSnapshot,
    side: Side,
    tint: Color,
    finger: Dp,
    modifier: Modifier = Modifier,
) {
    val left = snapshot.leftGrip ?: return
    val right = snapshot.rightGrip ?: return
    HandFill(
        grip = if (side == Side.left) left else right,
        side = side,
        tint = handTint(snapshot, side, tint, LocalGripPalette.current),
        finger = finger,
        // Room for a thumb all session once any set pinches, so nothing moves when the grip changes.
        reservesThumb = remember(session) { session.plan.sets.any { it.grip.fingers.hasThumb } },
        modifier = modifier,
    ) { if (side == Side.left) session.leftRecovery else session.rightRecovery }
}

/// The phase's colour belongs to the hand the word is about: the one pulling, and the one a
/// switch hands over to. A hand that is resting is steel.
internal fun handTint(snapshot: RunnerSnapshot, side: Side, tint: Color, palette: GripPalette): Color {
    val called = when {
        snapshot.isHandSwitch -> snapshot.side
        RestFocusPresentation.isBetweenPulls(snapshot.phase) -> null
        else -> snapshot.handOnEdge ?: snapshot.side
    }
    return if (side == called) tint else palette.calm
}

/// A hand held up: `PalmHand`'s fingers on one knuckle line and the thumb lying under the index,
/// as in `FingerGlyph`. The fingers on the edge fill from the bottom, the others are outlines.
///
/// A fill is each finger's OWN shape cut at the level, never a shorter finger: a short capsule
/// reads as a different finger. An exercise's handle has one bar, which fills from left to right,
/// under cords that keep the hand's colour however empty it is.
@Composable
private fun HandFill(
    grip: GripSpec,
    side: Side,
    tint: Color,
    finger: Dp,
    reservesThumb: Boolean,
    modifier: Modifier = Modifier,
    fraction: () -> Float,
) {
    val palette = LocalGripPalette.current
    val track = palette.timeTrack()
    val outline = palette.inkTertiary
    val unit = finger / PalmGeometry.BAR_WIDTH
    val height = unit * if (reservesThumb) HAND_HEIGHT_WITH_THUMB else PalmGeometry.BAR_LENGTH
    Spacer(
        modifier.size(unit * PalmGeometry.handWidthDp(), height).drawWithCache {
            // Down to the room it was given, both ways alike, standing on the same line.
            val scale = minOf(unit.toPx(), size.width / PalmGeometry.handWidthDp(),
                size.height / (height / unit))
            val origin = Offset((size.width - PalmGeometry.handWidthDp() * scale) / 2, 0f)
            val shapes = handShapes(grip.fingers, side).map { (rect, isOn) ->
                Rect(origin + rect.topLeft * scale, rect.size * scale) to isOn
            }
            val used = Path()
            val unused = Path()
            val stroke = 1.dp.toPx()
            for ((rect, isOn) in shapes) {
                val radius = CornerRadius(minOf(rect.width, rect.height, PalmGeometry.BAR_WIDTH * scale) / 2)
                if (isOn) used.addRoundRect(RoundRect(rect, radius))
                else unused.addRoundRect(RoundRect(rect.deflate(stroke / 2), radius))
            }
            val filling = shapes.filter { it.second }.map { it.first }
            val cords = if (grip.fingers.isEmpty) PullHandle.cordsPath(
                Rect(origin, Size(PalmGeometry.handWidthDp(), PalmGeometry.BAR_LENGTH) * scale)) else null
            onDrawBehind {
                if (cords != null) drawPath(cords, tint)
                drawPath(unused, outline, style = Stroke(stroke))
                val level = fraction()
                if (level >= 1f) {
                    drawPath(used, tint)
                } else {
                    drawPath(used, track)
                    if (level > 0f) clipPath(used) {
                        for (rect in filling) if (cords != null) {
                            drawRect(tint, rect.topLeft, Size(rect.width * level, rect.height))
                        } else {
                            val filled = rect.height * level
                            drawRect(tint, Offset(rect.left, rect.bottom - filled), Size(rect.width, filled))
                        }
                    }
                }
            }
        }.clearAndSetSemantics {},
    )
}

/// `FingerGlyph`'s thumb: two fingers wide, under the index side.
private const val THUMB_GAP = PalmGeometry.BAR_GAP * 0.6f
private const val THUMB_HEIGHT = PalmGeometry.BAR_WIDTH * 0.62f
private const val HAND_HEIGHT_WITH_THUMB = PalmGeometry.BAR_LENGTH + THUMB_GAP + THUMB_HEIGHT

/// Every digit's box in `PalmGeometry`'s dp, left to right on screen, and whether it is on the
/// edge. An exercise has no fingers: the bar of its handle, the same on either side.
internal fun handShapes(fingers: FingerSet, side: Side): List<Pair<Rect, Boolean>> {
    val base = PalmGeometry.BAR_LENGTH
    if (fingers.isEmpty) return listOf(PullHandle.bar(Rect(0f, 0f, PalmGeometry.handWidthDp(), base)) to true)
    val shapes = (0 until 4).mapTo(mutableListOf()) { slot ->
        val anatomical = PalmGeometry.anatomical(slot, side)
        val x = slot * PalmGeometry.PITCH
        Rect(x, base - PalmGeometry.fingerLengthDp(anatomical), x + PalmGeometry.BAR_WIDTH, base) to
            fingers.contains(FingerSet.allFingers[anatomical])
    }
    if (fingers.hasThumb) {
        val width = PalmGeometry.BAR_WIDTH * 2 + PalmGeometry.BAR_GAP
        val x = if (PalmGeometry.isMirrored(side)) PalmGeometry.handWidthDp() - width else 0f
        shapes += Rect(x, base + THUMB_GAP, x + width, base + THUMB_GAP + THUMB_HEIGHT) to true
    }
    return shapes
}
