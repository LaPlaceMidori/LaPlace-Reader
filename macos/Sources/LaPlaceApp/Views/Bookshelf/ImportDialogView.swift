import LaPlaceCore
import LaPlaceServices
import LaPlaceUI
import SwiftUI

/// Pre-import inspection & progress sheet displaying streaming MD5 duplicate status,
/// skip-duplicates toggle, target folder picker, and real-time batch import progress.
public struct ImportDialogView: View {
    @Bindable var appState: AppState
    public let urls: [URL]

    @Environment(\.dismiss) private var dismiss
    @DSAmbient private var ambient

    @State private var candidates: [BookImportCandidate] = []
    @State private var isInspecting: Bool = true
    @State private var skipDuplicates: Bool = true
    @State private var targetGroupId: Int64 = 0
    @State private var isImporting: Bool = false
    @State private var progressCompleted: Int = 0
    @State private var progressTotal: Int = 0
    @State private var currentFilename: String = ""
    @State private var report: BookImportReport? = nil

    public init(appState: AppState, urls: [URL]) {
        self.appState = appState
        self.urls = urls
    }

    private var duplicateCount: Int {
        candidates.filter(\.isDuplicate).count
    }

    private var unsupportedCount: Int {
        candidates.filter { !$0.isSupported }.count
    }

    private var importableCount: Int {
        candidates.filter { $0.isSupported && (!skipDuplicates || !$0.isDuplicate) }.count
    }

    private var activeGroups: [BookGroup] {
        appState.groups
            .filter { $0.id != 0 && !$0.isDeleted }
            .sorted { UIFormatters.pinyinSortKey($0.name) < UIFormatters.pinyinSortKey($1.name) }
    }

    public var body: some View {
        VStack(spacing: 0) {
            headerView
                .padding(.horizontal, Theme.Space.xl)
                .padding(.top, Theme.Space.xl)
                .padding(.bottom, Theme.Space.l)

            Rectangle()
                .fill(ambient.hairline)
                .frame(height: ambient.hairlineWidth)

            if isInspecting {
                inspectingView
            } else {
                contentBody
            }

            Rectangle()
                .fill(ambient.hairline)
                .frame(height: ambient.hairlineWidth)

            footerView
                .padding(.horizontal, Theme.Space.xl)
                .padding(.vertical, Theme.Space.l)
        }
        .background(ambient.surface(.canvas))
        .frame(width: 640, height: 520)
        .task {
            targetGroupId = appState.activeGroupId
            candidates = await appState.bookImportService.inspectFiles(at: urls)
            isInspecting = false
        }
    }

    // MARK: - Header

    private var headerView: some View {
        HStack(spacing: Theme.Space.m) {
            IconTile("square.and.arrow.down.on.square", tint: ambient.accent, size: 42)

            VStack(alignment: .leading, spacing: 2) {
                Text("导入电子书")
                    .dsTitle2()
                Text(headerSubtitle)
                    .font(Theme.Typography.callout)
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
            }

            Spacer()

            if !isInspecting {
                HStack(spacing: Theme.Space.s) {
                    if importableCount > 0 {
                        StatusBadge("可导入 \(importableCount)", status: .success)
                    }
                    if duplicateCount > 0 {
                        StatusBadge("重复 \(duplicateCount)", status: .warning)
                    }
                    if unsupportedCount > 0 {
                        StatusBadge("不支持 \(unsupportedCount)", status: .error)
                    }
                }
            }
        }
    }

    private var headerSubtitle: String {
        if isInspecting {
            return "正在检查 \(urls.count) 个文件…"
        }
        if let report {
            return "已处理 \(urls.count) 个文件 · 成功 \(report.importedBooks.count) 本"
        }
        return "共选择 \(urls.count) 个文件，支持 EPUB、PDF、TXT、FB2、MOBI、AZW3、CBZ"
    }

    // MARK: - Inspecting State

    private var inspectingView: some View {
        VStack(spacing: Theme.Space.l) {
            VStack(spacing: Theme.Space.s) {
                ForEach(0..<min(max(urls.count, 3), 5), id: \.self) { _ in
                    HStack(spacing: Theme.Space.m) {
                        SkeletonBlock(height: 36, radius: Theme.Radius.chip).frame(width: 36)
                        VStack(alignment: .leading, spacing: 6) {
                            SkeletonBlock(height: 13, radius: 5).frame(width: 240)
                            SkeletonBlock(height: 11, radius: 5).frame(width: 140)
                        }
                        Spacer()
                        SkeletonBlock(height: 22, radius: 11).frame(width: 64)
                    }
                    .padding(.horizontal, Theme.Space.m)
                    .padding(.vertical, Theme.Space.s)
                    .dsSurface(.raised, radius: Theme.Radius.control)
                }
            }

            HStack(spacing: Theme.Space.s) {
                ProgressView()
                    .controlSize(.small)
                Text("正在计算文件 MD5 并检测重复书籍…")
                    .font(Theme.Typography.callout)
                    .foregroundStyle(.secondary)
            }
        }
        .padding(Theme.Space.xl)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    // MARK: - Main Content

    private var contentBody: some View {
        VStack(alignment: .leading, spacing: Theme.Space.m) {
            // Options Card
            SoftCard(radius: Theme.Radius.card, padding: Theme.Space.m, level: .raised, shadow: Theme.Shadow.hairline) {
                HStack(spacing: Theme.Space.l) {
                    Toggle(isOn: $skipDuplicates) {
                        VStack(alignment: .leading, spacing: 1) {
                            Text("跳过重复书籍")
                                .font(Theme.Typography.calloutEmphasis)
                            Text(duplicateCount > 0 ? "已检测到 \(duplicateCount) 本书库中已存在" : "未发现重复文件")
                                .font(Theme.Typography.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                    .toggleStyle(.switch)
                    .controlSize(.small)
                    .disabled(isImporting || report != nil)

                    Spacer(minLength: Theme.Space.s)

                    HStack(spacing: Theme.Space.s) {
                        Text("导入至")
                            .font(Theme.Typography.captionEmphasis)
                            .foregroundStyle(.secondary)

                        Picker("导入至分组", selection: $targetGroupId) {
                            Text("书架根目录").tag(Int64(0))
                            ForEach(activeGroups) { grp in
                                Text(grp.name).tag(grp.id)
                            }
                        }
                        .labelsHidden()
                        .frame(width: 170)
                        .disabled(isImporting || report != nil)
                    }
                }
            }

            // Candidate list (clean layered rows, no stock List dividers)
            ScrollView {
                LazyVStack(spacing: Theme.Space.s) {
                    ForEach(candidates) { item in
                        candidateRow(item)
                    }
                }
                .padding(Theme.Space.xs)
            }
            .background(
                RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous)
                    .fill(ambient.surface(.inset))
            )
            .overlay(
                RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous)
                    .strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
            )

            if isImporting {
                SoftCard(radius: Theme.Radius.control, padding: Theme.Space.m, level: .raised, shadow: nil) {
                    VStack(alignment: .leading, spacing: Theme.Space.s) {
                        HStack {
                            Text("正在导入：\(currentFilename)")
                                .font(Theme.Typography.captionEmphasis)
                                .lineLimit(1)
                            Spacer()
                            Text("\(progressCompleted) / \(max(1, progressTotal))")
                                .font(Theme.Typography.numeric(12, weight: .semibold))
                                .foregroundStyle(.secondary)
                        }
                        ProgressCapsule(
                            progress: Double(progressCompleted) / Double(max(1, progressTotal)),
                            height: 6
                        )
                    }
                }
            }

            if let report {
                reportBanner(report)
            }
        }
        .padding(.horizontal, Theme.Space.xl)
        .padding(.vertical, Theme.Space.l)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private func candidateRow(_ item: BookImportCandidate) -> some View {
        let willSkip = item.isDuplicate && skipDuplicates
        let tint = colorForCandidate(item)

        return HStack(spacing: Theme.Space.m) {
            IconTile(iconForCandidate(item), tint: tint, size: 34)

            VStack(alignment: .leading, spacing: 3) {
                Text(item.fileName)
                    .font(Theme.Typography.calloutEmphasis)
                    .lineLimit(1)
                    .foregroundStyle(willSkip ? .secondary : .primary)

                HStack(spacing: Theme.Space.s) {
                    if let fmt = item.format {
                        TintedChip(fmt.displayName, compact: true)
                    }
                    Text(UIFormatters.formatByteCount(item.fileSize))
                        .font(Theme.Typography.micro)
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                    if let md5 = item.md5 {
                        Text("MD5 \(md5.prefix(8))…")
                            .font(.system(size: 11, design: .monospaced))
                            .foregroundStyle(.tertiary)
                    }
                }
            }

            Spacer(minLength: Theme.Space.s)

            if let err = item.errorMessage {
                StatusBadge(err, status: .error, showsIcon: true)
                    .help(err)
            } else if let dup = item.existingDuplicate {
                StatusBadge(willSkip ? "将跳过 · \(dup.title)" : "重复 · \(dup.title)", status: .warning, showsIcon: true)
                    .lineLimit(1)
                    .help("与书库中《\(dup.title)》重复")
            } else {
                StatusBadge("可导入", status: .success, showsIcon: true)
            }
        }
        .padding(.horizontal, Theme.Space.m)
        .padding(.vertical, Theme.Space.s + 2)
        .background(
            RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                .fill(ambient.surface(.raised))
        )
        .overlay(
            RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                .strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
        )
        .opacity(willSkip || !item.isSupported ? 0.65 : 1)
    }

    private func reportBanner(_ report: BookImportReport) -> some View {
        let allGood = report.failures.isEmpty
        let tint = allGood ? Theme.success : Theme.warning

        return SoftCard(radius: Theme.Radius.control, padding: Theme.Space.m, level: .raised, shadow: nil, tint: tint) {
            HStack(spacing: Theme.Space.m) {
                IconTile(allGood ? "checkmark.circle.fill" : "exclamationmark.triangle.fill", tint: tint, size: 32)
                VStack(alignment: .leading, spacing: 2) {
                    Text(allGood ? "导入已完成" : "导入完成（部分文件失败）")
                        .font(Theme.Typography.calloutEmphasis)
                    Text("成功 \(report.importedBooks.count) 本 · 跳过重复 \(report.skippedDuplicates.count) 本 · 失败 \(report.failures.count) 本")
                        .font(Theme.Typography.caption)
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                }
                Spacer()
            }
        }
    }

    // MARK: - Footer

    private var footerView: some View {
        HStack {
            if report != nil {
                Spacer()
                Button("完成") {
                    appState.showImportDialog = false
                    dismiss()
                }
                .buttonStyle(.dsPrimary)
                .keyboardShortcut(.defaultAction)
            } else {
                Button("取消") {
                    appState.showImportDialog = false
                    dismiss()
                }
                .buttonStyle(.dsSecondary)
                .disabled(isImporting)
                .keyboardShortcut(.cancelAction)

                Spacer()

                Button {
                    Task { await runImport() }
                } label: {
                    if isImporting {
                        HStack(spacing: Theme.Space.s) {
                            ProgressView().controlSize(.small)
                            Text("导入中…")
                        }
                    } else {
                        Label("开始导入 (\(importableCount))", systemImage: "square.and.arrow.down")
                    }
                }
                .buttonStyle(.dsPrimary)
                .keyboardShortcut(.defaultAction)
                .disabled(isInspecting || isImporting || importableCount == 0)
            }
        }
    }

    private func iconForCandidate(_ item: BookImportCandidate) -> String {
        if item.errorMessage != nil { return "xmark.octagon.fill" }
        if item.isDuplicate { return "doc.on.doc.fill" }
        return "book.closed.fill"
    }

    private func colorForCandidate(_ item: BookImportCandidate) -> Color {
        if item.errorMessage != nil { return Theme.danger }
        if item.isDuplicate { return Theme.warning }
        return ambient.accent
    }

    private func runImport() async {
        let supportedURLs = candidates
            .filter { $0.isSupported }
            .map(\.sourceURL)
        guard !supportedURLs.isEmpty else { return }

        isImporting = true
        progressCompleted = 0
        progressTotal = supportedURLs.count
        currentFilename = ""

        let result = await appState.bookImportService.importBooks(
            from: supportedURLs,
            skipDuplicates: skipDuplicates,
            targetGroupId: targetGroupId
        ) { done, total, name in
            Task { @MainActor in
                self.progressCompleted = done
                self.progressTotal = total
                self.currentFilename = name
            }
        }

        report = result
        isImporting = false
        await appState.refreshAll()
        if !result.importedBooks.isEmpty {
            appState.showToast(
                "成功导入 \(result.importedBooks.count) 本书籍",
                kind: .success
            )
        }
    }
}
