// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest

/// The builder offers a target's choices only where they mean something: the routine's own
/// where there is one, critical force where one is on file, the clock where there is a range.
@MainActor
final class BuilderTargetUITests: XCTestCase {
    /// Two sets under a routine target. The seeded history has a critical force for the first
    /// set's grip and none for the second's.
    private func launchSets(expanding set: Int) -> XCUIApplication {
        launchApp(arguments: ["-mockDevice", "-seedTwoRoutines", "-seedHistory", "-previewBuilderNew",
                              "-builderSeedSets", "2", "-builderPage", "2",
                              "-builderExpandSet", "\(set)", "-builderOpenTarget"])
    }

    private func target(in app: XCUIApplication) -> XCUIElement { app.buttons["Target load"].firstMatch }

    func testASetWithoutACriticalForceFollowsTheRoutineAndChoosesAUnitUnderCustom() {
        let app = launchSets(expanding: 2)
        defer { app.terminate() }
        XCTAssertTrue(target(in: app).waitForExistence(timeout: 8))
        XCTAssertEqual(target(in: app).value as? String, "Routine")
        XCTAssertTrue(app.buttons["Routine"].firstMatch.isSelected)
        XCTAssertFalse(app.buttons["None"].exists, "The set does not run without a target")

        let preset = app.buttons["40–60 %"].firstMatch
        reveal(preset, in: app)
        preset.tap()
        waitFor(preset, NSPredicate(format: "isSelected == true"), timeout: 3)
        XCTAssertFalse(app.buttons["% of max"].exists, "Nothing to choose beside a preset")

        app.buttons["Custom"].firstMatch.tap()
        XCTAssertTrue(app.buttons["Kilograms"].firstMatch.waitForExistence(timeout: 3))
        XCTAssertTrue(app.buttons["% of max"].exists)
        XCTAssertFalse(app.buttons["% of critical force"].exists)

        app.buttons["Routine"].firstMatch.tap()
        waitFor(target(in: app), NSPredicate(format: "value == %@", "Routine"), timeout: 3)
    }

    func testASetWithACriticalForceOffersItBesideAPreset() {
        let app = launchSets(expanding: 1)
        defer { app.terminate() }
        let preset = app.buttons["40–60 %"].firstMatch
        reveal(preset, in: app)
        XCTAssertFalse(app.buttons["% of critical force"].exists, "The set has no target of its own yet")
        preset.tap()
        let force = app.buttons["% of critical force"].firstMatch
        XCTAssertTrue(force.waitForExistence(timeout: 3))
        reveal(force, in: app)
        force.tap()
        waitFor(force, NSPredicate(format: "isSelected == true"), timeout: 3)
    }

    /// The page dots stand above the page, and the clock is asked about once there is a range.
    func testTheClockIsAskedAboutOnlyWithATarget() {
        let app = launchApp(arguments: ["-mockDevice", "-seedTwoRoutines", "-seedHistory", "-previewBuilderNew",
                                        "-builderSeedSets", "1", "-builderPage", "1"])
        defer { app.terminate() }
        XCTAssertTrue(target(in: app).waitForExistence(timeout: 8))
        let dots = app.descendants(matching: .any)["Rhythm, page 1 of 3"].firstMatch
        XCTAssertLessThan(dots.frame.maxY, app.textFields.firstMatch.frame.minY)
        // Opening it brings every choice above the Next button.
        target(in: app).tap()
        let custom = app.buttons["Custom"].firstMatch
        XCTAssertTrue(custom.waitForExistence(timeout: 3))
        waitFor(custom, NSPredicate { chip, _ in
            (chip as? XCUIElement).map { $0.frame.maxY < app.buttons["Next"].firstMatch.frame.minY } ?? false
        }, timeout: 3)
        let none = app.buttons["None"].firstMatch
        XCTAssertTrue(app.buttons["% of critical force"].firstMatch.exists)

        reveal(none, in: app)
        none.tap()
        schedule(from: app)
        XCTAssertFalse(app.staticTexts["Pause the clock"].exists)

        app.buttons["Back"].firstMatch.tap()
        XCTAssertTrue(app.descendants(matching: .any)["Sets, page 2 of 3"].firstMatch.waitForExistence(timeout: 3))
        app.buttons["Back"].firstMatch.tap()
        XCTAssertFalse(app.buttons["20–30 %"].exists, "How much is asked once the kind is chosen")
        app.buttons["% of max"].firstMatch.tap()
        let preset = app.buttons["20–30 %"].firstMatch
        waitFor(preset, NSPredicate(format: "isSelected == true"), timeout: 3)
        schedule(from: app)
        reveal(app.staticTexts["Pause the clock"].firstMatch, in: app)
    }

    /// One target in kilograms for every set, typed on the first page.
    func testTheRoutineTakesOneTargetInKilograms() {
        let app = launchApp(arguments: ["-mockDevice", "-seedTwoRoutines", "-previewBuilderNew",
                                        "-builderSeedSets", "2", "-builderPage", "1", "-builderOpenTarget"])
        defer { app.terminate() }
        let kilograms = app.buttons["Kilograms"].firstMatch
        XCTAssertTrue(kilograms.waitForExistence(timeout: 8))
        reveal(kilograms, in: app)
        kilograms.tap()
        waitFor(target(in: app), NSPredicate(format: "value == %@", "10.0–15.0 kg"), timeout: 3)
        XCTAssertFalse(app.buttons["20–30 %"].exists)

        let from = app.buttons["Increase From"].firstMatch
        reveal(from, in: app)
        from.tap()
        waitFor(target(in: app), NSPredicate(format: "value == %@", "10.5–15.0 kg"), timeout: 3)

        app.buttons["Next"].firstMatch.tap()
        let set = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "20 mm edge")).firstMatch
        XCTAssertTrue(set.waitForExistence(timeout: 3))
        set.tap()
        let inherited = app.staticTexts["Routine target: 10.5–15.0 kg."].firstMatch
        XCTAssertTrue(inherited.waitForExistence(timeout: 3))
        XCTAssertEqual(target(in: app).value as? String, "Routine")

        app.buttons["Back"].firstMatch.tap()
        let none = app.buttons["None"].firstMatch
        XCTAssertTrue(none.waitForExistence(timeout: 3))
        reveal(none, in: app)
        none.tap()
        waitFor(target(in: app), NSPredicate(format: "value == %@", "None"), timeout: 3)
    }

    private func schedule(from app: XCUIApplication) {
        app.buttons["Next"].firstMatch.tap()
        XCTAssertTrue(app.descendants(matching: .any)["Sets, page 2 of 3"].firstMatch.waitForExistence(timeout: 3))
        app.buttons["Next"].firstMatch.tap()
        XCTAssertTrue(app.staticTexts["FINE TUNING"].firstMatch.waitForExistence(timeout: 3))
    }
}
