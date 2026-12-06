import LaPlaceUI
import SwiftUI

// MARK: - Reader loading / error / empty states

struct ReaderLoadingStateView: View {
    let title: String?
    let textColor: Color

    @DSAmbient private var ambient

    var body: some View {
        VStack(spacing: Theme.Space.l) {
            ZStack {
                Circle()
                    .fill(ambient.eInk ? Color.clear : ambient.accentTintFill)
                    .frame(width: 72, height: 72)
                Image(systemName: "book.pages")
                    .font(.system(size: 30, weight: .medium))
                    .symbolRenderingMode(.hierarchical)
                    .foregroundStyle(ambient.accent)
                    .symbolEffect(.pulse, options: .repeating, isActive: !ambient.still)
            }

            VStack(spacing: Theme.Space.xs) {
                Text("正在打开")
                    .font(.system(size: 13, weight: .medium))
                    .foregroundStyle(textColor.opacity(0.6))
                if let title, !title.isEmpty {
                    Text("《\(title)》")
                        .font(.system(size: 17, weight: .semibold, design: .serif))
                        .foregroundStyle(textColor.opacity(0.9))
                        .lineLimit(2)
                        .multilineTextAlignment(.center)
                }
            }

            VStack(alignment: .leading, spacing: 10) {
                SkeletonBlock(height: 10, radius: 5).frame(width: 260)
                SkeletonBlock(height: 10, radius: 5).frame(width: 220)
                SkeletonBlock(height: 10, radius: 5).frame(width: 240)
            }
            .opacity(0.7)
        }
        .padding(Theme.Space.xl)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .combine)
        .accessibilityLabel("正在打开书籍")
    }
}

struct ReaderErrorStateView: View {
    let message: String
    let textColor: Color
    var closeLabel: String = "返回书架"
    let onRetry: () -> Void
    let onClose: () -> Void

    @DSAmbient private var ambient

    var body: some View {
        VStack(spacing: Theme.Space.l) {
            ZStack {
                Circle()
                    .fill(Theme.danger.opacity(ambient.eInk ? 0 : 0.12))
                    .frame(width: 72, height: 72)
                    .overlay {
                        if ambient.eInk {
                            Circle().strokeBorder(Color.primary, lineWidth: 1.2)
                        }
                    }
                Image(systemName: "exclamationmark.triangle")
                    .font(.system(size: 30, weight: .medium))
                    .symbolRenderingMode(.hierarchical)
                    .foregroundStyle(ambient.eInk ? Color.primary : Theme.danger)
            }

            VStack(spacing: Theme.Space.s) {
                Text("无法打开书籍")
                    .font(.system(size: 17, weight: .semibold))
                    .foregroundStyle(textColor.opacity(0.92))
                Text(message)
                    .font(.system(size: 13))
                    .foregroundStyle(textColor.opacity(0.6))
                    .multilineTextAlignment(.center)
                    .lineLimit(5)
                    .frame(maxWidth: 380)
                    .textSelection(.enabled)
            }

            HStack(spacing: Theme.Space.m) {
                Button(closeLabel, action: onClose)
                    .buttonStyle(.dsSecondary)
                    .keyboardShortcut(.cancelAction)
                Button {
                    onRetry()
                } label: {
                    Label("重试", systemImage: "arrow.clockwise")
                }
                .buttonStyle(.dsPrimary)
                .keyboardShortcut(.defaultAction)
            }
        }
        .padding(Theme.Space.xl)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

struct ReaderPlaceholderStateView: View {
    let systemImage: String
    let title: String
    let message: String?
    let textColor: Color

    var body: some View {
        VStack(spacing: Theme.Space.m) {
            Image(systemName: systemImage)
                .font(.system(size: 34, weight: .medium))
                .symbolRenderingMode(.hierarchical)
                .foregroundStyle(textColor.opacity(0.45))
            Text(title)
                .font(.system(size: 15, weight: .semibold))
                .foregroundStyle(textColor.opacity(0.8))
            if let message {
                Text(message)
                    .font(.system(size: 13))
                    .foregroundStyle(textColor.opacity(0.55))
                    .multilineTextAlignment(.center)
            }
        }
        .padding(Theme.Space.xl)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}
