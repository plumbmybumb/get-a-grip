// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftData
import XCTest
@testable import Doigt

/// A stored column the backup does not carry is data somebody loses on the way to a new phone.
/// `BackupColumnsTests.kt` holds Android's tables to the same fields.
final class BackupColumnsTests: XCTestCase {
    func testEveryStoredColumnIsInTheBackup() throws {
        let models: [(any PersistentModel.Type, BackupRow.Kind)] = [
            (SessionTemplate.self, .routine), (WorkoutLog.self, .workout),
            (MaxRecord.self, .max), (CriticalForceRecord.self, .criticalForce),
        ]
        let schema = ProfileStorage.schema
        XCTAssertEqual(schema.entities.count, models.count, "a stored model the backup has never heard of")
        for (model, kind) in models {
            let entity = try XCTUnwrap(schema.entity(for: model), "\(model)")
            XCTAssertEqual(Set(entity.storedProperties.map(\.name)).union(["type"]), Set(kind.fields.map(\.name)), "\(model)")
        }
    }
}
