// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import kotlinx.coroutines.*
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
import run.nuri.getagrip.data.GetAGripDatabase
import run.nuri.getagrip.engine.*
import run.nuri.getagrip.store.*
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.share.RoutineImportSheet
import run.nuri.getagrip.ui.theme.GetAGripTheme
import run.nuri.getagrip.ui.theme.LocalGripPalette

/// The narrowest phones, in the longer language, at the largest text: what a screen is for has to
/// be on it, and every word of it whole.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SmallScreenTests {
    @get:Rule val compose = createEmptyComposeRule()

    private enum class Phone(val size: String) { Small("w360dp-h640dp"), Usual("w411dp-h891dp"), Tablet("w800dp-h1280dp") }
    private data class Look(val phone: Phone, val french: Boolean = false, val dark: Boolean = false, val text: Float = 1f) {
        override fun toString() = "${phone.name.lowercase()}-${if (french) "fr" else "en"}-${if (dark) "dark" else "light"}-${text.toInt()}x"
    }
    private val looks = listOf(Look(Phone.Small), Look(Phone.Small, french = true, text = 2f),
        Look(Phone.Small, text = 2f, dark = true), Look(Phone.Usual, french = true, dark = true),
        Look(Phone.Usual, french = true, text = 2f), Look(Phone.Tablet), Look(Phone.Tablet, french = true, text = 2f))

    private val db = GetAGripDatabase.inMemory(RuntimeEnvironment.getApplication())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val settings = SettingsStore(RuntimeEnvironment.getApplication(), settingsScope)
    private val gateway = RoomStoreGateway(db)
    private val clock = DayClock()
    private val store = TemplateStore(gateway, clock, settings, RecordingAlarmScheduler(), scope)
    private var controller: ActivityController<ComponentActivity>? = null

    @After fun close() {
        leave()
        L10n.lookup = null
        scope.cancel(); settingsScope.cancel(); db.close()
    }

    private fun leave() {
        controller?.let { compose.runOnUiThread { it.pause().stop().destroy() } }
        controller = null
    }

    private fun show(look: Look, content: @Composable () -> Unit): Activity {
        leave()
        RuntimeEnvironment.setQualifiers(
            "${if (look.french) "fr" else "en"}-${look.phone.size}-${if (look.dark) "night" else "notnight"}-xhdpi")
        RuntimeEnvironment.setFontScale(look.text)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).also { controller = it }
        compose.runOnUiThread {
            activity.setup().visible()
            L10n.lookup = { activity.get().tr(it) }
            activity.get().setContent {
                CompositionLocalProvider(LocalTemplateStore provides store, LocalSettingsStore provides settings,
                    LocalDayClock provides clock) {
                    GetAGripTheme(darkTheme = look.dark) {
                        Box(Modifier.fillMaxSize().background(LocalGripPalette.current.field)) { content() }
                    }
                }
            }
        }
        compose.waitForIdle()
        return activity.get()
    }

    private val shared get() = RoutineDraft.starter.let { it.copy(plan = it.plan.copy(name = "Echauffement du matin")) }

    @Test fun theImportSheetOpensWithItsAnswerOnScreen() {
        for (look in looks) {
            val activity = show(look) { RoutineImportSheet(shared, onEdit = {}) {} }
            compose.picture(activity, "small/1-import-$look")
            for (answer in if (look.french) listOf("Ajouter à mes routines", "Modifier avant d'ajouter", "Pas maintenant")
                else listOf("Add to my routines", "Edit before adding", "Not now")) {
                compose.onNode(hasText(answer) and hasClickAction()).assertIsWhole()
            }
        }
    }
}
