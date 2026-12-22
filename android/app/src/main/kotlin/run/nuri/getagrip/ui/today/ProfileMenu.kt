// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.today

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import run.nuri.getagrip.R
import run.nuri.getagrip.engine.L10n
import run.nuri.getagrip.engine.RoutineShare
import run.nuri.getagrip.store.ProfileID
import run.nuri.getagrip.store.Profiles
import run.nuri.getagrip.ui.components.TextButton
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.theme.Metrics

/// **Who is training**, and the one place that changes.
///
/// The names, then what can be done about them. Rename and Delete are about whoever is on
/// screen, the person with the tick, so there is never a question of whom. Yours has no
/// Delete.
@Composable
internal fun ProfileMenuButton(profiles: Profiles, canChange: () -> Boolean) {
    val palette = LocalGripPalette.current
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf<Naming?>(null) }
    val current = profiles.active.id
    val currentName = profiles.name(current)

    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.testTag("today.profiles").semantics { stateDescription = currentName },
        ) {
            Icon(
                ImageVector.vectorResource(R.drawable.ic_glyph_profile),
                contentDescription = tr("Profiles"),
                tint = palette.graphite,
            )
        }
        ProfileMenu(
            profiles, current, expanded,
            onDismiss = { expanded = false },
            onShow = { id -> scope.launch { profiles.show(id, canChange) } },
            onName = { naming = it },
            onDelete = { scope.launch { profiles.delete(current, canChange) } },
        )
    }

    naming?.let { what ->
        ProfileNameDialog(
            title = tr(if (what == Naming.add) "Add a profile" else "Rename"),
            initial = if (what == Naming.add) "" else profiles.givenName(current).orEmpty(),
            onDismiss = { naming = null },
            onSave = { name ->
                when (what) {
                    Naming.rename -> profiles.rename(current, name).also { if (it) naming = null }
                    Naming.add -> {
                        val added = profiles.add(name)
                        // Closed BEFORE they are shown: what is open here is saved with
                        // whoever is leaving, and would be open again when they come back.
                        if (added != null) {
                            naming = null
                            profiles.show(added, canChange)
                        }
                        added != null
                    }
                }
            },
        )
    }
}

internal enum class Naming { add, rename }

/// The house menu, `TodayMenu`'s way down to its second level: a tap that was meant for
/// Rename opens another small menu and deletes nobody.
@Composable
private fun ProfileMenu(
    profiles: Profiles,
    current: ProfileID,
    expanded: Boolean,
    onDismiss: () -> Unit,
    onShow: (ProfileID) -> Unit,
    onName: (Naming) -> Unit,
    onDelete: () -> Unit,
) {
    val palette = LocalGripPalette.current
    var showingDelete by remember { mutableStateOf(false) }
    LaunchedEffect(expanded) { if (!expanded) showingDelete = false }

    @Composable
    fun Divider() = HorizontalDivider(Modifier.padding(vertical = 4.dp), color = palette.inkTertiary.copy(alpha = 0.22f))

    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, containerColor = palette.card) {
        if (showingDelete) {
            MenuItem(tr("Back"), Icons.AutoMirrored.Outlined.ArrowBack) { showingDelete = false }
            Divider()
            MenuItem(tr("Delete %s", profiles.name(current)), Icons.Outlined.Delete, tint = palette.alarm) {
                onDismiss()
                onDelete()
            }
            return@DropdownMenu
        }
        profiles.people.forEach { person ->
            MenuItem(
                profiles.name(person),
                Icons.Outlined.Check.takeIf { person == current },
                Modifier.semantics { selected = person == current },
            ) { onDismiss(); onShow(person) }
        }
        Divider()
        MenuItem(tr("Add a profile"), Icons.Outlined.Add) { onDismiss(); onName(Naming.add) }
        MenuItem(tr("Rename"), Icons.Outlined.Edit) { onDismiss(); onName(Naming.rename) }
        if (!current.isOwn) {
            Divider()
            MenuItem(tr("Delete"), Icons.Outlined.Delete) { showingDelete = true }
        }
    }
}

@Composable
private fun ProfileNameDialog(
    title: String,
    initial: String,
    onDismiss: () -> Unit,
    /// False when it was not kept, and then the name stays here to try again.
    onSave: suspend (String) -> Boolean,
) {
    val palette = LocalGripPalette.current
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    // Selected whole, so typing replaces it and a tap edits it.
    var name by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length)))
    }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val canSave = !saving && RoutineShare.sanitizedName(name.text).isNotEmpty()

    fun save() {
        if (!canSave) return
        saving = true
        failed = false
        scope.launch {
            failed = !onSave(name.text)
            saving = false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(title) },
        text = {
            // Asked in here, once this window has the focus: from outside, the field is not
            // there yet, and before it, no keyboard comes up.
            val window = LocalWindowInfo.current
            LaunchedEffect(window.isWindowFocused) { if (window.isWindowFocused) focus.requestFocus() }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    placeholder = { Text(tr("Profile name"), color = palette.inkTertiary) },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                    shape = RoundedCornerShape(Metrics.radiusInner),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = palette.inkPrimary,
                        unfocusedTextColor = palette.inkPrimary,
                        focusedBorderColor = palette.graphite,
                        cursorColor = palette.graphite,
                    ),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus)
                        .semantics { contentDescription = L10n.tr("Profile name") },
                )
                if (failed) {
                    Text(
                        tr("Couldn't save. Try again."),
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.alarm,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = ::save, enabled = canSave) { Text(tr("Save")) } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text(tr("Cancel")) } },
        containerColor = palette.card,
    )
}
