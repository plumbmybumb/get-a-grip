// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.store

import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import run.nuri.getagrip.data.GetAGripDatabase
import run.nuri.getagrip.runner.FinishedSessionDraftStore
import java.io.File

/// One person's training, whole: their database and everything that reads or writes it.
/// Nothing in here is shared with anybody else.
@Stable
class ProfileWorld internal constructor(
    val id: ProfileID,
    val database: GetAGripDatabase,
    /// The ONE door to Room. Store writes and feed reads share its serial lane, so a read
    /// can never overtake a write.
    internal val gateway: StoreGateway,
    val settings: RoutineSettings,

    /// The hub.
    val templates: TemplateStore,

    /// The read side for whole tables (History, Maxes) — the `@Query` twin.
    val historyFeed: HistoryFeed,

    /// The one finished-but-unsaved session, if any — see `FinishedSessionDraft`.
    val sessionDrafts: FinishedSessionDraftStore,
)

/// Everybody who trains on this phone, and whose training is on screen.
///
/// Held for the PROCESS's life, so a rotation neither rebuilds a world nor drops its undo
/// offer. Your own is open from launch to the end whoever is on screen, because your
/// reminders are planned from it; anybody else's opens when first shown and is never
/// released either — a screen may still be reading it.
///
/// Main thread only, like the stores it holds.
@Stable
class Profiles(
    context: Context,
    private val clock: DayClock,
    private val settings: SettingsStore,
    /// What talks to `AlarmManager`. Yours is the only store that receives it.
    private val reminders: AlarmScheduler,
    private val scope: CoroutineScope,
) {
    private val context = context.applicationContext

    private val open = LinkedHashMap<ProfileID, ProfileWorld>()

    val own: ProfileWorld get() = world(ProfileID.own)

    private var shown: ProfileWorld? by mutableStateOf(null)

    /// Whose training is on screen.
    val active: ProfileWorld get() = shown ?: own

    private val switching = Mutex()

    /// Puts somebody on screen.
    ///
    /// The outgoing store finishes what it was writing first: its screens go away with the
    /// switch, and a write they started would go with them. The incoming one is read before
    /// it is shown, so nobody sees another person's day, or an empty one, for a frame.
    ///
    /// False when their database could not be read. Whoever was on screen stays there.
    suspend fun show(id: ProfileID): Boolean = switching.withLock {
        val outgoing = active
        if (outgoing.id == id) return true
        outgoing.gateway.settle()
        val incoming = world(id)
        if (!incoming.templates.syncDerived()) return false
        incoming.historyFeed.refreshIfStale()
        shown = incoming
        true
    }

    /// **Every open store, not the one on screen**: yours replans tomorrow's reminders from
    /// this, and somebody left open yesterday must not come back to yesterday's count. The
    /// caller refreshes the clock first — see `TemplateStore.refreshIfDayChanged`.
    suspend fun refreshIfDayChanged() {
        open.values.toList().forEach { it.templates.refreshIfDayChanged() }
    }

    private fun world(id: ProfileID): ProfileWorld = open.getOrPut(id) { build(id) }

    /// The one place anybody's world is made, yours included.
    private fun build(id: ProfileID): ProfileWorld {
        val database = GetAGripDatabase.open(context, id.databaseName)
        val gateway = RoomStoreGateway(database)
        val values = settings.forProfile(id)
        val templates = TemplateStore(
            gateway = gateway,
            clock = clock,
            settings = values,
            scheduler = if (id.isOwn) reminders else null,
            scope = scope,
            storageMode = StorageMode.localOnly,
        )
        return ProfileWorld(
            id = id,
            database = database,
            gateway = gateway,
            settings = values,
            templates = templates,
            historyFeed = HistoryFeed(gateway.asHistorySource(), scope, revision = { gateway.writeRevision }),
            sessionDrafts = FinishedSessionDraftStore(File(context.filesDir, id.sessionDraftFileName)),
        )
    }
}
