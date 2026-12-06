import AppKit
import LaPlaceCore
import LaPlaceServices
import LaPlaceUI
import SwiftUI
import UniformTypeIdentifiers

// MARK: - Export sheet

/// Native macOS sheet for exporting book notes in all 5 formats:
/// Copy plain text, Markdown (with merge-chapters toggle), TXT, UTF-8 BOM CSV, and Anx Notes JSON v1.
public struct NotesExportSheet: View {
    @Bindable var appState: AppState
    public let book: Book
    public let notes: [BookNote]

    @Environment(\.dismiss) private var dismiss
    @State private var selectedFormat: NotesExportFormat
    @State private var previewText: String = ""
    @State private var errorMessage: String?
    @DSAmbient private var ambient

    public init(
        appState: AppState,
        book: Book,
        notes: [BookNote],
        initialFormat: NotesExportFormat = .markdown
    ) {
        self.appState = appState
        self.book = book
        self.notes = notes
        self._selectedFormat = State(initialValue: initialFormat)
    }

    private struct FormatInfo {
        let format: NotesExportFormat
        let title: String
        let caption: String
        let icon: String
    }

    private let formats: [FormatInfo] = [
        FormatInfo(format: .markdown, title: "Markdown", caption: ".md", icon: "doc.richtext"),
        FormatInfo(format: .txt, title: "TXT", caption: ".txt", icon: "doc.plaintext"),
        FormatInfo(format: .csv, title: "CSV", caption: "Excel", icon: "tablecells"),
        FormatInfo(format: .json, title: "JSON", caption: "可导入", icon: "curlybraces"),
        FormatInfo(format: .copy, title: "纯文本", caption: "仅复制", icon: "doc.on.doc"),
    ]

    private var lineCount: Int {
        previewText.isEmpty ? 0 : previewText.components(separatedBy: "\n").count
    }

    public var body: some View {
        VStack(spacing: 0) {
            // Header
            HStack(spacing: Theme.Space.m) {
                NotesSheetIcon(systemName: "square.and.arrow.up")
                VStack(alignment: .leading, spacing: 2) {
                    Text("导出笔记")
                        .font(Theme.Typography.title2)
                    Text("《\(book.title)》· \(notes.count) 条笔记")
                        .font(Theme.Typography.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
                Spacer()
                Button {
                    dismiss()
                } label: {
                    Image(systemName: "xmark")
                }
                .buttonStyle(ANActionButtonStyle())
                .help("关闭")
                .accessibilityLabel("关闭")
            }
            .padding(.horizontal, Theme.Space.xl)
            .padding(.top, Theme.Space.xl)
            .padding(.bottom, Theme.Space.l)

            VStack(alignment: .leading, spacing: Theme.Space.l) {
                // Format tiles
                HStack(spacing: Theme.Space.s + 2) {
                    ForEach(formats, id: \.format) { info in
                        formatTile(info)
                    }
                }

                if selectedFormat == .markdown || selectedFormat == .txt {
                    HStack {
                        Text("合并同一章节标题")
                            .font(Theme.Typography.calloutEmphasis)
                        Spacer()
                        Toggle(
                            "合并同一章节标题",
                            isOn: Binding(
                                get: { appState.reading.notesExportMergeChapters },
                                set: {
                                    appState.reading.notesExportMergeChapters = $0
                                    regeneratePreview()
                                }
                            )
                        )
                        .labelsHidden()
                        .toggleStyle(.switch)
                    }
                    .padding(.horizontal, Theme.Space.l)
                    .padding(.vertical, Theme.Space.m)
                    .background(optionBackground)
                }

                if let errorMessage {
                    Label(errorMessage, systemImage: "exclamationmark.triangle.fill")
                        .font(Theme.Typography.caption)
                        .foregroundStyle(ambient.tint(Theme.danger))
                }

                // Preview
                VStack(alignment: .leading, spacing: Theme.Space.s) {
                    HStack {
                        ANSectionLabel(text: "预览")
                        Spacer()
                        Text("\(lineCount) 行 · \(previewText.count) 字符")
                            .font(Theme.Typography.caption.monospacedDigit())
                            .foregroundStyle(.tertiary)
                            .contentTransition(.numericText())
                    }
                    ScrollView {
                        Text(previewText.isEmpty ? " " : previewText)
                            .font(.system(size: 12, design: .monospaced))
                            .lineSpacing(3)
                            .textSelection(.enabled)
                            .padding(Theme.Space.m + 2)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .frame(minHeight: 200)
                    .dsSurface(.inset, radius: Theme.Radius.control, hairline: true)
                }
                .frame(maxHeight: .infinity)
            }
            .padding(.horizontal, Theme.Space.xl)

            // Footer
            HStack(spacing: Theme.Space.m) {
                Button("关闭") { dismiss() }
                    .buttonStyle(.dsSecondary)
                    .keyboardShortcut(.cancelAction)
                Spacer()
                if selectedFormat != .copy {
                    Button {
                        copyToClipboard()
                    } label: {
                        Label("复制到剪贴板", systemImage: "doc.on.doc")
                    }
                    .buttonStyle(.dsSecondary)

                    Button {
                        saveToFile()
                    } label: {
                        Label("保存文件…", systemImage: "arrow.down.doc")
                    }
                    .buttonStyle(.dsPrimary)
                    .keyboardShortcut(.defaultAction)
                } else {
                    Button {
                        copyToClipboard()
                    } label: {
                        Label("复制到剪贴板", systemImage: "doc.on.doc")
                    }
                    .buttonStyle(.dsPrimary)
                    .keyboardShortcut(.defaultAction)
                }
            }
            .padding(.horizontal, Theme.Space.xl)
            .padding(.vertical, Theme.Space.l)
        }
        .frame(width: 660, height: 600)
        .dsCanvasBackground()
        .dsAppearance(eInk: appState.appearance.eInkMode, oled: appState.appearance.oledTrueDark, accent: appState.accentColor)
        .onAppear { regeneratePreview() }
        .onChange(of: selectedFormat) { _, _ in regeneratePreview() }
    }

    private var optionBackground: some View {
        RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
            .fill(ambient.eInk ? Color.clear : ambient.surface(.raised))
            .overlay(
                RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                    .strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
            )
    }

    private func formatTile(_ info: FormatInfo) -> some View {
        let selected = selectedFormat == info.format
        return Button {
            withAnimation(ambient.animation(Theme.Motion.snappy)) { selectedFormat = info.format }
        } label: {
            VStack(spacing: 6) {
                Image(systemName: info.icon)
                    .font(.system(size: 18, weight: .medium))
                    .foregroundStyle(selected ? ambient.accent : Color.secondary)
                    .frame(height: 24)
                Text(info.title)
                    .font(Theme.Typography.calloutEmphasis)
                    .foregroundStyle(.primary)
                Text(info.caption)
                    .font(Theme.Typography.micro)
                    .foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, Theme.Space.m)
            .background(
                RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                    .fill(ambient.eInk ? Color.clear : (selected ? ambient.accentSelectionFill : ambient.surface(.raised)))
            )
            .overlay(
                RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                    .strokeBorder(
                        selected ? ambient.accent.opacity(ambient.eInk ? 1 : 0.55) : ambient.hairline,
                        lineWidth: selected ? (ambient.eInk ? 2 : 1.5) : ambient.hairlineWidth
                    )
            )
            .contentShape(RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous))
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(info.title)，\(info.caption)")
        .accessibilityAddTraits(selected ? [.isSelected, .isButton] : .isButton)
    }

    private func regeneratePreview() {
        do {
            let output = try appState.notesExportImportService.exportNotes(
                book: book,
                notes: notes,
                format: selectedFormat,
                mergeChapters: appState.reading.notesExportMergeChapters
            )
            previewText = output.text
            errorMessage = nil
        } catch {
            previewText = ""
            errorMessage = error.localizedDescription
        }
    }

    private func copyToClipboard() {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(previewText, forType: .string)
        appState.showToast("已复制笔记内容到剪贴板", kind: .success)
    }

    private func saveToFile() {
        do {
            let output = try appState.notesExportImportService.exportNotes(
                book: book,
                notes: notes,
                format: selectedFormat,
                mergeChapters: appState.reading.notesExportMergeChapters
            )
            let panel = NSSavePanel()
            panel.nameFieldStringValue = output.suggestedFilename
            panel.canCreateDirectories = true
            switch selectedFormat {
            case .markdown: panel.allowedContentTypes = [UTType(filenameExtension: "md") ?? .plainText]
            case .txt, .copy: panel.allowedContentTypes = [.plainText]
            case .csv: panel.allowedContentTypes = [.commaSeparatedText]
            case .json: panel.allowedContentTypes = [.json]
            }

            if panel.runModal() == .OK, let dest = panel.url {
                try output.data.write(to: dest, options: .atomic)
                appState.showToast(
                    "已保存至 \(dest.lastPathComponent)",
                    kind: .success
                )
                dismiss()
            }
        } catch {
            errorMessage = error.localizedDescription
        }
    }
}

// MARK: - Shared sheet header icon

private struct NotesSheetIcon: View {
    let systemName: String
    var tint: Color? = nil
    var gradient: Bool = true

    @DSAmbient private var ambient

    var body: some View {
        let resolvedTint = ambient.resolveTint(tint)
        Image(systemName: systemName)
            .font(.system(size: 18, weight: .medium))
            .foregroundStyle(
                ambient.eInk
                    ? AnyShapeStyle(Color.primary)
                    : (gradient ? AnyShapeStyle(ambient.accentGradient) : AnyShapeStyle(resolvedTint))
            )
            .frame(width: 44, height: 44)
            .background(
                RoundedRectangle(cornerRadius: Theme.Radius.control + 2, style: .continuous)
                    .fill(ambient.eInk ? AnyShapeStyle(Color.clear) : (gradient ? AnyShapeStyle(ambient.accentWash) : AnyShapeStyle(resolvedTint.opacity(0.14))))
            )
            .overlay(
                RoundedRectangle(cornerRadius: Theme.Radius.control + 2, style: .continuous)
                    .strokeBorder(ambient.eInk ? Color.primary : resolvedTint.opacity(0.18), lineWidth: ambient.eInk ? 1.5 : 0.5)
            )
            .accessibilityHidden(true)
    }
}

// MARK: - Import confirmation

/// Holds a pending JSON notes import inspection requiring fuzzy-match or mismatch user confirmation.
public struct PendingNotesImportConfirmation: Identifiable {
    public let id = UUID()
    public let data: Data
    public let inspection: NotesImportInspection
    public let targetBook: Book
}

/// Warning/confirmation dialog for fuzzy title+author match or fingerprint mismatch during Notes JSON import.
public struct NotesImportConfirmationSheet: View {
    @Bindable var appState: AppState
    public let pending: PendingNotesImportConfirmation
    public let onCompleted: () -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var forceOverwriteOlder: Bool = false
    @State private var isImporting: Bool = false
    @State private var errorMessage: String?
    @DSAmbient private var ambient

    private var isFuzzy: Bool { pending.inspection.matchKind == .fuzzyTitleAuthor }

    private enum MatchState {
        case same, different, unknown

        var label: String {
            switch self {
            case .same: return "一致"
            case .different: return "不同"
            case .unknown: return "未知"
            }
        }
    }

    private func normalized(_ s: String) -> String {
        s.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    }

    private var titleState: MatchState {
        normalized(pending.inspection.payload.book.title) == normalized(pending.targetBook.title) ? .same : .different
    }

    private var authorState: MatchState {
        let a = normalized(pending.inspection.payload.book.author)
        let b = normalized(pending.targetBook.author)
        if a.isEmpty || b.isEmpty { return a == b ? .same : .unknown }
        return a == b ? .same : .different
    }

    private var md5State: MatchState {
        guard let incoming = pending.inspection.payload.book.fileMd5, !incoming.isEmpty,
              let local = pending.targetBook.fileMd5, !local.isEmpty
        else { return .unknown }
        return incoming.lowercased() == local.lowercased() ? .same : .different
    }

    private func shortMD5(_ md5: String?) -> String {
        guard let md5, !md5.isEmpty else { return "—" }
        return String(md5.prefix(8))
    }

    private var accent: Color { isFuzzy ? Theme.warning : Theme.danger }

    public var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.l) {
            // Header
            HStack(alignment: .top, spacing: Theme.Space.m) {
                NotesSheetIcon(
                    systemName: isFuzzy ? "exclamationmark.triangle.fill" : "xmark.shield.fill",
                    tint: accent,
                    gradient: false
                )
                VStack(alignment: .leading, spacing: 4) {
                    Text(isFuzzy ? "书名匹配但 MD5 不同" : "书籍指纹不匹配")
                        .font(Theme.Typography.title2)
                    Text(
                        isFuzzy
                            ? "导入文件的书名和作者一致，但文件哈希不同（可能是不同版本）。确认导入这 \(pending.inspection.noteCount) 条笔记吗？"
                            : "该笔记文件属于另一本书，建议取消导入，以免标注位置错位。"
                    )
                    .font(Theme.Typography.callout)
                    .foregroundStyle(.secondary)
                    .lineSpacing(3)
                    .fixedSize(horizontal: false, vertical: true)
                }
            }

            // Fingerprint comparison
            VStack(spacing: 0) {
                HStack(alignment: .top, spacing: Theme.Space.m) {
                    fingerprintColumn(
                        caption: "导入来源",
                        icon: "doc.badge.arrow.up",
                        title: pending.inspection.payload.book.title,
                        author: pending.inspection.payload.book.author
                    )
                    VStack {
                        Spacer(minLength: 0)
                        Image(systemName: md5State == .same ? "equal.circle.fill" : "arrow.left.arrow.right.circle.fill")
                            .font(.system(size: 18))
                            .foregroundStyle(ambient.tint(md5State == .same ? Theme.success : accent))
                        Spacer(minLength: 0)
                    }
                    .frame(width: 24)
                    fingerprintColumn(
                        caption: "当前书籍",
                        icon: "book.closed",
                        title: pending.targetBook.title,
                        author: pending.targetBook.author
                    )
                }
                .padding(Theme.Space.l)

                Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)

                VStack(spacing: Theme.Space.s) {
                    matchRow(label: "书名", state: titleState, detail: nil)
                    matchRow(label: "作者", state: authorState, detail: nil)
                    matchRow(
                        label: "文件指纹（MD5）",
                        state: md5State,
                        detail: "\(shortMD5(pending.inspection.payload.book.fileMd5)) / \(shortMD5(pending.targetBook.fileMd5))"
                    )
                    HStack {
                        Text("笔记数量")
                            .font(Theme.Typography.caption)
                            .foregroundStyle(.secondary)
                        Spacer()
                        Text("\(pending.inspection.noteCount) 条")
                            .font(Theme.Typography.numeric(13, weight: .semibold))
                    }
                }
                .padding(Theme.Space.l)
            }
            .dsSurface(.raised, radius: Theme.Radius.card)
            .dsShadow(Theme.Shadow.hairline)

            // Force overwrite
            HStack(spacing: Theme.Space.m) {
                Text("强制覆盖较新的本地同位置笔记")
                    .font(Theme.Typography.calloutEmphasis)
                Spacer()
                Toggle("强制覆盖较新的本地同位置笔记", isOn: $forceOverwriteOlder)
                    .labelsHidden()
                    .toggleStyle(.switch)
            }
            .padding(.horizontal, Theme.Space.l)
            .padding(.vertical, Theme.Space.m)
            .background(
                RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                    .fill(ambient.eInk ? Color.clear : ambient.surface(.inset))
            )
            .overlay {
                if ambient.eInk {
                    RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous).strokeBorder(Color.primary.opacity(0.6), lineWidth: 1)
                }
            }

            if let errorMessage {
                Label(errorMessage, systemImage: "exclamationmark.triangle.fill")
                    .font(Theme.Typography.caption)
                    .foregroundStyle(ambient.tint(Theme.danger))
            }

            HStack(spacing: Theme.Space.m) {
                Button("取消") {
                    dismiss()
                }
                .buttonStyle(.dsSecondary)
                .keyboardShortcut(.cancelAction)

                Spacer()

                if isFuzzy {
                    Button {
                        Task { await performImport() }
                    } label: {
                        HStack(spacing: 6) {
                            if isImporting {
                                ProgressView().controlSize(.small).scaleEffect(0.75).frame(width: 14, height: 14)
                            }
                            Text(isImporting ? "正在导入…" : "确认导入")
                        }
                    }
                    .buttonStyle(.dsPrimary)
                    .keyboardShortcut(.defaultAction)
                    .disabled(isImporting)
                } else {
                    Button(role: .destructive) {
                        Task { await performImport() }
                    } label: {
                        HStack(spacing: 6) {
                            if isImporting {
                                ProgressView().controlSize(.small).scaleEffect(0.75).frame(width: 14, height: 14)
                            }
                            Text(isImporting ? "正在导入…" : "仍强制导入")
                        }
                    }
                    .buttonStyle(.dsSecondary(destructive: true))
                    .disabled(isImporting)
                }
            }
        }
        .padding(Theme.Space.xl)
        .frame(width: 520)
        .dsCanvasBackground()
        .dsAppearance(eInk: appState.appearance.eInkMode, oled: appState.appearance.oledTrueDark, accent: appState.accentColor)
    }

    private func fingerprintColumn(caption: String, icon: String, title: String, author: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 5) {
                Image(systemName: icon)
                    .font(.system(size: 11, weight: .medium))
                Text(caption)
                    .font(Theme.Typography.micro)
            }
            .foregroundStyle(.secondary)
            Text(title)
                .font(Theme.Typography.serif(14, weight: .semibold))
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
            Text(author.isEmpty ? "作者未知" : author)
                .font(Theme.Typography.caption)
                .foregroundStyle(.secondary)
                .lineLimit(1)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func matchRow(label: String, state: MatchState, detail: String?) -> some View {
        HStack(spacing: Theme.Space.s) {
            Text(label)
                .font(Theme.Typography.caption)
                .foregroundStyle(.secondary)
            Spacer()
            if let detail {
                Text(detail)
                    .font(.system(size: 12, design: .monospaced))
                    .foregroundStyle(.tertiary)
            }
            StatusBadge(
                state.label,
                status: state == .same ? .success : (state == .different ? .error : .warning),
                showsIcon: true
            )
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(label)：\(state.label)")
    }

    private func performImport() async {
        isImporting = true
        defer { isImporting = false }
        do {
            let summary = try await appState.notesExportImportService.importNotesJSON(
                data: pending.data,
                targetBook: pending.targetBook,
                noteRepository: appState.noteRepo,
                allowFuzzyMatch: true,
                allowMismatchOverride: !isFuzzy,
                forceOverwrite: forceOverwriteOlder
            )
            await appState.refreshNoteCountsAndReadingTimes()
            appState.showToast(
                "已导入 \(summary.importedCount) 条笔记（更新 \(summary.updatedCount)，跳过旧版 \(summary.skippedOlderCount)）",
                kind: .success
            )
            onCompleted()
            dismiss()
        } catch {
            errorMessage = error.localizedDescription
        }
    }
}
