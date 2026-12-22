// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftData
import SwiftUI

/// The app above whoever is using it: which profile is on screen, which tab, and what
/// arrives from outside. The tabs below are rebuilt from nothing when the profile changes;
/// nothing here is.
struct AppRootView: View {
    @Environment(Profiles.self) private var profiles
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var selection = RootTabView.launchTab

    var body: some View {
        RootTabView(selection: $selection)
            .world(of: profiles.active)
            // A shared routine, arriving from outside. `isRoutineLink` is asked FIRST so
            // a link for some other handler is left alone.
            //
            // The URL goes into the store's INBOX and `TodayView` presents it. Presenting
            // from here tore down whichever full-screen cover a descendant had up (a
            // running session died unlogged, a dirty builder lost its edits), because
            // both views resolve to the same presenting controller; only TodayView can
            // see its own covers.
            //
            // Onto Today FIRST, where the import lands.
            .onOpenURL { url in
                guard RoutineShare.isRoutineLink(url) else { return }
                withAnimation(Motion.state(reduceMotion)) { selection = 0 }
                profiles.active.templates.receiveShareLink(url)
            }
            #if DEBUG
            // Headless: `-openShareLink <url>` delivers a routine link with no system
            // "Open in…" prompt to tap through (`simctl openurl` raises one).
            .task {
                let args = ProcessInfo.processInfo.arguments
                if let i = args.firstIndex(of: "-openShareLink"), i + 1 < args.count,
                   let url = URL(string: args[i + 1]), RoutineShare.isRoutineLink(url) {
                    profiles.active.templates.receiveShareLink(url)
                }
            }
            #endif
    }
}

extension View {
    /// Everything a screen reads that belongs to one person, and their identity OUTERMOST.
    ///
    /// The id is what makes a change of person safe: it throws away every `@Query`, every
    /// row and every scrap of view state in one step, so no view is ever left holding a
    /// row from one database while its environment points at another.
    func world(of profile: Profile) -> some View {
        environment(profile.templates)
            .environment(profile.personal)
            .modelContainer(profile.container)
            .id(profile.id)
    }
}
