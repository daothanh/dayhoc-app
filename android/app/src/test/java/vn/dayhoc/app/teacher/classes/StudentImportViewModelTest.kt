package vn.dayhoc.app.teacher.classes

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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
import vn.dayhoc.app.teacher.plan.plan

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
        val vm = StudentImportViewModel(api, plan(), "c1", Dispatchers.Main)
        vm.load("ds.csv") { csv }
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
        val vm = StudentImportViewModel(api, plan(), "c1", Dispatchers.Main)
        vm.load("ds.csv") { csv }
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
    fun `lop chi xem thi server tu choi nhap, bao che do chi xem`() = runTest {
        val vm = StudentImportViewModel(api, plan(), "c1", Dispatchers.Main)
        vm.load("ds.csv") { csv }
        advanceUntilIdle()
        api.fail = { if (it == "import:commit") ApiError.Http(ApiError.READONLY_PLAN_LIMIT, 402) else null }

        vm.commit()
        advanceUntilIdle()

        assertEquals(R.string.class_settings_read_only, vm.state.value.snack?.res)
        assertNull(vm.state.value.done)
    }

    @Test
    fun `da co cho sau khi de sau thi kiem tra lai roi nhap luon`() = runTest {
        var current = 19
        val base = api.importResult
        api.importResult = { req -> base(req).copy(plan = ImportPlanDto(20, current, 2, current + 2 > 20)) }
        val vm = StudentImportViewModel(api, plan(), "c1", Dispatchers.Main)
        vm.load("ds.csv") { csv }
        advanceUntilIdle()
        vm.commit()
        advanceUntilIdle()
        assertEquals(listOf("import:preview", "import:preview"), api.calls)
        assertEquals(19, vm.gate.state.value.dialog?.limit?.current)
        vm.gate.dismiss()

        current = 18
        vm.commit()
        advanceUntilIdle()

        assertEquals(listOf("import:preview", "import:preview", "import:preview", "import:commit"), api.calls)
        assertNull(vm.gate.state.value.dialog)
        assertEquals(2, vm.state.value.done)
    }

    @Test
    fun `file khong doc duoc thi bao ly do, khong goi server`() = runTest {
        val vm = StudentImportViewModel(api, plan(), "c1", Dispatchers.Main)
        vm.load("a.pdf") { byteArrayOf(1, 2) }
        advanceUntilIdle()

        assertEquals(ImportFileResult.Reason.Unreadable, vm.state.value.fileError)
        assertEquals(emptyList<String>(), api.calls)
    }

    @Test
    fun `doc file co trang thai dang tai, het bo nho thi bao file qua lon`() = runTest {
        val vm = StudentImportViewModel(api, plan(), "c1", Dispatchers.Main)
        vm.load("ds.csv") { throw OutOfMemoryError() }
        assertTrue(vm.state.value.loading)
        advanceUntilIdle()

        assertEquals(ImportFileResult.Reason.TooLarge, vm.state.value.fileError)
        assertEquals(false, vm.state.value.loading)
    }

    @Test
    fun `tra loi xem truoc cu ve muon khong de ban moi`() = runTest {
        val slow = object : FakeClassesApi() {
            var first = true
            override suspend fun importStudents(classId: String, key: String, body: StudentImportRequest): StudentImportResultDto {
                if (first) {
                    first = false
                    delay(1_000)
                }
                return super.importStudents(classId, key, body)
            }
        }
        val vm = StudentImportViewModel(slow, plan(), "c1", Dispatchers.Main)
        vm.load("ds.csv") { csv }
        runCurrent()
        // Lần đầu còn chờ (dòng 3 thiếu tên); sửa dòng 3 → lần hai trả ngay.
        vm.edit(vm.state.value.row(3)!!.copy(fullName = "Phạm Dũng"))
        advanceUntilIdle()

        assertEquals(emptyList<Int>(), vm.state.value.invalid.map { it.row })
        assertEquals(listOf(2, 3, 4), vm.state.value.valid.map { it.row })
    }

    @Test
    fun `sua dong roi kiem tra lai that bai thi khong nhap theo ban cu`() = runTest {
        val vm = StudentImportViewModel(api, plan(), "c1", Dispatchers.Main)
        vm.load("ds.csv") { csv }
        advanceUntilIdle()
        api.fail = { if (it == "import:preview") ApiError.Network else null }
        vm.edit(vm.state.value.row(3)!!.copy(fullName = "Phạm Dũng"))
        advanceUntilIdle()
        assertTrue(vm.state.value.previewFailed)
        vm.commit()
        advanceUntilIdle()
        assertFalse("import:commit" in api.calls)

        api.fail = { null }
        vm.preview()
        advanceUntilIdle()
        vm.commit()
        advanceUntilIdle()
        assertEquals(3, vm.state.value.done)
    }

    @Test
    fun `dang nhap thi khong sua dong duoc`() = runTest {
        val slow = object : FakeClassesApi() {
            override suspend fun importStudents(classId: String, key: String, body: StudentImportRequest): StudentImportResultDto {
                if (body.commit) delay(1_000)
                return super.importStudents(classId, key, body)
            }
        }
        val vm = StudentImportViewModel(slow, plan(), "c1", Dispatchers.Main)
        vm.load("ds.csv") { csv }
        advanceUntilIdle()
        vm.commit()
        runCurrent()
        assertTrue(vm.state.value.saving)
        vm.edit(vm.state.value.row(3)!!.copy(fullName = "Phạm Dũng"))
        advanceUntilIdle()
        assertEquals("", vm.state.value.row(3)!!.fullName)
        assertEquals(1, slow.calls.count { it == "import:preview" })
        assertEquals(2, vm.state.value.done)
    }
}
