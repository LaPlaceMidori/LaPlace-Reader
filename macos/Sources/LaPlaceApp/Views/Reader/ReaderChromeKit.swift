import AppKit
import LaPlaceUI
import SwiftUI

// MARK: - Reader chrome kit
//
// Small private-to-the-reader toolkit shared by the reader chrome files
// (window, sidebar, style popover, selection popover, TTS pill, lightbox).
// Glass is used for FLOATING chrome only (top bar, scrubber, selection capsule,
// TTS pill). Everything inside popovers / sidebars uses solid tinted surfaces.
// Honours E-Ink (flat, hairline outlines, no shadow), Reduce Transparency
// (opaque fallback) and Reduce Motion.

// MARK: Glass surface

struct ReaderGlassSurface<S: InsettableShape>: ViewModifier {
    @DSAmbient private var ambient

    let shape: S
    let interactive: Bool
    let tint: Color?
    let elevated: Bool
    let frosted: Bool

    func body(content: Content) -> some View {
        let base = content
            .background {
                if !ambient.flatChrome && frosted {
                    shape.fill(ambient.surface(.raised).opacity(ambient.isDark ? 0.58 : 0.72))
                }
            }
            .dsGlass(in: shape, tint: tint, interactive: interactive)

        if ambient.flatChrome {
            base.dsShadow(elevated ? Theme.Shadow.raised : Theme.Shadow.hairline)
        } else {
            base
        }
    }
}

private struct ReaderCardModifier: ViewModifier {
    @DSAmbient private var ambient

    let padding: CGFloat
    let radius: CGFloat
    let eInkOverride: Bool

    private var isEInk: Bool { eInkOverride || ambient.eInk }

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)
        content
            .padding(padding)
            .background(
                shape.fill(isEInk ? Color.clear : ambient.surface(.inset))
            )
            .overlay(
                shape.strokeBorder(
                    isEInk ? Color.primary.opacity(0.75) : ambient.hairline,
                    lineWidth: isEInk ? 1 : ambient.hairlineWidth
                )
            )
    }
}

extension View {
    /// Floating Liquid Glass surface with opaque / E-Ink fallbacks and optional frosted backing for text legibility.
    func readerGlass<S: InsettableShape>(
        in shape: S,
        eInk: Bool = false,
        interactive: Bool = false,
        tint: Color? = nil,
        elevated: Bool = true,
        frosted: Bool = true
    ) -> some View {
        modifier(ReaderGlassSurface(shape: shape, interactive: interactive, tint: tint, elevated: elevated, frosted: frosted))
    }

    /// Solid tinted card used inside popovers and inspectors (never glass-on-glass).
    func readerCard(padding: CGFloat = 12, radius: CGFloat = 12, eInk: Bool = false) -> some View {
        modifier(ReaderCardModifier(padding: padding, radius: radius, eInkOverride: eInk))
    }

    /// Animation that collapses to `nil` in E-Ink mode.
    func readerAnimation<V: Equatable>(_ animation: Animation? = .smooth(duration: 0.28), value: V, eInk: Bool) -> some View {
        self.animation(eInk ? nil : animation, value: value)
    }
}

// MARK: Icon button style

/// 32pt quiet icon button: soft hover plate, pressed squish, optional active tint.
struct ReaderIconButtonStyle: ButtonStyle {
    var isActive: Bool = false
    var size: CGFloat = 32
    var eInk: Bool = false

    func makeBody(configuration: Configuration) -> some View {
        ReaderIconButtonBody(configuration: configuration, isActive: isActive, size: size, eInk: eInk)
    }
}

private struct ReaderIconButtonBody: View {
    let configuration: ButtonStyleConfiguration
    let isActive: Bool
    let size: CGFloat
    let eInk: Bool

    @DSAmbient private var ambient
    @Environment(\.isEnabled) private var isEnabled
    @State private var isHovering = false

    private var flat: Bool { eInk || ambient.eInk }

    var body: some View {
        configuration.label
            .labelStyle(.iconOnly)
            .font(.system(size: 14, weight: .medium))
            .foregroundStyle(isActive ? ambient.accent : Color.primary.opacity(isEnabled ? 0.82 : 0.32))
            .frame(minWidth: size, minHeight: size)
            .background(
                Circle()
                    .fill(plateColor)
            )
            .overlay {
                if flat && isActive {
                    Circle().strokeBorder(Color.primary, lineWidth: 1.2)
                }
            }
            .contentShape(Circle())
            .scaleEffect(configuration.isPressed && !flat ? 0.92 : 1)
            .animation(flat || ambient.still ? nil : .snappy(duration: 0.18), value: configuration.isPressed)
            .animation(flat || ambient.still ? nil : .smooth(duration: 0.16), value: isHovering)
            .onHover { isHovering = $0 }
    }

    private var plateColor: Color {
        if flat { return .clear }
        if isActive { return ambient.accent.opacity(configuration.isPressed ? 0.26 : (ambient.isDark ? 0.22 : 0.15)) }
        if configuration.isPressed { return Color.primary.opacity(0.14) }
        if isHovering && isEnabled { return Color.primary.opacity(0.08) }
        return .clear
    }
}

// MARK: Pill (text) button style

/// Compact capsule action used for text actions inside cards and popovers.
struct ReaderPillButtonStyle: ButtonStyle {
    var isProminent: Bool = false
    var isActive: Bool = false
    var eInk: Bool = false

    func makeBody(configuration: Configuration) -> some View {
        ReaderPillButtonBody(configuration: configuration, isProminent: isProminent, isActive: isActive, eInk: eInk)
    }
}

private struct ReaderPillButtonBody: View {
    let configuration: ButtonStyleConfiguration
    let isProminent: Bool
    let isActive: Bool
    let eInk: Bool

    @DSAmbient private var ambient
    @Environment(\.isEnabled) private var isEnabled
    @State private var isHovering = false

    private var flat: Bool { eInk || ambient.eInk }

    var body: some View {
        configuration.label
            .font(.system(size: 12, weight: .medium))
            .foregroundStyle(foreground)
            .padding(.horizontal, 12)
            .frame(minHeight: 28)
            .background(Capsule(style: .continuous).fill(fill))
            .overlay {
                if flat {
                    Capsule(style: .continuous).strokeBorder(Color.primary, lineWidth: 1)
                }
            }
            .opacity(isEnabled ? 1 : 0.45)
            .contentShape(Capsule(style: .continuous))
            .scaleEffect(configuration.isPressed && !flat ? 0.96 : 1)
            .animation(flat || ambient.still ? nil : .snappy(duration: 0.16), value: configuration.isPressed)
            .onHover { isHovering = $0 }
    }

    private var foreground: Color {
        if isProminent && !flat { return .white }
        if isActive { return ambient.accent }
        return Color.primary.opacity(0.88)
    }

    private var fill: Color {
        if flat { return isProminent ? Color.primary.opacity(0.12) : .clear }
        if isProminent { return ambient.accent.opacity(configuration.isPressed ? 0.78 : (isHovering ? 0.92 : 1)) }
        if isActive { return ambient.accentSelectionFill }
        return Color.primary.opacity(configuration.isPressed ? 0.14 : (isHovering ? 0.10 : 0.06))
    }
}

// MARK: Section label

struct ReaderSectionLabel: View {
    let title: String
    var systemImage: String?
    var trailing: AnyView?

    init(_ title: String, systemImage: String? = nil) {
        self.title = title
        self.systemImage = systemImage
        self.trailing = nil
    }

    init<T: View>(_ title: String, systemImage: String? = nil, @ViewBuilder trailing: () -> T) {
        self.title = title
        self.systemImage = systemImage
        self.trailing = AnyView(trailing())
    }

    var body: some View {
        HStack(spacing: 6) {
            if let systemImage {
                Image(systemName: systemImage)
                    .environment(\.locale, Locale(identifier: "en_US"))
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(.secondary)
                    .symbolRenderingMode(.hierarchical)
            }
            Text(title)
                .font(.system(size: 11, weight: .semibold))
                .foregroundStyle(.secondary)
                .textCase(nil)
                .tracking(0.4)
            Spacer(minLength: 0)
            trailing
        }
    }
}

// MARK: Waveform (animated "now playing" bars)

struct ReaderWaveform: View {
    var isActive: Bool
    var eInk: Bool = false
    var barCount: Int = 5
    var tint: Color? = nil

    @DSAmbient private var ambient

    var body: some View {
        let flat = eInk || ambient.eInk
        let animated = isActive && !flat && !ambient.still
        let resolvedTint = ambient.resolveTint(tint)
        TimelineView(.animation(minimumInterval: 1.0 / 24.0, paused: !animated)) { context in
            let t = context.date.timeIntervalSinceReferenceDate
            HStack(alignment: .center, spacing: 2.5) {
                ForEach(0..<barCount, id: \.self) { index in
                    let phase = t * 4.2 + Double(index) * 0.9
                    let level = animated ? 0.35 + 0.65 * abs(sin(phase)) : (isActive ? 0.6 : 0.3)
                    Capsule(style: .continuous)
                        .fill(flat ? Color.primary : resolvedTint)
                        .frame(width: 3, height: 4 + 14 * level)
                }
            }
            .frame(height: 20)
        }
        .accessibilityHidden(true)
    }
}

// MARK: Shared small helpers

enum ReaderFormat {
    static func percent(_ value: Double) -> String {
        "\(Int((min(max(value, 0), 1) * 100).rounded()))%"
    }
}
