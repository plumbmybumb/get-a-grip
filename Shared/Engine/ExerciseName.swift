// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation

/// The name somebody types for an exercise of their own ("Wrist flexion").
///
/// The name is part of `GripSpec.key`, so it is what joins an exercise to its max and its
/// history. The same typing must therefore become the same scalars on both platforms:
/// `Fixtures/keys/exercise-names.json` holds this and its Kotlin twin to one answer.
enum ExerciseName {
    /// Unicode SCALARS, like a routine's name: the one unit Swift and Kotlin count alike.
    static let maxScalars = 32

    /// What is kept of a typed name, or "" when nothing is left to read:
    ///
    /// - one line of text without bidi controls (`RoutineShare.singleLine`);
    /// - `|` becomes `/`, because it separates the parts of a key;
    /// - every run of spaces, of any width, becomes one plain space, and none at the ends;
    /// - NFC, so an accent is one name whether the keyboard sent one scalar or two;
    /// - at most `maxScalars`, never cut inside a character.
    static func cleaned(_ typed: String) -> String {
        var kept = String.UnicodeScalarView()
        var owesSpace = false
        for scalar in RoutineShare.singleLine(typed).unicodeScalars {
            // A joiner with nothing before it joins nothing.
            if isInvisible(scalar) || (kept.isEmpty && isJoiner(scalar)) { continue }
            if CharacterSet.whitespaces.contains(scalar) {
                owesSpace = !kept.isEmpty
                continue
            }
            if owesSpace { kept.append(" ") }
            owesSpace = false
            kept.append(scalar == "|" ? "/" : scalar)
        }
        // Decomposed first: Foundation leaves a Korean syllable and the final consonant
        // after it apart where Java joins them, unless both start from their parts.
        var name = Array(String(kept).decomposedStringWithCanonicalMapping
            .precomposedStringWithCanonicalMapping.unicodeScalars)
        if name.count > maxScalars { name.removeSubrange(cut(name)...) }
        while let last = name.last, last == " " || last == "\u{200C}" || last == "\u{200D}" {
            name.removeLast()
        }
        return String(String.UnicodeScalarView(name))
    }

    /// Zero-width space, word joiner, byte order mark and soft hyphen: nothing anybody can
    /// see or would type, and two names that look alike must be one name.
    private static func isInvisible(_ scalar: Unicode.Scalar) -> Bool {
        [0x200B, 0x2060, 0xFEFF, 0x00AD].contains(scalar.value)
    }

    /// The zero-width joiners and the variation selectors: they shape what is beside them.
    private static func isJoiner(_ scalar: Unicode.Scalar) -> Bool {
        scalar == "\u{200C}" || scalar == "\u{200D}" || (0xFE00...0xFE0F).contains(scalar.value)
    }

    /// The last character boundary at or before `maxScalars`. A single character longer
    /// than the whole cap (one letter under a stack of marks) is cut at the cap.
    ///
    /// Spelled out rather than left to `Character`: the two platforms' own ideas of a
    /// character differ, and differ again with every system version.
    private static func cut(_ name: [Unicode.Scalar]) -> Int {
        var end = maxScalars
        while end > 0, !isBoundary(name, end) { end -= 1 }
        return end == 0 ? maxScalars : end
    }

    private static func isBoundary(_ name: [Unicode.Scalar], _ index: Int) -> Bool {
        let next = name[index]
        if isJoiner(next) || name[index - 1] == "\u{200D}" { return false }
        switch next.properties.generalCategory {
        case .nonspacingMark, .spacingMark, .enclosingMark: return false
        default: break
        }
        switch next.value {
        // Skin tones, and the tag letters inside a regional flag.
        case 0x1F3FB...0x1F3FF, 0xE0020...0xE007F: return false
        // A flag is two letters: never between the first and the second.
        case 0x1F1E6...0x1F1FF:
            let before = name[..<index].reversed().prefix { (0x1F1E6...0x1F1FF).contains($0.value) }
            return before.count.isMultiple(of: 2)
        default: return true
        }
    }
}
