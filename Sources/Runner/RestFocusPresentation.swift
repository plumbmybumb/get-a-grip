// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

/// Presentation-only policy. It reads the existing schedule without changing how
/// releases, measured work or rest countdowns are driven.
enum RestFocusPresentation {
    static let minimumScheduledSeconds = 10

    /// The running rest's whole length, from the engine's own countdown: a set break counts
    /// the lead-in inside it. nil outside a rest, whatever is counting down.
    static func scheduledRestSeconds(phase: RunnerPhase, countdownTotal: Int?) -> Int? {
        restSlotIndex(phase) == nil ? nil : countdownTotal
    }

    static func restSlotIndex(_ phase: RunnerPhase) -> Int? {
        switch phase {
        case .resting(let index): index
        case .paused(let inner): restSlotIndex(inner)
        default: nil
        }
    }
}

extension RunnerSnapshot {
    /// A long rest keeps one layout all the way to its end. Choosing from the
    /// remaining seconds would reshuffle the screen just as the next pull approaches.
    ///
    /// Resting after both hands has no short layout: every gap, and every lead-in up to the
    /// moment the pull is due, uses this one.
    var showsRestFocus: Bool {
        if showsTwoHands { return !isPullDue }
        guard RestFocusPresentation.restSlotIndex(phase) != nil,
              let scheduledRestSeconds else { return false }
        return scheduledRestSeconds >= RestFocusPresentation.minimumScheduledSeconds
    }

    /// Whether the screen draws both hands, each emptying and filling — only for a routine
    /// that rests after both hands.
    var showsTwoHands: Bool { leftGrip != nil && rightGrip != nil }

    /// The hand drawn in the phase's own colour: the one pulling, or about to in the short
    /// switch. nil during a rest, where neither hand is asked for anything.
    var highlightedHand: Side? {
        if isPullDue { return handOnEdge ?? side }
        return isHandSwitch ? side : nil
    }

    /// Names the running countdown. A set break's lead-in is the end of the break's own
    /// countdown, so it keeps the break's slot. A lead-in of its own takes a number no rest
    /// uses: skip its pull and the rest behind it starts full instead of refilling this one.
    var countdownID: Int? {
        phase.slotIndex.map { slot in
            if isBreakLeadIn { return slot - 1 }
            return isLeadIn ? ~slot : slot
        }
    }

    /// A pull is due, running or being let go of, also while paused.
    private var isPullDue: Bool {
        switch unpaused {
        case .armed, .working, .releasing: true
        case .idle, .leadIn, .resting, .paused, .finished: false
        }
    }

    private var isLeadIn: Bool {
        if case .leadIn = unpaused { true } else { false }
    }

    private var unpaused: RunnerPhase {
        if case .paused(let inner) = phase { inner } else { phase }
    }
}
