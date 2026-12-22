// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest

/// The news after an update, over the real Today: shown once, never in the way of what
/// arrives, and readable at every size. `-whatsNew` stands in for the update itself.
@MainActor
final class WhatsNewUITests: XCTestCase {
    private let everyLine = [
        "Thanks for submitting your requests! Hope this makes it even better for you.",
        "Rest per hand", "Each hand rests on its own timer. Edit a routine and tap Rest between pulls.",
        "Profiles", "Train and test other people, each with their own history.",
        "Your own exercises", "Wrists, biceps, anything. Tap Other exercise… when you pick a grip.",
        "Backup", "Move your training to another device, from Settings.",
        "Set breaks now include the get-ready countdown.",
    ]

    /// No arguments on the second launch, so it is the stored number that answers.
    func testItIsShownOnceHoweverItIsClosed() {
        for swipe in [false, true] {
            var app = launch([])
            waitForNews(in: app)
            if swipe {
                let start = title(in: app).coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
                start.press(forDuration: 0.05, thenDragTo: start.withOffset(CGVector(dx: 0, dy: app.frame.height / 2)),
                            withVelocity: .fast, thenHoldForDuration: 0)
            } else {
                button(in: app).tap()
            }
            XCTAssertTrue(title(in: app).waitForNonExistence(timeout: 5))
            XCTAssertFalse(title(in: app).waitForExistence(timeout: 2), "not again in this run")
            app.terminate()

            app = launchApp()
            XCTAssertTrue(app.staticTexts["Today"].firstMatch.waitForExistence(timeout: 10))
            XCTAssertFalse(title(in: app).waitForExistence(timeout: 3))
            app.terminate()
        }
    }

    /// A shared routine that arrives while it is up: it is not taken away, and the routine is
    /// there once it has been closed.
    func testALinkThatArrivesWaitsUntilItIsClosed() throws {
        let app = launch(["-seedRoutine"])
        defer { app.terminate() }
        waitForNews(in: app)
        XCUIDevice.shared.system.open(try sharedRoutine())
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Open"]
        if allow.waitForExistence(timeout: 3) { allow.tap() }
        let add = app.buttons["Add to my routines"]
        XCTAssertFalse(add.waitForExistence(timeout: 3))
        XCTAssertTrue(button(in: app).isHittable, "still up")
        button(in: app).tap()
        XCTAssertTrue(add.waitForExistence(timeout: 10))
        XCTAssertFalse(title(in: app).exists)
    }

    func testALinkThatOpenedTheAppGoesFirst() throws {
        let app = launch(["-seedRoutine", "-openShareLink", try sharedRoutine().absoluteString])
        defer { app.terminate() }
        let add = app.buttons["Add to my routines"]
        XCTAssertTrue(add.waitForExistence(timeout: 20))
        XCTAssertFalse(title(in: app).waitForExistence(timeout: 2))
        add.tap()
        XCTAssertTrue(title(in: app).waitForExistence(timeout: 10))
    }

    func testAnUnsavedSessionGoesFirst() {
        let app = launch(["-mockDevice", "-leaveUnsaved"])
        defer { app.terminate() }
        let unsaved = app.alerts.matching(NSPredicate(format: "label BEGINSWITH %@", "Unsaved session from")).firstMatch
        XCTAssertTrue(unsaved.waitForExistence(timeout: 10))
        XCTAssertFalse(title(in: app).waitForExistence(timeout: 2))
        unsaved.buttons["Discard"].tap()
        XCTAssertTrue(title(in: app).waitForExistence(timeout: 10))
    }

    func testItWaitsForToday() {
        let app = launch(["-seedRoutine", "-tab", "3"])
        defer { app.terminate() }
        XCTAssertFalse(title(in: app).waitForExistence(timeout: 3))
        let bar = app.tabBars.firstMatch
        (bar.exists ? bar.buttons["Today"] : app.buttons["Today"]).firstMatch.tap()
        XCTAssertTrue(title(in: app).waitForExistence(timeout: 10))
    }

    /// Turned while it is up, where the screen turns: an iPad's does, a phone's stays put.
    func testTurningTheScreenNeitherClosesItNorBringsItBack() {
        let device = XCUIDevice.shared
        defer { device.orientation = .portrait }
        let app = launch(["-seedRoutine"])
        defer { app.terminate() }
        waitForNews(in: app)
        device.orientation = .landscapeLeft
        sleep(2)
        // The whole screen: a turned app's own picture comes back cropped.
        let screen = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        screen.name = "whats-new-sideways"
        screen.lifetime = .keepAlways
        add(screen)
        XCTAssertTrue(title(in: app).exists)
        XCTAssertTrue(button(in: app).isHittable)
        button(in: app).tap()
        XCTAssertTrue(title(in: app).waitForNonExistence(timeout: 5))
        device.orientation = .portrait
        XCTAssertFalse(title(in: app).waitForExistence(timeout: 3))
    }

    /// Every line whole and the button always in reach, at the usual size and the largest.
    func testEveryLineCanBeReadAtEverySize() {
        for size in ["UICTContentSizeCategoryL", "UICTContentSizeCategoryXXXL", "UICTContentSizeCategoryAccessibilityXXXL"] {
            let app = launch(["-seedRoutine", "-UIPreferredContentSizeCategoryName", size])
            waitForNews(in: app)
            attachScreenshot(app, name: "whats-new-\(size)")
            XCTAssertTrue(button(in: app).isHittable, size)
            for line in everyLine {
                let text = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", line)).firstMatch
                XCTAssertTrue(text.exists, "\(size): \(line)")
            }
            let last = app.staticTexts[everyLine[everyLine.count - 1]]
            let scroller = app.scrollViews.containing(.staticText, identifier: everyLine[everyLine.count - 1]).firstMatch
            for _ in 0..<4 where last.frame.maxY > button(in: app).frame.minY { scroller.swipeUp() }
            XCTAssertLessThanOrEqual(last.frame.maxY, button(in: app).frame.minY, size)
            XCTAssertTrue(button(in: app).isHittable, size)
            attachScreenshot(app, name: "whats-new-\(size)-end")
            app.terminate()
        }
    }

    // MARK: - Steps

    private func launch(_ arguments: [String], language: String = "en") -> XCUIApplication {
        launchApp(arguments: ["-whatsNew"] + arguments, language: language)
    }

    /// Behind the system's question about reminders, on a device that has never answered it.
    private func waitForNews(in app: XCUIApplication, line: UInt = #line) {
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Allow"]
        if !title(in: app).waitForExistence(timeout: 5), allow.exists { allow.tap() }
        XCTAssertTrue(title(in: app).waitForExistence(timeout: 10), line: line)
    }

    private func title(in app: XCUIApplication) -> XCUIElement { app.staticTexts["BIG UPDATE! :D"].firstMatch }

    private func button(in app: XCUIApplication) -> XCUIElement { app.buttons["whatsNew.continue"].firstMatch }

    /// A routine as another phone would share it.
    private func sharedRoutine() throws -> URL {
        struct Link: Decodable { let url: URL }
        let file = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appending(path: "Fixtures/share/urls.json")
        return try XCTUnwrap(JSONDecoder().decode([Link].self, from: Data(contentsOf: file)).first).url
    }
}
