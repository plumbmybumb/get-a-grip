// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.components

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize

/// A list opened low on the page would land behind whatever stays at its foot, and the tap would
/// seem to do nothing: the page moves just far enough to show what opened. Only when it OPENS
/// here, never for a screen that comes back with it already open.
@Composable
internal fun Modifier.showsWhatOpened(expanded: Boolean): Modifier {
    val requester = remember { BringIntoViewRequester() }
    val seen = remember { object { var expanded = expanded; var size = IntSize.Zero } }
    // The tab bar floats over the page's last points.
    val foot = with(LocalDensity.current) { LocalFloatingTabBarInset.current.toPx() }
    LaunchedEffect(expanded) {
        val opened = expanded && !seen.expanded
        seen.expanded = expanded
        if (!opened) return@LaunchedEffect
        withFrameNanos { }
        requester.bringIntoView(Rect(0f, 0f, seen.size.width.toFloat(), seen.size.height + foot))
    }
    return bringIntoViewRequester(requester).onSizeChanged { seen.size = it }
}
