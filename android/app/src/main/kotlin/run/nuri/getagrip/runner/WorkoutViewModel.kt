// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.runner

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import run.nuri.getagrip.data.SessionTemplateEntity
import run.nuri.getagrip.engine.RPE

/// Retains the route, runner, scope and unsaved decisions across screen recreation. A
/// RUNNING session is not restored after process death (no live gauge timeline to resume);
/// a FINISHED one is, as the draft the next launch offers to save
/// (`UnsavedSessionRecovery`).
class WorkoutViewModel : ViewModel() {
    var active: ActiveWorkout? by mutableStateOf(null)
        private set

    /// `drafts` is the unsaved-session file of whoever is starting, and the workout keeps it
    /// to the end: finished late, it is still theirs. Null where there is nowhere to write
    /// one (a preview host).
    fun start(
        template: SessionTemplateEntity,
        drafts: FinishedSessionDraftStore?,
        createSession: (CoroutineScope) -> RunnerSession,
    ): Boolean {
        if (active != null) return false
        val session = createSession(viewModelScope)
        val workout = ActiveWorkout(template, session, drafts)
        session.onFinished = { outcome ->
            // The summary shows exactly the outcome the draft froze.
            workout.adopt(outcome)
            // The Save path's own rule: a session nobody pulled in is not worth logging, or
            // recovering.
            if (outcome.didAnyWork) drafts?.save(FinishedSessionDraft.of(outcome, template))
        }
        active = workout
        session.begin()
        return true
    }

    /// The summary was resolved (saved or discarded), so the draft goes. NOT from
    /// `onCleared`: a ViewModel cleared with the summary open (task swiped away) leaves an
    /// undecided session — what the draft is for.
    fun finish(workout: ActiveWorkout) {
        if (active !== workout) return
        workout.session.end()
        workout.drafts?.clear()
        active = null
    }

    override fun onCleared() {
        active?.session?.end()
        active = null
    }
}

@Stable
class ActiveWorkout(
    val template: SessionTemplateEntity,
    val session: RunnerSession,
    val drafts: FinishedSessionDraftStore?,
) {
    val summary = WorkoutSummaryState()
    private var finishedOutcome: SessionOutcome? = null

    fun outcome(): SessionOutcome = finishedOutcome ?: session.outcome().also { finishedOutcome = it }

    /// The outcome computed at the finish, which the draft was written from.
    fun adopt(outcome: SessionOutcome) {
        if (finishedOutcome == null) finishedOutcome = outcome
    }
}

/// The summary remains editable after a configuration change, and an in-flight
/// save stays single-flight while its replacement screen attaches.
@Stable
class WorkoutSummaryState {
    var rpe: RPE? by mutableStateOf(null)
    var chosenMaxIDs: Set<String> by mutableStateOf(emptySet())
    var finished: Boolean by mutableStateOf(false)
    var saveFailed: Boolean by mutableStateOf(false)
    var maxesExpanded: Boolean by mutableStateOf(false)
    var setsExpanded: Boolean by mutableStateOf(false)
}
