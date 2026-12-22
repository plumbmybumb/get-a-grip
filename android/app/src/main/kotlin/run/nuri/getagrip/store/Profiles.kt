// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.store

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import run.nuri.getagrip.data.GetAGripDatabase
import run.nuri.getagrip.engine.L10n
import run.nuri.getagrip.engine.RoutineDraft
import run.nuri.getagrip.engine.RoutineShare
import run.nuri.getagrip.runner.FinishedSessionDraftStore
import run.nuri.getagrip.ui.history.ShareCache
import java.io.File
import java.util.UUID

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
    private val undoWindowMillis: Long = TemplateStore.defaultUndoWindowMillis,
) {
    private val context = context.applicationContext

    private val open = LinkedHashMap<ProfileID, ProfileWorld>()

    val own: ProfileWorld get() = world(ProfileID.own)

    private var shown: ProfileWorld? by mutableStateOf(null)

    /// Whose training is on screen.
    val active: ProfileWorld get() = shown ?: own

    /// Held for as long as who is on screen, or who there is, is being changed.
    private val switching = Mutex()

    /// The app closed on somebody else, and they have not been read yet. Nothing is drawn
    /// meanwhile: neither their screen empty, nor yours in its place.
    var isOpening: Boolean by mutableStateOf(false)
        private set

    /// What a change of person ran into, for the root to say. Null once read.
    var problem: Problem? by mutableStateOf(null)

    enum class Problem { couldNotOpen, couldNotSave }

    // MARK: - Who there is

    /// Extras whose database is on disk, whatever the settings file knows about them.
    private var found: List<UUID> by mutableStateOf(emptyList())

    /// You first, then everybody else in the order they were added. A database the settings
    /// file has no entry for is still somebody's training, and is listed like the rest.
    val people: List<ProfileID>
        get() {
            val extras = settings.profileList.extras
            val unknown = found.filter { id -> extras.none { it.id == id } }
            return listOf(ProfileID.own) + (extras.filterNot { it.isDeleted }.map { it.id } + unknown).map(::ProfileID)
        }

    /// The name somebody was given; null for you until you rename yourself.
    fun givenName(id: ProfileID): String? {
        val extra = id.extra ?: return settings.profileList.ownName
        return settings.profileList.extra(extra)?.name
    }

    fun name(id: ProfileID): String = givenName(id) ?: L10n.tr(if (id.isOwn) "Me" else "Profile")

    /// Kept, and chosen as the one to open on, in one write. Null when it did not land, and
    /// then there is nobody new. `show` puts them on screen.
    suspend fun add(name: String): ProfileID? = outliving {
        switching.withLock {
            val id = UUID.randomUUID()
            val list = settings.profileList
            val added = list.with(ProfileList.Extra(id, RoutineShare.sanitizedName(name))).copy(active = id)
            if (settings.setProfileList(added)) ProfileID(id) else null
        }
    }

    suspend fun rename(id: ProfileID, name: String): Boolean = outliving {
        switching.withLock {
            val list = settings.profileList
            val clean = RoutineShare.sanitizedName(name)
            settings.setProfileList(
                if (id.extra == null) list.copy(ownName = clean)
                else list.with((list.extra(id.extra) ?: ProfileList.Extra(id.extra)).copy(name = clean)),
            )
        }
    }

    // MARK: - Who is on screen

    /// The start of a run: whoever was deleted in the last one goes, then whoever was on
    /// screen last comes back. Before anybody else's database is opened, and only for people
    /// who carry the mark.
    ///
    /// Somebody who cannot be opened leaves YOU on screen and stays the one to open on, so
    /// the next launch tries them again.
    suspend fun start() {
        val list = settings.profileList
        val last = list.active?.takeUnless { asksForYou }?.let(::ProfileID)
        if (last != null || list.extras.any { it.isDeleted }) {
            switching.withLock {
                isOpening = last != null
                try {
                    finishDeleting()
                    if (last != null && isKnown(last)) bring(last) { true }
                } finally {
                    isOpening = false
                }
            }
        }
        found = withContext(Dispatchers.IO) {
            context.databaseList().mapNotNull { ProfileID.ofDatabase(it)?.extra }.sorted()
        }
    }

    /// Returns once nobody is on their way on or off the screen.
    suspend fun settled() = switching.withLock { }

    /// Puts somebody on screen.
    ///
    /// They are read before they are shown, so nobody sees another person's day, or an empty
    /// one, for a frame. The outgoing store finishes what it was writing first: its screens
    /// go away with the switch, and a write they started would go with them.
    ///
    /// False when nobody changed: their database could not be read (`problem` says so), or
    /// something is up that a change of person would close, or hand to the wrong one.
    /// `isFree` is asked at the very last moment, because a workout may have started while
    /// this was reading.
    suspend fun show(id: ProfileID, isFree: () -> Boolean = { true }): Boolean = outliving {
        switching.withLock {
            if (active.id != id) {
                bring(id, isFree)
            } else {
                if (id.isOwn) asksForYou = false
                openOnNext(id)
                true
            }
        }
    }

    private suspend fun bring(id: ProfileID, isFree: () -> Boolean): Boolean {
        val incoming = world(id)
        // Yours is shown whatever its read said: there is nobody else to fall back on, and
        // the store keeps its last good answer.
        if (!incoming.templates.syncDerived() && !id.isOwn) {
            problem = Problem.couldNotOpen
            return false
        }
        if (!isOpening) active.gateway.settle()
        if (!isFree()) return false
        incoming.historyFeed.refreshIfStale()
        shown = incoming
        if (id.isOwn) asksForYou = false
        openOnNext(id)
        return true
    }

    /// A write that fails costs the next launch its place, nothing else.
    private suspend fun openOnNext(id: ProfileID) {
        val list = settings.profileList
        if (list.active != id.extra) settings.setProfileList(list.copy(active = id.extra))
    }

    /// **You are wanted on screen as soon as nothing is up**: a reminder was tapped, and
    /// reminders are always yours, or somebody was deleted with their workout still running.
    /// The root answers, because only it can see what is up.
    var asksForYou: Boolean by mutableStateOf(false)
        private set

    fun askForYou() {
        asksForYou = true
    }

    /// The rest of a change happens on the stores' own scope: the screen that asked for it
    /// goes away halfway through, and must not take the other half with it.
    private suspend fun <T> outliving(work: suspend () -> T): T = scope.async { work() }.await()

    // MARK: - Starting from somebody else's routines

    data class RoutineSource(val id: ProfileID, val name: String, val routines: List<RoutineDraft>)

    /// Somebody besides whoever is on screen.
    val hasOthers: Boolean get() = people.any { it != active.id }

    /// Everybody else's routines, for whoever is on screen to copy. It opens everybody, so
    /// only a tap asks. Somebody with none is left out, and so is somebody who cannot be
    /// read: nobody asked for them.
    suspend fun routinesToCopy(): List<RoutineSource> =
        people.filter { it != active.id }.mapNotNull { id ->
            val routines = world(id).gateway.allRoutines().orEmpty().map { it.draft }
            if (routines.isEmpty()) null else RoutineSource(id, name(id), routines)
        }

    // MARK: - Deleting somebody
    //
    // The mark is what deletes. Written first and awaited: killed before it, nothing has
    // happened; killed after it, the offer to undo is gone and the next launch does the rest.
    // Never sooner, because an open database is not released while the app runs.

    /// Who the Undo bar offers to bring back.
    var lastDeleted: ProfileID? by mutableStateOf(null)
        private set

    private var undoExpiry: Job? = null

    /// Never you: yours has no id to mark.
    suspend fun delete(id: ProfileID, isFree: () -> Boolean = { true }): Boolean = outliving {
        switching.withLock {
            val extra = id.extra ?: return@withLock false
            val list = settings.profileList
            val marked = (list.extra(extra) ?: ProfileList.Extra(extra)).copy(isDeleted = true)
            if (!settings.setProfileList(list.with(marked).copy(active = list.active.takeIf { it != extra }))) {
                problem = Problem.couldNotSave
                return@withLock false
            }
            if (active.id == id && !bring(ProfileID.own, isFree)) askForYou()
            offerUndo(id)
            true
        }
    }

    /// Back as they were, on screen included.
    suspend fun undoDelete(isFree: () -> Boolean = { true }) = outliving {
        switching.withLock {
            val id = lastDeleted ?: return@withLock
            val list = settings.profileList
            val marked = id.extra?.let(list::extra) ?: return@withLock
            dismissUndo()
            if (!settings.setProfileList(list.with(marked.copy(isDeleted = false)).copy(active = marked.id))) {
                problem = Problem.couldNotSave
                offerUndo(id)
                return@withLock
            }
            if (active.id == id) asksForYou = false else bring(id, isFree)
        }
    }

    fun dismissUndo() {
        undoExpiry?.cancel()
        undoExpiry = null
        lastDeleted = null
    }

    private fun offerUndo(id: ProfileID) {
        undoExpiry?.cancel()
        lastDeleted = id
        undoExpiry = scope.launch {
            delay(undoWindowMillis)
            dismissUndo()
        }
    }

    /// **Only marked people, and only what carries their id.** Their names and settings go
    /// last: killed halfway, the mark is still there and the next launch starts over.
    private suspend fun finishDeleting() {
        val list = settings.profileList
        val marked = list.extras.filter { it.isDeleted }.map { ProfileID(it.id) }
        if (marked.isEmpty()) return
        val gone = withContext(Dispatchers.IO) {
            // Any of what was last shared may be theirs.
            ShareCache.purge(ShareCache.directory(context))
            marked.filter { id ->
                context.deleteDatabase(id.databaseName)
                drafts(id).clear()
                !context.getDatabasePath(id.databaseName).exists()
            }
        }
        settings.setProfileList(list.copy(extras = list.extras.filterNot { ProfileID(it.id) in gone }), forgetting = gone)
    }

    private fun isKnown(id: ProfileID): Boolean =
        id.extra?.let(settings.profileList::extra) != null || context.getDatabasePath(id.databaseName).exists()

    // MARK: - Backups
    //
    // Both belong to whoever is on screen now, for as long as they take.

    fun importBackup(from: Uri) =
        BackupImport(context, from, active, name(active.id).takeIf { people.size > 1 }, scope,
            isYours = active.id.isOwn && givenName(active.id) == null)

    fun exportBackup(to: Uri) = BackupExport(context, to, active, givenName(active.id), scope)

    // MARK: - Their stores

    /// **Every open store, not the one on screen**: yours replans tomorrow's reminders from
    /// this, and somebody left open yesterday must not come back to yesterday's count. The
    /// caller refreshes the clock first — see `TemplateStore.refreshIfDayChanged`.
    suspend fun refreshIfDayChanged() {
        open.values.toList().forEach { it.templates.refreshIfDayChanged() }
    }

    private fun world(id: ProfileID): ProfileWorld = open.getOrPut(id) { build(id) }

    /// The one place anybody's world is made, yours included.
    private fun build(id: ProfileID): ProfileWorld {
        val database = GetAGripDatabase.open(context, id.databaseName, keepsDamagedFile = !id.isOwn)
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
            sessionDrafts = drafts(id),
        )
    }

    private fun drafts(id: ProfileID) = FinishedSessionDraftStore(File(context.filesDir, id.sessionDraftFileName))
}
