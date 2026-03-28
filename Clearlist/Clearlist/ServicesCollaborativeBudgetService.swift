//
//  ServicesCollaborativeBudgetService.swift
//  Clearlist
//
//  Per-member spending on shared lists. Uses SupabaseManager REST helpers.
//

import Foundation

// MARK: - Member Spending

struct MemberSpending: Identifiable, Codable {
    let id: String
    let listId: String
    let userId: String
    let displayName: String?
    let amount: Double
    let updatedAt: Date

    enum CodingKeys: String, CodingKey {
        case id, amount
        case listId = "list_id"
        case userId = "user_id"
        case displayName = "display_name"
        case updatedAt = "updated_at"
    }
}

// MARK: - Collaborative Budget Service

@MainActor
final class CollaborativeBudgetService {

    static let shared = CollaborativeBudgetService()
    private let supabase = SupabaseManager.shared
    private init() {}

    func updateSpending(listId: String, amount: Double, displayName: String?) async {
        guard let userId = supabase.currentUserId else { return }
        try? await supabase.post("shared_list_spending", body: [
            "list_id": listId, "user_id": userId,
            "display_name": displayName ?? "You",
            "amount": amount,
            "updated_at": ISO8601DateFormatter().string(from: .now)
        ], upsert: true)
    }

    func fetchSpending(for listId: String) async -> [MemberSpending] {
        (try? await supabase.get(
            "shared_list_spending?list_id=eq.\(listId)&select=*",
            as: [MemberSpending].self
        )) ?? []
    }

    func totalSpending(for listId: String) async -> Double {
        let spending = await fetchSpending(for: listId)
        return spending.reduce(0) { $0 + $1.amount }
    }
}
