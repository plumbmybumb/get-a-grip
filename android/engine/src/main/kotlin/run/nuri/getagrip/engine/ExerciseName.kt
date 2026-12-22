// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

package run.nuri.getagrip.engine

import java.text.Normalizer

/// The name somebody types for an exercise of their own ("Wrist flexion").
///
/// The name is part of `GripSpec.key`, so it is what joins an exercise to its max and its
/// history. The same typing must therefore become the same scalars on both platforms:
/// `Fixtures/keys/exercise-names.json` holds this and its Swift twin to one answer.
object ExerciseName {
    /// Unicode SCALARS, like a routine's name: the one unit Swift and Kotlin count alike.
    const val maxScalars = 32

    /// What is kept of a typed name, or "" when nothing is left to read:
    ///
    /// - one line of text without bidi controls (`RoutineShare.singleLine`);
    /// - `|` becomes `/`, because it separates the parts of a key;
    /// - every run of spaces, of any width, becomes one plain space, and none at the ends;
    /// - NFC, so an accent is one name whether the keyboard sent one scalar or two;
    /// - at most `maxScalars`, never cut inside a character.
    fun cleaned(typed: String): String {
        val kept = StringBuilder(typed.length)
        var owesSpace = false
        for (scalar in RoutineShare.singleLine(typed).codePoints()) {
            // A joiner with nothing before it joins nothing.
            if (isInvisible(scalar) || (kept.isEmpty() && isJoiner(scalar))) continue
            if (FoundationWhitespace.isWhitespace(scalar)) {
                owesSpace = kept.isNotEmpty()
                continue
            }
            if (owesSpace) kept.append(' ')
            owesSpace = false
            kept.appendCodePoint(if (scalar == '|'.code) '/'.code else scalar)
        }
        val name = Normalizer.normalize(kept, Normalizer.Form.NFC).codePoints().toArray()
        var end = if (name.size > maxScalars) cut(name) else name.size
        while (end > 0 && (name[end - 1] == ' '.code || name[end - 1] == ZWNJ || name[end - 1] == ZWJ)) end--
        return String(name, 0, end)
    }

    /// Zero-width space, word joiner, byte order mark and soft hyphen: nothing anybody can
    /// see or would type, and two names that look alike must be one name.
    ///
    /// TRANSLATION NOTE: half a surrogate pair joins them. A Swift `String` cannot hold one.
    private fun isInvisible(scalar: Int): Boolean =
        scalar == 0x200B || scalar == 0x2060 || scalar == 0xFEFF || scalar == 0x00AD ||
            scalar in 0xD800..0xDFFF

    /// The zero-width joiners and the variation selectors: they shape what is beside them.
    private fun isJoiner(scalar: Int): Boolean =
        scalar == ZWNJ || scalar == ZWJ || scalar in 0xFE00..0xFE0F

    /// The last character boundary at or before `maxScalars`. A single character longer
    /// than the whole cap (one letter under a stack of marks) is cut at the cap.
    ///
    /// Spelled out rather than left to `BreakIterator`: the two platforms' own ideas of a
    /// character differ, and differ again with every system version.
    private fun cut(name: IntArray): Int {
        var end = maxScalars
        while (end > 0 && !isBoundary(name, end)) end--
        return if (end == 0) maxScalars else end
    }

    private fun isBoundary(name: IntArray, index: Int): Boolean {
        val next = name[index]
        if (isJoiner(next) || name[index - 1] == ZWJ) return false
        when (Character.getType(next).toByte()) {
            Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK,
            Character.ENCLOSING_MARK -> return false
        }
        return when (next) {
            // Skin tones, and the tag letters inside a regional flag.
            in 0x1F3FB..0x1F3FF, in 0xE0020..0xE007F -> false
            // A flag is two letters: never between the first and the second.
            in 0x1F1E6..0x1F1FF -> {
                var before = 0
                while (before < index && name[index - 1 - before] in 0x1F1E6..0x1F1FF) before++
                before % 2 == 0
            }
            else -> true
        }
    }

    private const val ZWNJ = 0x200C
    private const val ZWJ = 0x200D
}
