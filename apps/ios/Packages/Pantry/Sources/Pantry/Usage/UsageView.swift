import SwiftUI
import Sync
import UI

/// DESIGN D5, "Usage" (PANT-11), pushed on the Pantry stack from D1. A row per item: name, "2.5 kg / week", when it was
/// last restocked and eight plain bars (no chart library), oldest week first. `insufficient-data` shows while the oldest
/// movement is under two weeks old. Reads only the local database, so it works offline. Web twin: `web/src/pantry/Usage.tsx`.
public struct UsageView: View {
    private let model: PantryUsageModel
    private let isOnline: Bool

    public init(model: PantryUsageModel, isOnline: Bool) {
        self.model = model
        self.isOnline = isOnline
    }

    public var body: some View {
        VStack(spacing: 0) {
            if !isOnline {
                OfflineBanner(message: "Offline — changes will sync when you're back online")
                    .padding(.horizontal, Tokens.screenPadding)
            }
            if model.loaded {
                if model.result.state == .insufficientData { emptyState } else { list }
            } else {
                Spacer()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Tokens.bg)
        .navigationTitle("Usage")
        .navigationBarTitleDisplayMode(.inline)
        .task { await model.start() }
        .accessibilityIdentifier("usage.screen")
    }

    private var list: some View {
        List {
            ForEach(model.result.rows) { row in usageRow(row) }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .accessibilityLabel("Usage per item")
        .accessibilityIdentifier("usage.list")
    }

    private func usageRow(_ row: PantryUsageRow) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(row.name).foregroundStyle(Tokens.text).accessibilityIdentifier("usage.row.name")
                Spacer()
                Text(PantryItems.perWeekLabel(row.perWeek, unit: row.unit))
                    .foregroundStyle(Tokens.text2)
                    .accessibilityIdentifier("usage.row.figure")
            }
            Text(PantryItems.restockedLabel(row.lastRestocked))
                .font(.footnote)
                .foregroundStyle(Tokens.text2)
                .accessibilityIdentifier("usage.row.restocked")
            bars(row)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityIdentifier("usage.row")
    }

    /// Eight bars, each a share of the row's busiest week, never thinner than 4% so an empty week still shows.
    private func bars(_ row: PantryUsageRow) -> some View {
        let heights = PantryItems.usageBarHeights(row.bars)
        let figures = row.bars.map { $0.formatted(.number.precision(.fractionLength(0...3))) }.joined(separator: ", ")
        return HStack(alignment: .bottom, spacing: 4) {
            ForEach(Array(heights.enumerated()), id: \.offset) { _, height in
                RoundedRectangle(cornerRadius: 2)
                    .fill(Tokens.pantry)
                    .frame(maxWidth: .infinity)
                    .frame(height: 32 * CGFloat(max(height, 4)) / 100)
                    .accessibilityIdentifier("usage.bar")
            }
        }
        .frame(height: 32, alignment: .bottom)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Used per week over the last \(PantryItems.usageBarWeeks) weeks, oldest first: \(figures)")
        .accessibilityIdentifier("usage.bars")
    }

    private var emptyState: some View {
        VStack(spacing: 12) {
            Text("Not enough history yet")
                .font(.title3.weight(.semibold))
                .foregroundStyle(Tokens.text)
            Text("Usage shows once you have two weeks of adding and using food.")
                .foregroundStyle(Tokens.text2)
                .multilineTextAlignment(.center)
        }
        .padding(Tokens.screenPadding)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("usage.empty")
    }
}
