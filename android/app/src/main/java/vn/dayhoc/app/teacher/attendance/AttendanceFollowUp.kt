package vn.dayhoc.app.teacher.attendance

import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import vn.dayhoc.app.R
import vn.dayhoc.app.core.format.formatVnd
import vn.dayhoc.app.core.localdb.JsonCache

/** Học phí của em đã nghỉ bị lệch vì sửa điểm danh; [month] `YYYY-MM` = tự vào hóa đơn tháng đó, `null` = giáo viên tự xử lý (C12). */
@Serializable
data class FeeShift(val studentId: String, val name: String, val amount: Long, val month: String? = null)

/** Việc giáo viên cần biết sau khi một buổi đã lưu. [notSaved]: em không còn trong lớp nên không ghi được (C9). */
@Serializable
data class AttendanceFollowUp(
    val sessionId: String,
    val sessionDate: String,
    val shifts: List<FeeShift> = emptyList(),
    val notSaved: List<String> = emptyList(),
) {
    /** Chỉ báo thoáng qua là đủ: không ai phải làm gì. */
    val brief get() = notSaved.isEmpty() && shifts.size == 1 && shifts.single().month != null

    /** Có em phải tự xử lý tiền với phụ huynh. */
    val byHand get() = shifts.filter { it.month == null }
}

/** `null` = không có gì phải báo. */
fun followUpOf(sessionDate: String, result: SyncResultDto, nameOf: (studentId: String) -> String?): AttendanceFollowUp? {
    val shifts = result.adjustments.filter { it.amount != 0L }.map { FeeShift(it.studentId, nameOf(it.studentId).orEmpty(), it.amount, it.appliesToMonth) }.filter { it.name.isNotEmpty() }
    val notSaved = rejectedStudentIds(result.results).mapNotNull(nameOf)
    return AttendanceFollowUp(result.sessionId, sessionDate, shifts, notSaved).takeIf { shifts.isNotEmpty() || notSaved.isNotEmpty() }
}

data class FollowUpText(val title: String, val body: String)

private val DAY = DateTimeFormatter.ofPattern("dd/MM")

/** Câu cho hộp ở T04 và thẻ ở Hôm nay; có thể gồm cả phần không ghi được lẫn phần lệch học phí. */
fun followUpTexts(f: AttendanceFollowUp, str: (Int, List<Any>) -> String): List<FollowUpText> {
    val day = runCatching { LocalDate.parse(f.sessionDate).format(DAY) }.getOrDefault(f.sessionDate)
    fun month(m: String) = runCatching { "%02d".format(YearMonth.parse(m).monthValue) }.getOrDefault(m)
    val one = f.shifts.singleOrNull()
    val shift = when {
        f.shifts.isEmpty() -> null
        one != null && one.month != null ->
            FollowUpText(str(if (one.amount < 0) R.string.followup_applies_minus else R.string.followup_applies_plus, listOf(one.name, month(one.month))), "")
        one != null -> FollowUpText(
            str(R.string.followup_one_title, listOf(one.name, formatVnd(abs(one.amount)))),
            str(if (one.amount < 0) R.string.followup_one_minus else R.string.followup_one_plus, listOf(day, formatVnd(abs(one.amount)))),
        )
        else -> FollowUpText(
            str(R.string.followup_many_title, listOf(f.shifts.size)),
            (
                f.shifts.map { s ->
                    val amount = formatVnd(abs(s.amount))
                    if (s.month != null) {
                        str(if (s.amount < 0) R.string.followup_line_applies_minus else R.string.followup_line_applies_plus, listOf(s.name, amount, month(s.month)))
                    } else {
                        str(if (s.amount < 0) R.string.followup_line_minus else R.string.followup_line_plus, listOf(s.name, amount))
                    }
                } + listOfNotNull(str(R.string.followup_by_hand, emptyList()).takeIf { f.byHand.isNotEmpty() })
                ).joinToString("\n"),
        )
    }
    val dropped = f.notSaved.takeIf { it.isNotEmpty() }?.joinToString()?.let {
        FollowUpText(str(R.string.followup_not_saved_title, listOf(it, day)), str(R.string.followup_not_saved_body, listOf(it)))
    }
    return listOfNotNull(dropped, shift)
}

/** Việc của các buổi gửi nền xong khi T04 đã đóng, giữ tới khi giáo viên bấm "Đã hiểu". */
class FollowUpStore(private val cache: JsonCache, private val owner: StateFlow<OutboxOwner?>) {
    private val mutex = Mutex()
    private val version = MutableStateFlow(0)
    private val json = Json { ignoreUnknownKeys = true }
    private val list = ListSerializer(AttendanceFollowUp.serializer())

    val items: Flow<List<AttendanceFollowUp>> = combine(owner, version) { o, _ -> o?.let { read(it) }.orEmpty() }

    private suspend fun read(o: OutboxOwner): List<AttendanceFollowUp> =
        cache.cached(KIND, o.userId, o.tenantId)?.json?.let { runCatching { json.decodeFromString(list, it) }.getOrNull() }.orEmpty()

    private suspend fun change(o: OutboxOwner, f: (List<AttendanceFollowUp>) -> List<AttendanceFollowUp>) = mutex.withLock {
        cache.cache(KIND, o.userId, o.tenantId, json.encodeToString(list, f(read(o))))
        version.value++
    }

    suspend fun add(o: OutboxOwner, item: AttendanceFollowUp) = change(o) { it - item + item }

    suspend fun done(item: AttendanceFollowUp) {
        owner.value?.let { o -> change(o) { it - item } }
    }

    private companion object {
        const val KIND = "attendance_follow_ups"
    }
}
