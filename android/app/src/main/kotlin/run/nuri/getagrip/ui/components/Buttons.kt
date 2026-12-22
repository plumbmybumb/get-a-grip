// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.launch
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.theme.Metrics
import run.nuri.getagrip.ui.theme.Motion
import run.nuri.getagrip.ui.theme.rememberReduceMotion

/// **Press-down feedback is INSTANT; only the release springs.**
///
/// The iOS `PressFeedbackButtonStyle` animates asymmetrically and the reason is measured,
/// not aesthetic: with a symmetric 0.25 s spring the dip was still ramping when most taps
/// ended, so every button in the app read as slightly laggy — not because anything was
/// slow, but because the acknowledgement was.
///
/// `scales = false` for row-sized cards: a card that scales on press drags its own
/// material backdrop out from under it, so those rows get the opacity dip alone.
///
/// TRANSLATION NOTE: SwiftUI expresses this as a `ButtonStyle` receiving
/// `configuration.isPressed`. Compose's `InteractionSource` press arrives ~100 ms LATE inside
/// a scrolling container (the clickable waits to rule out a scroll), so a tap in the builder
/// acknowledged after the finger was already lifting (responsiveness audit, 2026-10-01).
/// The pointer is watched directly instead: touch-down snaps, release or a scroll taking
/// the gesture springs back. Nothing is consumed, so scrolling and clicking are untouched.
/// The `InteractionSource` still drives presses that arrive without a pointer (keyboard).
/// Animated values are read in the graphics layer, never during composition.
@Composable
fun Modifier.pressFeedback(
    interactionSource: InteractionSource,
    scales: Boolean = true,
): Modifier {
    val reduceMotion = rememberReduceMotion()
    /// 0 at rest, 1 pressed.
    val press = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val release = rememberUpdatedState(Motion.state<Float>(reduceMotion))
    /// A pointer owns the current gesture, so the interaction stream must not replay it late.
    val pointerDown = remember { booleanArrayOf(false) }
    LaunchedEffect(interactionSource) {
        interactionSource.interactions.collect { interaction ->
            if (pointerDown[0]) return@collect
            when (interaction) {
                is PressInteraction.Press -> press.snapTo(1f)
                is PressInteraction.Release, is PressInteraction.Cancel -> press.animateTo(0f, release.value)
            }
        }
    }
    return this
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                pointerDown[0] = true
                scope.launch { press.snapTo(1f) }
                // Null when a scroll consumed the gesture: the press is withdrawn either way.
                waitForUpOrCancellation()
                scope.launch {
                    press.animateTo(0f, release.value)
                    pointerDown[0] = false
                }
            }
        }
        .graphicsLayer {
            val p = press.value
            // The dip in opacity is NOT conditional on reduce motion: it is the
            // acknowledgement itself, and someone who asked for less movement still has to
            // see the tap register.
            val scale = if (scales && !reduceMotion) 1f - p * (1f - PRESS_SCALE) else 1f
            scaleX = scale
            scaleY = scale
            alpha = 1f - p * (1f - PRESS_ALPHA)
        }
}

private const val PRESS_SCALE = 0.975f
private const val PRESS_ALPHA = 0.92f

/// A capsule around one line of a label, at every text size. **The corners stop growing there**:
/// a true capsule around several lines is an oval, and its ends cut the first letter of each.
internal val CapsuleShape = RoundedCornerShape(32.dp)

/// Material's text button in the app's own corners. Its own shape is that same oval, and here it
/// is not even drawn: the letters simply went missing. Smaller than `CapsuleShape`, because these
/// labels can start at the very edge.
@Composable
fun TextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.textButtonColors(),
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) = androidx.compose.material3.TextButton(onClick, modifier, enabled, shape = textButtonShape, colors = colors,
    contentPadding = contentPadding, interactionSource = interactionSource, content = content)

private val textButtonShape = RoundedCornerShape(Metrics.radiusInner)

/// The filled primary action.
///
/// **The label ink is EXPLICIT and it has to be.** `palette.graphite` inverts with the
/// colour scheme — near-black in light, near-WHITE in dark — and on iOS the system's own
/// label choice did not follow it, which rendered the one control the whole ritual hangs
/// off as white-on-white in dark mode. `graphiteInverse` is that opposite ink, and it is
/// right for the tinted variants too (white on bleu in light, near-black on the lighter
/// dark-mode bleu), exactly as the iOS button's adaptive pair is.
@Composable
fun PrimaryButton(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tint: Color = LocalGripPalette.current.graphite,
    enabled: Boolean = true,
    /// Looks disabled and still takes the tap, for an action that answers by showing what is
    /// missing.
    isWaiting: Boolean = false,
    /// In the icon's place, for one that changes. See `ChangingIcon`.
    mark: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val palette = LocalGripPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val greyFill = tint.copy(alpha = 0.35f)
    val greyInk = palette.graphiteInverse.copy(alpha = 0.6f)
    Button(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = CapsuleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (isWaiting) greyFill else tint,
            contentColor = if (isWaiting) greyInk else palette.graphiteInverse,
            disabledContainerColor = greyFill,
            disabledContentColor = greyInk,
        ),
        contentPadding = PaddingValues(horizontal = Metrics.buttonHorizontalPadding, vertical = Metrics.buttonVerticalPadding),
        modifier = modifier
            .fillMaxWidth()
            // A MINIMUM, not a hard height: a long title at a large text size must grow
            // the button rather than be clipped. Short titles still measure exactly
            // `Metrics.buttonHeight`.
            .heightIn(min = Metrics.buttonHeight)
            .pressFeedback(interactionSource),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (mark != null) mark() else if (icon != null) Icon(icon, contentDescription = null)
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/// The clear secondary action: a tonal capsule with a hairline edge, hugging its label.
@Composable
fun SecondaryButton(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    contentColor: Color = LocalGripPalette.current.inkPrimary,
    enabled: Boolean = true,
    /// In the icon's place, for one that changes. See `ChangingIcon`.
    mark: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val palette = LocalGripPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    Button(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = CapsuleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = palette.card,
            contentColor = contentColor,
            disabledContainerColor = palette.card,
            disabledContentColor = palette.inkTertiary,
        ),
        // Tonal surfaces replace glass here, so the card needs an edge to read as a
        // control rather than as a patch of background.
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        contentPadding = PaddingValues(horizontal = Metrics.buttonHorizontalPadding, vertical = Metrics.buttonVerticalPadding),
        modifier = modifier
            .defaultMinSize(minHeight = Metrics.fieldHeight)
            .heightIn(min = Metrics.fieldHeight)
            .pressFeedback(interactionSource),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (mark != null) mark() else if (icon != null) Icon(icon, contentDescription = null)
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        }
    }
}

/// The app's label voice: the quiet all-caps line that names a block.
///
/// TRANSLATION NOTE: iOS draws it in SF Pro SMALL CAPS. Android's default font carries no
/// small-caps feature, and faking one by mixing two sizes is worse than plain uppercase —
/// so the letterforms differ from iOS by design while the tracking (+0.8) and the tertiary
/// ink, which are what make it read as a label rather than as text, are identical.
@Composable
fun CapsLabel(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = LocalGripPalette.current.inkTertiary,
    textAlign: TextAlign? = null,
) {
    Text(
        text.uppercase(),
        modifier = modifier,
        textAlign = textAlign,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
        color = color,
    )
}
