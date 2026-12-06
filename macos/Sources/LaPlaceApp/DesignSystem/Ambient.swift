import LaPlaceUI
import SwiftUI

// MARK: - Ambient bridge (LaPlace Design System 3.0 -> LaPlaceUI.LPAmbient)
//
// `DSAppearance`, `DSSurfaceLevel`, `DSAmbientValues`, and `@DSAmbient` directly alias
// their `LaPlaceUI` counterparts, sharing the exact same `EnvironmentValues.lpAppearance`
// storage so `@DSAmbient` and `@LPAmbient` remain 100% synchronized everywhere.

public typealias DSAppearance = LPAppearance
public typealias DSSurfaceLevel = LPSurfaceLevel
public typealias DSAmbientValues = LPAmbientValues
public typealias DSAmbient = LPAmbient

public extension EnvironmentValues {
    /// Direct alias onto `lpAppearance` so `.environment(\.dsAppearance, ...)` and
    /// `.transformEnvironment(\.dsAppearance)` stay 100% in sync with `LaPlaceUI`.
    var dsAppearance: LPAppearance {
        get { lpAppearance }
        set { lpAppearance = newValue }
    }
}

public extension View {
    /// Publishes E-Ink, OLED, and dynamic accent switches to the subtree via `lpAppearance`.
    func dsAppearance(eInk: Bool, oled: Bool, accent: Color = LPTheme.brand) -> some View {
        lpAppearance(eInk: eInk, oled: oled, accent: accent)
    }

    /// Two-layer soft shadow (suppressed in E-Ink).
    func dsShadow(_ spec: LPTheme.ShadowSpec = LPTheme.Shadow.card) -> some View {
        lpShadow(spec)
    }

    /// Solid layered surface fill in any shape, optional 0.5pt hairline (always outlined in E-Ink).
    func dsSurface<S: InsettableShape>(_ level: LPSurfaceLevel = .raised, in shape: S, hairline: Bool = true) -> some View {
        lpSurface(level, in: shape, hairline: hairline)
    }

    /// Rounded-rect convenience (continuous corners).
    func dsSurface(_ level: LPSurfaceLevel = .raised, radius: CGFloat = LPTheme.Radius.card, hairline: Bool = true) -> some View {
        lpSurface(level, radius: radius, hairline: hairline)
    }

    /// `.animation(_:value:)` that becomes a no-op under Reduce Motion / E-Ink.
    func dsAnimation<V: Equatable>(_ animation: Animation = LPTheme.Motion.smooth, value: V) -> some View {
        lpAnimation(animation, value: value)
    }

    /// Fills the window with the canvas surface (native macOS window background / OLED / E-Ink aware).
    func dsCanvasBackground() -> some View {
        lpCanvasBackground()
    }
}
