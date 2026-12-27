import Foundation
import Observation

/// Dòng "Tài khoản nhận tiền".
enum PayoutRow: Equatable {
    case loading, missing, failed
    /// `bank` `nil` khi chưa tra được tên: hiện BIN.
    case primary(bank: String?, bin: String, last4: String)
}

/// Dòng cài đặt chung: đang tải, lỗi (bỏ phụ đề, vẫn mở được), hoặc giá trị.
enum SettingRow<Value: Equatable & Sendable>: Equatable {
    case loading, failed
    case loaded(Value)
}

private func settingRow<T>(_ load: @escaping @Sendable () async throws -> T) async -> SettingRow<T> {
    do { return .loaded(try await load()) } catch { return .failed }
}

/// [T15] Tab Thêm. Cùng ca kiểm thử với `MoreTest` bên Android.
@Observable @MainActor
final class MoreModel {
    /// `nil` và không `failed` = đang tải lần đầu.
    private(set) var plan: PlanView?
    private(set) var failed = false
    private(set) var payout = PayoutRow.loading
    private(set) var dunning = SettingRow<DunningSettingsDTO>.loading
    private(set) var quiet = SettingRow<QuietHoursDTO>.loading
    /// Ngưỡng cao nhất ở mức cảnh báo hoặc đã đạt trong năm nay; `nil` = chưa tới, đang tải hoặc lỗi: dòng không có phụ đề.
    private(set) var tax: TaxThresholdDTO?

    private let load: () async throws -> PlanUsageDTO
    private let timeZone: TimeZone
    private let loadPayouts: () async throws -> [PayoutAccountDTO]
    private let loadBanks: () async throws -> [BankDTO]
    private let settings: any SettingsService
    private let compliance: any ComplianceService
    @ObservationIgnored private var loading = false
    @ObservationIgnored private var payoutTask: Task<Void, Never>?
    @ObservationIgnored private var settingsTask: Task<Void, Never>?
    @ObservationIgnored private var taxTask: Task<Void, Never>?

    init(
        timeZone: TimeZone,
        loadPayouts: @escaping () async throws -> [PayoutAccountDTO],
        loadBanks: @escaping () async throws -> [BankDTO],
        settings: any SettingsService,
        compliance: any ComplianceService,
        load: @escaping () async throws -> PlanUsageDTO
    ) {
        self.timeZone = timeZone
        self.loadPayouts = loadPayouts
        self.loadBanks = loadBanks
        self.settings = settings
        self.compliance = compliance
        self.load = load
    }

    /// Mỗi lần mở tab. Đã có gói thì giữ khi tải lại lỗi. Task riêng: rời tab rồi quay lại ngay không làm mất lần tải.
    func refresh() async {
        let payout = refreshPayout()
        let settings = refreshSettings()
        let tax = refreshTax()
        await Task { await reload() }.value
        await payout.value
        await settings.value
        await tax.value
    }

    /// Vừa đổi ở T17 về thì lần tải cũ bị bỏ, không ghi đè.
    private func refreshPayout() -> Task<Void, Never> {
        payoutTask?.cancel()
        let task = Task {
            let row: PayoutRow
            do {
                if let primary = try await loadPayouts().first {
                    row = .primary(bank: bankShortName(try? await loadBanks(), primary.bankBin), bin: primary.bankBin, last4: last4(primary.accountNoMasked))
                } else {
                    row = .missing
                }
            } catch {
                row = .failed
            }
            if !Task.isCancelled { payout = row }
        }
        payoutTask = task
        return task
    }

    /// Như `refreshPayout`: vừa lưu ở T18, T19 về thì bỏ lần tải cũ.
    private func refreshSettings() -> Task<Void, Never> {
        settingsTask?.cancel()
        let task = Task { [settings] in
            async let dunning = settingRow { try await settings.dunning() }
            async let quiet = settingRow { try await checked(settings.quietHours()) }
            let (d, q) = await (dunning, quiet)
            if Task.isCancelled { return }
            self.dunning = d
            self.quiet = q
        }
        settingsTask = task
        return task
    }

    private func refreshTax() -> Task<Void, Never> {
        taxTask?.cancel()
        let task = Task { [compliance] in
            let value = try? await compliance.revenueBook(year: nil, page: 1, pageSize: 1)
            if !Task.isCancelled { tax = value.flatMap { highestAlerting($0.thresholds) } }
        }
        taxTask = task
        return task
    }

    private func reload() async {
        guard !loading else { return }
        loading = true
        defer { loading = false }
        failed = false
        do {
            plan = planView(try await load().plan, timeZone)
        } catch {
            failed = plan == nil
        }
    }
}
