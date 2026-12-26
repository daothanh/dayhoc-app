import Foundation
import Observation

/// [T11d] Công nợ của một học sinh, chỉ xem. Cùng ca kiểm thử với `StudentDebtViewModelTest` bên Android.
@Observable @MainActor
final class StudentDebtModel {
    /// `nil` = đang tải lần đầu, trừ khi `failed` hoặc `notFound`.
    private(set) var debt: StudentDebtDTO?
    private(set) var failed = false
    private(set) var notFound = false
    /// Tải lại lỗi khi đã có dữ liệu: màn báo rồi gọi `refreshErrorShown()`. Tải lại lần nữa thì xóa.
    private(set) var refreshError = false

    private let source: any ReceivablesDataSource
    private let studentId: String
    @ObservationIgnored private var task: Task<Void, Never>?

    init(source: any ReceivablesDataSource, studentId: String) {
        self.source = source
        self.studentId = studentId
    }

    /// Màn gọi mỗi lần hiện ra (mở, quay về từ T10a) và khi Thử lại. Bỏ lượt đang bay: số trong đó có thể đã cũ.
    func refresh() async {
        task?.cancel()
        failed = false
        notFound = false
        refreshError = false
        let t = Task { await load() }
        task = t
        await t.value
    }

    private func load() async {
        do {
            let fresh = try await source.studentDebt(studentId: studentId)
            if Task.isCancelled { return }
            debt = fresh
        } catch {
            if Task.isCancelled { return }
            if (error as? APIError)?.status == 404 {
                debt = nil
                notFound = true
            } else if debt != nil {
                refreshError = true
            } else {
                failed = true
            }
        }
    }

    func refreshErrorShown() { refreshError = false }
}
