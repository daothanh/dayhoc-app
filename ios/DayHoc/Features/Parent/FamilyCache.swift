import Foundation

/// Điểm của một con và lúc tải.
struct GradesCopy: Codable, Equatable, Sendable {
    let data: FamilyGradesDTO
    let at: Date
}

private struct FamilyCopy: Codable, Sendable {
    var children: [FamilyStudentDTO] = []
    var grades: [String: GradesCopy] = [:]
}

/// Danh sách con và điểm từng con trên máy để xem khi mất mạng (L11). Nằm chung một dòng của `JsonCache` (CSDL mã hóa) để con bị gỡ thì
/// điểm của con đó mất cùng lúc; theo người dùng, xóa khi đăng xuất. `user` lấy bằng `userId()` trước khi gọi mạng: kết quả về muộn không
/// ghi cho người đăng nhập sau.
@MainActor
final class FamilyCache {
    private static let kind = "family"
    private let cache: any JsonCache
    private let now: () -> Date
    /// Lần ghi cuối: đọc rồi ghi là hai bước nên các lần ghi phải xếp hàng.
    private var last: Task<Void, Never>?

    init(_ cache: any JsonCache, now: @escaping () -> Date = { .now }) {
        self.cache = cache
        self.now = now
    }

    func userId() -> String? { cache.userId() }

    /// `nil` = chưa có con nào trên máy.
    func children() async -> [FamilyStudentDTO]? {
        await read(userId()).flatMap { $0.children.isEmpty ? nil : $0.children }
    }

    func grades(_ studentId: String) async -> GradesCopy? { await read(userId())?.grades[studentId] }

    /// Con không còn trong `children` thì mất luôn điểm đã lưu.
    func saveChildren(_ user: String?, _ children: [FamilyStudentDTO]) async {
        let ids = Set(children.map(\.id))
        await edit(user) {
            $0.children = children
            $0.grades = $0.grades.filter { ids.contains($0.key) }
        }
    }

    func saveGrades(_ user: String?, _ studentId: String, _ data: FamilyGradesDTO) async {
        let copy = GradesCopy(data: data, at: now())
        await edit(user) { $0.grades[studentId] = copy }
    }

    func forgetGrades(_ user: String?, _ studentId: String) async { await edit(user) { $0.grades[studentId] = nil } }

    func clear(_ user: String?) async { await edit(user) { $0 = FamilyCopy() } }

    /// Task riêng: rời màn giữa chừng vẫn ghi xong, dữ liệu phải xóa không được sót lại.
    private func edit(_ user: String?, _ change: @escaping (inout FamilyCopy) -> Void) async {
        guard let user else { return }
        let task = Task { [cache, last] in
            await last?.value
            var copy = await read(user) ?? FamilyCopy()
            change(&copy)
            await cache.save(copy, kind: Self.kind, userId: user, tenantId: "")
        }
        last = task
        await task.value
    }

    private func read(_ user: String?) async -> FamilyCopy? {
        guard let user else { return nil }
        return await cache.load(FamilyCopy.self, kind: Self.kind, userId: user, tenantId: "")?.value
    }
}
