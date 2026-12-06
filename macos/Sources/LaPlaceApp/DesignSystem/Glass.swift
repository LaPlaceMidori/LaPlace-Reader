import LaPlaceUI
import SwiftUI

// MARK: - Glass bridge (LaPlace Design System 3.0 -> LaPlaceUI.LPGlass)

public typealias GlassCapsule<Content: View> = LPGlassCapsule<Content>
public typealias GlassPanel<Content: View> = LPGlassPanel<Content>

public extension View {
    /// Liquid Glass in any shape with an opaque fallback (Reduce Transparency / E-Ink).
    func dsGlass<S: InsettableShape>(in shape: S, tint: Color? = nil, interactive: Bool = false) -> some View {
        lpGlass(in: shape, tint: tint, interactive: interactive)
    }

    func dsGlassCapsule(tint: Color? = nil, interactive: Bool = false) -> some View {
        lpGlassCapsule(tint: tint, interactive: interactive)
    }

    func dsGlassRounded(radius: CGFloat = LPTheme.Radius.card, tint: Color? = nil, interactive: Bool = false) -> some View {
        lpGlassRounded(radius: radius, tint: tint, interactive: interactive)
    }
}
