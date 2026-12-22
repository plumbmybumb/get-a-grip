// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import run.nuri.getagrip.data.GetAGripDatabase
import run.nuri.getagrip.engine.BackupFields
import run.nuri.getagrip.engine.BackupRow
import java.io.File
import kotlin.test.assertEquals

/// A stored column the backup does not carry is data somebody loses on the way to a new phone.
/// `BackupColumnsTests.swift` holds the iPhone's models to the same fields.
class BackupColumnsTests {
    @Test
    fun everyStoredColumnIsInTheBackup() {
        val schemas = File("schemas/${GetAGripDatabase::class.java.name}").listFiles()!!
        val latest = schemas.maxBy { it.nameWithoutExtension.toInt() }
        val stored = Json.parseToJsonElement(latest.readText()).jsonObject.getValue("database").jsonObject
            .getValue("entities").jsonArray.map { it.jsonObject }.associate { entity ->
                entity.getValue("tableName").jsonPrimitive.content to
                    entity.getValue("fields").jsonArray.map { it.jsonObject.getValue("columnName").jsonPrimitive.content }.toSet()
            }
        val backedUp = mapOf(
            "SessionTemplate" to BackupRow.Kind.routine, "WorkoutLog" to BackupRow.Kind.workout,
            "MaxRecord" to BackupRow.Kind.max, "CriticalForceRecord" to BackupRow.Kind.criticalForce,
        ).mapValues { (_, kind) -> BackupFields.of(kind).map { it.name }.toSet() - "type" }
        assertEquals(stored, backedUp)
    }
}
