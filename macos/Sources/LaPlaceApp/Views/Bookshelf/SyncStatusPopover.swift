import LaPlaceCore
import LaPlaceUI
import SwiftUI

/// Sync popover: WebDAV status, Local / Both / Remote proportion bar,
/// Download-All remote books, and Sync-Now trigger.
public struct SyncStatusPopover: View {
    @Bindable var appState: AppState
    @Environment(\.dismiss) private var dismiss
    @DSAmbient private var ambient
    @State private var isDownloadingAll: Bool = false
    @State private var downloadProgressText: String = ""

    private var counts: (both: Int, localOnly: Int, remoteOnly: Int, total: Int) {
        var both = 0
        var local = 0
        var remote = 0
        for book in appState.books {
            switch appState.bookSyncStatuses[book.id] ?? .localOnly {
            case .both: both += 1
            case .localOnly, .uploading: local += 1
            case .remoteOnly, .downloading: remote += 1
            case .nonExistent: break
            }
        }
        return (both, local, remote, max(1, both + local + remote))
    }

    private var libraryStorageSummary: String {
        let totalSize = appState.books.reduce(Int64(0)) { $0 + max(0, $1.fileSize) }
        return "\(appState.books.count) 本 · \(UIFormatters.formatByteCount(totalSize))"
    }

    private var statusBadge: (text: String, status: DSStatus) {
        if !appState.syncPrefs.webDAV.enabled { return ("未启用", .neutral) }
        if appState.syncSnapshot.isSyncing { return ("同步中", .info) }
        if appState.syncSnapshot.phase == .conflict { return ("同步冲突", .warning) }
        if let err = appState.syncSnapshot.errorMessage, !err.isEmpty { return ("同步失败", .error) }
        return ("已连接", .success)
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.l) {
            HStack(spacing: Theme.Space.m) {
                IconTile(
                    appState.syncPrefs.webDAV.enabled ? "icloud.fill" : "icloud.slash",
                    tint: appState.syncPrefs.webDAV.enabled ? ambient.accent : Color.secondary,
                    size: 36
                )
                VStack(alignment: .leading, spacing: 2) {
                    Text("WebDAV 云同步")
                        .dsHeadline()
                    StatusBadge(statusBadge.text, status: statusBadge.status)
                }
                Spacer()
                if appState.syncSnapshot.isSyncing {
                    ProgressView()
                        .controlSize(.small)
                }
            }

            if !appState.syncPrefs.webDAV.enabled {
                VStack(alignment: .leading, spacing: Theme.Space.m) {
                    HStack {
                        Text("本机书库")
                            .font(Theme.Typography.caption)
                            .foregroundStyle(.secondary)
                        Spacer()
                        Text(libraryStorageSummary)
                            .font(Theme.Typography.numeric(12, weight: .medium))
                            .foregroundStyle(.primary)
                    }
                    Text("尚未启用 WebDAV 同步")
                        .font(Theme.Typography.callout)
                        .foregroundStyle(.secondary)
                    Button {
                        dismiss()
                        appState.openSettings(pane: .sync)
                    } label: {
                        Label("打开设置", systemImage: "gearshape")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.dsSecondary)
                }
            } else {
                statusBlock
                distributionBlock

                if isDownloadingAll {
                    HStack(spacing: Theme.Space.s) {
                        ProgressView().controlSize(.small)
                        Text(downloadProgressText)
                            .font(Theme.Typography.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(2)
                    }
                }

                VStack(spacing: Theme.Space.s) {
                    Button {
                        Task { await appState.triggerSync(direction: .both, trigger: .manual) }
                    } label: {
                        Label("立即同步", systemImage: "arrow.triangle.2.circlepath")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.dsPrimary)
                    .disabled(appState.syncSnapshot.isSyncing)

                    HStack(spacing: Theme.Space.s) {
                        Button {
                            Task { await appState.triggerSync(direction: .upload, trigger: .manual) }
                        } label: {
                            Label("仅上传", systemImage: "icloud.and.arrow.up")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.dsSecondary(compact: true))
                        .disabled(appState.syncSnapshot.isSyncing)

                        Button {
                            Task { await appState.triggerSync(direction: .download, trigger: .manual) }
                        } label: {
                            Label("仅下载", systemImage: "icloud.and.arrow.down")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.dsSecondary(compact: true))
                        .disabled(appState.syncSnapshot.isSyncing)
                    }

                    if counts.remoteOnly > 0 {
                        Button {
                            Task { await downloadAllRemoteBooks() }
                        } label: {
                            Label("下载全部云端书籍（\(counts.remoteOnly)）", systemImage: "icloud.and.arrow.down")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.dsSecondary)
                        .disabled(isDownloadingAll || appState.syncSnapshot.isSyncing)
                    }
                }
            }
        }
        .padding(Theme.Space.l)
        .frame(width: 320)
        .task {
            if appState.syncPrefs.webDAV.enabled {
                await appState.refreshSyncStatuses(checkRemote: true)
            }
        }
    }

    @ViewBuilder
    private var statusBlock: some View {
        if appState.syncSnapshot.isSyncing {
            VStack(alignment: .leading, spacing: Theme.Space.s) {
                ProgressCapsule(progress: appState.syncSnapshot.progress, height: 6)
                Text(appState.syncSnapshot.message)
                    .font(Theme.Typography.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
            }
        } else if let err = appState.syncSnapshot.errorMessage, !err.isEmpty {
            HStack(alignment: .top, spacing: Theme.Space.s) {
                Image(systemName: "exclamationmark.triangle.fill")
                    .foregroundStyle(ambient.tint(Theme.danger))
                Text(err)
                    .font(Theme.Typography.caption)
                    .foregroundStyle(.primary)
                    .textSelection(.enabled)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(Theme.Space.m)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                    .fill(ambient.tintFill(Theme.danger, 0.12))
            )
        } else {
            HStack {
                Text("上次同步")
                    .font(Theme.Typography.caption)
                    .foregroundStyle(.secondary)
                Spacer()
                Text(UIFormatters.formatDate(appState.syncPrefs.lastSyncDate ?? appState.syncSnapshot.lastSyncTime, includeTime: true))
                    .font(Theme.Typography.caption)
                    .monospacedDigit()
            }
        }
    }

    private var distributionBlock: some View {
        let c = counts
        let total = CGFloat(c.total)
        return VStack(alignment: .leading, spacing: Theme.Space.s) {
            HStack {
                Text("书库存储分布")
                    .font(Theme.Typography.captionEmphasis)
                    .foregroundStyle(.secondary)
                Spacer()
                Text(libraryStorageSummary)
                    .font(Theme.Typography.numeric(11, weight: .medium))
                    .foregroundStyle(.secondary)
            }

            GeometryReader { geo in
                HStack(spacing: 3) {
                    if c.both > 0 {
                        Capsule(style: .continuous)
                            .fill(ambient.tint(Theme.success))
                            .frame(width: max(6, geo.size.width * CGFloat(c.both) / total))
                    }
                    if c.localOnly > 0 {
                        Capsule(style: .continuous)
                            .fill(ambient.eInk ? Color.primary.opacity(0.5) : Theme.info)
                            .frame(width: max(6, geo.size.width * CGFloat(c.localOnly) / total))
                    }
                    if c.remoteOnly > 0 {
                        Capsule(style: .continuous)
                            .fill(ambient.eInk ? Color.primary.opacity(0.25) : Theme.warning)
                            .frame(width: max(6, geo.size.width * CGFloat(c.remoteOnly) / total))
                    }
                }
            }
            .frame(height: 8)
            .background(Capsule(style: .continuous).fill(Color.primary.opacity(0.06)))
            .clipShape(Capsule(style: .continuous))

            HStack(spacing: Theme.Space.m) {
                legendDot(color: ambient.tint(Theme.success), text: "已同步 \(c.both)")
                legendDot(color: ambient.eInk ? Color.primary.opacity(0.5) : Theme.info, text: "仅本地 \(c.localOnly)")
                legendDot(color: ambient.eInk ? Color.primary.opacity(0.25) : Theme.warning, text: "仅云端 \(c.remoteOnly)")
            }
        }
    }

    private func legendDot(color: Color, text: String) -> some View {
        HStack(spacing: 4) {
            Circle().fill(color).frame(width: 7, height: 7)
            Text(text)
                .font(Theme.Typography.micro)
                .foregroundStyle(.secondary)
                .monospacedDigit()
        }
    }

    private func downloadAllRemoteBooks() async {
        let remoteBooks = appState.books.filter { appState.bookSyncStatuses[$0.id] == .remoteOnly }
        guard !remoteBooks.isEmpty else { return }
        isDownloadingAll = true
        defer { isDownloadingAll = false }

        var succeeded = 0
        for (idx, book) in remoteBooks.enumerated() {
            downloadProgressText = "正在下载 (\(idx + 1)/\(remoteBooks.count))：\(book.title)"
            if (try? await appState.syncCoordinator.downloadBookOnDemand(book, config: appState.syncPrefs.webDAV)) != nil {
                succeeded += 1
            }
        }
        await appState.refreshSyncStatuses(checkRemote: true)
        appState.showToast(
            "已下载 \(succeeded) 本云端书籍",
            kind: .success
        )
    }
}

/// Small corner overlay badge representing a book's local/cloud sync status.
public struct BookSyncBadgeView: View {
    public let status: BookSyncStatus
    public let eInkMode: Bool

    @DSAmbient private var ambient

    public init(status: BookSyncStatus, eInkMode: Bool) {
        self.status = status
        self.eInkMode = eInkMode
    }

    public var body: some View {
        Group {
            switch status {
            case .remoteOnly:
                badge(icon: "icloud.and.arrow.down", tint: Theme.warning, label: "仅在云端")
            case .downloading:
                ProgressView()
                    .controlSize(.mini)
                    .frame(width: 22, height: 22)
                    .dsGlass(in: Circle())
                    .accessibilityLabel("正在下载")
            case .uploading:
                badge(icon: "icloud.and.arrow.up", tint: Theme.info, label: "正在上传")
            case .both:
                badge(icon: "checkmark.icloud.fill", tint: Theme.success, label: "已同步")
            case .localOnly:
                EmptyView()
            case .nonExistent:
                badge(icon: "exclamationmark.triangle.fill", tint: Theme.danger, label: "文件缺失")
            }
        }
    }

    private func badge(icon: String, tint: Color, label: String) -> some View {
        Image(systemName: icon)
            .font(.system(size: 11, weight: .semibold))
            .symbolRenderingMode(.hierarchical)
            .foregroundStyle(eInkMode || ambient.eInk ? Color.primary : tint)
            .frame(width: 22, height: 22)
            .dsGlass(in: Circle())
            .help(label)
            .accessibilityLabel(label)
    }
}
