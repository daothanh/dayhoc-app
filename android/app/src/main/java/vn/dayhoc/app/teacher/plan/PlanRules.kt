package vn.dayhoc.app.teacher.plan

import java.time.ZoneId
import java.time.ZonedDateTime
import vn.dayhoc.app.R
import vn.dayhoc.app.core.format.toInstantOrNull
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.onboarding.Snack

enum class PlanKind { Free, Trial, Pro, Expired }

/** Gói để hiện ở tab Thêm và T14. Mọi số là của server; giới hạn `null` = không giới hạn. */
data class PlanView(
    val kind: PlanKind,
    /** Ngày giờ hết hạn theo múi giờ tenant. */
    val endsAt: ZonedDateTime? = null,
    val daysLeft: Int? = null,
    val trialAvailable: Boolean = false,
    val maxClasses: Int? = null,
    val maxStudents: Int? = null,
    val classes: Int = 0,
    val students: Int = 0,
    val readOnlyClasses: Int = 0,
) {
    val isPro get() = kind == PlanKind.Trial || kind == PlanKind.Pro
    val canTry get() = trialAvailable && !isPro
    val soon get() = isPro && daysLeft != null && daysLeft <= SOON_DAYS
}

private const val SOON_DAYS = 7

/** Trạng thái lạ của server thì xét theo `code`. */
val PlanUsageDto.isPro get() = plan.status == "trialing" || plan.code == "pro"

val PlanUsageDto.canTry get() = plan.trialAvailable && !isPro

fun planView(dto: PlanUsageDto, zone: ZoneId) = PlanView(
    kind = when {
        dto.plan.status == "trialing" -> PlanKind.Trial
        dto.isPro -> PlanKind.Pro
        dto.plan.status == "expired" -> PlanKind.Expired
        else -> PlanKind.Free
    },
    endsAt = dto.plan.currentPeriodEnd?.let(::toInstantOrNull)?.atZone(zone),
    daysLeft = dto.plan.daysLeft,
    trialAvailable = dto.plan.trialAvailable,
    maxClasses = dto.limits.maxActiveClasses,
    maxStudents = dto.limits.maxActiveStudents,
    classes = dto.usage.activeClasses,
    students = dto.usage.activeStudents,
    readOnlyClasses = dto.readOnly.classCount,
)

/** Lệnh gặp giới hạn gói. [ReturnPreview]: 402 ngay lúc xem trước, chưa có gì để tự lưu. */
enum class LimitKind { Class, Student, ReturnPreview, Return, Import }

/** [over] = số vượt; [count] = số em của lệnh (em chưa lưu, hoặc em mới trong file). */
data class PlanLimit(val kind: LimitKind, val limit: Int, val current: Int, val over: Int, val count: Int = 1)

fun isPlanLimit(e: ApiError): Boolean = e is ApiError.Http && e.code == ApiError.PLAN_LIMIT_EXCEEDED

/** Số của hộp thoại, từ chi tiết 402. [unsaved]: thêm nhiều em lưu từng em nên server chỉ biết em đang gửi. */
fun planLimit(e: ApiError, kind: LimitKind, unsaved: Int = 1): PlanLimit {
    val http = e as? ApiError.Http
    val limit = http?.detailInt("limit") ?: 0
    val current = http?.detailInt("current") ?: 0
    val adding = maxOf(http?.detailInt("attempted") ?: 1, unsaved)
    return PlanLimit(kind, limit, current, over = current + adding - limit, count = adding)
}

/** [archive]: kèm phần hướng dẫn lưu trữ lớp. */
data class LimitText(val title: String, val body: List<String>, val archive: Boolean = false)

/** Chữ của hộp thoại chạm giới hạn; [usage] `null` = chưa kiểm tra được quyền dùng thử, chỉ có tiêu đề và tình trạng. */
fun limitText(l: PlanLimit, usage: PlanUsageDto?, str: (id: Int, args: List<Any>) -> String): LimitText {
    val expired = usage?.plan?.status == "expired"
    val used = usage != null && !usage.canTry
    if (l.kind == LimitKind.Class) {
        return LimitText(
            str(if (expired) R.string.plan_limit_class_title_expired else R.string.plan_limit_class_title, listOf(l.limit)),
            if (used) {
                listOf(str(R.string.plan_limit_class_used, listOf(l.current, l.over)))
            } else {
                listOfNotNull(str(R.string.plan_limit_class_now, listOf(l.current, l.over)), if (usage != null) str(R.string.plan_limit_class_try, emptyList()) else null)
            },
            archive = used,
        )
    }
    val many = l.kind == LimitKind.Student && l.count > 1
    val now = when {
        l.kind == LimitKind.Import -> str(R.string.plan_limit_import_now, listOf(l.current, l.count, l.over))
        many -> str(R.string.plan_limit_students_now, listOf(l.current, l.count, l.over))
        l.kind == LimitKind.Student -> str(R.string.plan_limit_student_now, listOf(l.current, l.over))
        else -> str(R.string.plan_limit_return_now, listOf(l.current, l.over))
    }
    val next = when {
        usage == null -> null
        used -> str(if (l.kind == LimitKind.Import) R.string.plan_limit_import_used else R.string.plan_limit_student_used, listOf(l.over))
        else -> listOfNotNull(
            str(R.string.plan_limit_student_try, emptyList()),
            when {
                many -> str(R.string.plan_limit_auto_students, listOf(l.count))
                l.kind == LimitKind.Student -> str(R.string.plan_limit_auto_student, emptyList())
                l.kind == LimitKind.Return -> str(R.string.plan_limit_auto_return, emptyList())
                l.kind == LimitKind.Import -> str(R.string.plan_limit_auto_import, emptyList())
                else -> null
            },
        ).joinToString(" ")
    }
    return LimitText(
        str(if (expired) R.string.plan_limit_student_title_expired else R.string.plan_limit_student_title, listOf(l.limit)),
        listOfNotNull(now, next),
    )
}

enum class TrialProblem {
    /** Lệnh có thể đã vào server; bấm lại thì gửi cùng khóa. */
    Unsure,

    /** Chưa gửi được. */
    Offline,

    /** Server đang xử lý lần gửi trước, app đang tự chờ. */
    InProgress,

    /** Gói vừa đổi ở nơi khác mà không phải Pro. */
    Changed,
    RateLimited,
    Failed,
}

/** Dòng báo trên nút lưu, sau khi hộp thoại đóng. */
sealed interface SaveNote {
    data object Later : SaveNote

    /** Để sau khi chưa rõ đã bật dùng thử chưa. */
    data object LaterUnsure : SaveNote
    data object Saving : SaveNote

    /** Pro đã bật, server không nhận nội dung. */
    data class Rejected(val reason: Snack) : SaveNote

    /** Lớp đã có trên server, lịch hoặc học phí bị từ chối. */
    data class ClassPartly(val reason: Snack) : SaveNote

    /** Lệnh lưu mất phản hồi. */
    data object Unsure : SaveNote

    /** Thêm nhiều em, dừng giữa chừng khi Pro đã bật. */
    data object Partly : SaveNote
}
