package vn.dayhoc.app.teacher.grades

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.dayhoc.app.core.format.savedAtText
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.resourceStr

private val DAY = LocalDate.of(2026, 11, 12)
private val FORM = GradeFields(name = "Kiểm tra 15 phút", date = DAY)

// iOS phải có cùng ca.
class GradesRulesTest {
    @Test
    fun `dong dau diem co loai, ngay, he so, thang, so em gom em da roi lop`() {
        assertEquals("Kiểm tra · 05/11/2026 · hệ số 1\nThang 10 · Chưa nhập điểm", gradeItemSubtitle(gradeItem(), resourceStr))
        assertEquals(
            "Thi thử · 31/10/2026 · hệ số 1,5\nThang 100 · 17 em có điểm",
            gradeItemSubtitle(gradeItem(kind = "mock_exam", date = "2026-10-31", scale = 100.0, weight = 1.5, graded = 17), resourceStr),
        )
        assertEquals(
            "Bài tập · 05/11/2026 · hệ số 1\nThang 8,25 · 19 em có điểm, gồm 1 em đã rời lớp",
            gradeItemSubtitle(gradeItem(kind = "homework", scale = 8.25, graded = 19, left = 1), resourceStr),
        )
        // Chỉ có nhận xét vẫn là chưa nhập điểm.
        assertTrue(gradeItemSubtitle(gradeItem(comments = 3), resourceStr).endsWith("Chưa nhập điểm"))
    }

    @Test
    fun `loai la, ngay hong va truong la khong lam hong danh sach`() {
        assertEquals("abc · hệ số 1\nThang 10 · Chưa nhập điểm", gradeItemSubtitle(gradeItem(kind = "quiz_v9", date = "abc"), resourceStr))
        val d = Json { ignoreUnknownKeys = true }.decodeFromString<GradeItemListDto>(
            """{"items":[{"id":"g1","classId":"c1","name":"A","kind":"quiz_v9","date":"2026-11-05","scale":10,"weight":1.5,"moi":true}]}""",
        ).items.single()
        assertEquals(GradeItemDto("g1", "A", "quiz_v9", "2026-11-05", 10.0, 1.5), d)
        assertFalse(d.scaleLocked)
    }

    @Test
    fun `hop thoai xoa neu so em, em da roi lop, nhan xet`() {
        assertEquals("Chưa em nào có điểm.", deleteBody(gradeItem(), resourceStr))
        assertEquals("Chưa em nào có điểm. 3 nhận xét đã ghi cũng bị xóa.", deleteBody(gradeItem(comments = 3), resourceStr))
        val warning = "Phụ huynh sẽ không còn thấy điểm và nhận xét này, trung bình của các em được tính lại. Xóa rồi không lấy lại được."
        assertEquals("15 em đang có điểm. $warning", deleteBody(gradeItem(graded = 15, comments = 3), resourceStr))
        assertEquals("19 em đang có điểm, gồm 1 em đã rời lớp. $warning", deleteBody(gradeItem(graded = 19, left = 1), resourceStr))
    }

    @Test
    fun `A1 mac dinh kiem tra, thang 10, he so 1 va gioi han tung o`() {
        assertEquals(GradeFields("", "test", DAY, "10", "1"), GradeFields(date = DAY))
        assertEquals(mapOf(GradeField.Name to GradeFieldError.NameEmpty), gradeErrors(FORM.copy(name = "  ")))
        assertTrue(gradeErrors(FORM.copy(name = "a".repeat(120) + " ")).isEmpty())
        assertEquals(GradeFieldError.NameLong, gradeErrors(FORM.copy(name = "a".repeat(121)))[GradeField.Name])
        listOf("100", "0,01", "8,25", "5,", ",5").forEach { assertTrue(it, gradeErrors(FORM.copy(scale = it)).isEmpty()) }
        listOf("", ",", "0", "0,00", "100,01", "101").forEach { assertEquals(it, GradeFieldError.Range, gradeErrors(FORM.copy(scale = it))[GradeField.Scale]) }
        assertEquals(GradeFieldError.Decimals, gradeErrors(FORM.copy(scale = "9,125"))[GradeField.Scale])
        assertTrue(gradeErrors(FORM.copy(weight = "10")).isEmpty())
        assertEquals(GradeFieldError.Range, gradeErrors(FORM.copy(weight = "10,5"))[GradeField.Weight])
        // Thứ tự lỗi là thứ tự ô, để cuộn tới ô đầu tiên.
        assertEquals(listOf(GradeField.Name, GradeField.Scale, GradeField.Weight), gradeErrors(FORM.copy(name = "", scale = "0", weight = "0")).keys.toList())
    }

    @Test
    fun `o so nhan cham va phay, luon hien phay`() {
        assertEquals("8,25", decimalInput("8.25"))
        assertEquals("8,25", decimalInput("8,2,5"))
        assertEquals("10", decimalInput("1a0 -"))
        assertEquals("1,000", decimalInput("1.000"))
    }

    @Test
    fun `tao gui du truong, sua chi gui truong doi`() {
        assertEquals("""{"name":"Kiểm tra 15 phút","kind":"test","date":"2026-11-12","scale":10.0,"weight":1.0}""", gradeBody(null, FORM).toString())
        val base = gradeItem()
        val same = gradeFieldsOf(base, DAY)
        assertEquals("{}", gradeBody(base, same).toString())
        // Cùng giá trị nhưng gõ khác thì không phải là đổi.
        assertEquals("{}", gradeBody(base, same.copy(name = " Kiểm tra 15 phút ", scale = "10,0")).toString())
        assertEquals("""{"kind":"homework","weight":2.5}""", gradeBody(base, same.copy(kind = "homework", weight = "2,5")).toString())
        assertNull(gradeBody(base, same.copy(weight = "0")))
        // Loại lạ của máy chủ: giữ nguyên khi giáo viên không đổi.
        val odd = gradeItem(kind = "quiz_v9")
        assertEquals("{}", gradeBody(odd, gradeFieldsOf(odd, DAY)).toString())
    }

    @Test
    fun `chi 404, 422, 409 khong phai dang xu ly moi cho biet ket qua lan gui truoc`() {
        listOf(404 to "NOT_FOUND", 422 to "VALIDATION_FAILED", 409 to "CONFLICT_STALE", 409 to "GRADE_ITEM_HAS_GRADES").forEach { (s, c) ->
            assertTrue(c, settlesLostWrite(ApiError.Http(c, s)))
        }
        listOf(401 to "TOKEN_EXPIRED", 402 to "READONLY_PLAN_LIMIT", 403 to "FORBIDDEN", 409 to "IDEMPOTENCY_IN_PROGRESS", 429 to "RATE_LIMITED", 500 to "", 503 to "SERVICE_UNAVAILABLE").forEach { (s, c) ->
            assertFalse("$s $c", settlesLostWrite(ApiError.Http(c, s)))
        }
        assertFalse(settlesLostWrite(ApiError.Network))
        assertFalse(settlesLostWrite(ApiError.Timeout))
    }

    @Test
    fun `gio tai ban luu theo mui gio lop`() {
        assertEquals("19:40, 12/11", savedAtText(Instant.parse("2026-11-12T12:40:00Z"), ZoneId.of("Asia/Ho_Chi_Minh")))
    }
}
