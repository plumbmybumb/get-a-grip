// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.today

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.launch
import run.nuri.getagrip.store.ProfileID
import run.nuri.getagrip.store.Profiles
import run.nuri.getagrip.ui.components.SecondaryButton
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.theme.LocalGripPalette

/// Somebody new, starting from the routines another person here already has.
///
/// One tap when there is one person to copy from, which is nearly always; a menu of names
/// when there are more, and nothing at all with nobody. Every routine comes, because taking
/// one out again is a long press and choosing them first would be a second screen.
@Composable
internal fun CopyRoutinesButton(profiles: Profiles) {
    val palette = LocalGripPalette.current
    val scope = rememberCoroutineScope()
    val people by produceState(emptyList<ProfileID>(), profiles.active.id) { value = profiles.peopleWithRoutines() }
    var choosing by remember { mutableStateOf(false) }
    val only = people.singleOrNull()
    if (people.isEmpty()) return

    fun copy(from: ProfileID) {
        scope.launch { profiles.copyRoutines(from) }
    }

    Box(Modifier.fillMaxWidth()) {
        SecondaryButton(
            title = when {
                only == null -> tr("Copy routines")
                // "Me" reads wrong inside a sentence.
                only.isOwn && profiles.givenName(only) == null -> tr("Copy my routines")
                else -> tr("Copy routines from %s", profiles.name(only))
            },
            icon = Icons.Outlined.ContentCopy,
            modifier = Modifier.fillMaxWidth().testTag("today.copyRoutines"),
        ) { if (only != null) copy(only) else choosing = true }
        DropdownMenu(choosing, onDismissRequest = { choosing = false }, containerColor = palette.card) {
            people.forEach { person ->
                DropdownMenuItem(
                    text = { Text(profiles.name(person)) },
                    onClick = { choosing = false; copy(person) },
                )
            }
        }
    }
}
