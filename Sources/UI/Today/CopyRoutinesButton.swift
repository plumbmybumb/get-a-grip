// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftUI

/// Somebody new, starting from the routines another person here already has.
///
/// One tap when there is one person to copy from, which is nearly always; a menu of names
/// when there are more. Every routine comes, because taking one out again is a long press
/// and choosing them first would be a second screen.
struct CopyRoutinesButton: View {
    /// Never empty: with nobody to copy from there is no button.
    let people: [Profiles.Person]

    @Environment(Profiles.self) private var profiles

    var body: some View {
        Group {
            if let only = people.first, people.count == 1 {
                SecondaryGlassButton(title: title(for: only), systemImage: "square.on.square",
                                     fullWidth: true) {
                    profiles.copyRoutines(from: only.id)
                }
            } else {
                Menu {
                    ForEach(people) { person in
                        Button(person.name) { profiles.copyRoutines(from: person.id) }
                    }
                } label: {
                    SecondaryGlassButton.label(title: String(localized: "Copy routines"),
                                               systemImage: "square.on.square", fullWidth: true)
                }
                .menuStyle(.button)
                .buttonStyle(.glass)
            }
        }
        .accessibilityIdentifier("today.copyRoutines")
    }

    private func title(for person: Profiles.Person) -> String {
        // "Me" reads wrong inside a sentence.
        person.id == .own && person.givenName == nil
            ? String(localized: "Copy my routines")
            : String(localized: "Copy routines from \(person.name)")
    }
}
