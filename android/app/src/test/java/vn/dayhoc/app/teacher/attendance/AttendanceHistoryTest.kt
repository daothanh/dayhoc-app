package vn.dayhoc.app.teacher.attendance

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError

@OptIn(ExperimentalCoroutinesApi::class)
class AttendanceHistoryTest {
    private val api = FakeAttendanceApi()

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private fun mark(status: String, note: String? = null) = AttendanceMarkDto(status, note)
    private fun row(id: String, before: AttendanceMarkDto?, after: AttendanceMarkDto, by: String? = "Cô Lan", at: String = "2026-11-12T13:15:00Z") =
        AttendanceHistoryItemDto(id, "Lê Chi", by, at, before, after)

    @Test
    fun `chi lan sua moi thanh dong`() {
        assertNull("lần điểm danh đầu", historyEdit(row("1", null, mark("present"))))
        assertNull("không đổi gì", historyEdit(row("1", mark("present", " "), mark("present"))))
        val both = historyEdit(row("1", mark("present"), mark("late", " xe hỏng "), by = " "))!!
        assertTrue(both.statusChanged && both.noteChanged)
        assertEquals("xe hỏng", both.noteAfter)
        assertNull(both.by)
        val note = historyEdit(row("1", mark("late", "a"), mark("late", "b")))!!
        assertFalse(note.statusChanged)
        // Trạng thái lạ, giờ hỏng vẫn hiện được dòng.
        val odd = historyEdit(row("1", mark("present"), mark("remote"), at = "?"))!!
        assertEquals("remote", odd.to)
        assertNull(odd.at)
    }

    @Test
    fun `trang toan lan dau thi tu tai trang sau, xem them noi tiep khong trung`() = runTest {
        val edit = { id: String -> row(id, mark("present"), mark("late")) }
        api.historyPages = {
            when (it) {
                null -> AttendanceHistoryDto(listOf(row("0", null, mark("present"))), "c1")
                "c1" -> AttendanceHistoryDto(listOf(edit("1")), "c2")
                else -> AttendanceHistoryDto(listOf(edit("1"), edit("2")), null)
            }
        }
        val vm = AttendanceHistoryViewModel(api, "s1")
        advanceUntilIdle()
        assertEquals(listOf("1"), vm.state.value.edits!!.map { it.id })
        vm.load()
        vm.load()
        advanceUntilIdle()
        assertEquals(listOf("1", "2"), vm.state.value.edits!!.map { it.id })
        assertEquals(listOf(null, "c1", "c2"), api.historyCursors)
        vm.load()
        advanceUntilIdle()
        assertEquals("hết thì không tải nữa", 3, api.historyCursors.size)
    }

    @Test
    fun `trong, loi trang dau, loi trang sau giu danh sach`() = runTest {
        api.historyPages = { throw ApiError.Network }
        val vm = AttendanceHistoryViewModel(api, "s1")
        advanceUntilIdle()
        assertNull(vm.state.value.edits)
        assertEquals(ApiError.Network, vm.state.value.error)
        api.historyPages = { if (it == null) AttendanceHistoryDto(listOf(row("1", mark("present"), mark("late"))), "c1") else throw ApiError.Timeout }
        vm.load()
        advanceUntilIdle()
        vm.load()
        advanceUntilIdle()
        assertEquals(1, vm.state.value.edits!!.size)
        assertEquals(ApiError.Timeout, vm.state.value.error)

        api.historyPages = { AttendanceHistoryDto(listOf(row("0", null, mark("present"))), null) }
        val empty = AttendanceHistoryViewModel(api, "s1")
        advanceUntilIdle()
        assertEquals(emptyList<HistoryEdit>(), empty.state.value.edits)
    }

    @Test
    fun `server tra mai mot cursor thi khong tai vo han`() = runTest {
        api.historyPages = { AttendanceHistoryDto(emptyList(), "c") }
        val vm = AttendanceHistoryViewModel(api, "s1")
        advanceUntilIdle()
        assertEquals(2, api.historyCursors.size)
        assertEquals(emptyList<HistoryEdit>(), vm.state.value.edits)
    }

    @Test
    fun `dong lich su chi co khi server da co diem danh`() {
        assertTrue(hasHistory("taught"))
        assertFalse(hasHistory("planned"))
        assertFalse(hasHistory("cancelled"))
    }

    @Test
    fun `chan sheet buoi bao ly do chi xem uu tien hon ngoai tuyen`() {
        assertEquals(R.string.class_settings_read_only, sessionSheetNote(readOnly = true, usingSaved = false, hasChange = true))
        assertEquals(R.string.class_settings_read_only, sessionSheetNote(readOnly = true, usingSaved = true, hasChange = true))
        assertEquals(R.string.session_sheet_locked, sessionSheetNote(readOnly = false, usingSaved = true, hasChange = true))
        assertEquals(R.string.session_sheet_note, sessionSheetNote(readOnly = true, usingSaved = true, hasChange = false))
        assertEquals(R.string.session_sheet_note, sessionSheetNote(readOnly = false, usingSaved = false, hasChange = true))
    }
}
