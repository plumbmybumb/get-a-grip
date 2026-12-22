// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest

/// More than one person on one phone, through the real menu: whose rows are on screen after
/// every change of person, and what happens to somebody who is deleted.
///
/// Every launch keeps its people in a folder of its own (`-profilesFolder`), so none of this
/// can list, open or delete anybody else's.
@MainActor
final class ProfileSwitchUITests: XCTestCase {
    private let yours = "Daily no-hangs"
    private let theirs = "Alex's routine"

    /// What the whole feature stands on. Twenty changes of person, each with History and
    /// Benchmarks loaded on both sides, a session detail sometimes left open, a deleted
    /// session still on offer to undo in both databases, and saves on their way into the
    /// database that is leaving.
    func testTwentySwitchesShowTheRightPersonsRowsEveryTime() {
        let app = launch(["-seedRoutine", "-seedHistory", "-seedProfile", "Alex", "-saveOnSwitch", "-longUndo"])
        defer { app.terminate() }

        // Yours, with an Undo pending.
        let yourSessions = deleteNewestSession(in: app)
        checkBenchmarks(in: app, theirs: false)
        var theirSessions = 0

        for round in 0..<20 {
            let toThem = round.isMultiple(of: 2)
            show(toThem ? "Alex" : "Me", in: app)
            // Today first, straight after the change.
            XCTAssertTrue(routineCard(toThem ? theirs : yours, in: app).waitForExistence(timeout: 10), "round \(round)")
            XCTAssertFalse(routineCard(toThem ? yours : theirs, in: app).exists, "round \(round)")

            if round == 0 {
                theirSessions = deleteNewestSession(in: app)
                XCTAssertEqual(theirSessions, 2)
            } else {
                checkHistory(in: app, theirs: toThem, sessions: toThem ? theirSessions : yourSessions,
                             openingOne: round % 3 == 0, round: round)
            }
            checkBenchmarks(in: app, theirs: toThem)
        }

        // Both offers survived all of it, and each restores into its own database.
        for (name, sessions) in [("Me", yourSessions), ("Alex", theirSessions)] {
            show(name, in: app)
            tab("History", in: app)
            app.buttons["Undo. Session deleted"].tap()
            XCTAssertTrue(sessionCount(sessions + 1, in: app).waitForExistence(timeout: 10), name)
        }
        XCTAssertEqual(app.state, .runningForeground)
    }

    /// Somebody new takes only the routines they tick, and yours have not moved.
    func testSomebodyNewCopiesOnlyTheRoutinesTheyTick() {
        let app = launch(["-seedTwoRoutines"])
        defer { app.terminate() }
        XCTAssertTrue(menu(in: app).waitForExistence(timeout: 10))
        menu(in: app).tap()
        app.buttons["Add a profile"].tap()
        let dialog = app.alerts["Add a profile"]
        XCTAssertTrue(dialog.waitForExistence(timeout: 5))
        type("Alex", in: dialog, of: app)
        dialog.buttons["Save"].tap()

        let copy = app.buttons["today.copyFromProfile"]
        XCTAssertTrue(copy.waitForExistence(timeout: 10))
        attachScreenshot(app, name: "copy-routines")
        copy.tap()
        let first = app.buttons["copyRoutines.row.0"], second = app.buttons["copyRoutines.row.1"]
        XCTAssertTrue(second.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["copyRoutines.copy"].isEnabled)
        second.tap()
        first.tap()
        second.tap()
        XCTAssertTrue(first.isSelected)
        XCTAssertFalse(second.isSelected)
        attachScreenshot(app, name: "copy-routines-picked")
        app.buttons["copyRoutines.copy"].tap()

        XCTAssertTrue(first.waitForNonExistence(timeout: 5))
        XCTAssertTrue(routineCard(yours, in: app).waitForExistence(timeout: 10))
        XCTAssertFalse(routineCard("Max pulls", in: app).exists)
        XCTAssertEqual(menu(in: app).value as? String, "Alex")

        // And another one later, from the New routine card.
        routineCard(yours, in: app).swipeLeft()
        XCTAssertTrue(copy.waitForExistence(timeout: 5))
        waitFor(copy, NSPredicate(format: "isHittable == true"), timeout: 5)
        attachScreenshot(app, name: "copy-from-new-routine")
        copy.tap()
        XCTAssertTrue(second.waitForExistence(timeout: 5))
        XCTAssertFalse(first.isSelected)
        second.tap()
        app.buttons["copyRoutines.copy"].tap()
        XCTAssertTrue(second.waitForNonExistence(timeout: 5))
        waitFor(routineCard("Max pulls", in: app), NSPredicate(format: "isHittable == true"), timeout: 10)
        attachScreenshot(app, name: "copied-later")
        show("Me", in: app)
        XCTAssertTrue(routineCard("\(yours). Up next.", in: app).waitForExistence(timeout: 10))
        XCTAssertTrue(routineCard("Max pulls", in: app).exists)
    }

    /// The whole life of a second person: added, named again, deleted, brought back, and
    /// deleted for good by a launch that comes after the app was killed.
    func testSomebodyIsAddedRenamedDeletedAndBroughtBack() {
        var app = launch(["-seedRoutine", "-seedHistory", "-longUndo"])
        XCTAssertTrue(menu(in: app).waitForExistence(timeout: 10))
        XCTAssertEqual(menu(in: app).value as? String, "Me")
        menu(in: app).tap()
        XCTAssertTrue(app.buttons["Me"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Rename"].exists)
        XCTAssertFalse(app.buttons["Delete"].exists, "yours cannot be deleted")

        // Added: on screen at once, with their name on the three tabs and nothing in them.
        app.buttons["Add a profile"].tap()
        let dialog = app.alerts["Add a profile"]
        XCTAssertTrue(dialog.waitForExistence(timeout: 5))
        XCTAssertFalse(dialog.buttons["Save"].isEnabled, "nobody without a name")
        XCTAssertTrue(dialog.staticTexts["Stays on this device, not in iCloud."].exists)
        type("Alex", in: dialog, of: app)
        dialog.buttons["Save"].tap()
        waitFor(menu(in: app), NSPredicate(format: "value == %@", "Alex"), timeout: 10)
        XCTAssertTrue(app.staticTexts["Build your hang routine"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["Name it, add your grips and timing, and set reminders."].exists)
        XCTAssertTrue(line(beginning: "Alex · ", in: app).exists)
        tab("History", in: app)
        XCTAssertTrue(app.staticTexts["Alex · Sessions and trends"].waitForExistence(timeout: 5))
        tab("Benchmarks", in: app)
        XCTAssertTrue(app.staticTexts["Alex"].waitForExistence(timeout: 5))
        // Settings is the phone's, but for whose weight and whose backup it is.
        tab("Settings", in: app)
        XCTAssertTrue(app.buttons["backup.import"].waitForExistence(timeout: 5))
        XCTAssertFalse(line(beginning: "Alex · ", in: app).exists)
        XCTAssertEqual(app.staticTexts.matching(NSPredicate(format: "label == %@", "Alex")).count, 2)
        XCTAssertFalse(app.switches["settings.remindsOnThisDevice"].exists, "nobody else has reminders")

        // Named again.
        tab("Today", in: app)
        menu(in: app).tap()
        app.buttons["Rename"].tap()
        let rename = app.alerts["Rename"]
        XCTAssertTrue(rename.waitForExistence(timeout: 5))
        XCTAssertEqual(rename.textFields.firstMatch.value as? String, "Alex")
        type("andra", in: rename, of: app)
        rename.buttons["Save"].tap()
        XCTAssertTrue(line(beginning: "Alexandra · ", in: app).waitForExistence(timeout: 5))

        // The next launch opens on them.
        app.terminate()
        app = launch(["-longUndo"], keepingPeople: true)
        XCTAssertTrue(line(beginning: "Alexandra · ", in: app).waitForExistence(timeout: 10))

        // Deleted: you, with the offer to undo on every tab, clear of the bar and of a
        // screen's own offer.
        deleteWhoeverIsOnScreen(in: app)
        XCTAssertTrue(routineCard(yours, in: app).waitForExistence(timeout: 10))
        XCTAssertFalse(line(beginning: "Alexandra · ", in: app).exists)
        let undo = app.buttons["Undo. Alexandra deleted"]
        XCTAssertTrue(undo.waitForExistence(timeout: 5))
        attachScreenshot(app, name: "deleted-undo-today")
        _ = deleteNewestSession(in: app)
        let own = app.buttons["Undo. Session deleted"]
        attachScreenshot(app, name: "deleted-undo-both")
        XCTAssertLessThan(own.frame.maxY, undo.frame.minY)
        if app.tabBars.firstMatch.exists {
            XCTAssertLessThanOrEqual(undo.frame.maxY, app.tabBars.firstMatch.frame.minY)
        }
        undo.tap()
        XCTAssertTrue(app.staticTexts["Alexandra · Sessions and trends"].waitForExistence(timeout: 10),
                      "back on screen, on the tab you were on")
        XCTAssertFalse(undo.exists)

        // Deleted, and the app killed with the offer still up.
        tab("Today", in: app)
        deleteWhoeverIsOnScreen(in: app)
        XCTAssertTrue(undo.waitForExistence(timeout: 5))
        app.terminate()
        app = launch([], keepingPeople: true)
        defer { app.terminate() }
        XCTAssertTrue(routineCard(yours, in: app).waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["Undo. Alexandra deleted"].exists)
        menu(in: app).tap()
        XCTAssertTrue(app.buttons["Me"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["Alexandra"].exists)
    }

    /// The app closed on somebody whose database will not open: you are on screen, it is
    /// said once, and they are still in the menu.
    func testSomebodyWhoCannotBeOpenedIsSaidAndKept() {
        let app = launch(["-seedRoutine", "-seedProfile", "Alex", "-showProfile", "-damageProfiles"])
        defer { app.terminate() }
        let alert = app.alerts["Couldn't open this profile"]
        XCTAssertTrue(alert.waitForExistence(timeout: 10))
        attachScreenshot(app, name: "cannot-open")
        alert.buttons["OK"].tap()
        XCTAssertTrue(routineCard(yours, in: app).waitForExistence(timeout: 5))
        XCTAssertEqual(menu(in: app).value as? String, "Me")
        menu(in: app).tap()
        app.buttons["Alex"].firstMatch.tap()
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        alert.buttons["OK"].tap()
        XCTAssertEqual(menu(in: app).value as? String, "Me")
    }

    /// Two things to say at one launch: they will not open, and you have a session nobody
    /// saved. Both are said, one after the other.
    func testAnUnsavedSessionIsStillOfferedAfterSomebodyCannotBeOpened() {
        launch(["-seedProfile", "Alex", "-showProfile"]).terminate()
        // No `-seed` here: a seeded run never offers an unsaved session.
        let app = launch(["-damageProfiles", "-leaveUnsaved"], keepingPeople: true)
        defer { app.terminate() }
        let broken = app.alerts["Couldn't open this profile"]
        let unsaved = app.alerts.matching(NSPredicate(format: "label BEGINSWITH %@", "Unsaved session from")).firstMatch
        for _ in 0..<2 {
            XCTAssertTrue(app.alerts.firstMatch.waitForExistence(timeout: 10))
            if broken.exists {
                broken.buttons["OK"].tap()
                XCTAssertTrue(broken.waitForNonExistence(timeout: 5))
            } else {
                XCTAssertTrue(unsaved.exists)
                unsaved.buttons["Discard"].tap()
                XCTAssertTrue(unsaved.waitForNonExistence(timeout: 5))
            }
        }
        XCTAssertFalse(app.alerts.firstMatch.waitForExistence(timeout: 2))
        XCTAssertEqual(menu(in: app).value as? String, "Me")
    }

    /// A session left unsaved is offered to whoever pulled it, and lands with them.
    func testAnUnsavedSessionGoesToWhoeverPulledIt() {
        launch(["-seedProfile", "Alex", "-showProfile"]).terminate()
        let app = launch(["-leaveUnsaved"], keepingPeople: true)
        defer { app.terminate() }
        let unsaved = app.alerts.matching(NSPredicate(format: "label BEGINSWITH %@", "Unsaved session from")).firstMatch
        XCTAssertTrue(unsaved.waitForExistence(timeout: 10))
        unsaved.buttons["Save"].tap()
        tab("History", in: app)
        XCTAssertTrue(sessionCount(4, in: app).waitForExistence(timeout: 10))
        show("Me", in: app)
        XCTAssertFalse(app.alerts.firstMatch.waitForExistence(timeout: 2), "and it is not offered to you")
    }

    /// The reminders are yours, so nobody else is offered one.
    func testReminderControlsAreOnlyYours() {
        for (arguments, offered) in [([String](), true), (["-showProfile"], false)] {
            let app = launch(["-seedRoutine", "-seedProfile", "Alex", "-previewBuilder", "-builderPage", "3"] + arguments)
            defer { app.terminate() }
            XCTAssertTrue(app.descendants(matching: .any)["Sessions a day"].waitForExistence(timeout: 10))
            XCTAssertEqual(app.switches["Remind me"].exists, offered)
            attachScreenshot(app, name: offered ? "schedule-yours" : "schedule-theirs")
            app.terminate()
            let settings = launch(["-tab", "3"], keepingPeople: true)
            defer { settings.terminate() }
            XCTAssertTrue(settings.buttons["backup.import"].waitForExistence(timeout: 10))
            XCTAssertEqual(settings.switches["settings.remindsOnThisDevice"].exists, offered)
        }
    }

    /// Every cover and sheet that takes or saves a number says whose it is, and says nothing
    /// while it is yours.
    func testWhoseNumberItIsStandsWhereItIsTaken() {
        for (arguments, name, grip) in [(["-showProfile"], "Alex", "15|IMRL|openHand"),
                                        ([], nil as String?, "20|IMRL|halfCrimp")] {
            let app = launch(["-seedRoutine", "-seedHistory", "-seedProfile", "Alex", "-tab", "2",
                              "-expandBenchmarks"] + arguments)
            defer { app.terminate() }
            func check(_ screen: String, file: StaticString = #filePath, line: UInt = #line) {
                let bar = app.navigationBars[screen]
                XCTAssertTrue(bar.waitForExistence(timeout: 10), screen, file: file, line: line)
                let said = bar.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", "Alex"))
                XCTAssertEqual(said.firstMatch.exists, name != nil, screen, file: file, line: line)
                attachScreenshot(app, name: "\(screen) \(name ?? "yours")")
            }
            let edit = app.buttons["maxes.edit.\(grip)"]
            reveal(edit, in: app)
            edit.tap()
            check("Edit maxes")
            app.buttons["maxEdit.cancel"].tap()
            let measure = app.buttons["maxes.measure.\(grip)"].firstMatch
            reveal(measure, in: app)
            measure.tap()
            let begin = app.buttons["max.mode.both"]
            XCTAssertTrue(begin.waitForExistence(timeout: 5))
            begin.tap()
            check("Measure a max")
            let review = app.buttons["max.measure.save"]
            waitFor(review, NSPredicate(format: "isEnabled == true"), timeout: 60)
            review.tap()
            check("Review pulls")
            app.terminate()

            let test = launch(["-tab", "2", "-previewCriticalForceResult"], keepingPeople: true)
            defer { test.terminate() }
            XCTAssertTrue(test.buttons["cf.save"].waitForExistence(timeout: 10))
            XCTAssertEqual(line(beginning: "Alex · ", in: test).exists, name != nil)
        }
    }

    /// A shared routine goes to whoever is on screen, and to nobody else.
    func testALinkOpensForWhoeverIsOnScreen() {
        let link = "getagrip://routine#NY69CsIwFIVfRc6codotqx0UWxQdxSGQ23ihTUNuEKXk3U2Grufn"
            + "O2fFB3qvECbjoVd4MxM0BvPdWfODglAS6OcKFznUBFlHwwB9aBRG9o5i8XEe7n1Jh0U48VJQeJtpPEaeA7JCpCA3ig"
            + "-2hd4qJBMdpX65uLJObbMpJ96U_Mp1XKTQarUrb-pRlqvvaDbeQo9mEsp_"
        let app = launch(["-seedRoutine", "-seedProfile", "Alex", "-showProfile", "-openShareLink", link])
        defer { app.terminate() }
        let add = app.buttons["Add to my routines"]
        XCTAssertTrue(add.waitForExistence(timeout: 20))
        add.tap()
        XCTAssertTrue(routineCard("Max day", in: app).waitForExistence(timeout: 10))
        XCTAssertTrue(line(beginning: "Alex · ", in: app).exists)
        show("Me", in: app)
        XCTAssertTrue(routineCard(yours, in: app).waitForExistence(timeout: 10))
        XCTAssertFalse(routineCard("Max day", in: app).exists)
    }

    /// A real notification, tapped from outside the app with a cover open inside it: the
    /// cover stays, and closing it is what brings you back.
    func testAReminderTapWaitsForTheCoverToClose() {
        let app = launch(["-seedRoutine", "-seedProfile", "Alex", "-showProfile", "-remindIn", "14"])
        defer { app.terminate() }
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let allow = springboard.buttons["Allow"]
        if allow.waitForExistence(timeout: 4) { allow.tap() }
        XCTAssertTrue(line(beginning: "Alex · ", in: app).waitForExistence(timeout: 10))
        app.buttons["today.gauge"].firstMatch.tap()
        let done = app.buttons["gauge.done"]
        XCTAssertTrue(done.waitForExistence(timeout: 5))

        tapReminder(in: app)
        // Several looks' worth of time, and still nobody has moved.
        sleep(3)
        XCTAssertTrue(done.isHittable, "the cover is still up")
        done.tap()
        waitFor(menu(in: app), NSPredicate(format: "value == %@", "Me"), timeout: 10)
        XCTAssertTrue(routineCard(yours, in: app).waitForExistence(timeout: 5))
    }

    /// The tap that must cost nobody their pulls: it arrives while the sheet before a max test
    /// is up, and that sheet closes only to open the test. The test stays until it is left,
    /// and leaving it brings you back on the tab you were on.
    func testAReminderTapNeverTakesAwayAMaxTest() {
        let app = launch(["-seedRoutine", "-seedProfile", "Alex", "-showProfile", "-tab", "2", "-remindIn", "16"])
        defer { app.terminate() }
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let allow = springboard.buttons["Allow"]
        if allow.waitForExistence(timeout: 4) { allow.tap() }
        app.buttons["maxes.measure.15|IMRL|openHand"].firstMatch.tap()
        let begin = app.buttons["max.mode.both"]
        XCTAssertTrue(begin.waitForExistence(timeout: 5))

        tapReminder(in: app)
        XCTAssertTrue(begin.waitForExistence(timeout: 5))
        begin.tap()
        let cancel = app.buttons["max.measure.cancel"]
        XCTAssertTrue(cancel.waitForExistence(timeout: 5))
        sleep(4)
        XCTAssertTrue(cancel.isHittable, "the test is still up")
        attachScreenshot(app, name: "reminder-during-max-test")
        cancel.tap()
        checkBenchmarks(in: app, theirs: false)
        tab("Today", in: app)
        XCTAssertEqual(menu(in: app).value as? String, "Me")
    }

    // MARK: - Steps

    private func launch(_ arguments: [String], folder: String = "ui", keepingPeople: Bool = false,
                        language: String = "en") -> XCUIApplication {
        launchApp(arguments: ["-mockDevice", "-profilesFolder", folder]
                  + (keepingPeople ? [] : ["-resetProfiles"]) + arguments, language: language)
    }

    private func tab(_ name: String, in app: XCUIApplication) {
        let bar = app.tabBars.firstMatch
        // An iPad's tabs are ordinary buttons along the top, and always all there.
        guard bar.exists else { return app.buttons[name].firstMatch.tap() }
        let button = bar.buttons[name].firstMatch
        // Scrolled down, the bar is a pill with one tab in it. Scrolling back brings the rest
        // out, and so does a tap on it where there is too little to scroll.
        for _ in 0..<2 where !button.exists { app.swipeDown() }
        if !button.exists { bar.buttons.firstMatch.tap() }
        button.tap()
    }

    /// Leaves the app, waits for `-remindIn` and comes back through the banner.
    private func tapReminder(in app: XCUIApplication) {
        XCUIDevice.shared.press(.home)
        let banner = XCUIApplication(bundleIdentifier: "com.apple.springboard").descendants(matching: .any)
            .matching(NSPredicate(format: "label CONTAINS %@", "Reminder under test")).firstMatch
        XCTAssertTrue(banner.waitForExistence(timeout: 30))
        banner.tap()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 10))
    }

    private func menu(in app: XCUIApplication) -> XCUIElement { app.buttons["today.profiles"].firstMatch }

    private func show(_ name: String, in app: XCUIApplication) {
        tab("Today", in: app)
        let menu = menu(in: app)
        XCTAssertTrue(menu.waitForExistence(timeout: 10))
        menu.tap()
        let person = app.buttons[name].firstMatch
        XCTAssertTrue(person.waitForExistence(timeout: 5), name)
        person.tap()
        waitFor(menu, NSPredicate(format: "value == %@", name), timeout: 10)
    }

    /// The first key of a new simulator brings up the keyboard's own introduction, which
    /// takes every tap until it is dismissed.
    private func type(_ text: String, in dialog: XCUIElement, of app: XCUIApplication) {
        dialog.textFields.firstMatch.typeText(text)
        let introduction = app.buttons["Continue"].firstMatch
        if introduction.waitForExistence(timeout: 2) { introduction.tap() }
    }

    private func deleteWhoeverIsOnScreen(in app: XCUIApplication) {
        let name = menu(in: app).value as? String ?? ""
        menu(in: app).tap()
        app.buttons["Delete"].firstMatch.tap()
        // The second menu, whose one row is the delete itself, and says whom.
        let delete = app.buttons["Delete \(name)"].firstMatch
        waitFor(delete, NSPredicate(format: "isHittable == true"), timeout: 5)
        delete.tap()
    }

    private func line(beginning text: String, in app: XCUIApplication) -> XCUIElement {
        app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", text)).firstMatch
    }

    private func routineCard(_ name: String, in app: XCUIApplication) -> XCUIElement {
        app.staticTexts.matching(NSPredicate(format: "label == %@", name)).firstMatch
    }

    private func rows(in app: XCUIApplication) -> XCUIElementQuery {
        app.buttons.matching(identifier: "history.session")
    }

    /// The log starts below the month and the trend.
    private func firstRow(in app: XCUIApplication) -> XCUIElement {
        let row = rows(in: app).firstMatch
        for _ in 0..<6 where !(row.exists && row.isHittable) { app.swipeUp(velocity: .fast) }
        XCTAssertTrue(row.isHittable, row.debugDescription)
        return row
    }

    private func sessionCount(_ count: Int, in app: XCUIApplication) -> XCUIElement {
        let line = "\(count) session\(count == 1 ? "" : "s")"
        return app.staticTexts.matching(NSPredicate(format: "label == %@ OR label ENDSWITH %@",
                                                    line, " · " + line)).firstMatch
    }

    /// Answers how many are left.
    private func deleteNewestSession(in app: XCUIApplication) -> Int {
        tab("History", in: app)
        firstRow(in: app).swipeLeft()
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Delete this session")).firstMatch.tap()
        XCTAssertTrue(app.buttons["Undo. Session deleted"].waitForExistence(timeout: 5))
        app.swipeDown(velocity: .fast)
        app.swipeDown(velocity: .fast)
        let line = app.staticTexts.matching(NSPredicate(format: "label MATCHES %@", "(.* · )?[0-9]+ sessions?")).firstMatch
        XCTAssertTrue(line.waitForExistence(timeout: 5))
        let digits = line.label.components(separatedBy: " · ").last?.prefix { $0.isNumber } ?? ""
        return Int(digits) ?? -1
    }

    private func checkHistory(in app: XCUIApplication, theirs: Bool, sessions: Int,
                              openingOne: Bool, round: Int) {
        tab("History", in: app)
        XCTAssertTrue(sessionCount(sessions, in: app).waitForExistence(timeout: 10), "round \(round)")
        XCTAssertTrue(app.buttons["Undo. Session deleted"].exists, "round \(round)")
        let row = firstRow(in: app)
        let labels = rows(in: app).allElementsBoundByIndex.map(\.label)
        XCTAssertFalse(labels.isEmpty, "round \(round)")
        for label in labels {
            XCTAssertEqual(label.contains(self.theirs), theirs, "round \(round): \(label)")
        }
        if openingOne {
            // Left open: the next change of person takes this page away with the tabs.
            row.tap()
            XCTAssertTrue(app.buttons["sessionDetail.export"].waitForExistence(timeout: 5), "round \(round)")
        }
    }

    private func checkBenchmarks(in app: XCUIApplication, theirs: Bool) {
        tab("Benchmarks", in: app)
        let theirCard = element("maxes.card.15|IMRL|openHand", in: app)
        let yourCard = element("maxes.card.20|IMRL|halfCrimp", in: app)
        XCTAssertTrue((theirs ? theirCard : yourCard).waitForExistence(timeout: 10))
        XCTAssertFalse((theirs ? yourCard : theirCard).exists)
    }
}
