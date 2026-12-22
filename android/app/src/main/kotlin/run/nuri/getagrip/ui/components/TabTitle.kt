// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import run.nuri.getagrip.ui.LocalExtraName
import run.nuri.getagrip.ui.theme.LocalGripPalette

/// A screen's title, with whose training it shows under it while that is not yours. A tab's
/// bar has room for one line of the name.
@Composable
fun TabTitle(title: String, style: TextStyle = LocalTextStyle.current, nameLines: Int = 1) {
    val name = LocalExtraName.current
    if (name == null) {
        Text(title, style = style)
        return
    }
    Column {
        Text(title, style = style)
        Text(
            name,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = LocalGripPalette.current.inkPrimary,
            maxLines = nameLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
