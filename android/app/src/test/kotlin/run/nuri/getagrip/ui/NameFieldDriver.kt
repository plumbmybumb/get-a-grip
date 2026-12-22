// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.text.AnnotatedString
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/// "Other exercise…" and its name field, driven through the dialog's own window. A text field inside a
/// dialog of the platform's width keeps the test rule laying it out for ever, so no question may
/// be asked of the rule while one is open.
internal class NameFieldDriver(private val compose: ComposeTestRule, other: SemanticsNode) {
    private val dialog: android.app.Dialog

    init {
        val tap = assertNotNull(other.config[SemanticsActions.OnClick].action)
        compose.runOnUiThread { tap() }
        runUntil { ShadowDialog.getLatestDialog()?.isShowing == true }
        dialog = ShadowDialog.getLatestDialog()
        advance()
    }

    private val window: View get() = assertNotNull(dialog.window).decorView

    private fun nodes(): List<SemanticsNode> {
        fun below(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::below)
        fun roots(view: View): List<RootForTest> = (view as? RootForTest)?.let(::listOf)
            ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { roots(group.getChildAt(it)) } }.orEmpty()
        return roots(window).flatMap { below(it.semanticsOwner.rootSemanticsNode) }
    }

    private fun button(label: String) = nodes().single { node ->
        node.config.getOrNull(SemanticsActions.OnClick) != null &&
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
    }

    fun canTap(label: String): Boolean = compose.runOnUiThread { SemanticsProperties.Disabled !in button(label).config }

    fun text(): String = compose.runOnUiThread {
        nodes().firstNotNullOf { it.config.getOrNull(SemanticsProperties.EditableText) }.text
    }

    /// Replaces what is there.
    fun type(name: String) {
        compose.runOnUiThread {
            val set = nodes().firstNotNullOf { it.config.getOrNull(SemanticsActions.SetText) }
            assertTrue(assertNotNull(set.action)(AnnotatedString(name)))
        }
        advance()
    }

    /// The keyboard's own Done.
    fun pressDone() {
        compose.runOnUiThread {
            assertNotNull(nodes().firstNotNullOf { it.config.getOrNull(SemanticsActions.OnImeAction) }.action)()
        }
        advance()
    }

    fun tap(label: String) = compose.runOnUiThread { assertNotNull(button(label).config[SemanticsActions.OnClick].action)() }

    val isOpen: Boolean get() = dialog.isShowing

    /// Until it is gone, only the clock and the looper are run.
    fun waitUntilClosed() {
        runUntil { !dialog.isShowing }
        compose.waitForIdle()
    }

    fun image(): Bitmap = compose.runOnUiThread {
        Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888).also { window.draw(Canvas(it)) }
    }

    private fun advance() {
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(400)
    }

    private fun runUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!condition()) {
            assertTrue(System.nanoTime() < deadline)
            Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(50)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
