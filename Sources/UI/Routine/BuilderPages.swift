// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftUI

// MARK: - The builder's pages
//
// See `RoutineBuilderView`: one view for creating and editing, three pages. Creating walks
// them with Next and Back under page dots; editing jumps with a segmented switcher.

/// The three pages, in the order creating walks them.
enum BuilderPage: Int, CaseIterable, Identifiable {
    case rhythm, sets, schedule

    var id: Int { rawValue }

    var title: String {
        switch self {
        case .rhythm:   String(localized: "Rhythm")
        case .sets:     String(localized: "Sets")
        case .schedule: String(localized: "Schedule")
        }
    }

    var next: BuilderPage? { BuilderPage(rawValue: rawValue + 1) }
    var previous: BuilderPage? { BuilderPage(rawValue: rawValue - 1) }
}

#if DEBUG
/// Headless states for `simctl` screenshots, which cannot tap: `-builderPage N`,
/// `-builderExpandSet N`, `-builderSeedSets N`, `-builderCustomTiming N`, `-builderSameReminders`,
/// `-builderScrollTo expanded|end`, `-builderOpenTarget`,
/// `-builderTargetBasis routine|set|kilograms|none` (with `-builderSeedSets`).
enum BuilderDebug {
    static func string(_ flag: String) -> String? {
        let args = ProcessInfo.processInfo.arguments
        guard let i = args.firstIndex(of: flag), i + 1 < args.count else { return nil }
        return args[i + 1]
    }

    static func int(_ flag: String) -> Int? { string(flag).flatMap(Int.init) }
}
#endif

// MARK: - Page dots

/// Where you are in the three pages while creating. Not a control: Back and Next are.
struct BuilderPageDots: View {
    let current: BuilderPage

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        HStack(spacing: 6) {
            ForEach(BuilderPage.allCases) { page in
                Capsule()
                    .fill(page == current ? Accent.graphite : Ink.tertiary.opacity(0.45))
                    .frame(width: page == current ? 18 : 6, height: 6)
            }
        }
        .animation(Motion.state(reduceMotion), value: current)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(String(localized: "\(current.title), page \(current.rawValue + 1) of 3"))
    }
}

// MARK: - The routine's target

/// The load every set follows unless it says otherwise: a percentage, so one band lands on
/// the right kilograms for every grip at once, or the same kilograms for all of them (Nuri,
/// 2026-12-22). Two short questions, what kind and how much, so the first thing it shows is
/// three chips.
///
/// Shut by default, like `TargetBandRow`: the header states the load.
struct RoutineTargetRow: View, Equatable {
    /// The routine's percentage, nil = none.
    let band: ClosedRange<Double>?
    /// The routine's kilograms, nil = none. Never beside a percentage: setting one clears
    /// the other.
    let kilograms: ClosedRange<Double>?
    /// Some set carries a target of its own, so "None" here is not the whole story.
    let setsVary: Bool
    /// Which max the band is of — nil is the peak. See `SetPlan.targetMaxSeconds`.
    let basis: Int?
    /// Timed lengths to offer beside "Peak max" — see `MaxBasisChips`.
    let basisOptions: [Int]
    /// What the band is a percentage OF: the max, or critical force. See `TargetBasis`.
    let targetBasis: TargetBasis
    /// Some grip in the routine has a critical force on file. Without one the band is of the
    /// max, and there is nothing to choose.
    let hasCriticalForce: Bool
    /// Writes the routine's percentage, or none; the kilograms go either way.
    let onChange: (ClosedRange<Double>?) -> Void
    let onKilogramsChange: (ClosedRange<Double>) -> Void
    let onBasisChange: (Int?) -> Void
    let onTargetBasisChange: (TargetBasis) -> Void
    /// The open row grew: bring it into view, or its choices stay under the Next button.
    let onReveal: () -> Void

    nonisolated static func == (a: Self, b: Self) -> Bool {
        a.band == b.band && a.kilograms == b.kilograms && a.setsVary == b.setsVary
            && a.basis == b.basis && a.basisOptions == b.basisOptions
            && a.targetBasis == b.targetBasis && a.hasCriticalForce == b.hasCriticalForce
    }

    private var ofCriticalForce: Bool { targetBasis == .criticalForce }

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.weightUnit) private var weightUnit
    @State private var expanded = false
    /// Custom was tapped. Read `isCustom`: a percentage no preset holds is custom however the
    /// row came by it.
    @State private var custom = false
    private var isCustom: Bool {
        custom || (band != nil && !Self.bands.contains { $0.range == band })
    }

    private static let bands: [(label: String, range: ClosedRange<Double>)] = [
        ("15–25", 0.15...0.25),
        ("20–30", 0.20...0.30),
        ("40–60", 0.40...0.60),
        ("80–100", 0.80...1.00),
    ]

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            header
            if expanded {
                kindChips
                // A step further down than chip from chip: how much is the next question.
                if band != nil { percentEditor.padding(.top, 6) }
                if kilograms != nil { kilogramEditor }
                if band != nil, !ofCriticalForce, !basisOptions.isEmpty {
                    MaxBasisChips(selection: basis, options: basisOptions, onSelect: onBasisChange)
                }
            }
        }
        // By a row's height or more: closing, and a number turning into a field, never move
        // the page.
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { old, new in
            if expanded, new > old + 30 { onReveal() }
        }
        .onAppear {
            #if DEBUG
            // Headless screenshots: `-builderOpenTarget` opens the editor on appear.
            if ProcessInfo.processInfo.arguments.contains("-builderOpenTarget") { expanded = true }
            #endif
        }
    }

    /// What the target is OF. Critical force only once there is one to be a percentage of.
    private var kindChips: some View {
        ChipGrid(base: 3, lastFillsRow: true) {
            Chip(title: String(localized: "None"), isSelected: band == nil && kilograms == nil && !setsVary) {
                custom = false
                onChange(nil)
            }
            Chip(title: String(localized: "% of max"), isSelected: band != nil && !ofCriticalForce) {
                choosePercent(.max)
            }
            Chip(title: weightUnit.symbol, isSelected: kilograms != nil) {
                guard kilograms == nil else { return }
                custom = false
                onKilogramsChange(startingKilograms)
            }
            .accessibilityLabel(weightUnit.name)
            if hasCriticalForce || ofCriticalForce {
                Chip(title: String(localized: "% of critical force"), isSelected: band != nil && ofCriticalForce) {
                    choosePercent(.criticalForce)
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel(String(localized: "Target load unit"))
    }

    private var percentEditor: some View {
        VStack(alignment: .leading, spacing: 10) {
            ChipGrid(base: 3, lastFillsRow: true) {
                ForEach(Self.bands, id: \.label) { option in
                    Chip(title: String(localized: "\(option.label) %"),
                         isSelected: band == option.range && !isCustom) {
                        custom = false
                        onChange(option.range)
                    }
                }
                Chip(title: String(localized: "Custom"), isSelected: isCustom) { custom = true }
            }
            if isCustom {
                // Write-through, so a held repeat reads back its own last step.
                let cache = WriteThroughValue(band ?? 0.20...0.30)
                IntValueRow(title: String(localized: "From"), unit: "%",
                            value: percentBinding(\.lowerBound, cache), range: 1...100,
                            limit: 1...100, control: .stepper)
                IntValueRow(title: String(localized: "To"), unit: "%",
                            value: percentBinding(\.upperBound, cache), range: 1...100,
                            limit: 1...100, control: .stepper)
            }
        }
    }

    @ViewBuilder
    private var kilogramEditor: some View {
        let cache = WriteThroughValue(kilograms ?? startingKilograms)
        kilogramRow(String(localized: "From"), \.lowerBound, cache)
        kilogramRow(String(localized: "To"), \.upperBound, cache)
    }

    private func kilogramRow(_ title: String, _ edge: KeyPath<ClosedRange<Double>, Double>,
                             _ cache: WriteThroughValue<ClosedRange<Double>>) -> some View {
        let limit = amountRange
        return ValueRow(title: title, unit: weightUnit.symbol, value: kilogramBinding(edge, cache),
                        range: limit, step: weightUnit == .kg ? 0.5 : 1, decimals: 1,
                        control: .stepper, spokenUnit: weightUnit.spokenName)
    }

    /// In the unit on screen, in whole steps of it.
    private var amountRange: ClosedRange<Double> {
        (weightUnit == .kg ? 0.5 : 1)...weightUnit.fromKg(250).rounded(.down)
    }

    /// Where a typed load starts: light, and round numbers in the unit on screen.
    private var startingKilograms: ClosedRange<Double> {
        weightUnit == .kg ? 10...15 : weightUnit.toKg(25)...weightUnit.toKg(35)
    }

    private func choosePercent(_ kind: TargetBasis) {
        guard band != nil else {
            custom = false
            onChange(0.20...0.30)
            if kind != targetBasis { onTargetBasisChange(kind) }
            return
        }
        // The same numbers of something else: what moves is the kilograms.
        guard kind != targetBasis else { return }
        onTargetBasisChange(kind)
    }

    private var header: some View {
        Button {
            // Opens at its full height in one step, because the page can only glide to a height
            // it already has: the glide is the one movement. Closing animates as ever.
            withAnimation(expanded ? Motion.state(reduceMotion) : nil) { expanded.toggle() }
        } label: {
            // Stacked at accessibility sizes, where "20–30 %" beside the label truncated.
            let layout = typeSize.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
                : AnyLayout(HStackLayout(spacing: 8))
            layout {
                VStack(alignment: .leading, spacing: 1) {
                    Text("Target load")
                        .font(.system(.subheadline, weight: .medium))
                        .foregroundStyle(Ink.primary)
                        .fixedSize(horizontal: false, vertical: true)
                    if band != nil, ofCriticalForce {
                        Text("of your critical force")
                            .font(.system(.caption))
                            .foregroundStyle(Ink.secondary)
                    } else if let basis, band != nil {
                        Text("of your \(basis) s max")
                            .font(.system(.caption))
                            .foregroundStyle(Ink.secondary)
                    }
                }
                HStack(spacing: 8) {
                    Spacer(minLength: 8)
                    Text(valueText)
                        .font(.system(.title3, weight: .semibold))
                        .monospacedDigit()
                        .contentTransition(.numericText())
                        .foregroundStyle(band == nil && kilograms == nil ? Ink.tertiary : Ink.primary)
                        // One line, always: at AX3 on a 13 mini "18–22 %" broke and left
                        // the "%" alone under the numbers.
                        .lineLimit(1)
                        .minimumScaleFactor(typeSize.isAccessibilitySize ? 0.5 : 0.8)
                    Image(systemName: expanded ? "chevron.up" : "chevron.down")
                        .font(.system(.footnote, weight: .semibold))
                        .foregroundStyle(Ink.tertiary)
                }
            }
            .frame(maxWidth: .infinity, minHeight: 44)
            .contentShape(.rect)
        }
        .buttonStyle(PressFeedbackButtonStyle())
        .accessibilityLabel(String(localized: "Target load"))
        .accessibilityValue(band != nil && ofCriticalForce
                            ? String(localized: "\(valueText), of your critical force")
                            : basis.map { band != nil ? String(localized: "\(valueText), of your \($0) second max") : valueText }
                            ?? valueText)
    }

    private var valueText: String {
        if let kilograms { return weightUnit.bandText(kilograms) }
        if let band {
            return "\(Int(saturating: (band.lowerBound * 100).rounded()))–\(Int(saturating: (band.upperBound * 100).rounded())) %"
        }
        return setsVary ? String(localized: "Per set") : String(localized: "None")
    }

    private func percentBinding(_ edge: KeyPath<ClosedRange<Double>, Double>,
                                _ cache: WriteThroughValue<ClosedRange<Double>>) -> Binding<Int> {
        Binding(
            get: { Int(saturating: (cache.value[keyPath: edge] * 100).rounded()) },
            set: { new in
                // Stepping onto a preset's numbers must not take the steppers away.
                custom = true
                let current = cache.value
                let value = Double(min(max(new, 1), 100)) / 100
                let lo = edge == \.lowerBound ? value : current.lowerBound
                let hi = edge == \.upperBound ? value : current.upperBound
                cache.value = min(lo, hi)...max(lo, hi)
                onChange(cache.value)
            })
    }

    private func kilogramBinding(_ edge: KeyPath<ClosedRange<Double>, Double>,
                                 _ cache: WriteThroughValue<ClosedRange<Double>>) -> Binding<Double> {
        Binding(
            get: { weightUnit.fromKg(cache.value[keyPath: edge]) },
            set: { typed in
                let current = cache.value
                let value = weightUnit.toKg(typed)
                // Past the other end moves it too, so From and To never swap.
                cache.value = edge == \.lowerBound
                    ? value...max(value, current.upperBound)
                    : min(value, current.lowerBound)...value
                onKilogramsChange(cache.value)
            })
    }
}
