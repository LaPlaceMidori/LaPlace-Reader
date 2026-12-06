import LaPlaceUI
import SwiftUI

/// Bottom floating glass progress scrubber: chapter ticks, drag-to-seek with a live
/// preview bubble, chapter stepper buttons and a chapter / page / percent readout.
struct ReaderProgressScrubber: View {
    static let maxDisplayedTicks = 36
    static let minimumTickSpacing: CGFloat = 12

    let progress: Double
    let ticks: [Double]
    let chapterTitle: String
    let readout: String
    let stepNoun: String
    let previewLabel: (Double) -> String
    let onSeek: (Double) -> Void
    let onPrevious: () -> Void
    let onNext: () -> Void
    @Binding var isScrubbing: Bool

    @DSAmbient private var ambient
    @State private var dragFraction: Double?
    @State private var isHoveringTrack = false

    private var shownFraction: Double { min(max(dragFraction ?? progress, 0), 1) }

    /// Filters raw chapter boundary fractions so long books (> 36 chapters) stay sleek with
    /// zero tick clutter, and shorter books maintain >= 12pt spacing between adjacent marks.
    static func visibleTickFractions(ticks: [Double], trackWidth: CGFloat) -> [Double] {
        guard ticks.count <= maxDisplayedTicks, trackWidth > 0 else { return [] }
        var result: [Double] = []
        var lastX: CGFloat?
        for tick in ticks.sorted() where tick > 0.015 && tick < 0.985 {
            let x = trackWidth * CGFloat(tick)
            if let prev = lastX, x - prev < minimumTickSpacing {
                continue
            }
            result.append(tick)
            lastX = x
        }
        return result
    }

    var body: some View {
        ViewThatFits(in: .horizontal) {
            capsule(showsTitle: true)
            capsule(showsTitle: false)
        }
        .frame(maxWidth: 720)
    }

    private func capsule(showsTitle: Bool) -> some View {
        HStack(spacing: Theme.Space.s) {
            stepButton("chevron.left", help: "上一\(stepNoun)", label: "上一\(stepNoun)", action: onPrevious)

            if showsTitle, !chapterTitle.isEmpty {
                Text(chapterTitle)
                    .font(.system(size: 12, weight: .medium, design: .serif))
                    .foregroundStyle(.primary.opacity(0.84))
                    .lineLimit(1)
                    .frame(maxWidth: 150, alignment: .leading)
                    .truncationMode(.tail)
            }

            track
                .frame(minWidth: 140)

            Text(readout)
                .font(.system(size: 12, weight: .medium, design: .rounded).monospacedDigit())
                .foregroundStyle(.primary.opacity(0.88))
                .lineLimit(1)
                .fixedSize()
                .contentTransition(.numericText())
                .animation(ambient.animation(.smooth(duration: 0.25)), value: readout)

            stepButton("chevron.right", help: "下一\(stepNoun)", label: "下一\(stepNoun)", action: onNext)
        }
        .padding(.horizontal, Theme.Space.m)
        .frame(height: 40)
        .readerGlass(in: Capsule(style: .continuous), eInk: ambient.eInk)
        .accessibilityElement(children: .contain)
    }

    private func stepButton(_ symbol: String, help: String, label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
        }
        .buttonStyle(ReaderIconButtonStyle(size: 28, eInk: ambient.eInk))
        .help(help)
        .accessibilityLabel(label)
    }

    // MARK: Track

    private var track: some View {
        GeometryReader { proxy in
            let width = max(proxy.size.width, 1)
            let active = isScrubbing || isHoveringTrack
            let trackHeight: CGFloat = active ? 6 : 4
            let thumbSize: CGFloat = active ? 16 : 12
            let thumbX = min(max(0, width * shownFraction - thumbSize / 2), max(0, width - thumbSize))
            let drawnTicks = Self.visibleTickFractions(ticks: ticks, trackWidth: width)

            ZStack(alignment: .leading) {
                Capsule(style: .continuous)
                    .fill(Color.primary.opacity(ambient.eInk ? 0.25 : 0.14))
                    .frame(height: trackHeight)

                Capsule(style: .continuous)
                    .fill(ambient.eInk ? AnyShapeStyle(Color.primary) : AnyShapeStyle(ambient.accentHorizontalGradient))
                    .frame(width: max(trackHeight, thumbX + thumbSize / 2), height: trackHeight)

                if !drawnTicks.isEmpty {
                    Canvas { context, size in
                        for tick in drawnTicks {
                            let x = size.width * tick
                            let passed = tick <= shownFraction
                            let rect = CGRect(x: x - 0.75, y: size.height / 2 - 4.5, width: 1.5, height: 9)
                            context.fill(
                                Path(roundedRect: rect, cornerRadius: 0.75),
                                with: .color(passed ? Color.white.opacity(0.75) : Color.primary.opacity(0.28))
                            )
                        }
                    }
                    .allowsHitTesting(false)
                }

                Circle()
                    .fill(Color.white)
                    .frame(width: thumbSize, height: thumbSize)
                    .shadow(color: .black.opacity(ambient.eInk ? 0 : 0.28), radius: 3, y: 1)
                    .overlay(Circle().strokeBorder(Color.primary.opacity(ambient.eInk ? 0.9 : 0.08), lineWidth: ambient.eInk ? 1.2 : 0.5))
                    .offset(x: thumbX)
            }
            .frame(height: proxy.size.height)
            .contentShape(Rectangle())
            .animation(ambient.animation(.snappy(duration: 0.18)), value: active)
            .onHover { isHoveringTrack = $0 }
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { value in
                        isScrubbing = true
                        dragFraction = min(max(value.location.x / width, 0), 1)
                    }
                    .onEnded { value in
                        let final = min(max(value.location.x / width, 0), 1)
                        dragFraction = nil
                        isScrubbing = false
                        onSeek(final)
                    }
            )
            .overlay(alignment: .topLeading) {
                if let fraction = dragFraction {
                    Text(previewLabel(fraction))
                        .font(.system(size: 12, weight: .medium, design: .rounded).monospacedDigit())
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 5)
                        .readerGlass(in: Capsule(style: .continuous), eInk: ambient.eInk, elevated: true)
                        .fixedSize()
                        .offset(x: min(max(width * fraction - 70, -40), max(width - 120, 0)), y: -40)
                        .allowsHitTesting(false)
                        .transition(.opacity)
                }
            }
        }
        .frame(height: 28)
        .accessibilityElement()
        .accessibilityLabel("阅读进度")
        .accessibilityValue(ReaderFormat.percent(progress))
        .accessibilityAdjustableAction { direction in
            switch direction {
            case .increment: onSeek(min(progress + 0.01, 1))
            case .decrement: onSeek(max(progress - 0.01, 0))
            @unknown default: break
            }
        }
        .help("拖动以跳转阅读位置")
    }
}
