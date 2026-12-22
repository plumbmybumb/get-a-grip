// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.store

import org.junit.Test
import run.nuri.getagrip.store.ProfileList.Extra
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull

/// The one settings value that knows who there is. Read by every later version.
class ProfileListTests {
    private val alex = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val sam = UUID.fromString("66666666-7777-8888-9999-000000000000")

    @Test fun theStoredTextIsAFormat() {
        val list = ProfileList(ownName = "Nour", active = sam, extras = listOf(
            Extra(alex, "Alex \"A\" Ü", isDeleted = true), Extra(sam, null)))
        assertEquals(
            """{"active":"$sam","me":"Nour","others":[{"deleted":true,"id":"$alex","name":"Alex \"A\" Ü"},{"id":"$sam"}]}""",
            list.toText().replace(" \"others\"", "\"others\""),
        )
        assertEquals(list, ProfileList.fromText(list.toText()))
        assertEquals(ProfileList(), ProfileList.fromText(ProfileList().toText()))
    }

    /// Nobody is marked by a value that cannot be read, so nobody is deleted by one.
    @Test fun whatCannotBeReadIsNobody() {
        listOf(null, "", "{", "[]", "null", """{"others":4}""", """{"others":[4,{"name":"No id"},{"id":"x"}]}""")
            .forEach { assertEquals(ProfileList(), ProfileList.fromText(it), "$it") }
        val twice = """{"others":[{"id":"$alex","name":"Alex"},{"id":"$alex","deleted":true}],"active":7}"""
        assertEquals(ProfileList(extras = listOf(Extra(alex, "Alex"))), ProfileList.fromText(twice))
    }

    @Test fun aChangeKeepsTheOrder() {
        val list = ProfileList(extras = listOf(Extra(alex, "Alex"), Extra(sam, "Sam")))
        assertEquals(listOf("Al", "Sam"), list.with(Extra(alex, "Al")).extras.map { it.name })
        assertEquals(listOf(sam, alex), ProfileList(extras = listOf(Extra(sam))).with(Extra(alex)).extras.map { it.id })
        assertNull(list.extra(UUID(0, 0)))
    }

    @Test fun onlyAWholeIdNamesADatabase() {
        assertEquals(ProfileID(alex), ProfileID.ofDatabase("getagrip-$alex"))
        listOf("getagrip", "getagrip-$alex-wal", "getagrip-$alex-journal", "getagrip-$alex.lck", "getagrip-",
            "getagrip-1-1-1-1-1", "$alex", "other-$alex", "getagrip-${alex.toString().uppercase()}x")
            .forEach { assertNull(ProfileID.ofDatabase(it), it) }
    }
}
