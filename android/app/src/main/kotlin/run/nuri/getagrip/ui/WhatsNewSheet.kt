// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import run.nuri.getagrip.R
import run.nuri.getagrip.store.LocalTemplateStore
import run.nuri.getagrip.store.LocalWhatsNew
import run.nuri.getagrip.store.PlayStoreListing
import run.nuri.getagrip.ui.components.HandleMark
import run.nuri.getagrip.ui.components.PalmGeometry
import run.nuri.getagrip.ui.components.PrimaryButton
import run.nuri.getagrip.ui.l10n.tr
import run.nuri.getagrip.ui.theme.LocalGripPalette
import run.nuri.getagrip.ui.theme.Metrics

/// Shows the news over Today, once nothing else is up or waiting. A sheet, an alert and a
/// permission question each take the focus from this window — see `AnswerWhenFree`.
@Composable
internal fun WhatsNewPrompt(isFree: () -> Boolean) {
    val whatsNew = LocalWhatsNew.current ?: return
    val templates = LocalTemplateStore.current
    val profiles = LocalProfiles.current
    val drafts = LocalSessionDrafts.current
    val window = LocalWindowInfo.current
    val free by rememberUpdatedState(isFree)
    LaunchedEffect(whatsNew, templates) {
        val isClear = {
            window.isWindowFocused && free() && profiles?.asksForYou != true &&
                templates.pendingImport == null && templates.pendingImportError == null
        }
        while (whatsNew.isDue) {
            snapshotFlow(isClear).first { it }
            // Asked twice: one thing closing is often the next one opening.
            delay(CLEAR_FOR_MILLIS)
            // An unsaved session is on its way to the screen even before its alert is.
            val isUnsaved = drafts != null && withContext(Dispatchers.IO) { drafts.load() } != null
            if (!isUnsaved && isClear()) {
                whatsNew.show()
                return@LaunchedEffect
            }
        }
    }
    if (whatsNew.isUp) {
        LaunchedEffect(whatsNew) { whatsNew.appeared() }
        WhatsNewSheet(onClose = whatsNew::close)
    }
}

private const val CLEAR_FOR_MILLIS = 300L

/// The news of this release: a thank-you, then four things, a line each. The next release that
/// has news replaces the rows and raises `WhatsNew.CURRENT`.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WhatsNewSheet(onClose: () -> Unit) {
    val palette = LocalGripPalette.current
    val context = LocalContext.current
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = state,
        containerColor = palette.field,
        shape = RoundedCornerShape(topStart = Metrics.radiusSheet, topEnd = Metrics.radiusSheet),
        modifier = Modifier.testTag("whatsNew"),
    ) {
        // The button is outside what scrolls, so it is in reach at any text size.
        Column(Modifier.fillMaxWidth().padding(horizontal = Metrics.hPadding)) {
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(tr("BIG UPDATE! :D"), style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.ExtraBold, color = palette.inkPrimary,
                        modifier = Modifier.semantics { heading() })
                    Text(tr("Thanks for submitting your requests! Hope this makes it even better for you."),
                        style = MaterialTheme.typography.bodyLarge, color = palette.inkPrimary)
                }
                News(tr("Rest per hand"), tr("Each hand rests on its own timer. Edit a routine and tap Rest between pulls.")) {
                    HandMark()
                }
                News(tr("Profiles"), tr("Train and test other people, each with their own history.")) {
                    Glyph(R.drawable.ic_glyph_profile)
                }
                News(tr("Your own exercises"), tr("Wrists, biceps, anything. Tap Other exercise… when you pick a grip.")) {
                    HandleMark(finger(), gap(), finger() * FINGER_ASPECT, palette.graphite)
                }
                News(tr("Backup"), tr("Move your training to another device, from Settings.")) {
                    Glyph(R.drawable.ic_glyph_export)
                }
                Text(tr("Set breaks now include the get-ready countdown."),
                    style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                // Android only: Apple takes no review request but its own (guideline 5.6.1).
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable(role = Role.Button, onClickLabel = tr("Rate on Google Play")) { PlayStoreListing.open(context) },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(tr("If you're enjoying it, please leave a review so other climbers can find it."),
                        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                        color = palette.graphite)
                }
            }
            PrimaryButton(tr("Continue"), modifier = Modifier.padding(vertical = 16.dp).testTag("whatsNew.continue")) {
                scope.launch { state.hide() }.invokeOnCompletion { onClose() }
            }
        }
    }
}

/// The app's own marks, all on the tile a grip stands on in Benchmarks and all in ink.
@Composable
private fun News(name: String, line: String, mark: @Composable () -> Unit) {
    val palette = LocalGripPalette.current
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            Modifier.size(tile()).background(palette.inkTertiary.copy(alpha = 0.16f), RoundedCornerShape(10.dp))
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) { mark() }
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold,
                color = palette.inkPrimary)
            Text(line, style = MaterialTheme.typography.bodyMedium, color = palette.inkSecondary)
        }
    }
}

/// Capped: the words need the width at the largest sizes.
@Composable
private fun tile() = (40 * LocalDensity.current.fontScale).coerceIn(40f, 56f).dp

@Composable
private fun finger() = tile() * 0.14f

@Composable
private fun gap() = tile() * 0.06f

/// A hand on its way back, as the rest screen draws it.
@Composable
private fun HandMark() {
    val ink = LocalGripPalette.current.graphite
    Row(horizontalArrangement = Arrangement.spacedBy(gap()), verticalAlignment = Alignment.Bottom) {
        PalmGeometry.LENGTH_FACTOR.forEach { length ->
            val height = finger() * FINGER_ASPECT * length
            Box(Modifier.size(finger(), height).clip(CircleShape).background(ink.copy(alpha = 0.25f)),
                contentAlignment = Alignment.BottomCenter) {
                Box(Modifier.fillMaxWidth().height(height * 0.55f).background(ink))
            }
        }
    }
}

@Composable
private fun Glyph(@DrawableRes drawing: Int) {
    Icon(ImageVector.vectorResource(drawing), contentDescription = null,
        tint = LocalGripPalette.current.graphite, modifier = Modifier.size(tile() * 0.5f))
}

/// `FingerGlyph`'s own.
private const val FINGER_ASPECT = 1.75f
