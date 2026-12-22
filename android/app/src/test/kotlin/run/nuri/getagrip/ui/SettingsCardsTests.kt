// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import run.nuri.getagrip.GetAGripApplication
import run.nuri.getagrip.MainActivity

/** The Sound card with both its switches, and what About says about where training is kept,
 * on the real Settings tab. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-notnight-xhdpi", application = GetAGripApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsCardsTests {
    @get:Rule val compose = createEmptyComposeRule()
    private val application: GetAGripApplication = ApplicationProvider.getApplicationContext()
    private lateinit var controller: ActivityController<MainActivity>

    @After fun close() {
        if (::controller.isInitialized) compose.runOnUiThread { controller.pause().stop().destroy() }
        application.gaugeScope.cancel()
        application.storeScope.cancel()
        application.database.close()
    }

    private fun theCardsRead(name: String, settings: String, storage: String, copy: String) {
        compose.runOnUiThread {
            val intent = Intent(application, MainActivity::class.java).putExtra("mockDevice", true)
            controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup().visible()
        }
        compose.waitForIdle()
        compose.onNode(hasText(settings) and hasClickAction()).performClick()
        compose.waitForIdle()
        reach(hasTestTag("settings.vibration")).assertIsOn().assertIsDisplayed()
        compose.picture(controller.get(), "settings-cards/$name-sound")
        reach(hasText(storage)).assertIsDisplayed()
        compose.picture(controller.get(), "settings-cards/$name-about")
        reach(hasText(copy)).assertIsWhole()
        compose.picture(controller.get(), "settings-cards/$name-copy")
    }

    /// In the middle of the page, clear of the tab bar that floats over its foot.
    private fun reach(row: SemanticsMatcher): SemanticsNodeInteraction {
        val bounds = compose.onNode(row).performScrollTo().fetchSemanticsNode().boundsInRoot
        compose.onNode(hasScrollAction() and hasAnyDescendant(row)).performSemanticsAction(SemanticsActions.ScrollBy) {
            it(0f, bounds.center.y - controller.get().window.decorView.height / 2f)
        }
        compose.waitForIdle()
        return compose.onNode(row)
    }

    @Test fun inLight() = theCardsRead("light", "Settings",
        "Stored on this device only. Nothing syncs between devices.", "Copy the diagnostics to the clipboard")

    @Test @Config(qualifiers = "fr-w360dp-h740dp-night-xhdpi")
    fun inFrenchInTheDarkAtTheLargestText() {
        RuntimeEnvironment.setFontScale(2f)
        theCardsRead("dark-fr-large", "Réglages",
            "Enregistré sur cet appareil seulement. Rien ne se synchronise entre appareils.",
            "Copier les diagnostics dans le presse-papiers")
    }
}
