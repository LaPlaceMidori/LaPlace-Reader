import AppKit
import LaPlaceCore
import LaPlaceUI
import SwiftUI

// MARK: - Quick prompt (suggestion card + compact chip)

/// Shared prompt-tap behaviour: click inserts · Option-click sends · long press sends.
private struct QuickPromptInteraction: ViewModifier {
    let chip: QuickPromptChip
    let onInsert: () -> Void
    let onSendImmediately: () -> Void

    func body(content: Content) -> some View {
        content
            .contentShape(Rectangle())
            .onTapGesture {
                if NSEvent.modifierFlags.contains(.option) { onSendImmediately() } else { onInsert() }
            }
            .onLongPressGesture(minimumDuration: 0.45) { onSendImmediately() }
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isButton)
            .accessibilityAction { onInsert() }
            .accessibilityAction(named: "直接发送") { onSendImmediately() }
    }
}

enum AIQuickPromptIcon {
    static func name(for chip: QuickPromptChip) -> String {
        switch chip.builtInKind {
        case .summaryTheChapter: return "doc.text"
        case .summaryTheBook: return "book.closed"
        case .mindmap: return "point.3.connected.trianglepath.dotted"
        default: return chip.isUserPrompt ? "star.fill" : "sparkles"
        }
    }
}

struct AIQuickPromptChip: View {
    let chip: QuickPromptChip
    let onInsert: () -> Void
    let onSendImmediately: () -> Void

    @State private var hovering = false
    @DSAmbient private var ambient

    var body: some View {
        let accent: Color = chip.isUserPrompt ? Theme.warning : ambient.accent
        HStack(spacing: 6) {
            Image(systemName: AIQuickPromptIcon.name(for: chip))
                .font(.system(size: 11, weight: .medium))
                .foregroundStyle(ambient.tint(accent))
            Text(chip.title)
                .font(Theme.Typography.captionEmphasis)
                .lineLimit(1)
        }
        .padding(.horizontal, Theme.Space.m)
        .frame(minHeight: 30)
        .background(
            Capsule(style: .continuous)
                .fill(ambient.eInk ? Color.clear : accent.opacity(hovering ? 0.18 : 0.11))
        )
        .overlay {
            if ambient.eInk { Capsule(style: .continuous).strokeBorder(Color.primary, lineWidth: 1) }
        }
        .onHover { hovering = $0 }
        .animation(ambient.animation(Theme.Motion.hover), value: hovering)
        .modifier(QuickPromptInteraction(chip: chip, onInsert: onInsert, onSendImmediately: onSendImmediately))
    }
}

// MARK: - Message view

struct AIMessageView: View {
    let message: AIMessage
    let fontSize: CGFloat
    let isStreamingThis: Bool
    let database: DatabaseManager
    let onLibraryMutated: () async -> Void

    @State private var copyToken: UUID?
    @State private var hovering = false
    @DSAmbient private var ambient

    private var copiedReply: Bool { copyToken != nil }
    private var isUser: Bool { message.role == .user }

    private var reasoning: String? {
        guard let r = message.reasoningContent,
              !r.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return r
    }

    var body: some View {
        Group {
            if isUser {
                LPAIUserBubble(message.content, fontSize: fontSize)
            } else {
                assistantBlock
            }
        }
        .frame(maxWidth: .infinity, alignment: isUser ? .trailing : .leading)
    }

    // MARK: Assistant

    private var assistantBlock: some View {
        VStack(alignment: .leading, spacing: Theme.Space.m) {
            if let reasoning {
                LPAIReasoningDisclosure(
                    text: reasoning,
                    isStreaming: isStreamingThis && message.content.isEmpty,
                    fontSize: fontSize,
                    title: "思考过程",
                    streamingTitle: "正在思考…"
                )
            }

            if !message.toolSteps.isEmpty { toolTimeline }

            if message.content.isEmpty {
                if isStreamingThis && message.toolSteps.isEmpty && reasoning == nil {
                    HStack(spacing: 8) {
                        Image(systemName: "sparkles")
                            .symbolEffect(.variableColor.iterative, isActive: isStreamingThis && !ambient.still)
                            .foregroundStyle(ambient.eInk ? AnyShapeStyle(Color.primary) : AnyShapeStyle(ambient.accentGradient))
                        Text("正在生成回复…")
                            .font(Theme.Typography.callout)
                            .foregroundStyle(.secondary)
                            .shimmer(active: true)
                    }
                    .padding(.vertical, 4)
                }
            } else {
                LPMarkdownView(markdown: message.content, fontSize: fontSize, selectable: true)
            }

            if !isStreamingThis && !message.content.isEmpty { footer }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(Rectangle())
        .onHover { hovering = $0 }
    }

    private var footer: some View {
        HStack(spacing: 2) {
            Button {
                let pb = NSPasteboard.general
                pb.clearContents()
                pb.setString(message.content, forType: .string)
                let token = UUID()
                copyToken = token
                Task { @MainActor in
                    try? await Task.sleep(for: .seconds(1.5))
                    if copyToken == token { copyToken = nil }
                }
            } label: {
                Image(systemName: copiedReply ? "checkmark" : "doc.on.doc")
                    .contentTransition(.symbolEffect(.replace))
            }
            .buttonStyle(ANActionButtonStyle(tint: copiedReply ? Theme.success : .secondary))
            .help(copiedReply ? "已复制" : "复制回复")
            .accessibilityLabel("复制回复")
        }
        .opacity(hovering || copiedReply ? 1 : 0.0)
        .animation(ambient.animation(Theme.Motion.hover), value: hovering)
        .padding(.leading, -6)
    }

    // MARK: Tool steps

    private var toolTimeline: some View {
        let steps = message.toolSteps
        return VStack(alignment: .leading, spacing: 0) {
            ForEach(Array(steps.enumerated()), id: \.element.id) { index, step in
                toolView(
                    for: step,
                    connectsUp: index > 0 && usesRow(steps[index - 1]),
                    connectsDown: index < steps.count - 1 && usesRow(steps[index + 1])
                )
            }
        }
    }

    private func usesRow(_ step: AIToolStep) -> Bool {
        switch step.toolName {
        case "bookshelf_organize", "apply_book_tags":
            return !(step.status == .pendingConfirmation || step.status == .success || step.status == .applied)
        default:
            return true
        }
    }

    @ViewBuilder
    private func toolView(for step: AIToolStep, connectsUp: Bool, connectsDown: Bool) -> some View {
        switch step.toolName {
        case "mindmap_draw":
            if step.status == .success,
               let output = step.outputJSON,
               let root = MindmapDisplayNode.parse(fromJSON: output)
            {
                VStack(alignment: .leading, spacing: Theme.Space.s) {
                    GenericToolStepCard(step: step, connectsUp: connectsUp, connectsDown: true)
                    MindmapCanvasView(root: root, title: root.label)
                        .padding(.leading, 28)
                        .padding(.bottom, Theme.Space.s)
                }
            } else {
                GenericToolStepCard(step: step, connectsUp: connectsUp, connectsDown: connectsDown)
            }

        case "bookshelf_organize":
            if step.status == .pendingConfirmation || step.status == .success || step.status == .applied {
                BookshelfOrganizePlanCard(step: step, database: database, onApplied: onLibraryMutated)
                    .padding(.vertical, Theme.Space.xs)
            } else {
                GenericToolStepCard(step: step, connectsUp: connectsUp, connectsDown: connectsDown)
            }

        case "apply_book_tags":
            if step.status == .pendingConfirmation || step.status == .success || step.status == .applied {
                ApplyBookTagsPlanCard(step: step, database: database, onApplied: onLibraryMutated)
                    .padding(.vertical, Theme.Space.xs)
            } else {
                GenericToolStepCard(step: step, connectsUp: connectsUp, connectsDown: connectsDown)
            }

        default:
            GenericToolStepCard(step: step, connectsUp: connectsUp, connectsDown: connectsDown)
        }
    }
}
