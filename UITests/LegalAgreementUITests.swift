// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.
import XCTest

/// Run on a fresh simulator: no production data or acceptance records are reset.
@MainActor
final class LegalAgreementUITests: XCTestCase {
    func testMaxesCreationLivesInMaxesTab() {
        let app = launchApp(arguments: ["-seedRoutine", "-mockDevice", "-tab", "2"])
        XCTAssertFalse(app.buttons["Manage maxes"].exists)
        let add = app.buttons["maxes.add"]
        for _ in 0..<12 where !add.isHittable { app.swipeUp() }
        XCTAssertTrue(add.isHittable)
        add.tap()
        // + is a menu now: a max or a critical force test.
        let measureMax = app.buttons["maxes.add.max"]
        XCTAssertTrue(measureMax.waitForExistence(timeout: 3))
        measureMax.tap()
        XCTAssertTrue(app.navigationBars["New max"].waitForExistence(timeout: 3))
        app.buttons["Cancel"].tap()
        // Scrolling to Add collapses the native tab bar; expand it before switching.
        let settings = app.tabBars.buttons["Settings"]
        if !settings.exists { app.tabBars.buttons["Benchmarks"].tap() }
        XCTAssertTrue(settings.waitForExistence(timeout: 3))
        settings.tap()
        XCTAssertFalse(app.buttons["Maxes. What you can pull on each grip."].exists)
        app.terminate()
    }

    func testCompactSessionLogKeepsBothRatingsAndSaveVisible() {
        let app = XCUIApplication()
        app.launchArguments = ["-mockDevice", "-previewSummary", "-previewLog"]
        app.launch()
        let save = app.buttons["Save"]
        XCTAssertTrue(save.waitForExistence(timeout: 10))
        let volume = app.buttons.matching(NSPredicate(format: "label CONTAINS[c] %@", "Volume")).firstMatch
        // Without a kind, Save answers by pointing at the choice: nothing is saved or closed.
        attachScreenshot(app, name: "Save waits for a kind")
        save.tap()
        XCTAssertTrue(volume.waitForExistence(timeout: 2))
        XCTAssertTrue(volume.isHittable)
        volume.tap()
        for identifier in ["effort.overall", "effort.fingers"] {
            let control = app.scrollViews["sessionLog.form"].descendants(matching: .any)[identifier].firstMatch
            XCTAssertTrue(control.isHittable)
            control.coordinate(withNormalizedOffset: CGVector(dx: 0.7, dy: 0.5)).tap()
            XCTAssertNotEqual(control.value as? String, "Not rated")
        }
        XCTAssertTrue(save.isHittable)
        attachScreenshot(app, name: "Compact log with both ratings")
        app.buttons["About session types"].tap()
        XCTAssertTrue(save.isHittable)
        app.buttons["About session types"].tap()
        app.buttons["Cancel"].tap()
        XCTAssertFalse(save.exists)
        app.terminate()
    }

    func testSummaryEffortTapDragClearKeepsFinishVisible() {
        let app = XCUIApplication()
        app.launchArguments = ["-mockDevice", "-previewSummary"]
        app.launch()
        let effort = app.descendants(matching: .any)["effort.overall"].firstMatch
        XCTAssertTrue(effort.waitForExistence(timeout: 10))
        XCTAssertEqual(effort.value as? String, "Not rated")
        effort.coordinate(withNormalizedOffset: CGVector(dx: 0.04, dy: 0.5)).tap()
        XCTAssertEqual(effort.value as? String, "Easy")
        effort.coordinate(withNormalizedOffset: CGVector(dx: 0.04, dy: 0.5))
            .press(forDuration: 0.05, thenDragTo: effort.coordinate(withNormalizedOffset: CGVector(dx: 0.96, dy: 0.5)))
        XCTAssertEqual(effort.value as? String, "All I had")
        // A pan that returns within its selected slot must not toggle the answer off.
        effort.coordinate(withNormalizedOffset: CGVector(dx: 0.85, dy: 0.5))
            .press(forDuration: 0.05, thenDragTo: effort.coordinate(withNormalizedOffset: CGVector(dx: 0.96, dy: 0.5)))
        XCTAssertEqual(effort.value as? String, "All I had")
        effort.coordinate(withNormalizedOffset: CGVector(dx: 0.96, dy: 0.5)).tap()
        XCTAssertEqual(effort.value as? String, "Not rated")
        XCTAssertTrue(app.buttons["Save and finish"].isHittable)
        XCTAssertTrue(app.buttons["Discard this session"].isHittable)
        effort.coordinate(withNormalizedOffset: CGVector(dx: 0.7, dy: 0.5)).tap()
        XCTAssertEqual(effort.value as? String, "Hard")
        attachScreenshot(app, name: "Summary with effort ladder")
        app.terminate()
    }

    func testEffortLadderWithLargeTextKeepsVerticalScrollingIndependent() {
        let app = XCUIApplication()
        app.launchArguments = ["-mockDevice", "-previewSummary", "-previewLog",
                               "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityM"]
        app.launch()
        let form = app.scrollViews["sessionLog.form"]
        let effort = form.descendants(matching: .any)["effort.overall"].firstMatch
        XCTAssertTrue(effort.waitForExistence(timeout: 10))
        for _ in 0..<6 where !effort.isHittable {
            form.coordinate(withNormalizedOffset: CGVector(dx: 0.97, dy: 0.75))
                .press(forDuration: 0.05, thenDragTo: form.coordinate(withNormalizedOffset: CGVector(dx: 0.97, dy: 0.55)))
        }
        XCTAssertTrue(effort.isHittable)
        effort.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.5)).tap()
        XCTAssertEqual(effort.value as? String, "Comfortable")
        let origin = effort.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        origin.press(forDuration: 0.05, thenDragTo: origin.withOffset(CGVector(dx: 0, dy: -90)))
        XCTAssertEqual(effort.value as? String, "Comfortable")
        XCTAssertTrue(app.buttons["Save"].isHittable)
        attachScreenshot(app, name: "Large text effort ladder")
        app.terminate()
    }

    func testRoutineStartsDirectlyWithoutAgreementOnFirstLaunchAndRelaunch() {
        let app = XCUIApplication()
        app.launchArguments = ["-seedRoutine", "-mockDevice"]
        for _ in 0..<2 {
            app.launch()
            let start = app.buttons["routine.start"].firstMatch
            XCTAssertTrue(start.waitForExistence(timeout: 10))
            start.tap()
            XCTAssertTrue(app.buttons["End session"].waitForExistence(timeout: 10))
            XCTAssertFalse(app.switches["legal.agree"].exists)
            XCTAssertFalse(app.buttons["legal.continue"].exists)
            app.terminate()
        }
    }

    func testCustomTargetAcceptsExactPercentages() {
        let app = XCUIApplication()
        app.launchArguments = ["-seedRoutine", "-mockDevice"]
        app.launch()
        let overview = app.buttons["routine.overview.open"].firstMatch
        XCTAssertTrue(overview.waitForExistence(timeout: 5))
        overview.tap()
        let edit = app.buttons["routine.overview.edit"]
        XCTAssertTrue(edit.waitForExistence(timeout: 5))
        edit.tap()
        // The builder opens on Rhythm; a SET's own target lives on the Sets page.
        let setsPage = app.buttons["Sets"].firstMatch
        XCTAssertTrue(setsPage.waitForExistence(timeout: 5))
        setsPage.tap()
        let target = app.buttons["Target load"].firstMatch
        for _ in 0..<7 where !target.isHittable {
            let row = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "20 mm edge, 4 fingers, half crimp.")).firstMatch
            if row.exists && row.isHittable && !target.exists { row.tap() }
            else { app.swipeUp() }
        }
        XCTAssertTrue(target.isHittable)
        target.tap()
        let custom = app.buttons["Custom"]
        for _ in 0..<3 where !custom.isHittable { app.swipeUp() }
        custom.tap()
        let percent = app.buttons["% of max"]
        if percent.exists { percent.tap() }
        func enter(_ label: String, _ value: String) {
            let number = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", label + ", ")).firstMatch
            for _ in 0..<4 where !number.isHittable { app.swipeUp() }
            XCTAssertTrue(number.isHittable)
            number.tap()
            let field = app.textFields.matching(NSPredicate(format: "hasKeyboardFocus == YES")).firstMatch
            // Only the active number field is empty; the routine name remains populated.
            let input = field.exists ? field : app.textFields.matching(NSPredicate(format: "value == ''")).firstMatch
            input.typeText(value)
            app.buttons["Done"].firstMatch.tap()
        }
        enter("Lower bound", "17")
        enter("Upper bound", "19")
        XCTAssertTrue(app.buttons["Lower bound, 17 %. Double tap to type a value."].exists)
        XCTAssertTrue(app.buttons["Upper bound, 19 %. Double tap to type a value."].exists)
        attachScreenshot(app, name: "Exact target percentages")
        app.terminate()
    }

    /// The max visit at a large accessibility size: no legal gate in front of it, and
    /// every control it needs reachable. Rewritten for the live-max visit (Measure asks
    /// the question, the visit reads on open and has no Start).
    func testMaxMeasurementControlsRemainReachableWithLargeText() {
        let app = XCUIApplication()
        app.launchArguments = ["-seedRoutine", "-mockDevice",
                               "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityM"]
        app.launch()
        app.tabBars.buttons["Benchmarks"].tap()
        // Cards open shut (2026-09-30): Measure lives inside.
        let card = app.buttons["maxes.card.20|IMRL|halfCrimp"]
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        reveal(card, in: app)
        card.tap()
        let measureGrip = app.buttons["maxes.measure.20|IMRL|halfCrimp"]
        XCTAssertTrue(measureGrip.waitForExistence(timeout: 5))
        reveal(measureGrip, in: app)
        Thread.sleep(forTimeInterval: 0.6)   // a tap on a coasting page is swallowed
        measureGrip.tap()
        // The one question before a visit. Matched by title: a dialog action does not
        // reliably carry its identifier.
        let oneHand = app.buttons.matching(NSPredicate(format: "label IN %@",
                                                       ["Max, one hand at a time", "One hand at a time"])).firstMatch
        XCTAssertTrue(oneHand.waitForExistence(timeout: 5))
        oneHand.tap()
        XCTAssertFalse(app.switches["legal.agree"].exists)
        XCTAssertFalse(app.buttons["legal.continue"].exists)
        XCTAssertTrue(app.navigationBars["Measure a max"].waitForExistence(timeout: 5))
        let connect = app.buttons["max.measure.connect"]
        if connect.waitForExistence(timeout: 2) {
            reveal(connect, in: app, bidirectional: true)
            connect.tap()
        }
        for id in ["max.measure.left", "max.measure.right", "max.measure.tare", "max.measure.save"] {
            let control = app.buttons[id]
            XCTAssertTrue(control.waitForExistence(timeout: 5), id)
            reveal(control, in: app, bidirectional: true)
            XCTAssertTrue(control.isHittable, id)
        }
        attachScreenshot(app, name: "Max controls with large text")
        app.terminate()
    }

}
