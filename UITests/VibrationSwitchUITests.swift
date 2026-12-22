// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest

/// The Vibration switch in the Sound card. The Simulator has no motor, so it is hidden there
/// unless a launch argument shows it.
@MainActor
final class VibrationSwitchUITests: XCTestCase {
    private let page = ["-seedRoutine", "-mockDevice", "-tab", "3"]

    func testTheSwitchIsOnAndItsChoicePersists() {
        // Handed back on, so nothing is left behind on this simulator.
        addTeardownBlock { @MainActor in
            let app = self.launchApp(arguments: self.page + ["-previewVibration"])
            let vibration = self.vibration(in: app)
            if vibration.value as? String == "0" { self.flip(vibration) }
            XCTAssertEqual(vibration.value as? String, "1")
            app.terminate()
        }
        let app = launchApp(arguments: page + ["-previewVibration"])
        let shown = vibration(in: app)
        XCTAssertEqual(shown.value as? String, "1")
        attachScreenshot(app, name: "Vibration switch on")
        flip(shown)
        XCTAssertEqual(shown.value as? String, "0")
        XCTAssertEqual(app.switches["settings.cueSound"].value as? String, "1")
        app.terminate()
        app.launch()
        XCTAssertEqual(vibration(in: app).value as? String, "0")
        attachScreenshot(app, name: "Vibration switch off")
    }

    func testTheSwitchIsHiddenWithNoMotor() {
        let app = launchApp(arguments: page)
        reveal(app.switches["settings.cueSound"], in: app)
        XCTAssertFalse(app.switches["settings.vibration"].exists)
    }

    private func vibration(in app: XCUIApplication) -> XCUIElement {
        let shown = app.switches["settings.vibration"]
        reveal(shown, in: app)
        return shown
    }

    /// The knob: a tap on the middle of a labelled switch's row lands beside it.
    private func flip(_ element: XCUIElement) {
        element.switches.firstMatch.tap()
    }
}
