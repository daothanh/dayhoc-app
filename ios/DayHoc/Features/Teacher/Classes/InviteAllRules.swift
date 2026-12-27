import Foundation

// [T06i] Luật của màn mời phụ huynh cả lớp. Cùng ca kiểm thử với `InviteAllRulesTest` bên Android.

/// Một phụ huynh chưa kích hoạt trong lớp. Em có hai phụ huynh là hai dòng, hai link.
struct Invitee: Equatable, Identifiable, Sendable {
    let studentId: String
    let studentName: String
    let guardianId: String
    let guardianName: String
    let relation: String
    let state: InviteState
    let invitedDaysAgo: Int?
    let action: InviteAction
    var id: String { guardianId }
}

/// Học sinh chưa có phụ huynh.
struct Orphan: Equatable, Identifiable {
    let id: String
    let name: String
}

struct InvitePlan: Equatable {
    /// Chưa mời và link hết hạn: tạo hàng loạt.
    let toCreate: [Invitee]
    /// Đang giữ link còn hạn: không đụng tới, chỉ tạo lại khi giáo viên bấm từng người.
    let invited: [Invitee]
    let activatedIds: Set<String>
    let noGuardian: [Orphan]
}

func invitePlan(_ roster: RosterDTO, now: Date) -> InvitePlan {
    let all = roster.items.flatMap { s in
        s.guardians.map { g in
            let state = inviteState(g.inviteStatus)
            let old = state == .notInvited ? nil : g.latestInvite
            return Invitee(
                studentId: s.studentId, studentName: s.fullName, guardianId: g.id, guardianName: g.fullName, relation: g.relation, state: state,
                invitedDaysAgo: g.latestInvite.flatMap { parseInstant($0.expiresAt) }.map { daysSinceInvite(expiry: $0, now: now) },
                action: old.map { .resend(inviteId: $0.id) } ?? .create(guardianId: g.id)
            )
        }
    }
    return InvitePlan(
        toCreate: all.filter { $0.state == .notInvited || $0.state == .expired },
        invited: all.filter { $0.state == .invited },
        activatedIds: Set(all.filter { $0.state == .activated }.map(\.guardianId)),
        noGuardian: roster.items.filter { $0.guardians.isEmpty }.map { Orphan(id: $0.studentId, name: $0.fullName) }
    )
}

/// Cách đã chia sẻ một link.
enum ShareWay: Equatable { case sent, copied }

/// Trạng thái link của một dòng trong lần mở màn này. Link chỉ nằm trong bộ nhớ: server không trả lại lần hai.
enum LinkState: Equatable {
    case waiting, creating
    /// `shared` `nil` = chưa chia sẻ.
    case ready(ShareInvite, shared: ShareWay?)
    /// Chưa tới lượt thì dừng: chắc chắn chưa tạo.
    case notCreated
    case failed
    /// Mất phản hồi cả hai lần gửi: link có thể đã có trên server mà giáo viên chưa cầm.
    case unsure
    case activated, readOnly
    /// Em đã nghỉ, gia đình hết quyền xem: mời lại cũng vậy tới khi em học lại.
    case familyEnded
}

struct LinkRow: Equatable, Identifiable {
    var who: Invitee
    var state: LinkState
    var id: String { who.guardianId }
}

/// Tạo hoặc gửi lại lời mời bị từ chối vì em đã nghỉ và gia đình hết quyền xem.
func familyAccessEnded(_ error: APIError?) -> Bool {
    error?.kind == .http && error?.code == "CONFLICT_STALE" && error?.reason == "family_access_ended"
}

/// Có nút tạo lại.
func canRetry(_ s: LinkState) -> Bool { s == .notCreated || s == .failed || s == .unsure }

/// Rời màn là mất: link chưa chia sẻ, kể cả dòng chưa rõ đã tạo chưa (A6).
func unshared(_ links: [LinkRow]) -> [LinkRow] {
    links.filter { if case .ready(_, let shared) = $0.state { shared == nil } else { $0.state == .unsure } }
}

/// Tên các em của `rows`, mỗi em một lần.
func studentNames(_ rows: [LinkRow]) -> [String] {
    var seen: Set<String> = []
    return rows.filter { seen.insert($0.who.studentId).inserted }.map(\.who.studentName)
}
