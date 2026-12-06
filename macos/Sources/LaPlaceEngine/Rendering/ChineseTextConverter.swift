import Foundation
import LaPlaceCore

/// Native macOS Simplified ↔ Traditional Chinese converter backed by Apple's built-in
/// ICU `CFStringTransform` (`"Hans-Hant"` / `"Hant-Hans"`).
/// Phrase-aware, zero external dependencies, thread-safe.
public enum ChineseTextConverter: Sendable {
    public enum Direction: String, Sendable, Hashable, CaseIterable {
        case none
        case simplifiedToTraditional = "s2t"
        case traditionalToSimplified = "t2s"
    }

    /// Convert Simplified Chinese to Traditional Chinese using ICU `"Hans-Hant"`.
    public static func toTraditional(_ text: String) -> String {
        guard !text.isEmpty else { return text }
        let mutable = NSMutableString(string: text)
        CFStringTransform(mutable, nil, "Hans-Hant" as CFString, false)
        return mutable as String
    }

    /// Convert Traditional Chinese to Simplified Chinese using ICU `"Hant-Hans"`.
    public static func toSimplified(_ text: String) -> String {
        guard !text.isEmpty else { return text }
        let mutable = NSMutableString(string: text)
        CFStringTransform(mutable, nil, "Hant-Hans" as CFString, false)
        return mutable as String
    }

    /// Convert text according to `LaPlaceCore.ChineseConversionMode`.
    public static func convert(_ text: String, mode: ChineseConversionMode) -> String {
        switch mode {
        case .none:
            return text
        case .s2t:
            return toTraditional(text)
        case .t2s:
            return toSimplified(text)
        }
    }

    /// Convert text according to `Direction`.
    public static func convert(_ text: String, direction: Direction) -> String {
        switch direction {
        case .none:
            return text
        case .simplifiedToTraditional:
            return toTraditional(text)
        case .traditionalToSimplified:
            return toSimplified(text)
        }
    }

    /// Convert text using string mode identifier (`"none"`, `"s2t"`, `"t2s"`).
    public static func convert(_ text: String, modeRawValue: String) -> String {
        switch modeRawValue.lowercased() {
        case "s2t", "simplifiedtotraditional", "hans-hant":
            return toTraditional(text)
        case "t2s", "traditionaltosimplified", "hant-hans":
            return toSimplified(text)
        default:
            return text
        }
    }
}
