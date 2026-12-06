import LaPlaceUI
import SwiftUI

// MARK: - Theme tokens bridge (LaPlace Design System 3.0 -> LaPlaceUI.LPTheme)
//
// All canonical spacing, radii, typography, adaptive surfaces, semantic colors,
// highlights, chart palette, shadows, and motion live in the shared `LaPlaceUI` package.

public typealias Theme = LPTheme

// MARK: - Text style modifiers (bridged to LPTheme View modifiers)

public extension View {
    func dsLargeTitle() -> some View { lpLargeTitle() }
    func dsTitle() -> some View { lpTitle() }
    func dsTitle2() -> some View { lpTitle2() }
    func dsHeadline() -> some View { lpHeadline() }
    func dsBody() -> some View { lpBody() }
    func dsCallout() -> some View { lpCallout() }
    func dsCaption() -> some View { lpCaption() }
    func dsSerif(_ size: CGFloat = 15, weight: Font.Weight = .semibold) -> some View {
        lpSerif(size, weight: weight)
    }
    func dsNumeric(_ size: CGFloat = 20, weight: Font.Weight = .semibold) -> some View {
        lpNumeric(size, weight: weight)
    }
    func dsOverline() -> some View { lpOverline() }
}
