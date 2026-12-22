// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.store

import android.content.Context
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalWithComputedDefaultOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import run.nuri.getagrip.engine.GaugeKind
import run.nuri.getagrip.runner.CueSoundLevel
import run.nuri.getagrip.runner.SessionVibration
import java.util.UUID
import run.nuri.getagrip.ui.units.WeightUnit
import run.nuri.getagrip.ui.units.WeightUnits

/// Which gauge the app is driving. Its own interface because `DeviceStore.init` chooses its
/// client from it, so it must be available synchronously — see `SettingsStore`.
interface GaugeKindStore {
    fun load(): GaugeKind
    fun save(kind: GaugeKind)
}

/// **One person's own values.** Yours are stored under the keys every version has used,
/// everybody else's under the same keys with their id — see `ProfileID.settingsKey`.
///
/// TRANSLATION NOTE: `val` plus `setX(…)` rather than `var`, which would force a public
/// setter; every write must go through the one cached-then-persisted door.
@Stable
interface PersonSettings {
    /// Rung 2 of Today's selection rule: the routine started today on THIS device.
    val lastStartedRoutineID: UUID?

    /// `DayStamp.raw` of the day `lastStartedRoutineID` was written, so the suggestion
    /// expires at midnight. 0 is 1970-01-01, never today, so a fresh install suggests
    /// nothing.
    val lastStartedDayRaw: Int

    /// A debounced rescue copy of an in-progress draft — create/first-run only, cleared on
    /// BOTH Save and Cancel. Restoring a stale draft into an EDIT could overwrite a merge
    /// the user never saw.
    ///
    /// TRANSLATION NOTE: `Data?` on iOS; a String here because `BlobCodec` produces JSON
    /// TEXT and DataStore has no byte-array type.
    val draftStash: String?

    /// Body weight in kilograms, asked once, the first time a critical force test runs,
    /// and changed from then on only in Settings. It is what "% of body weight" divides
    /// by, the strongest published predictor of sport grade (Giles 2021). Every test
    /// freezes its own copy, so changing this later never rewrites an old result.
    /// Device-local like the rest of this store; the frozen copies are what persist.
    val bodyWeightKg: Double?

    fun setLastStartedRoutineID(value: UUID?)
    fun setLastStartedDayRaw(value: Int)
    fun setDraftStash(value: String?)

    /// null removes it. A non-positive or non-finite value is no weight at all.
    fun setBodyWeightKg(value: Double?)
}

/// What this DEVICE has already asked or done, whoever is training on it.
interface DeviceFlags {
    /// One-shot: the permission ask happens once, on the first Save with reminders on.
    /// Never at launch, never gating anything.
    val didAskNotificationPermission: Boolean

    /// What the answer WAS: `didAskNotificationPermission` says the dialog was raised, this
    /// says it came back no — "you will be asked when you save" versus "reminders cannot
    /// fire". The live system check cannot tell them apart, and overrides this once granted
    /// in Settings — see `EveryDaySection`. Never cleared by the app.
    val deniedNotifications: Boolean

    /// Which version of the one-shot training-day repair has run on this device; 0 = never.
    /// See `TemplateStore.repairTrainingDaysOnce`.
    val trainingDayRepairVersion: Int

    fun setDidAskNotificationPermission(value: Boolean)
    fun setDeniedNotifications(value: Boolean)
    fun setTrainingDayRepairVersion(value: Int)
}

/// The slice of settings a `TemplateStore` writes to — its own interface so the hub is
/// testable without a `Context`, a DataStore file, or cross-test preference bleed (iOS
/// resets `UserDefaults` keys in `makeWorld()`).
///
/// The reminder ledger is deliberately NOT in it: every person's store receives one of
/// these, and only yours may touch your alarms.
interface RoutineSettings : PersonSettings, DeviceFlags

/// The reminder identifiers this app believes it has scheduled. `AlarmManager` alarms
/// cannot be enumerated, so the planner's "note, add, THEN drop the remainder" rule needs
/// this note to survive process death, or a relaunch could not cancel an alarm the new plan
/// dropped. Handed to `AndroidAlarmScheduler` and to nothing else.
interface ReminderLedger {
    val scheduledReminderIdentifiers: Set<String>

    /// On disk when it returns: an alarm outlives the process, so the note of it must be
    /// there first.
    suspend fun setScheduledReminderIdentifiers(value: Set<String>)
}

/// The in-memory counterpart, for tests. A fresh one is exactly a fresh install.
class InMemoryRoutineSettings : RoutineSettings {
    private var routineID: UUID? = null
    private var dayRaw: Int = 0
    private var stash: String? = null
    private var weight: Double? = null
    private var asked: Boolean = false
    private var denied: Boolean = false
    private var repairVersion: Int = 0

    override val lastStartedRoutineID: UUID? get() = routineID
    override val lastStartedDayRaw: Int get() = dayRaw
    override val draftStash: String? get() = stash
    override val bodyWeightKg: Double? get() = weight
    override val didAskNotificationPermission: Boolean get() = asked
    override val deniedNotifications: Boolean get() = denied
    override val trainingDayRepairVersion: Int get() = repairVersion

    override fun setLastStartedRoutineID(value: UUID?) { routineID = value }
    override fun setLastStartedDayRaw(value: Int) { dayRaw = value }
    override fun setDraftStash(value: String?) { stash = value }
    override fun setBodyWeightKg(value: Double?) { weight = value?.takeIf { it > 0 && it.isFinite() } }
    override fun setDidAskNotificationPermission(value: Boolean) { asked = value }
    override fun setDeniedNotifications(value: Boolean) { denied = value }
    override fun setTrainingDayRepairVersion(value: Int) { repairVersion = value }
}

/// **A damaged file reads as an empty one**, or the app would close at every start with
/// everybody's training behind it. Names go with it; nobody does — see `Profiles.people`.
internal fun settingsFile(name: String) =
    preferencesDataStore(name, corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() })

/// Internal for the test that pins the key names; `SettingsStore` is its one owner.
internal val Context.settingsDataStore: DataStore<Preferences> by settingsFile("getagrip.settings")

/// The handful of preferences that are not part of a routine.
///
/// Preferences DataStore, NOT Room: a synced settings ROW means duplicate-row headaches on
/// every device, and none of these values wants to sync.
///
/// DEVICE-LOCAL by construction, which two values depend on: a synced "routine I last
/// started" is the classic second-device bug.
///
/// **The first read BLOCKS.** `DeviceStore.init` picks its client from `gauge.kind` before
/// any frame (free with iOS's `UserDefaults`, not DataStore). One small file, once;
/// afterwards reads come from the in-memory cache (Compose state) and writes are
/// fire-and-forget.
///
/// **Fire-and-forget, but IN ORDER.** Separate `launch`es on the IO pool let an older write
/// land last: a draft stash came back after Save cleared it, and a replan's reminder-id
/// list (what the NEXT replan cancels from) was overwritten by its predecessor. All writes
/// go through ONE `SerialWriteLane`; only `setProfileList`, `setWhatsNewShownNow` and
/// `setScheduledReminderIdentifiers` are awaited.
@Stable
class SettingsStore(
    context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val dataStore: DataStore<Preferences> = context.applicationContext.settingsDataStore,
) : GaugeKindStore, RoutineSettings, ReminderLedger {

    private companion object {
        /// **These keys and raw values are a STORAGE FORMAT**: renaming one silently resets
        /// a chosen gauge or re-asks for notification permission. A person's own four are in
        /// `StoredPersonSettings`.
        val weightUnitKey = stringPreferencesKey("weightUnit")
        val gaugeKindKey = stringPreferencesKey("gauge.kind")
        val didAskNotificationPermissionKey = booleanPreferencesKey("didAskNotificationPermission")
        val deniedNotificationsKey = booleanPreferencesKey("deniedNotifications")
        val frezIntroSeenKey = booleanPreferencesKey("frezIntroSeen")
        /// iOS's key: the once-only review ask — see `ReviewRequestPolicy`.
        val reviewRequestedKey = booleanPreferencesKey("reviewRequested")
        val scheduledRemindersKey = stringPreferencesKey("reminders.scheduled")
        val trainingDayRepairKey = intPreferencesKey("repair.trainingDays.version")
        /// iOS's keys: Settings' Sound card — see `CueSoundLevel`.
        val cueSoundEnabledKey = booleanPreferencesKey("cueSoundEnabled")
        val cueVolumeKey = doublePreferencesKey("cueVolume")
        /// See `SessionVibration`.
        val sessionVibrationEnabledKey = booleanPreferencesKey("sessionVibrationEnabled")
        val profileListKey = stringPreferencesKey("profiles")
        val whatsNewShownKey = intPreferencesKey("whatsNew.shown")
    }

    /// One blocking read for every key, rather than one per accessor on the same file.
    private val loaded: Preferences = runBlocking { dataStore.data.first() }

    init {
        WeightUnits.current = WeightUnit.fromRaw(loaded[weightUnitKey])
    }

    // Settings' Sound card. Device-local like everything here: it describes this phone's
    // speaker. Mirrored into `CueSoundLevel`, which is what the players read.
    private var cueSound: Boolean by mutableStateOf(loaded[cueSoundEnabledKey] ?: true)
    private var cueLevel: Double by mutableStateOf(
        (loaded[cueVolumeKey] ?: 1.0).let { if (it.isFinite()) it.coerceIn(0.0, 1.0) else 1.0 }
    )

    private var vibration: Boolean by mutableStateOf(loaded[sessionVibrationEnabledKey] ?: true)

    init {
        CueSoundLevel.enabled = cueSound
        CueSoundLevel.volume = cueLevel.toFloat()
        SessionVibration.enabled = vibration
    }

    /// Whether the cue tones play at all. Off leaves every vibration in place: that is
    /// `sessionVibrationEnabled`.
    val cueSoundEnabled: Boolean get() = cueSound

    /// The cues' own level, 0…1, multiplied into every tone. Kept while sound is off, so
    /// turning it back on returns to the level chosen.
    val cueVolume: Double get() = cueLevel

    fun setCueSoundEnabled(value: Boolean) {
        cueSound = value
        CueSoundLevel.enabled = value
        write { it[cueSoundEnabledKey] = value }
    }

    fun setCueVolume(value: Double) {
        val level = if (value.isFinite()) value.coerceIn(0.0, 1.0) else 1.0
        cueLevel = level
        CueSoundLevel.volume = level.toFloat()
        write { it[cueVolumeKey] = level }
    }

    /// Whether a session vibrates on this device: a workout, a max test, a critical force
    /// test. A button still answers its own tap.
    val sessionVibrationEnabled: Boolean get() = vibration

    fun setSessionVibrationEnabled(value: Boolean) {
        vibration = value
        SessionVibration.enabled = value
        write { it[sessionVibrationEnabledKey] = value }
    }

    val weightUnit: WeightUnit get() = WeightUnits.current

    fun setWeightUnit(value: WeightUnit) {
        WeightUnits.current = value
        // No generation guard needed: the lane persists writes in order, so the last
        // written is the last chosen.
        write { it[weightUnitKey] = value.rawValue }
    }

    private var cachedGaugeKind: String? = loaded[gaugeKindKey]

    // Backing state. Public `val` + `setX(…)`, so every write updates the cache before
    // persisting.
    private var asked: Boolean by mutableStateOf(loaded[didAskNotificationPermissionKey] ?: false)
    private var denied: Boolean by mutableStateOf(loaded[deniedNotificationsKey] ?: false)
    private var frezIntro: Boolean by mutableStateOf(loaded[frezIntroSeenKey] ?: false)
    private var reviewAsked: Boolean = loaded[reviewRequestedKey] ?: false
    private var newsShown: Int? = loaded[whatsNewShownKey]
    private var scheduled: Set<String> by mutableStateOf(
        loaded[scheduledRemindersKey]?.split('\n')?.filter { it.isNotEmpty() }?.toSet()
            ?: emptySet()
    )
    private var repairVersion: Int = loaded[trainingDayRepairKey] ?: 0

    /// Your own values. Everybody else's come from `forProfile`.
    private val own = StoredPersonSettings(ProfileID.own, loaded, ::write)

    override val lastStartedRoutineID: UUID? get() = own.lastStartedRoutineID
    override val lastStartedDayRaw: Int get() = own.lastStartedDayRaw
    override val draftStash: String? get() = own.draftStash
    override val bodyWeightKg: Double? get() = own.bodyWeightKg

    override val didAskNotificationPermission: Boolean get() = asked

    /// Observable, because the builder's reminder rows are on screen when the answer
    /// arrives.
    override val deniedNotifications: Boolean get() = denied

    /// One-shot: the note Frez asks to show the first time the Dyno is selected has been
    /// read on this device. Never shown for any other gauge.
    val frezIntroSeen: Boolean get() = frezIntro

    /// One-shot: the rating ask has been shown on this device. Set BEFORE the prompt
    /// appears, so the ask never repeats here whatever happens to it — see
    /// `ReviewRequestPolicy`.
    val reviewRequested: Boolean get() = reviewAsked

    /// The number of the last news shown on this device, null until one is — see `WhatsNew`.
    val whatsNewShown: Int? get() = newsShown

    override val scheduledReminderIdentifiers: Set<String> get() = scheduled

    override val trainingDayRepairVersion: Int get() = repairVersion

    /// What that person's `TemplateStore` gets: their own values, and this device's flags.
    ///
    /// Read from the one load at launch, so ask ONCE per person and keep the answer —
    /// `Profiles` does. A second copy would not know what the first has written since.
    fun forProfile(id: ProfileID): RoutineSettings =
        if (id.isOwn) this else ExtraSettings(StoredPersonSettings(id, loaded, ::write), this)

    private class ExtraSettings(person: PersonSettings, device: DeviceFlags) :
        RoutineSettings, PersonSettings by person, DeviceFlags by device

    // MARK: - Who trains here

    /// Observable: a name changes on every screen that shows it.
    var profileList: ProfileList by mutableStateOf(ProfileList.fromText(loaded[profileListKey]))
        private set

    /// **Awaited, unlike almost every write here, and false when it did not land**: a person
    /// is only gone once the mark that deletes them is on disk, so the cache follows the file
    /// rather than leading it. `forgetting` removes those people's own values in the same
    /// write.
    suspend fun setProfileList(value: ProfileList, forgetting: List<ProfileID> = emptyList()): Boolean {
        try {
            editOffMain { prefs ->
                prefs[profileListKey] = value.toText()
                forgetting.forEach { StoredPersonSettings.forget(it, prefs) }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return false
        }
        profileList = value
        return true
    }

    // MARK: - Writes
    //
    // Every setter updates the cache FIRST, then persists: a read right after a write must
    // answer with it, and DataStore's read-back is a suspend away.

    override fun setDidAskNotificationPermission(value: Boolean) {
        asked = value
        write { it[didAskNotificationPermissionKey] = value }
    }

    override fun setDeniedNotifications(value: Boolean) {
        denied = value
        write { it[deniedNotificationsKey] = value }
    }

    override fun setLastStartedRoutineID(value: UUID?) = own.setLastStartedRoutineID(value)
    override fun setLastStartedDayRaw(value: Int) = own.setLastStartedDayRaw(value)
    override fun setDraftStash(value: String?) = own.setDraftStash(value)
    override fun setBodyWeightKg(value: Double?) = own.setBodyWeightKg(value)

    fun setFrezIntroSeen(value: Boolean) {
        frezIntro = value
        write { it[frezIntroSeenKey] = value }
    }

    fun setReviewRequested(value: Boolean) {
        reviewAsked = value
        write { it[reviewRequestedKey] = value }
    }

    fun setWhatsNewShown(value: Int) {
        newsShown = value
        write { it[whatsNewShownKey] = value }
    }

    /// The same, on disk when it returns: once, on the first launch of a new install. One small
    /// write, blocking like the read above.
    fun setWhatsNewShownNow(value: Int) {
        newsShown = value
        runBlocking { runCatching { dataStore.edit { it[whatsNewShownKey] = value } } }
    }

    /// Past the lane, which nothing can wait for. In order all the same: only
    /// `AndroidAlarmScheduler` writes it, one plan at a time.
    override suspend fun setScheduledReminderIdentifiers(value: Set<String>) {
        editOffMain { it[scheduledRemindersKey] = value.joinToString("\n") }
        scheduled = value
    }

    /// DataStore runs a change where it was asked for, and makes the next one wait. Asked for on
    /// the main thread while `setWhatsNewShownNow` blocks that, neither would ever end.
    private suspend fun editOffMain(change: (MutablePreferences) -> Unit) {
        withContext(Dispatchers.IO) { dataStore.edit { change(it) } }
    }

    override fun setTrainingDayRepairVersion(value: Int) {
        repairVersion = value
        write { it[trainingDayRepairKey] = value }
    }

    // MARK: - GaugeKindStore

    /// An unrecognised raw value (a newer build's kind, then a downgrade) reads as the
    /// Progressor rather than refusing to build a client — the CONSERVATIVE direction
    /// `SessionKind` also follows.
    override fun load(): GaugeKind =
        cachedGaugeKind?.let { GaugeKind.fromRaw(it) } ?: GaugeKind.progressor

    override fun save(kind: GaugeKind) {
        cachedGaugeKind = kind.rawValue
        write { it[gaugeKindKey] = kind.rawValue }
    }

    private val lane = SerialWriteLane<(MutablePreferences) -> Unit>(scope) { batch ->
        dataStore.edit { prefs -> batch.forEach { it(prefs) } }
    }

    private fun write(block: (MutablePreferences) -> Unit) {
        lane.submit(block)
    }
}

/// One person's four values, cached and written the way every setting here is.
private class StoredPersonSettings(
    id: ProfileID,
    loaded: Preferences,
    private val write: ((MutablePreferences) -> Unit) -> Unit,
) : PersonSettings {
    /// A STORAGE FORMAT, like the keys above.
    private val lastStartedRoutineIDKey = stringPreferencesKey(id.settingsKey("lastStartedRoutineID"))
    private val lastStartedDayRawKey = intPreferencesKey(id.settingsKey("lastStartedDayRaw"))
    private val draftStashKey = stringPreferencesKey(id.settingsKey("draftStash"))
    private val bodyWeightKgKey = doublePreferencesKey(id.settingsKey("bodyWeightKg"))

    private var routineID: UUID? by mutableStateOf(
        loaded[lastStartedRoutineIDKey]?.let { runCatching { UUID.fromString(it) }.getOrNull() }
    )
    private var dayRaw: Int by mutableStateOf(loaded[lastStartedDayRawKey] ?: 0)
    private var stash: String? by mutableStateOf(loaded[draftStashKey])
    private var weight: Double? by mutableStateOf(loaded[bodyWeightKgKey]?.takeIf { it > 0 && it.isFinite() })

    override val lastStartedRoutineID: UUID? get() = routineID
    override val lastStartedDayRaw: Int get() = dayRaw
    override val draftStash: String? get() = stash
    override val bodyWeightKg: Double? get() = weight

    override fun setLastStartedRoutineID(value: UUID?) {
        routineID = value
        write {
            if (value == null) it.remove(lastStartedRoutineIDKey)
            else it[lastStartedRoutineIDKey] = value.toString()
        }
    }

    override fun setLastStartedDayRaw(value: Int) {
        dayRaw = value
        write { it[lastStartedDayRawKey] = value }
    }

    override fun setDraftStash(value: String?) {
        stash = value
        write { if (value == null) it.remove(draftStashKey) else it[draftStashKey] = value }
    }

    override fun setBodyWeightKg(value: Double?) {
        val kg = value?.takeIf { it > 0 && it.isFinite() }
        weight = kg
        write { if (kg == null) it.remove(bodyWeightKgKey) else it[bodyWeightKgKey] = kg }
    }

    companion object {
        /// Everything a deleted person had here: whatever is stored under their id.
        fun forget(id: ProfileID, prefs: MutablePreferences) {
            if (id.isOwn) return
            val suffix = id.settingsKey("")
            prefs.asMap().keys.filter { it.name.endsWith(suffix) }.forEach { prefs -= it }
        }
    }
}

/// The in-memory gauge half, for tests and the "relaunch" round trip: two stores over one
/// of these is what a fresh launch reads.
class InMemoryGaugeKindStore(private var raw: String? = null) : GaugeKindStore {
    override fun load(): GaugeKind = raw?.let { GaugeKind.fromRaw(it) } ?: GaugeKind.progressor

    override fun save(kind: GaugeKind) {
        raw = kind.rawValue
    }

    /// Writes a raw value the enum has never heard of — the only way to reproduce a newer
    /// build's kind.
    fun writeRaw(value: String?) {
        raw = value
    }
}

/// See `LocalDeviceStore` for why this is `staticCompositionLocalOf`.
val LocalSettingsStore: ProvidableCompositionLocal<SettingsStore> = staticCompositionLocalOf {
    error("LocalSettingsStore was read outside a CompositionLocalProvider")
}

/// The values of whoever is on screen, body weight above all. `LocalSettingsStore` is the
/// DEVICE's (units, sound, the gauge); a screen showing one person's value asks here. Yours,
/// where nobody provides one: a preview, or a test of one screen.
val LocalPersonSettings: ProvidableCompositionLocal<PersonSettings> =
    compositionLocalWithComputedDefaultOf { LocalSettingsStore.currentValue }
