// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import XCTest

/// A backup from Settings to the last word about it, on the real screens. The file picker is
/// another process with other people's files in it, so `-importBackup` answers in its place.
@MainActor
final class BackupUITests: XCTestCase {
    private static let sample = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        .appending(path: "Fixtures/backup/sample.jsonl")

    func testABackupComesInOnceAndNeverTwice() {
        let app = launch(["-seedProfile", "Alex", "-showProfile", "-importBackup", Self.sample.path])
        defer { app.terminate() }
        open(in: app)
        // Whose it is, who gets it and what is in it, before anything is stored.
        XCTAssertTrue(app.staticTexts["Backup of Zoé & Max 🧗"].waitForExistence(timeout: 5))
        XCTAssertEqual(counts(in: app), "Routines: 2 · Workouts: 2 · Maxes: 2 · Tests: 1")
        XCTAssertEqual(confirm(in: app).label, "Import into Alex")
        XCTAssertTrue(app.buttons["Cancel"].exists)
        confirm(in: app).tap()
        XCTAssertTrue(app.buttons["Done"].waitForExistence(timeout: 10))
        XCTAssertEqual(counts(in: app), "Routines: 2 · Workouts: 2 · Maxes: 2 · Tests: 1")
        XCTAssertFalse(alreadyHere(in: app).exists, "nothing was")
        XCTAssertFalse(app.staticTexts["Reminders are off for the new routines."].exists, "Alex has none")
        XCTAssertFalse(app.buttons["Cancel"].exists)
        app.buttons["Done"].tap()

        // On every screen at once, not at the next launch.
        tab("Today", in: app)
        XCTAssertTrue(app.staticTexts["Daily \"no-hangs\" / é"].firstMatch.waitForExistence(timeout: 5))

        tab("Settings", in: app)
        open(in: app)
        confirm(in: app).tap()
        XCTAssertTrue(app.staticTexts["Already here: 7"].waitForExistence(timeout: 10))
        XCTAssertEqual(counts(in: app), "Routines: 0 · Workouts: 0 · Maxes: 0 · Tests: 0")
    }

    func testCancelStoresNothingAndAStrangeFileIsRefused() {
        let app = launch(["-seedProfile", "Alex", "-showProfile", "-importBackup", Self.sample.path])
        open(in: app)
        XCTAssertTrue(confirm(in: app).waitForExistence(timeout: 5))
        app.buttons["Cancel"].tap()
        open(in: app)
        confirm(in: app).tap()
        XCTAssertTrue(app.buttons["Done"].waitForExistence(timeout: 10))
        XCTAssertFalse(alreadyHere(in: app).exists, "nothing from the first time")
        app.terminate()

        let other = launch(["-seedProfile", "Alex", "-showProfile", "-importBackup", #filePath])
        defer { other.terminate() }
        open(in: other)
        XCTAssertTrue(other.staticTexts["Couldn't read this backup. Nothing was changed."].waitForExistence(timeout: 5))
        XCTAssertFalse(confirm(in: other).exists)
        other.buttons["Close"].tap()
        XCTAssertTrue(other.buttons["backup.import"].waitForExistence(timeout: 5))
    }

    /// The same backup, from an app that knows more and with one routine changed since. Said
    /// while there is still a choice, and only what is true of this file and this person.
    func testWhatAnImportWouldChangeIsSaidBeforeTheConfirm() throws {
        let updates = "Updates routines you have: 1"
        let fromLater = "From a newer Get a Grip. Update the app first to keep everything."
        let synced = "iCloud brings this to your other devices. Import it here only."
        let app = launch(["-seedProfile", "Alex", "-showProfile", "-importBackup", Self.sample.path])
        open(in: app)
        XCTAssertTrue(confirm(in: app).exists)
        for text in [updates, fromLater, synced] { XCTAssertFalse(app.staticTexts[text].exists, text) }
        confirm(in: app).tap()
        XCTAssertTrue(app.buttons["Done"].waitForExistence(timeout: 10))
        app.buttons["Done"].tap()
        reveal(app.staticTexts["One file per profile."], in: app)
        app.terminate()

        let file = FileManager.default.temporaryDirectory.appending(path: "later-\(UUID().uuidString).jsonl")
        defer { try? FileManager.default.removeItem(at: file) }
        try String(contentsOf: Self.sample, encoding: .utf8)
            .replacingOccurrences(of: #""updatedAt":1766213600123"#, with: #""updatedAt":1766213600124,"wobble":1"#)
            .write(to: file, atomically: true, encoding: .utf8)
        let again = launch(["-importBackup", file.path], keepingPeople: true)
        defer { again.terminate() }
        open(in: again)
        XCTAssertTrue(again.staticTexts[updates].waitForExistence(timeout: 10))
        XCTAssertTrue(again.staticTexts[fromLater].exists)
        XCTAssertFalse(again.staticTexts[synced].exists, "Alex is on this phone alone")
        attachScreenshot(again, name: "import-warnings")
        confirm(in: again).tap()
        XCTAssertTrue(again.buttons["Done"].waitForExistence(timeout: 10))
        for text in [updates, fromLater] { XCTAssertFalse(again.staticTexts[text].exists, text) }
    }

    /// A shared routine that arrives while the import is waiting: it may not take the sheet
    /// away, and is there once the sheet has gone.
    func testALinkWaitsUntilTheImportIsOver() throws {
        let app = launch(["-storageMode", "cloud", "-importBackup", Self.sample.path])
        defer { app.terminate() }
        open(in: app)
        XCTAssertEqual(confirm(in: app).label, "Import", "there is nobody else it could be for")
        confirm(in: app).tap()
        let waiting = app.descendants(matching: .any)["Waiting for iCloud…"].firstMatch
        XCTAssertTrue(waiting.waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["iCloud brings this to your other devices. Import it here only."].exists)
        // Held: neither a pull on the sheet nor a tap beside it closes it.
        app.navigationBars["Import a backup"].swipeDown(velocity: .fast)
        XCTAssertTrue(waiting.exists)

        XCUIDevice.shared.system.open(try sharedRoutine())
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Open"]
        if allow.waitForExistence(timeout: 3) { allow.tap() }
        sleep(2)
        XCTAssertTrue(waiting.exists, "the import is still up")
        app.buttons["Cancel"].tap()
        XCTAssertTrue(app.buttons["Add to my routines"].waitForExistence(timeout: 10))
    }

    /// Past twenty cards Today builds them as they come up, and it is the same deck: a swipe
    /// is one routine, and a new one is turned to from wherever it lands.
    func testManyImportedRoutinesPageLikeAFew() throws {
        let lines = try String(contentsOf: Self.sample, encoding: .utf8).split(separator: "\n")
        let routine = try XCTUnwrap(lines.first { $0.contains(#""handModeRaw":"alternateEachRep""#) && $0.contains("sessionsPerDay") })
        var text = lines[0] + "\n"
        for index in 0..<200 {
            text += routine
                .replacingOccurrences(of: "0BACC0DE-0000-4000-8000-000000000001", with: String(format: "0BACC0DE-0000-4000-8000-%012X", 0x2000 + index))
                .replacingOccurrences(of: #""name":"Daily \"no-hangs\" \/ é""#, with: #""name":"Number \#(index)""#) + "\n"
        }
        text += #"{"criticalForce":0,"max":0,"routine":200,"type":"end","workout":0}"# + "\n"
        let file = FileManager.default.temporaryDirectory.appending(path: "many-\(UUID().uuidString).jsonl")
        try text.write(to: file, atomically: true, encoding: .utf8)
        defer { try? FileManager.default.removeItem(at: file) }

        let app = launch(["-seedProfile", "Alex", "-showProfile", "-importBackup", file.path])
        defer { app.terminate() }
        open(in: app)
        confirm(in: app).tap()
        XCTAssertTrue(app.buttons["Done"].waitForExistence(timeout: 30))
        XCTAssertEqual(counts(in: app), "Routines: 200 · Workouts: 0 · Maxes: 0 · Tests: 0")
        app.buttons["Done"].tap()
        tab("Today", in: app)
        let isInFront = NSPredicate { card, _ in
            guard let card = card as? XCUIElement, card.exists else { return false }
            return card.frame.minX >= 0 && card.frame.midX < app.frame.midX
        }
        // The one the day calls for is spoken with "Up next." after its name.
        func card(_ name: String) -> XCUIElement {
            app.staticTexts.matching(NSPredicate(format: "label IN %@", [name, "\(name). Up next."])).firstMatch
        }
        for name in ["Alex's routine", "Number 0", "Number 1"] {
            waitFor(card(name), isInFront, timeout: 10)
            if name != "Number 1" { card(name).swipeLeft() }
        }
        attachScreenshot(app, name: "many-routines")

        XCUIDevice.shared.system.open(try sharedRoutine())
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Open"]
        if allow.waitForExistence(timeout: 3) { allow.tap() }
        let add = app.buttons["Add to my routines"]
        XCTAssertTrue(add.waitForExistence(timeout: 10))
        add.tap()
        waitFor(card("Daily no-hangs"), isInFront, timeout: 10)
        attachScreenshot(app, name: "many-routines-new")
    }

    /// The phone dies while the rows go in. Afterwards all of them are there or none.
    func testAKilledImportLeavesNothingHalfDone() throws {
        let file = try big(1_500)
        defer { try? FileManager.default.removeItem(at: file) }
        let app = launch(["-seedProfile", "Alex", "-showProfile", "-importBackup", file.path, "-killDuringImport", "400"])
        open(in: app)
        confirm(in: app, after: 60).tap()
        XCTAssertTrue(app.wait(for: .notRunning, timeout: 30))

        let again = launch(["-importBackup", file.path], keepingPeople: true)
        defer { again.terminate() }
        open(in: again)
        confirm(in: again, after: 60).tap()
        XCTAssertTrue(again.buttons["Done"].waitForExistence(timeout: 60))
        if alreadyHere(in: again).exists {
            XCTAssertEqual(alreadyHere(in: again).label, "Already here: 1,500")
            XCTAssertEqual(counts(in: again), "Routines: 0 · Workouts: 0 · Maxes: 0 · Tests: 0")
        } else {
            XCTAssertEqual(counts(in: again), "Routines: 0 · Workouts: 1,500 · Maxes: 0 · Tests: 0")
        }
    }

    // MARK: - Steps

    private func launch(_ arguments: [String], keepingPeople: Bool = false) -> XCUIApplication {
        launchApp(arguments: ["-mockDevice", "-profilesFolder", "backup-ui", "-tab", "3"]
                  + (keepingPeople ? [] : ["-resetProfiles"]) + arguments)
    }

    private func tab(_ name: String, in app: XCUIApplication) {
        let button = app.tabBars.firstMatch.buttons[name].firstMatch
        // Scrolled down, the bar is a pill with one tab in it.
        if !button.exists { app.swipeDown() }
        button.tap()
    }

    private func open(in app: XCUIApplication) {
        let row = app.buttons["backup.import"]
        // A session another suite left on this simulator is offered first.
        let leftover = app.buttons["Discard"]
        if row.waitForExistence(timeout: 5), leftover.exists { leftover.tap() }
        reveal(row, in: app)
        row.tap()
    }

    private func confirm(in app: XCUIApplication, after seconds: TimeInterval = 10) -> XCUIElement {
        let button = app.buttons["backup.confirm"]
        _ = button.waitForExistence(timeout: seconds)
        return button
    }

    private func counts(in app: XCUIApplication) -> String { app.staticTexts["backup.counts"].label }

    private func alreadyHere(in app: XCUIApplication) -> XCUIElement {
        app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Already here")).firstMatch
    }

    /// The sample's first workout `count` times over.
    private func big(_ count: Int) throws -> URL {
        let lines = try String(contentsOf: Self.sample, encoding: .utf8).split(separator: "\n")
        let workout = try XCTUnwrap(lines.first { $0.contains("0BACC0DE-0000-4000-8000-000000000011") })
        var text = lines[0] + "\n"
        for index in 0..<count {
            let id = String(format: "0BACC0DE-0000-4000-8000-%012X", 0x1000 + index)
            text += workout.replacingOccurrences(of: "0BACC0DE-0000-4000-8000-000000000011", with: id) + "\n"
        }
        text += #"{"criticalForce":0,"max":0,"routine":0,"type":"end","workout":\#(count)}"# + "\n"
        let file = FileManager.default.temporaryDirectory.appending(path: "big-\(UUID().uuidString).jsonl")
        try text.write(to: file, atomically: true, encoding: .utf8)
        return file
    }

    /// A routine as another phone would share it.
    private func sharedRoutine() throws -> URL {
        struct Link: Decodable { let url: URL }
        let file = Self.sample.deletingLastPathComponent().appending(path: "../share/urls.json")
        return try XCTUnwrap(JSONDecoder().decode([Link].self, from: Data(contentsOf: file)).first).url
    }
}
