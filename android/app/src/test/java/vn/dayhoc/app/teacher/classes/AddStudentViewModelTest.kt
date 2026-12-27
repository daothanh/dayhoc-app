package vn.dayhoc.app.teacher.classes

import androidx.lifecycle.SavedStateHandle
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.R
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.onboarding.AddedStudent
import vn.dayhoc.app.teacher.onboarding.CreateStudentRequest
import vn.dayhoc.app.teacher.onboarding.EnrollBlock
import vn.dayhoc.app.teacher.onboarding.EnrollmentDto
import vn.dayhoc.app.teacher.onboarding.FakeOnboardingApi
import vn.dayhoc.app.teacher.onboarding.OnboardingApi
import vn.dayhoc.app.teacher.onboarding.Snack
import vn.dayhoc.app.teacher.onboarding.StudentCandidate
import vn.dayhoc.app.teacher.onboarding.StudentDto
import vn.dayhoc.app.teacher.onboarding.earliestJoin
import vn.dayhoc.app.teacher.plan.plan

@OptIn(ExperimentalCoroutinesApi::class)
class AddStudentViewModelTest {
    private val api = FakeOnboardingApi()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `them hai hoc sinh lien tiep vao dung lop`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7")

        vm.adder.update(name = "Lê Chi")
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()
        vm.adder.update(name = "Trần Bình", phone = "0912345678")
        vm.adder.add("Phụ huynh của Trần Bình")
        advanceUntilIdle()

        assertEquals(listOf("c7", "c7"), api.enrollCalls.map { it.first })
        assertEquals(listOf(AddedStudent("Lê Chi", null), AddedStudent("Trần Bình", "0912345678")), vm.state.value.form.added)
        assertFalse(vm.state.value.form.busy)
    }

    private fun contact(name: String, vararg phones: String) = PickedContact(name, phones.toList())

    private fun AddStudentViewModel.names() = state.value.drafts.map { it.name }

    @Test
    fun `lien he thanh nhap, so duoc chuan hoa, so nuoc ngoai giu nguyen`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7")

        vm.addDrafts(listOf(contact("Lê Chi", "+84 912 345 678"), contact("Trần Bình"), contact("Phạm Dũng", "gọi sau"), contact("Vũ An", "+65 9123 4567")))

        assertEquals(
            listOf("Lê Chi" to "0912345678", "Trần Bình" to null, "Phạm Dũng" to null, "Vũ An" to "+6591234567"),
            vm.state.value.drafts.map { it.name to it.phone },
        )
        assertNull(vm.state.value.snack)
    }

    @Test
    fun `lan chon sau nam tren cung, nhap cu con nguyen`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7")
        vm.addDrafts(listOf(contact("Lê Chi", "0912345678")))
        vm.renameDraft(vm.state.value.drafts.single().key, "Chi (em)")

        vm.addDrafts(listOf(contact("Trần Bình", "0987654321"), contact("Phạm Dũng", "0900000001")))

        assertEquals(listOf("Trần Bình", "Phạm Dũng", "Chi (em)"), vm.names())
        assertEquals(3, vm.state.value.drafts.map { it.key }.toSet().size)
    }

    @Test
    fun `chon lai lien he cu thi bao, so theo ten va so goc du da sua ten`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7")
        vm.addDrafts(listOf(contact("Mẹ Chi", "0912345678"), contact("Trần Bình")))
        vm.renameDraft(vm.state.value.drafts.first().key, "Lê Chi")

        vm.addDrafts(listOf(contact("Mẹ Chi", "+84912345678")))
        assertEquals(Snack(R.string.contacts_already_one, args = listOf("Mẹ Chi")), vm.state.value.snack)

        vm.addDrafts(listOf(contact("Mẹ Chi", "0912345678"), contact("Trần Bình"), contact("Vũ An")))
        assertEquals(Snack(R.string.contacts_already_many, args = listOf(2)), vm.state.value.snack)
        assertEquals(listOf("Vũ An", "Lê Chi", "Trần Bình"), vm.names())
    }

    @Test
    fun `trung so khac ten thi giu ca hai`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7")
        vm.addDrafts(listOf(contact("Lê Chi", "0912345678"), contact("Lê An", "0912345678")))
        assertEquals(listOf("Lê Chi", "Lê An"), vm.names())
        assertNull(vm.state.value.snack)
    }

    @Test
    fun `nhan ra em da them va em dang o form, bo nhap roi thi chon lai duoc`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7")
        vm.addDrafts(listOf(contact("Lê Chi", "0912345678"), contact("Trần Bình", "123")))
        vm.saveAll { it }
        advanceUntilIdle()
        // Lê Chi đã vào lớp, Trần Bình nằm lại form vì số sai.
        assertEquals("Trần Bình", vm.state.value.form.name)

        vm.addDrafts(listOf(contact("Lê Chi", "0912345678"), contact("Trần Bình", "123")))
        assertEquals(Snack(R.string.contacts_already_many, args = listOf(2)), vm.state.value.snack)
        assertTrue(vm.state.value.drafts.isEmpty())

        // Xóa hết ô trong form = bỏ em đó.
        vm.adder.update(name = "", phone = "")
        vm.addDrafts(listOf(contact("Trần Bình", "123")))
        assertEquals(listOf("Trần Bình"), vm.names())
        vm.removeDraft(vm.state.value.drafts.single().key)
        vm.addDrafts(listOf(contact("Trần Bình", "123")))
        assertEquals(listOf("Trần Bình"), vm.names())
    }

    @Test
    fun `em tu danh ba dung o form thi van la luu, sua xong luu tiep`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7")
        vm.addDrafts(listOf(contact("Lê Chi", "123")))
        vm.saveAll { it }
        advanceUntilIdle()

        assertTrue(vm.state.value.drafts.isEmpty())
        assertTrue(vm.state.value.fromContacts)
        assertEquals(1, vm.state.value.pendingCount)
        assertTrue(vm.state.value.form.phoneError)
        assertFalse(vm.state.value.savingAll)
        assertEquals(1, vm.state.value.saveStops)

        // Xóa tên để gõ lại: chưa có tên thì báo lỗi, không mất số.
        vm.adder.update(name = "")
        vm.saveAll { it }
        advanceUntilIdle()
        assertTrue(vm.state.value.form.nameError)
        assertEquals("123", vm.state.value.form.phone)
        assertEquals(2, vm.state.value.saveStops)

        vm.adder.update(name = "Lê Chi", phone = "0912345678")
        vm.saveAll { it }
        advanceUntilIdle()
        assertEquals(listOf(AddedStudent("Lê Chi", "0912345678")), vm.state.value.form.added)
        assertFalse(vm.state.value.fromContacts)
        assertEquals(2, vm.state.value.saveStops)
    }

    @Test
    fun `xoa ten em khong co so thi bo nguon, luu tay xong van chon lai duoc`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7")
        val picked = contact("Tên từ danh bạ")
        vm.addDrafts(listOf(picked))
        api.createStudentError = ApiError.Network
        vm.saveAll { it }
        advanceUntilIdle()
        assertTrue(vm.state.value.fromContacts)

        vm.adder.update(name = "  ")
        assertNull(vm.state.value.formSource)
        assertFalse(vm.state.value.fromContacts)
        api.createStudentError = null
        vm.adder.update(name = "Học sinh nhập tay")
        vm.adder.add("Phụ huynh")
        advanceUntilIdle()
        assertTrue(vm.state.value.addedSources.isEmpty())

        vm.addDrafts(listOf(picked))
        assertEquals(listOf(picked.name), vm.names())
    }

    @Test
    fun `nhap khong co so bi xoa ten truoc khi luu van dung o form`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7")
        vm.addDrafts(listOf(contact("Tên từ danh bạ"), contact("Học sinh tiếp theo")))
        vm.renameDraft(vm.state.value.drafts.first().key, "")

        repeat(2) {
            vm.saveAll { it }
            advanceUntilIdle()
        }

        assertTrue(vm.state.value.form.nameError)
        assertEquals(ContactSource("Tên từ danh bạ", null), vm.state.value.formSource)
        assertEquals(2, vm.state.value.pendingCount)
        assertEquals(listOf("Học sinh tiếp theo"), vm.names())
        assertEquals(2, vm.state.value.saveStops)
        assertTrue(api.studentCalls.isEmpty())
    }

    @Test
    fun `chi go so ma chua go ten thi luu nhap khong de len so do`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7")
        vm.adder.update(phone = "0987654321")
        vm.addDrafts(listOf(contact("Lê Chi")))
        vm.saveAll { it }
        advanceUntilIdle()
        assertEquals("0987654321", vm.state.value.form.phone)
        assertTrue(vm.state.value.form.nameError)
        assertEquals(listOf("Lê Chi"), vm.names())
    }

    @Test
    fun `mot nguoi nhieu so thi mot nhap, lay so dau va dem so khac nhau`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7")
        vm.addDrafts(listOf(contact("Lê Chi", "0912345678", "+84 912 345 678", "0987654321")))
        val d = vm.state.value.drafts.single()
        assertEquals("0912345678" to 2, d.phone to d.phoneCount)
    }

    @Test
    fun `gop dong cua bo chon theo lien he, giu thu tu`() {
        assertEquals(
            listOf(contact("Lê Chi", "1", "3"), contact("Trần Bình", "2"), contact("Không khóa", "4"), contact("Không khóa", "5")),
            groupContacts(
                listOf(
                    ContactRow("k1", "Lê Chi", "1"), ContactRow("k2", "Trần Bình", "2"), ContactRow("k1", "Lê Chi", "3"),
                    ContactRow(null, "Không khóa", "4"), ContactRow(null, "Không khóa", "5"),
                ),
            ),
        )
    }

    @Test
    fun `khoa rong hoac chi co khoang trang khong gop lien he`() {
        val names = listOf("Tên A", "Tên B", "Tên C", "Tên D")
        val rows = listOf("", "", "  ", "  ").zip(names) { key, name -> ContactRow(key, name, null) }

        assertEquals(names.map { contact(it) }, groupContacts(rows))
    }

    @Test
    fun `doc loi hoac rong thi bao, nhap cu con nguyen`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7")
        vm.pick { listOf(contact("Lê Chi")) }
        advanceUntilIdle()
        val reads = listOf<suspend () -> List<PickedContact>>({ throw SecurityException("hết quyền") }, { emptyList() }, { listOf(contact("  ", "0912345678")) })
        reads.forEach { read ->
            vm.snackShown()
            vm.pick(read)
            advanceUntilIdle()
            assertEquals(Snack(R.string.contacts_read_failed), vm.state.value.snack)
            assertEquals(listOf("Lê Chi"), vm.names())
        }
    }

    @Test
    fun `ket qua chon so ve muon khong ghi de form da sua`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7")
        vm.adder.update(name = "Học sinh mẫu")
        vm.adder.pickedPhone {
            vm.adder.update(phone = "+12025550100")
            "+12025550101"
        }

        assertEquals("+12025550100", vm.state.value.form.phone)
        assertFalse(vm.state.value.form.readingPhone)
    }

    @Test
    fun `cho doc so tu danh ba thi khong them hoac luu som`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7")
        vm.addDrafts(listOf(contact("Nháp mẫu")))
        vm.adder.update(name = "Học sinh mẫu")
        val result = CompletableDeferred<String?>()
        val reading = launch { vm.adder.pickedPhone { result.await() } }
        runCurrent()

        val before = vm.state.value
        assertTrue(before.form.readingPhone)
        assertNull(vm.adder.add("Phụ huynh"))
        vm.saveAll { it }
        runCurrent()
        assertTrue(api.studentCalls.isEmpty())
        assertEquals(before, vm.state.value)

        result.complete("+1 (202) 555-0100")
        reading.join()
        assertFalse(vm.state.value.form.readingPhone)
        vm.saveAll { it }
        advanceUntilIdle()

        assertEquals(listOf("Học sinh mẫu", "Nháp mẫu"), api.studentCalls.map { it.fullName })
        assertEquals("+12025550100", api.studentCalls.first().guardians?.single()?.phone)
    }

    /** Hệ thống dừng app rồi dựng lại: chỉ còn những gì nằm trong [SavedStateHandle]. */
    private fun SavedStateHandle.afterDeath() = SavedStateHandle(keys().associateWith { get<Any?>(it) })

    @Test
    fun `app bi dung khi bo chon dang mo thi con nguyen, ket qua cong vao nhap cu`() = runTest {
        val saved = SavedStateHandle()
        val vm = AddStudentViewModel(api, plan(), "c7", saved)
        vm.addDrafts(listOf(contact("Đã Thêm", "0900000001"), contact("Mẹ Chi", "0912345678", "0987654321"), contact("Sai Số", "123")))
        vm.renameDraft(vm.state.value.drafts[1].key, "Lê Chi")
        api.createStudentError = null
        vm.saveAll { it }
        advanceUntilIdle()
        vm.addDrafts(listOf(contact("Trần Bình")))
        vm.adder.update(name = "Sai Số A")
        val before = vm.state.value

        val again = AddStudentViewModel(api, plan(), "c7", saved.afterDeath())

        assertEquals(before.copy(snack = null, saveStops = 0, form = before.form.copy(showErrors = false)), again.state.value)
        assertEquals("Sai Số A" to "123", again.state.value.form.run { name to phone })
        assertEquals(listOf("Đã Thêm", "Lê Chi"), again.state.value.form.added.map { it.name })
        assertTrue(again.state.value.fromContacts)

        again.pick { listOf(contact("Vũ An"), contact("Mẹ Chi", "0912345678"), contact("Sai Số", "123"), contact("Trần Bình")) }
        advanceUntilIdle()
        assertEquals(listOf("Vũ An", "Trần Bình"), again.names())
        assertEquals(2, again.state.value.drafts.map { it.key }.toSet().size)
        assertEquals(Snack(R.string.contacts_already_many, args = listOf(3)), again.state.value.snack)
    }

    @Test
    fun `dung lai giua luc luu thi khong ket o trang thai dang luu, em dang luu con trong form`() = runTest {
        val saved = SavedStateHandle()
        val vm = AddStudentViewModel(api, plan(), "c7", saved)
        vm.addDrafts(listOf(contact("Lê Chi", "0912345678"), contact("Trần Bình")))
        api.enrollError = ApiError.Network
        vm.saveAll { it }
        advanceUntilIdle()
        assertTrue(vm.state.value.form.enrollFailed)
        val firstId = api.studentCalls.single().id
        vm.adder.update(name = "Tên khác", phone = "+12025550100")

        val again = AddStudentViewModel(api, plan(), "c7", saved.afterDeath())
        with(again.state.value) {
            assertFalse(savingAll || form.busy || form.enrollFailed)
            assertEquals("Lê Chi" to "0912345678", form.name to form.phone)
            assertEquals(2, pendingCount)
        }
        api.enrollError = null
        again.saveAll { it }
        advanceUntilIdle()
        assertEquals(listOf("Lê Chi", "Trần Bình"), again.state.value.form.added.map { it.name })
        assertEquals(listOf("Lê Chi", "Trần Bình"), api.studentCalls.map { it.fullName })
        assertEquals(firstId, api.enrollCalls.first().second)
        assertNull(again.state.value.form.creation)
    }

    @Test
    fun `mat phan hoi tao ho so thi dung lai dung id trong danh sach trung`() = runTest {
        val saved = SavedStateHandle()
        val beforeDeath = object : OnboardingApi by api {
            override suspend fun createStudent(key: String, body: CreateStudentRequest): StudentDto {
                api.createStudent(key, body)
                awaitCancellation()
            }
        }
        val vm = AddStudentViewModel(beforeDeath, plan(), "c7", saved)
        vm.adder.update(name = "Học sinh mẫu", phone = "+12025550100")
        val creating = requireNotNull(vm.adder.add("Phụ huynh"))
        runCurrent()
        val sent = api.studentCalls.single()
        val restored = saved.afterDeath()
        creating.cancelAndJoin()

        val candidate = buildJsonObject {
            put("id", sent.id)
            put("fullName", sent.fullName)
        }
        api.createStudentError = ApiError.Http(
            ApiError.STUDENT_POSSIBLE_DUPLICATE, 409, details = JsonObject(mapOf("candidates" to JsonArray(listOf(candidate)))),
        )
        val again = AddStudentViewModel(api, plan(), "c7", restored)
        again.adder.add("Phụ huynh")
        advanceUntilIdle()

        assertEquals(listOf(sent, sent), api.studentCalls)
        assertEquals(listOf("c7" to sent.id), api.enrollCalls)
        assertNull(again.state.value.form.duplicates)
    }

    @Test
    fun `timeout roi sua cach viet va xac nhan them moi van dung cung id`() = runTest {
        val saved = SavedStateHandle()
        val vm = AddStudentViewModel(api, plan(), "c7", saved)
        vm.adder.update(name = "Học sinh mẫu", phone = "+12025550100")
        api.createStudentError = ApiError.Timeout
        vm.adder.add("Phụ huynh")
        advanceUntilIdle()
        val sent = api.studentCalls.single()

        vm.adder.update(name = "  Học sinh mẫu ", phone = "001 (202) 555-0100")
        val again = AddStudentViewModel(api, plan(), "c7", saved.afterDeath())
        assertEquals(sent.id, again.state.value.form.creation?.id)
        val candidate = buildJsonObject {
            put("id", "ho-so-khac")
            put("fullName", sent.fullName)
        }
        api.createStudentError = ApiError.Http(
            ApiError.STUDENT_POSSIBLE_DUPLICATE, 409, details = JsonObject(mapOf("candidates" to JsonArray(listOf(candidate)))),
        )
        again.adder.add("Phụ huynh")
        advanceUntilIdle()
        assertEquals(listOf("ho-so-khac"), again.state.value.form.duplicates?.map { it.id })

        api.createStudentError = ApiError.Http(ApiError.CONFLICT_STALE, 409)
        again.adder.confirmNew()
        advanceUntilIdle()

        assertEquals(listOf(sent, sent, sent.copy(confirmNew = true)), api.studentCalls)
        assertEquals(listOf("c7" to sent.id), api.enrollCalls)
    }

    @Test
    fun `sua ten hoac so xoa id da luu ke ca khi go lai nhu cu`() = runTest {
        val edits = listOf<(AddStudentViewModel) -> Unit>(
            {
                it.adder.update(name = "Tên khác")
                it.adder.update(name = "Học sinh mẫu")
            },
            {
                it.adder.update(phone = "+12025550101")
                it.adder.update(phone = "+12025550100")
            },
        )
        for (edit in edits) {
            val saved = SavedStateHandle()
            val vm = AddStudentViewModel(api, plan(), "c7", saved)
            vm.adder.update(name = "Học sinh mẫu", phone = "+12025550100")
            api.createStudentError = ApiError.Network
            vm.adder.add("Phụ huynh")
            advanceUntilIdle()
            val first = api.studentCalls.last()
            edit(vm)

            val again = AddStudentViewModel(api, plan(), "c7", saved.afterDeath())
            assertNull(again.state.value.form.creation)
            api.createStudentError = null
            again.adder.add("Phụ huynh")
            advanceUntilIdle()
            val second = api.studentCalls.last()
            assertEquals(first.copy(id = second.id), second)
            assertTrue(first.id != second.id)
        }
    }

    @Test
    fun `tao em A het gio, dung lai man roi doi sang em B thi tao id moi`() = runTest {
        val saved = SavedStateHandle()
        val vm = AddStudentViewModel(api, plan(), "c7", saved)
        vm.adder.update(name = "Học sinh A", phone = "+12025550100")
        api.createStudentError = ApiError.Timeout
        vm.adder.add("Phụ huynh A")
        advanceUntilIdle()
        val first = api.studentCalls.single()

        val restored = AddStudentViewModel(api, plan(), "c7", saved.afterDeath())
        assertEquals(first.id, restored.state.value.form.creation?.id)
        restored.adder.update(name = "Học sinh B", phone = "+12025550101")
        api.createStudentError = null
        restored.adder.add("Phụ huynh B")
        advanceUntilIdle()
        val second = api.studentCalls.last()
        assertEquals("Học sinh B", second.fullName)
        assertTrue(first.id != second.id)
        assertEquals(listOf("c7" to second.id), api.enrollCalls)
    }

    @Test
    fun `vuot 200 em chi nhan toi tran ke ca em o form, bo mot em thi chon tiep`() {
        val vm = AddStudentViewModel(api, plan(), "c7")
        vm.adder.update(name = "Học sinh nhập tay")
        val batch = List(198) { contact("Học sinh $it") }
        vm.addDrafts(batch)
        assertTrue(vm.canPickMore())
        vm.addDrafts(listOf(batch.first(), contact("Vừa đủ"), contact("Vượt trần")))
        assertEquals(200, vm.state.value.pendingCount)
        assertEquals(listOf("Vừa đủ") + batch.map { it.name }, vm.names())
        assertEquals(Snack(R.string.contacts_pending_limit), vm.state.value.snack)

        vm.snackShown()
        assertFalse(vm.canPickMore())
        assertEquals(Snack(R.string.contacts_pending_limit), vm.state.value.snack)
        vm.addDrafts(listOf(contact("Vượt trần")))
        assertEquals(200, vm.state.value.pendingCount)

        vm.removeDraft(vm.state.value.drafts.first().key)
        assertTrue(vm.canPickMore())
        vm.snackShown()
        vm.addDrafts(listOf(contact("Vừa đủ lần nữa")))
        assertEquals("Vừa đủ lần nữa", vm.names().first())
        assertNull(vm.state.value.snack)
    }

    @Test
    fun `200 nhap dai nhat van vua gioi han luu trang thai`() = runTest {
        val saved = SavedStateHandle()
        val vm = AddStudentViewModel(api, plan(), "c7", saved)
        vm.addDrafts(List(200) { contact("$it" + "ễ".repeat(200)) })

        assertEquals(200, vm.names().size)
        assertFalse(vm.state.value.canEditForm)
        vm.adder.update(name = "Học sinh nhập tay")
        assertEquals(200, vm.state.value.pendingCount)
        assertFalse(vm.state.value.hasFormStudent)
        // Bundle ghi chuỗi UTF-16; giao dịch Binder cả app chung khoảng 1 MB.
        val bytes = saved.get<String>(AddStudentViewModel.KEPT)!!.length * 2
        assertTrue("$bytes", bytes < 80_000)
        assertEquals(vm.names(), AddStudentViewModel(api, plan(), "c7", saved.afterDeath()).names())
    }

    @Test
    fun `luu gon ten goc va van khoi phuc ten da sua cung nguon da them`() = runTest {
        val saved = SavedStateHandle()
        val vm = AddStudentViewModel(api, plan(), "c7", saved)
        val unchanged = contact("Tên không sửa")
        val renamed = contact("Tên gốc")
        vm.addDrafts(listOf(unchanged, renamed))
        vm.renameDraft(vm.state.value.drafts.last().key, "Tên đã sửa")

        fun assertNamesStoredOnce() {
            val snapshot = saved.get<String>(AddStudentViewModel.KEPT)!!
            for (name in listOf(unchanged.name, renamed.name, "Tên đã sửa")) {
                assertEquals(name, 1, snapshot.split("\"$name\"").size - 1)
            }
        }

        assertNamesStoredOnce()
        val restoredDrafts = AddStudentViewModel(api, plan(), "c7", saved.afterDeath()).state.value.drafts
        assertEquals(vm.state.value.drafts, restoredDrafts)

        vm.saveAll { it }
        advanceUntilIdle()
        assertNamesStoredOnce()
        val again = AddStudentViewModel(api, plan(), "c7", saved.afterDeath())
        assertEquals(vm.state.value.form.added, again.state.value.form.added)
        again.addDrafts(listOf(unchanged, renamed))
        assertTrue(again.state.value.drafts.isEmpty())
        assertEquals(Snack(R.string.contacts_already_many, args = listOf(2)), again.state.value.snack)
    }

    @Test
    fun `doc duoc trang thai cu co ten nhap va nguon da them`() {
        val snapshot = """
            {"name":"","phone":"","added":[{"name":"Đã thêm","phone":null}],
            "drafts":[{"key":0,"name":"Tên đã sửa","source":{"name":"Tên gốc","phone":null}}],
            "formSource":null,"addedSources":[{"name":"Nguồn đã thêm","phone":null}]}
        """.trimIndent()
        val vm = AddStudentViewModel(api, plan(), "c7", SavedStateHandle(mapOf(AddStudentViewModel.KEPT to snapshot)))

        assertEquals(listOf("Tên đã sửa"), vm.names())
        assertEquals(ContactSource("Tên gốc", null), vm.state.value.drafts.single().source)
        assertEquals(listOf(AddedStudent("Đã thêm", null)), vm.state.value.form.added)
        assertEquals(listOf(ContactSource("Nguồn đã thêm", null)), vm.state.value.addedSources)
    }

    @Test
    fun `du lieu luu hong thi mo man trong`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7", SavedStateHandle(mapOf(AddStudentViewModel.KEPT to "{hỏng")))
        assertEquals(AddStudentUiState(), vm.state.value)
    }

    @Test
    fun `luu lan luot, dung o em trung ten roi chay tiep`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7")
        vm.addDrafts(listOf(contact("Lê Chi"), contact("Trần Bình", "0912345678"), contact("Phạm Dũng")))
        api.createStudentError = ApiError.Http(ApiError.STUDENT_POSSIBLE_DUPLICATE, 422)

        vm.saveAll { "Phụ huynh của $it" }
        advanceUntilIdle()

        // Dừng ở em đầu: em đó nằm trong form để sửa, hai nháp còn lại chờ.
        assertEquals("Lê Chi", vm.state.value.form.name)
        assertEquals(listOf("Trần Bình", "Phạm Dũng"), vm.state.value.drafts.map { it.name })
        assertFalse(vm.state.value.savingAll)

        api.createStudentError = null
        vm.adder.dismissDuplicates()
        vm.saveAll { "Phụ huynh của $it" }
        advanceUntilIdle()

        assertEquals(listOf("Lê Chi", "Trần Bình", "Phạm Dũng"), vm.state.value.form.added.map { it.name })
        assertEquals("Phụ huynh của Trần Bình", api.studentCalls.last { it.fullName == "Trần Bình" }.guardians?.single()?.fullName)
        assertEquals(3, api.enrollCalls.size)
        assertTrue(vm.state.value.drafts.isEmpty())
    }

    @Test
    fun `het han muc goi mo hop thoai va mo khoa form`() = runTest {
        api.enrollError = ApiError.Http(ApiError.PLAN_LIMIT_EXCEEDED, 402)
        val vm = AddStudentViewModel(api, plan(), "c7")

        vm.adder.update(name = "Lê Chi")
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()

        assertNotNull(vm.gate.state.value.dialog)
        assertNull(vm.state.value.snack)
        assertFalse(vm.state.value.form.busy)
        assertFalse(vm.state.value.form.enrollFailed)
    }

    @Test
    fun `lop chi xem thi server tu choi ghi danh, bao che do chi xem`() = runTest {
        api.enrollError = ApiError.Http(ApiError.READONLY_PLAN_LIMIT, 402)
        val vm = AddStudentViewModel(api, plan(), "c7")

        vm.adder.update(name = "Lê Chi")
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()

        assertEquals(R.string.class_settings_read_only, vm.state.value.snack?.res)
        assertFalse(vm.state.value.form.busy)
        assertFalse(vm.state.value.form.enrollFailed)
    }

    private val message = "Tháng 12 đã gửi hóa đơn. Chọn từ 01/01."

    private fun joinedOnError(text: String = message) =
        ApiError.Http(ApiError.VALIDATION_FAILED, 422, errors = JsonObject(mapOf("joinedOn" to JsonArray(listOf(JsonPrimitive(text))))))

    /** Ngày 27/12/2026, em có sẵn vừa bị server chặn vì tháng 12 đã gửi hóa đơn. */
    private fun TestScope.blockedVm(): AddStudentViewModel {
        val vm = AddStudentViewModel(api, plan(), "c7") { LocalDate.of(2026, 12, 27) }
        api.enrollError = joinedOnError()
        vm.adder.update(name = "Lê Chi", phone = "0912345678")
        vm.adder.pickExisting(StudentCandidate("s9", "Lê Chi"))
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `ngay som nhat chi lay khi cau cua server khop cach tinh cua app`() {
        val today = LocalDate.of(2026, 12, 27)
        assertEquals(LocalDate.of(2027, 1, 1), earliestJoin(message, today))
        assertEquals(LocalDate.of(2026, 12, 1), earliestJoin("Tháng 11 đã gửi hóa đơn. Chọn từ 01/12.", LocalDate.of(2026, 11, 30)))
        // Máy đã sang tháng khác, ngày lệch, hoặc câu khác: không đoán.
        assertNull(earliestJoin(message, LocalDate.of(2027, 1, 1)))
        assertNull(earliestJoin("Tháng 12 đã gửi hóa đơn. Chọn từ 01/02.", today))
        assertNull(earliestJoin("Tổng hóa đơn tháng 12 vượt giới hạn cho phép.", today))
    }

    @Test
    fun `thang da gui hoa don thi hoi, dong y thi gui lai voi ngay do va khoa moi`() = runTest {
        val vm = blockedVm()
        assertEquals(EnrollBlock(message, LocalDate.of(2027, 1, 1)), vm.state.value.form.blocked)
        assertNull(vm.state.value.snack)
        assertFalse(vm.state.value.form.busy)

        api.enrollError = null
        vm.adder.joinLater()
        vm.adder.joinLater()
        advanceUntilIdle()

        assertEquals(listOf(null, "2027-01-01"), api.enrollRequests.map { it.second.joinedOn })
        assertEquals(2, api.enrollRequests.map { it.first }.toSet().size)
        assertEquals(Snack(R.string.student_joins_from, args = listOf("Lê Chi", "01/01")), vm.state.value.snack)
        assertEquals(listOf("Lê Chi"), vm.state.value.form.added.map { it.name })
        assertNull(vm.state.value.form.blocked)
    }

    @Test
    fun `de sau thi giu phan da nhap va them duoc em khac`() = runTest {
        val vm = blockedVm()
        vm.adder.dismissBlocked()
        assertNull(vm.state.value.form.blocked)
        assertEquals("Lê Chi" to "0912345678", vm.state.value.form.run { name to phone })
        assertTrue(vm.adder.idle)
        assertEquals(1, api.enrollRequests.size)
    }

    @Test
    fun `ghi danh gap 402, sua cach viet ten va so van nhan ra cung ho so co san`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7")
        api.enrollError = ApiError.Http(ApiError.PLAN_LIMIT_EXCEEDED, 402)
        vm.adder.update(name = "Học sinh mẫu", phone = "+12025550100")
        vm.adder.pickExisting(StudentCandidate("s9", "Học sinh mẫu"))
        advanceUntilIdle()
        assertNotNull(vm.gate.state.value.dialog)

        vm.gate.dismiss()
        vm.adder.update(name = "  Học sinh mẫu ", phone = "001 (202) 555-0100")
        api.enrollError = null
        vm.adder.add("Phụ huynh")
        advanceUntilIdle()
        assertTrue(api.studentCalls.isEmpty())
        assertEquals(listOf("s9", "s9"), api.enrollRequests.map { it.second.studentId })
        assertEquals(listOf("c7" to "s9"), api.enrollCalls)
    }

    /** Hồ sơ mới vừa tạo thì bị chặn ngày vào lớp, giáo viên chọn "Để sau". */
    private fun TestScope.createdThenLater(): AddStudentViewModel {
        val vm = AddStudentViewModel(api, plan(), "c7") { LocalDate.of(2026, 12, 27) }
        api.enrollError = joinedOnError()
        vm.adder.update(name = "Lê Chi", phone = "0912345678")
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()
        vm.adder.dismissBlocked()
        api.enrollError = null
        return vm
    }

    @Test
    fun `de sau o hop ngay roi luu lai cung ten va so thi chi ghi danh, khong tao trung`() = runTest {
        val vm = createdThenLater()
        vm.adder.add("Phụ huynh của Lê Chi")
        advanceUntilIdle()
        val id = api.studentCalls.single().id
        assertEquals(listOf(id, id), api.enrollRequests.map { it.second.studentId })
        assertEquals(listOf("Lê Chi"), vm.state.value.form.added.map { it.name })
    }

    @Test
    fun `de sau roi nhap so khong hop le thi chan truoc khi dung lai ho so`() = runTest {
        val vm = AddStudentViewModel(api, plan(), "c7") { LocalDate.of(2026, 12, 27) }
        api.enrollError = joinedOnError()
        vm.adder.update(name = "Học sinh mẫu")
        vm.adder.add("Phụ huynh")
        advanceUntilIdle()
        assertNotNull(vm.state.value.form.blocked)
        vm.adder.dismissBlocked()
        api.enrollError = null

        vm.adder.update(phone = "+")
        assertNull(vm.adder.add("Phụ huynh"))
        advanceUntilIdle()
        assertTrue(vm.state.value.form.phoneError)
        assertEquals(1, api.enrollRequests.size)

        vm.adder.update(phone = "")
        vm.adder.add("Phụ huynh")
        advanceUntilIdle()
        val id = api.studentCalls.single().id
        assertEquals(listOf(id, id), api.enrollRequests.map { it.second.studentId })
    }

    @Test
    fun `de sau o hop ngay roi doi ten hoac so thi la em khac`() = runTest {
        for (edit in listOf<(AddStudentViewModel) -> Unit>({ it.adder.update(phone = "0912345679") }, { it.adder.update(name = "Lê Chi B") })) {
            api.studentCalls.clear()
            api.enrollRequests.clear()
            val vm = createdThenLater()
            edit(vm)
            vm.adder.add("Phụ huynh của Lê Chi")
            advanceUntilIdle()
            assertEquals(2, api.studentCalls.map { it.id }.distinct().size)
            assertEquals(2, api.enrollRequests.map { it.second.studentId }.distinct().size)
        }
    }

    @Test
    fun `gui lai van bi chan thi chi hien cau server, khong hoi lai`() = runTest {
        val vm = blockedVm()
        api.enrollError = joinedOnError("Tháng 12 đã gửi hóa đơn. Chọn từ 01/01.")
        vm.adder.joinLater()
        advanceUntilIdle()
        assertEquals(EnrollBlock(message, null), vm.state.value.form.blocked)
        vm.adder.joinLater()
        advanceUntilIdle()
        assertEquals(2, api.enrollRequests.size)
    }

    @Test
    fun `mat mang khi gui lai thi thu lai giu ngay va khoa`() = runTest {
        val vm = blockedVm()
        api.enrollError = ApiError.Network
        vm.adder.joinLater()
        advanceUntilIdle()
        assertTrue(vm.state.value.form.enrollFailed)
        api.enrollError = null
        vm.adder.retryEnroll()
        advanceUntilIdle()
        assertEquals("2027-01-01", api.enrollRequests.last().second.joinedOn)
        assertEquals(api.enrollRequests[1], api.enrollRequests[2])
    }

    @Test
    fun `em da ghi danh tu truoc voi ngay tuong lai cung bao ngay vao lop, em ke tiep khong mang ngay cu`() = runTest {
        val vm = blockedVm()
        api.enrollError = null
        vm.adder.joinLater()
        advanceUntilIdle()
        vm.snackShown()
        vm.adder.pickExisting(StudentCandidate("s8", "Trần Bình"))
        advanceUntilIdle()
        assertNull(api.enrollRequests.last().second.joinedOn)
        assertNull(vm.state.value.snack)

        api.enrollResult = EnrollmentDto("2027-01-01")
        vm.adder.pickExisting(StudentCandidate("s9", "Lê Chi"))
        advanceUntilIdle()
        assertEquals(listOf("Lê Chi", "01/01"), vm.state.value.snack?.args)
    }
}
