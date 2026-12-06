import LaPlaceCore
import LaPlaceServices
import LaPlaceUI
import SwiftUI

/// Interactive confirmation card for the `apply_book_tags` AI tool.
/// Previews proposed new / updated / merged tags as coloured pills and per-book assignments
/// (+ / ~ / − diff styling), and executes an atomic SQLite transaction via
/// `ApplyBookTagsTool.applyPlan` on user confirmation.
public struct ApplyBookTagsPlanCard: View {
    public let step: AIToolStep
    public let database: DatabaseManager
    public let onApplied: () async -> Void

    @State private var isApplying: Bool = false
    @State private var appliedResult: ApplyBookTagsResult?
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

    private var parsedPlan: ApplyBookTagsPlan? {
        guard let output = step.outputJSON, let data = output.data(using: .utf8) else { return nil }
        if let envelope = try? JSONDecoder().decode(ApplyBookTagsEnvelope.self, from: data) {
            return envelope.plan
        }
        return try? JSONDecoder().decode(ApplyBookTagsPlan.self, from: data)
    }

    private var isApplied: Bool { appliedResult != nil || step.status == .applied }

    public var body: some View {
        if let plan = parsedPlan {
            ANPlanCardChrome(
                icon: "tag",
                title: "书籍标签规划方案",
                subtitle: "涉及 \(plan.books.count) 本书 · 新建 \(plan.createTags.count) 个标签",
                stats: stats(for: plan),
                isApplied: isApplied
            ) {
                planContent(plan)
            } footer: {
                ANPlanFooter(
                    isApplied: isApplied,
                    resultText: appliedResult.map { "已新建 \($0.createdTagsCount) 个标签，更新 \($0.updatedBooksCount) 本书。" },
                    errorText: errorMessage,
                    isApplying: isApplying,
                    applyTitle: "应用标签",
                    canApply: !(plan.createTags.isEmpty && plan.updateTags.isEmpty && plan.books.isEmpty),
                    appliedFallback: "标签变更已应用。",
                    onApply: { applyTags(plan) }
                )
            }
        } else {
            GenericToolStepCard(step: step)
        }
    }

    private func stats(for plan: ApplyBookTagsPlan) -> [ANPlanStat] {
        var result: [ANPlanStat] = []
        if !plan.createTags.isEmpty { result.append(ANPlanStat(kind: .add, text: "新建 \(plan.createTags.count) 个标签")) }
        if !plan.updateTags.isEmpty { result.append(ANPlanStat(kind: .change, text: "更新 \(plan.updateTags.count) 个标签")) }
        let added = plan.books.reduce(0) { $0 + $1.addedTags.count }
        let removed = plan.books.reduce(0) { $0 + $1.removedTags.count }
        if added > 0 { result.append(ANPlanStat(kind: .add, text: "添加 \(added) 处")) }
        if removed > 0 { result.append(ANPlanStat(kind: .remove, text: "移除 \(removed) 处")) }
        return result
    }

    @ViewBuilder
    private func planContent(_ plan: ApplyBookTagsPlan) -> some View {
        if !plan.createTags.isEmpty {
            ANDiffRow(kind: .add) {
                VStack(alignment: .leading, spacing: Theme.Space.s) {
                    Text("新建标签（\(plan.createTags.count)）")
                        .font(Theme.Typography.calloutEmphasis)
                    FlowLayout(spacing: 6, rowSpacing: 6) {
                        ForEach(plan.createTags, id: \.name) { draft in
                            tagPill(name: draft.name, color: Color(laPlaceRGB: draft.colorRGB), style: .added)
                        }
                    }
                }
            }
        }

        if !plan.updateTags.isEmpty {
            ANDiffRow(kind: .change) {
                VStack(alignment: .leading, spacing: Theme.Space.s) {
                    Text("更新标签（\(plan.updateTags.count)）")
                        .font(Theme.Typography.calloutEmphasis)
                    FlowLayout(spacing: 6, rowSpacing: 6) {
                        ForEach(plan.updateTags, id: \.id) { upd in
                            tagPill(
                                name: upd.name ?? "标签 #\(upd.id)",
                                color: upd.colorRGB.map { Color(laPlaceRGB: $0) } ?? ambient.accent,
                                style: .neutral
                            )
                        }
                    }
                }
            }
        }

        if !plan.books.isEmpty {
            VStack(alignment: .leading, spacing: Theme.Space.s) {
                ANSectionLabel(text: "书籍标签分配", count: plan.books.count)

                VStack(alignment: .leading, spacing: Theme.Space.s) {
                    ForEach(plan.books, id: \.bookId) { bookPlan in
                        VStack(alignment: .leading, spacing: 8) {
                            HStack(spacing: 6) {
                                Image(systemName: "book.closed")
                                    .font(.system(size: 11, weight: .medium))
                                    .foregroundStyle(.tertiary)
                                Text(bookPlan.bookTitle)
                                    .font(Theme.Typography.serif(13))
                                    .lineLimit(1)
                            }

                            FlowLayout(spacing: 6, rowSpacing: 6) {
                                ForEach(bookPlan.finalTags, id: \.name) { tag in
                                    let isNew = bookPlan.addedTags.contains { $0.caseInsensitiveCompare(tag.name) == .orderedSame }
                                    tagPill(name: tag.name, color: Color(laPlaceRGB: tag.colorRGB), style: isNew ? .added : .neutral)
                                }
                                ForEach(bookPlan.removedTags, id: \.self) { removed in
                                    tagPill(name: removed, color: Theme.danger, style: .removed)
                                }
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
                                RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                                    .strokeBorder(Color.primary.opacity(0.5), lineWidth: 1)
                            }
                        }
                    }
                }
            }
        }

        if !plan.conflicts.isEmpty {
            VStack(alignment: .leading, spacing: 6) {
                ForEach(plan.conflicts, id: \.message) { conflict in
                    Label(conflict.message, systemImage: "exclamationmark.triangle.fill")
                        .font(Theme.Typography.caption)
                        .foregroundStyle(ambient.tint(Theme.warning))
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .padding(Theme.Space.m)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                    .fill(ambient.eInk ? Color.clear : Theme.warning.opacity(0.12))
            )
            .overlay {
                if ambient.eInk {
                    RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous).strokeBorder(Color.primary, lineWidth: 1)
                }
            }
        }
    }

    private enum PillStyle { case neutral, added, removed }

    private func tagPill(name: String, color: Color, style: PillStyle) -> some View {
        HStack(spacing: 5) {
            switch style {
            case .added:
                Image(systemName: "plus")
                    .font(.system(size: 11, weight: .bold))
                    .foregroundStyle(ambient.tint(Theme.success))
            case .removed:
                Image(systemName: "minus")
                    .font(.system(size: 11, weight: .bold))
                    .foregroundStyle(ambient.tint(Theme.danger))
            case .neutral:
                Circle()
                    .fill(ambient.tint(color))
                    .frame(width: 7, height: 7)
            }
            Text(name)
                .font(Theme.Typography.micro)
                .strikethrough(style == .removed)
                .foregroundStyle(style == .removed ? Color.secondary : Color.primary)
        }
        .padding(.horizontal, 9)
        .frame(minHeight: 24)
        .background(
            Capsule(style: .continuous).fill(
                ambient.eInk
                    ? Color.clear
                    : (style == .removed ? Theme.danger.opacity(0.10) : (style == .added ? Theme.success.opacity(0.14) : color.opacity(0.14)))
            )
        )
        .overlay {
            if ambient.eInk { Capsule(style: .continuous).strokeBorder(Color.primary.opacity(style == .removed ? 0.5 : 1), lineWidth: 1) }
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(style == .added ? "新增标签 \(name)" : (style == .removed ? "移除标签 \(name)" : "标签 \(name)"))
    }

    private func applyTags(_ plan: ApplyBookTagsPlan) {
        isApplying = true
        errorMessage = nil
        Task { @MainActor in
            defer { isApplying = false }
            do {
                let result = try await ApplyBookTagsTool.applyPlan(plan, database: database)
                appliedResult = result
                await onApplied()
            } catch {
                errorMessage = error.localizedDescription
            }
        }
    }
}
