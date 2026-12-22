// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.store

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import run.nuri.getagrip.engine.BlobCodec
import run.nuri.getagrip.engine.JsonRead
import java.util.UUID

/// **What the settings file knows about people**: their names, who is being deleted, and who
/// was on screen last. ONE value under one key, so the three always change together — a
/// deleted person can never be the one the app opens on.
///
/// Their training is not in it, and it does not decide who exists: a database with no entry
/// here is still somebody's (see `Profiles.people`).
data class ProfileList(
    /// Null until you rename yourself: "Me" is then drawn in the phone's language.
    val ownName: String? = null,
    /// In the order they were added.
    val extras: List<Extra> = emptyList(),
    /// Whom to open on. Null is you.
    val active: UUID? = null,
) {
    data class Extra(
        val id: UUID,
        /// Null only for somebody found on disk without a name.
        val name: String? = null,
        /// Deleted, and still on disk until the next launch.
        val isDeleted: Boolean = false,
    )

    fun extra(id: UUID): Extra? = extras.firstOrNull { it.id == id }

    /// `changed` in its old place, or at the end when there was none.
    fun with(changed: Extra): ProfileList = copy(
        extras = if (extra(changed.id) == null) extras + changed
            else extras.map { if (it.id == changed.id) changed else it },
    )

    /// These names are a STORAGE FORMAT.
    fun toText(): String = BlobCodec.write(JsonObject(buildMap<String, JsonElement> {
        ownName?.let { put("me", JsonPrimitive(it)) }
        active?.let { put("active", JsonPrimitive(it.toString())) }
        put("others", JsonArray(extras.map { extra ->
            JsonObject(buildMap<String, JsonElement> {
                put("id", JsonPrimitive(extra.id.toString()))
                extra.name?.let { put("name", JsonPrimitive(it)) }
                if (extra.isDeleted) put("deleted", JsonPrimitive(true))
            })
        }))
    }))

    companion object {
        /// Text nobody can read is nobody known: their databases still show, without names,
        /// and nobody is marked.
        fun fromText(text: String?): ProfileList {
            val o = text?.let { JsonRead.obj(BlobCodec.parse(it)) } ?: return ProfileList()
            return ProfileList(
                ownName = JsonRead.string(o["me"]),
                extras = JsonRead.array(o["others"]).orEmpty().mapNotNull { element ->
                    val entry = JsonRead.obj(element) ?: return@mapNotNull null
                    Extra(
                        id = uuid(entry["id"]) ?: return@mapNotNull null,
                        name = JsonRead.string(entry["name"]),
                        isDeleted = JsonRead.bool(entry["deleted"]) ?: false,
                    )
                }.distinctBy { it.id },
                active = uuid(o["active"]),
            )
        }

        private fun uuid(element: JsonElement?): UUID? =
            JsonRead.string(element)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
    }
}
