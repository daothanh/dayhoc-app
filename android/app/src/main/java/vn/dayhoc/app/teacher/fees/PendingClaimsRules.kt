package vn.dayhoc.app.teacher.fees

import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import vn.dayhoc.app.core.format.toInstantOrNull

// Luật của mục "Phụ huynh báo đã chuyển" ở T11.

private const val COLLAPSED = 3
private val TIME_DM = DateTimeFormatter.ofPattern("HH:mm dd/MM")
private val TIME_DMY = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy")

/** Trên ba dòng thì gộp, giữ các lần báo lâu nhất. */
fun visibleClaims(items: List<PendingClaimDto>, expanded: Boolean): List<PendingClaimDto> = if (expanded) items else items.take(COLLAPSED)

/** "08:05 05/12"; khác năm nay thì thêm năm. [today] theo múi giờ tenant. */
fun claimedAt(createdAt: String, today: LocalDate, zone: ZoneId): String? =
    toInstantOrNull(createdAt)?.atZone(zone)?.let { (if (it.year == today.year) TIME_DM else TIME_DMY).format(it) }
