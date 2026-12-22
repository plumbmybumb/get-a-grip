// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import org.junit.Test
import run.nuri.getagrip.ui.history.exportFileName
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ExportFileNameTests {
    @Test fun yoursKeepTheNamesTheyAlwaysHad() {
        listOf("get-a-grip-training-recent-summary.csv", "get-a-grip-5-weeks.png")
            .forEach { assertEquals(it, exportFileName(it, null)) }
    }

    @Test fun anExtrasCarryTheirName() {
        assertEquals("get-a-grip-Alex-training-recent-summary.csv",
            exportFileName("get-a-grip-training-recent-summary.csv", "Alex"))
        assertEquals("get-a-grip-Alex-5-weeks.png", exportFileName("get-a-grip-5-weeks.png", "Alex"))
        assertEquals("get-a-grip-Zoé-Müller-5-weeks.png", exportFileName("get-a-grip-5-weeks.png", "Zoé Müller"))
        assertEquals("get-a-grip-たろう-5-weeks.png", exportFileName("get-a-grip-5-weeks.png", "たろう"))
        // Marks written after their letter stay with it.
        assertEquals("get-a-grip-नूरी-5-weeks.png", exportFileName("get-a-grip-5-weeks.png", "नूरी"))
    }

    @Test fun aNameIsNeverAPath() {
        listOf("../../databases/getagrip" to "databases-getagrip", "a/b\\c:d" to "a-b-c-d", ".hidden." to "hidden",
            "Sam (cousin) & co" to "Sam-cousin-co", "$1 \$x" to "1-x").forEach { (name, expected) ->
            assertEquals("get-a-grip-$expected-5-weeks.png", exportFileName("get-a-grip-5-weeks.png", name))
        }
        // Nothing in it a file can be called.
        listOf("///", "🙂", " ").forEach {
            assertEquals("get-a-grip-Profile-5-weeks.png", exportFileName("get-a-grip-5-weeks.png", it))
        }
    }

    @Test fun theLongestNameStillMakesAFile() {
        listOf("x", "é", "あ", "𝒜").forEach { letter ->
            val name = exportFileName("get-a-grip-workout-2026-12-21-summary.csv", letter.repeat(60))
            assertTrue(name.toByteArray().size <= 200, name)
            assertTrue(name.endsWith("-workout-2026-12-21-summary.csv"))
            assertTrue('\uFFFD' !in name)
            assertEquals(name, File("/x", name).name)
        }
    }
}
