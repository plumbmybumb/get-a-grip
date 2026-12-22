// SPDX-License-Identifier: MPL-2.0
// Original contributions Copyright 2026 Nuri Bruner.

import CoreImage
import CoreImage.CIFilterBuiltins
import SwiftUI

/// The slate mesh field — a cool textured-stone backdrop that gives Liquid Glass
/// something with tone to refract.
///
/// STATIC, and it must stay that way. Measured on Schengen Slice: animated, idle CPU sat
/// at ~5% and every glass surface re-blurred 15× a second, which made interaction choppy.
/// Glass needs a STABLE thing to sample — more so on a workout screen that is on for
/// minutes with a live graph already redrawing.
struct AppBackground: View {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.displayScale) private var displayScale

    /// Called once at launch: the textures are 40 ms of work that the first frame would
    /// otherwise do on the main thread.
    static func prepare() {
        Task.detached(priority: .userInitiated) { _ = SlateTexture.images }
    }

    #if DEBUG
    /// DIAGNOSTIC: `-flatBackground` swaps this whole stack for one opaque fill.
    ///
    /// Every material card and glass surface blurs what is behind it, and behind them are
    /// FIVE layers (mesh, highlight, mottle, grain, vignette). Free on a Mac GPU, so the
    /// simulator never shows the cost; on a phone it is paid per frame, per surface. If a
    /// screen lags on device and this flag cures it, the problem is compositing, not SwiftUI.
    private static let isFlat = ProcessInfo.processInfo.arguments.contains("-flatBackground")
    #endif

    var body: some View {
        #if DEBUG
        if Self.isFlat {
            (scheme == .dark ? Color(hex: "24292F") : Color(hex: "DDE1E7")).ignoresSafeArea()
        } else {
            layered
        }
        #else
        layered
        #endif
    }

    private var layered: some View {
        ZStack {
            MeshGradient(width: 3, height: 3, points: Self.meshPoints, colors: Self.meshColors(scheme))
                // The BRACES matter. `.overlay(RadialGradient(…))` compiles too, but takes the
                // gradient as a STYLE, which the CPU paints into a bitmap larger than the
                // screen (33 MB on an unfolded Duo): once per screen shown, and without end
                // behind a session at the largest text sizes. In braces it is a VIEW, and the
                // graphics chip draws it. On a real Duo, tried blind, scrolling was bad with
                // the bitmap and good without it (2026-12-22).
                .overlay {
                    // Whisper of top-left light; low opacity so the fade cannot band into rings.
                    RadialGradient(colors: [.white.opacity(0.06), .clear],
                                   center: .init(x: 0.28, y: 0.12), startRadius: 8, endRadius: 520)
                }
            // Broad tonal cloud first, then the crisp tooth on top of it.
            if let mottle = SlateTexture.images.mottle {
                Image(decorative: mottle, scale: 1)
                    .resizable()
                    .scaledToFill()
                    .allowsHitTesting(false)
            }
            if let grain = SlateTexture.images.grain {
                // 1 texel = 1 DEVICE PIXEL, so fine grain reads as fine, not blurred.
                Image(decorative: grain, scale: max(2, displayScale))
                    .resizable(resizingMode: .tile)
                    .allowsHitTesting(false)
            }
            // A lit surface: the corners fall off slightly ("material", not "grey
            // rectangle"), and it dithers the mesh against OLED banding.
            RadialGradient(colors: [.clear, .black.opacity(scheme == .dark ? 0.20 : 0.085)],
                           center: .center, startRadius: 180, endRadius: 760)
                .allowsHitTesting(false)
        }
        .clipped()
        // ONE full-bleed escape for the whole stack — per-child ignoresSafeArea
        // disturbs sibling layout (the title creeps under the status bar).
        .ignoresSafeArea()
        .id(scheme)
    }

    /// Corners pinned, edge-mids and centre offset slightly so the colour blobs
    /// aren't a symmetric grid. Fixed values — nothing animates.
    private static let meshPoints: [SIMD2<Float>] = [
        SIMD2(0, 0),    SIMD2(0.53, 0.0),  SIMD2(1, 0),
        SIMD2(0.0, 0.47), SIMD2(0.52, 0.54), SIMD2(1.0, 0.51),
        SIMD2(0, 1),    SIMD2(0.48, 1.0),  SIMD2(1, 1),
    ]

    /// The 9-colour grid for the 3×3 mesh: slate, light at the top settling darker, with a
    /// faint cool-blue undertone so the gray never reads as dead concrete.
    private static func meshColors(_ scheme: ColorScheme) -> [Color] {
        if scheme == .dark {
            let topEdge = Color(hex: "2C323B")
            let topMid  = Color(hex: "343A45")
            let midEdge = Color(hex: "242932")
            let midMid  = Color(hex: "2A303A")
            let botEdge = Color(hex: "191D24")
            let botMid  = Color(hex: "1F242C")
            return [topEdge, topMid, topEdge, midEdge, midMid, midEdge, botEdge, botMid, botEdge]
        }
        let topEdge = Color(hex: "E3E6EB")
        let topMid  = Color(hex: "EBEDF0")
        let midEdge = Color(hex: "D2D7DE")
        let midMid  = Color(hex: "DADEE4")
        let botEdge = Color(hex: "C3C9D2")
        let botMid  = Color(hex: "CBD1D9")
        return [topEdge, topMid, topEdge, midEdge, midMid, midEdge, botEdge, botMid, botEdge]
    }
}

/// Paper-slate texture: a FINE tooth layer over a soft blurred mottle, reading as
/// pressed stone rather than digital speckle. Generated once with CoreImage; the grain
/// TILES (~256KB), the mottle is a stretched sheet (blur cannot tile without seaming).
///
/// **Nothing here force-unwraps.** CoreImage can return nothing under memory pressure, and
/// a missing image just omits one layer.
private enum SlateTexture {
    static let images: (mottle: CGImage?, grain: CGImage?) = {
        // Drawn by the CPU. A push from iCloud launches the app in the background, where the
        // graphics chip refuses work, and what is missing here stays missing for the whole run.
        let context = CIContext(options: [.useSoftwareRenderer: true])
        return (mottle(context), grain(context))
    }()

    private static func gray(_ image: CIImage, alpha: CGFloat) -> CIImage? {
        let mono = CIFilter.colorControls()
        mono.inputImage = image
        mono.saturation = 0
        let fade = CIFilter.colorMatrix()
        fade.inputImage = mono.outputImage
        fade.aVector = CIVector(x: 0, y: 0, z: 0, w: alpha)
        return fade.outputImage
    }

    private static func grain(_ context: CIContext) -> CGImage? {
        let side: CGFloat = 256
        let rect = CGRect(x: 0, y: 0, width: side, height: side)
        guard let noise = CIFilter.randomGenerator().outputImage?.cropped(to: rect) else {
            return nil
        }
        // Two octaves, sharp plus half-pixel-blurred: pure white noise alone reads
        // as digital speckle.
        let fine = gray(noise, alpha: 0.055)
        let soft = gray(noise.applyingGaussianBlur(sigma: 0.8).cropped(to: rect), alpha: 0.05)
        let composite = CIFilter.sourceOverCompositing()
        composite.inputImage = fine
        composite.backgroundImage = soft
        return composite.outputImage.flatMap { context.createCGImage($0.cropped(to: rect), from: rect) }
    }

    private static func mottle(_ context: CIContext) -> CGImage? {
        let rect = CGRect(x: 0, y: 0, width: 320, height: 660)
        guard let noise = CIFilter.randomGenerator().outputImage else { return nil }
        let clouds = gray(
            noise
                .transformed(by: CGAffineTransform(scaleX: 14, y: 14))
                .cropped(to: rect.insetBy(dx: -70, dy: -70))
                .applyingGaussianBlur(sigma: 18)
                .cropped(to: rect),
            alpha: 0.075
        )
        return clouds.flatMap { context.createCGImage($0, from: rect) }
    }
}
