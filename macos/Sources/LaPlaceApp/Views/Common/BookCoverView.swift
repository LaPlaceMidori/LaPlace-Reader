import AppKit
import LaPlaceUI
import SwiftUI

/// Native macOS asynchronous book cover renderer with subtle book spine styling
/// and crisp E-Ink monochrome fallback. Never performs synchronous disk reads in `body`.
public struct BookCoverView: View {
    public let title: String
    public let author: String
    public let coverURL: URL?
    public let formatBadge: String?
    public let showTitleOnDefault: Bool
    public let showAuthorOnDefault: Bool
    public let eInkMode: Bool
    public let cornerRadius: CGFloat
    public let cacheBuster: Int

    @State private var loadedImage: NSImage?
    @State private var isLoading: Bool = false

    public init(
        title: String,
        author: String = "",
        coverURL: URL? = nil,
        formatBadge: String? = nil,
        showTitleOnDefault: Bool = true,
        showAuthorOnDefault: Bool = true,
        eInkMode: Bool = false,
        cornerRadius: CGFloat = 8,
        cacheBuster: Int = 0
    ) {
        self.title = title
        self.author = author
        self.coverURL = coverURL
        self.formatBadge = formatBadge
        self.showTitleOnDefault = showTitleOnDefault
        self.showAuthorOnDefault = showAuthorOnDefault
        self.eInkMode = eInkMode
        self.cornerRadius = cornerRadius
        self.cacheBuster = cacheBuster
    }

    private var taskKey: String {
        "\(coverURL?.path ?? "none")#\(cacheBuster)"
    }

    @DSAmbient private var ambient

    private var eInk: Bool { eInkMode || ambient.eInk }

    public var body: some View {
        GeometryReader { geo in
            let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
            ZStack {
                if let image = loadedImage {
                    Image(nsImage: image)
                        .resizable()
                        .aspectRatio(contentMode: .fill)
                        .frame(width: geo.size.width, height: geo.size.height)
                        .clipped()
                        .saturation(eInk ? 0 : 1)
                        .contrast(eInk ? 1.15 : 1.0)
                        .transition(.opacity)
                } else {
                    GeneratedCoverView(
                        title: title,
                        author: author,
                        formatBadge: formatBadge,
                        showTitle: showTitleOnDefault,
                        showAuthor: showAuthorOnDefault,
                        cornerRadius: cornerRadius
                    )
                    .transformEnvironment(\.dsAppearance) { if eInkMode { $0.eInk = true } }
                    .frame(width: geo.size.width, height: geo.size.height)
                }

                if !eInk {
                    // Spine crease: dark groove + soft highlight along the binding edge.
                    HStack(spacing: 0) {
                        LinearGradient(
                            stops: [
                                .init(color: .black.opacity(0.22), location: 0),
                                .init(color: .white.opacity(0.16), location: 0.28),
                                .init(color: .black.opacity(0.06), location: 0.55),
                                .init(color: .clear, location: 1)
                            ],
                            startPoint: .leading,
                            endPoint: .trailing
                        )
                        .frame(width: max(6, geo.size.width * 0.075))
                        Spacer(minLength: 0)
                    }
                    .allowsHitTesting(false)

                    // Soft top-left sheen for depth.
                    LinearGradient(
                        colors: [.white.opacity(0.10), .clear],
                        startPoint: .topLeading,
                        endPoint: UnitPoint(x: 0.6, y: 0.4)
                    )
                    .allowsHitTesting(false)
                }

                // Format badge over real covers (generated covers draw their own).
                if loadedImage != nil, let formatBadge, !formatBadge.isEmpty, geo.size.width >= 90 {
                    VStack {
                        Spacer()
                        HStack {
                            Spacer()
                            Text(formatBadge.uppercased())
                                .font(.system(size: 11, weight: .semibold, design: .rounded))
                                .padding(.horizontal, 6)
                                .padding(.vertical, 2)
                                .foregroundStyle(eInk ? Color.primary : Color.white)
                                .background(
                                    Capsule(style: .continuous)
                                        .fill(eInk ? AnyShapeStyle(ambient.surface(.raised)) : AnyShapeStyle(Color.black.opacity(0.55)))
                                )
                                .overlay(
                                    Capsule(style: .continuous)
                                        .strokeBorder(eInk ? Color.primary : Color.white.opacity(0.18), lineWidth: eInk ? 0.75 : 0.5)
                                )
                                .padding(6)
                        }
                    }
                    .allowsHitTesting(false)
                }
            }
            .frame(width: geo.size.width, height: geo.size.height)
            .clipShape(shape)
            // 0.5pt inner highlight + hairline edge
            .overlay(
                shape.strokeBorder(
                    eInk
                        ? AnyShapeStyle(Color.primary.opacity(0.85))
                        : AnyShapeStyle(LinearGradient(colors: [.white.opacity(0.35), .black.opacity(0.18)], startPoint: .top, endPoint: .bottom)),
                    lineWidth: eInk ? 1 : 0.5
                )
            )
            .dsShadow(Theme.Shadow.cover)
            .transformEnvironment(\.dsAppearance) { if eInkMode { $0.eInk = true } }
            .animation(ambient.animation(Theme.Motion.smooth), value: loadedImage != nil)
        }
        .aspectRatio(2.0 / 3.0, contentMode: .fit)
        .task(id: taskKey) {
            guard let url = coverURL else {
                loadedImage = nil
                return
            }
            isLoading = true
            let img = await CoverImageCache.shared.image(for: url, maxPixelSize: 600)
            if !Task.isCancelled {
                loadedImage = img
                isLoading = false
            }
        }
    }
}
