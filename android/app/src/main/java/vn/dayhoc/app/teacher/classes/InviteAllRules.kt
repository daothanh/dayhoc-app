package vn.dayhoc.app.teacher.classes

import java.time.Instant
import vn.dayhoc.app.core.network.ApiError

/** Một phụ huynh chưa kích hoạt trong lớp. Em có hai phụ huynh là hai dòng, hai link. */
data class Invitee(
    val studentId: String,
    val studentName: String,
    val guardianId: String,
    val guardianName: String,
    val relation: String,
    val state: InviteState,
    val invitedDaysAgo: Long?,
    val action: InviteAction,
)

data class InvitePlan(
    /** Chưa mời và link hết hạn: tạo hàng loạt. */
    val toCreate: List<Invitee>,
    /** Đang giữ link còn hạn: không đụng tới, chỉ tạo lại khi giáo viên bấm từng người. */
    val invited: List<Invitee>,
    val activatedIds: Set<String>,
    /** (id, tên) học sinh chưa có phụ huynh. */
    val noGuardian: List<Pair<String, String>>,
) {
    val activated get() = activatedIds.size
}

fun invitePlan(roster: RosterDto, now: Instant): InvitePlan {
    val all = roster.items.flatMap { s ->
        s.guardians.map { g ->
            val state = inviteState(g.inviteStatus)
            val old = g.latestInvite?.takeIf { state != InviteState.NotInvited }
            Invitee(
                s.studentId, s.fullName, g.id, g.fullName, g.relation, state, daysSinceInvite(g.latestInvite, now),
                if (old != null) InviteAction.Resend(old.id) else InviteAction.Create(g.id),
            )
        }
    }
    return InvitePlan(
        toCreate = all.filter { it.state == InviteState.NotInvited || it.state == InviteState.Expired },
        invited = all.filter { it.state == InviteState.Invited },
        activatedIds = all.filter { it.state == InviteState.Activated }.map { it.guardianId }.toSet(),
        noGuardian = roster.items.filter { it.guardians.isEmpty() }.map { it.studentId to it.fullName },
    )
}

/** Trạng thái link của một dòng trong lần mở màn này. Link chỉ nằm trong bộ nhớ: server không trả lại lần hai. */
sealed interface LinkState {
    data object Waiting : LinkState
    data object Creating : LinkState

    /** [shared] `null` = chưa chia sẻ. */
    data class Ready(val invite: ShareInvite, val shared: ShareWay? = null) : LinkState

    /** Chưa tới lượt thì dừng: chắc chắn chưa tạo. */
    data object NotCreated : LinkState
    data object Failed : LinkState

    /** Mất phản hồi cả hai lần gửi: link có thể đã có trên server mà giáo viên chưa cầm. */
    data object Unsure : LinkState
    data object Activated : LinkState
    data object ReadOnly : LinkState

    /** Em đã nghỉ, gia đình hết quyền xem: mời lại cũng vậy tới khi em học lại. */
    data object FamilyEnded : LinkState
}

data class LinkRow(val who: Invitee, val state: LinkState)

/** Tạo hoặc gửi lại lời mời bị từ chối vì em đã nghỉ và gia đình hết quyền xem. */
fun familyAccessEnded(e: ApiError) = e is ApiError.Http && e.code == ApiError.CONFLICT_STALE && e.detailString("reason") == "family_access_ended"

/** Có nút tạo lại. */
fun canRetry(s: LinkState) = s == LinkState.NotCreated || s == LinkState.Failed || s == LinkState.Unsure

/** Rời màn là mất: link chưa chia sẻ, kể cả dòng chưa rõ đã tạo chưa (A6). */
fun unshared(links: List<LinkRow>) = links.filter { (it.state as? LinkState.Ready)?.let { r -> r.shared == null } ?: (it.state == LinkState.Unsure) }

/** Tên các em của [rows], mỗi em một lần. */
fun studentNames(rows: List<LinkRow>) = rows.distinctBy { it.who.studentId }.map { it.who.studentName }
