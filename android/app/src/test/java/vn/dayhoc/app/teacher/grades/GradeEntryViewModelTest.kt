package vn.dayhoc.app.teacher.grades

import androidx.lifecycle.SavedStateHandle
import java.io.IOException
import java.net.UnknownHostException
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.R
import vn.dayhoc.app.core.localdb.MemoryJsonCache
import vn.dayhoc.app.teacher.attendance.OutboxOwner
import vn.dayhoc.app.teacher.onboarding.Snack

private val NOW = Instant.parse("2026-11-12T12:40:00Z")

@OptIn(ExperimentalCoroutinesApi::class)
class GradeEntryViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private val api = FakeGradesApi(listOf(gradeItem())).apply { rows = listOf(gradeRow("a", willNotify = true), gradeRow("b", 7.0, "Cũ"), gradeRow("c", status = "paused")) }
    private val cache = MemoryJsonCache().apply { now = NOW.toEpochMilli() }
    private val saved = SavedStateHandle()

    private fun entry(saved: SavedStateHandle = SavedStateHandle(), user: String = "u1", encoder: CoroutineDispatcher = Dispatchers.Main) =
        GradeEntryViewModel(api, gradeItem(), cache, { OutboxOwner(user, "t1") }, saved, ZoneId.of("Asia/Ho_Chi_Minh"), encoder) { NOW }

    private fun TestScope.opened(saved: SavedStateHandle = SavedStateHandle(), user: String = "u1") = entry(saved, user).also {
        it.refresh()
        advanceUntilIdle()
    }

    /** Hệ thống dừng app rồi dựng lại: chỉ còn [saved] và kho trên máy. */
    private fun TestScope.reborn() = opened(SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) }))

    private val GradeEntryViewModel.s get() = state.value
    private fun GradeEntryViewModel.cell(id: String) = s.cells!!.first { it.id == id }
    private fun draft() = cache.entries.filterKeys { it.first == "grade_draft" }.values.singleOrNull()?.json
    private fun puts() = api.writes.map { it.body.toString() }

    private fun TestScope.press(vm: GradeEntryViewModel) {
        assertNull(vm.save())
        advanceUntilIdle()
    }

    @Test
    fun `A3 A4 luu ca lop, chi gui o da sua, o trong khong gui`() = runTest {
        val vm = opened()
        assertFalse(vm.s.canSave || vm.s.unsaved)
        vm.score("a", "8.5")
        vm.score("c", "0")
        vm.comment("b", "Mới")
        assertTrue(vm.s.canSave && vm.s.unsaved)
        press(vm)
        assertEquals(
            """{"expectedScale":10.0,"cells":[{"studentId":"a","score":{"base":null,"value":8.5}},{"studentId":"b","comment":{"base":"Cũ","value":"Mới"}},""" +
                """{"studentId":"c","score":{"base":null,"value":0.0}}]}""",
            puts().single(),
        )
        assertFalse(vm.s.unsaved || vm.s.saving)
        assertEquals(Snack(R.string.grade_entry_saved, args = listOf(3)), vm.s.snack)
        assertEquals(3, vm.s.item.gradedCount)
        assertTrue(vm.s.item.scaleLocked)
    }

    @Test
    fun `A4 xoa diem gui null, trung binh lay theo may chu, khong doi khi dang go`() = runTest {
        api.rows = listOf(gradeRow("b", 7.0, average = 7.0))
        val vm = opened()
        vm.score("b", "")
        assertEquals(7.0, vm.cell("b").row.average)
        press(vm)
        assertNull(api.rows.single().score)
        assertEquals("", vm.cell("b").scoreText)
    }

    @Test
    fun `A3 o sai thi khong gui gi va tra ve em dau tien sai`() = runTest {
        val vm = opened()
        vm.score("b", "12")
        vm.score("c", "8,255")
        assertEquals("b", vm.save())
        advanceUntilIdle()
        assertTrue(api.writes.isEmpty())
        assertEquals("12", vm.cell("b").scoreText)
    }

    @Test
    fun `bam hai lan chi gui mot lan, dang luu thi khoa moi o`() = runTest {
        val gate = CompletableDeferred<Unit>()
        api.onWrite = { gate.await() }
        val vm = opened()
        vm.score("a", "8")
        vm.save()
        vm.save()
        advanceUntilIdle()
        assertTrue(vm.s.saving)
        vm.score("a", "9")
        vm.comment("a", "x")
        assertEquals("8" to "", vm.cell("a").run { scoreText to commentText })
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, api.writes.size)
        assertFalse(vm.s.saving)
    }

    @Test
    fun `lop chua co hoc sinh la bang rong, khong phai loi`() = runTest {
        api.rows = emptyList()
        val vm = opened()
        assertEquals(emptyList<GradeCell>(), vm.s.cells)
        assertFalse(vm.s.failed || vm.s.locked || vm.s.canSave)
    }

    @Test
    fun `L13 bao so phu huynh va gio gui`() = runTest {
        api.parents = 12
        api.notifyAt = "2026-11-13T00:00:00Z"
        val vm = opened()
        vm.score("a", "8")
        assertTrue(willNotify(vm.s.cells!!))
        press(vm)
        assertEquals(Snack(R.string.grade_entry_saved_notify_tomorrow, args = listOf(1, 12, "07:00")), vm.s.snack)
    }

    @Test
    fun `A6 mot em lech thi khong ghi em nao, chon xong gui lai khoa moi va du ca lop`() = runTest {
        val vm = opened()
        vm.score("a", "8")
        vm.score("b", "9")
        api.rows = api.rows.map { if (it.studentId == "b") it.copy(score = 6.0) else it }
        press(vm)
        assertTrue(vm.s.resolving)
        assertNull(api.rows.first { it.studentId == "a" }.score)
        assertEquals(listOf(GradeConflict("b", listOf(GradePart.Score))), vm.s.conflicts)
        assertFalse(vm.s.canSave)
        vm.choose("b", GradePart.Score, Side.Mine)
        assertTrue(vm.s.canSave)
        press(vm)
        assertNotEquals(api.writes[0].key, api.writes[1].key)
        assertEquals(listOf(8.0, 9.0, null), api.rows.map { it.score })
        assertFalse(vm.s.resolving || vm.s.unsaved)
        assertEquals(Snack(R.string.grade_entry_saved, args = listOf(2)), vm.s.snack)
    }

    @Test
    fun `lech ca hai phan thi chon doc lap`() = runTest {
        val vm = opened()
        vm.score("b", "9")
        vm.comment("b", "Tôi")
        api.rows = api.rows.map { if (it.studentId == "b") it.copy(score = 6.0, comment = "Họ") else it }
        press(vm)
        assertEquals(listOf(GradePart.Score, GradePart.Comment), vm.s.conflicts.single().parts)
        vm.choose("b", GradePart.Score, Side.Theirs)
        assertFalse(vm.s.canSave)
        vm.choose("b", GradePart.Comment, Side.Mine)
        press(vm)
        assertEquals("""{"expectedScale":10.0,"cells":[{"studentId":"b","comment":{"base":"Họ","value":"Tôi"}}]}""", puts().last())
        assertEquals(6.0 to "Tôi", api.rows[1].run { score to comment })
    }

    @Test
    fun `chon het cua may khac thi khong gui gi`() = runTest {
        val vm = opened()
        vm.score("b", "9")
        api.rows = api.rows.map { if (it.studentId == "b") it.copy(score = 6.0) else it }
        press(vm)
        vm.choose("b", GradePart.Score, Side.Theirs)
        assertTrue(vm.s.nothingToSend)
        press(vm)
        assertEquals(1, api.writes.size)
        assertFalse(vm.s.resolving || vm.s.unsaved)
        assertEquals("6", vm.cell("b").scoreText)
        assertNull(vm.s.snack)
    }

    @Test
    fun `quay lai tu man chon thi con nguyen noi dung va lua chon, bam luu mo lai man chon`() = runTest {
        val vm = opened()
        vm.score("a", "8")
        vm.score("b", "9")
        api.rows = api.rows.map { if (it.studentId == "b") it.copy(score = 6.0) else it }
        press(vm)
        vm.choose("b", GradePart.Score, Side.Mine)
        vm.leaveConflicts()
        assertFalse(vm.s.resolving)
        assertEquals("8" to "9", vm.cell("a").scoreText to vm.cell("b").scoreText)
        press(vm)
        assertTrue(vm.s.resolving)
        assertEquals(Side.Mine, vm.s.conflicts.single().choices[GradePart.Score])
        assertEquals(1, api.writes.size)
        // Sửa lại ô đó thì phải chọn lại.
        vm.leaveConflicts()
        vm.score("b", "9,5")
        assertTrue(vm.s.conflicts.single().choices.isEmpty())
        // Sửa về đúng giá trị của máy khác thì không còn gì để hỏi.
        vm.score("b", "6")
        press(vm)
        assertFalse(vm.s.resolving)
        assertEquals("""{"expectedScale":10.0,"cells":[{"studentId":"a","score":{"base":null,"value":8.0}}]}""", puts().last())
    }

    @Test
    fun `lai lech thi hien lai man voi em lech moi`() = runTest {
        val vm = opened()
        vm.score("a", "8")
        vm.score("b", "9")
        api.rows = api.rows.map { if (it.studentId == "b") it.copy(score = 6.0) else it }
        press(vm)
        vm.choose("b", GradePart.Score, Side.Mine)
        api.rows = api.rows.map { if (it.studentId == "a") it.copy(score = 1.0) else it }
        press(vm)
        assertTrue(vm.s.resolving)
        assertEquals(listOf("a"), vm.s.conflicts.map { it.studentId })
        assertEquals("9", vm.cell("b").scoreText)
    }

    @Test
    fun `A17 chi co em vua roi lop thi o lai, bao ten, luu lai cho em con lai`() = runTest {
        val vm = opened()
        vm.score("a", "8")
        vm.score("c", "5")
        api.rows = api.rows.filter { it.studentId != "c" }
        press(vm)
        assertFalse(vm.s.resolving)
        assertEquals(listOf("Em c"), vm.s.left)
        assertEquals(listOf("a", "b"), vm.s.cells!!.map { it.id })
        assertNull(api.rows[0].score)
        press(vm)
        assertEquals(8.0, api.rows[0].score)
        assertTrue(vm.s.left.isEmpty())
    }

    @Test
    fun `A17 vua lech vua co em roi lop thi man chon kem ten em`() = runTest {
        val vm = opened()
        vm.score("b", "8")
        vm.score("c", "5")
        api.rows = listOf(gradeRow("a"), gradeRow("b", 6.0))
        press(vm)
        assertTrue(vm.s.resolving)
        assertEquals(listOf("Em c"), vm.s.left)
        assertEquals(listOf("b"), vm.s.conflicts.map { it.studentId })
    }

    @Test
    fun `A19 may kia sua diem, may nay sua nhan xet thi giu ca hai`() = runTest {
        val vm = opened()
        vm.comment("b", "Tôi")
        api.rows = api.rows.map { if (it.studentId == "b") it.copy(score = 6.0) else it }
        press(vm)
        assertFalse(vm.s.resolving)
        assertEquals(6.0 to "Tôi", api.rows[1].run { score to comment })
        assertEquals("6" to "Tôi", vm.cell("b").run { scoreText to commentText })
    }

    @Test
    fun `A20 doi thang thi khong ghi, giu o, kiem lai gioi han, luu lai voi thang va khoa moi`() = runTest {
        api.rows = listOf(gradeRow("a"), gradeRow("b"))
        val vm = opened()
        vm.score("a", "8")
        api.items = listOf(gradeItem(scale = 5.0))
        press(vm)
        assertEquals(5.0 to 10.0, vm.s.scale to vm.s.scaleFrom)
        assertNull(api.rows[0].score)
        assertEquals("a", vm.save())
        assertEquals("8", vm.cell("a").scoreText)
        vm.score("a", "4")
        press(vm)
        assertNotEquals(api.writes[0].key, api.writes[1].key)
        assertTrue(puts().last().startsWith("""{"expectedScale":5.0"""))
        assertNull(vm.s.scaleFrom)
        assertEquals(4.0, api.rows[0].score)
    }

    @Test
    fun `A20 tai lai bang khong doi thang da thay khi con o chua luu`() = runTest {
        api.rows = listOf(gradeRow("a"))
        val vm = opened()
        vm.score("a", "8")
        api.items = listOf(gradeItem(scale = 100.0))
        vm.refresh()
        advanceUntilIdle()
        assertEquals(10.0, vm.s.scale, 0.0)
        press(vm)
        assertEquals(100.0 to 10.0, vm.s.scale to vm.s.scaleFrom)
        assertNull(api.rows[0].score)
    }

    @Test
    fun `tai lai khong doi gia tri goc nen van bao lech`() = runTest {
        val vm = opened()
        vm.score("b", "9")
        api.rows = api.rows.map { if (it.studentId == "b") it.copy(score = 6.0) else it }
        vm.refresh()
        advanceUntilIdle()
        assertEquals("9", vm.cell("b").scoreText)
        press(vm)
        assertTrue(vm.s.resolving)
    }

    @Test
    fun `A7 A21 mat phan hoi roi sua them, gui lai dung lenh cu truoc roi moi gui phan them`() = runTest {
        api.loseNext = true
        api.parents = 2
        val vm = opened()
        vm.score("a", "8")
        press(vm)
        assertTrue(vm.s.unsure && vm.s.canSave)
        assertNull(vm.s.problem)
        vm.score("a", "9")
        vm.score("c", "5")
        press(vm)
        assertEquals(3, api.writes.size)
        assertEquals(api.writes[0], api.writes[1])
        assertNotEquals(api.writes[1].key, api.writes[2].key)
        assertEquals(
            """{"expectedScale":10.0,"cells":[{"studentId":"a","score":{"base":8.0,"value":9.0}},{"studentId":"c","score":{"base":null,"value":5.0}}]}""",
            puts().last(),
        )
        assertEquals(listOf(9.0, 7.0, 5.0), api.rows.map { it.score })
        assertFalse(vm.s.unsure || vm.s.unsaved || vm.s.resolving)
        assertEquals(Snack(R.string.grade_entry_saved_notify, args = listOf(2, 4)), vm.s.snack)
    }

    @Test
    fun `A21 mat phan hoi roi go lai nhu cu, tai lai bang van giu y dinh`() = runTest {
        api.loseNext = true
        val vm = opened()
        vm.score("b", "8")
        press(vm)
        vm.score("b", "7")
        vm.refresh()
        advanceUntilIdle()
        assertEquals("7", vm.cell("b").scoreText)
        press(vm)
        assertEquals(7.0, api.rows[1].score)
        assertEquals("7", vm.cell("b").scoreText)
    }

    @Test
    fun `chua ro thi moi loi khong tra loi lenh cu deu van la chua ro, giu khoa`() = runTest {
        api.loseNext = true
        val vm = opened()
        vm.score("a", "8")
        press(vm)
        api.answers += { throw UnknownHostException() }
        listOf(401 to "TOKEN_EXPIRED", 402 to "READONLY_PLAN_LIMIT", 403 to "FORBIDDEN", 409 to "IDEMPOTENCY_IN_PROGRESS", 429 to "RATE_LIMITED", 500 to "INTERNAL_ERROR")
            .forEach { (status, code) -> api.answers += { refusal<PutGradesResultDto>(status, code) } }
        repeat(7) {
            press(vm)
            assertTrue(vm.s.unsure)
            assertNull(vm.s.problem)
        }
        press(vm)
        assertEquals(1, api.writes.distinct().size)
        assertFalse(vm.s.unsure)
    }

    @Test
    fun `5xx lan dau la chua ro, chua roi may la chac chan chua luu`() = runTest {
        api.answers += { refusal<PutGradesResultDto>(503, "SERVICE_UNAVAILABLE") }
        val vm = opened()
        vm.score("a", "8")
        press(vm)
        assertTrue(vm.s.unsure)

        api.answers += { throw UnknownHostException() }
        val other = opened()
        other.score("a", "8")
        press(other)
        assertFalse(other.s.unsure)
        assertEquals(EntryProblem.Network, other.s.problem)
        press(other)
        assertEquals(api.writes[1], api.writes[2])
        assertNull(other.s.problem)
    }

    @Test
    fun `429 giu khoa, sua noi dung thi khoa moi, 422 thi thu lai sau`() = runTest {
        api.answers += { refusal<PutGradesResultDto>(429, "RATE_LIMITED") }
        api.answers += { refusal<PutGradesResultDto>(422, "VALIDATION_FAILED") }
        val vm = opened()
        vm.score("a", "8")
        press(vm)
        assertEquals(EntryProblem.Later, vm.s.problem)
        vm.score("a", "9")
        press(vm)
        assertNotEquals(api.writes[0].key, api.writes[1].key)
        assertEquals(EntryProblem.Later, vm.s.problem)
        assertEquals("9", vm.cell("a").scoreText)
    }

    @Test
    fun `lan truoc da luu, phan sua them bi lech thi noi da luu bao nhieu em`() = runTest {
        api.loseNext = true
        val vm = opened()
        vm.score("a", "8")
        press(vm)
        vm.score("b", "9")
        api.rows = api.rows.map { if (it.studentId == "b") it.copy(score = 6.0) else it }
        press(vm)
        assertTrue(vm.s.resolving)
        assertEquals(1, vm.s.savedBefore)
        vm.choose("b", GradePart.Score, Side.Mine)
        press(vm)
        assertEquals(Snack(R.string.grade_entry_saved, args = listOf(2)), vm.s.snack)
        assertEquals(0, vm.s.savedBefore)
    }

    @Test
    fun `lan cu bi tu choi vi lech thi chua gui phan sua them`() = runTest {
        api.answers += { throw IOException() }
        val vm = opened()
        vm.score("b", "9")
        press(vm)
        assertTrue(vm.s.unsure)
        api.rows = api.rows.map { if (it.studentId == "b") it.copy(score = 6.0) else it }
        vm.score("a", "8")
        press(vm)
        assertEquals(2, api.writes.size)
        assertTrue(vm.s.resolving)
        assertFalse(vm.s.unsure)
        assertEquals(0, vm.s.savedBefore)
    }

    @Test
    fun `A14 402 va class_archived giua chung thi khoa nut, giu noi dung`() = runTest {
        val answers = listOf(
            EntryProblem.ReadOnly to { refusal<PutGradesResultDto>(402, "READONLY_PLAN_LIMIT") },
            EntryProblem.Archived to { refusal<PutGradesResultDto>(409, "CONFLICT_STALE", """{"reason":"class_archived"}""") },
        )
        answers.forEach { (problem, answer) ->
            api.answers += answer
            val vm = opened()
            vm.score("a", "8")
            press(vm)
            assertEquals(problem, vm.s.problem)
            assertFalse(vm.s.canSave)
            assertTrue(vm.s.unsaved)
            assertEquals("8", vm.cell("a").scoreText)
            vm.score("a", "9")
            assertEquals("8", vm.cell("a").scoreText)
        }
    }

    @Test
    fun `A14 lop chi xem thi khoa san, nang goi xong tai lai thi mo`() = runTest {
        api.rows = listOf(gradeRow("a", 8.0, editable = false))
        val vm = opened()
        assertTrue(vm.s.locked)
        vm.score("a", "9")
        assertFalse(vm.s.unsaved || vm.s.canSave)
        api.rows = listOf(gradeRow("a", 8.0))
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.s.locked)
        vm.score("a", "9")
        assertTrue(vm.s.canSave)
        // Đang nhập dở mà lớp thành chỉ xem: nội dung còn, nút khóa.
        api.rows = listOf(gradeRow("a", 8.0, editable = false))
        vm.refresh()
        advanceUntilIdle()
        assertEquals(EntryProblem.ReadOnly, vm.s.problem)
        assertEquals("9", vm.cell("a").scoreText)
        assertFalse(vm.s.canSave)
        api.rows = listOf(gradeRow("a", 8.0))
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.s.canSave)
    }

    @Test
    fun `A13 em da roi lop khong nhap duoc`() = runTest {
        api.rows = listOf(gradeRow("a"), gradeRow("z", 6.0, status = "left"))
        val vm = opened()
        vm.score("z", "9")
        vm.comment("z", "x")
        assertFalse(vm.s.unsaved || vm.s.locked)
    }

    @Test
    fun `404 khi luu va khi mo la dau diem da bi xoa`() = runTest {
        val vm = opened()
        vm.score("a", "8")
        api.items = emptyList()
        press(vm)
        assertTrue(vm.s.gone && vm.s.unsaved)
        val fresh = opened()
        assertTrue(fresh.s.gone)
        assertFalse(fresh.s.unsaved)
    }

    @Test
    fun `L11 mat mang thi xem ban luu, co mang lai thi nhap duoc`() = runTest {
        opened()
        api.onBook = { throw UnknownHostException() }
        val vm = opened()
        assertTrue(vm.s.fromCache && vm.s.offline)
        assertEquals(NOW, vm.s.loadedAt)
        assertEquals(3, vm.s.cells!!.size)
        vm.score("a", "8")
        assertFalse(vm.s.unsaved)
        api.onBook = {}
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.s.fromCache || vm.s.offline)
        vm.score("a", "8")
        assertTrue(vm.s.canSave)
    }

    @Test
    fun `chua tung mo ma mat mang hoac loi may chu thi bao loi`() = runTest {
        api.onBook = { throw UnknownHostException() }
        val vm = opened()
        assertTrue(vm.s.failed && vm.s.offline)
        api.onBook = { throw httpError(500, "INTERNAL_ERROR") }
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.s.failed)
        assertFalse(vm.s.offline)
    }

    @Test
    fun `mat mang khi dang nhap thi o van sua duoc`() = runTest {
        val vm = opened()
        vm.score("a", "8")
        api.onBook = { throw UnknownHostException() }
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.s.fromCache || vm.s.failed)
        assertNull(vm.s.snack)
        vm.score("a", "9")
        assertEquals("9", vm.cell("a").scoreText)
    }

    @Test
    fun `ket qua tai muon khong de len bang vua luu`() = runTest {
        val vm = opened()
        val gate = CompletableDeferred<Unit>()
        api.onBook = { gate.await() }
        vm.refresh()
        vm.score("a", "8")
        press(vm)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("8", vm.cell("a").scoreText)
        assertFalse(vm.s.unsaved || vm.s.loading)
    }

    @Test
    fun `A22 L11 dung lai app thi con nguyen o, gia tri goc, thang, ke ca khi mat mang`() = runTest {
        val vm = opened(saved)
        vm.score("b", "9")
        vm.comment("a", "Tốt")
        advanceUntilIdle()
        api.onBook = { throw UnknownHostException() }
        api.items = listOf(gradeItem(scale = 100.0))
        val again = reborn()
        assertFalse(again.s.failed || again.s.fromCache || again.s.unsure)
        assertEquals("9" to "Tốt", again.cell("b").scoreText to again.cell("a").commentText)
        assertEquals(10.0, again.s.scale, 0.0)
        again.score("b", "8")
        assertEquals("8", again.cell("b").scoreText)
        // Máy khác đã sửa trong lúc đó thì vẫn báo lệch.
        api.items = listOf(gradeItem())
        api.onBook = {}
        api.rows = api.rows.map { if (it.studentId == "b") it.copy(score = 6.0) else it }
        again.refresh()
        advanceUntilIdle()
        press(again)
        assertTrue(again.s.resolving)
    }

    @Test
    fun `A22 app bi dung luc dang gui thi la chua ro, khong tu gui, gui lai cung khoa`() = runTest {
        api.onWrite = { CompletableDeferred<Unit>().await() }
        val vm = opened(saved)
        vm.score("a", "8")
        press(vm)
        api.onWrite = {}
        val again = reborn()
        assertTrue(again.s.unsure && again.s.unsaved)
        assertFalse(again.s.saving)
        assertEquals(1, api.writes.size)
        press(again)
        assertEquals(api.writes[0], api.writes[1])
        assertEquals(8.0, api.rows[0].score)
    }

    @Test
    fun `A22 dung lai giua man chon thi con lua chon`() = runTest {
        val vm = opened(saved)
        vm.score("b", "9")
        api.rows = api.rows.map { if (it.studentId == "b") it.copy(score = 6.0) else it }
        press(vm)
        vm.choose("b", GradePart.Score, Side.Mine)
        advanceUntilIdle()
        val again = reborn()
        assertTrue(again.s.resolving && again.s.canSave)
        press(again)
        assertEquals(9.0, api.rows[1].score)
    }

    @Test
    fun `nhap khong nam trong trang thai he thong, tach theo nguoi dung, mat khi bo thay doi hoac luu xong`() = runTest {
        val vm = opened(saved)
        vm.comment("a", "Bí mật")
        advanceUntilIdle()
        assertTrue(draft()!!.contains("Bí mật"))
        assertFalse(saved.keys().any { saved.get<Any?>(it).toString().contains("Bí mật") })
        press(vm)
        assertEquals("", draft())
        vm.comment("a", "Khác")
        advanceUntilIdle()
        vm.discard()
        advanceUntilIdle()
        assertEquals("", draft())
        assertFalse(vm.s.unsaved)
        assertEquals("Bí mật", reborn().cell("a").commentText)
    }

    @Test
    fun `mo moi man khong lay lai nhap cu`() = runTest {
        val vm = opened(saved)
        vm.score("a", "8")
        advanceUntilIdle()
        val fresh = opened()
        assertFalse(fresh.s.unsaved)
        assertEquals("", draft())
    }

    @Test
    fun `dang xuat roi thi khong ghi nhap nua`() = runTest {
        val vm = opened(saved)
        cache.user = null
        cache.entries.clear()
        vm.score("a", "8")
        advanceUntilIdle()
        assertTrue(cache.entries.isEmpty())
        cache.user = "u2"
        assertFalse(opened(SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) }), user = "u2").s.unsaved)
    }

    @Test
    fun `lo qua lon thi bao ro, chua gui gi, noi dung con nguyen`() = runTest {
        api.rows = List(501) { gradeRow("s$it") }
        val vm = opened()
        api.rows.forEach { vm.score(it.studentId, "8") }
        press(vm)
        assertEquals(EntryProblem.TooBig, vm.s.problem)
        assertTrue(api.writes.isEmpty())
        vm.score("s0", "")
        press(vm)
        assertEquals(500, (api.writes.single().body as JsonObject).let { sentCells(it).size })
        assertFalse(vm.s.unsaved)
    }

    @Test
    fun `A23 hai may luu cung o trong, may sau duoc hoi`() = runTest {
        val one = opened()
        val two = opened()
        one.score("a", "8")
        two.score("a", "9")
        press(one)
        press(two)
        assertEquals(8.0, api.rows[0].score)
        assertTrue(two.s.resolving)
        assertNotNull(two.s.conflicts.single())
    }

    @Test
    fun `A10 bo thay doi thi quen ca lenh chua ro`() = runTest {
        api.loseNext = true
        val vm = opened()
        vm.score("a", "8")
        press(vm)
        assertTrue(vm.s.unsaved)
        vm.discard()
        assertFalse(vm.s.unsaved || vm.s.unsure)
        advanceUntilIdle()
        vm.refresh()
        advanceUntilIdle()
        assertEquals("8", vm.cell("a").scoreText)
        assertEquals(1, api.writes.size)
    }

    /** Lưu a=8 mất phản hồi, rồi máy khác sửa a=6 và nhập c=5. */
    private fun TestScope.lostThenOtherEdits() = opened().also { vm ->
        api.loseNext = true
        vm.score("a", "8")
        press(vm)
        assertTrue(vm.s.unsure)
        api.rows = api.rows.map { if (it.studentId == "a") it.copy(score = 6.0) else if (it.studentId == "c") it.copy(score = 5.0) else it }
    }

    private fun scores(vm: GradeEntryViewModel) = vm.s.cells!!.map { it.scoreText }

    private fun kept() = cache.entries.filterKeys { it.first.startsWith("gradebook/") }.values.single().json

    @Test
    fun `gui lai lenh chua ro, cau tra loi phat lai khong de len bang moi hon`() = runTest {
        val vm = lostThenOtherEdits()
        vm.refresh()
        advanceUntilIdle()
        val before = kept()
        val calls = api.bookCalls
        // Tải lại sau khi gửi thì hỏng: vẫn là bảng đã thấy, ghi rõ là bản cũ.
        api.onBook = { throw UnknownHostException() }
        press(vm)
        assertEquals(calls + 1, api.bookCalls)
        assertEquals(listOf("6", "7", "5"), scores(vm))
        assertEquals(before, kept())
        assertTrue(vm.s.fromCache && vm.s.offline)
        assertFalse(vm.s.unsaved || vm.s.saving)
        assertEquals(NOW, vm.s.loadedAt)
        assertEquals(Snack(R.string.grade_entry_saved, args = listOf(1)), vm.s.snack)
        api.onBook = {}
        vm.refresh()
        advanceUntilIdle()
        assertEquals(listOf("6", "7", "5"), scores(vm))
        assertFalse(vm.s.fromCache)
    }

    @Test
    fun `gui lai lenh chua ro khi chua tai lai thi tai lai ngay sau do`() = runTest {
        val vm = lostThenOtherEdits()
        press(vm)
        assertEquals(listOf("6", "7", "5"), scores(vm))
        assertTrue("\"score\":6.0" in kept() && "\"score\":5.0" in kept())
        assertFalse(vm.s.fromCache || vm.s.unsaved)
    }

    @Test
    fun `gui lai lenh chua ro ma tai lai hong thi hien ket qua cua lenh do, ghi la ban cu`() = runTest {
        val vm = lostThenOtherEdits()
        val before = kept()
        api.onBook = { throw httpError(500, "INTERNAL_ERROR") }
        press(vm)
        assertEquals(listOf("8", "7", ""), scores(vm))
        assertTrue(vm.s.fromCache)
        assertEquals(before, kept())
    }

    @Test
    fun `gui lai lenh chua ro kem phan sua them thi bang theo cau tra loi moi`() = runTest {
        val vm = lostThenOtherEdits()
        vm.comment("b", "Mới")
        press(vm)
        assertEquals(3, api.writes.size)
        assertEquals(listOf("6", "7", "5"), scores(vm))
        assertEquals("Mới", vm.cell("b").commentText)
        assertTrue("\"score\":6.0" in kept())
    }

    @Test
    fun `gui lai lenh chua ro, phan sua them bi tu choi thi bang van duoc tai lai`() = runTest {
        val vm = lostThenOtherEdits()
        vm.comment("b", "Mới")
        api.answers += null
        api.answers += { refusal<PutGradesResultDto>(422, "VALIDATION_FAILED") }
        press(vm)
        assertEquals(listOf("6", "7", "5"), scores(vm))
        assertEquals("Mới", vm.cell("b").commentText)
        assertEquals(EntryProblem.Later, vm.s.problem)
    }

    @Test
    fun `lech ma khong con gi de hoi thi van lay gia tri moi, khong bao thu lai sau`() = runTest {
        val vm = opened()
        vm.score("a", "8")
        // Máy khác vừa ghi đúng giá trị đang nhập.
        api.answers += { refusal<PutGradesResultDto>(409, "CONFLICT_STALE", """{"reason":"cells_stale","conflicts":[{"studentId":"a","reason":"stale","fields":["score"],"current":{"score":8,"comment":"Tốt"}}]}""") }
        press(vm)
        assertNull(vm.s.problem)
        assertFalse(vm.s.resolving || vm.s.unsaved)
        assertEquals("8" to "Tốt", vm.cell("a").run { scoreText to commentText })
        listOf("[]", "\"x\"", """[{"studentId":"la","reason":"stale","fields":["score"],"current":null}]""").forEach { bad ->
            vm.score("a", "9")
            api.answers += { refusal<PutGradesResultDto>(409, "CONFLICT_STALE", """{"reason":"cells_stale","conflicts":$bad}""") }
            press(vm)
            assertEquals(EntryProblem.Later, vm.s.problem)
        }
    }

    @Test
    fun `lech ma khong con gi de hoi nhung con o khac chua luu thi phai bao`() = runTest {
        val vm = opened()
        vm.score("a", "8")
        vm.score("c", "5")
        api.answers += { refusal<PutGradesResultDto>(409, "CONFLICT_STALE", """{"reason":"cells_stale","conflicts":[{"studentId":"a","reason":"stale","fields":["score"],"current":{"score":8,"comment":null}}]}""") }
        press(vm)
        assertEquals(EntryProblem.Later, vm.s.problem)
        assertTrue(vm.s.canSave)
        assertFalse(vm.cell("a").dirty)
        assertEquals("5", vm.cell("c").scoreText)
    }

    @Test
    fun `lop thanh chi xem khi dang chua ro va con o sai thi van gui lai duoc lenh cu`() = runTest {
        api.loseNext = true
        val vm = opened()
        vm.score("a", "8")
        press(vm)
        vm.score("b", "12")
        api.rows = api.rows.map { it.copy(editable = false) }
        vm.refresh()
        advanceUntilIdle()
        assertEquals(EntryProblem.ReadOnly, vm.s.problem)
        press(vm)
        assertEquals(2, api.writes.size)
        assertEquals(api.writes[0], api.writes[1])
        assertFalse(vm.s.unsure || vm.s.canSave)
        assertEquals("12", vm.cell("b").scoreText)
    }

    @Test
    fun `A20 thang 10 thanh 100 thi o cu van hop le, luu lai voi thang moi`() = runTest {
        val vm = opened()
        vm.score("a", "8,5")
        api.items = listOf(gradeItem(scale = 100.0))
        press(vm)
        assertEquals(10.0 to 100.0, vm.s.scaleFrom to vm.s.scale)
        assertNull(vm.cell("a").error(vm.s.scale))
        assertNull(api.rows[0].score)
        vm.score("a", "85")
        press(vm)
        assertTrue(puts().last().startsWith("""{"expectedScale":100.0"""))
        assertEquals(85.0, api.rows[0].score)
        assertNull(vm.s.scaleFrom)
    }

    /** Chỉ chạy khi được bảo. */
    private class Held : CoroutineDispatcher() {
        val queue = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) = queue.addLast(block)
        fun run() = generateSequence { queue.removeFirstOrNull() }.forEach { it.run() }
    }

    @Test
    fun `ma hoa nhap ngoai luong chinh, ghi xong moi gui, nhap moi khong bi nhap cu de`() = runTest {
        val held = Held()
        fun drain() = repeat(6) {
            advanceUntilIdle()
            held.run()
        }
        val vm = entry(encoder = held)
        vm.refresh()
        drain()
        vm.score("a", "8")
        advanceUntilIdle()
        assertTrue(held.queue.isNotEmpty())
        vm.score("a", "9")
        vm.save()
        advanceUntilIdle()
        assertTrue(api.writes.isEmpty())
        var atSend: String? = null
        api.onWrite = {
            atSend = draft()
            throw IOException()
        }
        drain()
        assertTrue("\"text\":\"9\"" in atSend!! && "\"maybeSent\":true" in atSend!!)
        assertTrue("\"text\":\"9\"" in draft()!!)
    }
}
