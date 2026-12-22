// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftData
import SwiftUI

/// What opens the test: a grip and how the hands take it, fixed at the tap.
struct CriticalForceTestRequest: Identifiable {
    let grip: GripSpec
    let hands: CriticalForceHands
    let id = UUID()
}

/// The critical force test, start to saved. A full-screen cover like the max test: the
/// phone is on a bench and both hands are on the edge.
///
/// Four screens in one place. SETUP (grip, hand, body weight once), the TEST (one
/// countdown, the trace, the plateau forming), the RESULT, and the words for a test that
/// ended without one. The test never pauses; see `CriticalForceTest`.
struct CriticalForceTestView: View {
    @Environment(DeviceStore.self) private var device
    @Environment(TemplateStore.self) private var templates
    @Environment(PersonalSettings.self) private var personal
    @Environment(\.dismiss) private var dismiss
    @Environment(\.extraName) private var extraName
    @Environment(\.weightUnit) private var weightUnit
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var typeSize

    @Query(sort: [SortDescriptor(\CriticalForceRecord.recordedAt)])
    private var records: [CriticalForceRecord]

    /// The visit: stage, hands, results and the flow between them. See `CriticalForceVisit`.
    @State private var visit: CriticalForceVisit
    @State private var editingGrip = false
    @State private var showingAbout = false
    @State private var alsoSaveMaxes = true
    @State private var saveFailed = false
    @State private var savedTick = 0
    /// The open region's top edge on screen, where the phase wash fades out.
    @State private var openTop: CGFloat = 0

    init(grip: GripSpec, hands: CriticalForceHands = .oneAtATime(first: .left)) {
        self.init(visit: CriticalForceVisit(grip: grip, hands: hands))
    }

    /// A visit already made, for a test that drives one behind the real screen.
    init(visit: CriticalForceVisit) {
        _visit = State(initialValue: visit)
    }

    private var stage: CriticalForceStage { visit.stage }
    private var session: CriticalForceSession { visit.session }
    private var grip: GripSpec { visit.grip }
    private var hands: CriticalForceHands { visit.hands }
    /// The hand on the gauge now.
    private var side: Side { visit.side }

    var body: some View {
        Group {
            switch stage {
            case .testing: testingScreen
            case .result: resultScreen
            case .setup, .ended: formScreen
            }
        }
        // Every change of screen moves on the house curve, whatever caused it: a tap, the
        // clock finishing a hand, a dropped gauge.
        .animation(Motion.state(reduceMotion), value: stage)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        // The field under everything, edge to edge: a cover's own backdrop is white.
        .background { AppBackground() }
        .interactiveDismissDisabled(stage == .testing)
        .sessionFeedback(.impact(weight: .medium, intensity: 0.7), trigger: visit.armings)
        .sensoryFeedback(.success, trigger: savedTick)
        .keepsScreenAwake()
        .onAppear {
            #if DEBUG
            if ProcessInfo.processInfo.arguments.contains("-startCriticalForce"),
               !device.state.isConnected { device.connect() }
            // Headless: the result screen without four minutes per hand. Each hand is the
            // demo gauge's all-out script run through the real engine, the second weaker.
            if ProcessInfo.processInfo.arguments.contains("-previewCriticalForceResult"),
               stage == .setup {
                visit.showPreviewResults(hands.sides.enumerated().compactMap { index, side in
                    DebugSeeding.mockCriticalForceTest(scale: index == 0 ? 1 : 0.93).map {
                        CriticalForceHandResult(side: side, result: $0.result, trace: $0.trace)
                    }
                })
            }
            #endif
        }
        .onChange(of: session.phase) { _, phase in visit.phaseChanged(phase) }
        .onChange(of: scenePhase) { _, phase in
            // Between hands nothing is measuring, so leaving the app costs nothing.
            guard visit.isMeasuring else { return }
            if phase == .active {
                // Bin what the radio buffered while away: it cannot be DRAWN. The test's
                // own readings are untouched; see `DeviceStore.dropStaleTrace`.
                device.dropStaleTrace()
            } else if BackgroundPausePolicy.pausesOnLeavingForeground(
                isBackground: phase == .background,
                isConnected: device.state.isConnected,
                sustainsBackgroundStreaming: device.gaugeCapabilities.sustainsBackgroundStreaming) {
                // The runner's own rule: a connected gauge keeps the app alive in the
                // background, so the test runs on (the cues still sound). Only when the
                // readings are about to stop does the test end.
                visit.leftApp()
            }
        }
        .onChange(of: device.state.isConnected, initial: true) { _, connected in
            visit.connectionChanged(isConnected: connected)
            #if DEBUG
            // Headless: `simctl` cannot tap Start. See `-previewCriticalForce` on Today.
            if connected, stage == .setup,
               ProcessInfo.processInfo.arguments.contains("-startCriticalForce") {
                visit.start(device: device)
            }
            #endif
        }
        .onDisappear { visit.teardown() }
    }

    // MARK: - Screens

    /// Setup and the words for a test with no result: a form, like every other editor.
    private var formScreen: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 18) {
                    switch stage {
                    case .ended(let message): ended(message)
                    default: setup
                    }
                }
                .padding(.top, 12)
                .padding(.horizontal, Metrics.hPadding)
                .padding(.bottom, Metrics.spacing)
                .frame(maxWidth: Metrics.maxContentWidth)
                .frame(maxWidth: .infinity)
            }
            .scrollBounceBehavior(.basedOnSize)
            // The body-weight keypad has no Return key; dragging the form puts it away.
            .scrollDismissesKeyboard(.interactively)
            .background { AppBackground() }
            .safeAreaInset(edge: .bottom) {
                formDock
                    .padding(.horizontal, Metrics.hPadding)
                    .padding(.bottom, 8)
                    .frame(maxWidth: Metrics.maxContentWidth)
                    .frame(maxWidth: .infinity)
            }
            .numberTitle("Critical force")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    if stage == .setup {
                        Button("Cancel") { dismiss() }
                            .accessibilityIdentifier("cf.cancel")
                    }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    if stage == .setup {
                        Button("About the test", systemImage: "info.circle") { showingAbout = true }
                            .labelStyle(.iconOnly)
                            .tint(Accent.graphite)
                            .accessibilityIdentifier("cf.about")
                    }
                }
            }
            .sheet(isPresented: $showingAbout) { CriticalForceAboutSheet() }
        }
    }

    /// **The test is the runner's screen**: the trace IS the screen, the numbers float on
    /// Liquid Glass above it, the pulls ride in their own glass pill, and the one control
    /// sits in a glass dock. The same parts as `RunnerView`'s stacked layout
    /// (`LiveTrace` lit, `PhaseWash`, `RunnerGlass`), so the two cannot drift apart.
    private var testingScreen: some View {
        fullScreen(washTint: CriticalForceTint.of(session.phase)) {
            CriticalForcePanel(session: session, grip: grip, side: side,
                               nextHandWord: visit.awaitingNextHand
                                   ? String(localized: "\(side.prompt) HAND NEXT") : nil)
            openRegion {
                LiveTrace(thresholdKg: session.phase == .armed ? CriticalForceRules.startKg : nil,
                          tint: CriticalForceTint.of(session.phase),
                          plot: ForceTraceView.PlotInsets(top: 12, bottom: 6, trailing: 8),
                          lit: true)
                    .accessibilityHidden(true)
            }
            // A LEAF that reads the session itself: the live bar moves several times a
            // second, and read here it rebuilt the whole screen with it (measured,
            // 2026-09-25). Between hands the pill is the NEXT hand's: empty.
            CriticalForceLivePlateau(session: session, isAwaitingNextHand: visit.awaitingNextHand)
            testingDock
        }
    }

    /// The result on the same stage: the numbers on glass, the pulls that made them in
    /// the open, the decision in the dock. With two hands the two numbers ARE the switch:
    /// tap a hand to see its pulls.
    private var resultScreen: some View {
        let summaries = visit.results.map { hand in
            (side: hand.side,
             summary: CriticalForceSummary(hand.result, maxKg: templates.maxTable.max(grip: grip.key, side: hand.side),
                                           bodyMassKg: personal.bodyWeightKg))
        }
        let shown = summaries.first { $0.side == visit.shownSide } ?? summaries.first
        return fullScreen(washTint: StatusTint.engaged) {
            Group {
                if summaries.count > 1 {
                    VStack(spacing: 14) {
                        NamedLine(name: extraName, line: String(localized: "CRITICAL FORCE")) { CapsLabel($0) }
                        HStack(spacing: 8) {
                            ForEach(summaries, id: \.side) { item in
                                CriticalForceHandColumn(side: item.side, summary: item.summary,
                                                        selected: item.side == shown?.side) {
                                    withAnimation(Motion.state(reduceMotion)) { visit.shownSide = item.side }
                                }
                            }
                        }
                        if let shown { CriticalForceStatsRow(summary: shown.summary) }
                    }
                } else if let shown {
                    CriticalForceHeadline(summary: shown.summary, name: extraName)
                }
            }
            .padding(16)
            .frame(maxWidth: .infinity)
            .accessibleGlass(nil, in: RunnerGlass.surfaceShape)
            .runnerFloatingShadow()
            openRegion {
                if let shown {
                    CriticalForcePullChart(summary: shown.summary)
                        .padding(.horizontal, Metrics.hPadding)
                        .padding(.vertical, 8)
                        .id(shown.side)
                }
            }
            resultDock
        }
    }

    /// The shared frame: a column at the phone's width, the phase wash hanging from the
    /// top of the screen to the open region, one `GlassEffectContainer` so every glass
    /// surface renders in a single pass. Scrolls only when accessibility text needs it.
    private func fullScreen<Content: View>(washTint: Color,
                                           @ViewBuilder content: () -> Content) -> some View {
        // Container spacing BELOW the column's 12 pt gaps: at 24 Liquid Glass read the
        // pill and the dock as one surface and bridged them.
        let column = GlassEffectContainer(spacing: 4) {
            VStack(spacing: 12) { content() }
        }
        .padding(.horizontal, Metrics.hPadding)
        .padding(.top, 8)
        .padding(.bottom, Metrics.spacing)
        .frame(maxWidth: Metrics.maxContentWidth)
        .frame(maxWidth: .infinity)
        // A scroll view ONLY at accessibility sizes, as in the runner: at ordinary sizes
        // it fits, and iOS 26's scroll edge effect painted a pale band under the dock.
        return Group {
            if typeSize.isAccessibilitySize {
                GeometryReader { geometry in
                    ScrollView {
                        column.frame(minHeight: geometry.size.height)
                    }
                    .scrollBounceBehavior(.basedOnSize)
                }
            } else {
                column
            }
        }
        // Claim the whole screen, so the backgrounds' `ignoresSafeArea` has an edge to
        // extend from: sized to the column, the home-indicator strip stayed white.
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background {
            PhaseWash(tint: washTint, length: openTop)
                .ignoresSafeArea()
        }
    }

    /// Where the curve runs in the clear, stretched to the screen's edges. Its top edge is
    /// where the phase wash fades out.
    private func openRegion<Content: View>(@ViewBuilder content: () -> Content) -> some View {
        let drawing = content()
        return Color.clear
            .frame(minHeight: 200, maxHeight: .infinity)
            .background { drawing.padding(.horizontal, -Metrics.hPadding) }
            .onGeometryChange(for: CGFloat.self) { $0.frame(in: .global).minY } action: { openTop = $0 }
    }

    // MARK: - Docks

    private var formDock: some View {
        VStack(spacing: 8) {
            switch stage {
            case .ended:
                DockTintedButton(String(localized: "Close"), tint: .graphite) { dismiss() }
            default:
                if !device.state.isConnected {
                    Text("Connect your gauge to test.")
                        .font(.system(.footnote, weight: .medium))
                        .foregroundStyle(Ink.secondary)
                        .padding(.top, 4)
                    GaugeConnectButton(connectTitle: String(localized: "Connect"))
                } else {
                    loadWarning
                    // The max test's dock, so the two measurement screens share one shape.
                    AdaptiveActionRow(spacing: 8) {
                        GaugeTareDockButton()
                        DockTintedButton(String(localized: "Start"), systemImage: "play.fill", tint: .bleu) {
                            visit.start(device: device)
                        }
                            .accessibilityIdentifier("cf.start")
                    }
                }
            }
        }
        .padding(8)
        .accessibleGlass(nil, in: RunnerGlass.surfaceShape)
        .runnerFloatingShadow()
        .accessibilityElement(children: .contain)
    }

    /// Why Start did nothing: the gauge is loaded, and it zeroes before a test.
    @ViewBuilder
    private var loadWarning: some View {
        if let kg = visit.loadOnGaugeKg {
            Text("There's \(weightUnit.text(kg)) on the gauge. Let go, then start.")
                .font(.system(.footnote, weight: .medium))
                .foregroundStyle(StatusTint.armed)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.top, 6)
        }
    }

    private var testingDock: some View {
        VStack(spacing: 8) {
            if visit.awaitingNextHand {
                Text("\(hands.sides[0].name) hand done. Unload the gauge, then start your \(side.name.lowercased()) hand.")
                    .font(.system(.footnote, weight: .medium))
                    .foregroundStyle(Ink.secondary)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.top, 6)
                loadWarning
                AdaptiveActionRow(spacing: 8) {
                    GaugeTareDockButton()
                    DockTintedButton(String(localized: "Start \(side.name.lowercased()) hand"),
                                     systemImage: "play.fill", tint: .bleu,
                                     enabled: device.state.isConnected) { visit.startNextHand(device: device) }
                        .accessibilityIdentifier("cf.startNextHand")
                }
                DockButton(String(localized: "Finish with \(hands.sides[0].name.lowercased()) hand only")) {
                    visit.finishEarlyBetweenHands()
                }
                .accessibilityIdentifier("cf.finishFirstHand")
            } else if session.phase == .armed {
                Text("The test starts when you pull. Pull as hard as you can.")
                    .font(.system(.footnote, weight: .medium))
                    .foregroundStyle(Ink.secondary)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.top, 6)
                // Setup on the first hand; between the hands on a later one, so a finished
                // hand is never discarded by it. See `CriticalForceVisit.back`.
                DockButton(String(localized: "Back"), systemImage: "chevron.left") { visit.back() }
                    .accessibilityIdentifier("cf.back")
            } else {
                CriticalForceStopButton(canKeep: session.canFinishEarly) { session.stop() }
            }
        }
        .padding(8)
        .accessibleGlass(nil, in: RunnerGlass.surfaceShape)
        .runnerFloatingShadow()
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("cf.dock")
    }

    /// Hands whose hardest pull beats that hand's own max on file (or has none).
    private var maxOffers: [MaxSave] {
        visit.results.compactMap { hand in
            beatsMax(hand.result, side: hand.side)
                ? .init(grip: grip, side: hand.side, kg: hand.result.peakKg, source: .measured) : nil
        }
    }

    private var resultDock: some View {
        VStack(spacing: 8) {
            if !maxOffers.isEmpty {
                Toggle(isOn: $alsoSaveMaxes) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(maxOffers.count == 1 ? "Save your hardest pull as a max" : "Save your hardest pulls as maxes")
                            .font(.system(.subheadline, weight: .semibold))
                            // Wraps rather than truncating beside the switch (XXXL, 13 mini).
                            .fixedSize(horizontal: false, vertical: true)
                        Text(maxOffers.map(offerLine).joined(separator: "\n"))
                            .font(.system(.footnote))
                            .foregroundStyle(Ink.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .tint(Accent.bleu)
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .accessibilityIdentifier("cf.alsoMax")
            }
            ForEach(visit.notes, id: \.self) { note in
                Text(note)
                    .font(.system(.footnote))
                    .foregroundStyle(StatusTint.armed)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, 12)
            }
            if saveFailed {
                Text("Couldn't save. Try again.")
                    .font(.footnote)
                    .foregroundStyle(Accent.alarm)
                    .multilineTextAlignment(.center)
            }
            AdaptiveActionRow(spacing: 8) {
                DockButton(String(localized: "Don't save")) { dismiss() }
                DockTintedButton(String(localized: "Save"), systemImage: "checkmark", tint: .graphite) { save() }
                    .accessibilityIdentifier("cf.save")
            }
        }
        .padding(8)
        .accessibleGlass(nil, in: RunnerGlass.surfaceShape)
        .runnerFloatingShadow()
        .accessibilityElement(children: .contain)
    }

    private func offerLine(_ offer: MaxSave) -> String {
        let hand = offer.side == .both ? String(localized: "Both hands") : offer.side.name
        if let old = templates.maxTable.exact(grip: grip.key, side: offer.side) {
            return String(localized: "\(hand): \(weightUnit.text(offer.kg)), up from \(weightUnit.text(old))")
        }
        return String(localized: "\(hand): \(weightUnit.text(offer.kg)), the first max on this grip")
    }

    // MARK: - Setup

    @ViewBuilder
    private var setup: some View {
        // **Glanceable, not a manual** (Nuri: "look at all that text"). The protocol is
        // one line, the instruction one more; everything else is behind the ⓘ.
        VStack(alignment: .leading, spacing: 6) {
            Text("24 pulls · 7 s on · 3 s off")
                .font(.system(.title2, weight: .semibold))
                .foregroundStyle(Ink.primary)
            Text("Pull as hard as you can. Let go at the bell.")
                .font(.system(.subheadline))
                .foregroundStyle(Ink.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.bottom, 4)

        gripRow
        if editingGrip { gripEditor }

        handPicker

        if personal.bodyWeightKg == nil { bodyWeightRow }
        lastTestLine
    }

    /// The routine builder's words for the hands, so "both" means one thing everywhere:
    /// both hands pulling together. One at a time is 24 pulls on one hand, then 24 on the
    /// other.
    private var handPicker: some View {
        @Bindable var visit = visit
        let handChoice = visit.handChoice
        return VStack(alignment: .leading, spacing: 8) {
            // Which hand goes first (or which hand), as a quiet menu in the label's row
            // rather than a second segmented control. Shared with the routine builder.
            HandsHeader(menuTitle: handChoice == .bothHands ? nil : sideMenuTitle,
                        side: $visit.pickedSide,
                        leftTitle: handChoice == .oneAtATime ? String(localized: "Left first") : String(localized: "Left"),
                        rightTitle: handChoice == .oneAtATime ? String(localized: "Right first") : String(localized: "Right"),
                        menuIdentifier: "cf.side")
            Picker("Hands", selection: $visit.handChoice) {
                Text("One at a time").tag(CriticalForceHandChoice.oneAtATime)
                Text("Both hands").tag(CriticalForceHandChoice.bothHands)
                Text("One hand").tag(CriticalForceHandChoice.single)
            }
            .pickerStyle(.segmented)
            .accessibilityIdentifier("cf.hands")
            .accessibilityHint(handExplainer)
        }
    }

    private var sideMenuTitle: String {
        switch visit.handChoice {
        case .oneAtATime: visit.pickedSide == .right ? String(localized: "Right first") : String(localized: "Left first")
        default: visit.pickedSide.name
        }
    }

    private var handExplainer: String {
        switch visit.handChoice {
        case .oneAtATime:
            String(localized: "24 pulls on one hand, then 24 on the other. About 8 minutes, one result per hand.")
        case .bothHands:
            String(localized: "Both hands pull together through the gauge. One result.")
        case .single:
            String(localized: "Test one hand only.")
        }
    }

    private var gripRow: some View {
        Button {
            withAnimation(Motion.state(reduceMotion)) { editingGrip.toggle() }
        } label: {
            let glyph = FingerGlyph(fingers: grip.fingers, position: grip.position, dot: 8, gap: 3)
                .accessibilityHidden(true)
            let words = VStack(alignment: .leading, spacing: 2) {
                CapsLabel(String(localized: "GRIP"))
                Text(grip.displayName)
                    .font(.system(.headline))
                    .foregroundStyle(Ink.primary)
            }
            let action = Text(editingGrip ? "Done" : "Change")
                .font(.system(.subheadline, weight: .semibold))
                .foregroundStyle(Accent.graphite)
            Group {
                // Accessibility sizes STACK, one thing per line: between the glyph and
                // "Change" the words kept a sliver of the row and "GRIP" broke at AX3, and
                // beside the glyph alone "Change" broke in turn on a 13 mini.
                if typeSize.isAccessibilitySize {
                    VStack(alignment: .leading, spacing: 6) {
                        glyph
                        words.fixedSize(horizontal: false, vertical: true)
                        action
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                } else {
                    HStack(spacing: 12) {
                        glyph
                        words
                        Spacer(minLength: 8)
                        action
                    }
                }
            }
            .padding(14)
            .frame(minHeight: 60)
            .background(Ink.primary.opacity(0.05),
                        in: RoundedRectangle(cornerRadius: Metrics.radiusInner, style: .continuous))
            .contentShape(.rect(cornerRadius: Metrics.radiusInner))
        }
        .buttonStyle(PressFeedbackButtonStyle())
        .accessibilityIdentifier("cf.grip")
    }

    /// The same three controls as a new max: a grip is a value, built here, never picked
    /// from a library.
    private var gripEditor: some View {
        @Bindable var visit = visit
        return VStack(alignment: .leading, spacing: 18) {
            if !gripChoices.isEmpty {
                ScrollView(.horizontal) {
                    HStack(spacing: 8) {
                        ForEach(gripChoices, id: \.key) { candidate in
                            let selected = candidate.key == grip.key
                            Button {
                                withAnimation(Motion.state(reduceMotion)) { visit.grip = candidate }
                            } label: {
                                HStack(spacing: 8) {
                                    FingerGlyph(fingers: candidate.fingers, position: candidate.position,
                                                dot: 5.5, gap: 2)
                                    Text(candidate.shortName)
                                        .font(.system(.caption, weight: .semibold))
                                        .fixedSize()
                                }
                                .foregroundStyle(selected ? Ink.primary : Ink.secondary)
                                .padding(.horizontal, 12)
                                .frame(minHeight: 44)
                                .background(Ink.primary.opacity(selected ? 0.10 : 0.04),
                                            in: RoundedRectangle(cornerRadius: Metrics.radiusInner, style: .continuous))
                                .contentShape(.rect(cornerRadius: Metrics.radiusInner))
                            }
                            .buttonStyle(PressFeedbackButtonStyle())
                            .accessibilityLabel(candidate.spoken)
                            .accessibilityAddTraits(selected ? [.isSelected] : [])
                        }
                    }
                    .padding(.vertical, 2)
                }
                .scrollIndicators(.hidden)
                .scrollBounceBehavior(.basedOnSize)
            }
            if !grip.position.isExercise {
                IntValueRow(title: String(localized: "Edge"), unit: String(localized: "mm"),
                            value: $visit.grip.edgeMM, range: 4...45, limit: GripSpec.edgeRange,
                            presets: [6, 10, 20, 30])
                VStack(alignment: .leading, spacing: 8) {
                    CapsLabel(String(localized: "FINGERS"))
                    FingerPips(fingers: $visit.grip.fingers, position: grip.position)
                }
            }
            VStack(alignment: .leading, spacing: 8) {
                CapsLabel(String(localized: "POSITION"))
                PositionChipRow(grip: $visit.grip)
            }
        }
        .transition(.opacity)
    }

    /// Grips already tested come first, then the ones your routines train.
    private var gripChoices: [GripSpec] {
        var seen = Set<String>()
        var out: [GripSpec] = []
        for g in records.reversed().map(\.grip) + templates.recentGrips where seen.insert(g.key).inserted {
            out.append(g)
        }
        return out
    }

    /// Only until it is set: asked once, then it lives in Settings. Typed, never a
    /// slider. Left empty, the test saves without it and asks again next time.
    private var bodyWeightRow: some View {
        @Bindable var personal = personal
        return BodyWeightField(kilograms: $personal.bodyWeightKg)
    }

    /// One quiet line: "Last: L 17.5 · R 16.3 kg · last week".
    @ViewBuilder
    private var lastTestLine: some View {
        let lasts = hands.sides.compactMap { side in
            records.last(where: { $0.testKey == MaxTable.key(grip: grip.key, side: side) })
        }
        if let newest = lasts.max(by: { $0.recordedAt < $1.recordedAt }) {
            let values = lasts.count > 1
                ? lasts.map { "\($0.side.initial) \(weightUnit.number($0.criticalForceKg))" }.joined(separator: " · ")
                    + " \(weightUnit.symbol)"
                : weightUnit.text(newest.criticalForceKg)
            Text("Last: \(values) · \(newest.recordedAt.formatted(.relative(presentation: .named)))")
                .font(.system(.footnote))
                .foregroundStyle(Ink.tertiary)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    /// The exact hand's max, not the both-hands fallback: a one-handed test beating a
    /// two-handed max says nothing.
    private func beatsMax(_ result: CriticalForceResult, side: Side) -> Bool {
        guard let exact = templates.maxTable.exact(grip: grip.key, side: side) else {
            return result.peakKg >= MaxAttempt.releaseKg
        }
        return result.peakKg > exact
    }

    private func ended(_ message: String) -> some View {
        VStack(spacing: 18) {
            Spacer(minLength: 60)
            Image(systemName: "stopwatch")
                .font(.system(.largeTitle))
                .foregroundStyle(Ink.tertiary)
                .accessibilityHidden(true)
            Text(message)
                .font(.system(.body))
                .foregroundStyle(Ink.primary)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    // MARK: - Save

    private func save() {
        let results = visit.results
        guard stage == .result, !results.isEmpty else { return }
        let saves = results.map { TemplateStore.CriticalForceSave(side: $0.side, result: $0.result, trace: $0.trace) }
        guard templates.recordCriticalForces(saves, grip: grip, bodyMassKg: personal.bodyWeightKg,
                                             alsoMaxes: alsoSaveMaxes ? maxOffers : []) != nil else {
            saveFailed = true
            return
        }
        savedTick += 1
        dismiss()
    }
}

// MARK: - Live leaves

/// One tint ladder for the test, the runner's: amber while it waits on you, bleu while a
/// pull's clock runs, steel at rest.
enum CriticalForceTint {
    static func of(_ phase: CriticalForceTest.Phase) -> Color {
        switch phase {
        case .armed: StatusTint.armed
        case .pulling: StatusTint.engaged
        default: StatusTint.calm
        }
    }
}

/// **The information panel**, on glass over the graph like the runner's: the word for
/// what to do, then live force and the clock side by side at equal weight, exactly the
/// runner's hero, then where you are in the 24. The clock reads the session's
/// once-a-second values; the kilograms live in the runner's own leaf.
struct CriticalForcePanel: View {
    let session: CriticalForceSession
    let grip: GripSpec
    let side: Side
    /// Between hands, the panel names the next hand instead of the finished test's DONE.
    var nextHandWord: String? = nil

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.extraName) private var extraName

    /// The runner's own hero proportions, so the two screens match.
    @ScaledMetric(relativeTo: .largeTitle) private var heroSize: CGFloat = 76
    @ScaledMetric(relativeTo: .title3) private var unitSize: CGFloat = 22
    @ScaledMetric(relativeTo: .largeTitle) private var promptSize: CGFloat = 34

    var body: some View {
        VStack(spacing: 12) {
            NamedLine(name: extraName, line: side == .both ? grip.shortName : "\(grip.shortName) · \(side.name)") {
                CapsLabel($0)
            }
            Text(word)
                .font(.system(size: promptSize, weight: .heavy))
                .foregroundStyle(CriticalForceTint.of(session.phase))
                .lineLimit(1)
                .minimumScaleFactor(0.6)
                .contentTransition(.identity)
            // **The runner's hero: force and clock side by side, equal weight.** The
            // measurement snaps (`LiveForceReadout`); the clock rolls (`RollingNumeral`).
            HStack(alignment: .lastTextBaseline, spacing: 18) {
                LiveForceReadout(tint: CriticalForceTint.of(session.phase) == StatusTint.engaged
                                        ? StatusTint.engaged : Ink.primary,
                                 size: heroSize, unitSize: unitSize)
                HStack(alignment: .lastTextBaseline, spacing: 4) {
                    RollingNumeral(value: clock, countsDown: true, rolls: !reduceMotion,
                                   shift: heroSize * 0.25) { value in
                        Text(value).lineLimit(1).minimumScaleFactor(0.5)
                    }
                    .font(.system(size: heroSize, weight: .thin))
                    .displayTracking(heroSize)
                    .monospacedDigit()
                    .foregroundStyle(Ink.primary)
                    Text("s")
                        .font(.system(size: unitSize))
                        .foregroundStyle(Ink.tertiary)
                }
            }
            .frame(maxWidth: .infinity)
            .accessibilityHidden(true)
            CapsLabel(countLine, size: 14)
        }
        .padding(.horizontal, 16)
        .padding(.top, 14)
        .padding(.bottom, 12)
        .frame(maxWidth: .infinity)
        .accessibleGlass(nil, in: RunnerGlass.surfaceShape)
        .runnerFloatingShadow()
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(seconds.map { "\(word), \($0) seconds. \(countLine)" } ?? "\(word). \(countLine)")
        .accessibilityIdentifier("cf.panel")
    }

    /// Before the first pull the clock shows the full pull it is waiting to start; once
    /// the last bell has rung, nothing is left.
    private var clock: String {
        if nextHandWord != nil { return "\(Int(saturating: session.proto.workSeconds))" }
        if let seconds { return "\(seconds)" }
        return session.phase == .armed ? "\(Int(saturating: session.proto.workSeconds))" : "0"
    }

    private var word: String {
        if let nextHandWord { return nextHandWord }
        return switch session.phase {
        case .armed: String(localized: "PULL TO START")
        case .pulling: String(localized: "PULL")
        case .resting: String(localized: "REST")
        case .settling, .finished: String(localized: "DONE")
        case .voided: String(localized: "STOPPED")
        }
    }

    private var seconds: Int? {
        switch session.phase {
        case .pulling, .resting: session.secondsLeft
        default: nil
        }
    }

    private var countLine: String {
        let pull = nextHandWord != nil ? 1 : min(session.pullNumber, session.proto.reps)
        return String(localized: "Pull \(pull) of \(session.proto.reps)")
    }
}

/// The pill, reading the session's live bars ITSELF so only this view follows them.
private struct CriticalForceLivePlateau: View {
    let session: CriticalForceSession
    let isAwaitingNextHand: Bool

    var body: some View {
        CriticalForcePlateau(means: isAwaitingNextHand ? [] : session.repMeans,
                             total: session.proto.reps,
                             current: !isAwaitingNextHand && session.phase.isRunning ? session.pullNumber : nil)
    }
}

/// **The 24 pulls, in a pill of their own.** One column per pull, filling in as each
/// window closes, so you watch the plateau form. Squared columns, a CHART, so they never
/// read as the capsule fingers.
struct CriticalForcePlateau: View {
    let means: [Double?]
    let total: Int
    /// 1-based pull in progress, outlined.
    let current: Int?

    var body: some View {
        let top = max(1, means.compactMap { $0 }.max() ?? 1)
        HStack(alignment: .bottom, spacing: 3) {
            ForEach(0..<total, id: \.self) { index in
                let mean = index < means.count ? means[index] : nil
                RoundedRectangle(cornerRadius: 2, style: .continuous)
                    .fill(mean == nil ? Ink.primary.opacity(0.08) : StatusTint.engaged.opacity(0.8))
                    .overlay {
                        if current == index + 1 {
                            RoundedRectangle(cornerRadius: 2, style: .continuous)
                                .strokeBorder(Ink.secondary, lineWidth: 1.5)
                        }
                    }
                    .frame(maxWidth: .infinity)
                    .frame(height: max(4, 36 * CGFloat((mean ?? top * 0.14) / top)))
            }
        }
        .frame(height: 36, alignment: .bottom)
        .padding(.horizontal, 22)
        .padding(.vertical, 14)
        .accessibleGlass(nil, in: .capsule)
        .runnerFloatingShadow()
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Average per pull")
        .accessibilityValue("\(means.count) of \(total) pulls done")
        .accessibilityIdentifier("cf.plateau")
    }
}

/// Ending the test is a hold, like ending a session. Before pull 16 it throws the test
/// away, and the label says so; after, it keeps what was run.
private struct CriticalForceStopButton: View {
    let canKeep: Bool
    let action: () -> Void

    var body: some View {
        HoldToConfirm(cancel: .leavingBounds(slop: 24),
                      accessibilityLabel: canKeep ? "Finish test now" : "Stop test",
                      accessibilityHint: canKeep ? "Press and hold to finish with the pulls done so far."
                                                 : "Press and hold to stop. Before pull 16 there is no result.",
                      action: action) { isHolding, progress in
            let tint = canKeep ? Accent.graphite : Accent.alarm
            Text(isHolding ? "Keep holding…" : (canKeep ? "Hold to finish now" : "Hold to stop"))
                .foregroundStyle(tint)
                .font(.system(.subheadline, weight: .semibold))
                .contentTransition(.identity)
                .actionLabelLayout(fullWidth: true)
                .background { HoldFill(progress: progress, tint: tint, track: 0.16, fill: 0.42) }
        }
    }
}

/// Everything the setup screen no longer says, for whoever wants it: what the test
/// measures, how to keep tests comparable, and what "One at a time" means.
struct CriticalForceAboutSheet: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    section(String(localized: "What it measures"),
                            String(localized: "The force your fingers can sustain once their fast reserve is spent: your endurance ceiling. 24 all-out pulls drain that reserve, and your force levels off at critical force."))
                    section(String(localized: "The clock never waits"),
                            String(localized: "7 s on, 3 s off, with no pauses. The result depends on that rhythm, so rests don't wait for you. Force after the bell isn't counted."))
                    section(String(localized: "Keep tests comparable"),
                            String(localized: "Warm up first. Use the same grip and arm position each time. Leave a few weeks between tests; the first is partly practice."))
                    section(String(localized: "Hands"),
                            String(localized: "One at a time: 24 pulls on one hand, then 24 on the other, one result each. Both hands: they pull together through the gauge. Hands never alternate pull by pull; that would change the rhythm."))
                }
                .padding(.horizontal, Metrics.hPadding)
                .padding(.vertical, 20)
                .frame(maxWidth: Metrics.maxContentWidth)
                .frame(maxWidth: .infinity)
            }
            .background { AppBackground() }
            .navigationTitle("About the test")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func section(_ title: String, _ body: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title).font(.system(.headline))
            Text(body)
                .font(.system(.subheadline))
                .foregroundStyle(Ink.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}
