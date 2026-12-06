import LaPlaceUI
import SwiftUI

/// E-Ink and OLED aware native macOS surface card styling.
public struct SurfaceCardModifier: ViewModifier {
    public let eInkMode: Bool
    public let oledDark: Bool
    public let cornerRadius: CGFloat
    public let padding: CGFloat

    @DSAmbient private var ambient

    public func body(content: Content) -> some View {
        let resolved = DSAmbientValues(
            eInk: eInkMode || ambient.eInk,
            oled: oledDark || ambient.oled,
            accent: ambient.rawAccent,
            reduceMotion: ambient.reduceMotion,
            reduceTransparency: ambient.reduceTransparency,
            colorScheme: ambient.colorScheme
        )
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        content
            .padding(padding)
            .background(shape.fill(resolved.surface(.raised)))
            .overlay(shape.strokeBorder(resolved.hairline, lineWidth: resolved.hairlineWidth))
            .dsShadow(Theme.Shadow.card)
            .transformEnvironment(\.dsAppearance) {
                if eInkMode { $0.eInk = true }
                if oledDark { $0.oled = true }
            }
    }
}

public extension View {
    func laPlaceCard(
        eInkMode: Bool = false,
        oledDark: Bool = false,
        cornerRadius: CGFloat = Theme.Radius.card,
        padding: CGFloat = Theme.Space.l
    ) -> some View {
        modifier(
            SurfaceCardModifier(
                eInkMode: eInkMode,
                oledDark: oledDark,
                cornerRadius: cornerRadius,
                padding: padding
            )
        )
    }

    /// Disables all implicit SwiftUI animations when E-Ink mode is active and publishes
    /// the E-Ink flag to the Design System (`LPAmbient`).
    func eInkAware(enabled: Bool) -> some View {
        lpEInkAware(enabled: enabled)
    }
}

/// Interactive or read-only 5-star half-step rating control.
public struct RatingStarsView: View {
    public let rating: Double
    public let starSize: CGFloat
    public let interactive: Bool
    public let eInkMode: Bool
    public let onChange: ((Double) -> Void)?

    public init(
        rating: Double,
        starSize: CGFloat = 14,
        interactive: Bool = false,
        eInkMode: Bool = false,
        onChange: ((Double) -> Void)? = nil
    ) {
        self.rating = max(0, min(5, rating))
        self.starSize = starSize
        self.interactive = interactive
        self.eInkMode = eInkMode
        self.onChange = onChange
    }

    @DSAmbient private var ambient

    private var eInk: Bool { eInkMode || ambient.eInk }

    public var body: some View {
        HStack(spacing: max(2, starSize * 0.18)) {
            ForEach(1...5, id: \.self) { index in
                starView(for: index)
            }
            if interactive && rating > 0 {
                Text(String(format: "%.1f", rating))
                    .font(Theme.Typography.numeric(12, weight: .medium))
                    .contentTransition(.numericText(value: rating))
                    .foregroundStyle(.secondary)
                    .padding(.leading, 4)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("评分")
        .accessibilityValue(String(format: "%.1f / 5 分", rating))
    }

    @ViewBuilder
    private func starView(for index: Int) -> some View {
        let fullValue = Double(index)
        let halfValue = Double(index) - 0.5
        let symbolName: String = {
            if rating >= fullValue { return "star.fill" }
            if rating >= halfValue { return "star.leadinghalf.filled" }
            return "star"
        }()

        let tint: Color = {
            if rating >= halfValue {
                return eInk ? .primary : Theme.warning
            }
            return .secondary.opacity(0.45)
        }()

        let img = Image(systemName: symbolName)
            .font(.system(size: starSize, weight: .medium))
            .symbolRenderingMode(.hierarchical)
            .foregroundStyle(tint)

        if interactive, let onChange {
            img
                .overlay {
                    HStack(spacing: 0) {
                        Color.clear
                            .contentShape(Rectangle())
                            .onTapGesture {
                                onChange(abs(rating - halfValue) < 0.01 ? 0 : halfValue)
                            }
                        Color.clear
                            .contentShape(Rectangle())
                            .onTapGesture {
                                onChange(abs(rating - fullValue) < 0.01 ? 0 : fullValue)
                            }
                    }
                }
        } else {
            img
        }
    }
}

/// Tag pill chip with color indicator, selection state, and optional delete button.
public struct TagChipView: View {
    public let name: String
    public let colorRGB: Int
    public let isSelected: Bool
    public let eInkMode: Bool
    public let compact: Bool
    public let onTap: (() -> Void)?
    public let onRemove: (() -> Void)?

    public init(
        name: String,
        colorRGB: Int,
        isSelected: Bool = false,
        eInkMode: Bool = false,
        compact: Bool = false,
        onTap: (() -> Void)? = nil,
        onRemove: (() -> Void)? = nil
    ) {
        self.name = name
        self.colorRGB = colorRGB
        self.isSelected = isSelected
        self.eInkMode = eInkMode
        self.compact = compact
        self.onTap = onTap
        self.onRemove = onRemove
    }

    @DSAmbient private var ambient
    @State private var hovering = false

    private var eInk: Bool { eInkMode || ambient.eInk }

    private var chipColor: Color {
        eInk ? .primary : Color(laPlaceRGB: colorRGB)
    }

    public var body: some View {
        HStack(spacing: compact ? 4 : 5) {
            Circle()
                .fill(chipColor)
                .frame(width: compact ? 6 : 7, height: compact ? 6 : 7)

            Text(name)
                .font(.system(size: compact ? 11 : 12, weight: .medium))
                .foregroundStyle(isSelected && !eInk ? chipColor : Color.primary.opacity(0.85))
                .lineLimit(1)

            if let onRemove {
                Button {
                    onRemove()
                } label: {
                    Image(systemName: "xmark")
                        .font(.system(size: 11, weight: .bold))
                        .foregroundStyle(.secondary)
                }
                .buttonStyle(.plain)
                .help("移除标签")
                .accessibilityLabel("移除标签 \(name)")
            }
        }
        .padding(.horizontal, compact ? 8 : 10)
        .frame(minHeight: compact ? 20 : 24)
        .background(
            Capsule(style: .continuous)
                .fill(
                    eInk
                        ? (isSelected ? Color.primary.opacity(0.14) : Color.clear)
                        : chipColor.opacity(isSelected ? 0.24 : (hovering && onTap != nil ? 0.17 : 0.11))
                )
        )
        .overlay {
            if eInk {
                Capsule(style: .continuous)
                    .strokeBorder(Color.primary, lineWidth: isSelected ? 1.5 : 0.75)
            }
        }
        .contentShape(Capsule())
        .onHover { hovering = $0 }
        .animation(ambient.animation(Theme.Motion.hover), value: hovering)
        .animation(ambient.animation(Theme.Motion.snappy), value: isSelected)
        .onTapGesture {
            onTap?()
        }
        .accessibilityElement(children: onRemove == nil ? .ignore : .contain)
        .accessibilityLabel(name)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }
}

/// Native macOS empty state placeholder bridged directly to `LaPlaceUI.LPEmptyState`.
public typealias EmptyStateView = LPEmptyState
