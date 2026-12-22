// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftUI

// MARK: - Both hands, for a routine that rests after both hands

// One hand pulls while the other rests, so the screen draws both: a hand empties as it lets
// go and fills back up until its next pull is due. The fill is the whole message — there are
// no per-hand numbers — and the phase's own colour marks the one hand that is asked for
// something. Every other hands mode keeps the single glyph and draws none of this.

/// Where the two hands go in the panel.
enum TwoHandsPlacement {
    /// Under a Dynamic Island: small beside the word while pulling, large under it at rest.
    case underIsland
    /// Nothing hangs above the panel, so the pair stands at its top, in one place all session.
    case top
    /// A phone on its side has no height to spare: small, beside the word, in every phase.
    case besideWord
}

/// A hand's digits as rectangles, palm towards you like `IslandHand`: a LEFT hand has its
/// index finger, and so its thumb, on the right.
struct HandDigits: Equatable {
    private(set) var used: [CGRect] = []
    private(set) var unused: [CGRect] = []
    /// The box of the pull handle an exercise is drawn as, whose bar is then the one digit.
    private(set) var handle: CGRect?
    let size: CGSize
    /// Half a finger's width: a finger is a full capsule.
    let radius: CGFloat

    /// `reservesThumb` keeps the height of a session that pinches in any set, so nothing
    /// under the hands moves when the grip changes.
    init(fingers: FingerSet, side: Side, dot: CGFloat, gap: CGFloat, reservesThumb: Bool) {
        let mirrored = side != .right
        let knuckles = dot * HandGeometry.barAspect
        let width = dot * 4 + gap * 3
        radius = dot / 2
        // An exercise has no fingers: each side is the same handle, and its bar is what fills.
        if fingers.isEmpty {
            let box = CGRect(origin: .zero, size: HandGeometry.handleBox(finger: dot, gap: gap))
            handle = box
            used.append(HandGeometry.handleBar(in: box))
        }
        for slot in 0..<4 where !fingers.isEmpty {
            let finger = mirrored ? 3 - slot : slot
            let height = knuckles * HandGeometry.lengthFactor[finger]
            let bar = CGRect(x: CGFloat(slot) * (dot + gap), y: knuckles - height,
                             width: dot, height: height)
            if fingers.contains(FingerSet.allFingers[finger]) { used.append(bar) } else { unused.append(bar) }
        }
        // `FingerGlyph`'s thumb: a digit lying down under the index side.
        let thumbGap = max(1.5, gap * 0.6)
        let thumb = CGSize(width: dot * 2 + gap, height: dot * 0.62)
        if fingers.hasThumb {
            used.append(CGRect(x: mirrored ? width - thumb.width : 0, y: knuckles + thumbGap,
                               width: thumb.width, height: thumb.height))
        }
        size = CGSize(width: width,
                      height: knuckles + (fingers.hasThumb || reservesThumb ? thumbGap + thumb.height : 0))
    }
}

/// The digits as full capsules, the island hand's own rule.
private struct DigitsShape: Shape {
    var digits: [CGRect]
    var radius: CGFloat
    var inset: CGFloat = 0

    func path(in rect: CGRect) -> Path {
        var path = Path()
        for digit in digits {
            let box = digit.insetBy(dx: inset, dy: inset)
            let corner = min(radius, box.width / 2, box.height / 2)
            path.addRoundedRect(in: box, cornerSize: CGSize(width: corner, height: corner), style: .continuous)
        }
        return path
    }
}

/// The level inside the digits. Each one fills by the same share of its OWN height, so a
/// half-recovered little finger is as half full as the middle one. A handle's bar lies down,
/// and fills from left to right.
private struct DigitsLevel: Shape {
    var digits: [CGRect]
    var fraction: Double
    var sideways = false

    var animatableData: Double {
        get { fraction }
        set { fraction = newValue }
    }

    func path(in rect: CGRect) -> Path {
        var path = Path()
        let share = max(0, min(1, fraction))
        for digit in digits {
            let height = digit.height * share
            path.addRect(sideways
                ? CGRect(x: digit.minX, y: digit.minY, width: digit.width * share, height: digit.height)
                : CGRect(x: digit.minX, y: digit.maxY - height, width: digit.width, height: height))
        }
        return path
    }
}

/// One hand and its level. **A LEAF**: it alone observes its recovery, which moves with
/// every force sample while the other hand pulls.
struct RecoveringHand: View {
    /// Finger width and gap before scaling. The bar's length is `HandGeometry`'s.
    enum Size {
        case small, timer, top, large

        var dot: CGFloat {
            switch self { case .small: 12; case .timer: 14; case .top: 20; case .large: 22 }
        }
        var gap: CGFloat {
            switch self { case .small: 3; case .timer: 5; case .top, .large: 7 }
        }
    }

    let session: RunnerSession
    let side: Side
    let grip: GripSpec
    let size: Size
    var scale: CGFloat = 1
    var tint: Color = StatusTint.calm
    var reservesThumb = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let fraction = side == .right ? session.rightRecovery : session.leftRecovery
        let hand = HandDigits(fingers: grip.fingers, side: side, dot: size.dot * scale,
                              gap: size.gap * scale, reservesThumb: reservesThumb)
        ZStack {
            // The cords keep the hand's colour however empty its bar is.
            if let handle = hand.handle { HandleMark.cords(in: handle).fill(tint) }
            // Outlined, as in `FingerGlyph`: which fingers stay off is half the grip.
            DigitsShape(digits: hand.unused, radius: hand.radius, inset: 0.5).stroke(Ink.tertiary, lineWidth: 1)
            // The time bar's own track.
            DigitsShape(digits: hand.used, radius: hand.radius).fill(Color(uiColor: .systemFill))
            DigitsLevel(digits: hand.used, fraction: fraction, sideways: hand.handle != nil)
                .fill(tint)
                .animation(reduceMotion ? nil : Motion.measuredProgress, value: fraction)
                .clipShape(DigitsShape(digits: hand.used, radius: hand.radius))
        }
        .frame(width: hand.size.width, height: hand.size.height)
        .accessibilityHidden(true)
    }
}

/// What both hands need to know, gathered once per snapshot.
struct TwoHands {
    let session: RunnerSession
    let left: GripSpec
    let right: GripSpec
    /// The hand in the phase's colour, and that colour. The other one stays steel.
    let highlighted: Side?
    let tint: Color
    let reservesThumb: Bool

    /// nil in every other hands mode, which is what keeps their screens as they were.
    @MainActor
    init?(session: RunnerSession, tint: Color) {
        guard let left = session.snapshot.leftGrip, let right = session.snapshot.rightGrip else { return nil }
        self.session = session
        self.left = left
        self.right = right
        highlighted = session.snapshot.highlightedHand
        self.tint = tint
        reservesThumb = session.plan.sets.contains { $0.grip.fingers.hasThumb }
    }

    @MainActor
    func hand(_ side: Side, size: RecoveringHand.Size, scale: CGFloat = 1) -> RecoveringHand {
        // Smaller numbers never mean smaller hands: they are the point of this screen.
        RecoveringHand(session: session, side: side, grip: side == .right ? right : left,
                       size: size, scale: max(scale, 1),
                       tint: highlighted == side ? tint : StatusTint.calm,
                       reservesThumb: reservesThumb)
    }

    /// Both, each centred in its half of the panel, so the names under them line up wherever
    /// they are drawn.
    @MainActor
    func pair(size: RecoveringHand.Size, scale: CGFloat = 1) -> some View {
        HStack(spacing: 0) {
            hand(.left, size: size, scale: scale).frame(maxWidth: .infinity)
            hand(.right, size: size, scale: scale).frame(maxWidth: .infinity)
        }
    }
}

/// The panel's resting half: what is happening, how recovered each hand is, and what the
/// next one takes. It stands in for the grip, the word and the weight, inside their height,
/// so the rows below never move. The countdown is the numeral in the graph.
struct TwoHandsRestSummary: View {
    let hands: TwoHands
    let snapshot: RunnerSnapshot
    let word: String
    let wordSize: CGFloat
    let placement: TwoHandsPlacement
    var scale: CGFloat = 1
    @Environment(\.weightUnit) private var weightUnit
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        VStack(spacing: 6 * scale) {
            switch placement {
            case .underIsland:
                wordText
                VStack(spacing: 4 * scale) {
                    hands.pair(size: .large, scale: scale)
                    names
                }
                .modifier(NextHand(snapshot: snapshot))
            case .top:
                // The hands themselves stand above, where they stay while pulling.
                names.modifier(NextHand(snapshot: snapshot))
                wordText.padding(.top, 8 * scale)
            case .besideWord:
                HStack(spacing: 10 * scale) {
                    hands.hand(.left, size: .small, scale: scale)
                    wordText.frame(maxWidth: .infinity)
                    hands.hand(.right, size: .small, scale: scale)
                }
                Text(snapshot.nextHandSentence)
                    .font(.system(size: (nameSize + 2) * nameScale, weight: .semibold))
                    .foregroundStyle(Ink.primary)
                    .modifier(NextHand(snapshot: snapshot))
            }
            VStack(spacing: 2) {
                if let grip = snapshot.grip { gripLine(grip) }
                if let band = snapshot.targetBand { targetLine(band) }
            }
        }
        .multilineTextAlignment(.center)
        // At its own height, not the overlay's: a line offered less than it wants shrinks.
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("runner.restFocus")
        .allowsHitTesting(false)
    }

    private var grows: Bool { typeSize.isAccessibilitySize }
    /// Names keep the reader's size where the numbers give way.
    private var nameScale: CGFloat { max(scale, 1) }

    private var wordText: some View {
        Text(word)
            .font(.system(size: wordSize, weight: .heavy))
            .foregroundStyle(hands.tint)
            .lineLimit(grows ? nil : 1)
            .minimumScaleFactor(grows ? 1 : 0.6)
            .accessibilityIdentifier("runner.restFocus.phase")
    }

    private var names: some View {
        HStack(spacing: 0) {
            name(.left)
            name(.right)
        }
    }

    private func name(_ side: Side) -> some View {
        let isNext = snapshot.side == side
        let text = switch (side, isNext) {
        case (.right, true): String(localized: "Right next")
        case (_, true): String(localized: "Left next")
        case (_, false): side.name
        }
        return Text(text)
            .font(.system(size: nameSize * nameScale, weight: isNext ? .semibold : .medium))
            .foregroundStyle(isNext ? Ink.primary : Ink.secondary)
            .lineLimit(grows ? nil : 1)
            .frame(maxWidth: .infinity)
    }

    @ScaledMetric(relativeTo: .subheadline) private var nameSize: CGFloat = 15

    /// The full sentence at rest, when there is time to read it. A changed grip is the
    /// long rest's own readable orange.
    private func gripLine(_ grip: GripSpec) -> some View {
        let changed = snapshot.gripChangesNext || snapshot.newGripID != nil
        return Text(grip.line)
            .font(.system(size: nameSize * nameScale, weight: .medium))
            .foregroundStyle(changed ? GlassTint.armed.text : Ink.secondary)
            .lineLimit(grows ? nil : 1)
            .minimumScaleFactor(grows ? 1 : 0.7)
            .accessibilityLabel(changed ? String(localized: "New grip next: \(grip.spoken)") : grip.spoken)
            .accessibilityIdentifier("runner.restFocus.grip")
    }

    private func targetLine(_ band: ClosedRange<Double>) -> some View {
        let lower = weightUnit.number(band.lowerBound)
        let upper = weightUnit.number(band.upperBound)
        return Text(weightUnit.bandText(band))
            .font(.system(size: nameSize * nameScale, weight: .medium))
            .monospacedDigit()
            .foregroundStyle(Ink.secondary)
            .accessibilityLabel(String(localized: "Next target: \(lower)–\(upper) \(weightUnit.symbol)"))
            .accessibilityIdentifier("runner.restFocus.target")
    }

    /// The hands speak as one sentence, never as a level.
    private struct NextHand: ViewModifier {
        let snapshot: RunnerSnapshot

        func body(content: Content) -> some View {
            content
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(snapshot.nextHandSentence)
                .accessibilityIdentifier("runner.restFocus.hand")
        }
    }
}
