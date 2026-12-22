// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import run.nuri.getagrip.ui.LocalExtraName
import run.nuri.getagrip.ui.theme.LocalGripPalette

/// A tab's title, with whose training it shows under it while that is not yours.
@Composable
fun TabTitle(title: String) {
    val name = LocalExtraName.current
    if (name == null) {
        Text(title)
        return
    }
    Column {
        Text(title)
        Text(
            name,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = LocalGripPalette.current.inkPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
