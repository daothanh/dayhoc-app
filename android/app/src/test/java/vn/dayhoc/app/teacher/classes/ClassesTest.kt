package vn.dayhoc.app.teacher.classes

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
import vn.dayhoc.app.core.network.ApiError

private fun cls(id: String = "c1", capacity: Int? = 20, enrolled: Int = 18, mode: String = "offline", rules: List<ClassRuleDto> = emptyList()) =
    ClassDto(id, "Toán 9A", "Toán", 9, mode, capacity, enrolled, rules)

// Cùng ca với ClassesTests bên iOS.
class ClassesRulesTest {
    @Test
    fun `lich cung gio thi co khung gio, thu sap xep`() {
        val rules = listOf(ClassRuleDto(5, "17:30", 90), ClassRuleDto(1, "17:30", 90), ClassRuleDto(3, "17:30", 90))
        assertEquals("T2-T4-T6 · 17:30–19:00", scheduleLine(rules))
    }

    @Test
    fun `lich khac gio chi co thu, CN cuoi, khong co lich thi null`() {
        assertEquals("T3-CN", scheduleLine(listOf(ClassRuleDto(7, "08:00", 60), ClassRuleDto(2, "18:00", 90))))
        assertNull(scheduleLine(emptyList()))
        assertEquals("T2 · 23:30–01:00", scheduleLine(listOf(ClassRuleDto(1, "23:30", 90))))
        assertEquals("T2", scheduleLine(listOf(ClassRuleDto(1, "bad", 90))))
    }

    @Test
    fun `lop day khi si so cham suc chua`() {
        assertFalse(toClassCard(cls(capacity = 20, enrolled = 18)).full)
        assertTrue(toClassCard(cls(capacity = 20, enrolled = 20)).full)
        assertFalse(toClassCard(cls(capacity = null, enrolled = 50)).full)
        assertTrue(toClassCard(cls(mode = "online")).online)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ClassesViewModelTest {
    private class FakeApi : FakeClassesApi() {
        var failAll = false

        init {
            fail = { if (failAll) ApiError.Network else null }
            page = { s -> if (s == "active") ClassPageDto(listOf(cls("a1"), cls("a2")), 2) else ClassPageDto(listOf(cls("r1")), 1) }
        }
    }

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `tai ca hai danh sach va so dem`() = runTest {
        val api = FakeApi()
        val vm = ClassesViewModel(api)
        vm.refresh()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(listOf("a1", "a2"), s.active.map { it.id })
        assertEquals(listOf("r1"), s.archived.map { it.id })
        assertEquals(2 to 1, s.activeTotal to s.archivedTotal)
        assertFalse(s.loading)
        assertEquals(setOf("list:active", "list:archived"), api.calls.toSet())
    }

    @Test
    fun `khong lop dang mo nao chi doc thi bao de gui lai diem danh chi doc`() = runTest {
        val api = FakeApi()
        var resumed = 0
        val vm = ClassesViewModel(api) { resumed++ }
        vm.refresh()
        advanceUntilIdle()
        assertEquals(1, resumed)
        api.page = { s -> if (s == "active") ClassPageDto(listOf(cls("a1").copy(readOnly = true)), 1) else ClassPageDto(emptyList(), 0) }
        vm.refresh()
        advanceUntilIdle()
        assertEquals(1, resumed)
    }

    @Test
    fun `lan dau loi thi failed, lam moi loi giu du lieu va bao mot lan`() = runTest {
        val api = FakeApi().apply { failAll = true }
        val vm = ClassesViewModel(api)
        vm.refresh()
        advanceUntilIdle()
        assertTrue(vm.state.value.failed)

        api.failAll = false
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.state.value.failed)

        api.failAll = true
        vm.refresh()
        advanceUntilIdle()
        assertEquals(2, vm.state.value.active.size)
        assertTrue(vm.state.value.refreshError)
        vm.refreshErrorShown()
        assertFalse(vm.state.value.refreshError)
    }
}
