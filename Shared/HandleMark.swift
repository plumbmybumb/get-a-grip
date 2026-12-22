// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftUI

/// The pull handle an exercise is drawn as (`HandGeometry.handleBar`), filling the box the
/// hand would. Every surface draws this one shape, in one colour, and it has no left or right.
///
/// One outline rather than a bar over a stroke, so a dimmed handle is dimmed evenly.
struct HandleMark: Shape {
    func path(in rect: CGRect) -> Path {
        Self.strokedCords(in: rect).union(Self.bar(in: rect))
    }

    /// The cords down to the bar and no further, for the drawing whose bar fills up under them.
    static func cords(in box: CGRect) -> Path {
        strokedCords(in: box).subtracting(bar(in: box))
    }

    static func bar(in box: CGRect) -> Path {
        let bar = HandGeometry.handleBar(in: box)
        return Path(roundedRect: bar, cornerRadius: bar.height / 2, style: .continuous)
    }

    private static func strokedCords(in box: CGRect) -> Path {
        var line = Path()
        line.addLines(HandGeometry.handleCords(in: box))
        return line.strokedPath(StrokeStyle(lineWidth: box.height * HandGeometry.handleCordWidth,
                                            lineCap: .round, lineJoin: .round))
    }
}

#Preview {
    VStack(spacing: 24) {
        ForEach([CGFloat(6), 12, 22], id: \.self) { finger in
            let box = HandGeometry.handleBox(finger: finger, gap: finger * 0.42)
            HandleMark().frame(width: box.width, height: box.height)
        }
    }
    .padding()
}
