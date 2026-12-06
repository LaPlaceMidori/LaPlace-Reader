import LaPlaceCore
import LaPlaceServices
import LaPlaceUI
import SwiftUI

/// Interactive confirmation card for the `bookshelf_organize` AI tool.
/// Previews proposed folder creations, renames, book assignments, ungrouped moves,
/// and folder dissolutions (+ / ~ / − diff styling), executing inside a single SQLite
/// transaction when confirmed.
public struct BookshelfOrganizePlanCard: View {
    public let step: AIToolStep
    public let database: DatabaseManager
    public let onApplied: () async -> Void

    @State private var isApplying: Bool = false
    @State private var applyResult: BookshelfOrganizeApplyResult?
    @State private var errorMessage: String?
    @DSAmbient private var ambient

    public init(
        step: AIToolStep,
        database: DatabaseManager,
        onApplied: @escaping () async -> Void
    ) {
        self.step = step
        self.database = database
        self.onApplied = onApplied
    }

    private var parsedPlan: BookshelfOrganizePlan? {
        guard let output = step.outputJSON, let data = output.data(using: .utf8) else { return nil }
        if let envelope = try? JSONDecoder().decode(BookshelfOrganizeEnvelope.self, from: data) {
            return envelope.plan
        }
        return try? JSONDecoder().decode(BookshelfOrganizePlan.self, from: data)
    }

    private var isApplied: Bool { applyResult != nil || step.status == .applied }

    public var body: some View {
        if let plan = parsedPlan {
            ANPlanCardChrome(
                icon: "folder.badge.gearshape",
                title: "书架整理方案",
                subtitle: plan.summary,
                stats: stats(for: plan),
                isApplied: isApplied
            ) {
                planContent(plan)
            } footer: {
                ANPlanFooter(
                    isApplied: isApplied,
                    resultText: applyResult.map {
                        "已新建 \($0.createdGroupsCount) 个分组，重命名 \($0.renamedGroupsCount) 个分组，移动 \($0.movedBooksCount) 本书。"
                    },
                    errorText: errorMessage,
                    isApplying: isApplying,
                    applyTitle: "应用到书架",
                    canApply: true,
                    appliedFallback: "书架整理方案已应用。",
                    onApply: { applyPlan(plan) }
                )
            }
        } else {
            GenericToolStepCard(step: step)
        }
    }

    private func stats(for plan: BookshelfOrganizePlan) -> [ANPlanStat] {
        var result: [ANPlanStat] = []
        let created = plan.groups.filter(\.createNew).count
        let renamed = plan.groups.filter { group in
            if let old = group.currentName, !group.createNew, old != group.proposedName { return true }
            return false
        }.count
        let moved = plan.groups.reduce(0) { $0 + $1.books.count }
        if created > 0 { result.append(ANPlanStat(kind: .add, text: "新建 \(created) 个分组")) }
        if renamed > 0 { result.append(ANPlanStat(kind: .change, text: "重命名 \(renamed) 个")) }
        if moved > 0 { result.append(ANPlanStat(kind: .change, text: "归入 \(moved) 本书")) }
        if !plan.ungroupedBooks.isEmpty { result.append(ANPlanStat(kind: .remove, text: "移出 \(plan.ungroupedBooks.count) 本")) }
        if !plan.cleanupGroupIds.isEmpty { result.append(ANPlanStat(kind: .remove, text: "清理 \(plan.cleanupGroupIds.count) 个分组")) }
        return result
    }

    @ViewBuilder
    private func planContent(_ plan: BookshelfOrganizePlan) -> some View {
        ForEach(plan.groups) { group in
            groupBlock(group)
        }

        if !plan.ungroupedBooks.isEmpty {
            ANDiffRow(kind: .remove) {
                VStack(alignment: .leading, spacing: 6) {
                    Text("移出分组（\(plan.ungroupedBooks.count) 本）")
                        .font(Theme.Typography.calloutEmphasis)
                    VStack(alignment: .leading, spacing: 4) {
                        ForEach(plan.ungroupedBooks, id: \.id) { book in
                            bookLine(title: book.title, author: nil)
                        }
                    }
                }
            }
        }

        if !plan.cleanupGroupIds.isEmpty {
            ANDiffRow(kind: .remove) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("清理 \(plan.cleanupGroupIds.count) 个空置或废弃分组")
                        .font(Theme.Typography.calloutEmphasis)
                    Text("编号：\(plan.cleanupGroupIds.map(String.init).joined(separator: "、"))")
                        .font(Theme.Typography.caption)
                        .foregroundStyle(.secondary)
                }
            }
        }
    }

    private func groupBlock(_ group: BookshelfOrganizePlan.GroupPlanItem) -> some View {
        let renamed: Bool = {
            if let old = group.currentName, !group.createNew, old != group.proposedName { return true }
            return false
        }()
        let kind: ANDiffKind? = group.createNew ? .add : (renamed ? .change : nil)

        return VStack(alignment: .leading, spacing: Theme.Space.s) {
            ANDiffRow(kind: kind) {
                HStack(spacing: Theme.Space.s) {
                    Image(systemName: group.createNew ? "folder.badge.plus" : "folder")
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(group.createNew ? ambient.tint(Theme.success) : Color.secondary)
                    if renamed, let oldName = group.currentName {
                        Text(oldName)
                            .font(Theme.Typography.callout)
                            .foregroundStyle(.secondary)
                            .strikethrough()
                        Image(systemName: "arrow.right")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundStyle(.tertiary)
                    }
                    Text(group.proposedName)
                        .font(Theme.Typography.calloutEmphasis)
                    Spacer(minLength: Theme.Space.s)
                    Text("\(group.books.count) 本")
                        .font(Theme.Typography.micro.monospacedDigit())
                        .foregroundStyle(.secondary)
                        .padding(.horizontal, 8)
                        .frame(minHeight: 22)
                        .background(Capsule(style: .continuous).fill(Theme.Surface.hover))
                }
                .frame(minHeight: 22)
            }

            if !group.books.isEmpty {
                VStack(alignment: .leading, spacing: 5) {
                    ForEach(group.books, id: \.id) { book in
                        bookLine(title: book.title, author: book.author)
                    }
                }
                .padding(.leading, 22 + Theme.Space.m + 2)
            }
        }
        .padding(Theme.Space.m)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                .fill(ambient.surface(.inset).opacity(ambient.eInk ? 0 : 0.7))
        )
        .overlay {
            if ambient.eInk {
                RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous).strokeBorder(Color.primary.opacity(0.5), lineWidth: 1)
            }
        }
    }

    private func bookLine(title: String, author: String?) -> some View {
        HStack(spacing: 6) {
            Image(systemName: "book.closed")
                .font(.system(size: 11, weight: .medium))
                .foregroundStyle(.tertiary)
            Text(title)
                .font(Theme.Typography.caption)
                .foregroundStyle(.primary)
                .lineLimit(1)
            if let author, !author.isEmpty {
                Text(author)
                    .font(Theme.Typography.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
        }
    }

    private func applyPlan(_ plan: BookshelfOrganizePlan) {
        isApplying = true
        errorMessage = nil
        Task { @MainActor in
            defer { isApplying = false }
            do {
                let result = try await BookshelfOrganizeTool.applyPlan(plan, database: database)
                applyResult = result
                await onApplied()
            } catch {
                errorMessage = error.localizedDescription
            }
        }
    }
}
