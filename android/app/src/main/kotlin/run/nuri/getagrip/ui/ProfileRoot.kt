// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.staticCompositionLocalOf
import run.nuri.getagrip.engine.DisplayText
import run.nuri.getagrip.runner.FinishedSessionDraftStore
import run.nuri.getagrip.store.LocalHistoryFeed
import run.nuri.getagrip.store.LocalPersonSettings
import run.nuri.getagrip.store.LocalTemplateStore
import run.nuri.getagrip.store.ProfileID
import run.nuri.getagrip.store.ProfileWorld
import run.nuri.getagrip.store.Profiles

/// **Everything below belongs to one person**: the store, the feed, their own settings and
/// their unsaved session all come from here, and nowhere else in the UI.
@Composable
fun ProfileRoot(
    world: ProfileWorld,
    /// See `LocalExtraName`.
    extraName: String? = null,
    content: @Composable () -> Unit,
) {
    ProfileState(world.id) {
        CompositionLocalProvider(
            LocalTemplateStore provides world.templates,
            LocalHistoryFeed provides world.historyFeed,
            LocalPersonSettings provides world.settings,
            LocalSessionDrafts provides world.sessionDrafts,
            LocalExtraName provides extraName,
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

/// **Whose training this is, when it is not yours**; null when it is. What a screen names
/// itself with, and how it knows to leave out what is only yours: reminders, the rating ask.
val LocalExtraName: ProvidableCompositionLocal<String?> = compositionLocalOf { null }

/// The same name in front of what a number is taken for: "Sam · 20 mm · 4 fingers · Half
/// crimp". Yours goes without. Where the line breaks, the dot stays with the name.
@Composable
internal fun named(text: String): String = LocalExtraName.current?.let { "$it${DisplayText.NBSP}· $text" } ?: text

/// Everybody, for the menu that changes who is on screen. Null outside the real app, where
/// there is nobody to change to.
val LocalProfiles: ProvidableCompositionLocal<Profiles?> = staticCompositionLocalOf { null }

/// Where the person on screen keeps a session that finished and was never saved. Null
/// outside the real app, where there is nowhere to write one.
val LocalSessionDrafts: ProvidableCompositionLocal<FinishedSessionDraftStore?> = staticCompositionLocalOf { null }
