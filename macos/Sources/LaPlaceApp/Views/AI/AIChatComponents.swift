import AppKit
import LaPlaceCore
import LaPlaceUI
import SwiftUI

// MARK: - Markdown blocks

enum AIMarkdownBlock: Identifiable {
    case paragraph(id: Int, text: String)
    case heading(id: Int, level: Int, text: String)
    case bullet(id: Int, indent: Int, marker: String, text: String)
    case quote(id: Int, text: String)
    case rule(id: Int)
    case table(id: Int, rows: [[String]])
    case code(id: Int, language: String, code: String)

    var id: Int {
        switch self {
        case .paragraph(let id, _), .heading(let id, _, _), .bullet(let id, _, _, _),
             .quote(let id, _), .rule(let id), .table(let id, _), .code(let id, _, _):
            return id
        }
    }

    static func parse(_ content: String) -> [AIMarkdownBlock] {
        var blocks: [AIMarkdownBlock] = []
        var nextId = 0
        func push(_ make: (Int) -> AIMarkdownBlock) {
            blocks.append(make(nextId))
            nextId += 1
        }

        var para: [String] = []
        var quote: [String] = []
        var table: [String] = []
        var code: [String] = []
        var inCode = false
        var codeLang = ""

        func flushPara() {
            let joined = para.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
            if !joined.isEmpty { push { .paragraph(id: $0, text: joined) } }
            para.removeAll()
        }
        func flushQuote() {
            let joined = quote.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
            if !joined.isEmpty { push { .quote(id: $0, text: joined) } }
            quote.removeAll()
        }
        func flushTable() {
            guard !table.isEmpty else { return }
            let rows: [[String]] = table.compactMap { line in
                var cells = line.trimmingCharacters(in: .whitespaces).split(separator: "|", omittingEmptySubsequences: false).map {
                    $0.trimmingCharacters(in: .whitespaces)
                }
                if cells.first == "" { cells.removeFirst() }
                if cells.last == "" { cells.removeLast() }
                let isSeparator = !cells.isEmpty && cells.allSatisfy { cell in
                    !cell.isEmpty && cell.allSatisfy { $0 == "-" || $0 == ":" || $0 == " " }
                }
                return isSeparator ? nil : cells
            }
            if rows.isEmpty {
                para.append(contentsOf: table)
            } else {
                push { .table(id: $0, rows: rows) }
            }
            table.removeAll()
        }
        func flushAllText() {
            flushPara(); flushQuote(); flushTable()
        }

        for line in content.components(separatedBy: "\n") {
            let trimmed = line.trimmingCharacters(in: .whitespaces)

            if trimmed.hasPrefix("```") {
                if inCode {
                    push { .code(id: $0, language: codeLang, code: code.joined(separator: "\n")) }
                    code.removeAll(); codeLang = ""; inCode = false
                } else {
                    flushAllText()
                    inCode = true
                    codeLang = String(trimmed.dropFirst(3)).trimmingCharacters(in: .whitespaces)
                }
                continue
            }
            if inCode { code.append(line); continue }

            if trimmed.isEmpty { flushAllText(); continue }

            if trimmed.hasPrefix("|"), trimmed.count > 1 {
                flushPara(); flushQuote()
                table.append(trimmed)
                continue
            } else {
                flushTable()
            }

            if trimmed.hasPrefix(">") {
                flushPara()
                quote.append(String(trimmed.dropFirst()).trimmingCharacters(in: .whitespaces))
                continue
            } else {
                flushQuote()
            }

            if trimmed.count >= 3, trimmed.allSatisfy({ $0 == "-" || $0 == "*" || $0 == "_" }), Set(trimmed).count == 1 {
                flushPara()
                push { .rule(id: $0) }
                continue
            }

            if trimmed.hasPrefix("#") {
                let hashes = trimmed.prefix { $0 == "#" }
                if hashes.count <= 6, trimmed.dropFirst(hashes.count).first == " " {
                    flushPara()
                    let text = trimmed.dropFirst(hashes.count).trimmingCharacters(in: .whitespaces)
                    push { .heading(id: $0, level: hashes.count, text: text) }
                    continue
                }
            }

            let leading = line.prefix { $0 == " " || $0 == "\t" }
            let indent = leading.reduce(0) { $0 + ($1 == "\t" ? 2 : 1) } / 2
            if let first = trimmed.first, "-*+•".contains(first), trimmed.dropFirst().first == " " {
                flushPara()
                let text = trimmed.dropFirst(2).trimmingCharacters(in: .whitespaces)
                push { .bullet(id: $0, indent: indent, marker: "•", text: text) }
                continue
            }
            if let dot = trimmed.firstIndex(where: { $0 == "." || $0 == "、" || $0 == ")" }),
               dot != trimmed.startIndex,
               trimmed[trimmed.startIndex..<dot].allSatisfy(\.isNumber),
               trimmed.index(after: dot) < trimmed.endIndex,
               trimmed[trimmed.index(after: dot)] == " "
            {
                flushPara()
                let number = String(trimmed[trimmed.startIndex..<dot])
                let text = trimmed[trimmed.index(after: dot)...].trimmingCharacters(in: .whitespaces)
                push { .bullet(id: $0, indent: indent, marker: "\(number).", text: text) }
                continue
            }

            para.append(line)
        }

        if inCode {
            push { .code(id: $0, language: codeLang, code: code.joined(separator: "\n")) }
        }
        flushAllText()
        return blocks
    }
}

// MARK: - Markdown renderer (assistant body — no bubble)

struct AIMarkdownView: View {
    let content: String
    let fontSize: CGFloat
    @DSAmbient private var ambient

    var body: some View {
        let blocks = AIMarkdownBlock.parse(content)
        VStack(alignment: .leading, spacing: fontSize * 0.7) {
            ForEach(blocks) { block in
                blockView(block)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder
    private func blockView(_ block: AIMarkdownBlock) -> some View {
        switch block {
        case .paragraph(_, let text):
            inline(text)
                .font(.system(size: fontSize))
                .lineSpacing(fontSize * 0.36)
                .fixedSize(horizontal: false, vertical: true)
                .textSelection(.enabled)

        case .heading(_, let level, let text):
            inline(text)
                .font(.system(size: fontSize + headingBoost(level), weight: .semibold))
                .tracking(level <= 2 ? -0.2 : 0)
                .padding(.top, level <= 2 ? fontSize * 0.3 : 0)
                .fixedSize(horizontal: false, vertical: true)
                .textSelection(.enabled)

        case .bullet(_, let indent, let marker, let text):
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text(marker)
                    .font(.system(size: fontSize, weight: marker == "•" ? .bold : .medium).monospacedDigit())
                    .foregroundStyle(marker == "•" ? Color.secondary : Color.secondary)
                    .frame(minWidth: 14, alignment: .trailing)
                inline(text)
                    .font(.system(size: fontSize))
                    .lineSpacing(fontSize * 0.3)
                    .fixedSize(horizontal: false, vertical: true)
                    .textSelection(.enabled)
            }
            .padding(.leading, CGFloat(indent) * 16)

        case .quote(_, let text):
            HStack(alignment: .top, spacing: 12) {
                Capsule(style: .continuous)
                    .fill(ambient.accent.opacity(0.48))
                    .frame(width: 3)
                inline(text)
                    .font(.system(size: fontSize, design: .serif))
                    .foregroundStyle(.secondary)
                    .lineSpacing(fontSize * 0.34)
                    .fixedSize(horizontal: false, vertical: true)
                    .textSelection(.enabled)
            }
            .fixedSize(horizontal: false, vertical: true)

        case .rule:
            Divider().padding(.vertical, 4)

        case .table(_, let rows):
            AIMarkdownTable(rows: rows, fontSize: max(12, fontSize - 1))

        case .code(_, let language, let code):
            AICodeCard(language: language, code: code, fontSize: max(12, fontSize - 1.5))
        }
    }

    private func headingBoost(_ level: Int) -> CGFloat {
        switch level {
        case 1: return 5
        case 2: return 3
        case 3: return 1.5
        default: return 0
        }
    }

    private func inline(_ text: String) -> Text {
        guard var attributed = try? AttributedString(
            markdown: text,
            options: AttributedString.MarkdownParsingOptions(
                interpretedSyntax: .inlineOnlyPreservingWhitespace,
                failurePolicy: .returnPartiallyParsedIfPossible
            )
        ) else {
            return Text(text)
        }
        for run in attributed.runs {
            if let intent = run.inlinePresentationIntent, intent.contains(.code) {
                attributed[run.range].font = .system(size: fontSize - 1.5, design: .monospaced)
                attributed[run.range].backgroundColor = Color.primary.opacity(0.08)
            }
        }
        return Text(attributed)
    }
}

private struct AIMarkdownTable: View {
    let rows: [[String]]
    let fontSize: CGFloat
    @DSAmbient private var ambient

    var body: some View {
        let columnCount = rows.map(\.count).max() ?? 1
        ScrollView(.horizontal, showsIndicators: false) {
            Grid(alignment: .leading, horizontalSpacing: 0, verticalSpacing: 0) {
                ForEach(Array(rows.enumerated()), id: \.offset) { rowIndex, row in
                    GridRow {
                        ForEach(0..<columnCount, id: \.self) { col in
                            Text(col < row.count ? row[col] : "")
                                .font(.system(size: fontSize, weight: rowIndex == 0 ? .semibold : .regular))
                                .textSelection(.enabled)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 8)
                                .frame(minWidth: 72, alignment: .leading)
                                .background(rowIndex == 0 ? ambient.surface(.inset) : Color.clear)
                        }
                    }
                    if rowIndex < rows.count - 1 {
                        Divider().gridCellUnsizedAxes(.horizontal)
                    }
                }
            }
        }
        .dsSurface(.raised, radius: Theme.Radius.control)
        .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous))
    }
}

// MARK: - Code card

struct AICodeCard: View {
    let language: String
    let code: String
    let fontSize: CGFloat

    @State private var copied = false
    @State private var hovering = false
    @DSAmbient private var ambient

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: Theme.Space.s) {
                Image(systemName: "chevron.left.forwardslash.chevron.right")
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(.tertiary)
                Text(language.isEmpty ? "代码" : language)
                    .font(.system(size: 12, weight: .medium, design: .monospaced))
                    .foregroundStyle(.secondary)
                Spacer(minLength: 0)
                Button {
                    let pb = NSPasteboard.general
                    pb.clearContents()
                    pb.setString(code, forType: .string)
                    copied = true
                    Task { @MainActor in
                        try? await Task.sleep(for: .seconds(1.5))
                        copied = false
                    }
                } label: {
                    HStack(spacing: 4) {
                        Image(systemName: copied ? "checkmark" : "doc.on.doc")
                            .contentTransition(.symbolEffect(.replace))
                        Text(copied ? "已复制" : "复制")
                    }
                    .font(Theme.Typography.micro)
                    .foregroundStyle(copied ? ambient.tint(Theme.success) : Color.secondary)
                    .padding(.horizontal, 8)
                    .frame(minHeight: 24)
                    .background(Capsule(style: .continuous).fill(hovering ? Theme.Surface.hover : Color.clear))
                    .contentShape(Capsule(style: .continuous))
                }
                .buttonStyle(.plain)
                .onHover { hovering = $0 }
                .help("复制代码")
                .accessibilityLabel("复制代码")
            }
            .padding(.leading, Theme.Space.m)
            .padding(.trailing, Theme.Space.xs + 2)
            .frame(height: 34)
            .background(ambient.surface(.inset))

            ScrollView(.horizontal, showsIndicators: false) {
                Text(code)
                    .font(.system(size: fontSize, design: .monospaced))
                    .lineSpacing(3)
                    .textSelection(.enabled)
                    .padding(.horizontal, Theme.Space.m + 2)
                    .padding(.vertical, Theme.Space.m)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .dsSurface(.raised, radius: Theme.Radius.control)
        .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous))
    }
}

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

    @State private var isThinkingExpanded = false
    @State private var copiedReply = false
    @State private var hovering = false
    @DSAmbient private var ambient

    private var isUser: Bool { message.role == .user }

    private var reasoning: String? {
        guard let r = message.reasoningContent,
              !r.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return r
    }

    var body: some View {
        Group {
            if isUser { userBubble } else { assistantBlock }
        }
        .frame(maxWidth: .infinity, alignment: isUser ? .trailing : .leading)
    }

    // MARK: User

    private var userBubble: some View {
        HStack(spacing: 0) {
            Spacer(minLength: 56)
            Text(message.content)
                .font(.system(size: fontSize))
                .lineSpacing(fontSize * 0.3)
                .foregroundStyle(.primary)
                .textSelection(.enabled)
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
                .background(
                    RoundedRectangle(cornerRadius: 18, style: .continuous)
                        .fill(ambient.eInk ? Color.clear : ambient.accentTintFill)
                )
                .overlay {
                    if ambient.eInk {
                        RoundedRectangle(cornerRadius: 18, style: .continuous).strokeBorder(Color.primary, lineWidth: 1)
                    }
                }
                .frame(maxWidth: 560, alignment: .trailing)
        }
        .accessibilityLabel("我：\(message.content)")
    }

    // MARK: Assistant

    private var assistantBlock: some View {
        VStack(alignment: .leading, spacing: Theme.Space.m) {
            if let reasoning { thinkingBlock(reasoning) }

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
                AIMarkdownView(content: message.content, fontSize: fontSize)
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
                copiedReply = true
                Task { @MainActor in
                    try? await Task.sleep(for: .seconds(1.5))
                    copiedReply = false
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

    // MARK: Thinking

    private func thinkingBlock(_ text: String) -> some View {
        let live = isStreamingThis && message.content.isEmpty
        return VStack(alignment: .leading, spacing: Theme.Space.s) {
            Button {
                withAnimation(ambient.animation(Theme.Motion.snappy)) { isThinkingExpanded.toggle() }
            } label: {
                HStack(spacing: 6) {
                    Image(systemName: "brain")
                        .font(.system(size: 12, weight: .medium))
                        .symbolEffect(.pulse, isActive: live && !ambient.still)
                    Text(live ? "正在思考…" : "思考过程")
                        .font(Theme.Typography.captionEmphasis)
                        .shimmer(active: live)
                    Image(systemName: "chevron.right")
                        .font(.system(size: 11, weight: .semibold))
                        .rotationEffect(.degrees(isThinkingExpanded ? 90 : 0))
                }
                .foregroundStyle(.secondary)
                .padding(.horizontal, 10)
                .frame(minHeight: 28)
                .background(
                    Capsule(style: .continuous)
                        .fill(ambient.eInk ? Color.clear : Color.primary.opacity(0.055))
                )
                .overlay {
                    if ambient.eInk { Capsule(style: .continuous).strokeBorder(Color.primary.opacity(0.6), lineWidth: 1) }
                }
                .contentShape(Capsule(style: .continuous))
            }
            .buttonStyle(.plain)
            .accessibilityLabel(isThinkingExpanded ? "收起思考过程" : "展开思考过程")

            if isThinkingExpanded {
                HStack(alignment: .top, spacing: 12) {
                    Capsule(style: .continuous)
                        .fill(Color.primary.opacity(0.14))
                        .frame(width: 2)
                    Text(text)
                        .font(.system(size: max(12, fontSize - 1.5)))
                        .lineSpacing(3)
                        .foregroundStyle(.secondary)
                        .textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .fixedSize(horizontal: false, vertical: true)
                .padding(.leading, 6)
                .transition(.opacity.combined(with: .move(edge: .top)))
            }
        }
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
