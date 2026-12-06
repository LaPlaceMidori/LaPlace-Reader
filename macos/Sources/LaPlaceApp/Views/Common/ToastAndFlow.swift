import LaPlaceUI
import SwiftUI

// MARK: - Toast & FlowLayout bridge (LaPlace Design System 3.0 -> LaPlaceUI)

public typealias ToastKind = LPToastKind
public typealias ToastMessage = LPToastMessage
public typealias ToastManager = LPToastManager
public typealias FlowLayout = LPFlowLayout

/// Window-root top-center toast overlay delegating directly to `LPToastOverlay`.
public struct ToastOverlayView: View {
    public let toast: ToastMessage?
    public let eInkMode: Bool
    public let onDismiss: () -> Void

    public init(toast: ToastMessage?, eInkMode: Bool = false, onDismiss: @escaping () -> Void) {
        self.toast = toast
        self.eInkMode = eInkMode
        self.onDismiss = onDismiss
    }

    public var body: some View {
        LPToastOverlay(toast: toast, onDismiss: onDismiss)
            .transformEnvironment(\.lpAppearance) {
                if eInkMode { $0.eInk = true }
            }
    }
}
