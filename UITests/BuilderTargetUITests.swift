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
        XCTAssertTrue(target(in: app).waitForExistence(timeout: 3))
        target(in: app).tap()
        XCTAssertTrue(app.buttons["% of max"].firstMatch.waitForExistence(timeout: 3))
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
        XCTAssertTrue(set.label.contains("target 10.5 to 15.0 kilograms"), set.label)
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

    /// Holding a step button keeps going, and a set with its own target keeps it when the
    /// routine's changes.
    func testHoldingAStepRepeatsAndASetKeepsItsOwnTarget() {
        let app = launchApp(arguments: ["-mockDevice", "-seedTwoRoutines", "-previewBuilderNew",
                                        "-builderSeedSets", "2", "-builderPage", "2", "-builderExpandSet", "1",
                                        "-builderTargetBasis", "kilograms", "-builderOpenTarget"])
        defer { app.terminate() }
        let own = app.buttons["Custom"].firstMatch
        XCTAssertTrue(own.waitForExistence(timeout: 8))
        reveal(own, in: app)
        own.tap()
        waitFor(target(in: app), NSPredicate(format: "value == %@", "10.0–15.0 kg"), timeout: 3)

        app.buttons["Back"].firstMatch.tap()
        let to = app.buttons["Increase To"].firstMatch
        XCTAssertTrue(to.waitForExistence(timeout: 3))
        reveal(to, in: app)
        to.press(forDuration: 1.5)
        XCTAssertNotEqual(target(in: app).value as? String, "10.0–15.5 kg", "A held button repeats")
        XCTAssertNotEqual(target(in: app).value as? String, "10.0–15.0 kg")

        app.buttons["Next"].firstMatch.tap()
        let sets = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "20 mm edge"))
        XCTAssertTrue(sets.firstMatch.waitForExistence(timeout: 3))
        XCTAssertTrue(sets.element(boundBy: 0).label.contains("target 10.0 to 15.0 kilograms"),
                      sets.element(boundBy: 0).label)
        XCTAssertFalse(sets.element(boundBy: 1).label.contains("to 15.0 kilograms"),
                       sets.element(boundBy: 1).label)
    }

    /// Two reminders at one time: Save brings them back into view and saves nothing, and
    /// Whenever, which has no reminders, lets it through.
    func testAWaitingSaveBringsTheRemindersIntoView() {
        let app = launchApp(arguments: ["-mockDevice", "-seedTwoRoutines", "-previewBuilderNew",
                                        "-builderSeedSets", "1", "-builderPage", "3",
                                        "-builderSameReminders", "-builderScrollTo", "end"])
        defer { app.terminate() }
        let save = app.buttons["Save"].firstMatch
        XCTAssertTrue(save.waitForExistence(timeout: 8))
        let whenever = app.buttons["Whenever"].firstMatch
        waitFor(whenever, NSPredicate(format: "isHittable == false"), timeout: 5)
        attachScreenshot(app, name: "Reminders above the fold")
        save.tap()
        waitFor(whenever, NSPredicate(format: "isHittable == true"), timeout: 3)
        XCTAssertGreaterThan(whenever.frame.minY, save.frame.maxY)
        attachScreenshot(app, name: "Save leads to the reminders")
        XCTAssertTrue(save.exists)
        whenever.tap()
        waitFor(app.staticTexts["Choose a different time for each daily reminder."].firstMatch,
                NSPredicate(format: "exists == false"), timeout: 3)
    }

    /// The steppers stay when the range they reach is a preset's.
    func testSteppingOntoAPresetKeepsTheSteppers() {
        let app = launchApp(arguments: ["-mockDevice", "-seedTwoRoutines", "-previewBuilderNew",
                                        "-builderSeedSets", "1", "-builderPage", "1", "-builderOpenTarget"])
        defer { app.terminate() }
        let percent = app.buttons["% of max"].firstMatch
        XCTAssertTrue(percent.waitForExistence(timeout: 8))
        percent.tap()
        app.buttons["Custom"].firstMatch.tap()
        let more = app.buttons["Increase From"].firstMatch
        reveal(more, in: app)
        more.tap()
        waitFor(target(in: app), NSPredicate(format: "value == %@", "21–30 %"), timeout: 3)
        // Coming back to the page forgets that Custom was tapped.
        app.buttons["Next"].firstMatch.tap()
        app.buttons["Back"].firstMatch.tap()
        XCTAssertTrue(target(in: app).waitForExistence(timeout: 3))
        if !app.buttons["Decrease From"].firstMatch.exists { target(in: app).tap() }
        let less = app.buttons["Decrease From"].firstMatch
        XCTAssertTrue(less.waitForExistence(timeout: 3))
        reveal(less, in: app)
        less.tap()
        waitFor(target(in: app), NSPredicate(format: "value == %@", "20–30 %"), timeout: 3)
        XCTAssertTrue(less.exists)
        less.tap()
        waitFor(target(in: app), NSPredicate(format: "value == %@", "19–30 %"), timeout: 3)
    }

    /// Save with no sets yet leads to the page that needs one, and saves nothing.
    func testAWaitingSaveLeadsToTheSets() {
        let app = launchApp(arguments: ["-mockDevice", "-seedTwoRoutines", "-previewBuilderNew", "-builderPage", "1"])
        defer { app.terminate() }
        let save = app.buttons["Save"].firstMatch
        XCTAssertTrue(save.waitForExistence(timeout: 8))
        let field = app.textFields.firstMatch
        let name = "Nudge \(UUID().uuidString.prefix(6))"
        field.tap()
        field.typeText(name)
        attachScreenshot(app, name: "Save waits for a set")
        save.tap()
        XCTAssertTrue(app.descendants(matching: .any)["Sets, page 2 of 3"].firstMatch.waitForExistence(timeout: 3))
        let add = app.buttons["Add a set"].firstMatch
        XCTAssertTrue(add.waitForExistence(timeout: 3))
        app.buttons["Next"].firstMatch.tap()
        let last = app.buttons["Save routine"].firstMatch
        XCTAssertTrue(last.waitForExistence(timeout: 3))
        attachScreenshot(app, name: "Save routine waits for a set")
        last.tap()
        XCTAssertTrue(add.waitForExistence(timeout: 3))
        add.tap()
        XCTAssertTrue(app.buttons["Remove this set"].firstMatch.waitForExistence(timeout: 3))
        waitFor(save, NSPredicate(format: "isHittable == true"), timeout: 3)
        save.tap()
        // The launch option reopens the builder as it closes, so look for what was saved
        // without it.
        Thread.sleep(forTimeInterval: 1)
        app.terminate()
        let again = launchApp(arguments: ["-mockDevice"])
        defer { again.terminate() }
        let saved = again.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS %@", name)).firstMatch
        XCTAssertTrue(saved.waitForExistence(timeout: 8))
    }

    private func schedule(from app: XCUIApplication) {
        app.buttons["Next"].firstMatch.tap()
        XCTAssertTrue(app.descendants(matching: .any)["Sets, page 2 of 3"].firstMatch.waitForExistence(timeout: 3))
        app.buttons["Next"].firstMatch.tap()
        XCTAssertTrue(app.staticTexts["FINE TUNING"].firstMatch.waitForExistence(timeout: 3))
    }
}
