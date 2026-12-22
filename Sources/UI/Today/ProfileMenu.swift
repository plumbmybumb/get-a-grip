// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftUI

/// **Who is training**, and the one place that changes: the names, then what can be done
/// about them. Rename and Delete are about whoever is on screen, the one with the tick, so
/// there is never a question of whom. Yours has no Delete.
///
/// A leaf that reads `Profiles` itself, so Today re-renders for none of it.
struct ProfileMenu: View {
    @Environment(Profiles.self) private var profiles

    var body: some View {
        let current = profiles.active.id
        Menu {
            // Toggles, not a Picker: a Picker says nothing when the one with the tick is
            // tapped again, which is how you choose to be opened on next time.
            ForEach(profiles.people) { person in
                Toggle(person.name, isOn: Binding(get: { person.id == current },
                                                  set: { _ in closing { profiles.show(person.id) } }))
            }
            Divider()
            Button("Add a profile", systemImage: "plus") { profiles.naming = .add }
            Button("Rename", systemImage: "pencil") { profiles.naming = .rename }
            if current != .own {
                Divider()
                // A submenu, as for a routine: a tap meant for Rename opens a second small
                // menu and deletes nobody. The red step says whom.
                Menu {
                    Button("Delete \(profiles.person(current)?.name ?? "")", systemImage: "trash", role: .destructive) {
                        closing { profiles.deleteActive() }
                    }
                } label: {
                    Label("Delete", systemImage: "trash")
                }
            }
        } label: {
            Label("Profiles", image: "glyph.profile")
                .labelStyle(.iconOnly)
        }
        .tint(Accent.graphite)
        .disabled(profiles.isExporting)
        .accessibilityValue(profiles.person(current)?.name ?? "")
        .accessibilityIdentifier("today.profiles")
    }

    /// A change of person takes this button away, and the menu is still folding back into it
    /// when a choice is reported. Done on that beat, about one change in twenty left UIKit
    /// waiting for good on an animation whose view had gone; a moment later, none in ninety.
    private func closing(_ change: @escaping () -> Void) {
        Task {
            try? await Task.sleep(for: .milliseconds(150))
            change()
        }
    }
}
