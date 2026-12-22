// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import run.nuri.getagrip.ui.theme.Motion
import run.nuri.getagrip.ui.theme.rememberReduceMotion

/// Plays when `tick` counts up while this is on screen. What arrives with its tick already
/// there (a card swiped back to, a tab returned to) stays still.
@Composable
private fun OnTick(tick: Int, play: suspend () -> Unit) {
    val seen = remember { intArrayOf(tick) }
    LaunchedEffect(tick) {
        if (tick == seen[0]) return@LaunchedEffect
        seen[0] = tick
        play()
    }
}

/// **A refused tap points at what is missing**: the control that would settle it comes into
/// view and shakes once, with a tap in the hand. Under Reduce Motion the shake is left out.
@Composable
internal fun Modifier.nudged(tick: Int): Modifier {
    val haptics = LocalHapticFeedback.current
    val reduceMotion = rememberReduceMotion()
    val view = remember { BringIntoViewRequester() }
    /// In dp from its place.
    val shake = remember { Animatable(0f) }
    OnTick(tick) {
        haptics.performHapticFeedback(HapticFeedbackType.Reject)
        view.bringIntoView()
        if (!reduceMotion) shake.animateTo(0f, Motion.nudge())
    }
    return bringIntoViewRequester(view).graphicsLayer { translationX = shake.value * density }
}

/// Something finished: one small pop. Nothing under Reduce Motion.
@Composable
internal fun Modifier.popped(tick: Int): Modifier {
    val reduceMotion = rememberReduceMotion()
    val scale = remember { Animatable(1f) }
    OnTick(tick) { if (!reduceMotion) scale.animateTo(1f, Motion.pop()) }
    return graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}

/// A button's icon that says what the tap did (Copy to its check): the new one grows in where
/// the old one fades. Work in between spins in the same place, so the title never moves.
@Composable
internal fun ChangingIcon(icon: ImageVector, isBusy: Boolean = false, size: Dp = 24.dp) {
    val reduceMotion = rememberReduceMotion()
    AnimatedContent(
        targetState = icon.takeUnless { isBusy },
        transitionSpec = {
            if (reduceMotion) EnterTransition.None togetherWith ExitTransition.None using null
            else (fadeIn(Motion.state(false)) + scaleIn(Motion.state(false), initialScale = 0.6f)) togetherWith
                (fadeOut(Motion.state(false)) + scaleOut(Motion.state(false), targetScale = 0.6f)) using null
        },
        label = "icon",
    ) { shown ->
        if (shown != null) Icon(shown, contentDescription = null, modifier = Modifier.size(size))
        else CircularProgressIndicator(Modifier.size(size).padding(2.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
    }
}
