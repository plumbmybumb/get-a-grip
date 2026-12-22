// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import Foundation

/// **A file that leaves the app says whose it is, when it is not yours**: two people's
/// exports in one folder are otherwise the same name twice.
enum ExportFileName {
    /// What every exported file's name starts with.
    private static let prefix = "get-a-grip-"
    /// A file name holds 255 bytes, and sixty letters can be more than that.
    private static let maxNameBytes = 120

    /// `get-a-grip-5-weeks.png` becomes `get-a-grip-Alex-5-weeks.png`. Letters and digits of
    /// any alphabet stay; anything a file system might refuse, or read as a folder, is a dash.
    static func name(_ base: String, for extraName: String?) -> String {
        guard let extraName, base.hasPrefix(prefix) else { return base }
        var kept = ""
        for scalar in extraName.unicodeScalars {
            let text = isPartOfAWord(scalar) ? String(scalar) : "-"
            if text == "-", kept.isEmpty || kept.hasSuffix("-") { continue }
            guard kept.utf8.count + text.utf8.count <= maxNameBytes else { break }
            kept += text
        }
        while kept.hasSuffix("-") { kept.removeLast() }
        let name = kept.isEmpty ? String(localized: "Profile") : kept
        return prefix + name + "-" + base.dropFirst(prefix.count)
    }

    /// Letters and digits, and the marks some alphabets write as characters after a letter.
    private static func isPartOfAWord(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.properties.generalCategory {
        case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter,
             .decimalNumber, .nonspacingMark, .spacingMark: true
        default: false
        }
    }
}
