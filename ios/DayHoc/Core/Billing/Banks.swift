import Foundation

struct BankListDTO: Decodable, Sendable { let items: [BankDTO] }

struct BankDTO: Decodable, Equatable, Sendable, Identifiable {
    let bin: String
    var shortName = ""
    var name = ""
    /// `false`: chỉ để tra tên từ BIN, không cho chọn làm tài khoản nhận tiền.
    var transferSupported = false

    var id: String { bin }
}

extension BankDTO {
    private enum CodingKeys: String, CodingKey { case bin, shortName, name, transferSupported }

    init(from decoder: any Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        bin = try c.decode(String.self, forKey: .bin)
        shortName = try c.decodeIfPresent(String.self, forKey: .shortName) ?? ""
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? ""
        transferSupported = try c.decodeIfPresent(Bool.self, forKey: .transferSupported) ?? false
    }
}

/// Danh mục ngân hàng (công khai, thứ tự do server quyết định), tải một lần cho cả phiên app; lỗi thì lần gọi sau tải lại.
@MainActor
final class BankCatalog {
    private let api: APIClient
    private var cached: [BankDTO]?

    init(api: APIClient) { self.api = api }

    func get() async throws -> [BankDTO] {
        if let cached { return cached }
        let list: BankListDTO = try await api.request("GET", "banks")
        cached = list.items
        return list.items
    }
}

/// Tên ngắn theo BIN; `nil` khi chưa có danh mục hoặc BIN lạ.
func bankShortName(_ banks: [BankDTO]?, _ bin: String) -> String? {
    banks?.first { $0.bin == bin }.flatMap { isBlank($0.shortName) ? nil : $0.shortName }
}

/// Tên ngân hàng nhận: server trả, thiếu (hóa đơn cũ) thì tra danh mục theo BIN; `nil` thì hiện "Mã ngân hàng {BIN}".
func payoutBankName(_ p: PayoutDTO, _ banks: [BankDTO]?) -> String? {
    if let name = p.bankName, !isBlank(name) { return name }
    return bankShortName(banks, p.bankBin)
}

/// Tên ngắn; BIN lạ hoặc chưa tải được danh mục thì "Mã ngân hàng {BIN}".
func bankTitle(_ name: String?, _ bin: String) -> String { name ?? String(localized: "payout.unknownBank \(bin)") }

func isBlank(_ s: String) -> Bool { s.allSatisfy(\.isWhitespace) }
