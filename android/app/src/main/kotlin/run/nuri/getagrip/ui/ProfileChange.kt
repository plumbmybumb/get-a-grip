// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import run.nuri.getagrip.store.ProfileID
import run.nuri.getagrip.store.Profiles
import run.nuri.getagrip.ui.components.TextButton
import run.nuri.getagrip.ui.components.UndoSnackbarEffect
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.theme.LocalGripPalette

/// Puts you back on screen when that was asked for (`Profiles.asksForYou`) and nothing is up,
/// looking again each time something closes. The tab stays whatever it was.
///
/// **A sheet, an alert and a menu are windows of their own, and so is another app's screen
/// over this one** (the file picker, the share list): any of them takes the focus from this
/// window. Asking that, rather than each screen, means none can be forgotten.
@Composable
internal fun AnswerWhenFree(profiles: Profiles?, isFree: () -> Boolean) {
    if (profiles == null) return
    val window = LocalWindowInfo.current
    val free by rememberUpdatedState(isFree)
    LaunchedEffect(profiles) {
        val nothingIsUp = { window.isWindowFocused && free() }
        while (true) {
            snapshotFlow { profiles.asksForYou && nothingIsUp() }.first { it }
            // False only when something came up meanwhile, and then the wait starts over.
            profiles.show(ProfileID.own, nothingIsUp)
        }
    }
}

/// "Alex deleted", for ten seconds.
@Composable
internal fun ProfileUndo(profiles: Profiles, snackbar: SnackbarHostState, isFree: () -> Boolean) {
    val scope = rememberCoroutineScope()
    val deleted = profiles.lastDeleted
    UndoSnackbarEffect(
        hostState = snackbar,
        deleted = deleted,
        message = deleted?.let { tr("%s deleted", profiles.name(it)) }.orEmpty(),
        onUndo = { scope.launch { profiles.undoDelete(isFree) } },
        onExpired = profiles::dismissUndo,
    )
}

@Composable
internal fun ProfileProblemAlert(profiles: Profiles) {
    val problem = profiles.problem ?: return
    AlertDialog(
        onDismissRequest = { profiles.problem = null },
        title = {
            Text(tr(when (problem) {
                Profiles.Problem.couldNotOpen -> "Couldn't open this profile"
                Profiles.Problem.couldNotSave -> "Couldn't save. Try again."
            }))
        },
        confirmButton = { TextButton(onClick = { profiles.problem = null }) { Text(tr("OK")) } },
        containerColor = LocalGripPalette.current.card,
    )
}
