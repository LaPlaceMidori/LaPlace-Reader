import AppKit
import IOKit.ps
import LaPlaceCore
import LaPlaceEngine
import LaPlaceServices
import LaPlaceUI
import SwiftUI

// MARK: - macOS Window Accessor (focus / close lifecycle, immersive titlebar, traffic-light metrics)

/// Geometry of the native window controls so the floating glass top bar can align with them.
struct ReaderWindowMetrics: Equatable {
    var isFullScreen: Bool = false
    /// Trailing edge of the traffic lights (+ breathing room) measured from the window's leading edge.
    var leadingInset: CGFloat = 84
    /// Vertical centre of the traffic lights measured from the window top.
    var centerY: CGFloat = 26
}

private struct ReaderWindowAccessor: NSViewRepresentable {
    let windowTitle: String
    let windowButtonsVisible: Bool
    let animateButtons: Bool
    let isDarkScheme: Bool
    let isInline: Bool
    let restoreAppearance: NSAppearance?
    let isClosing: Bool
    let onWindowActiveChanged: (Bool) -> Void
    let onWindowWillClose: () -> Void
    let onMetrics: (ReaderWindowMetrics) -> Void
    let onUnhandledKeyDown: ((NSEvent) -> Bool)?

    final class WindowHostView: NSView {
        var onWindowChanged: ((NSWindow) -> Void)?

        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            if let window {
                onWindowChanged?(window)
            }
        }

        override func layout() {
            super.layout()
            if let window {
                onWindowChanged?(window)
            }
        }
    }

    func makeNSView(context: Context) -> WindowHostView {
        let view = WindowHostView(frame: .zero)
        let coordinator = context.coordinator
        coordinator.isInline = isInline
        coordinator.restoreAppearance = restoreAppearance
        coordinator.pendingTitle = windowTitle
        coordinator.pendingDarkScheme = isDarkScheme
        coordinator.pendingButtonsVisible = windowButtonsVisible
        coordinator.pendingAnimateButtons = animateButtons
        view.onWindowChanged = { [weak coordinator] window in
            guard let coordinator, !coordinator.isDisposed else { return }
            coordinator.attachAndConfigure(
                window: window,
                title: coordinator.pendingTitle,
                isDarkScheme: coordinator.pendingDarkScheme,
                buttonsVisible: coordinator.pendingButtonsVisible,
                animateButtons: coordinator.pendingAnimateButtons
            )
        }
        return view
    }

    func updateNSView(_ nsView: WindowHostView, context: Context) {
        let coordinator = context.coordinator
        coordinator.onWindowActiveChanged = onWindowActiveChanged
        coordinator.onWindowWillClose = onWindowWillClose
        coordinator.onMetrics = onMetrics
        coordinator.onUnhandledKeyDown = onUnhandledKeyDown
        coordinator.isInline = isInline
        coordinator.restoreAppearance = restoreAppearance
        coordinator.pendingTitle = windowTitle
        coordinator.pendingDarkScheme = isDarkScheme
        coordinator.pendingButtonsVisible = windowButtonsVisible
        coordinator.pendingAnimateButtons = animateButtons

        if isClosing {
            coordinator.restoreAndDetach()
            return
        }

        if let window = nsView.window, !coordinator.isDisposed {
            coordinator.attachAndConfigure(
                window: window,
                title: windowTitle,
                isDarkScheme: isDarkScheme,
                buttonsVisible: windowButtonsVisible,
                animateButtons: animateButtons
            )
        }
    }

    static func dismantleNSView(_ nsView: WindowHostView, coordinator: Coordinator) {
        coordinator.restoreAndDetach()
    }

    func makeCoordinator() -> Coordinator {
        Coordinator(
            isInline: isInline,
            restoreAppearance: restoreAppearance,
            onWindowActiveChanged: onWindowActiveChanged,
            onWindowWillClose: onWindowWillClose,
            onMetrics: onMetrics,
            onUnhandledKeyDown: onUnhandledKeyDown
        )
    }

    @MainActor
    final class Coordinator: NSObject {
        var isInline: Bool
        var restoreAppearance: NSAppearance?
        var onWindowActiveChanged: (Bool) -> Void
        var onWindowWillClose: () -> Void
        var onMetrics: (ReaderWindowMetrics) -> Void
        var onUnhandledKeyDown: ((NSEvent) -> Bool)?
        var pendingTitle: String = ""
        var pendingDarkScheme: Bool = false
        var pendingButtonsVisible: Bool = true
        var pendingAnimateButtons: Bool = false
        private(set) var isDisposed: Bool = false
        private weak var attachedWindow: NSWindow?
        private var observers: [NSObjectProtocol] = []
        private var keyMonitor: Any?
        private var metricsTask: Task<Void, Never>?
        private var focusChromeTask: Task<Void, Never>?
        private var lastButtonsVisible: Bool? = nil

        init(
            isInline: Bool,
            restoreAppearance: NSAppearance?,
            onWindowActiveChanged: @escaping (Bool) -> Void,
            onWindowWillClose: @escaping () -> Void,
            onMetrics: @escaping (ReaderWindowMetrics) -> Void,
            onUnhandledKeyDown: ((NSEvent) -> Bool)?
        ) {
            self.isInline = isInline
            self.restoreAppearance = restoreAppearance
            self.onWindowActiveChanged = onWindowActiveChanged
            self.onWindowWillClose = onWindowWillClose
            self.onMetrics = onMetrics
            self.onUnhandledKeyDown = onUnhandledKeyDown
        }

        deinit {
            metricsTask?.cancel()
            focusChromeTask?.cancel()
            if let keyMonitor {
                NSEvent.removeMonitor(keyMonitor)
            }
            for obs in observers {
                NotificationCenter.default.removeObserver(obs)
            }
        }

        func restoreAndDetach() {
            guard !isDisposed else { return }
            isDisposed = true
            metricsTask?.cancel()
            metricsTask = nil
            focusChromeTask?.cancel()
            focusChromeTask = nil
            if let keyMonitor {
                NSEvent.removeMonitor(keyMonitor)
                self.keyMonitor = nil
            }

            for obs in observers {
                NotificationCenter.default.removeObserver(obs)
            }
            observers.removeAll()

            if let window = attachedWindow {
                for type in [NSWindow.ButtonType.closeButton, .miniaturizeButton, .zoomButton] {
                    if let button = window.standardWindowButton(type) {
                        button.isHidden = false
                        button.alphaValue = 1
                    }
                }
                lastButtonsVisible = true

                if isInline {
                    if let toolbar = window.toolbar, !toolbar.isVisible {
                        toolbar.isVisible = true
                    }
                    window.titlebarAppearsTransparent = false
                    window.titlebarSeparatorStyle = .automatic
                    window.title = "LaPlace Reader"
                    window.appearance = restoreAppearance
                }
            }
            attachedWindow = nil
        }

        func attachAndConfigure(
            window: NSWindow,
            title: String,
            isDarkScheme: Bool,
            buttonsVisible: Bool,
            animateButtons: Bool
        ) {
            guard !isDisposed else { return }
            pendingTitle = title
            pendingDarkScheme = isDarkScheme
            pendingButtonsVisible = buttonsVisible
            pendingAnimateButtons = animateButtons
            let isNewWindow = (attachedWindow !== window)
            if isNewWindow {
                for obs in observers { NotificationCenter.default.removeObserver(obs) }
                observers.removeAll()
                if let keyMonitor {
                    NSEvent.removeMonitor(keyMonitor)
                    self.keyMonitor = nil
                }
                attachedWindow = window

                keyMonitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { [weak self] event in
                    guard let self, !self.isDisposed, let win = self.attachedWindow,
                          event.window === win, win.attachedSheet == nil
                    else { return event }
                    if event.modifierFlags.contains(.command)
                        || event.modifierFlags.contains(.control)
                        || event.modifierFlags.contains(.option)
                    {
                        return event
                    }
                    if let responder = win.firstResponder {
                        if responder is ReaderNSTextView { return event }
                        if let tv = responder as? NSTextView, tv.isEditable { return event }
                        if responder is NSTextField { return event }
                    }
                    if self.onUnhandledKeyDown?(event) == true {
                        return nil
                    }
                    return event
                }

                let nc = NotificationCenter.default
                observers.append(
                    nc.addObserver(forName: NSWindow.didBecomeKeyNotification, object: window, queue: .main) { [weak self, weak window] _ in
                        MainActor.assumeIsolated {
                            guard let self, let window, !self.isDisposed, self.attachedWindow === window else { return }
                            self.onWindowActiveChanged(true)
                            self.reEnforceChromeAfterFocusChange(on: window)
                        }
                    }
                )
                observers.append(
                    nc.addObserver(forName: NSWindow.didResignKeyNotification, object: window, queue: .main) { [weak self, weak window] _ in
                        MainActor.assumeIsolated {
                            guard let self, let window, !self.isDisposed, self.attachedWindow === window else { return }
                            self.onWindowActiveChanged(false)
                            self.reEnforceChromeAfterFocusChange(on: window)
                        }
                    }
                )
                for name in [
                    NSWindow.didBecomeMainNotification,
                    NSWindow.didResignMainNotification,
                ] {
                    observers.append(
                        nc.addObserver(forName: name, object: window, queue: .main) { [weak self, weak window] _ in
                            MainActor.assumeIsolated {
                                guard let self, let window, !self.isDisposed, self.attachedWindow === window else { return }
                                self.reEnforceChromeAfterFocusChange(on: window)
                            }
                        }
                    )
                }
                observers.append(
                    nc.addObserver(forName: NSWindow.willCloseNotification, object: window, queue: .main) { [weak self] _ in
                        Task { @MainActor in
                            guard let self, !self.isDisposed else { return }
                            self.onWindowWillClose()
                        }
                    }
                )
                for name in [
                    NSWindow.didResizeNotification,
                    NSWindow.didEnterFullScreenNotification,
                    NSWindow.didExitFullScreenNotification,
                ] {
                    observers.append(
                        nc.addObserver(forName: name, object: window, queue: .main) { [weak self, weak window] _ in
                            MainActor.assumeIsolated {
                                guard let self, let window, !self.isDisposed, self.attachedWindow === window else { return }
                                self.reEnforceChromeAfterFocusChange(on: window)
                            }
                        }
                    )
                }
                observers.append(
                    nc.addObserver(forName: NSApplication.didResignActiveNotification, object: nil, queue: .main) { [weak self] _ in
                        MainActor.assumeIsolated {
                            guard let self, !self.isDisposed else { return }
                            self.onWindowActiveChanged(false)
                            if let win = self.attachedWindow {
                                self.reEnforceChromeAfterFocusChange(on: win)
                            }
                        }
                    }
                )
                observers.append(
                    nc.addObserver(forName: NSApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
                        MainActor.assumeIsolated {
                            guard let self, !self.isDisposed else { return }
                            if let win = self.attachedWindow {
                                if win.isKeyWindow {
                                    self.onWindowActiveChanged(true)
                                }
                                self.reEnforceChromeAfterFocusChange(on: win)
                            }
                        }
                    }
                )

                onWindowActiveChanged(window.isKeyWindow && NSApp.isActive)
            }

            let targetAppearance = NSAppearance(named: isDarkScheme ? .darkAqua : .aqua)
            let appearanceChanged = window.appearance?.name != targetAppearance?.name
            let chromeDrifted = !window.titlebarAppearsTransparent
                || window.titlebarSeparatorStyle != .none
                || window.titleVisibility != .hidden
                || (window.toolbar?.isVisible == true)

            applyPendingChrome(on: window, animatedButtons: !isNewWindow && animateButtons)

            if isNewWindow || appearanceChanged || chromeDrifted {
                metricsTask?.cancel()
                metricsTask = Task { @MainActor [weak self, weak window] in
                    guard let self, let window, !self.isDisposed else { return }
                    self.applyPendingChrome(on: window, animatedButtons: false)
                    for delayMs in [80, 220, 400] {
                        try? await Task.sleep(for: .milliseconds(delayMs))
                        guard !Task.isCancelled, !self.isDisposed else { return }
                        self.applyPendingChrome(on: window, animatedButtons: false)
                    }
                }
            }
        }

        private func reEnforceChromeAfterFocusChange(on window: NSWindow) {
            guard !isDisposed, attachedWindow === window else { return }
            applyPendingChrome(on: window, animatedButtons: false)
            focusChromeTask?.cancel()
            focusChromeTask = Task { @MainActor [weak self, weak window] in
                for delayMs in [40, 140, 320] {
                    try? await Task.sleep(for: .milliseconds(delayMs))
                    guard !Task.isCancelled, let self, let window,
                          !self.isDisposed, self.attachedWindow === window
                    else { return }
                    self.applyPendingChrome(on: window, animatedButtons: false)
                }
            }
        }

        private func applyPendingChrome(on window: NSWindow, animatedButtons: Bool) {
            guard !isDisposed, attachedWindow === window else { return }
            enforceChrome(on: window)

            if !pendingTitle.isEmpty && window.title != pendingTitle {
                window.title = pendingTitle
            }

            let targetAppearance = NSAppearance(named: pendingDarkScheme ? .darkAqua : .aqua)
            if window.appearance?.name != targetAppearance?.name {
                window.appearance = targetAppearance
            }

            setWindowButtonsVisible(pendingButtonsVisible, animated: animatedButtons)
            publishMetrics()
        }

        private func enforceChrome(on window: NSWindow) {
            guard !isDisposed else { return }
            if !window.styleMask.contains(.fullSizeContentView) {
                window.styleMask.insert(.fullSizeContentView)
            }
            if let toolbar = window.toolbar, toolbar.isVisible {
                toolbar.isVisible = false
            }
            if window.titleVisibility != .hidden {
                window.titleVisibility = .hidden
            }
            if !window.titlebarAppearsTransparent {
                window.titlebarAppearsTransparent = true
            }
            if window.titlebarSeparatorStyle != .none {
                window.titlebarSeparatorStyle = .none
            }
            for type in [NSWindow.ButtonType.closeButton, .miniaturizeButton, .zoomButton] {
                if let button = window.standardWindowButton(type), button.isHidden {
                    button.isHidden = false
                }
            }
        }

        func setWindowButtonsVisible(_ visible: Bool, animated: Bool) {
            guard !isDisposed, let window = attachedWindow else { return }
            let targetAlpha: CGFloat = visible ? 1 : 0
            let stateChanged = (visible != lastButtonsVisible)
            let drifted = [NSWindow.ButtonType.closeButton, .miniaturizeButton, .zoomButton].contains { type in
                guard let button = window.standardWindowButton(type) else { return false }
                return button.isHidden || abs(button.alphaValue - targetAlpha) > 0.05
            }
            guard stateChanged || drifted else { return }
            let shouldAnimate = animated && lastButtonsVisible != nil && stateChanged
            lastButtonsVisible = visible
            for type in [NSWindow.ButtonType.closeButton, .miniaturizeButton, .zoomButton] {
                guard let button = window.standardWindowButton(type) else { continue }
                button.isHidden = false
                if shouldAnimate {
                    NSAnimationContext.runAnimationGroup { ctx in
                        ctx.duration = 0.25
                        button.animator().alphaValue = targetAlpha
                    }
                } else {
                    button.alphaValue = targetAlpha
                }
            }
        }

        private func publishMetrics() {
            guard !isDisposed, let window = attachedWindow else { return }
            var metrics = ReaderWindowMetrics()
            metrics.isFullScreen = window.styleMask.contains(.fullScreen)
            if metrics.isFullScreen {
                metrics.leadingInset = 16
                metrics.centerY = 26
            } else if let close = window.standardWindowButton(.closeButton),
                      let zoom = window.standardWindowButton(.zoomButton)
            {
                let closeRect = close.convert(close.bounds, to: nil)
                let zoomRect = zoom.convert(zoom.bounds, to: nil)
                let measuredCenterY = window.frame.height - closeRect.midY
                metrics.centerY = min(max(measuredCenterY, 14), 34)
                metrics.leadingInset = max(78, zoomRect.maxX + 14)
            }
            onMetrics(metrics)
        }
    }
}

// MARK: - Live Battery Info Helper for Header / Footer Slots

private enum MacBatteryReader {
    static func currentBatteryLabel() -> String {
        guard let info = IOPSCopyPowerSourcesInfo()?.takeRetainedValue(),
              let sources = IOPSCopyPowerSourcesList(info)?.takeRetainedValue() as? [CFTypeRef],
              let first = sources.first,
              let desc = IOPSGetPowerSourceDescription(info, first)?.takeUnretainedValue() as? [String: Any],
              let current = desc[kIOPSCurrentCapacityKey] as? Int,
              let maxCap = desc[kIOPSMaxCapacityKey] as? Int,
              maxCap > 0
        else {
            return "电源"
        }
        let pct = Int(round(Double(current) * 100.0 / Double(maxCap)))
        let isCharging = (desc[kIOPSIsChargingKey] as? Bool) ?? false
        return isCharging ? "⚡\(pct)%" : "\(pct)%"
    }
}

// MARK: - Bar glyph (quiet icon label used inside floating glass clusters)

private struct ReaderBarGlyph: View {
    let systemImage: String
    var isActive: Bool = false
    var accent: Bool = true

    @DSAmbient private var ambient
    @Environment(\.isEnabled) private var isEnabled
    @State private var isHovering = false

    var body: some View {
        Image(systemName: systemImage)
            .environment(\.locale, Locale(identifier: "en_US"))
            .font(.system(size: 14, weight: .medium))
            .symbolRenderingMode(.hierarchical)
            .foregroundStyle(isActive ? ambient.accent : Color.primary.opacity(isEnabled ? 0.85 : 0.3))
            .frame(width: 32, height: 32)
            .background(Circle().fill(plate))
            .overlay {
                if ambient.eInk && isActive {
                    Circle().strokeBorder(Color.primary, lineWidth: 1.2)
                }
            }
            .contentShape(Circle())
            .onHover { isHovering = $0 }
            .animation(ambient.animation(.smooth(duration: 0.15)), value: isHovering)
            .animation(ambient.animation(.smooth(duration: 0.2)), value: isActive)
    }

    private var plate: Color {
        if ambient.eInk { return .clear }
        if isActive { return ambient.accentSelectionFill }
        if isHovering && isEnabled { return Color.primary.opacity(0.09) }
        return .clear
    }
}

/// Clean single-layer hover/press plate for the leading inline "返回书架" glass capsule.
private struct ReaderBackCapsuleButtonStyle: ButtonStyle {
    let eInk: Bool

    func makeBody(configuration: Configuration) -> some View {
        ReaderBackCapsuleButtonBody(configuration: configuration, eInk: eInk)
    }
}

private struct ReaderBackCapsuleButtonBody: View {
    let configuration: ButtonStyleConfiguration
    let eInk: Bool

    @DSAmbient private var ambient
    @State private var isHovering = false

    private var flat: Bool { eInk || ambient.eInk }

    var body: some View {
        configuration.label
            .foregroundStyle(Color.primary.opacity(0.88))
            .padding(.horizontal, 12)
            .frame(height: 32)
            .background(Capsule(style: .continuous).fill(plate))
            .contentShape(Capsule(style: .continuous))
            .scaleEffect(configuration.isPressed && !flat ? 0.96 : 1)
            .animation(flat || ambient.still ? nil : .snappy(duration: 0.15), value: configuration.isPressed)
            .animation(flat || ambient.still ? nil : .smooth(duration: 0.15), value: isHovering)
            .onHover { isHovering = $0 }
    }

    private var plate: Color {
        if flat { return .clear }
        if configuration.isPressed { return Color.primary.opacity(0.12) }
        if isHovering { return Color.primary.opacity(0.08) }
        return .clear
    }
}

// MARK: - Top-Level Public ReaderWindowView

public struct ReaderWindowView: View {
    public let appState: AppState
    public let bookId: Int64
    public let initialLocation: BookLocation?
    public let onClose: (() -> Void)?

    @State private var session: ReaderSessionViewModel
    @State private var showSidebar: Bool = false
    @State private var sidebarTab: ReaderSidebarTab = .toc
    @State private var showStylePopover: Bool = false
    @State private var showAIPopover: Bool = false
    @AppStorage("reader.chromePinned") private var isToolbarPinned: Bool = false
    @State private var dragStartPanelWidth: Double?
    @State private var dragStartPanelHeight: Double?

    // Immersive chrome state (starts 100% immersive — zero hover popups)
    @State private var windowMetrics = ReaderWindowMetrics()
    @State private var chromeActive: Bool = false
    @State private var isScrubbing: Bool = false
    @State private var isClosingInline: Bool = false
    @State private var stageSize: CGSize = .zero
    @State private var bookmarkBounce: Int = 0

    @DSAmbient private var ambient

    public init(
        appState: AppState,
        bookId: Int64,
        initialLocation: BookLocation? = nil,
        onClose: (() -> Void)? = nil
    ) {
        self.appState = appState
        self.bookId = bookId
        self.initialLocation = initialLocation
        self.onClose = onClose
        self._session = State(initialValue: ReaderSessionViewModel(
            appState: appState,
            bookId: bookId,
            initialLocation: initialLocation
        ))
    }

    private var eInkMode: Bool {
        appState.appearance.eInkMode
    }

    private var oledMode: Bool {
        !eInkMode && appState.appearance.oledTrueDark
    }

    private var activeTheme: ReadTheme {
        session.activeTheme
    }

    private var isComicCanvas: Bool {
        !eInkMode && session.book?.format == .cbz
    }

    private var isDarkCanvas: Bool {
        if eInkMode { return false }
        if isComicCanvas { return true }
        return activeTheme.isDark
    }

    private var isSplitAIMode: Bool {
        appState.aiPrefs.chatDisplayMode != .popover
    }

    private var restoreNSAppearance: NSAppearance? {
        switch appState.appearance.themeMode {
        case .dark: return NSAppearance(named: .darkAqua)
        case .light: return NSAppearance(named: .aqua)
        case .system: return nil
        }
    }

    private var paperColor: Color {
        if eInkMode { return .white }
        if isComicCanvas {
            return oledMode ? .black : Color(laPlaceRGB: 0x0F1013)
        }
        if oledMode && activeTheme.isDark { return .black }
        return Color(laPlaceHex: activeTheme.backgroundColorHex)
    }

    private var inkColor: Color {
        if eInkMode { return .black }
        if isComicCanvas { return Color.primary }
        return Color(laPlaceHex: activeTheme.textColorHex)
    }

    private var sidebarBackdrop: AnyShapeStyle {
        if eInkMode {
            return AnyShapeStyle(Color(nsColor: .windowBackgroundColor))
        }
        if oledMode && isDarkCanvas {
            return AnyShapeStyle(Color.black)
        }
        if ambient.reduceTransparency {
            return AnyShapeStyle(ambient.surface(.raised))
        }
        return AnyShapeStyle(.regularMaterial)
    }

    /// The reader window ALWAYS matches rendered canvas polarity (dark paper / comic ⇒ dark chrome).
    private var windowColorScheme: ColorScheme {
        isDarkCanvas ? .dark : .light
    }

    /// Vertical top padding aligning the 36pt floating glass capsules with traffic lights.
    private var barTopPadding: CGFloat {
        max(8, windowMetrics.centerY - 18)
    }

    private var hasHeaderSlots: Bool {
        let info = appState.reading.readingInfo
        return hasVisibleSlots(info.headerLeft, info.headerCenter, info.headerRight)
    }

    private var hasFooterSlots: Bool {
        let info = appState.reading.readingInfo
        return hasVisibleSlots(info.footerLeft, info.footerCenter, info.footerRight)
    }

    /// Compact top strip: 34pt when header info slots are active (sized cleanly around traffic lights),
    /// or 28pt quiet window-drag strip when all 3 header slots are `.none`.
    private var topStripHeight: CGFloat {
        if hasHeaderSlots {
            if windowMetrics.isFullScreen { return 34 }
            return max(34, min(40, ceil(windowMetrics.centerY + 12)))
        }
        return 28
    }

    /// Clearance for the optional left sidebar so its segmented tabs never touch macOS traffic lights.
    private var sidebarTopInset: CGFloat {
        windowMetrics.isFullScreen ? 12 : max(40, ceil(windowMetrics.centerY + 16))
    }

    /// Compact Anx-Reader-style bottom info strip: 24pt when footer slots are active, 8pt when all slots are `.none`.
    private var footerStripHeight: CGFloat {
        hasFooterSlots ? 24 : 8
    }

    private var chromeVisible: Bool {
        isToolbarPinned
            || chromeActive
            || isScrubbing
            || showStylePopover
            || showAIPopover
            || session.isLoading
            || session.loadError != nil
            || session.book == nil
    }

    private var showsScrubber: Bool {
        guard let book = session.book, session.parsedBook != nil, !session.isLoading else { return false }
        return book.format != .cbz
    }

    private var isReflowable: Bool {
        session.book?.format.isFixedLayout != true
    }

    public var body: some View {
        ZStack {
            paperColor

            mainSplitShell

            // Toast notifications overlay (only in standalone window mode; inline mode uses MainWindowView's root toast)
            if onClose == nil {
                ToastOverlayView(
                    toast: appState.toast.currentToast,
                    eInkMode: eInkMode,
                    onDismiss: { appState.toast.dismiss() }
                )
                .padding(.top, max(44, topStripHeight))
            }

            // Hidden window accessor (key/resign/close → pauses timer & persists cleanly; calm traffic lights)
            ReaderWindowAccessor(
                windowTitle: session.book?.title ?? "LaPlace Reader",
                windowButtonsVisible: true,
                animateButtons: false,
                isDarkScheme: isDarkCanvas,
                isInline: onClose != nil,
                restoreAppearance: restoreNSAppearance,
                isClosing: isClosingInline,
                onWindowActiveChanged: { active in
                    session.setWindowActive(active)
                },
                onWindowWillClose: {
                    session.handleWindowClosing()
                },
                onMetrics: { metrics in
                    if metrics != windowMetrics { windowMetrics = metrics }
                },
                onUnhandledKeyDown: { event in
                    handleWindowNavKey(event)
                }
            )
            .frame(width: 0, height: 0)
            .allowsHitTesting(false)
        }
        .ignoresSafeArea()
        .frame(minWidth: 760, minHeight: 540)
        .preferredColorScheme(windowColorScheme)
        .dsAppearance(eInk: eInkMode, oled: oledMode, accent: appState.accentColor)
        .tint(eInkMode ? .primary : appState.accentColor)
        .task {
            await session.loadBook()
        }
        .onDisappear {
            session.handleWindowClosing()
        }
        .onChange(of: appState.reading.bookStyle) { _, _ in
            session.rebuildCurrentChapterRender()
        }
        .onChange(of: appState.reading.activeThemeId) { _, _ in
            session.rebuildCurrentChapterRender()
        }
        .onChange(of: appState.appearance.themeMode) { _, _ in
            session.rebuildCurrentChapterRender()
        }
        .onChange(of: appState.appearance.eInkMode) { _, _ in
            session.rebuildCurrentChapterRender()
        }
        .onChange(of: appState.appearance.oledTrueDark) { _, _ in
            session.rebuildCurrentChapterRender()
        }
        .onChange(of: appState.appearance.accentColorHex) { _, _ in
            session.rebuildCurrentChapterRender()
        }
        .onChange(of: appState.aiPanelToggleTrigger) { _, _ in
            toggleAIAssistant()
        }
        .onChange(of: session.showAIPanel) { _, shouldOpen in
            if shouldOpen && !isSplitAIMode {
                showAIPopover = true
            }
        }
        .sheet(item: Binding(
            get: { session.activeLightboxImage.map { LightboxPayload(image: $0.image, caption: $0.caption) } },
            set: { if $0 == nil { session.activeLightboxImage = nil } }
        )) { payload in
            ImageLightboxView(image: payload.image, caption: payload.caption)
                .dsAppearance(eInk: eInkMode, oled: oledMode, accent: appState.accentColor)
        }
        .sheet(item: Binding(
            get: {
                session.activeSharePayload.map {
                    ShareSheetPayload(
                        excerpt: $0.excerpt,
                        bookTitle: session.book?.title ?? "",
                        author: session.book?.author ?? "",
                        chapter: $0.chapter,
                        readerNote: $0.readerNote
                    )
                }
            },
            set: { if $0 == nil { session.activeSharePayload = nil } }
        )) { payload in
            ExcerptShareSheet(
                excerpt: payload.excerpt,
                bookTitle: payload.bookTitle,
                author: payload.author,
                chapter: payload.chapter,
                readerNote: payload.readerNote
            )
            .dsAppearance(eInk: eInkMode, oled: oledMode, accent: appState.accentColor)
        }
        .background {
            hiddenKeyboardShortcutButtons
        }
    }

    // MARK: - Immersive Canvas Interaction & Page Navigation

    private func handleCanvasClick(xRatio: CGFloat) {
        // 1. Clear active text selection or footnote popover first without flipping pages or popping chrome
        if session.activeSelection != nil || session.activeFootnote != nil {
            session.clearSelection()
            session.activeFootnote = nil
            return
        }

        // 2. If floating controls are open (and not pinned), dismiss cleanly back to book-only immersion
        if chromeActive && !isToolbarPinned {
            withAnimation(ambient.animation(.smooth(duration: 0.25))) {
                chromeActive = false
            }
            return
        }

        // 3. Immersive click zones: paginated left/right edge turns page; center toggles controls
        let isPaginatedBook: Bool = {
            if let fmt = session.book?.format, fmt == .pdf || fmt == .cbz {
                return true
            }
            let style = appState.reading.bookStyle
            return style.pageTurnStyle != .scroll && style.writingMode != .verticalRL
        }()

        if isPaginatedBook {
            if xRatio < 0.22 {
                session.previousPage()
            } else if xRatio > 0.78 {
                session.nextPage()
            } else if !isToolbarPinned {
                withAnimation(ambient.animation(.smooth(duration: 0.25))) {
                    chromeActive = true
                }
            }
        } else if !isToolbarPinned {
            withAnimation(ambient.animation(.smooth(duration: 0.25))) {
                chromeActive = true
            }
        }
    }

    private func handlePageNavigate(_ delta: Int) {
        guard appState.reading.keyboardTurnPage else { return }
        if chromeActive && !isToolbarPinned {
            withAnimation(ambient.animation(.smooth(duration: 0.25))) {
                chromeActive = false
            }
        }
        if delta > 0 {
            session.nextPage()
        } else if delta < 0 {
            session.previousPage()
        }
    }

    private func handleWindowNavKey(_ event: NSEvent) -> Bool {
        guard appState.reading.keyboardTurnPage,
              !isComicCanvas,
              !showStylePopover,
              !showAIPopover,
              session.activeLightboxImage == nil,
              session.activeSharePayload == nil,
              session.book != nil,
              !session.isLoading
        else { return false }

        // Arrow keys clear active selection first before turning pages
        if session.activeSelection != nil && [123, 124, 125, 126].contains(event.keyCode) {
            session.clearSelection()
            return true
        }

        let style = appState.reading.bookStyle
        let isVertical = style.writingMode == .verticalRL
        let isPaginated = (session.book?.format == .pdf) || (style.pageTurnStyle != .scroll && !isVertical)

        switch event.keyCode {
        case 123: // Left arrow
            handlePageNavigate(isVertical ? 1 : -1)
            return true
        case 124: // Right arrow
            handlePageNavigate(isVertical ? -1 : 1)
            return true
        case 126 where isPaginated: // Up arrow
            handlePageNavigate(-1)
            return true
        case 125 where isPaginated: // Down arrow
            handlePageNavigate(1)
            return true
        case 49: // Space / Shift+Space
            handlePageNavigate(event.modifierFlags.contains(.shift) ? -1 : 1)
            return true
        case 116: // Page Up
            handlePageNavigate(-1)
            return true
        case 121: // Page Down
            handlePageNavigate(1)
            return true
        default:
            return false
        }
    }

    // MARK: - Main Content + Optional Sidebar + Resizable AI Split Panel

    private var mainSplitShell: some View {
        HStack(spacing: 0) {
            if showSidebar {
                ZStack {
                    Rectangle()
                        .fill(sidebarBackdrop)
                    ReaderSidebarView(
                        selectedTab: $sidebarTab,
                        tocItems: session.effectiveTOC,
                        currentChapterIndex: session.currentChapterIndex,
                        bookmarks: session.bookmarks,
                        searchQuery: Binding(
                            get: { session.searchQuery },
                            set: { session.performInBookSearch($0) }
                        ),
                        searchResults: session.searchResults,
                        isSearching: session.isSearching,
                        onSelectTOCItem: { item in
                            session.selectTOCItem(item)
                        },
                        onSelectBookmark: { bookmark in
                            session.jumpToBookmark(bookmark)
                        },
                        onDeleteBookmark: { bookmark in
                            session.deleteNote(bookmark)
                        },
                        onSearchSubmit: { query in
                            session.performInBookSearch(query)
                        },
                        onSelectSearchHit: { hit in
                            session.jumpToSearchHit(hit)
                        }
                    )
                    .padding(.top, sidebarTopInset)
                    .frame(maxHeight: .infinity)
                    .overlay(alignment: .top) {
                        Color.clear
                            .frame(height: sidebarTopInset)
                            .contentShape(Rectangle())
                            .gesture(WindowDragGesture())
                    }
                }
                .frame(minWidth: 240, idealWidth: 275, maxWidth: 340)
                .overlay(alignment: .trailing) {
                    Rectangle()
                        .fill(Color.primary.opacity(ambient.eInk ? 0.8 : 0.10))
                        .frame(width: ambient.hairlineWidth)
                }
                .transition(ambient.still ? .identity : .move(edge: .leading).combined(with: .opacity))
            }

            // Reader + Resizable AI Split (Right OR Bottom Dock)
            if session.showAIPanel && isSplitAIMode {
                if appState.aiPrefs.panelPosition == .right {
                    HStack(spacing: 0) {
                        readerStage
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                        horizontalResizeDivider
                        AIAssistantView(
                            appState: appState,
                            readingContext: session.readingSessionContext,
                            showQuickPrompts: true
                        )
                        .padding(.top, 28)
                        .frame(width: CGFloat(min(max(appState.aiPrefs.panelWidth, 280), 640)))
                        .background(Rectangle().fill(sidebarBackdrop))
                    }
                } else {
                    VStack(spacing: 0) {
                        readerStage
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                        verticalResizeDivider
                        AIAssistantView(
                            appState: appState,
                            readingContext: session.readingSessionContext,
                            showQuickPrompts: true
                        )
                        .frame(height: CGFloat(min(max(appState.aiPrefs.panelHeight, 220), 520)))
                        .background(Rectangle().fill(sidebarBackdrop))
                    }
                }
            } else {
                readerStage
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .animation(ambient.animation(.smooth(duration: 0.3)), value: showSidebar)
        .animation(ambient.animation(.smooth(duration: 0.3)), value: session.showAIPanel)
    }

    // MARK: - Resizable AI Split Dividers (Persisted to AIPreferences)

    private var horizontalResizeDivider: some View {
        Rectangle()
            .fill(Color.primary.opacity(ambient.eInk ? 0.8 : 0.10))
            .frame(width: ambient.hairlineWidth)
            .overlay {
                Color.clear
                    .frame(width: 9)
                    .contentShape(Rectangle())
                    .onHover { hovering in
                        if hovering { NSCursor.resizeLeftRight.push() } else { NSCursor.pop() }
                    }
                    .gesture(
                        DragGesture(coordinateSpace: .global)
                            .onChanged { value in
                                if dragStartPanelWidth == nil {
                                    dragStartPanelWidth = appState.aiPrefs.panelWidth
                                }
                                let base = dragStartPanelWidth ?? 380
                                appState.aiPrefs.panelWidth = min(max(base - value.translation.width, 280), 640)
                            }
                            .onEnded { _ in
                                dragStartPanelWidth = nil
                            }
                    )
            }
    }

    private var verticalResizeDivider: some View {
        Rectangle()
            .fill(Color.primary.opacity(ambient.eInk ? 0.8 : 0.10))
            .frame(height: ambient.hairlineWidth)
            .overlay {
                Color.clear
                    .frame(height: 9)
                    .contentShape(Rectangle())
                    .onHover { hovering in
                        if hovering { NSCursor.resizeUpDown.push() } else { NSCursor.pop() }
                    }
                    .gesture(
                        DragGesture(coordinateSpace: .global)
                            .onChanged { value in
                                if dragStartPanelHeight == nil {
                                    dragStartPanelHeight = appState.aiPrefs.panelHeight
                                }
                                let base = dragStartPanelHeight ?? 320
                                appState.aiPrefs.panelHeight = min(max(base - value.translation.height, 220), 520)
                            }
                            .onEnded { _ in
                                dragStartPanelHeight = nil
                            }
                    )
            }
    }

    // MARK: - Core Reader Stage (Strips + Surface + Floating Chrome)

    private var readerStage: some View {
        ZStack {
            if isComicCanvas {
                paperColor
            } else {
                ReaderBackgroundLayer(
                    theme: activeTheme,
                    style: appState.reading.bookStyle,
                    eInkMode: eInkMode,
                    basePaperColor: paperColor
                )
            }

            VStack(spacing: 0) {
                headerStrip

                Group {
                    if session.isLoading {
                        ReaderLoadingStateView(title: session.book?.title, textColor: inkColor)
                    } else if let error = session.loadError {
                        ReaderErrorStateView(
                            message: error,
                            textColor: inkColor,
                            closeLabel: onClose != nil ? "返回书架" : "关闭窗口",
                            onRetry: { Task { await session.loadBook() } },
                            onClose: {
                                if onClose != nil {
                                    performInlineClose()
                                } else {
                                    NSApp.keyWindow?.performClose(nil)
                                }
                            }
                        )
                    } else if let book = session.book, let parsed = session.parsedBook {
                        nativeContentSurface(book: book, parsed: parsed)
                    } else {
                        ReaderPlaceholderStateView(
                            systemImage: "book.closed",
                            title: "未找到书籍",
                            message: nil,
                            textColor: inkColor
                        )
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)

                footerStrip
            }
            .overlay(alignment: .top) {
                topChromeOverlay
            }
            .overlay(alignment: .bottom) {
                bottomChromeOverlay
            }
        }
        .clipped()
        .onGeometryChange(for: CGSize.self, of: { $0.size }) { stageSize = $0 }
    }

    // MARK: Header / footer strips (quiet 11pt tertiary text)

    private var headerStrip: some View {
        let info = appState.reading.readingInfo
        let verticalOffset: CGFloat = windowMetrics.isFullScreen
            ? 0
            : min(6, max(-2, windowMetrics.centerY - topStripHeight / 2))
        return ZStack {
            Color.clear
                .contentShape(Rectangle())
                .gesture(WindowDragGesture())

            if session.book != nil, hasHeaderSlots {
                readingInfoBar(
                    left: info.headerLeft,
                    center: info.headerCenter,
                    right: info.headerRight,
                    leadingSafetyInset: (showSidebar || windowMetrics.isFullScreen) ? 0 : windowMetrics.leadingInset
                )
                .offset(y: verticalOffset)
                .opacity(chromeVisible ? 0 : 1)
                .animation(ambient.animation(.smooth(duration: 0.25)), value: chromeVisible)
                .allowsHitTesting(false)
            }
        }
        .frame(height: topStripHeight)
    }

    private var footerStrip: some View {
        let info = appState.reading.readingInfo
        let hidesFooterInfo = (chromeVisible && showsScrubber)
            || session.showTTSBar
            || session.activeSelection != nil
            || session.activeFootnote != nil
        return ZStack {
            if session.book != nil, hasFooterSlots {
                readingInfoBar(
                    left: info.footerLeft,
                    center: info.footerCenter,
                    right: info.footerRight
                )
                .opacity(hidesFooterInfo ? 0 : 1)
                .animation(ambient.animation(.smooth(duration: 0.25)), value: hidesFooterInfo)
                .allowsHitTesting(false)
            }
        }
        .frame(height: footerStripHeight)
    }

    // MARK: Top glass bar

    private enum BarLayout {
        case full, noTitle, compact
    }

    private var barLayout: BarLayout {
        let effectiveWidth = stageSize.width > 0 ? stageSize.width : 960
        let backReserve: CGFloat = onClose != nil ? 86 : 0
        let available = effectiveWidth - (showSidebar || windowMetrics.isFullScreen ? 32 : windowMetrics.leadingInset + 16) - backReserve
        if available >= 620 { return .full }
        if available >= 420 { return .noTitle }
        return .compact
    }

    private var topChromeOverlay: some View {
        VStack(spacing: 8) {
            if chromeVisible {
                GlassEffectContainer(spacing: 14) {
                    topBar(barLayout)
                }
                .padding(.leading, showSidebar || windowMetrics.isFullScreen ? 16 : windowMetrics.leadingInset)
                .padding(.trailing, 16)
                .background(alignment: .center) {
                    // Window drag handle behind the bar gaps.
                    Color.clear
                        .contentShape(Rectangle())
                        .gesture(WindowDragGesture())
                }
                .transition(ambient.still ? .identity : .opacity.combined(with: .offset(y: -10)))
            }

            if let status = session.translationStatusText {
                HStack(spacing: 6) {
                    ProgressView().controlSize(.mini)
                    Text(status)
                        .font(.system(size: 12, weight: .medium))
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .readerGlass(in: Capsule(style: .continuous), eInk: eInkMode)
                .transition(.opacity)
            }
        }
        .padding(.top, barTopPadding)
        .animation(ambient.animation(.smooth(duration: 0.25)), value: chromeVisible)
    }

    private func topBar(_ layout: BarLayout) -> some View {
        HStack(spacing: 10) {
            if onClose != nil {
                backToBookshelfButton
            }

            leftCluster(layout)

            if layout == .full {
                titleBlock
                    .frame(minWidth: 120, maxWidth: .infinity)
            } else {
                Spacer(minLength: 0)
            }

            rightCluster(layout)
        }
        .frame(height: 36)
    }

    private var backToBookshelfButton: some View {
        Button {
            performInlineClose()
        } label: {
            HStack(spacing: 5) {
                Image(systemName: "chevron.left")
                    .font(.system(size: 13, weight: .medium))
                Text("书架")
                    .font(.system(size: 13, weight: .medium))
                    .lineLimit(1)
            }
        }
        .buttonStyle(ReaderBackCapsuleButtonStyle(eInk: eInkMode))
        .padding(2)
        .readerGlass(in: Capsule(style: .continuous), eInk: eInkMode)
        .help("返回书架（⌘[）")
        .accessibilityLabel("返回书架")
    }

    private var titleBlock: some View {
        VStack(spacing: 1) {
            Text(session.book?.title ?? "")
                .font(.system(size: 13, weight: .semibold, design: .serif))
                .foregroundStyle(inkColor.opacity(0.88))
                .lineLimit(1)
            if !session.currentChapterTitle.isEmpty, session.currentChapterTitle != session.book?.title {
                Text(session.currentChapterTitle)
                    .font(.system(size: 11))
                    .foregroundStyle(inkColor.opacity(0.55))
                    .lineLimit(1)
            }
        }
        .multilineTextAlignment(.center)
        .frame(maxWidth: .infinity)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    private func leftCluster(_ layout: BarLayout) -> some View {
        HStack(spacing: 2) {
            Button {
                showSidebar.toggle()
            } label: {
                ReaderBarGlyph(systemImage: "sidebar.leading", isActive: showSidebar)
            }
            .buttonStyle(.plain)
            .help("显示或隐藏目录、书签与搜索")
            .accessibilityLabel("侧边栏")

            if layout != .compact {
                Button {
                    session.goBack()
                } label: {
                    ReaderBarGlyph(systemImage: "chevron.backward")
                }
                .buttonStyle(.plain)
                .disabled(!session.canGoBack)
                .help("返回上一阅读位置（⌃[）")
                .accessibilityLabel("后退")

                Button {
                    session.goForward()
                } label: {
                    ReaderBarGlyph(systemImage: "chevron.forward")
                }
                .buttonStyle(.plain)
                .disabled(!session.canGoForward)
                .help("前进到下一阅读位置（⌃]）")
                .accessibilityLabel("前进")
            }
        }
        .padding(2)
        .readerGlass(in: Capsule(style: .continuous), eInk: eInkMode)
    }

    private func rightCluster(_ layout: BarLayout) -> some View {
        HStack(spacing: 2) {
            Button {
                sidebarTab = .search
                showSidebar = true
            } label: {
                ReaderBarGlyph(systemImage: "magnifyingglass", isActive: showSidebar && sidebarTab == .search)
            }
            .buttonStyle(.plain)
            .help("书内搜索（⌘F）")
            .accessibilityLabel("搜索")

            if isReflowable {
                Button {
                    showStylePopover.toggle()
                } label: {
                    ReaderBarGlyph(systemImage: "textformat.size", isActive: showStylePopover)
                }
                .buttonStyle(.plain)
                .help("字体、排版与阅读主题")
                .accessibilityLabel("排版与主题")
                .popover(isPresented: $showStylePopover, arrowEdge: .bottom) {
                    ReaderStylePopover(
                        readingPrefs: appState.reading,
                        themes: appState.themes,
                        storagePaths: appState.storage,
                        onCreateTheme: { session.createTheme($0) },
                        onUpdateTheme: { session.updateTheme($0) },
                        onDeleteTheme: { session.deleteTheme($0) }
                    )
                    .dsAppearance(eInk: eInkMode, oled: oledMode, accent: appState.accentColor)
                }

                if layout != .compact {
                    Menu {
                        translationMenuContent
                    } label: {
                        ReaderBarGlyph(
                            systemImage: session.translationMode == .off ? "translate" : "character.book.closed.fill",
                            isActive: session.translationMode != .off
                        )
                    }
                    .menuStyle(.button)
                    .buttonStyle(.plain)
                    .menuIndicator(.hidden)
                    .fixedSize()
                    .help("整章全文翻译模式")
                    .accessibilityLabel("翻译")
                }
            }

            if layout != .compact {
                Button {
                    session.toggleTTS()
                } label: {
                    ReaderBarGlyph(
                        systemImage: session.showTTSBar ? "speaker.wave.2.fill" : "speaker.wave.2",
                        isActive: session.showTTSBar
                    )
                    .symbolEffect(.variableColor.iterative, isActive: session.showTTSBar && appState.ttsCoordinator.isPlaying && !ambient.still)
                }
                .buttonStyle(.plain)
                .help("开始 / 停止语音朗读")
                .accessibilityLabel("朗读")
            }

            Button {
                session.toggleBookmark()
                bookmarkBounce += 1
            } label: {
                ReaderBarGlyph(
                    systemImage: session.isCurrentLocationBookmarked ? "bookmark.fill" : "bookmark",
                    isActive: session.isCurrentLocationBookmarked
                )
                .symbolEffect(.bounce, value: bookmarkBounce)
            }
            .buttonStyle(.plain)
            .help("添加或取消书签（⌘B）")
            .accessibilityLabel("书签")

            if layout != .compact {
                Menu {
                    aiMenuContent
                } label: {
                    ReaderBarGlyph(
                        systemImage: (session.showAIPanel || showAIPopover) ? "sparkles" : "sparkle",
                        isActive: session.showAIPanel || showAIPopover
                    )
                } primaryAction: {
                    toggleAIAssistant()
                }
                .menuStyle(.button)
                .buttonStyle(.plain)
                .menuIndicator(.hidden)
                .fixedSize()
                .help("切换 AI 阅读助手（⌘L）")
                .accessibilityLabel("AI 助手")
            }

            Menu {
                moreMenuContent(compact: layout == .compact)
            } label: {
                ReaderBarGlyph(systemImage: "ellipsis")
            }
            .menuStyle(.button)
            .buttonStyle(.plain)
            .menuIndicator(.hidden)
            .fixedSize()
            .help("更多")
            .accessibilityLabel("更多")
        }
        .padding(2)
        .readerGlass(in: Capsule(style: .continuous), eInk: eInkMode)
        .popover(isPresented: $showAIPopover, arrowEdge: .bottom) {
            AIAssistantView(
                appState: appState,
                readingContext: session.readingSessionContext,
                showQuickPrompts: true
            )
            .frame(width: 420, height: 540)
            .dsAppearance(eInk: eInkMode, oled: oledMode, accent: appState.accentColor)
        }
    }

    // MARK: Menu contents

    @ViewBuilder
    private var translationMenuContent: some View {
        Picker("全文翻译模式", selection: Binding(
            get: { session.translationMode },
            set: { session.setTranslationMode($0) }
        )) {
            Text("关闭").tag(TranslationDisplayMode.off)
            Text("双语对照（原文 + 译文）").tag(TranslationDisplayMode.bilingual)
            Text("仅显示译文").tag(TranslationDisplayMode.translationOnly)
            Text("仅显示原文").tag(TranslationDisplayMode.originalOnly)
        }
        .pickerStyle(.inline)
    }

    @ViewBuilder
    private var aiMenuContent: some View {
        Button(session.showAIPanel || showAIPopover ? "隐藏 AI 助手" : "显示 AI 助手") {
            toggleAIAssistant()
        }
        Divider()
        Picker("AI 面板布局", selection: Binding(
            get: { appState.aiPrefs.chatDisplayMode },
            set: { mode in
                appState.aiPrefs.chatDisplayMode = mode
                if mode == .popover {
                    session.showAIPanel = false
                    showAIPopover = true
                } else {
                    showAIPopover = false
                    session.showAIPanel = true
                }
            }
        )) {
            Text("自适应分栏").tag(AIChatDisplayMode.adaptive)
            Text("固定分栏").tag(AIChatDisplayMode.split)
            Text("悬浮弹窗").tag(AIChatDisplayMode.popover)
        }
        if isSplitAIMode {
            Picker("停靠位置", selection: Binding(
                get: { appState.aiPrefs.panelPosition },
                set: { appState.aiPrefs.panelPosition = $0 }
            )) {
                Text("右侧停靠").tag(AIPanelPosition.right)
                Text("底部停靠").tag(AIPanelPosition.bottom)
            }
        }
    }

    @ViewBuilder
    private func moreMenuContent(compact: Bool) -> some View {
        if compact {
            if isReflowable {
                Menu("全文翻译") { translationMenuContent }
            }
            Button(session.showTTSBar ? "停止朗读" : "开始朗读") { session.toggleTTS() }
            Menu("AI 助手") { aiMenuContent }
            Divider()
            Button {
                session.goBack()
            } label: {
                Label("后退", systemImage: "chevron.backward")
            }
            .disabled(!session.canGoBack)
            Button {
                session.goForward()
            } label: {
                Label("前进", systemImage: "chevron.forward")
            }
            .disabled(!session.canGoForward)
            Divider()
        }

        if session.book?.format == .pdf {
            Picker("PDF 版式", selection: Binding(
                get: { session.pdfDisplayMode },
                set: { session.pdfDisplayMode = $0 }
            )) {
                ForEach(PDFReaderDisplayMode.allCases) { mode in
                    Label(mode.title, systemImage: mode.icon).tag(mode)
                }
            }
            .pickerStyle(.inline)

            Section("缩放（\(Int((session.pdfScaleFactor * 100).rounded()))%）") {
                Button {
                    session.sendPDFZoom(.zoomIn)
                } label: {
                    Label("放大", systemImage: "plus.magnifyingglass")
                }
                Button {
                    session.sendPDFZoom(.zoomOut)
                } label: {
                    Label("缩小", systemImage: "minus.magnifyingglass")
                }
                Button {
                    session.sendPDFZoom(.actualSize)
                } label: {
                    Label("实际大小", systemImage: "1.magnifyingglass")
                }
                Button {
                    session.sendPDFZoom(.fitWidth)
                } label: {
                    Label("适应宽度", systemImage: "arrow.left.and.right")
                }
                Button {
                    session.sendPDFZoom(.fitPage)
                } label: {
                    Label("适应页面", systemImage: "arrow.up.left.and.down.right.magnifyingglass")
                }
            }
            Divider()
        }

        Button {
            withAnimation(ambient.animation(.smooth(duration: 0.25))) {
                isToolbarPinned.toggle()
                chromeActive = isToolbarPinned
            }
        } label: {
            Label(
                isToolbarPinned ? "取消固定顶栏" : "固定顶栏",
                systemImage: isToolbarPinned ? "pin.slash" : "pin"
            )
        }

        Button {
            NSApp.keyWindow?.toggleFullScreen(nil)
        } label: {
            Label("切换全屏", systemImage: "arrow.up.left.and.arrow.down.right")
        }
    }

    // MARK: Bottom floating stack (selection · footnote · TTS · scrubber)

    private var bottomChromeOverlay: some View {
        GlassEffectContainer(spacing: 10) {
            VStack(spacing: 10) {
                // Footnote Native Popover Card
                if let footnote = session.activeFootnote {
                    footnoteCard(footnote)
                        .transition(ambient.still ? .identity : .move(edge: .bottom).combined(with: .opacity))
                }

                // Floating Selection Context Popover
                if let selection = session.activeSelection {
                    SelectionContextPopover(
                        selection: selection,
                        readingPrefs: appState.reading,
                        translationPrefs: appState.translationPrefs,
                        aiPrefs: appState.aiPrefs,
                        translationService: appState.translationService,
                        eInkMode: eInkMode,
                        onSaveNote: { type, colorHex, readerNote in
                            session.saveNote(
                                for: selection,
                                type: type,
                                colorHex: colorHex,
                                readerNote: readerNote
                            )
                        },
                        onDeleteNote: { note in
                            session.deleteNote(note)
                        },
                        onNarrateFromHere: {
                            session.startNarration(fromOffset: selection.location.characterOffset)
                        },
                        onAskAI: { excerpt in
                            session.askAIAboutSelection(excerpt)
                        },
                        onShareExcerpt: { excerpt, readerNote in
                            session.activeSharePayload = (excerpt, selection.chapterTitle, readerNote)
                        },
                        onDismiss: {
                            session.clearSelection()
                        }
                    )
                    .id("\(selection.location.encodedString())-\(selection.text.hashValue)-\(selection.existingNote?.id ?? -1)")
                    .transition(ambient.still ? .identity : .opacity.combined(with: .scale(scale: 0.94, anchor: .bottom)))
                }

                // Floating TTS now-playing pill
                if session.showTTSBar {
                    TTSFloatingBarView(
                        tts: appState.ttsCoordinator,
                        ttsPrefs: appState.ttsPrefs,
                        eInkMode: eInkMode,
                        onClose: {
                            session.showTTSBar = false
                            session.activeTTSSentenceRange = nil
                        }
                    )
                    .transition(ambient.still ? .identity : .move(edge: .bottom).combined(with: .opacity))
                }

                if showsScrubber && chromeVisible {
                    scrubber
                        .transition(ambient.still ? .identity : .opacity.combined(with: .offset(y: 12)))
                }
            }
        }
        .padding(.bottom, 12)
        .padding(.horizontal, 24)
        .animation(ambient.animation(.smooth(duration: 0.25)), value: chromeVisible)
        .animation(ambient.animation(.smooth(duration: 0.3)), value: session.activeSelection != nil)
        .animation(ambient.animation(.smooth(duration: 0.3)), value: session.showTTSBar)
        .animation(ambient.animation(.smooth(duration: 0.3)), value: session.activeFootnote != nil)
    }

    private var scrubber: some View {
        ReaderProgressScrubber(
            progress: session.overallBookProgress,
            ticks: session.chapterTickFractions,
            chapterTitle: session.isPageBasedFormat ? "" : session.currentChapterTitle,
            readout: session.scrubberReadout,
            stepNoun: session.isPageBasedFormat ? "页" : "章",
            previewLabel: { session.previewLabel(forBookProgress: $0) },
            onSeek: { session.seek(toBookProgress: $0) },
            onPrevious: {
                if session.isPageBasedFormat { session.previousPage() } else { session.previousChapter() }
            },
            onNext: {
                if session.isPageBasedFormat { session.nextPage() } else { session.nextChapter() }
            },
            isScrubbing: $isScrubbing
        )
    }

    @ViewBuilder
    private func nativeContentSurface(book: Book, parsed: ParsedBook) -> some View {
        switch book.format {
        case .pdf:
            if let pdfURL = parsed.pdfURL {
                VStack(spacing: 0) {
                    NativePDFReaderView(
                        pdfURL: pdfURL,
                        displayMode: session.pdfDisplayMode,
                        backgroundColor: eInkMode
                            ? .white
                            : (CodeSyntaxHighlighter.nsColor(hex: activeTheme.backgroundColorHex) ?? .underPageBackgroundColor),
                        eInkMode: eInkMode,
                        notes: session.annotations,
                        targetPageIndex: session.pdfCurrentPage,
                        navigationToken: session.pdfNavigationToken,
                        zoomCommand: session.pdfZoomCommand,
                        zoomCommandToken: session.pdfZoomCommandToken,
                        searchHighlightText: session.activePDFSearchQuery,
                        onPageChanged: { page, total in
                            session.handlePDFPageChanged(page: page, totalPages: total)
                        },
                        onScaleChanged: { factor in
                            session.pdfScaleFactor = factor
                        },
                        onSelectionChanged: { selection in
                            session.activeSelection = selection
                        },
                        onAnnotationClicked: { note, rect in
                            session.openNoteEditor(for: note, screenRect: rect)
                        }
                    )
                }
                .contentShape(Rectangle())
                .onTapGesture(coordinateSpace: .local) { location in
                    let ratio = min(1.0, max(0.0, location.x / max(1.0, stageSize.width)))
                    handleCanvasClick(xRatio: ratio)
                }
            } else {
                ReaderPlaceholderStateView(systemImage: "doc.questionmark", title: "无效的 PDF 文件", message: nil, textColor: inkColor)
            }

        case .cbz:
            NativeComicReaderView(
                pageCount: parsed.comicImageEntries.count,
                currentPage: Binding(
                    get: { session.comicCurrentPage },
                    set: { session.handleComicPageChanged(page: $0) }
                ),
                spreadMode: Binding(
                    get: { session.comicSpreadMode },
                    set: { session.comicSpreadMode = $0 }
                ),
                isMangaRTL: Binding(
                    get: { session.comicMangaRTL },
                    set: { session.comicMangaRTL = $0 }
                ),
                backgroundColor: eInkMode ? .white : Color(laPlaceHex: activeTheme.backgroundColorHex),
                eInkMode: eInkMode,
                loadPageImage: { pageIndex in
                    await session.loadComicPageImage(at: pageIndex)
                },
                onInspectImage: { image, caption in
                    session.activeLightboxImage = (image, caption)
                }
            )
            .onTapGesture(coordinateSpace: .local) { location in
                let ratio = min(1.0, max(0.0, location.x / max(1.0, stageSize.width)))
                handleCanvasClick(xRatio: ratio)
            }

        default:
            if let chapter = session.currentChapter, let renderResult = session.currentRenderResult {
                NativeTextReaderView(
                    chapter: chapter,
                    renderResult: renderResult,
                    style: appState.reading.bookStyle,
                    theme: activeTheme,
                    eInkMode: eInkMode,
                    rendersBackground: false,
                    currentPageIndex: session.currentPageIndex,
                    scrollToCharacterOffset: session.scrollToCharacterOffset,
                    scrollToken: session.scrollToken,
                    clearSelectionToken: session.clearSelectionToken,
                    ttsHighlightRange: session.activeTTSSentenceRange,
                    searchHighlightRange: session.activeSearchHighlightRange,
                    onPaginationUpdated: { result in
                        session.updatePagination(result)
                    },
                    onScrollProgress: { offset, pct in
                        session.handleScrollProgress(characterOffset: offset, chapterProgress: pct)
                    },
                    onSelectionChanged: { selection in
                        session.activeSelection = selection
                    },
                    onNoteClicked: { noteId, rect in
                        session.openNoteEditor(forNoteId: noteId, screenRect: rect)
                    },
                    onImageClicked: { imageItem in
                        session.openLightbox(for: imageItem)
                    },
                    onFootnoteClicked: { fnId, fnText, _ in
                        session.activeFootnote = FootnotePopoverItem(footnoteId: fnId, text: fnText)
                    },
                    onLinkClicked: { href in
                        session.goToHref(href)
                    },
                    onTTSSentenceClicked: {
                        appState.ttsCoordinator.togglePlayPause()
                    },
                    onPageNavigate: { delta in
                        handlePageNavigate(delta)
                    },
                    onCanvasClick: { xRatio in
                        handleCanvasClick(xRatio: xRatio)
                    }
                )
            } else {
                ReaderPlaceholderStateView(systemImage: "book.closed", title: "空白章节", message: "本章没有可显示的内容。", textColor: inkColor)
            }
        }
    }

    // MARK: - Configurable 3-Slot Header & Footer Info Bar (quiet 11pt tertiary text)

    private func hasVisibleSlots(_ a: ReadingInfoSlot, _ b: ReadingInfoSlot, _ c: ReadingInfoSlot) -> Bool {
        a != .none || b != .none || c != .none
    }

    private func readingInfoBar(
        left: ReadingInfoSlot,
        center: ReadingInfoSlot,
        right: ReadingInfoSlot,
        leadingSafetyInset: CGFloat = 0
    ) -> some View {
        let cfg = appState.reading.readingInfo
        let textColor = eInkMode
            ? Color.black.opacity(0.7)
            : inkColor.opacity(0.45)
        let baseH = CGFloat(max(24, cfg.marginHorizontal))
        let leftPad = max(baseH, leadingSafetyInset)
        let rightPad = baseH

        return TimelineView(.periodic(from: .now, by: 30)) { context in
            Group {
                if center == .none {
                    HStack(spacing: 16) {
                        Text(slotText(left, now: context.date))
                            .lineLimit(1)
                            .truncationMode(.tail)
                        Spacer(minLength: 12)
                        Text(slotText(right, now: context.date))
                            .lineLimit(1)
                            .truncationMode(.tail)
                            .layoutPriority(1)
                    }
                } else {
                    HStack(spacing: 12) {
                        Text(slotText(left, now: context.date))
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .lineLimit(1)
                            .truncationMode(.tail)

                        Text(slotText(center, now: context.date))
                            .frame(maxWidth: .infinity, alignment: .center)
                            .lineLimit(1)
                            .truncationMode(.tail)

                        Text(slotText(right, now: context.date))
                            .frame(maxWidth: .infinity, alignment: .trailing)
                            .lineLimit(1)
                            .truncationMode(.tail)
                    }
                }
            }
            .font(.system(size: CGFloat(min(max(11, cfg.fontSize), 13)), weight: .regular).monospacedDigit())
            .foregroundStyle(textColor)
            .padding(.leading, leftPad)
            .padding(.trailing, rightPad)
        }
    }

    private func slotText(_ slot: ReadingInfoSlot, now: Date) -> String {
        switch slot {
        case .none:
            return ""
        case .chapterTitle:
            return session.currentChapterTitle
        case .chapterProgress:
            return session.chapterProgressLabel
        case .bookProgress:
            return session.bookProgressLabel
        case .bookTitle:
            return session.book?.title ?? ""
        case .time:
            return now.formatted(Date.FormatStyle(date: .omitted, time: .shortened, locale: Locale(identifier: "zh_Hans_CN")))
        case .battery:
            return MacBatteryReader.currentBatteryLabel()
        }
    }

    // MARK: - Footnote Popover Card

    private func footnoteCard(_ item: FootnotePopoverItem) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Label("脚注 [\(item.footnoteId)]", systemImage: "text.bubble")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(.secondary)
                Spacer()
                Button {
                    session.activeFootnote = nil
                } label: {
                    Image(systemName: "xmark")
                }
                .buttonStyle(ReaderIconButtonStyle(size: 28, eInk: eInkMode))
                .help("关闭脚注")
                .accessibilityLabel("关闭脚注")
            }
            Text(item.text)
                .font(.system(size: 14, design: .serif))
                .lineSpacing(4)
                .textSelection(.enabled)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .frame(maxWidth: 440, alignment: .leading)
        .readerGlass(in: RoundedRectangle(cornerRadius: 20, style: .continuous), eInk: eInkMode)
    }

    // MARK: - Hidden Keyboard Shortcut Bindings

    private var hiddenKeyboardShortcutButtons: some View {
        Group {
            Button("") {
                sidebarTab = .search
                showSidebar = true
            }
            .keyboardShortcut("f", modifiers: [.command])

            Button("") {
                session.toggleBookmark()
                bookmarkBounce += 1
            }
            .keyboardShortcut("b", modifiers: [.command])

            Button("") {
                toggleAIAssistant()
            }
            .keyboardShortcut("l", modifiers: [.command])

            Button("") {
                session.goBack()
            }
            .keyboardShortcut("[", modifiers: [.control])

            Button("") {
                session.goForward()
            }
            .keyboardShortcut("]", modifiers: [.control])

            Button("") {
                withAnimation(ambient.animation(.smooth(duration: 0.25))) {
                    if isToolbarPinned {
                        isToolbarPinned = false
                        chromeActive = false
                    } else {
                        chromeActive.toggle()
                    }
                }
            }
            .keyboardShortcut(".", modifiers: [.command])

            Button("") {
                if session.activeSelection != nil || session.activeFootnote != nil {
                    session.clearSelection()
                    session.activeFootnote = nil
                } else if showStylePopover {
                    showStylePopover = false
                } else if showAIPopover {
                    showAIPopover = false
                } else if chromeActive && !isToolbarPinned {
                    withAnimation(ambient.animation(.smooth(duration: 0.25))) {
                        chromeActive = false
                    }
                }
            }
            .keyboardShortcut(.escape, modifiers: [])
        }
        .opacity(0)
        .frame(width: 0, height: 0)
        .allowsHitTesting(false)
    }

    private func performInlineClose() {
        isClosingInline = true
        session.handleWindowClosing()
        onClose?()
    }

    private func toggleAIAssistant() {
        if isSplitAIMode {
            session.showAIPanel.toggle()
        } else {
            showAIPopover.toggle()
        }
    }
}

// MARK: - Internal Sheet Payloads

private struct LightboxPayload: Identifiable {
    let id = UUID()
    let image: NSImage
    let caption: String?
}

private struct ShareSheetPayload: Identifiable {
    let id = UUID()
    let excerpt: String
    let bookTitle: String
    let author: String
    let chapter: String
    let readerNote: String?
}
