import LaPlaceUI
import SwiftUI

// MARK: - Motion & Skeleton bridge (LaPlace Design System 3.0 -> LaPlaceUI)

public typealias SkeletonBlock = LPSkeletonBlock

public extension View {
    /// Hover lift for covers/cards: scale ≈1.03 + deeper shadow. No-op under Reduce Motion / E-Ink.
    func hoverLift(scale: CGFloat = 1.03, shadow: Bool = true) -> some View {
        lpHoverLift(scale: scale, shadow: shadow)
    }

    /// Sweeping highlight for streaming / loading states. Honours Reduce Motion & E-Ink.
    func shimmer(active: Bool = true) -> some View {
        lpShimmer(active: active)
    }
}
