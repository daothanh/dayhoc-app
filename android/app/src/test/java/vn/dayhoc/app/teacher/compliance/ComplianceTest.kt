package vn.dayhoc.app.teacher.compliance

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.dayhoc.app.core.network.ApiError
import vn.dayhoc.app.teacher.fees.RevenueEntryPage

private val SERVER_ERROR = ApiError.Http("X", 500)

class ComplianceRulesTest {
    private fun banner(b: RevenueBookDto, dismissed: Set<String> = emptySet()) = openAlerts(b, dismissed).map { it.first.id }

    @Test
    fun `AC-10 muc va nguong cua thanh theo status server`() {
        val below = thresholds(399_999_999)
        assertNull(highestAlerting(below))
        assertEquals(500_000_000L, barThreshold(below)?.thresholdAmount)
        val near = thresholds(400_000_000)
        assertEquals(500_000_000L to TaxLevel.Warning, highestAlerting(near)?.let { it.thresholdAmount to it.level })
        assertEquals(500_000_000L, barThreshold(near)?.thresholdAmount)
        val reached = thresholds(500_000_000)
        assertEquals(500_000_000L to TaxLevel.Exceeded, highestAlerting(reached)?.let { it.thresholdAmount to it.level })
        assertEquals(1_000_000_000L to TaxLevel.Below, barThreshold(reached)?.let { it.thresholdAmount to it.level })
        // 800 triệu: phụ đề theo ngưỡng cao.
        assertEquals(1_000_000_000L to TaxLevel.Warning, highestAlerting(thresholds(800_000_000))?.let { it.thresholdAmount to it.level })
        assertEquals(1_000_000_000L to TaxLevel.Exceeded, barThreshold(thresholds(1_043_200_000))?.let { it.thresholdAmount to it.level })
        assertNull(barThreshold(emptyList()))
    }

    @Test
    fun `muc theo status khong theo phan tram, status la coi nhu chua toi`() {
        assertEquals(TaxLevel.Below, TaxThresholdDto(500, 400, 99.0, "below").level)
        assertEquals(TaxLevel.Below, TaxThresholdDto(500, 400, 99.0, "???").level)
    }

    @Test
    fun `banner chi khi canh bao chua dong va nguong con o muc canh bao`() {
        assertEquals(listOf("low"), banner(book(2026, 412_350_000, LOW)))
        assertEquals(emptyList<String>(), banner(book(2026, 412_350_000, LOW.copy(dismissedAt = "2026-12-01T08:00:00+07:00"))))
        assertEquals(emptyList<String>(), banner(book(2026, 412_350_000, LOW), setOf("low")))
        // Ca biên 9: hủy khoản thu, lũy kế tụt dưới mốc.
        assertEquals(emptyList<String>(), banner(book(2026, 399_000_000, LOW)))
        assertEquals(emptyList<String>(), banner(book(2026, 412_350_000)))
        // Mốc thấp trước, dù server trả mới trước.
        assertEquals(listOf("low", "high"), banner(book(2026, 850_000_000, HIGH, LOW)))
        // Ngưỡng lạ không khớp cái nào.
        assertEquals(emptyList<String>(), banner(book(2026, 850_000_000, TaxAlertDto("x", 7))))
    }

    @Test
    fun `rut gon so tien`() {
        assertEquals(listOf("500 triệu", "1 tỷ", "1.500 triệu", "412.350.000 đ", "0 đ"), listOf(500_000_000L, 1_000_000_000, 1_500_000_000, 412_350_000, 0).map(::shortVnd))
    }

    @Test
    fun `nam chon duoc`() {
        assertEquals(emptyList<Int>(), yearOptions(null, null, null))
        assertEquals(listOf(2026), yearOptions(null, 2026, 2026))
        assertEquals(listOf(2027, 2026), yearOptions(2027, 2026, 2026))
        assertEquals(listOf(2027, 2026, 2024), yearOptions(2027, 2024, 2027))
        // Sang năm mới khi đang xem năm kia.
        assertEquals(listOf(2027, 2026, 2025), yearOptions(2027, null, 2025))
    }

    @Test
    fun `AC-14 chi hai khoa duoc hien va dem, trang thai la la chua xong`() {
        val list = ChecklistDto(listOf(item("moi"), item(REGISTERED, "archived"), item("public_disclosure", "done"), item(REGISTRATION_NO, "done", "MAU-0000-0001")))
        assertEquals(listOf(REGISTERED to false, REGISTRATION_NO to true), visibleItems(list).map { it.itemKey to it.done })
        assertEquals("MAU-0000-0001", savedNumber(list))
        assertNull(savedNumber(ChecklistDto(listOf(item(REGISTRATION_NO, "todo", "MAU-0000-0001")))))
    }

    @Test
    fun `doc JSON co truong la, gui JSON dung hop dong`() {
        val json = Json { ignoreUnknownKeys = true }
        val b = json.decodeFromString<RevenueBookDto>(
            """{"year":2026,"cumulativeAmount":5,"monthly":[],"thresholds":[{"thresholdAmount":500,"warnAmount":400,"progressPercent":1,"status":"moi"}],
            "alerts":[{"id":"a","milestone":"2b","warnAmount":4,"thresholdAmount":500,"dismissedAt":null}],"entries":{"items":[],"total":0,"page":1,"pageSize":1,"totalAmount":5}}""",
        )
        assertEquals(RevenueBookDto(2026, 5, listOf(TaxThresholdDto(500, 400, 1.0, "moi")), listOf(TaxAlertDto("a", 500)), RevenueEntryPage(emptyList(), 0, 1, 5)), b)
        assertEquals("""{"status":"todo"}""", json.encodeToString(UpdateItemRequest(TODO)))
        assertEquals("""{"status":"done","data":{"registrationNo":"A1"}}""", json.encodeToString(UpdateItemRequest(DONE, RegistrationDto("A1"))))
    }

    @Test
    fun `loi khi ghi`() {
        for (e in listOf(ApiError.Network, ApiError.Timeout, ApiError.InvalidResponse, SERVER_ERROR)) assertEquals(WriteError.Unsure, writeError(e))
        assertEquals(WriteError.InProgress, writeError(ApiError.Http(ApiError.IDEMPOTENCY_IN_PROGRESS, 409)))
        assertEquals(WriteError.Invalid(null), writeError(ApiError.Http(ApiError.VALIDATION_FAILED, 422)))
        val errors = JsonObject(mapOf("data.registrationNo" to JsonArray(listOf(JsonPrimitive("Vui lòng nhập số giấy chứng nhận.")))))
        assertEquals(WriteError.Invalid("Vui lòng nhập số giấy chứng nhận."), writeError(ApiError.Http(ApiError.VALIDATION_FAILED, 422, errors = errors)))
        assertEquals(WriteError.Failed, writeError(ApiError.Http("FORBIDDEN", 403)))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ComplianceViewModelTest {
    private val api = FakeComplianceApi()
    private val online = MutableStateFlow(true)

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.open(year: Int? = null) = ComplianceViewModel(api, year, online).also {
        it.refresh()
        runCurrent()
    }

    private val ComplianceViewModel.s get() = state.value

    @Test
    fun `mo tu tab Them lay nam server tra, khong kem nam`() = runTest {
        val vm = ComplianceViewModel(api, null, online)
        vm.refresh()
        assertNull(vm.s.year)
        assertTrue(vm.s.years.isEmpty())
        runCurrent()
        assertEquals(listOf<Int?>(null), api.years)
        assertEquals(2026, vm.s.year)
        assertEquals(listOf(2026, 2025), vm.s.years)
        assertFalse(vm.s.canReturnToNow)
        assertEquals(500_000_000L, vm.s.banner?.thresholdAmount)
    }

    @Test
    fun `AC-12 mo tu thong bao nam cu, ve nam nay doi ca so lan banner, checklist dung yen`() = runTest {
        api.now = 2027
        api.books[2026] = book(2026, 1_043_200_000, HIGH, LOW)
        val vm = open(2026)
        assertEquals(setOf(null, 2026), api.years.toSet())
        assertEquals(listOf(2027, 2026), vm.s.years)
        assertEquals(1_043_200_000L to 1_000_000_000L, vm.s.book?.cumulativeAmount to vm.s.banner?.thresholdAmount)
        assertTrue(vm.s.canReturnToNow)
        vm.select(2027)
        assertNull(vm.s.book)
        assertNull(vm.s.banner)
        runCurrent()
        assertEquals(2027 to 0L, vm.s.year to vm.s.book?.cumulativeAmount)
        assertNull(vm.s.banner)
        assertFalse(vm.s.canReturnToNow)
        assertEquals(1, api.listCalls)
        // Thông báo của năm nay, tự chọn năm trước: cũng không có.
        val sameYear = open(2027)
        sameYear.select(2026)
        assertFalse(sameYear.s.canReturnToNow)
        // Tự chọn năm trước khi mở từ tab Thêm: không có "Về năm nay".
        val more = open()
        more.select(2026)
        assertFalse(more.s.canReturnToNow)
    }

    @Test
    fun `chua biet nam nay thi chi co nam cua thong bao, lam moi thi thu lai`() = runTest {
        api.now = 2027
        api.bookError = ApiError.Network
        val vm = open(2026)
        assertEquals(ApiError.Network, vm.s.bookError)
        assertEquals(listOf(2026), vm.s.years)
        assertFalse(vm.s.canReturnToNow)
        api.bookError = null
        vm.refresh()
        assertNull(vm.s.bookError)
        runCurrent()
        assertEquals(listOf(2027, 2026), vm.s.years)
        assertTrue(vm.s.canReturnToNow)
    }

    @Test
    fun `doi nam nhanh, tra loi cua nam cu ve muon bi bo`() = runTest {
        val vm = open()
        val slow = CompletableDeferred<Unit>()
        api.bookGate = slow
        vm.select(2025)
        runCurrent()
        api.bookGate = null
        vm.select(2026)
        runCurrent()
        slow.complete(Unit)
        runCurrent()
        assertEquals(2026 to 412_350_000L, vm.s.year to vm.s.book?.cumulativeAmount)
    }

    @Test
    fun `sang nam moi thi lam moi biet nam nay, van xem nam cu`() = runTest {
        val vm = open()
        api.now = 2027
        vm.refresh()
        runCurrent()
        assertEquals(2027 to 2026, vm.s.nowYear to vm.s.year)
        assertEquals(412_350_000L, vm.s.book?.cumulativeAmount)
    }

    @Test
    fun `loi mot khoi thi khoi kia van hien, thu lai chi tai khoi loi`() = runTest {
        api.listError = SERVER_ERROR
        val vm = open()
        assertEquals(SERVER_ERROR, vm.s.checklistError)
        assertEquals(412_350_000L, vm.s.book?.cumulativeAmount)
        assertFalse(vm.s.offline)
        assertNull(vm.s.notice)
        api.listError = null
        vm.loadChecklist()
        runCurrent()
        assertEquals(1, api.years.size)
        assertEquals(4, vm.s.checklist?.items?.size)
    }

    @Test
    fun `mat mang chua co so, roi da co so thi giu va bao mot lan`() = runTest {
        api.bookError = ApiError.Network
        api.listError = ApiError.Network
        val vm = open()
        assertTrue(vm.s.offline)
        api.bookError = null
        api.listError = null
        vm.refresh()
        runCurrent()
        assertFalse(vm.s.offline)
        api.bookError = ApiError.Network
        api.listError = ApiError.Network
        vm.refresh(pull = true)
        assertTrue(vm.s.refreshing)
        runCurrent()
        assertFalse(vm.s.refreshing)
        assertEquals(ComplianceNotice.RefreshFailed, vm.s.notice)
        assertEquals(412_350_000L, vm.s.book?.cumulativeAmount)
        // Đổi năm lúc mất mạng: chỉ khối doanh thu báo lỗi.
        vm.select(2025)
        runCurrent()
        assertEquals(ApiError.Network, vm.s.bookError)
        assertFalse(vm.s.offline)
    }

    @Test
    fun `AC-11 dong hai moc, thap truoc, mo lai khong hien`() = runTest {
        api.books[2026] = book(2026, 850_000_000, HIGH, LOW)
        val vm = open()
        vm.dismissBanner()
        vm.dismissBanner()
        assertTrue(vm.s.dismissing)
        assertEquals(1_000_000_000L, vm.s.banner?.thresholdAmount)
        runCurrent()
        assertEquals(listOf("low", "high"), api.dismissed)
        assertNull(vm.s.banner)
        assertNull(open().s.banner)
    }

    @Test
    fun `AC-11 dong moc cao loi thi con banner moc cao, dong lai duoc, khong gui lai moc thap`() = runTest {
        api.books[2026] = book(2026, 850_000_000, HIGH, LOW)
        api.dismissErrors["high"] = ApiError.Network
        val vm = open()
        vm.dismissBanner()
        runCurrent()
        assertEquals(ComplianceNotice.DismissFailed, vm.s.notice)
        assertEquals(1_000_000_000L, vm.s.banner?.thresholdAmount)
        assertFalse(vm.s.dismissing)
        api.dismissErrors.clear()
        vm.dismissBanner()
        runCurrent()
        assertEquals(listOf("low", "high", "high"), api.dismissed)
        assertNull(vm.s.banner)
    }

    @Test
    fun `dong moc thap loi thi dung, 404 thi tai lai khong bao`() = runTest {
        api.books[2026] = book(2026, 850_000_000, HIGH, LOW)
        api.dismissErrors["low"] = SERVER_ERROR
        val vm = open()
        vm.dismissBanner()
        runCurrent()
        assertEquals(listOf("low"), api.dismissed)
        vm.noticeShown()
        api.dismissErrors["low"] = ApiError.Http("NOT_FOUND", 404)
        api.books[2026] = book(2026, 850_000_000)
        vm.dismissBanner()
        runCurrent()
        assertNull(vm.s.notice)
        assertNull(vm.s.banner)
    }

    private val ComplianceViewModel.registered get() = visibleItems(s.checklist!!).first { it.itemKey == REGISTERED }.done

    @Test
    fun `danh dau, bo danh dau, bam hai lan gui mot lan, doi dau khi server nhan`() = runTest {
        val vm = open()
        vm.mark(true)
        vm.mark(true)
        assertTrue(vm.s.marking)
        assertFalse(vm.registered)
        runCurrent()
        assertTrue(vm.registered)
        assertFalse(vm.s.marking)
        vm.mark(false)
        runCurrent()
        assertFalse(vm.registered)
        assertEquals(listOf(DONE, TODO), api.writes.map { it.second.status })
        assertEquals(2, api.keys.toSet().size)
    }

    @Test
    fun `danh dau mat phan hoi thi thu lai cung khoa, tai lai thay da xong thi khong gui nua`() = runTest {
        val vm = open()
        api.writeError = ApiError.Timeout
        vm.mark(true)
        runCurrent()
        assertEquals(ComplianceNotice.MarkUnsure(true), vm.s.notice)
        assertFalse(vm.registered)
        api.lost = true
        vm.mark(true)
        runCurrent()
        assertEquals(2, api.keys.size)
        assertEquals(1, api.keys.toSet().size)
        api.writeError = null
        vm.loadChecklist()
        runCurrent()
        assertTrue(vm.registered)
        vm.mark(true)
        runCurrent()
        assertEquals(2, api.writes.size)
    }

    @Test
    fun `lan truoc chua ro ma thu lai gap loi khac thi van la chua ro, toi khi thay so lieu cua server`() = runTest {
        val vm = open()
        api.writeError = ApiError.Timeout
        api.lost = true
        vm.mark(true)
        runCurrent()
        fun retry(): ComplianceNotice? {
            vm.noticeShown()
            vm.mark(true)
            runCurrent()
            return vm.s.notice
        }
        online.value = false
        assertEquals(ComplianceNotice.MarkUnsure(true), retry())
        online.value = true
        api.lost = false
        for (e in listOf(ApiError.Http("FORBIDDEN", 403), ApiError.Http(ApiError.RATE_LIMITED, 429))) {
            api.writeError = e
            assertEquals(ComplianceNotice.MarkUnsure(true), retry())
        }
        vm.loadChecklist()
        runCurrent()
        assertTrue(vm.registered)
        vm.noticeShown()
        vm.mark(false)
        runCurrent()
        assertEquals(ComplianceNotice.MarkFailed, vm.s.notice)
    }

    @Test
    fun `dang danh dau thi khong mo so giay, dang mo so giay thi khong danh dau`() = runTest {
        val vm = open()
        api.writeGate = CompletableDeferred()
        vm.mark(true)
        runCurrent()
        vm.openNumber()
        assertNull(vm.s.number)
        api.writeGate!!.complete(Unit)
        runCurrent()
        vm.openNumber()
        vm.mark(false)
        assertFalse(vm.s.marking)
        assertEquals("", vm.s.number?.text)
    }

    @Test
    fun `lan danh dau chua ro thi dong so giay xong tai lai checklist`() = runTest {
        val vm = open()
        api.writeError = ApiError.Timeout
        api.lost = true
        vm.mark(true)
        runCurrent()
        vm.openNumber()
        vm.leaveNumber()
        runCurrent()
        assertTrue(vm.registered)
    }

    @Test
    fun `danh dau luc mat mang hoac bi tu choi thi bao chua luu`() = runTest {
        val vm = open()
        online.value = false
        vm.mark(true)
        assertEquals(ComplianceNotice.MarkFailed, vm.s.notice)
        assertTrue(api.writes.isEmpty())
        online.value = true
        vm.noticeShown()
        api.writeError = ApiError.Http("FORBIDDEN", 403)
        vm.mark(true)
        runCurrent()
        assertEquals(ComplianceNotice.MarkFailed, vm.s.notice)
        api.writeError = ApiError.Http(ApiError.IDEMPOTENCY_IN_PROGRESS, 409)
        vm.mark(true)
        runCurrent()
        assertEquals(ComplianceNotice.MarkInProgress, vm.s.notice)
    }

    @Test
    fun `ban checklist cu ve muon khong ghi de dau vua doi`() = runTest {
        val vm = open()
        val slow = CompletableDeferred<Unit>()
        api.listGate = slow
        vm.refresh()
        runCurrent()
        vm.mark(true)
        runCurrent()
        slow.complete(Unit)
        runCurrent()
        assertTrue(vm.registered)
        assertFalse(vm.s.refreshing)
    }

    @Test
    fun `AC-13 luu so giay, cat khoang trang, trong thi khong luu duoc`() = runTest {
        val vm = open()
        vm.mark(true)
        runCurrent()
        vm.openNumber()
        assertFalse(vm.s.number!!.canSave)
        vm.editNumber("   ")
        assertFalse(vm.s.number!!.canSave)
        vm.saveNumber()
        vm.editNumber("  MAU-0000-0001 ")
        vm.saveNumber()
        vm.saveNumber()
        runCurrent()
        assertEquals(1, api.writes.count { it.first == REGISTRATION_NO })
        assertEquals(REGISTRATION_NO to UpdateItemRequest(DONE, RegistrationDto("MAU-0000-0001")), api.writes.last())
        assertNull(vm.s.number)
        assertEquals(ComplianceNotice.NumberSaved, vm.s.notice)
        assertTrue(visibleItems(vm.s.checklist!!).all { it.done })
        vm.openNumber()
        assertEquals("MAU-0000-0001", vm.s.number!!.text)
        assertFalse("không đổi thì không lưu", vm.s.number!!.canSave)
        vm.editNumber("x".repeat(60))
        assertEquals(50, vm.s.number!!.text.length)
    }

    @Test
    fun `422 giu noi dung, mat phan hoi giu khoa, sua roi gui thi khoa moi`() = runTest {
        val vm = open()
        vm.openNumber()
        vm.editNumber("SAI")
        api.writeError = ApiError.Http(ApiError.VALIDATION_FAILED, 422)
        vm.saveNumber()
        runCurrent()
        assertEquals(WriteError.Invalid(null), vm.s.number!!.error)
        assertEquals("SAI", vm.s.number!!.text)
        assertFalse(vm.s.number!!.unsure)
        vm.editNumber("MAU-1")
        assertNull(vm.s.number!!.error)
        api.writeError = ApiError.Timeout
        vm.saveNumber()
        runCurrent()
        assertTrue(vm.s.number!!.unsure)
        api.writeError = ApiError.Http(ApiError.RATE_LIMITED, 429)
        vm.saveNumber()
        runCurrent()
        assertTrue("429 không nói gì về lần trước", vm.s.number!!.unsure)
        api.writeError = ApiError.Http(ApiError.IDEMPOTENCY_IN_PROGRESS, 409)
        vm.saveNumber()
        runCurrent()
        assertEquals(WriteError.InProgress, vm.s.number!!.error)
        vm.editNumber("MAU-2")
        api.writeError = null
        vm.saveNumber()
        runCurrent()
        assertEquals(api.keys[1], api.keys[2])
        assertEquals(api.keys[1], api.keys[3])
        assertNotEquals(api.keys[3], api.keys[4])
        assertEquals("MAU-2", savedNumber(vm.s.checklist))
    }

    @Test
    fun `mat mang truoc khi gui thi khong gui`() = runTest {
        val vm = open()
        vm.openNumber()
        vm.editNumber("MAU-1")
        online.value = false
        vm.saveNumber()
        runCurrent()
        assertEquals(WriteError.Offline, vm.s.number!!.error)
        assertFalse(vm.s.number!!.unsure)
        assertTrue(api.writes.isEmpty())
    }

    @Test
    fun `dong khi co chu chua luu thi hoi, chua ro ket qua thi tai lai, dang gui thi khong dong`() = runTest {
        val vm = open()
        vm.openNumber()
        vm.leaveNumber()
        assertNull(vm.s.number)
        assertEquals(1, api.listCalls)
        vm.openNumber()
        vm.editNumber("MAU-1")
        vm.leaveNumber()
        assertTrue(vm.s.number!!.closing)
        vm.stayInNumber()
        assertEquals("MAU-1", vm.s.number!!.text)
        val gate = CompletableDeferred<Unit>()
        api.writeGate = gate
        api.writeError = ApiError.Network
        api.lost = true
        vm.saveNumber()
        runCurrent()
        vm.leaveNumber()
        vm.editNumber("KHAC")
        assertEquals("MAU-1" to false, vm.s.number!!.run { text to closing })
        // Đang mở sheet: làm mới không đụng tới checklist.
        vm.refresh()
        runCurrent()
        assertEquals(1, api.listCalls)
        gate.complete(Unit)
        runCurrent()
        vm.leaveNumber()
        assertTrue(vm.s.number!!.closing)
        vm.closeNumber()
        runCurrent()
        assertEquals("MAU-1", savedNumber(vm.s.checklist))
    }

    @Test
    fun `bo so da luu, loi thi o lai hop thoai, chua ro thi giu lai se tai lai`() = runTest {
        api.list = ChecklistDto(listOf(item(REGISTERED), item(REGISTRATION_NO, "done", "MAU-1")))
        val vm = open()
        vm.openNumber()
        vm.removeNumber()
        assertTrue("chưa xác nhận", api.writes.isEmpty())
        vm.askRemove()
        vm.keepNumber()
        assertEquals(false, vm.s.number!!.removing)
        vm.askRemove()
        api.writeError = ApiError.Http("FORBIDDEN", 403)
        vm.removeNumber()
        runCurrent()
        assertEquals(true to WriteError.Failed, vm.s.number!!.run { removing to error })
        api.writeError = ApiError.Network
        api.lost = true
        vm.removeNumber()
        runCurrent()
        assertEquals(WriteError.Unsure, vm.s.number!!.error)
        vm.keepNumber()
        runCurrent()
        assertNull(vm.s.number)
        assertNull(savedNumber(vm.s.checklist))
        // Lần thường.
        api.list = ChecklistDto(listOf(item(REGISTRATION_NO, "done", "MAU-1")))
        api.writeError = null
        vm.refresh()
        runCurrent()
        vm.openNumber()
        vm.askRemove()
        vm.removeNumber()
        vm.removeNumber()
        runCurrent()
        assertEquals(REGISTRATION_NO to UpdateItemRequest(TODO), api.writes.last())
        assertEquals(3, api.writes.size)
        assertEquals(ComplianceNotice.NumberRemoved, vm.s.notice)
        assertNull(vm.s.number)
    }
}
