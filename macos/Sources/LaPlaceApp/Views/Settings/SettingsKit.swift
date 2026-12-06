import LaPlaceUI
import SwiftUI

// MARK: - Settings Metrics & Shared Controls Bridge (LDS 3.0 -> LaPlaceUI.LPSettingsKit)
//
// Bridges Reader's internal Settings primitives directly onto `LaPlaceUI` so both
// LaPlace Reader and LaPlace List execute the exact same shared Settings controls.

enum SettingsMetrics {
    static let chipRadius: CGFloat = LPTheme.Radius.chip
    static let controlRadius: CGFloat = LPTheme.Radius.control
    static let cardRadius: CGFloat = LPTheme.Radius.card
    static let maxContentWidth: CGFloat = LPTheme.Width.form
}

// MARK: Direct LaPlaceUI Typealiases

typealias SettingsSectionFooter = LPSettingsSectionFooter
typealias SettingsForm<Content: View> = LPSettingsForm<Content>
typealias SettingsChoiceCard<Preview: View> = LPSettingsChoiceCard<Preview>
typealias SettingsResultState = LPSettingsResultState
typealias SettingsResultCard = LPSettingsResultCard
typealias SettingsMonogramAvatar = LPSettingsMonogramAvatar
typealias SettingsSegmentedOption<Value: Hashable> = LPSegmentedOption<Value>
typealias SettingsSegmented<Value: Hashable> = LPSegmented<Value>

// MARK: Unified Icon Tile & Row Label

struct SettingsIconTile: View {
    let systemImage: String
    var tint: Color? = nil
    var size: CGFloat = 28
    @LPAmbient private var ambient

    var body: some View {
        LPIconTile(systemImage, tint: ambient.resolveTint(tint), size: size)
    }
}

/// A row label: unified monochrome/accent SF Symbol + title (+ optional >=11pt subtitle).
struct SettingsLabel: View {
    let title: String
    var subtitle: String? = nil
    let systemImage: String
    var isSelected: Bool = false

    var body: some View {
        HStack(spacing: LPTheme.Space.s + 2) {
            LPNavIcon(systemImage, isSelected: isSelected, size: 14, frameWidth: 20)
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(LPTheme.Typography.callout)
                if let subtitle {
                    Text(subtitle)
                        .font(LPTheme.Typography.micro)
                        .foregroundStyle(.secondary)
                }
            }
        }
    }
}

// MARK: Status Pill Bridge (preserves `.failure` case & labeled `text:` init)

enum SettingsStatusKind {
    case success, warning, failure, neutral, info

    var lpKind: LPStatusKind {
        switch self {
        case .success: return .success
        case .warning: return .warning
        case .failure: return .error
        case .neutral: return .neutral
        case .info:    return .info
        }
    }

    func resolvedColor(accent: Color) -> Color {
        lpKind.resolvedColor(accent: accent)
    }
}

struct SettingsStatusPill: View {
    let text: String
    var kind: SettingsStatusKind = .neutral
    var systemImage: String? = nil

    var body: some View {
        LPSettingsStatusPill(text, kind: kind.lpKind, systemImage: systemImage)
    }
}

// MARK: Chip Bridge (preserves labeled `title:` init)

struct SettingsChip: View {
    let title: String
    var systemImage: String? = nil
    var dotColor: Color? = nil
    let isSelected: Bool
    var tint: Color? = nil
    let action: () -> Void

    var body: some View {
        LPSettingsChip(
            title,
            systemImage: systemImage,
            dotColor: dotColor,
            isSelected: isSelected,
            tint: tint,
            action: action
        )
    }
}

// MARK: Tickless Pixel-Aligned Slider Row (delegates directly to LPSliderRow)

struct SettingsSliderRow: View {
    let title: String
    @Binding var value: Double
    let range: ClosedRange<Double>
    var step: Double? = nil
    var labelWidth: CGFloat = 112
    var valueWidth: CGFloat = 58
    var format: (Double) -> String = { String(format: "%.0f", $0) }

    var body: some View {
        LPSliderRow(
            title: title,
            value: $value,
            in: range,
            step: step,
            valueText: format(value),
            labelWidth: labelWidth,
            valueWidth: valueWidth
        )
    }
}

// MARK: Meter (Reader TTS preview bar & active playback rows)

struct SettingsLevelMeter: View {
    let level: Int            // 0...bars
    var bars: Int = 5
    var tint: Color? = nil

    @LPAmbient private var ambient

    var body: some View {
        let activeColor = ambient.resolveTint(tint)
        HStack(alignment: .bottom, spacing: 2.5) {
            ForEach(0..<bars, id: \.self) { i in
                Capsule(style: .continuous)
                    .fill(i < level ? activeColor : Color.primary.opacity(0.14))
                    .frame(width: 3, height: CGFloat(5 + i * 3))
            }
        }
        .frame(height: 5 + CGFloat(bars - 1) * 3, alignment: .bottom)
        .animation(ambient.animation(LPTheme.Motion.snappy), value: level)
        .accessibilityHidden(true)
    }
}
