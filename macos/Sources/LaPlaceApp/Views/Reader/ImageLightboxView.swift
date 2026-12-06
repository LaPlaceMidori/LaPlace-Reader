import AppKit
import LaPlaceUI
import SwiftUI
import UniformTypeIdentifiers

/// Native macOS zoomable and pannable lightbox viewer for inline book images and illustrations.
///
/// Dark glass: a near-black layered backdrop, a floating glass toolbar, a floating caption
/// pill and a toast capsule. The whole lightbox is forced to the dark colour scheme.
public struct ImageLightboxView: View {
    public let image: NSImage
    public let caption: String?

    @Environment(\.dismiss) private var dismiss
    @DSAmbient private var ambient

    @State private var scale: CGFloat = 1.0
    @State private var lastScale: CGFloat = 1.0
    @State private var offset: CGSize = .zero
    @State private var lastOffset: CGSize = .zero
    @State private var toast: LightboxToast?

    private let minScale: CGFloat = 0.25
    private let maxScale: CGFloat = 6.0

    public init(image: NSImage, caption: String? = nil) {
        self.image = image
        self.caption = caption
    }

    private var hasCaption: Bool {
        if let caption, !caption.isEmpty { return true }
        return false
    }

    private var motion: Animation? {
        ambient.animation(.smooth(duration: 0.3))
    }

    public var body: some View {
        ZStack {
            backdrop
            imageStage

            VStack(spacing: 0) {
                toolbar
                    .padding(.horizontal, Theme.Space.l)
                    .padding(.top, Theme.Space.m)
                if let toast {
                    ToastPill(toast: toast, flat: ambient.flatChrome)
                        .padding(.top, Theme.Space.s)
                        .transition(
                            ambient.still
                                ? .opacity
                                : .move(edge: .top).combined(with: .opacity).combined(with: .scale(scale: 0.92))
                        )
                }
                Spacer(minLength: 0)
                if let caption, hasCaption {
                    captionPill(caption)
                        .padding(.horizontal, Theme.Space.xl)
                        .padding(.bottom, Theme.Space.l)
                }
            }
        }
        .frame(minWidth: 720, idealWidth: 960, minHeight: 520, idealHeight: 680)
        .background(Color(laPlaceRGB: 0x0B0C0F))
        .ignoresSafeArea()
        .preferredColorScheme(.dark)
        .background(ScrollWheelZoomCatcher { event in handleScroll(event) })
        .task(id: toast?.id) {
            guard toast != nil else { return }
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            guard !Task.isCancelled else { return }
            withAnimation(motion) { toast = nil }
        }
    }

    // MARK: Backdrop

    private var backdrop: some View {
        ZStack {
            Color(laPlaceRGB: 0x0B0C0F)
            if !ambient.eInk {
                RadialGradient(
                    colors: [Color.white.opacity(0.07), Color.white.opacity(0.02), .clear],
                    center: .center,
                    startRadius: 20,
                    endRadius: 560
                )
                LinearGradient(
                    colors: [Color.black.opacity(0.35), .clear, Color.black.opacity(0.25)],
                    startPoint: .top,
                    endPoint: .bottom
                )
            }
        }
        .ignoresSafeArea()
    }

    // MARK: Image stage

    private var imageStage: some View {
        GeometryReader { proxy in
            Image(nsImage: image)
                .resizable()
                .aspectRatio(contentMode: .fit)
                .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
                .shadow(color: .black.opacity(ambient.flatDepth ? 0 : 0.5), radius: 30, x: 0, y: 14)
                .shadow(color: .black.opacity(ambient.flatDepth ? 0 : 0.35), radius: 4, x: 0, y: 2)
                .padding(.top, 72)
                .padding(.bottom, hasCaption ? 88 : 28)
                .padding(.horizontal, 28)
                .scaleEffect(scale)
                .offset(offset)
                .frame(width: proxy.size.width, height: proxy.size.height)
                .contentShape(Rectangle())
                .gesture(
                    MagnifyGesture()
                        .onChanged { value in
                            let proposed = lastScale * value.magnification
                            scale = min(max(proposed, minScale), maxScale)
                        }
                        .onEnded { _ in
                            lastScale = scale
                            if scale <= 1.0 {
                                withAnimation(motion) {
                                    offset = .zero
                                    lastOffset = .zero
                                }
                            }
                        }
                )
                .simultaneousGesture(
                    DragGesture()
                        .onChanged { value in
                            guard scale > 1.0 else { return }
                            offset = CGSize(
                                width: lastOffset.width + value.translation.width,
                                height: lastOffset.height + value.translation.height
                            )
                        }
                        .onEnded { _ in
                            lastOffset = offset
                        }
                )
                .onTapGesture(count: 2) {
                    withAnimation(motion) {
                        if scale > 1.05 {
                            resetTransform()
                        } else {
                            scale = 2.0
                            lastScale = 2.0
                        }
                    }
                }
        }
        .clipped()
        .accessibilityElement()
        .accessibilityLabel(caption?.isEmpty == false ? "插图：\(caption ?? "")" : "插图")
        .accessibilityHint("双击放大或还原")
    }

    // MARK: Toolbar

    private var toolbar: some View {
        GlassEffectContainer(spacing: 12) {
            HStack(spacing: 12) {
                Text("\(Int(image.size.width)) × \(Int(image.size.height)) 像素")
                    .font(Theme.Typography.numeric(12, weight: .medium))
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 14)
                    .frame(height: 36)
                    .readerGlass(in: Capsule(style: .continuous), eInk: ambient.eInk, elevated: false)

                Spacer(minLength: 8)

                HStack(spacing: 2) {
                    Button { zoom(by: -0.25) } label: {
                        Image(systemName: "minus.magnifyingglass")
                    }
                    .buttonStyle(ReaderIconButtonStyle(eInk: ambient.eInk))
                    .disabled(scale <= minScale + 0.001)
                    .keyboardShortcut("-", modifiers: .command)
                    .accessibilityLabel("缩小")
                    .help("缩小（⌘-）")

                    Button {
                        withAnimation(motion) { resetTransform() }
                    } label: {
                        Text("\(Int((scale * 100).rounded()))%")
                            .font(Theme.Typography.numeric(12, weight: .semibold))
                            .contentTransition(.numericText())
                            .frame(minWidth: 40)
                    }
                    .buttonStyle(ReaderPillButtonStyle(eInk: ambient.eInk))
                    .keyboardShortcut("0", modifiers: .command)
                    .accessibilityLabel("适应窗口，当前缩放 \(Int((scale * 100).rounded()))%")
                    .help("适应窗口（⌘0）")

                    Button { zoom(by: 0.25) } label: {
                        Image(systemName: "plus.magnifyingglass")
                    }
                    .buttonStyle(ReaderIconButtonStyle(eInk: ambient.eInk))
                    .disabled(scale >= maxScale - 0.001)
                    .keyboardShortcut("=", modifiers: .command)
                    .accessibilityLabel("放大")
                    .help("放大（⌘+）")
                }
                .padding(.horizontal, 4)
                .frame(height: 36)
                .readerGlass(in: Capsule(style: .continuous), eInk: ambient.eInk, elevated: false)

                HStack(spacing: 2) {
                    Button { copyImage() } label: {
                        Image(systemName: "doc.on.doc")
                    }
                    .buttonStyle(ReaderIconButtonStyle(eInk: ambient.eInk))
                    .accessibilityLabel("复制图片")
                    .help("复制图片")

                    Button { saveImage() } label: {
                        Image(systemName: "square.and.arrow.down")
                    }
                    .buttonStyle(ReaderIconButtonStyle(eInk: ambient.eInk))
                    .accessibilityLabel("保存图片")
                    .help("保存图片")

                    Button { dismiss() } label: {
                        Image(systemName: "xmark")
                            .font(.system(size: 13, weight: .medium))
                    }
                    .buttonStyle(ReaderIconButtonStyle(eInk: ambient.eInk))
                    .keyboardShortcut(.cancelAction)
                    .accessibilityLabel("关闭")
                    .help("关闭（Esc）")
                }
                .padding(.horizontal, 4)
                .frame(height: 36)
                .readerGlass(in: Capsule(style: .continuous), eInk: ambient.eInk, elevated: false)
            }
        }
        // Keep the zoom-in shortcut working for ⌘+ on keyboards that report "+".
        .background {
            Button("") { zoom(by: 0.25) }
                .keyboardShortcut("+", modifiers: .command)
                .opacity(0)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        }
    }

    private func captionPill(_ text: String) -> some View {
        Text(text)
            .font(.system(size: 13, design: .serif))
            .foregroundStyle(.primary.opacity(0.9))
            .lineLimit(3)
            .multilineTextAlignment(.center)
            .padding(.horizontal, Theme.Space.l)
            .padding(.vertical, 10)
            .readerGlass(in: RoundedRectangle(cornerRadius: 20, style: .continuous), eInk: ambient.eInk, elevated: false)
            .frame(maxWidth: 640)
    }

    // MARK: Actions

    private func zoom(by delta: CGFloat) {
        withAnimation(motion) {
            scale = min(max(scale + delta, minScale), maxScale)
            lastScale = scale
            if scale <= 1.0 {
                offset = .zero
                lastOffset = .zero
            }
        }
    }

    private func resetTransform() {
        scale = 1.0
        lastScale = 1.0
        offset = .zero
        lastOffset = .zero
    }

    /// Scroll wheel / trackpad two-finger scroll: ⌘ / ⌥ zoom, otherwise pan while zoomed in.
    private func handleScroll(_ event: NSEvent) -> Bool {
        let zoomModifiers: NSEvent.ModifierFlags = [.command, .option]
        if !event.modifierFlags.intersection(zoomModifiers).isEmpty {
            let delta = event.hasPreciseScrollingDeltas ? event.scrollingDeltaY / 200 : event.scrollingDeltaY / 20
            scale = min(max(scale * (1 + delta), minScale), maxScale)
            lastScale = scale
            if scale <= 1.0 {
                offset = .zero
                lastOffset = .zero
            }
            return true
        }
        guard scale > 1.0 else { return false }
        offset = CGSize(
            width: offset.width + event.scrollingDeltaX,
            height: offset.height + event.scrollingDeltaY
        )
        lastOffset = offset
        return true
    }

    private func showToast(_ text: String, symbol: String) {
        withAnimation(motion) {
            toast = LightboxToast(text: text, symbol: symbol)
        }
    }

    private func copyImage() {
        let pb = NSPasteboard.general
        pb.clearContents()
        pb.writeObjects([image])
        showToast("已复制图片", symbol: "checkmark.circle.fill")
    }

    private func saveImage() {
        guard let tiff = image.tiffRepresentation,
              let rep = NSBitmapImageRep(data: tiff),
              let data = rep.representation(using: .png, properties: [:])
        else { return }

        let panel = NSSavePanel()
        panel.title = "保存图片"
        panel.allowedContentTypes = [.png]
        panel.nameFieldStringValue = "插图.png"
        if panel.runModal() == .OK, let url = panel.url {
            try? data.write(to: url, options: .atomic)
            showToast("已保存 \(url.lastPathComponent)", symbol: "checkmark.circle.fill")
        }
    }
}

// MARK: - Toast

private struct LightboxToast: Equatable {
    let id = UUID()
    let text: String
    let symbol: String
}

private struct ToastPill: View {
    let toast: LightboxToast
    let flat: Bool

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: toast.symbol)
                .font(.system(size: 13, weight: .medium))
                .symbolRenderingMode(.palette)
                .foregroundStyle(.white, Theme.success)
            Text(toast.text)
                .font(.system(size: 13, weight: .medium))
                .lineLimit(1)
        }
        .padding(.horizontal, 14)
        .frame(height: 34)
        .readerGlass(in: Capsule(style: .continuous), eInk: flat, elevated: true)
        .accessibilityElement(children: .combine)
    }
}

// MARK: - Scroll wheel capture

/// Installs a local scroll-wheel monitor scoped to this view's window.
private struct ScrollWheelZoomCatcher: NSViewRepresentable {
    let handler: (NSEvent) -> Bool

    func makeNSView(context: Context) -> MonitorView {
        let view = MonitorView()
        view.handler = handler
        return view
    }

    func updateNSView(_ nsView: MonitorView, context: Context) {
        nsView.handler = handler
    }

    final class MonitorView: NSView {
        var handler: ((NSEvent) -> Bool)?
        private var monitor: Any?

        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            if let monitor {
                NSEvent.removeMonitor(monitor)
                self.monitor = nil
            }
            guard window != nil else { return }
            monitor = NSEvent.addLocalMonitorForEvents(matching: .scrollWheel) { [weak self] event in
                guard let self, event.window === self.window else { return event }
                return (self.handler?(event) ?? false) ? nil : event
            }
        }

        override func hitTest(_ point: NSPoint) -> NSView? { nil }

        deinit {
            if let monitor { NSEvent.removeMonitor(monitor) }
        }
    }
}
