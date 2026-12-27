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
            str(R.string.followup_many_title, listOf(f.shifts.distinctBy { it.studentId }.size)),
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

/** [counted]: khóa các lô gần nhất đã cộng vào [items]; để riêng vì thẻ về 0 hay đã đọc thì không còn chỗ giữ. */
@Serializable
private data class FollowUpBook(val items: List<AttendanceFollowUp> = emptyList(), val counted: List<String> = emptyList())

/** Việc cần báo của các buổi vừa gửi, giữ tới khi giáo viên đọc xong hộp ở T04 hoặc bấm "Đã hiểu" ở Hôm nay. */
class FollowUpStore(private val cache: JsonCache, private val owner: StateFlow<OutboxOwner?>) {
    private val mutex = Mutex()
    private val version = MutableStateFlow(0)
    private val json = Json { ignoreUnknownKeys = true }

    val items: Flow<List<AttendanceFollowUp>> = combine(owner, version) { o, _ -> o?.let { read(it).items }.orEmpty() }

    /** Dữ liệu không đọc được (dạng cũ) thì coi như trống. */
    private suspend fun read(o: OutboxOwner): FollowUpBook =
        cache.cached(KIND, o.userId, o.tenantId)?.json?.let { runCatching { json.decodeFromString(FollowUpBook.serializer(), it) }.getOrNull() } ?: FollowUpBook()

    // shortcut: LocalStore.cache() nuốt lỗi CSDL nên riêng lần ghi này lỗi thì mất thẻ báo lệch; cần chắc hơn thì cho cache() báo lỗi.
    private suspend fun write(o: OutboxOwner, book: FollowUpBook) {
        cache.cache(KIND, o.userId, o.tenantId, json.encodeToString(FollowUpBook.serializer(), book))
        version.value++
    }

    /**
     * Cộng lô [key] vào việc chưa đọc của cùng buổi: server trả chênh lệch theo từng lô, sửa đi rồi sửa lại thì về 0.
     * Lô đã cộng thì không cộng nữa. Trả việc đang lưu của buổi; `null` = không còn gì phải báo.
     */
    suspend fun add(o: OutboxOwner, key: String, item: AttendanceFollowUp): AttendanceFollowUp? = mutex.withLock {
        val book = read(o)
        val (same, others) = book.items.partition { it.sessionId == item.sessionId }
        if (key in book.counted) return same.firstOrNull()
        val merged = (same + item).reduce { a, b ->
            val shifts = (a.shifts + b.shifts).groupBy { it.studentId to it.month }.values.map { g -> g.last().copy(amount = g.sumOf { it.amount }) }
            b.copy(shifts = shifts.filter { it.amount != 0L }, notSaved = (a.notSaved + b.notSaved).distinct())
        }.takeIf { it.shifts.isNotEmpty() || it.notSaved.isNotEmpty() }
        write(o, FollowUpBook(others + listOfNotNull(merged), (book.counted + key).takeLast(COUNTED_MAX)))
        merged
    }

    suspend fun done(item: AttendanceFollowUp) {
        val o = owner.value ?: return
        mutex.withLock { read(o).let { write(o, it.copy(items = it.items - item)) } }
    }

    private companion object {
        const val KIND = "attendance_follow_ups"
        const val COUNTED_MAX = 50
    }
}
