import AppKit
import LaPlaceUI
import SwiftUI

// MARK: - Feature-private style kit (AI + Notes)
//
// Thin helpers shared by the AI assistant and Notes screens. Everything builds on
// DesignSystem tokens (`Theme`, `@DSAmbient`, `.dsSurface`, `.dsGlass…`, `.dsPrimary`,
// `.dsSecondary`, `.dsQuietIcon`, `.shimmer(active:)`) with full E-Ink / OLED /
// Reduce Motion / Reduce Transparency support.

/// Soft tinted capsule button (chips, menu triggers). No border; hairline outline in E-Ink.
struct ANChipStyle: ButtonStyle {
    var tint: Color? = nil
    var isActive: Bool = false

    func makeBody(configuration: Configuration) -> some View {
        Inner(configuration: configuration, tint: tint, isActive: isActive)
    }

    struct Inner: View {
        let configuration: Configuration
        let tint: Color?
        let isActive: Bool
        @State private var hovering = false
        @Environment(\.isEnabled) private var isEnabled
        @DSAmbient private var ambient

        var body: some View {
            let resolvedTint = ambient.resolveTint(tint)
            configuration.label
                .font(Theme.Typography.captionEmphasis)
                .foregroundStyle(isActive ? resolvedTint : Color.primary.opacity(0.82))
                .padding(.horizontal, Theme.Space.m)
                .frame(minHeight: 28)
                .background(
                    Capsule(style: .continuous).fill(
                        ambient.eInk
                            ? Color.clear
                            : (isActive
                                ? resolvedTint.opacity(configuration.isPressed ? 0.22 : (hovering ? 0.19 : 0.14))
                                : (configuration.isPressed ? Theme.Surface.pressed : (hovering ? Theme.Surface.hover : Color.primary.opacity(0.05))))
                    )
                )
                .overlay {
                    if ambient.eInk {
                        Capsule(style: .continuous)
                            .strokeBorder(Color.primary.opacity(isActive ? 1 : 0.55), lineWidth: isActive ? 1.5 : 1)
                    }
                }
                .opacity(isEnabled ? 1 : 0.45)
                .contentShape(Capsule(style: .continuous))
                .onHover { hovering = $0 }
                .animation(ambient.animation(Theme.Motion.hover), value: hovering)
        }
    }
}

/// 28-pt quiet action button supporting both square icon-only and icon+label pills.
struct ANActionButtonStyle: ButtonStyle {
    var tint: Color = .secondary
    var fixedSquare: Bool = true

    func makeBody(configuration: Configuration) -> some View {
        Inner(configuration: configuration, tint: tint, fixedSquare: fixedSquare)
    }

    struct Inner: View {
        let configuration: Configuration
        let tint: Color
        let fixedSquare: Bool
        @State private var hovering = false
        @Environment(\.isEnabled) private var isEnabled
        @DSAmbient private var ambient

        var body: some View {
            let shape = RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous)
            configuration.label
                .font(.system(size: 13, weight: .medium))
                .symbolRenderingMode(.hierarchical)
                .foregroundStyle(isEnabled ? ambient.tint(tint) : Color.secondary.opacity(0.4))
                .frame(width: fixedSquare ? 28 : nil, height: 28)
                .padding(.horizontal, fixedSquare ? 0 : Theme.Space.s)
                .background(
                    shape.fill(
                        configuration.isPressed
                            ? Theme.Surface.pressed
                            : (hovering && !ambient.eInk ? Theme.Surface.hover : Color.clear)
                    )
                )
                .overlay {
                    if ambient.eInk && hovering {
                        shape.strokeBorder(Color.primary, lineWidth: 1)
                    }
                }
                .contentShape(shape)
                .onHover { hovering = $0 }
                .animation(ambient.animation(Theme.Motion.hover), value: hovering)
        }
    }
}

// MARK: Brand badge & monogram

struct ANSparkleBadge: View {
    var size: CGFloat = 56
    @DSAmbient private var ambient

    var body: some View {
        ZStack {
            Circle()
                .fill(ambient.eInk ? AnyShapeStyle(Color.clear) : AnyShapeStyle(ambient.accentWash))
            Circle()
                .strokeBorder(ambient.eInk ? Color.primary : ambient.accent.opacity(0.18), lineWidth: ambient.eInk ? 1.5 : 0.5)
            Image(systemName: "sparkles")
                .font(.system(size: size * 0.44, weight: .medium))
                .symbolRenderingMode(.monochrome)
                .foregroundStyle(ambient.eInk ? AnyShapeStyle(Color.primary) : AnyShapeStyle(ambient.accentGradient))
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

struct ANMonogram: View {
    let text: String
    var size: CGFloat = 20
    @DSAmbient private var ambient

    var body: some View {
        Text(String(text.prefix(1)).uppercased())
            .font(.system(size: max(11, size * 0.52), weight: .bold, design: .rounded))
            .foregroundStyle(ambient.accent)
            .frame(width: size, height: size)
            .background(Circle().fill(ambient.eInk ? Color.clear : ambient.accentTintFill))
            .overlay { if ambient.eInk { Circle().strokeBorder(Color.primary, lineWidth: 1) } }
            .accessibilityHidden(true)
    }
}

// MARK: Diff glyph (+ / ~ / −)

enum ANDiffKind {
    case add, change, remove

    var glyph: String {
        switch self {
        case .add: return "plus"
        case .change: return "arrow.left.arrow.right"
        case .remove: return "minus"
        }
    }

    var color: Color {
        switch self {
        case .add: return Theme.success
        case .change: return Theme.warning
        case .remove: return Theme.danger
        }
    }

    var accessibilityName: String {
        switch self {
        case .add: return "新增"
        case .change: return "修改"
        case .remove: return "移除"
        }
    }
}

struct ANDiffGlyph: View {
    let kind: ANDiffKind
    @DSAmbient private var ambient

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 6, style: .continuous)
        Image(systemName: kind.glyph)
            .font(.system(size: 11, weight: .bold))
            .foregroundStyle(ambient.tint(kind.color))
            .frame(width: 22, height: 22)
            .background(shape.fill(ambient.eInk ? Color.clear : kind.color.opacity(0.16)))
            .overlay { if ambient.eInk { shape.strokeBorder(Color.primary, lineWidth: 1) } }
            .accessibilityLabel(kind.accessibilityName)
    }
}

// MARK: Section label

struct ANSectionLabel: View {
    let text: String
    var count: Int? = nil

    var body: some View {
        HStack(spacing: Theme.Space.xs + 2) {
            Text(text).dsOverline()
            if let count {
                Text("\(count)")
                    .font(Theme.Typography.micro.monospacedDigit())
                    .foregroundStyle(.tertiary)
            }
        }
    }
}
