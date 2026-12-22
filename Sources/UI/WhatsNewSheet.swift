// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftUI
import UIKit

/// The news of this release: five things, a line each. The next release that has news
/// replaces the rows and raises `WhatsNew.current`.
struct WhatsNewSheet: View {
    var onClose: () -> Void

    @Environment(\.dynamicTypeSize) private var typeSize
    /// Measured, so the sheet is as tall as what it says.
    @State private var contentHeight: CGFloat = 0
    @State private var buttonHeight: CGFloat = 0

    var body: some View {
        // The button stands under the scroll, not over it, so no line ever passes behind it.
        VStack(spacing: 0) {
            ScrollView { news }
                .scrollBounceBehavior(.basedOnSize)
            PrimaryGlassButton(title: String(localized: "Continue"), action: onClose)
                .accessibilityIdentifier("whatsNew.continue")
                .padding(.horizontal, Metrics.hPadding)
                .padding(.top, 8)
                .padding(.bottom, 16)
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { buttonHeight = $0 }
        }
        .background { AppBackground() }
        .presentationDetents([detent])
        .presentationSizing(.form.fitted(horizontal: false, vertical: true))
    }

    private var news: some View {
        VStack(alignment: .leading, spacing: 18) {
            Text("What's new")
                .font(.system(.title2, weight: .bold))
                .foregroundStyle(Ink.primary)
                .accessibilityAddTraits(.isHeader)
            row(.hand, String(localized: "Rest after both hands"),
                String(localized: "Left, right, then rest. Choose it when you edit a routine."))
            row(.symbol("glyph.profile"), String(localized: "Profiles"),
                String(localized: "Train and test other people, each with their own history."))
            row(.block, String(localized: "Your own exercises"),
                String(localized: "Wrists, biceps, anything. Tap Other… when you pick a grip."))
            row(.pair, String(localized: "Left and right"),
                String(localized: "Compare your hands after a session and in the max chart."))
            row(.symbol("glyph.export"), String(localized: "Backup"),
                String(localized: "Move your training to another device, from Settings."))
            Text("The break between sets now includes the lead-in.")
                .font(.system(.footnote))
                .foregroundStyle(Ink.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, Metrics.hPadding)
        .padding(.top, 28)
        .padding(.bottom, 8)
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { contentHeight = $0 }
    }

    private var detent: PresentationDetent {
        guard !typeSize.isAccessibilitySize else { return .large }
        guard contentHeight > 0, buttonHeight > 0 else { return .height(Self.estimatedHeight) }
        return .height(contentHeight + buttonHeight)
    }

    /// Close to the real one, so the sheet does not open tall and then shrink.
    private static let estimatedHeight: CGFloat = 560

    private func row(_ mark: WhatsNewMark.Drawing, _ name: String, _ line: String) -> some View {
        HStack(alignment: .top, spacing: 14) {
            WhatsNewMark(drawing: mark)
            VStack(alignment: .leading, spacing: 2) {
                Text(name)
                    .font(.system(.body, weight: .semibold))
                    .foregroundStyle(Ink.primary)
                Text(line)
                    .font(.system(.subheadline))
                    .foregroundStyle(Ink.secondary)
            }
            .fixedSize(horizontal: false, vertical: true)
        }
        .accessibilityElement(children: .combine)
    }
}

/// The app's own marks, all on the tile a grip stands on in Benchmarks and all in ink.
private struct WhatsNewMark: View {
    enum Drawing {
        /// A hand on its way back, as the rest screen draws it.
        case hand
        /// An exercise with a name of its own.
        case block
        /// Left filled, right hollow, as in the builder's strip.
        case pair
        case symbol(String)
    }

    let drawing: Drawing

    @ScaledMetric(relativeTo: .body) private var scaledTile: CGFloat = 40
    /// Capped: the words need the width at the largest sizes.
    private var tile: CGFloat { min(scaledTile, 56) }
    private var finger: CGFloat { tile * 0.14 }
    private var gap: CGFloat { tile * 0.06 }

    var body: some View {
        RoundedRectangle(cornerRadius: 10, style: .continuous)
            .fill(Ink.tertiary.opacity(0.16))
            .frame(width: tile, height: tile)
            .overlay { mark.foregroundStyle(Accent.graphite) }
            .accessibilityHidden(true)
    }

    @ViewBuilder
    private var mark: some View {
        switch drawing {
        case .hand:
            HStack(alignment: .bottom, spacing: gap) {
                ForEach(HandGeometry.lengthFactor, id: \.self) { length in
                    let height = finger * HandGeometry.barAspect * length
                    Capsule().opacity(0.25)
                        .overlay(alignment: .bottom) { Rectangle().frame(height: height * 0.55) }
                        .clipShape(Capsule())
                        .frame(width: finger, height: height)
                }
            }
        case .block:
            let mark = HandGeometry.plainMark(finger: finger, gap: gap)
            RoundedRectangle(cornerRadius: finger / 2, style: .continuous)
                .frame(width: mark.width, height: mark.height)
        case .pair:
            HStack(spacing: gap) {
                Capsule().frame(width: finger * 1.5, height: finger * 3)
                Capsule().strokeBorder(lineWidth: 1.5).frame(width: finger * 1.5, height: finger * 3)
            }
        case .symbol(let name):
            Image(name).font(.system(size: tile * 0.5))
        }
    }
}

// MARK: - When

/// Shows the news over Today, once nothing else is up or waiting. On Today and nowhere
/// higher: a sheet put up from the root would take away a cover this screen has up.
struct WhatsNewPrompt: ViewModifier {
    /// Nothing Today itself presents is up.
    var isFree: Bool
    var onClose: () -> Void

    @Environment(WhatsNew.self) private var whatsNew: WhatsNew?
    @Environment(ReminderTaps.self) private var reminderTaps: ReminderTaps?
    @Environment(TemplateStore.self) private var templates
    @Environment(\.scenePhase) private var scenePhase

    func body(content: Content) -> some View {
        content
            .task(id: isLooking) { await showOnceClear() }
            .sheet(isPresented: Binding(get: { whatsNew?.isUp == true },
                                        set: { if !$0 { whatsNew?.isUp = false } }),
                   onDismiss: onClose) {
                WhatsNewSheet { whatsNew?.isUp = false }
                    .onAppear { whatsNew?.appeared() }
            }
    }

    /// The scene is not active under the system's own permission questions.
    private var isLooking: Bool { whatsNew?.isDue == true && isFree && scenePhase == .active }

    /// Twice in a row, like a reminder tap's wait: one thing closing is often the next one
    /// opening. Leaving Today ends the task.
    private func showOnceClear() async {
        guard isLooking else { return }
        var wasClear = false
        while !Task.isCancelled {
            let isClear = !isSomethingFirst
            if isClear, wasClear {
                // Still there with nothing up: its save failed, and the next launch asks again.
                guard templates.unsavedSessions.offered.isEmpty else { return }
                whatsNew?.isUp = true
                return
            }
            wasClear = isClear
            try? await Task.sleep(for: .milliseconds(300))
        }
    }

    private var isSomethingFirst: Bool {
        reminderTaps?.isPending == true
            || templates.pendingImport != nil || templates.pendingImportError != nil
            || UIApplication.shared.connectedScenes
                .compactMap { $0 as? UIWindowScene }
                .flatMap(\.windows)
                .contains { $0.rootViewController?.isPresentingAnything == true }
    }
}
