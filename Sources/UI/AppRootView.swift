// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftData
import SwiftUI
import UIKit

/// The app above whoever is using it: which profile is on screen, which tab, and what
/// arrives from outside. The tabs below are rebuilt from nothing when the profile changes;
/// nothing here is.
struct AppRootView: View {
    @Environment(Profiles.self) private var profiles
    @Environment(ReminderTaps.self) private var reminderTaps
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var selection = RootTabView.launchTab
    /// What the tab bar takes off the bottom of a screen, and the height of the Undo bar
    /// that stands on it.
    @State private var tabBarInset: CGFloat = 0
    @State private var undoBarHeight: CGFloat = 0
    @State private var undoTick = 0
    /// A shared routine that something on another tab is in the way of.
    @State private var heldLink: URL?

    var body: some View {
        RootTabView(selection: $selection, bottomInset: $tabBarInset,
                    undoRoom: profiles.lastDeleted == nil ? 0 : undoBarHeight + 8)
            .world(of: profiles.active)
            .environment(\.extraName, profiles.extraName)
            .overlay(alignment: .bottom) { undoBar }
            // The window's side column (the Duo's vertical bar), read once for every tab and
            // every page they push — see `SideColumns`.
            .readsSideColumns()
            // Ceiling only: clamping the FLOOR forces reduced text back up to Large; the
            // ceiling protects the runner's fixed-height hero. The app's ONE clamp —
            // never re-clamp downstream.
            .dynamicTypeSize(...DynamicTypeSize.accessibility3)
            .tint(Accent.graphite)   // chrome is ink; bleu and red carry the signals
            .modifier(ProfilePrompts())
            .task(id: reminderTaps.isPending) { await answerReminderTap() }
            // A shared routine, arriving from outside. `isRoutineLink` is asked FIRST so
            // a link for some other handler is left alone.
            //
            // The URL goes into the store's INBOX and `TodayView` presents it. Presenting
            // from here tore down whichever full-screen cover a descendant had up (a
            // running session died unlogged, a dirty builder lost its edits), because
            // both views resolve to the same presenting controller; only TodayView can
            // see its own covers. It cannot see another tab's, so a link waits here while
            // there is one: a max test or an import would go the same way.
            .onOpenURL { url in
                guard RoutineShare.isRoutineLink(url) else { return }
                heldLink = url
            }
            .task(id: heldLink) { await deliverHeldLink() }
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

    // MARK: - Somebody deleted

    /// Outside the profile's identity, because the delete it answers is what changed it.
    private var undoBar: some View {
        VStack(spacing: 0) {
            Spacer(minLength: 0)
            if let person = profiles.lastDeleted {
                UndoBar(message: String(localized: "\(person.name) deleted")) {
                    profiles.undoDelete()
                    undoTick += 1
                }
                .onGeometryChange(for: CGFloat.self, of: { $0.size.height }) { undoBarHeight = $0 }
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        // 8 above the tab strip, like every other Undo bar.
        .padding(.bottom, tabBarInset + 8)
        .ignoresSafeArea(edges: .bottom)
        .animation(Motion.state(reduceMotion), value: profiles.lastDeleted)
        .sensoryFeedback(.success, trigger: undoTick)
    }

    // MARK: - A shared routine

    /// Onto Today FIRST, where the import lands.
    private func deliverHeldLink() async {
        guard let url = heldLink else { return }
        // On Today, `TodayView` does the waiting.
        if selection != 0 { await clear(of: { isAnythingPresented }) }
        guard !Task.isCancelled else { return }
        withAnimation(Motion.state(reduceMotion)) { selection = 0 }
        profiles.active.templates.receiveShareLink(url)
        heldLink = nil
    }

    // MARK: - A reminder tap

    /// The reminders are yours, so a tap on one asks for you. Answered only once nothing is
    /// presented: a change of person rebuilds the tabs, and under a max test that would
    /// throw the pulls away. It never moves you to another tab either.
    private func answerReminderTap() async {
        guard reminderTaps.isPending else { return }
        if profiles.active.id != .own { await clear(of: { isAnythingUp }) }
        guard !Task.isCancelled else { return }
        if reminderTaps.claim() { profiles.show(.own) }
    }

    /// Returns once nothing is in the way.
    ///
    /// Nobody is told when something has been dismissed, so this looks again, and only for
    /// as long as a tap or a link is waiting. Twice in a row, because one thing closing is
    /// often the next one opening: a sheet that ends in the test it set up.
    private func clear(of isInTheWay: () -> Bool) async {
        var wasClear = false
        while !Task.isCancelled {
            let isClear = !isInTheWay()
            if isClear && wasClear { return }
            wasClear = isClear
            try? await Task.sleep(for: .milliseconds(300))
        }
    }

    /// Every cover, sheet and alert in any tab, and a routine still waiting to be shown.
    /// Imports run inside one of those, and so do exports but one.
    private var isAnythingUp: Bool {
        let templates = profiles.active.templates
        return heldLink != nil || templates.pendingImport != nil || templates.pendingImportError != nil
            || isAnythingPresented
    }

    private var isAnythingPresented: Bool {
        profiles.isExporting || UIApplication.shared.isPresentingAnything
    }
}

extension UIApplication {
    var isPresentingAnything: Bool {
        connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows)
            .contains { $0.rootViewController?.isPresentingAnything == true }
    }
}

private extension UIViewController {
    /// Itself or anything inside it: a presentation usually climbs to the root, but one made
    /// in its own context stays where it was asked for.
    var isPresentingAnything: Bool {
        presentedViewController != nil || children.contains { $0.isPresentingAnything }
    }
}

private struct ExtraNameKey: EnvironmentKey {
    static var defaultValue: String? { nil }
}

extension EnvironmentValues {
    /// Whose training is on screen, while it is not yours: the three tabs and wherever a
    /// number is taken or saved say it, exported files carry it, and there are no reminders
    /// to set. Set once, by `AppRootView`.
    var extraName: String? {
        get { self[ExtraNameKey.self] }
        set { self[ExtraNameKey.self] = newValue }
    }
}

extension String {
    /// A screen's second line, led by whose training it shows while that is not yours.
    func naming(_ extraName: String?) -> String {
        guard let extraName else { return self }
        return isEmpty ? extraName : "\(extraName) · \(self)"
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
