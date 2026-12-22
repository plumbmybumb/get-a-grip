// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.unit.toSize
import java.io.File
import kotlin.test.assertEquals

/// The screen with every window over it, each where the phone puts it, as
/// `build/review/<name>.png`.
internal fun ComposeTestRule.picture(activity: Activity, name: String, dialog: View? = null) {
    val decor = activity.window.decorView
    val picture = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(picture)
    // A dialog with a field in it never comes to rest here, so it is not waited for.
    val windows = if (dialog != null) listOf(dialog) else {
        waitForIdle()
        onAllNodes(isRoot()).fetchSemanticsNodes()
            .map { (it.root as ViewRootForTest).view.rootView }.filter { it !== decor }
    }
    runOnUiThread {
        decor.draw(canvas)
        windows.forEach { window ->
            val at = IntArray(2).also(window::getLocationOnScreen)
            canvas.save()
            canvas.translate(at[0].toFloat(), at[1].toFloat())
            window.draw(canvas)
            canvas.restore()
        }
    }
    val file = File("../../build/review/$name.png").canonicalFile
    file.parentFile!!.mkdirs()
    file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
}

/// All of it on the screen, with nothing to scroll first.
internal fun SemanticsNodeInteraction.assertIsWhole(): SemanticsNodeInteraction {
    val node = fetchSemanticsNode()
    assertEquals(node.size.toSize(), node.boundsInRoot.size, node.config.toString())
    return this
}
