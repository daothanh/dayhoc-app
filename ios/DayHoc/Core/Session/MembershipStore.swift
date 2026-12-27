import Foundation
import Observation

// DTO viết tay theo teachhub-backend/contracts/openapi.json (tag me, tenancy, app-config).

enum Roles {
    static let teacher = "tenant_owner"
    static let parent = "parent"
    static let student = "student"
    static let all = [teacher, parent, student]

    static func name(_ role: String) -> LocalizedStringResource {
        switch role {
        case teacher: "role.teacher"
        case parent: "role.parent"
        default: "role.student"
        }
    }

    static func description(_ role: String) -> LocalizedStringResource {
        switch role {
        case teacher: "role.teacherDesc"
        case parent: "role.parentDesc"
        default: "role.studentDesc"
        }
    }
}

private struct ActiveMembershipRequest: Encodable, Sendable { let membershipId: String }
private struct AddRoleRequest: Encodable, Sendable { let role: String }
private struct EmptyBody: Encodable, Sendable {}

struct AppConfigDTO: Decodable, Sendable {
    struct MinVersion: Decodable, Sendable {
        let android: String
        let ios: String
    }

    let minSupportedVersion: MinVersion
}

struct CenterWaitlistRequest: Encodable, Equatable, Sendable {
    let centerName: String
    let teacherCount: Int
}

/// Múi giờ để tính "hôm nay", giờ buổi và tuần lịch: múi giờ tenant của vai trò; không có hoặc không hợp lệ thì múi giờ máy.
func tenantTimeZone(_ membership: MembershipDTO?, device: TimeZone = .autoupdatingCurrent) -> TimeZone {
    membership?.timezone.flatMap(TimeZone.init(identifier:)) ?? device
}

/// `true` khi `current` thấp hơn `minimum` theo `major.minor.patch`; phần `-beta`, `+12` bị bỏ, số lạ coi là 0.
func isVersionBelow(_ current: String, _ minimum: String) -> Bool {
    func parts(_ v: String) -> [Int] {
        let core = v.split(whereSeparator: { $0 == "-" || $0 == "+" }).first.map(String.init) ?? ""
        let p = core.split(separator: ".").map { Int($0) ?? 0 }
        return (0..<3).map { $0 < p.count ? p[$0] : 0 }
    }
    let a = parts(current), b = parts(minimum)
    for i in 0..<3 where a[i] != b[i] { return a[i] < b[i] }
    return false
}

/// Vai trò của người dùng và vai trò đang mở (Technical Spec 3.7, US-0.10, US-0.11).
/// Đổi vai trò không đổi JWT: chỉ đổi `active`, lưu id trên máy và báo `PUT /me/active-membership`.
@Observable @MainActor
final class MembershipStore {
    private(set) var items: [MembershipDTO] = []
    private(set) var active: MembershipDTO?
    /// Đã có vai trò trong tiến trình này (phân biệt với người chưa có vai trò nào).
    private(set) var loaded = false
    /// Đang dùng bản lưu, chưa tải lại được (mất mạng, server lỗi).
    private(set) var stale = false
    /// Vai trò đang mở vừa biến mất khỏi danh sách của người dùng (bị thu hồi): shell báo rồi rời vai trò đó.
    var removed: MembershipDTO?
    /// Shell đăng ký để rời vai trò ngay khi `load()` thấy vai trò đang mở đã bị thu hồi.
    @ObservationIgnored var onRemoved: ((MembershipDTO) -> Void)?
    /// Đếm số lần bản mới từ server thay bản lưu: dữ liệu đang hiện nên tải lại.
    private(set) var refreshes = 0

    private let api: APIClient
    private let defaults: UserDefaults
    /// Bản lưu vai trò để mở app khi mất mạng.
    private let cache: (any JsonCache)?
    /// Chờ mạng chừng này rồi vào bằng bản lưu.
    private let wait: Duration
    /// `Idempotency-Key` của lần thêm Giáo viên đang dở: giữ qua các lần thử lại sau lỗi mạng
    /// để `POST /workspaces` không tạo hai tenant.
    @ObservationIgnored private var workspaceKey: String?
    /// Như `workspaceKey` cho `POST /me/roles`, theo vai trò.
    @ObservationIgnored private var roleKeys: [String: String] = [:]

    /// Lần báo vai trò gần nhất; lần sau chờ nó xong rồi mới gửi.
    @ObservationIgnored private var reporting: Task<Void, Never>?

    /// Thứ tự các lần tải: kết quả về muộn không ghi đè lần tải sau hay phiên mới.
    @ObservationIgnored private var turns = 0
    @ObservationIgnored private var publishedTurn = 0

    private static let activeKey = "active_membership_id"
    private static let cacheKind = "memberships"

    init(api: APIClient, defaults: UserDefaults = .standard, cache: (any JsonCache)? = nil, wait: Duration = APIError.cacheWait) {
        self.api = api
        self.defaults = defaults
        self.cache = cache
        self.wait = wait
    }

    /// Tải vai trò từ server, thay bản đang dùng và bản lưu.
    func load() async throws {
        turns += 1
        let turn = turns
        let user = cache?.userId()
        let res: MembershipsDTO = try await api.request("GET", "me/memberships")
        // Hết phiên giữa chừng: không ghi vai trò của người cũ.
        try Task.checkCancellation()
        guard turn > publishedTurn else { return }
        publishedTurn = turn
        let old = active
        show(res)
        if stale { refreshes += 1 }
        stale = false
        if let old, !res.items.contains(where: { $0.id == old.id }) {
            removed = old
            onRemoved?(old)
        }
        guard let cache, let user, let data = try? JSONEncoder().encode(res) else { return }
        await cache.cache(kind: Self.cacheKind, userId: user, tenantId: "", json: String(decoding: data, as: UTF8.self))
        await cache.keepTenants(userId: user, tenantIds: Set(res.items.compactMap(\.tenantId)))
    }

    /// Vào app (D1): bản mới, hoặc bản lưu khi mất mạng, server lỗi hay quá `wait`. Lần tải chậm vẫn chạy tiếp và tự thay bản lưu.
    func open() async throws {
        let since = publishedTurn
        let fresh = Task { try await load() }
        guard let saved = await readCache() else { return try await fresh.value }
        do {
            try await value(of: fresh, within: wait)
        } catch let error as APIError where error.allowsCache {
            if loaded, !stale { return }
            // Đã đăng xuất trong lúc chờ (`clear`): bản lưu là của người trước.
            guard publishedTurn == since else { throw error }
            show(saved)
            stale = true
        }
    }

    /// Còn dùng bản lưu thì tải lại: ngay khi được gọi, khi mạng đổi, và đều đặn vì server có thể vừa hết lỗi.
    func keepFresh(online: AsyncStream<Bool>, every: Duration = .seconds(30)) async {
        var retry: Task<Void, Never>?
        defer { retry?.cancel() }
        for await _ in online {
            retry?.cancel()
            retry = Task {
                while stale, !Task.isCancelled {
                    try? await load()
                    if stale { try? await Task.sleep(for: every) }
                }
            }
        }
    }

    /// Vai trò mở lại: vai trò đang mở, rồi lần chọn trên máy này, rồi lần dùng gần nhất trên server, rồi vai trò duy nhất.
    private func show(_ res: MembershipsDTO) {
        func byId(_ id: String?) -> MembershipDTO? { res.items.first { $0.id == id } }
        items = res.items
        active = byId(active?.id) ?? byId(defaults.string(forKey: Self.activeKey)) ?? byId(res.lastMembershipId)
            ?? (res.items.count == 1 ? res.items.first : nil)
        loaded = true
    }

    private func readCache() async -> MembershipsDTO? {
        guard let cache, let user = cache.userId(),
              let json = await cache.cached(kind: Self.cacheKind, userId: user, tenantId: "")?.json else { return nil }
        return try? JSONDecoder().decode(MembershipsDTO.self, from: Data(json.utf8))
    }

    /// Lời gọi theo vai trò trả 404: vai trò đã bị thu hồi. Tải lại danh sách để rời nó (`removed`).
    func onRoleError(_ error: APIError) {
        guard error.kind == .http, error.status == 404 else { return }
        Task { _ = try? await load() }
    }

    func select(_ membership: MembershipDTO) {
        active = membership
        defaults.set(membership.id, forKey: Self.activeKey)
        // Lỗi bỏ qua: máy này vẫn dùng vai trò vừa chọn, server chỉ dùng nó để mở app trên máy mới.
        let previous = reporting
        reporting = Task {
            _ = await previous?.value
            guard let id = active?.id else { return }
            do {
                try await api.send("PUT", "me/active-membership", body: ActiveMembershipRequest(membershipId: id))
            } catch let error as APIError {
                onRoleError(error)
            } catch {}
        }
    }

    /// Thêm vai trò rồi mở nó. Giáo viên = `POST /workspaces`; Phụ huynh, Học sinh = `POST /me/roles`.
    @discardableResult
    func addRole(_ role: String) async throws -> MembershipDTO {
        var posted = false
        do {
            if role == Roles.teacher {
                let key = workspaceKey ?? UUID().uuidString.lowercased()
                workspaceKey = key
                try await api.send("POST", "workspaces", body: EmptyBody(), headers: ["Idempotency-Key": key])
            } else {
                let key = roleKeys[role] ?? UUID().uuidString.lowercased()
                roleKeys[role] = key
                try await api.send("POST", "me/roles", body: AddRoleRequest(role: role), headers: ["Idempotency-Key": key])
            }
            posted = true
            try await load()
            // Chưa thấy vai trò mới thì coi như chưa xong và giữ khóa: bấm lại được server phát lại kết quả cũ.
            guard let created = items.first(where: { $0.role == role }) else { throw APIError(kind: .invalidResponse) }
            select(created)
            workspaceKey = nil
            roleKeys[role] = nil
            return created
        } catch {
            // 409: vai trò có thể đã được tạo ở lần trước (mất phản hồi). Tải lại, có thì mở luôn.
            if !posted, (error as? APIError)?.status == 409, (try? await load()) != nil,
               let existing = items.first(where: { $0.role == role }) {
                workspaceKey = nil
                roleKeys[role] = nil
                select(existing)
                return existing
            }
            // Server từ chối hẳn (409, 422…): lần sau là lệnh mới.
            if !posted, (error as? APIError)?.retryable != true {
                workspaceKey = nil
                roleKeys[role] = nil
            }
            throw error
        }
    }

    /// Người dùng đổi ý (chọn vai trò khác): lần thêm Giáo viên sau là lệnh mới.
    func resetPendingAdd() {
        workspaceKey = nil
        roleKeys = [:]
    }

    /// Đăng xuất hoặc hết phiên: quên vai trò của phiên này.
    func clear() {
        workspaceKey = nil
        roleKeys = [:]
        turns += 1
        publishedTurn = turns
        items = []
        active = nil
        loaded = false
        stale = false
        removed = nil
        reporting?.cancel()
        reporting = nil
        defaults.removeObject(forKey: Self.activeKey)
    }
}
