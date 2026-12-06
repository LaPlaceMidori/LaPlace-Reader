import LaPlaceUI
import SwiftUI

// MARK: - GeneratedCoverView

/// Deterministic generated cover: gradient + motif (from the title hash), serif title, subtle format badge.
/// Fills its proposed frame; use inside a 2:3 container (BookCoverView does that for you).
public struct GeneratedCoverView: View {
    public let title: String
    public var author: String
    public var formatBadge: String?
    public var showTitle: Bool
    public var showAuthor: Bool
    public var cornerRadius: CGFloat

    @DSAmbient private var ambient

    public init(
        title: String,
        author: String = "",
        formatBadge: String? = nil,
        showTitle: Bool = true,
        showAuthor: Bool = true,
        cornerRadius: CGFloat = Theme.Radius.cover
    ) {
        self.title = title
        self.author = author
        self.formatBadge = formatBadge
        self.showTitle = showTitle
        self.showAuthor = showAuthor
        self.cornerRadius = cornerRadius
    }

    // Muted-vivid duotone palettes (top-left, bottom-right).
    private static let palettes: [(Int, Int)] = [
        (0x3730A3, 0x7C3AED), // indigo → violet
        (0x0F4C5C, 0x2A9D8F), // deep teal
        (0x7F1D4F, 0xE0567F), // berry → rose
        (0x1E3A8A, 0x38BDF8), // navy → sky
        (0x7C2D12, 0xF59E0B), // ember → amber
        (0x14532D, 0x65A30D), // forest → lime
        (0x3F3A66, 0xA78BFA), // dusk lavender
        (0x831843, 0xF97316), // plum → orange
        (0x155E75, 0x6366F1), // lagoon → indigo
        (0x44403C, 0xA8A29E), // stone
        (0x4C1D95, 0xEC4899), // grape → pink
        (0x064E3B, 0x14B8A6)  // spruce → teal
    ]

    static func hash(_ s: String) -> UInt64 {
        var h: UInt64 = 5381
        for b in s.utf8 { h = (h << 5) &+ h &+ UInt64(b) }
        return h
    }

    /// Palette used for a title — also usable for tinting hero backdrops.
    public static func colors(for title: String) -> [Color] {
        let p = palettes[Int(hash(title) % UInt64(palettes.count))]
        return [Color(laPlaceRGB: p.0), Color(laPlaceRGB: p.1)]
    }

    public var body: some View {
        GeometryReader { geo in
            let w = geo.size.width
            let h = geo.size.height
            let hv = Self.hash(title)
            let motif = Int((hv >> 8) % 4)
            let cols = Self.colors(for: title)
            ZStack {
                if ambient.eInk {
                    ambient.surface(.raised)
                } else {
                    LinearGradient(colors: cols, startPoint: .topLeading, endPoint: .bottomTrailing)
                    motifView(motif, w: w, h: h)
                    // soft top sheen
                    LinearGradient(colors: [.white.opacity(0.16), .clear], startPoint: .top, endPoint: .center)
                }

                VStack(alignment: .leading, spacing: max(4, w * 0.03)) {
                    if showTitle {
                        Text(title.isEmpty ? "无标题" : title)
                            .font(.system(size: max(11, min(22, w * 0.125)), weight: .semibold, design: .serif))
                            .foregroundStyle(ambient.eInk ? Color.primary : Color.white)
                            .lineLimit(5)
                            .minimumScaleFactor(0.8)
                            .multilineTextAlignment(.leading)
                            .shadow(color: .black.opacity(ambient.eInk ? 0 : 0.18), radius: 2, y: 1)
                    }
                    if showTitle && showAuthor && !author.isEmpty && w >= 90 {
                        Rectangle()
                            .fill(ambient.eInk ? Color.primary.opacity(0.4) : Color.white.opacity(0.5))
                            .frame(width: max(14, w * 0.14), height: 1)
                    }
                    if showAuthor, !author.isEmpty, w >= 90 {
                        Text(author)
                            .font(.system(size: max(11, min(13, w * 0.075)), weight: .regular, design: .serif))
                            .foregroundStyle(ambient.eInk ? Color.secondary : Color.white.opacity(0.82))
                            .lineLimit(2)
                    }
                    Spacer(minLength: 0)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                .padding(.leading, max(12, w * 0.15))
                .padding(.trailing, max(10, w * 0.11))
                .padding(.top, max(12, h * 0.1))
                .padding(.bottom, max(10, h * 0.08))

                if let formatBadge, !formatBadge.isEmpty, w >= 90 {
                    VStack {
                        Spacer()
                        HStack {
                            Spacer()
                            Text(formatBadge.uppercased())
                                .font(.system(size: 11, weight: .semibold, design: .rounded))
                                .foregroundStyle(ambient.eInk ? Color.primary : Color.white.opacity(0.9))
                                .padding(.horizontal, 6)
                                .padding(.vertical, 2)
                                .background(
                                    Capsule(style: .continuous)
                                        .fill(ambient.eInk ? Color.clear : Color.black.opacity(0.22))
                                )
                                .overlay {
                                    if ambient.eInk { Capsule(style: .continuous).strokeBorder(Color.primary, lineWidth: 0.75) }
                                }
                        }
                    }
                    .padding(8)
                }
            }
            .frame(width: w, height: h)
            .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
        }
        .aspectRatio(2.0 / 3.0, contentMode: .fit)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(title.isEmpty ? "无标题" : title)
    }

    @ViewBuilder
    private func motifView(_ motif: Int, w: CGFloat, h: CGFloat) -> some View {
        switch motif {
        case 0:
            Circle()
                .fill(RadialGradient(colors: [.white.opacity(0.22), .white.opacity(0)], center: .center, startRadius: 0, endRadius: w * 0.7))
                .frame(width: w * 1.4, height: w * 1.4)
                .position(x: w * 0.95, y: h * 0.92)
        case 1:
            ForEach(0..<4, id: \.self) { i in
                Circle()
                    .strokeBorder(Color.white.opacity(0.13 - Double(i) * 0.02), lineWidth: 1)
                    .frame(width: w * (0.7 + CGFloat(i) * 0.35), height: w * (0.7 + CGFloat(i) * 0.35))
                    .position(x: w * 0.9, y: h * 1.0)
            }
        case 2:
            Rectangle()
                .fill(LinearGradient(colors: [.white.opacity(0.14), .white.opacity(0)], startPoint: .top, endPoint: .bottom))
                .frame(width: w * 0.5, height: h * 1.6)
                .rotationEffect(.degrees(28))
                .position(x: w * 0.78, y: h * 0.62)
        default:
            VStack(spacing: h * 0.035) {
                Spacer()
                ForEach(0..<4, id: \.self) { i in
                    Capsule().fill(Color.white.opacity(0.10 - Double(i) * 0.015)).frame(height: max(2, h * 0.012))
                        .padding(.trailing, w * CGFloat(i) * 0.12)
                }
            }
            .padding(.leading, w * 0.15)
            .padding(.bottom, h * 0.2)
            .padding(.trailing, w * 0.12)
        }
    }
}
