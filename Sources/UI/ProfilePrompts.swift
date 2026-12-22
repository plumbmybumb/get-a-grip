// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftUI

/// What changing person asks and says. Hung ABOVE the tabs: a name saved here puts somebody
/// else on screen, and a dialog belonging to the screen that goes would go with it.
///
/// One alert each, so a title never changes under an alert on its way out.
struct ProfilePrompts: ViewModifier {
    @Environment(Profiles.self) private var profiles
    @State private var name = ""

    func body(content: Content) -> some View {
        content
            .onChange(of: profiles.naming) { _, asked in
                switch asked {
                case .add: name = ""
                case .rename: name = profiles.person(profiles.active.id)?.givenName ?? ""
                case nil: break
                }
            }
            .alert("Add a profile", isPresented: asking(.add)) {
                nameField { profiles.add(name) }
            } message: {
                Text("Stays on this device, not in iCloud.")
            }
            .alert("Rename", isPresented: asking(.rename)) {
                nameField { profiles.rename(name) }
            }
            .alert("Couldn't open this profile", isPresented: saying(.couldNotOpen)) {
                Button("OK", role: .cancel) {}
            }
            .alert("Couldn't save. Try again.", isPresented: saying(.couldNotSave)) {
                Button("OK", role: .cancel) {}
            }
    }

    @ViewBuilder
    private func nameField(onSave: @escaping () -> Void) -> some View {
        TextField("Profile name", text: $name)
            .textInputAutocapitalization(.words)
        Button("Cancel", role: .cancel) {}
        Button("Save", action: onSave)
            .disabled(RoutineShare.sanitizedName(name).isEmpty)
    }

    private func asking(_ what: Profiles.Naming) -> Binding<Bool> {
        Binding(get: { profiles.naming == what },
                set: { if !$0, profiles.naming == what { profiles.naming = nil } })
    }

    private func saying(_ what: Profiles.Problem) -> Binding<Bool> {
        Binding(get: { profiles.problem == what },
                set: { if !$0, profiles.problem == what { profiles.problem = nil } })
    }
}
