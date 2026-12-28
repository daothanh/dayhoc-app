package vn.dayhoc.app.teacher.grades

import androidx.lifecycle.SavedStateHandle
import java.io.IOException
import java.net.UnknownHostException
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private val TODAY = LocalDate.of(2026, 11, 12)

@OptIn(ExperimentalCoroutinesApi::class)
class GradeItemViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private val api = FakeGradesApi(listOf(gradeItem()))

    private val saved = SavedStateHandle()

    private fun form(item: GradeItemDto? = null, saved: SavedStateHandle = SavedStateHandle()) = GradeItemViewModel(api, "c1", item, TODAY, saved)

    /** Hệ thống dừng app rồi dựng lại sang ngày hôm sau: chỉ còn những gì nằm trong [saved]. */
    private fun reborn(item: GradeItemDto? = null) =
        GradeItemViewModel(api, "c1", item, TODAY.plusDays(1), SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) }))
    private fun GradeItemViewModel.name(v: String) = update { it.copy(name = v) }
    private val GradeItemViewModel.s get() = state.value

    private fun TestScope.press(vm: GradeItemViewModel) {
        assertTrue(vm.save())
        advanceUntilIdle()
    }

    @Test
    fun `A1 tao voi mac dinh, bam hai lan chi gui mot lan`() = runTest {
        val vm = form()
        assertFalse(vm.s.unsaved)
        assertFalse(vm.save())
        assertEquals(mapOf(GradeField.Name to GradeFieldError.NameEmpty), vm.s.errors)
        assertTrue(api.writes.isEmpty())
        vm.name("Giữa kỳ")
        assertTrue(vm.s.unsaved && vm.s.errors.isEmpty())
        vm.save()
        press(vm)
        assertEquals("""{"name":"Giữa kỳ","kind":"test","date":"2026-11-12","scale":10.0,"weight":1.0}""", api.writes.single().body.toString())
        assertEquals(GradeFormDone.Saved, vm.s.done)
        assertFalse(vm.s.unsaved)
    }

    @Test
    fun `dang gui thi khoa moi o`() = runTest {
        val gate = CompletableDeferred<Unit>()
        api.onWrite = { gate.await() }
        val vm = form()
        vm.name("A")
        vm.save()
        advanceUntilIdle()
        assertEquals(GradeSending.Save, vm.s.sending)
        vm.name("B")
        assertEquals("A", vm.s.fields.name)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(GradeFormDone.Saved, vm.s.done)
    }

    @Test
    fun `sua chua doi gi thi nut luu tat, doi lai nhu cu cung tat`() = runTest {
        val vm = form(gradeItem())
        assertFalse(vm.s.canSave || vm.s.unsaved)
        vm.name("Khác")
        assertTrue(vm.s.canSave && vm.s.unsaved)
        vm.name("Kiểm tra 15 phút")
        assertFalse(vm.s.canSave || vm.s.unsaved)
        vm.update { it.copy(weight = "2") }
        press(vm)
        assertEquals("""{"weight":2.0}""", api.writes.single().body.toString())
    }

    @Test
    fun `chua roi may thi chac chan chua luu, gui lai cung khoa, sua noi dung thi khoa moi`() = runTest {
        repeat(2) { api.answers += { throw UnknownHostException() } }
        val vm = form()
        vm.name("A")
        press(vm)
        assertEquals(GradeProblem.Network, vm.s.problem)
        assertFalse(vm.s.saveUnsure)
        assertEquals("A", vm.s.fields.name)
        press(vm)
        vm.name("B")
        press(vm)
        assertEquals(api.writes[0].key, api.writes[1].key)
        assertNotEquals(api.writes[1].key, api.writes[2].key)
        assertEquals(GradeFormDone.Saved, vm.s.done)
        assertEquals(1, api.items.count { it.name == "B" })
    }

    @Test
    fun `mat phan hoi khi tao roi sua them thi khong tao hai dau diem`() = runTest {
        api.loseNext = true
        val vm = form()
        vm.name("A")
        press(vm)
        assertTrue(vm.s.saveUnsure && vm.s.unsure)
        assertNull(vm.s.problem)
        vm.name("B")
        press(vm)
        assertEquals(listOf("create", "create", "update"), api.writes.map { it.op })
        assertEquals(api.writes[0], api.writes[1])
        assertNotEquals(api.writes[1].key, api.writes[2].key)
        assertEquals("""{"name":"B"}""", api.writes[2].body.toString())
        assertEquals(listOf("Kiểm tra 15 phút", "B"), api.items.map { it.name })
        assertEquals(GradeFormDone.Saved, vm.s.done)
    }

    @Test
    fun `chua ro thi chua roi may, 401, 402, 403, 429, 5xx, dang xu ly van la chua ro va giu khoa`() = runTest {
        api.loseNext = true
        val vm = form(gradeItem())
        vm.name("A")
        press(vm)
        api.answers += { throw UnknownHostException() }
        listOf(401 to "TOKEN_EXPIRED", 402 to "READONLY_PLAN_LIMIT", 403 to "FORBIDDEN", 409 to "IDEMPOTENCY_IN_PROGRESS", 429 to "RATE_LIMITED", 500 to "INTERNAL_ERROR")
            .forEach { (status, code) -> api.answers += { refusal<GradeItemDto>(status, code) } }
        repeat(7) {
            press(vm)
            assertTrue("lần $it", vm.s.saveUnsure && vm.s.canSave)
            assertNull(vm.s.problem)
        }
        press(vm)
        assertEquals(GradeFormDone.Saved, vm.s.done)
        assertEquals(1, api.writes.map { it.key }.distinct().size)
    }

    @Test
    fun `chua ro roi bi tu choi han thi la chua luu, chua gui phan sua them, lan sau khoa moi`() = runTest {
        api.answers += { throw IOException() }
        api.answers += { refusal<GradeItemDto>(422, "VALIDATION_FAILED") }
        val vm = form(gradeItem())
        vm.name("A")
        press(vm)
        vm.name("B")
        press(vm)
        assertEquals(2, api.writes.size)
        assertFalse(vm.s.saveUnsure)
        assertEquals(GradeProblem.Later, vm.s.problem)
        press(vm)
        assertNotEquals(api.writes[1].key, api.writes[2].key)
        assertEquals("""{"name":"B"}""", api.writes[2].body.toString())
    }

    @Test
    fun `lan truoc da luu, phan sua them khong luu duoc thi noi ro`() = runTest {
        api.loseNext = true
        val vm = form()
        vm.name("A")
        press(vm)
        vm.name("B")
        api.answers += null
        api.answers += { refusal<GradeItemDto>(422, "VALIDATION_FAILED") }
        press(vm)
        assertEquals(GradeProblem.Partly, vm.s.problem)
        assertEquals("A", vm.s.base!!.name)
        assertEquals("B", vm.s.fields.name)
        assertTrue(vm.s.dirty)
    }

    @Test
    fun `A2 da co diem thi khong doi duoc thang, he so van doi duoc`() = runTest {
        val item = gradeItem(graded = 2)
        api.items = listOf(item)
        val vm = form(item)
        vm.update { it.copy(scale = "100", weight = "2") }
        assertEquals("10" to "2", vm.s.fields.scale to vm.s.fields.weight)
        press(vm)
        assertEquals("""{"weight":2.0}""", api.writes.single().body.toString())
    }

    @Test
    fun `A2 may khac vua nhap diem thi tra thang cu, khoa o, giu o khac, luu lai duoc`() = runTest {
        api.items = listOf(gradeItem(graded = 4, left = 1, comments = 2))
        val vm = form(gradeItem())
        vm.update { it.copy(name = "Mới", scale = "100") }
        press(vm)
        assertEquals(GradeProblem.ScaleKept, vm.s.problem)
        assertEquals("Mới" to "10", vm.s.fields.name to vm.s.fields.scale)
        assertEquals(listOf(4, 1, 2), vm.s.base!!.run { listOf(gradedCount, gradedLeftCount, commentCount) })
        assertTrue(vm.s.base!!.scaleLocked)
        press(vm)
        assertEquals("""{"name":"Mới"}""", api.writes.last().body.toString())
        assertNotEquals(api.writes[0].key, api.writes[1].key)
        assertEquals(GradeFormDone.Saved, vm.s.done)
    }

    @Test
    fun `A14 lop vua thanh chi xem hoac luu tru thi khoa nut, giu noi dung`() = runTest {
        val cases = listOf(
            Triple(402, "READONLY_PLAN_LIMIT", "{}") to GradeProblem.ReadOnly,
            Triple(409, "CONFLICT_STALE", """{"reason":"class_archived"}""") to GradeProblem.Archived,
        )
        cases.forEach { (answer, problem) ->
            val vm = form(gradeItem())
            vm.name("A")
            api.answers += { refusal<GradeItemDto>(answer.first, answer.second, answer.third) }
            press(vm)
            assertEquals(problem, vm.s.problem)
            assertFalse(vm.s.canSave)
            assertTrue(vm.s.unsaved)
            vm.askDelete()
            assertFalse(vm.s.confirmDelete)
        }
    }

    @Test
    fun `sua dau diem vua bi xoa o may khac thi bao da bi xoa`() = runTest {
        api.answers += { refusal<GradeItemDto>(404, "NOT_FOUND") }
        val vm = form(gradeItem())
        vm.name("A")
        press(vm)
        assertTrue(vm.s.gone && vm.s.dirty)
        assertNull(vm.s.done)
    }

    @Test
    fun `A12 xoa chua co diem gui ngay, co diem gui force`() = runTest {
        val vm = form(gradeItem())
        vm.askDelete()
        assertTrue(vm.s.confirmDelete)
        vm.keep()
        assertTrue(api.writes.isEmpty() && !vm.s.confirmDelete)
        vm.askDelete()
        vm.delete()
        vm.delete()
        advanceUntilIdle()
        assertNull(api.writes.single().body)
        assertEquals(GradeFormDone.Deleted, vm.s.done)

        val graded = gradeItem("g9", graded = 3)
        api.items = listOf(graded)
        val other = form(graded)
        other.delete()
        advanceUntilIdle()
        assertEquals(true, api.writes.last().body)
        assertEquals(GradeFormDone.Deleted, other.s.done)
    }

    @Test
    fun `A12 vua co diem luc xoa thi hoi lai voi so em moi, khong tu xoa`() = runTest {
        api.items = listOf(gradeItem(graded = 5, left = 1))
        val vm = form(gradeItem())
        vm.delete()
        advanceUntilIdle()
        assertTrue(vm.s.confirmDelete)
        assertEquals(5 to 1, vm.s.base!!.gradedCount to vm.s.base!!.gradedLeftCount)
        assertEquals(1, api.writes.size)
        assertNull(vm.s.done)
        vm.delete()
        advanceUntilIdle()
        assertEquals(listOf(null, true), api.writes.map { it.body })
        assertNotEquals(api.writes[0].key, api.writes[1].key)
        assertEquals(GradeFormDone.Deleted, vm.s.done)
    }

    @Test
    fun `xoa mat phan hoi thi thu lai cung khoa, chua roi may thi bao chua xoa`() = runTest {
        api.answers += { throw UnknownHostException() }
        val vm = form(gradeItem())
        vm.delete()
        advanceUntilIdle()
        assertEquals(GradeProblem.Network, vm.s.deleteProblem)
        assertFalse(vm.s.deleteUnsure)
        api.loseNext = true
        vm.delete()
        advanceUntilIdle()
        assertTrue(vm.s.deleteUnsure && vm.s.unsaved)
        vm.delete()
        advanceUntilIdle()
        assertEquals(1, api.writes.map { it.key }.distinct().size)
        assertEquals(GradeFormDone.Deleted, vm.s.done)
    }

    @Test
    fun `xoa dau diem may khac da xoa thi coi nhu xong`() = runTest {
        api.answers += { refusal<Unit>(404, "NOT_FOUND") }
        val vm = form(gradeItem())
        vm.delete()
        advanceUntilIdle()
        assertEquals(GradeFormDone.Deleted, vm.s.done)
    }

    @Test
    fun `L11 dung lai app giua form them thi con nguyen noi dung`() = runTest {
        val vm = form(saved = saved)
        assertFalse(reborn().s.unsaved)
        vm.update { it.copy(name = "Giữa kỳ", kind = "homework", date = TODAY.minusDays(3), scale = "8,", weight = "2") }
        val again = reborn()
        assertEquals(vm.s.fields, again.s.fields)
        assertTrue(again.s.unsaved && !again.s.unsure)
        // Trở về đúng nội dung lúc mở form thì không còn gì để hỏi.
        again.update { GradeFields(date = TODAY) }
        assertFalse(again.s.unsaved)
    }

    @Test
    fun `L11 dung lai app giua form sua thi giu ban goc, chi gui truong doi`() = runTest {
        val vm = form(gradeItem(), saved)
        vm.name("Tên mới")
        val again = reborn(gradeItem(name = "Bản khác"))
        assertEquals(gradeItem(), again.s.base)
        press(again)
        assertEquals("""{"name":"Tên mới"}""", api.writes.single().body.toString())
        assertEquals(GradeFormDone.Saved, again.s.done)
    }

    @Test
    fun `L11 dung lai khi lenh tao chua ro thi gui lai dung khoa cu, khong tao trung`() = runTest {
        api.loseNext = true
        val vm = form(saved = saved)
        vm.name("A")
        press(vm)
        vm.name("B")
        val again = reborn()
        assertTrue(again.s.saveUnsure && again.s.canSave)
        assertEquals("B", again.s.fields.name)
        press(again)
        assertEquals(listOf("create", "create", "update"), api.writes.map { it.op })
        assertEquals(api.writes[0], api.writes[1])
        assertEquals(listOf("Kiểm tra 15 phút", "B"), api.items.map { it.name })
        assertEquals(GradeFormDone.Saved, again.s.done)
    }

    @Test
    fun `L11 app bi dung luc dang gui thi la chua ro, gui lai cung khoa`() = runTest {
        api.onWrite = { CompletableDeferred<Unit>().await() }
        val vm = form(saved = saved)
        vm.name("A")
        press(vm)
        val again = reborn()
        assertTrue(again.s.saveUnsure)
        assertNull(again.s.sending)
        api.onWrite = {}
        press(again)
        assertEquals(api.writes[0], api.writes[1])
        assertEquals(GradeFormDone.Saved, again.s.done)
    }

    @Test
    fun `L11 app bi dung luc dang gui lenh xoa thi la chua ro, gui lai cung khoa`() = runTest {
        val item = gradeItem(graded = 3)
        api.items = listOf(item)
        api.onWrite = { CompletableDeferred<Unit>().await() }
        val vm = form(item, saved)
        vm.delete()
        advanceUntilIdle()
        assertEquals(GradeSending.Delete, vm.s.sending)
        val again = reborn(item)
        assertTrue(again.s.deleteUnsure && again.s.unsaved)
        assertNull(again.s.sending)
        api.onWrite = {}
        again.delete()
        advanceUntilIdle()
        assertEquals(api.writes[0], api.writes[1])
        assertEquals(GradeFormDone.Deleted, again.s.done)
    }

    @Test
    fun `L11 dung lai sau lan chua roi may thi khong bao chua ro, van dung khoa cu`() = runTest {
        api.answers += { throw UnknownHostException() }
        val vm = form(saved = saved)
        vm.name("A")
        press(vm)
        val again = reborn()
        assertFalse(again.s.unsure)
        press(again)
        assertEquals(api.writes[0], api.writes[1])
    }

    @Test
    fun `L11 dung lai khi lenh xoa chua ro thi thu lai dung khoa va force cu`() = runTest {
        val item = gradeItem(graded = 3)
        api.items = listOf(item)
        api.loseNext = true
        val vm = form(item, saved)
        vm.delete()
        advanceUntilIdle()
        val again = reborn(item)
        assertTrue(again.s.deleteUnsure && again.s.unsaved)
        again.delete()
        advanceUntilIdle()
        assertEquals(api.writes[0], api.writes[1])
        assertEquals(true, api.writes[1].body)
        assertEquals(GradeFormDone.Deleted, again.s.done)
    }

    @Test
    fun `L11 dung lai ngay sau khi luu xong thi dong form, khong mo thanh form sua`() = runTest {
        val vm = form(saved = saved)
        vm.name("A")
        press(vm)
        assertEquals(GradeFormDone.Saved, reborn().s.done)
    }

    @Test
    fun `A14 luu chua ro roi 402 khi xoa thi van gui lai duoc lenh cu`() = runTest {
        api.loseNext = true
        val vm = form(gradeItem())
        vm.name("A")
        press(vm)
        api.answers += { refusal<Unit>(402, "READONLY_PLAN_LIMIT") }
        vm.delete()
        advanceUntilIdle()
        assertEquals(GradeProblem.ReadOnly, vm.s.deleteProblem)
        assertTrue(vm.s.closed && vm.s.saveUnsure && vm.s.canSave)
        press(vm)
        assertEquals(api.writes[0], api.writes[2])
        assertEquals(GradeFormDone.Saved, vm.s.done)
    }

    @Test
    fun `A14 lop chi xem thi gui lai lenh cu xong khong gui phan sua them`() = runTest {
        api.loseNext = true
        val vm = form(gradeItem())
        vm.name("A")
        press(vm)
        api.answers += { refusal<Unit>(402, "READONLY_PLAN_LIMIT") }
        vm.delete()
        advanceUntilIdle()
        vm.name("B")
        press(vm)
        assertEquals(listOf("update", "delete", "update"), api.writes.map { it.op })
        assertEquals("A" to "B", vm.s.base!!.name to vm.s.fields.name)
        assertEquals(GradeProblem.ReadOnly, vm.s.problem)
        assertFalse(vm.s.saveUnsure || vm.s.canSave)
        assertNull(vm.s.done)
    }

    @Test
    fun `A14 xoa chua ro roi 402 khi luu thi van thu xoa lai duoc cung khoa`() = runTest {
        api.loseNext = true
        val vm = form(gradeItem())
        vm.delete()
        advanceUntilIdle()
        api.answers += { refusal<GradeItemDto>(402, "READONLY_PLAN_LIMIT") }
        vm.name("A")
        press(vm)
        assertTrue(vm.s.closed && vm.s.deleteUnsure)
        assertFalse(vm.s.canSave)
        // Lần thử lại vẫn 402 thì vẫn chưa rõ, nút lưu vẫn khóa.
        api.answers += { refusal<Unit>(402, "READONLY_PLAN_LIMIT") }
        vm.delete()
        advanceUntilIdle()
        assertTrue(vm.s.closed && vm.s.deleteUnsure)
        vm.delete()
        advanceUntilIdle()
        assertEquals(1, api.writes.filter { it.op == "delete" }.distinct().size)
        assertEquals(GradeFormDone.Deleted, vm.s.done)
    }

    @Test
    fun `luu chua ro roi xoa thi xoa xong la xong, khong hoi them`() = runTest {
        api.loseNext = true
        val vm = form(gradeItem())
        vm.name("A")
        press(vm)
        vm.askDelete()
        assertTrue(vm.s.confirmDelete)
        vm.delete()
        advanceUntilIdle()
        assertEquals(listOf("update", "delete"), api.writes.map { it.op })
        assertEquals(GradeFormDone.Deleted, vm.s.done)
        assertFalse(vm.s.unsaved || vm.s.saveUnsure)
        assertTrue(api.items.isEmpty())
    }

    @Test
    fun `gui lai lenh chua ro thi khong de len o may khac vua doi`() = runTest {
        api.answers += { throw IOException() }
        val vm = form(gradeItem())
        vm.name("A")
        press(vm)
        // Lần đầu chưa tới máy chủ, trong lúc đó máy khác đổi hệ số.
        api.items = listOf(gradeItem(weight = 2.0))
        press(vm)
        assertEquals(2, api.writes.size)
        assertEquals("A" to 2.0, api.items.single().run { name to weight })
        assertEquals(GradeFormDone.Saved, vm.s.done)
    }

    @Test
    fun `gui lai lenh chua ro roi gui phan sua them, o khong dong toi lay theo may chu`() = runTest {
        api.answers += { throw IOException() }
        val vm = form(gradeItem())
        vm.name("A")
        press(vm)
        vm.name("B")
        api.items = listOf(gradeItem(weight = 2.0))
        api.answers += null
        api.answers += { throw UnknownHostException() }
        press(vm)
        assertEquals(GradeProblem.Partly, vm.s.problem)
        assertEquals("B" to "2", vm.s.fields.name to vm.s.fields.weight)
        press(vm)
        assertEquals("""{"name":"B"}""", api.writes.last().body.toString())
        assertEquals("B" to 2.0, api.items.single().run { name to weight })
    }
}
