import SwiftUI
import Sync
import UI

/// DESIGN E14: the global checklists (Spring, Autumn, …) and the household's own; a tap opens the items preview
/// (`ChecklistDetailView`). States: `checklists.global-only` while the household has none of its own, `checklists.with-custom`
/// once it has. Checklists are read online, so a read that failed with nothing cached shows a retry instead of a list.
public struct ChecklistsView: View {
    @Bindable private var model: ChecklistsModel
    private let isOnline: Bool
    private let onOpen: (UUID) -> Void

    public init(model: ChecklistsModel, isOnline: Bool, onOpen: @escaping (UUID) -> Void) {
        self.model = model
        self.isOnline = isOnline
        self.onOpen = onOpen
    }

    public var body: some View {
        VStack(spacing: 0) {
            if !isOnline {
                OfflineBanner(message: "Offline — checklists you opened before are still here, applying needs the internet")
                    .padding(.horizontal, Tokens.screenPadding)
            }
            if !model.loaded {
                Spacer()
            } else if model.loadFailed {
                failedState
            } else if model.checklists.isEmpty {
                emptyState
            } else {
                list
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Tokens.bg)
        .navigationTitle("Checklists")
        .navigationBarTitleDisplayMode(.inline)
        .task { await model.followHouses() }
        .task(id: isOnline) { await model.load() }
        .accessibilityIdentifier("checklists.screen")
    }

    private var list: some View {
        List {
            Section("Global") {
                ForEach(Checklists.global(model.templates)) { row($0) }
            }
            Section("Your household") {
                let own = Checklists.household(model.templates)
                if own.isEmpty {
                    Text("No household checklists yet")
                        .foregroundStyle(Tokens.text2)
                        .accessibilityIdentifier("checklists.household.empty")
                } else {
                    ForEach(own) { row($0) }
                }
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .refreshable { await model.load() }
        .accessibilityIdentifier(model.state == .globalOnly ? "checklists.global-only" : "checklists.with-custom")
    }

    private func row(_ template: ChecklistTemplateRow) -> some View {
        Button { onOpen(template.id) } label: {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(template.name).foregroundStyle(Tokens.text)
                    Text(subtitle(template)).font(.footnote).foregroundStyle(Tokens.text2)
                }
                Spacer()
                Image(systemName: "chevron.right").font(.footnote).foregroundStyle(Tokens.text2)
            }
            .frame(minHeight: Tokens.minTouchTarget)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("checklists.row")
    }

    private func subtitle(_ template: ChecklistTemplateRow) -> String {
        let count = template.items.count == 1 ? "1 task" : "\(template.items.count) tasks"
        if let season = Checklists.seasonLabel(template.season) { return "\(season) · \(count)" }
        return count
    }

    private var emptyState: some View {
        VStack(spacing: 12) {
            Text("No checklists yet")
                .font(.title3.weight(.semibold))
                .foregroundStyle(Tokens.text)
            Text("Seasonal checklists turn into tasks in one tap.")
                .foregroundStyle(Tokens.text2)
                .multilineTextAlignment(.center)
        }
        .padding(Tokens.screenPadding)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("checklists.empty")
    }

    private var failedState: some View {
        VStack(spacing: 12) {
            Text(isOnline ? "Couldn't load the checklists" : "Checklists need a connection the first time")
                .font(.title3.weight(.semibold))
                .foregroundStyle(Tokens.text)
                .multilineTextAlignment(.center)
            Button("Try again") { Task { await model.load() } }
                .buttonStyle(.borderedProminent)
                .accessibilityIdentifier("checklists.retry")
        }
        .padding(Tokens.screenPadding)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("checklists.error")
    }
}

/// The preview of one template: its items and "Apply to house". A global template's items need a network (they are not
/// synced), so offline it says so; Apply is off whenever the device is offline or an apply is running. The toast says how
/// many tasks were created and goes away by itself.
public struct ChecklistDetailView: View {
    @Bindable private var model: ChecklistsModel
    private let templateId: UUID
    private let isOnline: Bool

    public init(model: ChecklistsModel, templateId: UUID, isOnline: Bool) {
        self.model = model
        self.templateId = templateId
        self.isOnline = isOnline
    }

    public var body: some View {
        ZStack(alignment: .bottom) {
            if let template = model.template(id: templateId) {
                content(template)
            } else {
                Text("This checklist is gone")
                    .foregroundStyle(Tokens.text2)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .accessibilityIdentifier("checklists.missing")
            }
            if let toast = model.toast {
                Text(toast)
                    .font(.subheadline)
                    .foregroundStyle(Tokens.text)
                    .padding(.horizontal, 16)
                    .frame(minHeight: Tokens.minTouchTarget)
                    .background(Tokens.surface2, in: RoundedRectangle(cornerRadius: Tokens.cardRadius))
                    .overlay(RoundedRectangle(cornerRadius: Tokens.cardRadius).stroke(Tokens.line))
                    .padding(Tokens.screenPadding)
                    .accessibilityIdentifier("checklists.toast")
            }
        }
        .background(Tokens.bg)
        .navigationTitle(model.template(id: templateId)?.name ?? "Checklist")
        .navigationBarTitleDisplayMode(.inline)
        .task { await model.followHouses() }
        .task(id: model.toast) {
            guard model.toast != nil else { return }
            try? await Task.sleep(for: .seconds(3))
            model.dismissToast()
        }
        .accessibilityIdentifier("checklists.detail")
    }

    private func content(_ template: ChecklistTemplateRow) -> some View {
        VStack(spacing: 0) {
            if !isOnline {
                OfflineBanner(message: "Offline — applying a checklist needs the internet")
                    .padding(.horizontal, Tokens.screenPadding)
            }
            if Checklists.canPreview(template, isOnline: isOnline) {
                List {
                    Section("Tasks") {
                        ForEach(template.items) { item in
                            Text(item.title)
                                .foregroundStyle(Tokens.text)
                                .frame(minHeight: Tokens.minTouchTarget, alignment: .leading)
                                .accessibilityIdentifier("checklists.item")
                        }
                    }
                }
                .listStyle(.insetGrouped)
                .scrollContentBackground(.hidden)
            } else {
                VStack(spacing: 8) {
                    Text("Preview unavailable offline")
                        .font(.title3.weight(.semibold))
                        .foregroundStyle(Tokens.text)
                    Text("Global checklists load from the internet. Connect to see the tasks.")
                        .foregroundStyle(Tokens.text2)
                        .multilineTextAlignment(.center)
                }
                .padding(Tokens.screenPadding)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("checklists.preview.unavailable")
            }
            applyBar(template)
        }
    }

    private func applyBar(_ template: ChecklistTemplateRow) -> some View {
        let busy = model.applying != nil
        return VStack(spacing: 8) {
            if model.houses.count > 1 {
                Picker("House", selection: Binding(
                    get: { model.targetHouseId ?? model.houses[0].id },
                    set: { model.selectedHouseId = $0 }
                )) {
                    ForEach(model.houses) { house in Text(house.name).tag(house.id) }
                }
                .accessibilityIdentifier("checklists.house")
            }
            if let failure = model.failure {
                Text(failure.message)
                    .font(.footnote)
                    .foregroundStyle(Tokens.danger)
                    .accessibilityIdentifier("checklists.failure")
            }
            Button {
                Task { await model.apply(template) }
            } label: {
                HStack {
                    if busy { ProgressView() }
                    Text(busy ? "Applying…" : (model.houses.isEmpty ? "Apply" : "Apply to house"))
                }
                .frame(maxWidth: .infinity, minHeight: Tokens.minTouchTarget)
            }
            .buttonStyle(.borderedProminent)
            .disabled(!Checklists.canApply(isOnline: isOnline, applying: busy))
            .accessibilityIdentifier("checklists.apply")
        }
        .padding(Tokens.screenPadding)
    }
}
