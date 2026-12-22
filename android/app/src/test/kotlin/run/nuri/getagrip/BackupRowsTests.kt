// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip

import org.junit.Test
import run.nuri.getagrip.data.CriticalForceRecordEntity
import run.nuri.getagrip.data.MaxRecordEntity
import run.nuri.getagrip.data.SessionTemplateEntity
import run.nuri.getagrip.data.WorkoutLogEntity
import run.nuri.getagrip.data.forBackup
import run.nuri.getagrip.data.toEntity
import java.time.Instant
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/// Every column a row is stored in reaches the backup and comes back: a new one the copies in
/// `BackupRows.kt` forget is found here. `BackupColumnsTests` asks the same of the file.
class BackupRowsTests {
    /// A row with something in every column, no two of one kind alike. Two switches can only
    /// differ or agree, so each has a turn at being the only one on.
    private inline fun <reified Entity : Any> filled(isOn: Int = -1): Entity {
        val maker = Entity::class.java.constructors.filterNot { it.isSynthetic }.maxBy { it.parameterCount }
        val values = maker.parameterTypes.mapIndexed { index, type ->
            when (type) {
                UUID::class.java -> UUID(1, index.toLong())
                Instant::class.java -> Instant.ofEpochMilli(1_766_300_000_000 + index)
                String::class.java -> "column $index"
                ByteArray::class.java -> byteArrayOf(index.toByte(), 1)
                Int::class.javaPrimitiveType, Int::class.javaObjectType -> 100 + index
                Double::class.javaPrimitiveType, Double::class.javaObjectType -> index + 0.25
                Boolean::class.javaPrimitiveType -> index == isOn
                else -> error("a column of type $type")
            }
        }
        return maker.newInstance(*values.toTypedArray()) as Entity
    }

    private inline fun <reified Entity : Any> switches(): List<Int> =
        Entity::class.java.constructors.filterNot { it.isSynthetic }.maxBy { it.parameterCount }
            .parameterTypes.withIndex().filter { it.value == Boolean::class.javaPrimitiveType }.map { it.index }

    /// What an object holds, by name.
    private fun columns(row: Any): Map<String, Any?> = row.javaClass.declaredFields
        .filterNot { it.isSynthetic || java.lang.reflect.Modifier.isStatic(it.modifiers) }
        .associate { field ->
            field.isAccessible = true
            field.name to field.get(row).let { if (it is ByteArray) it.toList() else it }
        }

    @Test fun aRoutineGoesOutAndComesBackWhole() {
        for (isOn in switches<SessionTemplateEntity>() + -1) {
            val stored = filled<SessionTemplateEntity>(isOn)
            assertEquals(columns(stored), columns(stored.forBackup()))
            assertEquals(stored, stored.forBackup().toEntity(stored.sortIndex, stored.remindersEnabled))
        }
    }

    @Test fun aRoutinesPlaceAndSwitchAreNotTheFiles() {
        val stored = filled<SessionTemplateEntity>()
        assertEquals(stored.copy(sortIndex = 3, remindersEnabled = true), stored.forBackup().toEntity(3, true))
        assertEquals("Daily no-hangs", stored.copy(name = "").forBackup().toEntity(0, false).name)
    }

    @Test fun aWorkoutGoesOutAndComesBackWhole() {
        val stored = filled<WorkoutLogEntity>()
        assertEquals(columns(stored), columns(stored.forBackup()))
        assertEquals(stored, stored.forBackup().toEntity())
    }

    @Test fun aMaxGoesOutAndComesBackWhole() {
        val stored = filled<MaxRecordEntity>()
        assertEquals(columns(stored), columns(stored.forBackup()))
        assertEquals(stored, stored.forBackup().toEntity())
    }

    @Test fun aCriticalForceTestGoesOutAndComesBackWhole() {
        val stored = filled<CriticalForceRecordEntity>()
        assertEquals(columns(stored), columns(stored.forBackup()))
        assertEquals(columns(stored), columns(stored.forBackup().toEntity()))
        assertContentEquals(stored.traceData, stored.forBackup().toEntity().traceData)
    }
}
