import AppKit
import LaPlaceCore
import SwiftUI
import UniformTypeIdentifiers

// MARK: - Pane 3: Sync & Backup

public struct SyncAndBackupSettingsPane: View {
    @Bindable var appState: AppState

    @State private var webdavPassword: String = ""
    @State private var isTestingWebDAV: Bool = false
    @State private var testStatusMessage: String?
    @State private var testSucceeded: Bool = false

    @State private var snapshots: [URL] = []
    @State private var includeSecretsInZip: Bool = false
    @State private var isBusyBackup: Bool = false
    @State private var legacyMigrationReport: AnxMigrationReport? = nil

    private var webDAVURLEmpty: Bool {
        appState.syncPrefs.webDAV.url.trimmingCharacters(in: .whitespaces).isEmpty
    }

    private var syncStatusPill: some View {
        let snap = appState.syncSnapshot
        if snap.isSyncing {
            return SettingsStatusPill(text: "同步中…", kind: .info, systemImage: "arrow.triangle.2.circlepath")
        }
        if snap.phase == .conflict {
            return SettingsStatusPill(text: "同步冲突", kind: .warning, systemImage: "exclamationmark.triangle.fill")
        }
        if snap.errorMessage != nil {
            return SettingsStatusPill(text: "同步出错", kind: .failure, systemImage: "exclamationmark.triangle.fill")
        }
        if !appState.syncPrefs.webDAV.enabled {
            return SettingsStatusPill(text: "未启用", kind: .neutral, systemImage: "pause.circle")
        }
        return SettingsStatusPill(text: "已启用", kind: .success, systemImage: "checkmark.circle.fill")
    }

    private var lastSyncText: String {
        guard let date = appState.syncSnapshot.lastSyncTime ?? appState.syncPrefs.lastSyncDate else { return "尚未同步" }
        return date.formatted(date: .abbreviated, time: .shortened)
    }

    private func snapshotDate(_ url: URL) -> String {
        let date = (try? url.resourceValues(forKeys: [.creationDateKey]).creationDate) ?? nil
        return date?.formatted(date: .abbreviated, time: .shortened) ?? "—"
    }

    private func snapshotSize(_ url: URL) -> String {
        let size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
        return UIFormatters.formatByteCount(Int64(size))
    }

    public var body: some View {
        SettingsForm {
            Section {
                Toggle(isOn: Binding(
                    get: { appState.syncPrefs.webDAV.enabled },
                    set: { appState.syncPrefs.webDAV.enabled = $0 }
                )) {
                    SettingsLabel(title: "启用 WebDAV 同步", systemImage: "icloud.and.arrow.up", isSelected: appState.syncPrefs.webDAV.enabled)
                }
                LabeledContent("状态") {
                    HStack(spacing: 8) {
                        syncStatusPill
                        Text("上次同步：\(lastSyncText)")
                            .font(.system(size: 11))
                            .foregroundStyle(.secondary)
                    }
                }
                if appState.syncSnapshot.phase == .failed,
                   let syncErr = appState.syncSnapshot.errorMessage,
                   !syncErr.isEmpty {
                    SettingsResultCard(state: .failure(syncErr))
                }
            } header: {
                Text("云同步")
            }

            Section {
                TextField("服务器地址", text: Binding(
                    get: { appState.syncPrefs.webDAV.url },
                    set: { appState.syncPrefs.webDAV.url = $0 }
                ), prompt: Text("https://dav.jianguoyun.com/dav/"))
                TextField("用户名", text: Binding(
                    get: { appState.syncPrefs.webDAV.username },
                    set: { appState.syncPrefs.webDAV.username = $0 }
                ), prompt: Text("账号"))
                SecureField("密码", text: $webdavPassword, prompt: Text("安全存储于钥匙串"))
                    .onChange(of: webdavPassword) { _, newVal in
                        savePasswordToKeychain(newVal)
                    }
                TextField("远端目录名", text: Binding(
                    get: { appState.syncPrefs.webDAV.remoteBasePath },
                    set: { appState.syncPrefs.webDAV.remoteBasePath = $0 }
                ), prompt: Text("anx（留空直接使用服务器地址）"))

                if !webDAVURLEmpty {
                    Text("实际同步地址：\(appState.syncPrefs.webDAV.resolvedDatabaseURLString)")
                        .font(.system(size: 11, design: .monospaced))
                        .foregroundStyle(.secondary)
                        .textSelection(.enabled)
                        .fixedSize(horizontal: false, vertical: true)
                }

                if let status = testStatusMessage {
                    SettingsResultCard(state: testSucceeded ? .success(status) : .failure(status))
                }

                LabeledContent {
                    HStack(spacing: 8) {
                        Button {
                            Task { await testWebDAV() }
                        } label: {
                            if isTestingWebDAV {
                                ProgressView().controlSize(.small)
                            } else {
                                Label("测试连接", systemImage: "checkmark.shield")
                            }
                        }
                        .buttonStyle(.dsSecondary(compact: true))
                        .disabled(isTestingWebDAV || webDAVURLEmpty)

                        Button {
                            Task {
                                await appState.triggerSync(
                                    direction: .both,
                                    trigger: .manual,
                                    passwordOverride: webdavPassword.isEmpty ? nil : webdavPassword
                                )
                            }
                        } label: {
                            Label("立即同步", systemImage: "arrow.triangle.2.circlepath")
                        }
                        .buttonStyle(.dsPrimary(compact: true))
                        .disabled(appState.syncSnapshot.isSyncing || webDAVURLEmpty)

                        Button {
                            Task {
                                await appState.triggerSync(
                                    direction: .upload,
                                    trigger: .manual,
                                    passwordOverride: webdavPassword.isEmpty ? nil : webdavPassword
                                )
                            }
                        } label: {
                            Label("仅上传", systemImage: "icloud.and.arrow.up")
                        }
                        .buttonStyle(.dsSecondary(compact: true))
                        .disabled(appState.syncSnapshot.isSyncing || webDAVURLEmpty)

                        Button {
                            Task {
                                await appState.triggerSync(
                                    direction: .download,
                                    trigger: .manual,
                                    passwordOverride: webdavPassword.isEmpty ? nil : webdavPassword
                                )
                            }
                        } label: {
                            Label("仅下载", systemImage: "icloud.and.arrow.down")
                        }
                        .buttonStyle(.dsSecondary(compact: true))
                        .disabled(appState.syncSnapshot.isSyncing || webDAVURLEmpty)
                    }
                } label: { EmptyView() }
            } header: {
                Text("服务器")
            }

            Section {
                Toggle("自动同步", isOn: Binding(
                    get: { appState.syncPrefs.autoSync },
                    set: { appState.syncPrefs.autoSync = $0 }
                ))
                Toggle("启动时同步", isOn: Binding(
                    get: { appState.syncPrefs.syncOnLaunch },
                    set: { appState.syncPrefs.syncOnLaunch = $0 }
                ))
                Toggle("切出应用时同步", isOn: Binding(
                    get: { appState.syncPrefs.syncOnBackground },
                    set: { appState.syncPrefs.syncOnBackground = $0 }
                ))
                Toggle("同步完成后提示", isOn: Binding(
                    get: { appState.syncPrefs.showSyncCompletedToast },
                    set: { appState.syncPrefs.showSyncCompletedToast = $0 }
                ))
            } header: {
                Text("同步时机")
            }

            Section {
                if snapshots.isEmpty {
                    HStack(spacing: 10) {
                        Image(systemName: "externaldrive.badge.questionmark")
                            .font(.system(size: 18, weight: .medium))
                            .foregroundStyle(.secondary)
                        Text("暂无本地数据库快照")
                            .foregroundStyle(.secondary)
                    }
                    .padding(.vertical, 4)
                } else {
                    ForEach(snapshots, id: \.path) { snapURL in
                        HStack(spacing: 12) {
                            SettingsIconTile(systemImage: "cylinder.split.1x2", size: 28)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(snapshotDate(snapURL))
                                Text("\(snapshotSize(snapURL)) · \(snapURL.lastPathComponent)")
                                    .font(.system(size: 11, design: .monospaced))
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                                    .truncationMode(.middle)
                            }
                            Spacer()
                            Button("恢复") {
                                Task { await restoreDatabaseSnapshot(snapURL) }
                            }
                            .buttonStyle(.dsSecondary(compact: true))
                            .help("恢复此快照")
                        }
                    }
                }
                LabeledContent {
                    Button {
                        Task { await createDatabaseSnapshot() }
                    } label: {
                        Label("立即创建快照", systemImage: "plus.circle")
                    }
                    .buttonStyle(.dsSecondary(compact: true))
                } label: { EmptyView() }
            } header: {
                Text("数据库快照")
            }

            Section {
                Toggle("导出时包含钥匙串凭据", isOn: $includeSecretsInZip)
                LabeledContent {
                    HStack(spacing: 8) {
                        if isBusyBackup { ProgressView().controlSize(.small) }
                        Button {
                            exportFullLibraryZIP()
                        } label: {
                            Label("导出全库…", systemImage: "archivebox")
                        }
                        .buttonStyle(.dsSecondary(compact: true))
                        .disabled(isBusyBackup)
                        Button {
                            importFullLibraryZIP()
                        } label: {
                            Label("从 ZIP 恢复…", systemImage: "arrow.counterclockwise")
                        }
                        .buttonStyle(.dsSecondary(compact: true))
                        .disabled(isBusyBackup)
                    }
                } label: { EmptyView() }
            } header: {
                Text("全库 ZIP 备份")
            } footer: {
                SettingsSectionFooter("含密钥，仅限离线保存")
            }

            Section {
                if let rep = legacyMigrationReport {
                    SettingsResultCard(state: .success(
                        "导入 \(rep.booksImported) 本书（跳过重复 \(rep.skippedDuplicateBooks)）、\(rep.notesImported) 条笔记、\(rep.readingRecordsImported) 条阅读记录、\(rep.groupsImported) 个分组、\(rep.tagsImported) 个标签、\(rep.themesImported) 套主题。"
                    ))
                }
                LabeledContent {
                    Button {
                        importLegacyAnxDatabase()
                    } label: {
                        Label("导入 app_database.db…", systemImage: "tray.and.arrow.down")
                    }
                    .buttonStyle(.dsSecondary(compact: true))
                    .disabled(isBusyBackup)
                } label: { EmptyView() }
            } header: {
                Text("导入旧版 Anx 数据")
            }
        }
        .onAppear {
            webdavPassword = (try? appState.keychain.getString(forKey: appState.syncPrefs.webDAV.passwordKeyRef)) ?? ""
            reloadSnapshots()
        }
    }

    private func savePasswordToKeychain(_ password: String) {
        let ref = appState.syncPrefs.webDAV.passwordKeyRef
        if password.isEmpty {
            try? appState.keychain.delete(forKey: ref)
        } else {
            try? appState.keychain.setString(password, forKey: ref)
        }
    }

    private func testWebDAV() async {
        isTestingWebDAV = true
        defer { isTestingWebDAV = false }
        do {
            let result = try await appState.syncCoordinator.testConnectionDetailed(
                config: appState.syncPrefs.webDAV,
                passwordOverride: webdavPassword
            )
            testSucceeded = true
            if result.databaseExists {
                testStatusMessage = "WebDAV 连接成功（已检测到云端书库）"
            } else {
                testStatusMessage = "WebDAV 连接成功（该路径尚无云端书库：\(result.resolvedDatabaseURL)）"
            }
        } catch {
            testSucceeded = false
            testStatusMessage = error.localizedDescription
        }
    }

    private func reloadSnapshots() {
        let fm = FileManager.default
        let items = (try? fm.contentsOfDirectory(
            at: appState.storage.backupsDirectory,
            includingPropertiesForKeys: [.creationDateKey],
            options: [.skipsHiddenFiles]
        )) ?? []
        snapshots = items
            .filter { $0.pathExtension == "db" }
            .sorted { $0.lastPathComponent > $1.lastPathComponent }
    }

    private func createDatabaseSnapshot() async {
        do {
            let url = try await appState.database.backupDatabase(to: appState.storage.backupsDirectory, maxBackups: 5)
            reloadSnapshots()
            appState.showToast(
                "已创建快照：\(url.lastPathComponent)",
                kind: .success
            )
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }

    private func restoreDatabaseSnapshot(_ url: URL) async {
        do {
            try await appState.database.atomicReplaceDatabase(with: url, backupDirectory: appState.storage.backupsDirectory)
            appState.markLocalDataMutated()
            await appState.bumpCoverCache(for: nil)
            await appState.refreshAll()
            reloadSnapshots()
            appState.showToast("数据库快照已恢复", kind: .success)
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }

    private func exportFullLibraryZIP() {
        let panel = NSSavePanel()
        panel.nameFieldStringValue = "LaPlace_Backup_\(UIFormatters.yyyyMMdd(Date())).zip"
        panel.allowedContentTypes = [.zip]
        guard panel.runModal() == .OK, let dest = panel.url else { return }

        Task {
            isBusyBackup = true
            defer { isBusyBackup = false }
            do {
                let prefsSnap = PreferencesBackupSnapshot(
                    reading: appState.reading,
                    translation: appState.translationPrefs,
                    dashboard: appState.dashboardPrefs,
                    ai: appState.aiPrefs
                )
                var secretKeys: [String] = []
                if includeSecretsInZip {
                    secretKeys.append(appState.syncPrefs.webDAV.passwordKeyRef)
                    for provider in appState.aiPrefs.providers {
                        secretKeys.append(contentsOf: provider.keys.map(\.keyRef))
                    }
                    for kind in TranslateProviderKind.allCases {
                        secretKeys.append(TranslationPreferences.apiKeyRef(for: kind))
                    }
                }
                let result = try await appState.libraryBackupService.exportLibraryBackup(
                    to: dest,
                    preferencesSnapshot: prefsSnap,
                    includeSecretsOptIn: includeSecretsInZip,
                    secretKeysToInclude: secretKeys
                )
                appState.showToast(
                    "已导出全库备份（\(result.manifest.fileCount) 项，\(UIFormatters.formatByteCount(result.archiveSizeBytes))）",
                    kind: .success
                )
            } catch {
                appState.showToast(error.localizedDescription, kind: .error)
            }
        }
    }

    private func importFullLibraryZIP() {
        let panel = NSOpenPanel()
        panel.allowedContentTypes = [.zip]
        panel.allowsMultipleSelection = false
        panel.message = "选择全库备份 ZIP 文件"
        guard panel.runModal() == .OK, let src = panel.url else { return }

        Task {
            isBusyBackup = true
            defer { isBusyBackup = false }
            do {
                let res = try await appState.libraryBackupService.importLibraryBackup(
                    from: src,
                    restoreOptInSecrets: includeSecretsInZip
                )
                res.restoredPreferences?.apply(
                    reading: appState.reading,
                    translation: appState.translationPrefs,
                    dashboard: appState.dashboardPrefs,
                    ai: appState.aiPrefs
                )
                appState.markLocalDataMutated()
                await appState.bumpCoverCache(for: nil)
                await appState.refreshAll()
                appState.showToast(
                    "已从 ZIP 恢复书库（\(res.restoredFilesCount) 个文件）",
                    kind: .success
                )
            } catch {
                appState.showToast(error.localizedDescription, kind: .error)
            }
        }
    }

    private func importLegacyAnxDatabase() {
        let panel = NSOpenPanel()
        panel.title = "选择旧版数据库文件 (app_database.db)"
        panel.allowedContentTypes = [UTType(filenameExtension: "db") ?? .data]
        panel.allowsMultipleSelection = false
        guard panel.runModal() == .OK, let dbURL = panel.url else { return }

        // Check if parent or grandparent contains `file/` directory for copying book files automatically
        let parentDir = dbURL.deletingLastPathComponent()
        let grandParent = parentDir.deletingLastPathComponent()
        let fm = FileManager.default
        let sourceDataDir: URL? = fm.fileExists(atPath: parentDir.appendingPathComponent("file").path)
            ? parentDir
            : (fm.fileExists(atPath: grandParent.appendingPathComponent("file").path) ? grandParent : nil)

        Task {
            isBusyBackup = true
            defer { isBusyBackup = false }
            do {
                let importer = AnxReaderMigrationImporter(targetDB: appState.database, storage: appState.storage)
                let report = try await importer.importLegacyDatabase(from: dbURL, sourceDataDirectory: sourceDataDir)
                legacyMigrationReport = report
                await appState.refreshAll()
                appState.showToast(
                    "成功导入 \(report.booksImported) 本旧版书籍",
                    kind: .success
                )
            } catch {
                appState.showToast(error.localizedDescription, kind: .error)
            }
        }
    }
}
