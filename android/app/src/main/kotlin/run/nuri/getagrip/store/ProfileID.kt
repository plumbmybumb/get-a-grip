// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.store

import run.nuri.getagrip.data.GetAGripDatabase
import run.nuri.getagrip.runner.FinishedSessionDraftStore
import java.util.UUID

/// **Whose training this is**, and what that person's things are called on disk.
///
/// Your own profile has no id. Its database, settings keys and unsaved-session file keep
/// the exact names every version so far has used, so nothing moves when a second person is
/// added. Everybody else's carry their id.
///
/// These names are a STORAGE FORMAT: changing one loses somebody's training.
data class ProfileID(
    /// Null for your own.
    val extra: UUID?,
) {
    val isOwn: Boolean get() = extra == null

    val databaseName: String get() = extra?.let { "${GetAGripDatabase.NAME}-$it" } ?: GetAGripDatabase.NAME

    /// One of `PersonSettings`' keys, as this person's is stored.
    fun settingsKey(name: String): String = extra?.let { "$name.$it" } ?: name

    val sessionDraftFileName: String
        get() = extra?.let { FinishedSessionDraftStore.FILE_NAME.replace(".json", "-$it.json") }
            ?: FinishedSessionDraftStore.FILE_NAME

    /// Names this person's saved screen state, in a Bundle.
    val stateKey: String get() = extra?.toString() ?: "own"

    companion object {
        val own = ProfileID(null)

        /// Whose database a file name is: an extra's, or null for yours, for SQLite's side
        /// files and for anything else in the folder.
        fun ofDatabase(name: String): ProfileID? = name.removePrefix("${GetAGripDatabase.NAME}-")
            .takeIf { it != name }
            ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            ?.let(::ProfileID)
            ?.takeIf { it.databaseName == name }
    }
}
