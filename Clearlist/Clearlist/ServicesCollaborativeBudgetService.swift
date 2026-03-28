//
//  ServicesCollaborativeBudgetService.swift
//  Clearlist
//
//  Tracks per-member spending on shared lists. Each collaborator reports
//  their spending amount; the view shows a breakdown and remaining budget.
//
//  Table: shared_list_spending (list_id, user_id, display_name, amount)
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
        case id
        case listId = "list_id"
        case userId = "user_id"
        case displayName = "display_name"
        case amount
        case updatedAt = "updated_at"
    }
}

// MARK: - Collaborative Budget Service

@MainActor
final class CollaborativeBudgetService {

    static let shared = CollaborativeBudgetService()

    private let supabase = SupabaseManager.shared
    private let decoder: JSONDecoder = {
        let d = JSONDecoder()
        d.dateDecodingStrategy = .iso8601
        return d
    }()

    private init() {}

    // MARK: - Update Spending

    /// Upsert the current user's spending amount for a shared list.
    func updateSpending(listId: String, amount: Double, displayName: String?) async {
        guard let token = try? await supabase.validToken(),
              let userId = supabase.currentUserId,
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_list_spending")
        else { return }

        let body: [String: Any] = [
            "list_id": listId,
            "user_id": userId,
            "display_name": displayName ?? "You",
            "amount": amount,
            "updated_at": ISO8601DateFormatter().string(from: .now)
        ]

        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else { return }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody = bodyData
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("resolution=merge-duplicates", forHTTPHeaderField: "Prefer")

        _ = try? await URLSession.shared.data(for: request)
    }

    // MARK: - Fetch Spending

    /// Fetch all member spending for a shared list.
    func fetchSpending(for listId: String) async -> [MemberSpending] {
        guard let token = try? await supabase.validToken(),
              let url = URL(string: "\(SupabaseManager.Config.supabaseURL)/rest/v1/shared_list_spending?list_id=eq.\(listId)&select=*")
        else { return [] }

        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")

        guard let (data, _) = try? await URLSession.shared.data(for: request),
              let spending = try? decoder.decode([MemberSpending].self, from: data)
        else { return [] }

        return spending
    }

    /// Total spending across all members for a list.
    func totalSpending(for listId: String) async -> Double {
        let spending = await fetchSpending(for: listId)
        return spending.reduce(0) { $0 + $1.amount }
    }
}
