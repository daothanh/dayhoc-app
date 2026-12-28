package vn.dayhoc.app.teacher.grades

import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.classes.Str
import vn.dayhoc.app.teacher.onboarding.Snack

private val ZONE = ZoneId.of("Asia/Ho_Chi_Minh")

class GradeEntryRulesTest {
    private val str: Str = { id, args -> (listOf(NAMES[id] ?: id.toString()) + args).joinToString("|") }

    private fun cell(id: String = "a", score: Double? = null, typed: String? = null, comment: String? = null, written: String? = null, willNotify: Boolean = false) = GradeCell(
        gradeRow(id, score, comment, willNotify = willNotify), typed?.let { ScoreEdit(score, it) }, written?.let { CommentEdit(comment, it) },
    )

    @Test
    fun `A3 gioi han diem theo thang va so le`() {
        assertNull(scoreError("", 10.0))
        listOf("0", "10", "8,5", "8,25", "8,").forEach { assertNull(it, scoreError(it, 10.0)) }
        listOf("10,01", "12", ",", "85").forEach { assertEquals(it, GradeFieldError.Range, scoreError(it, 10.0)) }
        assertEquals(GradeFieldError.Decimals, scoreError("8,255", 10.0))
        assertNull(scoreError("85", 100.0))
        assertNull(scoreError("7,25", 7.25))
    }

    @Test
    fun `A4 o trong khac 0, go lai nhu cu thi khong tinh la sua`() {
        assertTrue(cell(typed = "0").scoreDirty)
        assertFalse(cell(typed = "").scoreDirty)
        assertTrue(cell(score = 0.0, typed = "").scoreDirty)
        assertFalse(cell(score = 8.0, typed = "8,").scoreDirty)
        assertFalse(cell(score = 8.5, typed = "8,50").scoreDirty)
        assertTrue(cell(typed = ",").scoreDirty)
        assertFalse(cell(comment = "Tốt", written = " Tốt ").commentDirty)
        assertFalse(cell(written = "  ").commentDirty)
        assertTrue(cell(comment = "Tốt", written = "").commentDirty)
    }

    @Test
    fun `chi gui phan da sua kem gia tri goc`() {
        val cells = listOf(cell("a", typed = "8,5"), cell("b", score = 7.0, typed = ""), cell("c", score = 5.0, comment = "Cũ", written = " Mới "), cell("d", score = 9.0))
        assertEquals(
            """{"expectedScale":10.0,"cells":[{"studentId":"a","score":{"base":null,"value":8.5}},{"studentId":"b","score":{"base":7.0,"value":null}},""" +
                """{"studentId":"c","comment":{"base":"Cũ","value":"Mới"}}]}""",
            gradesBody(cells, 10.0).toString(),
        )
        assertNull(gradesBody(listOf(cell("d", score = 9.0)), 10.0))
    }

    @Test
    fun `lo toi da 500 em va 1 MB tinh theo byte`() {
        fun body(n: Int, comment: String) = gradesBody(List(n) { cell("$it", written = comment) }, 10.0)!!
        assertFalse(tooBig(body(500, "a")))
        assertTrue(tooBig(body(501, "a")))
        assertFalse(tooBig(body(500, "a".repeat(500))))
        // "ệ" chiếm 3 byte: cùng số ký tự nhưng vượt 1 MB khi có cả giá trị gốc.
        val heavy = List(400) { cell("$it", comment = "ệ".repeat(500), written = "ộ".repeat(500)) }
        assertTrue(tooBig(gradesBody(heavy, 10.0)!!))
    }

    @Test
    fun `tai lai bang giu o chua luu voi gia tri goc, phan khac theo may chu`() {
        val old = listOf(cell("a", score = 7.0, typed = "8"), cell("b", score = 5.0, typed = "5,0"), cell("c"))
        val merged = mergeRows(old, listOf(gradeRow("a", 9.0, average = 6.0), gradeRow("b", 6.0), gradeRow("d", 1.0)))
        assertEquals(listOf("a", "b", "d"), merged.map { it.id })
        assertEquals(ScoreEdit(7.0, "8"), merged[0].score)
        assertEquals(9.0 to 6.0, merged[0].row.score to merged[0].row.average)
        assertEquals("6", merged[1].scoreText)
    }

    @Test
    fun `A17 em roi lop luc dang nhap van con dong toi khi may chu bao`() {
        val old = listOf(cell("a", typed = "8"), cell("b", typed = "9"))
        val merged = mergeRows(old, listOf(gradeRow("a", 5.0, status = "left")))
        assertEquals(listOf("a" to true, "b" to true), merged.map { it.id to it.row.editable })
        assertEquals("active", merged[0].row.status)
    }

    @Test
    fun `A6 lech thi gia tri goc moi la current, chi hoi phan trong fields`() {
        val cells = listOf(cell("a", score = 7.0, typed = "8", comment = "Cũ", written = "Tôi"), cell("b", typed = "6"))
        val r = applyConflicts(cells, listOf(GradeConflictDto("a", "stale", listOf("score"), GradeValuesDto(9.0, "Cũ"))))
        assertEquals(listOf(GradeConflict("a", listOf(GradePart.Score))), r.conflicts)
        assertEquals(ScoreEdit(9.0, "8"), r.cells[0].score)
        assertEquals(CommentEdit("Cũ", "Tôi"), r.cells[0].comment)
        assertEquals(1, openChoices(r.cells, r.conflicts))
        val theirs = r.conflicts.map { it.copy(choices = mapOf(GradePart.Score to Side.Theirs)) }
        assertEquals(0, openChoices(r.cells, theirs))
        assertEquals("9" to "Tôi", resolved(r.cells, theirs)[0].run { scoreText to commentText })
        val mine = r.conflicts.map { it.copy(choices = mapOf(GradePart.Score to Side.Mine)) }
        assertTrue(resolved(r.cells, mine)[0].scoreDirty)
    }

    @Test
    fun `A17 em vua roi lop thi bo o, con diem cu thi thanh dong chi xem`() {
        val cells = listOf(cell("a", typed = "8"), cell("b", score = 5.0, typed = "6"))
        val r = applyConflicts(cells, listOf(GradeConflictDto("a", "not_enrolled"), GradeConflictDto("b", "not_enrolled", current = GradeValuesDto(5.0))))
        assertEquals(listOf("Em a", "Em b"), r.left)
        assertEquals(listOf("b"), r.cells.map { it.id })
        assertEquals(Triple("left", false, "5"), r.cells[0].run { Triple(row.status, row.editable, scoreText) })
    }

    @Test
    fun `doc conflicts la hoac hong thi khong sap`() {
        fun http(details: String) = ApiError.Http("CONFLICT_STALE", 409, Json.decodeFromString<JsonObject>(details))
        assertEquals(emptyList<GradeConflictDto>(), conflictsOf(http("{}")))
        assertEquals(emptyList<GradeConflictDto>(), conflictsOf(http("""{"conflicts":"x"}""")))
        assertEquals(
            listOf(GradeConflictDto("a", "stale", listOf("score", "moi"), GradeValuesDto(1.0, null))),
            conflictsOf(http("""{"conflicts":[{"studentId":"a","reason":"stale","fields":["score","moi"],"current":{"score":1,"comment":null},"la":1}]}""")),
        )
    }

    @Test
    fun `A9 nut bao phu huynh chi khi diem tu trong sang co o em se duoc bao`() {
        assertTrue(willNotify(listOf(cell(typed = "8", willNotify = true))))
        assertFalse(willNotify(listOf(cell(typed = "8"))))
        assertFalse(willNotify(listOf(cell(score = 7.0, typed = "8", willNotify = true))))
        assertFalse(willNotify(listOf(cell(written = "Tốt", willNotify = true))))
        assertFalse(willNotify(listOf(cell(willNotify = true))))
    }

    @Test
    fun `chu thich thanh luu`() {
        val two = listOf(cell("a", typed = "8"), cell("b", written = "Tốt"), cell("c"))
        assertEquals("unsaved|2 · seen", unsavedNote(two, noParents = false, short = false, str))
        assertEquals("unsaved|2", unsavedNote(two, noParents = true, short = false, str))
        assertEquals("unsaved|2", unsavedNote(two, noParents = false, short = true, str))
        assertEquals("cleared|3|1", unsavedNote(two + cell("d", score = 5.0, typed = ""), noParents = false, short = false, str))
        assertNull(unsavedNote(listOf(cell()), noParents = false, short = false, str))
    }

    @Test
    fun `snackbar luu xong, gio bao phu huynh tu may chu`() {
        val now = Instant.parse("2026-11-12T15:30:00Z") // 22:30
        fun snack(parents: Int, at: String?) = savedSnack(SavedSoFar(setOf("a", "b"), parents, at), now, ZONE)
        assertEquals(Snack(R.string.grade_entry_saved, args = listOf(2)), snack(0, null))
        assertEquals(Snack(R.string.grade_entry_saved_notify, args = listOf(2, 12)), snack(12, null))
        assertEquals(Snack(R.string.grade_entry_saved_notify_at, args = listOf(2, 12, "23:00")), snack(12, "2026-11-12T16:00:00Z"))
        assertEquals(Snack(R.string.grade_entry_saved_notify_tomorrow, args = listOf(2, 12, "07:00")), snack(12, "2026-11-13T00:00:00Z"))
        assertEquals(Snack(R.string.grade_entry_saved_notify_date, args = listOf(2, 12, "07:00", "14/11")), snack(12, "2026-11-14T00:00:00Z"))
        // Giờ đã qua, hoặc sai định dạng: chỉ nói sẽ báo.
        assertEquals(Snack(R.string.grade_entry_saved_notify, args = listOf(2, 12)), snack(12, "2026-11-12T15:00:00Z"))
        assertEquals(Snack(R.string.grade_entry_saved_notify, args = listOf(2, 12)), snack(12, "mai"))
    }

    @Test
    fun `gop hai lan gui thanh mot thong bao`() {
        val both = SavedSoFar(setOf("a", "b"), 3, "2026-11-13T00:00:00Z") + SavedSoFar(setOf("b", "c"), 1, null)
        assertEquals(SavedSoFar(setOf("a", "b", "c"), 4, "2026-11-13T00:00:00Z"), both)
    }

    @Test
    fun `A5 trung binh luon mot so le, dung so cua may chu`() {
        assertEquals("average|7,0", averageText(7.0, str))
        assertEquals("average|6,3", averageText(6.3, str))
        assertEquals("none", averageText(null, str))
    }

    @Test
    fun `A14 lop khoa khi moi em con hoc deu khong sua duoc`() {
        assertTrue(lockedRows(listOf(gradeRow("a", editable = false), gradeRow("b", status = "left"))))
        assertFalse(lockedRows(listOf(gradeRow("a"), gradeRow("b", status = "left"))))
        assertFalse(lockedRows(listOf(gradeRow("b", status = "left"))))
        assertFalse(lockedRows(emptyList()))
    }

    @Test
    fun `nhan xet toi da 500, khong cat doi emoji`() {
        assertEquals("a".repeat(500), commentInput("a".repeat(600)))
        assertEquals("a".repeat(499), commentInput("a".repeat(499) + "😀"))
    }

    @Test
    fun `DTO thieu khoa moi thi mac dinh an toan`() {
        val row = Json.decodeFromString<GradebookRowDto>("""{"studentId":"a","fullName":"An"}""")
        assertEquals(gradeRow("a", name = "An", editable = false), row)
        assertEquals(PutGradesResultDto(emptyList(), 0, null), Json.decodeFromString<PutGradesResultDto>("""{"rows":[]}"""))
    }

    private companion object {
        val NAMES = mapOf(
            R.string.grade_entry_unsaved to "unsaved", R.string.grade_entry_parents_see to "seen", R.string.grade_entry_unsaved_cleared to "cleared",
            R.string.grade_entry_average to "average", R.string.grade_entry_no_average to "none",
        )
    }
}
