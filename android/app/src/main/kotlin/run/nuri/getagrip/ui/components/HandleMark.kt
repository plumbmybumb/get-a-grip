// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.components

import android.graphics.Paint
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.theme.LocalGripPalette

/// **An exercise somebody named has no fingers to draw**, so its mark is a pull handle: a rounded
/// bar with a cord from each end, meeting at the top centre. Its box is the hand's own, as wide
/// as the four fingers and as tall as the longest, so it takes the hand's place without moving
/// anything beside it. One colour, and no left or right.
@Composable
internal fun HandleMark(finger: Dp, gap: Dp, height: Dp, tint: Color, modifier: Modifier = Modifier) {
    Spacer(modifier.size(finger * 4 + gap * 3, height).drawWithCache {
        val handle = PullHandle.path(size.toRect())
        onDrawBehind { drawPath(handle, tint) }
    })
}

/// The handle's shape in any box, for every surface that draws it.
///
/// **Kept in step with `HandGeometry` on iOS**: the shares are heavy enough to stay a bar on a
/// cord at the size of a chip.
internal object PullHandle {
    const val BAR_WIDTH = 0.84f
    const val BAR_HEIGHT = 0.42f
    const val CORD_WIDTH = 0.13f

    /// The bar, centred along the box's lower edge. Its ends are half circles.
    fun bar(box: Rect): Rect {
        val half = box.width * BAR_WIDTH / 2
        return Rect(box.center.x - half, box.bottom - box.height * BAR_HEIGHT, box.center.x + half, box.bottom)
    }

    /// The cords' centre line, from the middle of one rounded end over the top centre to the
    /// other. Half a cord below the box's upper edge, so the drawn cord just reaches it.
    fun cords(box: Rect): List<Offset> {
        val bar = bar(box)
        return listOf(
            Offset(bar.left + bar.height / 2, bar.center.y),
            Offset(box.center.x, box.top + box.height * CORD_WIDTH / 2),
            Offset(bar.right - bar.height / 2, bar.center.y),
        )
    }

    /// One outline rather than a bar over a stroke, so a dimmed handle is dimmed evenly.
    fun path(box: Rect): Path = Path.combine(PathOperation.Union, strokedCords(box), barPath(box))

    /// The cords down to the bar and no further, for the drawing whose bar fills up under them.
    fun cordsPath(box: Rect): Path = Path.combine(PathOperation.Difference, strokedCords(box), barPath(box))

    private fun barPath(box: Rect): Path = Path().apply {
        val bar = bar(box)
        addRoundRect(RoundRect(bar, CornerRadius(bar.height / 2)))
    }

    private fun strokedCords(box: Rect): Path {
        val (left, top, right) = cords(box)
        val line = Path().apply {
            moveTo(left.x, left.y)
            lineTo(top.x, top.y)
            lineTo(right.x, right.y)
        }
        val pen = Paint().apply {
            style = Paint.Style.STROKE
            strokeWidth = box.height * CORD_WIDTH
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        return android.graphics.Path().also { pen.getFillPath(line.asAndroidPath(), it) }.asComposePath()
    }
}

@Preview(name = "HandleMark", showBackground = true)
@Composable
private fun HandleMarkPreview() {
    GetAGripTheme {
        Row(
            Modifier.padding(20.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            for (finger in listOf(6.dp, 12.dp, 22.dp)) {
                HandleMark(finger, finger * 0.42f, finger * 1.75f, LocalGripPalette.current.graphite)
            }
        }
    }
}
