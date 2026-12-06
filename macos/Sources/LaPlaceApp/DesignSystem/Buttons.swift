import LaPlaceUI
import SwiftUI

// MARK: - Button styles bridge (LaPlace Design System 3.0 -> LaPlaceUI.LPButtons)

public typealias PrimaryButtonStyle = LPPrimaryButtonStyle
public typealias SecondaryButtonStyle = LPSecondaryButtonStyle
public typealias QuietIconButtonStyle = LPQuietIconButtonStyle

public extension ButtonStyle where Self == LPPrimaryButtonStyle {
    static var dsPrimary: LPPrimaryButtonStyle { LPPrimaryButtonStyle() }
    static func dsPrimary(compact: Bool) -> LPPrimaryButtonStyle { LPPrimaryButtonStyle(compact: compact) }
}

public extension ButtonStyle where Self == LPSecondaryButtonStyle {
    static var dsSecondary: LPSecondaryButtonStyle { LPSecondaryButtonStyle() }
    static func dsSecondary(compact: Bool = false, destructive: Bool = false) -> LPSecondaryButtonStyle {
        LPSecondaryButtonStyle(compact: compact, destructive: destructive)
    }
}

public extension ButtonStyle where Self == LPQuietIconButtonStyle {
    static var dsQuietIcon: LPQuietIconButtonStyle { LPQuietIconButtonStyle() }
    static func dsQuietIcon(size: CGFloat, prominent: Bool = false) -> LPQuietIconButtonStyle {
        LPQuietIconButtonStyle(size: size, prominent: prominent)
    }
}
