// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import SwiftUI

/// Whose number this is, where one is taken or saved for somebody who is not you: in front of
/// `line`, or on a line of its own above it when there is no room for both.
struct NamedLine<Line: View>: View {
    let name: String?
    let line: String
    @ViewBuilder let text: (String) -> Line

    var body: some View {
        if let name {
            ViewThatFits(in: .horizontal) {
                text(line.naming(name))
                VStack(spacing: 0) {
                    text(name)
                    text(line)
                }
            }
            .multilineTextAlignment(.center)
        } else {
            text(line)
        }
    }
}

extension View {
    /// The bar's title with `line` under it, led by whose number it is, or the name there alone.
    func numberTitle(_ title: LocalizedStringKey, line: String = "") -> some View {
        modifier(NumberTitle(title: title, line: line))
    }
}

private struct NumberTitle: ViewModifier {
    let title: LocalizedStringKey
    let line: String

    @Environment(\.extraName) private var extraName

    func body(content: Content) -> some View {
        let content = content.navigationTitle(title).navigationBarTitleDisplayMode(.inline)
        if let extraName, !line.isEmpty {
            // The bar's own subtitle is a single line, and would cut off the end of it: the
            // grip. Drawn at the bar's sizes, which do not grow with the reader's.
            content.toolbar {
                ToolbarItem(placement: .principal) {
                    VStack(spacing: 0) {
                        Text(title).font(.system(.subheadline, weight: .semibold))
                        NamedLine(name: extraName, line: line) {
                            Text($0).font(.system(.caption2)).foregroundStyle(.secondary).minimumScaleFactor(0.8)
                        }
                    }
                    .lineLimit(1)
                    // Three lines are a hair more than the bar offers, and would shrink.
                    .fixedSize(horizontal: false, vertical: true)
                    .dynamicTypeSize(...DynamicTypeSize.large)
                    .accessibilityElement(children: .combine)
                    .accessibilityAddTraits(.isHeader)
                }
            }
        } else {
            content.navigationSubtitle(line.naming(extraName))
        }
    }
}
