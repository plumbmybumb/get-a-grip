// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest

/// An exercise somebody names themselves, from its first max to the History row of a real
/// session on the mock gauge.
@MainActor
final class CustomExerciseUITests: XCTestCase {
    private let key = "20||~Wrist flexion"

    func testAWristExerciseGetsAMaxATargetASessionAndItsBenchmark() {
        var app = launchApp(arguments: ["-mockDevice", "-seedNoRoutines", "-seedHistory", "-tab", "2",
                                        "-weightUnit", "kg"])
        openNewMax(in: app)
        XCTAssertTrue(app.buttons["newMax.measure"].isHittable, "Neither way to record it is under the fold")
        XCTAssertTrue(app.buttons["Enter by hand"].isHittable)
        XCTAssertFalse(element("newMax.recentGrips", in: app).exists, "No routine, so no grips from one")
        name("  wrist  ", then: "Cancel", in: app)
        XCTAssertTrue(edge(in: app).exists, "Cancelling the name leaves the grip alone")
        name("  Wrist   flexion ", then: "Save", in: app)
        waitFor(chip("Wrist flexion", in: app), NSPredicate(format: "isSelected == true"), timeout: 3)
        XCTAssertFalse(edge(in: app).exists, "An exercise has no edge")
        XCTAssertFalse(app.staticTexts["FINGERS"].exists)
        attachScreenshot(app, name: "New max for an exercise")
        app.buttons["Enter by hand"].tap()
        type("25", for: "Left hand", in: app)
        type("24", for: "Right hand", in: app)
        app.buttons["maxEdit.save"].tap()
        let done = app.buttons["max.receipt.done"]
        if done.waitForExistence(timeout: 2) { done.tap() }
        openCard(in: app)
        attachScreenshot(app, name: "The exercise in Benchmarks")
        app.terminate()

        // The name comes from the max just saved, and the panel is open on the first set.
        app = launchApp(arguments: ["-mockDevice", "-previewBuilderNew", "-builderSeedSets", "1",
                                    "-builderPage", "2", "-builderExpandSet", "1", "-previewGripPanel",
                                    "-weightUnit", "kg"])
        let wrist = chip("Wrist flexion", in: app)
        XCTAssertTrue(wrist.waitForExistence(timeout: 8))
        attachScreenshot(app, name: "Grip panel on a finger grip")
        wrist.tap()
        waitFor(wrist, NSPredicate(format: "isSelected == true"), timeout: 3)
        waitFor(edge(in: app), NSPredicate(format: "exists == false"), timeout: 3)
        attachScreenshot(app, name: "Grip panel on an exercise")
        app.buttons["Done"].firstMatch.tap()
        let token = app.buttons["Grip"].firstMatch
        waitFor(token, NSPredicate(format: "isHittable == true AND value == %@", "Wrist flexion"), timeout: 5)

        reveal(app.buttons["Target load"].firstMatch, in: app)
        app.buttons["Target load"].firstMatch.tap()
        let band = app.buttons["80–100 %"].firstMatch
        reveal(band, in: app)
        band.tap()
        attachScreenshot(app, name: "A percentage of the exercise's own max")
        app.buttons["Save"].firstMatch.tap()
        app.terminate()

        app = launchApp(arguments: ["-mockDevice", "-weightUnit", "kg"])
        let start = app.buttons["routine.start"].firstMatch
        XCTAssertTrue(start.waitForExistence(timeout: 8))
        attachScreenshot(app, name: "Today with an exercise routine")
        start.tap()
        let prompt = element("runner.prompt", in: app)
        waitFor(prompt, NSPredicate(format: "label == %@", "LEFT"), timeout: 60)
        attachScreenshot(app, name: "Pulling the exercise")
        // One whole pull inside the band, then out.
        XCTAssertTrue(element("runner.restFocus", in: app).waitForExistence(timeout: 60))
        attachScreenshot(app, name: "Resting between two pulls of the exercise")
        app.buttons["runner.end"].press(forDuration: 1.2)
        let save = app.buttons["Save and finish"]
        XCTAssertTrue(save.waitForExistence(timeout: 5))
        attachScreenshot(app, name: "The session's summary")
        save.tap()

        XCTAssertTrue(save.waitForNonExistence(timeout: 5))
        // An iPad's tabs are ordinary buttons along the top.
        let tabs = app.tabBars.firstMatch
        (tabs.exists ? tabs.buttons["History"] : app.buttons["History"]).firstMatch.tap()
        // Not simply the first row: the seeded evening session sorts above one saved earlier in the day.
        let row = app.buttons.matching(identifier: "history.session")
            .matching(NSPredicate(format: "label CONTAINS %@", "1 of 12 pulls")).firstMatch
        reveal(row, in: app)
        row.tap()
        let named = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS %@", "Wrist flexion")).firstMatch
        XCTAssertTrue(named.waitForExistence(timeout: 5))
        attachScreenshot(app, name: "The session in History")
        app.terminate()
    }

    /// The edge and the fingers a person had come back when they leave an exercise.
    func testLeavingAnExerciseGivesTheGripBack() {
        let app = launchApp(arguments: ["-mockDevice", "-seedTwoRoutines", "-seedHistory", "-previewBuilderNew",
                                        "-builderSeedSets", "1", "-builderPage", "2", "-builderExpandSet", "1",
                                        "-previewGripPanel"])
        defer { app.terminate() }
        let little = app.buttons["Little finger, included"]
        XCTAssertTrue(little.waitForExistence(timeout: 8))
        little.tap()
        let front = app.staticTexts["20 mm · Front 3 · Half crimp"]
        XCTAssertTrue(front.waitForExistence(timeout: 3))
        name("Biceps curl", then: "Save", in: app)
        XCTAssertTrue(app.staticTexts["Biceps curl"].waitForExistence(timeout: 3))
        XCTAssertFalse(app.buttons["Little finger, not included"].exists)
        chip("Open", in: app).tap()
        XCTAssertTrue(app.staticTexts["20 mm · Front 3 · Open"].waitForExistence(timeout: 3))
        XCTAssertTrue(chip("Biceps curl", in: app).exists, "A name typed here stays on offer")
    }

    /// The choice is the last chip. Under two full rows it is as wide as they are; beside a name
    /// it takes what is left of that row, so no chip ever stands alone beside a hole.
    func testTheChoiceIsTheLastChipAndFillsItsRow() {
        let app = launchApp(arguments: ["-mockDevice", "-seedTwoRoutines", "-seedHistory", "-previewBuilderNew",
                                        "-builderSeedSets", "1", "-builderPage", "2", "-builderExpandSet", "1",
                                        "-previewGripPanel"])
        defer { app.terminate() }
        let other = app.buttons["grip.other"]
        XCTAssertTrue(other.waitForExistence(timeout: 8))
        let grips = ["Half crimp", "Open", "Full crimp", "Drag", "Pinch", "Finger curl"].map { chip($0, in: app).frame }
        let left = grips.map(\.minX).min()!, right = grips.map(\.maxX).max()!
        XCTAssertEqual(Set(grips.map { Int($0.minY.rounded()) }).count, 2)
        XCTAssertGreaterThan(other.frame.minY, grips.map(\.maxY).max()!)
        XCTAssertEqual(other.frame.minX, left, accuracy: 1)
        XCTAssertEqual(other.frame.maxX, right, accuracy: 1)
        XCTAssertGreaterThanOrEqual(other.frame.height, 44)
        attachScreenshot(app, name: "The choice under the six grips")

        name("Wrist curl", then: "Save", in: app)
        let named = chip("Wrist curl", in: app)
        XCTAssertTrue(named.waitForExistence(timeout: 3))
        XCTAssertEqual(other.frame.minY, named.frame.minY, accuracy: 1)
        XCTAssertGreaterThan(other.frame.minX, named.frame.maxX)
        XCTAssertEqual(other.frame.maxX, right, accuracy: 1)
        attachScreenshot(app, name: "The choice beside a name")
    }

    /// A long list of names in the largest text is taller than the screen: the panel scrolls,
    /// and Done stays in reach.
    func testDoneStaysInReachUnderManyNamesInTheLargestText() {
        let app = launchApp(arguments: ["-mockDevice", "-seedTwoRoutines", "-seedHistory", "-previewBuilderNew",
                                        "-builderSeedSets", "1", "-builderPage", "2", "-builderExpandSet", "1",
                                        "-previewGripPanel", "-UIPreferredContentSizeCategoryName",
                                        "UICTContentSizeCategoryAccessibilityXXXL"], language: "fr")
        defer { app.terminate() }
        for text in ["Flexion du poignet", "Extension du poignet", "Curl biceps"] {
            name(text, then: "Enregistrer", in: app, title: "Nom de l'exercice")
        }
        attachScreenshot(app, name: "Grip panel in French at the largest text")
        let done = app.buttons["Terminé"].firstMatch
        reveal(done, in: app)
        attachScreenshot(app, name: "Done in French at the largest text")
        done.tap()
        XCTAssertTrue(app.buttons["grip.other"].waitForNonExistence(timeout: 3))
    }

    private func edge(in app: XCUIApplication) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(
            format: "label == %@ OR label BEGINSWITH %@", "Edge", "Edge,")).firstMatch
    }

    private func chip(_ title: String, in app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label == %@", title)).firstMatch
    }

    private func openNewMax(in app: XCUIApplication) {
        let add = app.buttons["maxes.add"]
        XCTAssertTrue(add.waitForExistence(timeout: 8))
        add.tap()
        app.buttons["maxes.add.max"].tap()
        XCTAssertTrue(app.navigationBars["New max"].waitForExistence(timeout: 3))
    }

    private func name(_ text: String, then button: String, in app: XCUIApplication, title: String = "Exercise name") {
        let other = app.buttons["grip.other"]
        reveal(other, in: app)
        other.tap()
        let alert = app.alerts[title]
        XCTAssertTrue(alert.waitForExistence(timeout: 3))
        if button != "Cancel" {
            XCTAssertFalse(alert.buttons[button].isEnabled, "There is no exercise without a name")
        }
        alert.textFields.firstMatch.typeText(text)
        attachScreenshot(app, name: "Naming an exercise")
        alert.buttons[button].tap()
        XCTAssertTrue(alert.waitForNonExistence(timeout: 3))
    }

    private func type(_ kg: String, for hand: String, in app: XCUIApplication) {
        let value = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "\(hand), ")).firstMatch
        XCTAssertTrue(value.waitForExistence(timeout: 5))
        value.tap()
        let field = app.textFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 3))
        field.typeText(kg)
        app.buttons["Done"].firstMatch.tap()
    }

    private func openCard(in app: XCUIApplication) {
        let card = app.buttons["maxes.card.\(key)"]
        reveal(card, in: app)
        if card.value as? String != "Expanded" { card.tap() }
        XCTAssertEqual(element("maxes.current.\(key).left", in: app).value as? String, "25.0 kg")
        XCTAssertEqual(element("maxes.current.\(key).right", in: app).value as? String, "24.0 kg")
    }
}
