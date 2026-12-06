import LaPlaceUI
import SwiftUI

// MARK: - Shared chrome for AI "plan" cards (bookshelf / tags)

struct ANPlanStat: Identifiable {
    let id = UUID()
    let kind: ANDiffKind
    let text: String
}

/// Solid card with icon-tile header, diff-stat chips, content area and an inset action footer.
struct ANPlanCardChrome<Content: View, Footer: View>: View {
    let icon: String
    let title: String
    let subtitle: String?
    let stats: [ANPlanStat]
    let isApplied: Bool
    @ViewBuilder var content: () -> Content
    @ViewBuilder var footer: () -> Footer

    @DSAmbient private var ambient

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            header
                .padding(.horizontal, Theme.Space.l)
                .padding(.top, Theme.Space.l)
                .padding(.bottom, Theme.Space.m)

            VStack(alignment: .leading, spacing: Theme.Space.m) {
                content()
            }
            .padding(.horizontal, Theme.Space.l)
            .padding(.bottom, Theme.Space.l)

            Rectangle()
                .fill(ambient.hairline)
                .frame(height: ambient.hairlineWidth)

            footer()
                .padding(.horizontal, Theme.Space.l)
                .padding(.vertical, Theme.Space.m)
                .frame(maxWidth: .infinity, minHeight: 56, alignment: .leading)
                .background(ambient.eInk ? Color.clear : ambient.surface(.inset).opacity(0.55))
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .dsSurface(.raised, radius: Theme.Radius.card)
        .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous))
        .overlay {
            if isApplied && !ambient.eInk {
                RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous)
                    .strokeBorder(Theme.success.opacity(0.35), lineWidth: 1)
            }
        }
        .dsShadow(Theme.Shadow.card)
        .accessibilityElement(children: .contain)
    }

    private var header: some View {
        VStack(alignment: .leading, spacing: Theme.Space.m) {
            HStack(alignment: .center, spacing: Theme.Space.m) {
                Image(systemName: icon)
                    .font(.system(size: 16, weight: .medium))
                    .foregroundStyle(ambient.eInk ? AnyShapeStyle(Color.primary) : AnyShapeStyle(ambient.accentGradient))
                    .frame(width: 36, height: 36)
                    .background(
                        RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                            .fill(ambient.eInk ? AnyShapeStyle(Color.clear) : AnyShapeStyle(ambient.accentWash))
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                            .strokeBorder(ambient.eInk ? Color.primary : ambient.accent.opacity(0.16), lineWidth: ambient.eInk ? 1 : 0.5)
                    )
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(Theme.Typography.headline)
                    if let subtitle, !subtitle.isEmpty {
                        Text(subtitle)
                            .font(Theme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                Spacer(minLength: Theme.Space.s)
                if isApplied {
                    StatusBadge("已应用", status: .success, showsIcon: true)
                }
            }

            if !stats.isEmpty {
                FlowLayout(spacing: Theme.Space.s, rowSpacing: Theme.Space.s) {
                    ForEach(stats) { stat in
                        HStack(spacing: 5) {
                            Image(systemName: stat.kind.glyph)
                                .font(.system(size: 11, weight: .bold))
                            Text(stat.text)
                                .font(Theme.Typography.micro)
                        }
                        .foregroundStyle(ambient.tint(stat.kind.color))
                        .padding(.horizontal, 9)
                        .frame(minHeight: 24)
                        .background(Capsule(style: .continuous).fill(ambient.eInk ? Color.clear : stat.kind.color.opacity(0.14)))
                        .overlay { if ambient.eInk { Capsule(style: .continuous).strokeBorder(Color.primary, lineWidth: 1) } }
                    }
                }
            }
        }
    }
}

/// A diff row: coloured glyph + content, optionally with a nested block.
struct ANDiffRow<Content: View>: View {
    let kind: ANDiffKind?
    @ViewBuilder var content: () -> Content

    var body: some View {
        HStack(alignment: .top, spacing: Theme.Space.m) {
            if let kind {
                ANDiffGlyph(kind: kind).padding(.top, 1)
            } else {
                Color.clear.frame(width: 22, height: 22)
            }
            content()
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

/// Application footer: result message on the left, prominent primary button on the right.
struct ANPlanFooter: View {
    let isApplied: Bool
    let resultText: String?
    let errorText: String?
    let isApplying: Bool
    let applyTitle: String
    let canApply: Bool
    let appliedFallback: String
    var pendingHint: String = ""
    let onApply: () -> Void

    @DSAmbient private var ambient

    var body: some View {
        HStack(spacing: Theme.Space.m) {
            VStack(alignment: .leading, spacing: 3) {
                if let errorText {
                    Label(errorText, systemImage: "xmark.octagon.fill")
                        .font(Theme.Typography.caption)
                        .foregroundStyle(ambient.tint(Theme.danger))
                        .fixedSize(horizontal: false, vertical: true)
                } else if let resultText {
                    Label(resultText, systemImage: "checkmark.circle.fill")
                        .font(Theme.Typography.caption)
                        .foregroundStyle(ambient.tint(Theme.success))
                        .fixedSize(horizontal: false, vertical: true)
                } else if isApplied {
                    Label(appliedFallback, systemImage: "checkmark.circle.fill")
                        .font(Theme.Typography.caption)
                        .foregroundStyle(.secondary)
                } else if !pendingHint.isEmpty {
                    Text(pendingHint)
                        .font(Theme.Typography.caption)
                        .foregroundStyle(.secondary)
                }
            }
            Spacer(minLength: Theme.Space.s)
            if !isApplied {
                Button(action: onApply) {
                    HStack(spacing: 6) {
                        if isApplying {
                            ProgressView().controlSize(.small).scaleEffect(0.75)
                                .frame(width: 14, height: 14)
                            Text("正在应用…")
                        } else {
                            Image(systemName: "checkmark")
                                .font(.system(size: 12, weight: .bold))
                            Text(applyTitle)
                        }
                    }
                }
                .buttonStyle(.dsPrimary)
                .disabled(isApplying || !canApply)
                .help(applyTitle)
            }
        }
    }
}
