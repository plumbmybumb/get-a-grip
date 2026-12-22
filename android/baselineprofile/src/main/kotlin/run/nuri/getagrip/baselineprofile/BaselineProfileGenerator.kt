// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/// **The journeys the shipped profile is recorded from** — the ones that are slowest on a
/// cold process: launching onto Today, switching tabs, the builder's three pages with a set
/// and its target editor open, the max chooser and live measure screen, and the critical
/// force test's setup.
///
/// **Screens are found by their ENGLISH text** ("Today", "Build my routine"), so run
/// the generator on a device or emulator whose language is English — on any other locale
/// the steps find nothing, are skipped, and the profile silently shrinks to the launch.
///
/// **Record twice and keep the lines of both:** on a fresh install, the only place the builder's
/// door is on screen, and with routines and sessions in the app, which is what Today and History
/// draw for everybody who trains.
///
/// Every step is written to survive the app's first-launch state (no routine yet) and every
/// later one (a routine saved by nobody), because the rule
/// runs the journey repeatedly against the same install until the profile is stable. A step
/// whose control is not on screen is skipped, never failed: a missing tap costs the profile
/// a few methods, a failure costs it everything.
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule val rule = BaselineProfileRule()

    /// **Launch onto Today, and nothing else** — the one journey also written as the STARTUP
    /// profile, which lays the dex out so the classes the first frame needs are read
    /// together. Only launch belongs there: a startup profile that also carried the tabs and
    /// the builder would spread the first frame's classes across everything else, which is
    /// the layout it exists to prevent.
    @Test fun startup() = rule.collect(
        packageName = PACKAGE,
        includeInStartupProfile = true,
    ) {
        launchOntoToday()
    }

    /// **The tabs and the builder**, after a launch — the baseline profile only.
    @Test fun tabsAndBuilder() = rule.collect(packageName = PACKAGE) {
        launchOntoToday()

        // The builder, from Today's own door — the first-run card or the deck's ghost card.
        if (openBuilder()) {
            // All three pages (2026-10-01): the Sets page with a set added and opened, its
            // target editor, and Schedule. Each page scrolled end to end and back.
            flingPage()
            if (next()) {
                find(By.text("Add a set"))?.click()
                device.waitForIdle()
                find(By.text("Target load"))?.click()
                device.waitForIdle()
                flingPage()
                next()
                flingPage()
            }
            find(By.text("Cancel"))?.click()
            // Untouched, Cancel closes outright; answer the dialog if anything changed.
            device.wait(Until.findObject(By.text("Discard")), 1_000)?.click()
            device.waitForIdle()
        }

        for (tab in listOf("History", "Benchmarks", "Settings")) {
            tabBar(tab)?.click()
            device.waitForIdle()
            if (tab == "Benchmarks") {
                openCriticalForceSetup()
                openMaxChooserAndMeasure()
            }
        }
        // Settings' one push, and back.
        find(By.textContains("Tap to choose yours"))?.let {
            it.click()
            device.waitForIdle()
            device.pressBack()
            device.waitForIdle()
        }
        tabBar("Today")?.click()
        device.waitForIdle()
    }

    /// From a KILLED process every time: a journey that ends inside a screen (a measure
    /// visit, a sheet) would otherwise resume there on the next iteration, never reach Today's
    /// doors, and the builder would drop out of the profile — which it silently did.
    private fun MacrobenchmarkScope.launchOntoToday() {
        pressHome()
        killProcess()
        startActivityAndWait()
        device.wait(Until.hasObject(By.text("Today")), TIMEOUT)
    }

    private fun MacrobenchmarkScope.find(selector: BySelector) =
        device.wait(Until.findObject(selector), TIMEOUT)

    /// The LAST match: the bar is drawn after the page, and "Today" is also the page's title.
    private fun MacrobenchmarkScope.tabBar(label: String) =
        find(By.text(label))?.let { device.findObjects(By.text(label)).lastOrNull() }

    /// The critical force test's setup, from Benchmarks' one door, and straight back out:
    /// its first frame is a cold screen nothing else in the journeys reaches. Setup only —
    /// the test itself needs a gauge.
    private fun MacrobenchmarkScope.openCriticalForceSetup() {
        find(By.desc("Add a benchmark"))?.click() ?: return
        val item = find(By.text("Test critical force"))
        if (item == null) {
            device.pressBack()
            return
        }
        item.click()
        if (device.wait(Until.hasObject(By.text("Critical force")), TIMEOUT)) {
            device.pressBack()
            device.waitForIdle()
        }
    }

    private fun MacrobenchmarkScope.flingPage() {
        device.findObject(By.scrollable(true))?.let { page ->
            page.fling(Direction.DOWN)
            page.fling(Direction.UP)
        }
    }

    /// The builder's Next, when the page has one. False on the last page or a missing button.
    private fun MacrobenchmarkScope.next(): Boolean {
        val button = device.findObject(By.text("Next")) ?: return false
        button.click()
        device.waitForIdle()
        return true
    }

    /// Benchmarks' "+" → Measure a max → the chooser (10 s, so the timed hero composes) →
    /// the live measure screen, and back out. No gauge is needed for the screen to compose.
    private fun MacrobenchmarkScope.openMaxChooserAndMeasure() {
        find(By.desc("Add a benchmark"))?.click() ?: return
        val item = find(By.text("Measure a max"))
        if (item == null) {
            device.pressBack()
            return
        }
        item.click()
        val measure = find(By.text("Measure on the gauge"))
        if (measure == null) {
            device.pressBack()
            return
        }
        measure.click()
        find(By.text("10 s"))?.click()
        val start = find(By.text("One hand at a time"))
        if (start == null) {
            device.pressBack()
            device.pressBack()
            return
        }
        start.click()
        device.wait(Until.hasObject(By.text("Measure a max")), TIMEOUT)
        device.waitForIdle()
        device.pressBack()
        device.waitForIdle()
        // Back out of the new-max form if it is still up.
        if (device.hasObject(By.text("Measure on the gauge"))) {
            device.pressBack()
            device.waitForIdle()
        }
    }

    /// True when the builder's document is on screen.
    private fun MacrobenchmarkScope.openBuilder(): Boolean {
        val door = find(By.text("Build my routine")) ?: find(By.text("New routine")) ?: return false
        door.click()
        return device.wait(Until.hasObject(By.desc("Routine name")), TIMEOUT)
    }

    private companion object {
        const val PACKAGE = "run.nuri.getagrip"
        const val TIMEOUT = 5_000L
    }
}
