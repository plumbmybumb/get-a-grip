// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.staticCompositionLocalOf
import run.nuri.getagrip.runner.FinishedSessionDraftStore
import run.nuri.getagrip.store.LocalHistoryFeed
import run.nuri.getagrip.store.LocalPersonSettings
import run.nuri.getagrip.store.LocalTemplateStore
import run.nuri.getagrip.store.ProfileID
import run.nuri.getagrip.store.ProfileWorld

/// **Everything below belongs to one person**: the store, the feed, their own settings and
/// their unsaved session all come from here, and nowhere else in the UI.
@Composable
fun ProfileRoot(world: ProfileWorld, content: @Composable () -> Unit) {
    ProfileState(world.id) {
        CompositionLocalProvider(
            LocalTemplateStore provides world.templates,
            LocalHistoryFeed provides world.historyFeed,
            LocalPersonSettings provides world.settings,
            LocalSessionDrafts provides world.sessionDrafts,
            content = content,
        )
    }
}

/// Every person keeps their own place: the tab, the open card, how far a list was scrolled.
/// Leaving somebody saves theirs, coming back restores it, and what was only `remember`ed
/// for one person never reaches the next.
@Composable
internal fun ProfileState(id: ProfileID, content: @Composable () -> Unit) {
    rememberSaveableStateHolder().SaveableStateProvider(id.stateKey, content)
}

/// Where the person on screen keeps a session that finished and was never saved. Null
/// outside the real app, where there is nowhere to write one.
val LocalSessionDrafts: ProvidableCompositionLocal<FinishedSessionDraftStore?> = staticCompositionLocalOf { null }
