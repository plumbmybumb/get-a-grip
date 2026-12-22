// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import run.nuri.getagrip.engine.HandMode
import run.nuri.getagrip.engine.L10n
import run.nuri.getagrip.engine.PlanMath
import run.nuri.getagrip.engine.SessionPlan
import run.nuri.getagrip.engine.SetPlan
import run.nuri.getagrip.engine.Side
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.theme.LocalGripPalette

/// The real L R L R sequence the Hands choice produces for the first set — or R L R L,
/// once the routine starts on the right.
///
/// Fill-vs-outline, never two hues: it has to survive Reduce Transparency and
/// colourblindness, and a legend explaining which colour is which hand would be a legend
/// for a control that exists to remove one.
@Composable
fun HandOrderStrip(
    mode: HandMode,
    repsPerSide: Int,
    modifier: Modifier = Modifier,
    startingHand: Side = Side.left,
) {
    val set = SetPlan(repsPerSide = maxOf(0, repsPerSide))
    val totalPulls = PlanMath.repCount(set, mode)
    // Large sets use a sentence. Do not allocate a hand marker for every pull just
    // to discover that the diagram would be too dense to display.
    val sides = if (totalPulls in 1..12) {
        PlanMath.handSequence(set, SessionPlan(handMode = mode, startingHand = startingHand))
    } else {
        emptyList()
    }
    val sentence = sentence(mode, startingHand, totalPulls, maxOf(0, repsPerSide))

    // ONE element with one spoken sentence: twelve focusable capsules is twelve swipes to
    // learn something a sentence says once.
    Box(modifier.semantics(mergeDescendants = true) { contentDescription = sentence }) {
        // Past twelve pulls a row of capsules stops being countable at a glance and becomes
        // a texture, so the sentence takes over.
        if (totalPulls == 0 || totalPulls > 12) {
            Sentence(sentence)
        } else {
            BoxWithConstraints {
                // TRANSLATION NOTE: iOS wraps this in `ViewThatFits`, which measures the
                // strip and falls back to the sentence when it overflows. Compose has no
                // such container, so the same decision is made from the measured width —
                // and the count cases above stay separate, because an absent candidate
                // measuring zero would "fit" and draw nothing at all for an empty set.
                //
                // Pulls stand close together when no rest comes between them: both hands of one
                // rep, when the routine rests after both.
                val groups = sides.chunked(if (mode == HandMode.alternateRounds) 2 else 1)
                val gap = if (mode == HandMode.alternateRounds) PAIR_GAP else GAP
                val needed = sides.sumOf { width(it).value.toDouble() } +
                    (groups.size - 1) * gap.value + (sides.size - groups.size) * GAP_IN_PAIR.value
                if (needed <= maxWidth.value) {
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        groups.forEach { group ->
                            Row(horizontalArrangement = Arrangement.spacedBy(GAP_IN_PAIR)) {
                                group.forEach { Capsule(it) }
                            }
                        }
                    }
                } else {
                    Sentence(sentence)
                }
            }
        }
    }
}

@Composable
private fun Capsule(side: Side) {
    val palette = LocalGripPalette.current
    val shape = RoundedCornerShape(CAPSULE / 2)
    Box(
        Modifier
            .width(width(side))
            .height(CAPSULE * 2)
            .then(
                if (side == Side.right) {
                    Modifier.border(1.5.dp, palette.inkTertiary.copy(alpha = 0.6f), shape)
                } else {
                    Modifier.background(palette.graphite, shape)
                },
            )
            .clearAndSetSemantics {},
    )
}

@Composable
private fun Sentence(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = LocalGripPalette.current.inkSecondary,
        modifier = Modifier.clearAndSetSemantics {},
    )
}

private val CAPSULE = 9.dp
private val GAP = 5.dp
private val GAP_IN_PAIR = 2.25.dp
private val PAIR_GAP = 12.5.dp

/// One pull with two hands on the edge is ONE event, drawn wide rather than as a left and
/// a right side by side — which would read as two pulls.
private fun width(side: Side) = if (side == Side.both) CAPSULE * 2.2f else CAPSULE

private fun sentence(mode: HandMode, startingHand: Side, count: Int, perSide: Int): String {
    val startsRight = startingHand == Side.right
    return when (mode) {
        HandMode.alternateEachRep ->
            if (startsRight) L10n.tr("Right, left, right, left — %s", pulls(count))
            else L10n.tr("Left, right, left, right — %s", pulls(count))
        HandMode.alternateRounds ->
            if (startsRight) L10n.tr("Right, left, then rest.")
            else L10n.tr("Left, right, then rest.")
        HandMode.alternateEachSet ->
            if (startsRight) L10n.tr("All %d on the right, then all %d on the left", perSide, perSide)
            else L10n.tr("All %d on the left, then all %d on the right", perSide, perSide)
        HandMode.bothHands -> L10n.tr("One pull, both hands — %s", pulls(count))
    }
}

/// A one-pull set would otherwise be spoken "1 pulls" in the one mode where that count can
/// be odd.
private fun pulls(n: Int) = L10n.tr("%d %s", n, L10n.tr(if (n == 1) "pull" else "pulls"))

@Preview(name = "HandOrderStrip", showBackground = true, widthDp = 360)
@Composable
private fun HandOrderStripPreview() {
    GetAGripTheme {
        androidx.compose.foundation.layout.Column(
            Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            HandOrderStrip(HandMode.alternateEachRep, 6)
            HandOrderStrip(HandMode.alternateEachRep, 6, startingHand = Side.right)
            HandOrderStrip(HandMode.alternateRounds, 6)
            HandOrderStrip(HandMode.alternateEachSet, 6)
            HandOrderStrip(HandMode.bothHands, 4)
        }
    }
}
