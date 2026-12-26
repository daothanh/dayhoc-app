package vn.dayhoc.app.teacher.more

import java.time.LocalDate
import java.time.ZoneId
import vn.dayhoc.app.core.format.toInstantOrNull

enum class PlanKind { Free, Pro, Trial }

/** Gói Miễn phí không có hạn: [until], [daysLeft] luôn `null`. */
data class PlanView(val kind: PlanKind, val until: LocalDate? = null, val daysLeft: Int? = null)

/** Trạng thái lạ của server thì xét theo `code`. */
fun planView(plan: PlanDto, zone: ZoneId): PlanView {
    val kind = when {
        plan.status == "trialing" -> PlanKind.Trial
        plan.code == "pro" -> PlanKind.Pro
        else -> return PlanView(PlanKind.Free)
    }
    return PlanView(kind, plan.currentPeriodEnd?.let(::toInstantOrNull)?.atZone(zone)?.toLocalDate(), plan.daysLeft)
}
