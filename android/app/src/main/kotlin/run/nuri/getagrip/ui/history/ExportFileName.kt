// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.ui.history

import run.nuri.getagrip.engine.L10n

/// **A file that leaves the app says whose it is, when it is not yours**: two people's
/// exports in one folder are otherwise the same name twice.
///
/// `get-a-grip-recent.csv` becomes `get-a-grip-Alex-recent.csv`. Letters and digits of any
/// alphabet stay; anything a file system might refuse, or read as a folder, is a dash.
internal fun exportFileName(base: String, extraName: String?): String {
    if (extraName == null) return base
    val kept = StringBuilder()
    var bytes = 0
    for (scalar in extraName.codePoints()) {
        val text = if (isPartOfAWord(scalar)) String(Character.toChars(scalar)) else "-"
        if (text == "-" && (kept.isEmpty() || kept.endsWith("-"))) continue
        // A file name holds 255 bytes, and sixty letters can be more than that.
        bytes += text.toByteArray().size
        if (bytes > MAX_NAME_BYTES) break
        kept.append(text)
    }
    val name = kept.trimEnd('-').ifEmpty { L10n.tr("Profile") }
    return base.replaceFirst(EXPORT_PREFIX, "$EXPORT_PREFIX$name-")
}

/// What every exported file's name starts with.
private const val EXPORT_PREFIX = "get-a-grip-"
private const val MAX_NAME_BYTES = 120

/// Letters and digits, and the marks some alphabets write as characters after a letter.
private fun isPartOfAWord(scalar: Int): Boolean = Character.isLetterOrDigit(scalar) ||
    Character.getType(scalar).toByte() in listOf(Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK)
