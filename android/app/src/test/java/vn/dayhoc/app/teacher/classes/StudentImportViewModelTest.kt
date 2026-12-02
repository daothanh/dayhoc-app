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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError

@OptIn(ExperimentalCoroutinesApi::class)
class StudentImportViewModelTest {
    private val api = FakeClassesApi()
    private val csv = "Họ tên,SĐT phụ huynh\nLê Chi,0912345678\n,0900000000\nTrần Bình,\n".toByteArray()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `doc file roi xem truoc, sua dong loi thi kiem tra lai`() = runTest {
        val vm = StudentImportViewModel(api, "c1")
        vm.load(csv, "ds.csv")
        advanceUntilIdle()

        assertEquals(listOf(3), vm.state.value.invalid.map { it.row })
        assertEquals(listOf(2, 4), vm.state.value.valid.map { it.row })

        vm.edit(vm.state.value.row(3)!!.copy(fullName = "Phạm Dũng"))
        advanceUntilIdle()

        assertEquals(emptyList<Int>(), vm.state.value.invalid.map { it.row })
        assertEquals(listOf("import:preview", "import:preview"), api.calls)
    }

    @Test
    fun `nhap chi gui dong hop le, loi mang thi thu lai cung khoa`() = runTest {
        val vm = StudentImportViewModel(api, "c1")
        vm.load(csv, "ds.csv")
        advanceUntilIdle()
        api.fail = { if (it == "import:commit") ApiError.Network else null }

        vm.commit()
        advanceUntilIdle()
        api.fail = { null }
        vm.commit()
        advanceUntilIdle()

        val sent = api.bodies.filterIsInstance<StudentImportRequest>().filter { it.commit }
        assertEquals(listOf(listOf(2, 4), listOf(2, 4)), sent.map { b -> b.rows.map { it.row } })
        assertEquals(1, api.importKeys.takeLast(2).distinct().size)
        assertEquals(2, vm.state.value.done)
    }

    @Test
    fun `vuot han muc goi thi khong cho nhap`() = runTest {
        val base = api.importResult
        api.importResult = { req -> base(req).copy(plan = ImportPlanDto(20, 19, 2, true)) }
        val vm = StudentImportViewModel(api, "c1")
        vm.load(csv, "ds.csv")
        advanceUntilIdle()

        vm.commit()
        advanceUntilIdle()

        assertEquals(listOf("import:preview"), api.calls)
        assertNull(vm.state.value.done)
    }

    @Test
    fun `file khong doc duoc thi bao ly do, khong goi server`() = runTest {
        val vm = StudentImportViewModel(api, "c1")
        vm.load(byteArrayOf(1, 2), "a.pdf")
        advanceUntilIdle()

        assertEquals(ImportFileResult.Reason.Unreadable, vm.state.value.fileError)
        assertEquals(emptyList<String>(), api.calls)
    }
}
