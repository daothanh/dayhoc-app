import Foundation

// DTO viết tay theo openapi.json (Dunning, QuietHours). PUT thay toàn bộ nên gửi lại an toàn, không cần Idempotency-Key.

/// [offsetsDays]: ngày so với hạn, âm = trước hạn; tăng dần, không trùng. Là cả body PUT nên không đặt mặc định.
struct DunningSettingsDTO: Codable, Equatable, Sendable {
    var enabled: Bool
    var offsetsDays: [Int]
}

struct DunningPreviewDTO: Decodable, Equatable, Sendable {
    let title: String
    let body: String
}

/// `HH:MM` giờ tenant; [end] sớm hơn [start] = qua đêm. Là cả body PUT, không đặt mặc định.
struct QuietHoursDTO: Codable, Equatable, Sendable {
    var start: String
    var end: String
}

/// Nguồn cài đặt chung của tenant; test thay bằng bản giả.
protocol SettingsService: Sendable {
    func dunning() async throws -> DunningSettingsDTO
    func putDunning(_ body: DunningSettingsDTO) async throws -> DunningSettingsDTO
    func dunningPreview(offsetDays: Int) async throws -> DunningPreviewDTO
    func quietHours() async throws -> QuietHoursDTO
    func putQuietHours(_ body: QuietHoursDTO) async throws -> QuietHoursDTO
}

struct SettingsAPI: SettingsService {
    let api: APIClient

    func dunning() async throws -> DunningSettingsDTO { try await api.request("GET", "tenant/settings/dunning") }

    func putDunning(_ body: DunningSettingsDTO) async throws -> DunningSettingsDTO {
        try await api.request("PUT", "tenant/settings/dunning", body: body)
    }

    func dunningPreview(offsetDays: Int) async throws -> DunningPreviewDTO {
        try await api.request("GET", "tenant/settings/dunning/preview", query: [URLQueryItem(name: "offsetDays", value: "\(offsetDays)")])
    }

    func quietHours() async throws -> QuietHoursDTO { try await api.request("GET", "tenant/settings/quiet-hours") }

    func putQuietHours(_ body: QuietHoursDTO) async throws -> QuietHoursDTO {
        try await api.request("PUT", "tenant/settings/quiet-hours", body: body)
    }
}
