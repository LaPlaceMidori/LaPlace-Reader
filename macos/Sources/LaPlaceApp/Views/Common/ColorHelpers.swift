import LaPlaceUI
import SwiftUI

// MARK: - Palette bridge (LaPlace Design System 3.0 -> LaPlaceUI.LaPlacePalette)
//
// `Color(laPlaceHex:)`, `Color(laPlaceRGB:)`, `laPlaceHexString`, `laPlaceRGBInt`,
// and `Color.dynamic(light:dark:)` are provided directly by `LaPlaceUI`.

public typealias LaPlacePalette = LaPlaceUI.LaPlacePalette

public extension LaPlaceUI.LaPlacePalette {
    /// Reader-specific deterministic cover gradient derived from book title.
    static func coverGradient(for title: String) -> [Color] {
        GeneratedCoverView.colors(for: title)
    }
}
