// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.
package run.nuri.getagrip.ui.builder

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import kotlinx.coroutines.withTimeoutOrNull
import run.nuri.getagrip.ui.theme.Motion

/** Scroll destinations measured only when needed, independent of viewport movement. */
internal class BuilderScrollAnchors {
    private var content: LayoutCoordinates? = null
    private val targets = mutableMapOf<Any, LayoutCoordinates>()

    fun contentPlaced(coordinates: LayoutCoordinates) {
        content = coordinates
    }

    fun placed(key: Any, coordinates: LayoutCoordinates) {
        targets[key] = coordinates
    }

    fun offset(key: Any): Int? {
        val document = content?.takeIf { it.isAttached } ?: return null
        val target = targets[key]?.takeIf { it.isAttached } ?: return null
        return document.localPositionOf(target, Offset.Zero).y.toInt().coerceAtLeast(0)
    }
}

/// Moves `y` to the top of the page, or as near as the page reaches. What opened there is still
/// growing when this starts; the scroll grows with it, and a finger on the page ends it.
internal suspend fun ScrollState.reveal(y: Int, reduceMotion: Boolean) {
    if (!reduceMotion) {
        animateScrollTo(y, Motion.state(false))
        return
    }
    withTimeoutOrNull(REVEAL_MILLIS) { snapshotFlow { maxValue }.collect { scrollTo(y) } }
}

/// The Rhythm page's target row.
internal const val ROUTINE_TARGET = "routine.target"

/// Longer than anything on the page takes to open with Reduce Motion on.
private const val REVEAL_MILLIS = 400L
