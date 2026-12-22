// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest

/// The runner of a routine that rests after both hands, at one real moment per launch
/// (`-previewRunnerRounds`), and the builder row that turns it on.
@MainActor
final class TwoHandsRunnerUITests: XCTestCase {
    override func tearDown() async throws {
        XCUIDevice.shared.orientation = .portrait
    }

    private func launch(_ moment: String, extra: [String] = [], language: String = "en",
                        textSize: String = "UICTContentSizeCategoryL") -> XCUIApplication {
        let app = launchApp(arguments: ["-mockDevice", "-seedTwoRoutines", "-previewRunnerRounds", moment,
                                        "-UIPreferredContentSizeCategoryName", textSize] + extra, language: language)
        XCTAssertTrue(app.buttons["runner.pause"].waitForExistence(timeout: 10), moment)
        return app
    }

    /// The large resting hands fit the pulling card's own height: nothing below them moves
    /// from one moment of a set to the next.
    func testNothingBelowTheHandsMovesBetweenMoments() {
        checkNothingMoves(["armed", "pulling", "letGo", "otherHand", "rest", "setBreak", "ready", "pausedRest"],
                          ids: ["runner.panel", "runner.counters", "runner.graph", "runner.dock"])
    }

    /// The largest text that still draws the screen on one page. Without the counters: the
    /// phase word gets a line of its own there, which their frame counts only when it is drawn.
    func testNothingBelowTheHandsMovesAtTheLargestOrdinaryText() {
        checkNothingMoves(["armed", "pulling", "otherHand", "rest", "setBreak", "pausedRest"],
                          ids: ["runner.panel", "runner.graph", "runner.dock"],
                          textSize: "UICTContentSizeCategoryXXXL")
    }

    private func checkNothingMoves(_ moments: [String], ids: [String],
                                   textSize: String = "UICTContentSizeCategoryL") {
        var expected: [String: CGRect] = [:]
        for moment in moments {
            let app = launch(moment, textSize: textSize)
            let resting = ["rest", "setBreak", "ready", "pausedRest"].contains(moment)
            XCTAssertEqual(element("runner.restFocus", in: app).waitForExistence(timeout: resting ? 5 : 1), resting, moment)
            XCTAssertEqual(element("runner.prompt", in: app).exists, !resting, moment)
            for id in ids {
                let frame = element(id, in: app).frame
                XCTAssertGreaterThan(frame.height, 0, "\(moment): \(id)")
                if let first = expected[id] {
                    XCTAssertEqual(frame.minY, first.minY, accuracy: 1, "\(moment): \(id)")
                    XCTAssertEqual(frame.height, first.height, accuracy: 1, "\(moment): \(id)")
                } else {
                    expected[id] = frame
                }
            }
            attachScreenshot(app, name: "Two hands — \(moment)\(textSize.hasSuffix("XXXL") ? ", larger text" : "")")
            app.terminate()
        }
    }

    func testEachMomentSaysItsWordTheNextHandAndTheRep() {
        for (moment, word) in [("leadIn", "GET READY"), ("rest", "REST"),
                               ("setBreak", "SET BREAK"), ("ready", "GET READY"), ("pausedRest", "PAUSED")] {
            let app = launch(moment)
            let phase = element("runner.restFocus.phase", in: app)
            XCTAssertTrue(phase.waitForExistence(timeout: 5), moment)
            XCTAssertEqual(phase.label, word, moment)
            let hand = element("runner.restFocus.hand", in: app)
            XCTAssertEqual(hand.label, "Left hand next", moment)
            XCTAssertFalse(hand.label.contains("%"), "A fill is never spoken")
            let counters = element("runner.counters", in: app).label
            XCTAssertTrue(counters.contains("rep ") && counters.contains(" of 6"), counters)
            app.terminate()
        }
    }

    /// With a gauge there is no countdown between the hands: the other one is asked for at once.
    func testTheOtherHandIsAskedForAsSoonAsTheFirstLetsGo() {
        let app = launch("otherHand")
        defer { app.terminate() }
        let prompt = element("runner.prompt", in: app)
        XCTAssertTrue(prompt.waitForExistence(timeout: 5))
        XCTAssertTrue(prompt.label.contains("RIGHT"), prompt.label)
        XCTAssertTrue(element("runner.counters", in: app).label.contains("rep 3 of 6"))
        // Both hands are in the panel, so none hangs over it and it starts under the camera.
        XCTAssertLessThan(element("runner.panel", in: app).frame.minY, 90)
    }

    /// Until the gauge answers, SET and REP both stand on the first pull, in figures and in words.
    func testTheCountersAgreeWhileTheGaugeConnects() {
        for extra in [[], ["-previewRunnerPlainHands"]] {
            let app = launch("connecting", extra: extra)
            let counters = element("runner.counters", in: app).label
            XCTAssertTrue(counters.hasPrefix("Set 1 of 2, rep 1 of 6, Left hand"), counters)
            attachScreenshot(app, name: "Two hands — connecting\(extra.isEmpty ? "" : ", ordinary")")
            app.terminate()
        }
    }

    /// A phone on its side: two small hands beside the word in every moment, in a panel no
    /// taller than the ordinary runner's, which is the one that has to leave the dock its room.
    func testOnAPhoneOnItsSideThePanelIsNoTallerThanTheOrdinaryOne() {
        let ordinary = sidewaysPanel("pulling", extra: ["-previewRunnerPlainHands"])
        for moment in ["pulling", "slipped", "otherHand", "rest", "setBreak"] {
            let panel = sidewaysPanel(moment)
            XCTAssertLessThanOrEqual(panel.height, ordinary.height, moment)
            XCTAssertEqual(panel.minY, ordinary.minY, accuracy: 1, moment)
        }
    }

    /// The panel's frame once the phone lies on its side, with a picture of the whole screen.
    private func sidewaysPanel(_ moment: String, extra: [String] = []) -> CGRect {
        let app = launch(moment, extra: extra)
        let panel = element("runner.panel", in: app)
        let dock = element("runner.dock", in: app)
        XCUIDevice.shared.orientation = .landscapeLeft
        waitFor(panel, NSPredicate { _, _ in
            let window = app.windows.firstMatch.frame
            return window.width > window.height && dock.frame.midX < window.midX
                && dock.frame.minY >= panel.frame.maxY
        }, timeout: 10)
        let frame = panel.frame
        let screen = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        screen.name = "Two hands on its side — \(extra.isEmpty ? moment : "ordinary")"
        screen.lifetime = .keepAlways
        add(screen)
        XCUIDevice.shared.orientation = .portrait
        app.terminate()
        return frame
    }

    /// Without a gauge the hands stand above the ring in every phase, and SWITCH is the
    /// ring's own word.
    func testWithoutAGaugeTheHandsStayAboveTheRing() {
        var frame: CGRect?
        for moment in ["pulling", "switching", "rest", "setBreak"] {
            let app = launch(moment, extra: ["-previewRunnerTimer"])
            let hands = element("runner.timerHands", in: app)
            XCTAssertTrue(hands.waitForExistence(timeout: 5), moment)
            XCTAssertFalse(element("runner.restFocus", in: app).exists, moment)
            if let frame {
                XCTAssertEqual(hands.frame.minY, frame.minY, accuracy: 1, moment)
                XCTAssertEqual(hands.frame.height, frame.height, accuracy: 1, moment)
            } else {
                frame = hands.frame
            }
            attachScreenshot(app, name: "Two hands without a gauge — \(moment)")
            app.terminate()
        }
    }

    func testTheLargestTextScrollsAndKeepsItsWordsWhole() {
        for (moment, language) in [("setBreak", "en"), ("rest", "fr"), ("pulling", "fr")] {
            let app = launch(moment, language: language,
                             textSize: "UICTContentSizeCategoryAccessibilityXXXL")
            if moment != "pulling" {
                XCTAssertTrue(element("runner.restFocus.phase", in: app).waitForExistence(timeout: 5))
                for id in ["runner.restFocus.phase", "runner.restFocus.hand", "runner.restFocus.grip"] {
                    let frame = element(id, in: app).frame
                    XCTAssertGreaterThanOrEqual(frame.minX, app.frame.minX, "\(moment): \(id)")
                    XCTAssertLessThanOrEqual(frame.maxX, app.frame.maxX, "\(moment): \(id)")
                }
            }
            attachScreenshot(app, name: "Two hands — largest text, \(moment), \(language)")
            reveal(app.buttons["runner.end"], in: app)
            app.terminate()
        }
    }

    // MARK: - The builder

    private func row(_ title: String, in app: XCUIApplication) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(
            format: "label == %@ AND value ENDSWITH %@", title, "seconds")).firstMatch
    }

    /// The rest row's own name is the choice. It leaves the hands on Alternate and the
    /// number alone.
    func testTheRestRowsNameChoosesTheRest() {
        let app = launchApp(arguments: ["-seedTwoRoutines", "-mockDevice", "-previewBuilderNew",
                                        "-builderSeedSets", "2", "-builderPage", "1",
                                        "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryL"])
        defer { app.terminate() }
        let between = row("Rest between pulls", in: app)
        XCTAssertTrue(between.waitForExistence(timeout: 8))
        let seconds = between.value as? String
        attachScreenshot(app, name: "Builder — rest between pulls")

        openMenu(between)
        let choice = app.buttons["Rest after both hands"].firstMatch
        XCTAssertTrue(choice.waitForExistence(timeout: 3))
        attachScreenshot(app, name: "Builder — the two rests")
        choice.tap()
        let after = row("Rest after both hands", in: app)
        XCTAssertTrue(after.waitForExistence(timeout: 3))
        XCTAssertEqual(after.value as? String, seconds)
        XCTAssertTrue(app.buttons["Alternate"].firstMatch.isSelected)
        attachScreenshot(app, name: "Builder — rest after both hands")

        // Alternate again changes nothing; another choice turns it off, and Alternate then
        // starts plain.
        app.buttons["Alternate"].firstMatch.tap()
        XCTAssertTrue(after.exists)
        app.buttons["Both"].firstMatch.tap()
        XCTAssertTrue(between.waitForExistence(timeout: 3))
        openMenu(between)
        XCTAssertFalse(app.buttons["Rest after both hands"].waitForExistence(timeout: 1),
                       "Both hands at once have only one rest")
        app.buttons["Alternate"].firstMatch.tap()
        XCTAssertTrue(between.exists)
        XCTAssertFalse(after.exists)
    }

    /// A set with its own timing names the same rest, and offers no second place to choose it.
    func testCustomTimingNamesTheRestWithoutOfferingIt() {
        let app = launchApp(arguments: ["-seedTwoRoutines", "-mockDevice", "-previewBuilderNew",
                                        "-builderSeedSets", "2", "-builderCustomTiming", "1",
                                        "-builderExpandSet", "1", "-builderPage", "1",
                                        "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryL"])
        defer { app.terminate() }
        let between = row("Rest between pulls", in: app)
        XCTAssertTrue(between.waitForExistence(timeout: 8))
        openMenu(between)
        app.buttons["Rest after both hands"].firstMatch.tap()
        app.buttons["Next"].firstMatch.tap()
        let own = row("Rest after both hands", in: app)
        waitFor(own, NSPredicate(format: "value == %@", "15 seconds"), timeout: 5)
        reveal(own, in: app)
        openMenu(own)
        XCTAssertFalse(app.buttons["Rest between pulls"].waitForExistence(timeout: 1))
        attachScreenshot(app, name: "Builder — a set's own rest")
    }

    /// The name sits at the row's leading end; the − | value | + take the trailing one.
    private func openMenu(_ row: XCUIElement) {
        row.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: 50, dy: row.frame.height / 2)).tap()
    }
}
