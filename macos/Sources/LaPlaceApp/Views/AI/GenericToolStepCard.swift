import AppKit
import LaPlaceCore
import LaPlaceUI
import SwiftUI

/// Compact timeline row for an AI tool invocation: status node on a rail, localized tool name,
/// status text, and expandable pretty-printed JSON input / output / error.
public struct GenericToolStepCard: View {
    public let step: AIToolStep
    /// Whether the timeline rail continues above / below this row.
    public let connectsUp: Bool
    public let connectsDown: Bool

    @State private var isExpanded: Bool = false
    @State private var copiedField: String?
    @State private var hovering = false
    @DSAmbient private var ambient

    public init(step: AIToolStep, connectsUp: Bool = false, connectsDown: Bool = false) {
        self.step = step
        self.connectsUp = connectsUp
        self.connectsDown = connectsDown
    }

    public static func localizedToolName(for rawName: String) -> String {
        switch rawName {
        case "calculator": return "计算器"
        case "current_time": return "当前时间"
        case "mindmap_draw": return "思维导图生成"
        case "book_content_search": return "书内全文检索"
        case "bookshelf_lookup": return "书架检索"
        case "bookshelf_organize": return "书架整理"
        case "notes_search", "search_notes": return "笔记搜索"
        case "book_notes": return "书籍笔记"
        case "reading_history": return "阅读记录"
        case "reading_stats": return "阅读统计"
        case "current_reading_metadata": return "当前书籍信息"
        case "current_book_toc": return "本书目录"
        case "current_chapter_content": return "当前章节正文"
        case "chapter_content_by_href": return "指定章节正文"
        case "tags_list": return "标签列表"
        case "books_tags_list": return "书籍与标签"
        case "apply_book_tags": return "应用书籍标签"
        default:
            return rawName
        }
    }

    public static func toolIcon(for rawName: String) -> String {
        switch rawName {
        case "calculator": return "function"
        case "current_time": return "clock"
        case "mindmap_draw": return "point.3.connected.trianglepath.dotted"
        case "book_content_search": return "doc.text.magnifyingglass"
        case "bookshelf_lookup": return "books.vertical"
        case "bookshelf_organize": return "folder.badge.gearshape"
        case "notes_search", "search_notes", "book_notes": return "highlighter"
        case "reading_history", "reading_stats": return "chart.bar"
        case "current_reading_metadata": return "book.closed"
        case "current_book_toc": return "list.bullet.indent"
        case "current_chapter_content", "chapter_content_by_href": return "text.book.closed"
        case "tags_list", "books_tags_list", "apply_book_tags": return "tag"
        default: return "wrench.and.screwdriver"
        }
    }

    private var railColor: Color { Color.primary.opacity(ambient.eInk ? 0.5 : 0.12) }

    public var body: some View {
        HStack(alignment: .top, spacing: Theme.Space.m) {
            // Timeline rail + status node
            VStack(spacing: 0) {
                Rectangle()
                    .fill(railColor)
                    .frame(width: 1.5, height: 8)
                    .opacity(connectsUp ? 1 : 0)
                statusNode
                Rectangle()
                    .fill(railColor)
                    .frame(width: 1.5)
                    .frame(maxHeight: .infinity)
                    .opacity(connectsDown ? 1 : 0)
            }
            .frame(width: 18)

            VStack(alignment: .leading, spacing: Theme.Space.s) {
                header
                if isExpanded { expandedBody.transition(.opacity.combined(with: .move(edge: .top))) }
            }
            .padding(.vertical, 4)
            .padding(.bottom, connectsDown ? 4 : 0)
        }
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    // MARK: Header row

    private var header: some View {
        Button {
            withAnimation(ambient.animation(Theme.Motion.snappy)) { isExpanded.toggle() }
        } label: {
            HStack(spacing: Theme.Space.s) {
                Image(systemName: Self.toolIcon(for: step.toolName))
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.secondary)
                    .frame(width: 16)
                Text(Self.localizedToolName(for: step.toolName))
                    .font(Theme.Typography.callout)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                    .shimmer(active: step.status == .running)
                Spacer(minLength: Theme.Space.s)
                statusText
                Image(systemName: "chevron.right")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundStyle(.tertiary)
                    .rotationEffect(.degrees(isExpanded ? 90 : 0))
            }
            .padding(.horizontal, 10)
            .frame(minHeight: 30)
            .background(
                RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous)
                    .fill(hovering && !ambient.eInk ? Theme.Surface.hover : Color.primary.opacity(ambient.eInk ? 0 : 0.04))
            )
            .overlay {
                if ambient.eInk {
                    RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous)
                        .strokeBorder(Color.primary.opacity(0.7), lineWidth: 1)
                }
            }
            .contentShape(RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous))
        }
        .buttonStyle(.plain)
        .onHover { hovering = $0 }
        .animation(ambient.animation(Theme.Motion.hover), value: hovering)
        .accessibilityLabel("\(Self.localizedToolName(for: step.toolName))，\(statusLabel)")
        .accessibilityHint(isExpanded ? "收起详情" : "展开输入与输出")
    }

    @ViewBuilder
    private var statusNode: some View {
        Group {
            switch step.status {
            case .running:
                ProgressView()
                    .controlSize(.small)
                    .scaleEffect(0.7)
            case .success, .applied:
                Image(systemName: "checkmark.circle.fill")
                    .foregroundStyle(ambient.tint(Theme.success))
            case .failed:
                Image(systemName: "exclamationmark.circle.fill")
                    .foregroundStyle(ambient.tint(Theme.danger))
            case .pendingConfirmation:
                Image(systemName: "hourglass.circle.fill")
                    .foregroundStyle(ambient.tint(Theme.warning))
            case .cancelled:
                Image(systemName: "slash.circle.fill")
                    .foregroundStyle(.secondary)
            }
        }
        .font(.system(size: 16, weight: .medium))
        .frame(width: 18, height: 30)
    }

    private var statusLabel: String {
        switch step.status {
        case .running: return "执行中"
        case .success: return "已完成"
        case .applied: return "已应用"
        case .failed: return "失败"
        case .pendingConfirmation: return "待确认"
        case .cancelled: return "已取消"
        }
    }

    private var statusColor: Color {
        switch step.status {
        case .running: return ambient.accent
        case .success, .applied: return Theme.success
        case .failed: return Theme.danger
        case .pendingConfirmation: return Theme.warning
        case .cancelled: return .secondary
        }
    }

    private var statusText: some View {
        Text(statusLabel)
            .font(Theme.Typography.micro)
            .foregroundStyle(ambient.tint(statusColor))
    }

    // MARK: Expanded JSON

    private var expandedBody: some View {
        VStack(alignment: .leading, spacing: Theme.Space.m) {
            jsonSection(title: "输入", content: prettyJSON(step.inputJSON), fieldKey: "input")

            if let output = step.outputJSON, !output.isEmpty {
                jsonSection(title: "输出", content: prettyJSON(output), fieldKey: "output")
            }

            if let error = step.errorMessage, !error.isEmpty {
                jsonSection(title: "错误", content: error, fieldKey: "error", isError: true)
            }
        }
    }

    private func jsonSection(title: String, content: String, fieldKey: String, isError: Bool = false) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(title)
                    .font(Theme.Typography.micro)
                    .foregroundStyle(isError ? ambient.tint(Theme.danger) : Color.secondary)
                Spacer()
                Button {
                    let pb = NSPasteboard.general
                    pb.clearContents()
                    pb.setString(content, forType: .string)
                    copiedField = fieldKey
                    Task { @MainActor in
                        try? await Task.sleep(for: .seconds(1.5))
                        if copiedField == fieldKey { copiedField = nil }
                    }
                } label: {
                    Image(systemName: copiedField == fieldKey ? "checkmark" : "doc.on.doc")
                        .contentTransition(.symbolEffect(.replace))
                }
                .buttonStyle(ANActionButtonStyle(tint: copiedField == fieldKey ? Theme.success : .secondary))
                .help("复制\(title)")
                .accessibilityLabel("复制\(title)")
            }
            .padding(.leading, 2)

            ScrollView([.horizontal, .vertical], showsIndicators: false) {
                Text(content)
                    .font(.system(size: 12, design: .monospaced))
                    .lineSpacing(2)
                    .foregroundStyle(isError ? ambient.tint(Theme.danger) : Color.primary.opacity(0.85))
                    .textSelection(.enabled)
                    .padding(Theme.Space.m)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .frame(maxHeight: 168)
            .dsSurface(.inset, radius: Theme.Radius.chip + 2, hairline: ambient.eInk)
        }
    }

    private func prettyJSON(_ raw: String) -> String {
        guard let data = raw.data(using: .utf8),
              let obj = try? JSONSerialization.jsonObject(with: data),
              let pretty = try? JSONSerialization.data(withJSONObject: obj, options: [.prettyPrinted, .sortedKeys]),
              let string = String(data: pretty, encoding: .utf8)
        else {
            return raw
        }
        return string
    }
}
